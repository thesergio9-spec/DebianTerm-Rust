use debianterm_core::CoreError;
use debianterm_core::tar::header::{parse_numeric_field, parse_pax_records};
use debianterm_core::tar::{
    ExtractOptions, delete_recursively_no_follow, extract_tar, extract_tar_xz, extract_tar_xz_file,
};
use std::collections::HashMap;
use std::fs;
use std::os::unix::fs::PermissionsExt;
use std::path::Path;
use std::sync::atomic::AtomicBool;

fn format_pax_record(key: &str, value: &str) -> Vec<u8> {
    let body = format!(" {key}={value}\n");
    let mut total_len = body.len() + 1;
    loop {
        let rec = format!("{total_len}{body}");
        if rec.len() == total_len {
            return rec.into_bytes();
        }
        total_len = rec.len();
    }
}

fn push_tar_entry(out: &mut Vec<u8>, name: &str, type_flag: u8, mode: u32, link: &str, data: &[u8]) {
    let mut hdr = [0u8; 512];
    let nb = name.as_bytes();
    hdr[..nb.len().min(100)].copy_from_slice(&nb[..nb.len().min(100)]);
    let m = format!("{mode:07o}\0");
    hdr[100..108].copy_from_slice(m.as_bytes());
    hdr[108..116].copy_from_slice(b"0000000\0");
    hdr[116..124].copy_from_slice(b"0000000\0");
    let s = format!("{:011o}\0", data.len());
    hdr[124..136].copy_from_slice(s.as_bytes());
    hdr[136..148].copy_from_slice(b"14524242400\0");
    hdr[148..156].fill(b' ');
    hdr[156] = type_flag;
    let lb = link.as_bytes();
    hdr[157..157 + lb.len().min(100)].copy_from_slice(&lb[..lb.len().min(100)]);
    hdr[257..263].copy_from_slice(b"ustar\0");
    hdr[263..265].copy_from_slice(b"00");
    let sum: u32 = hdr.iter().map(|&b| u32::from(b)).sum();
    hdr[148..156].copy_from_slice(format!("{sum:06o}\0 ").as_bytes());
    out.extend_from_slice(&hdr);
    if !data.is_empty() {
        out.extend_from_slice(data);
        let rem = data.len() % 512;
        if rem != 0 {
            out.resize(out.len() + (512 - rem), 0);
        }
    }
}

#[test]
fn tar_permissions_links_pax_dev_skip_traversal_and_safe_delete() {
    let mut tar = Vec::new();
    push_tar_entry(&mut tar, "sub/", b'5', 0o555, "", &[]);
    push_tar_entry(&mut tar, "sub/hello.txt", b'0', 0o400, "", b"hola-debian12\n");
    push_tar_entry(&mut tar, "sub/link.txt", b'2', 0o777, "hello.txt", &[]);
    push_tar_entry(&mut tar, "sub/hard.txt", b'1', 0o644, "sub/hello.txt", &[]);

    let long_path = "very/long/directory/structure/for/testing/pax/extended/header/more_segments_to_exceed_one_hundred_twenty_characters_safely/deep_file.txt";
    let pax_payload = format_pax_record("path", long_path);
    push_tar_entry(&mut tar, "PaxHeaders.0/deep", b'x', 0o644, "", &pax_payload);
    push_tar_entry(&mut tar, "placeholder", b'0', 0o644, "", b"pax-ok");

    push_tar_entry(&mut tar, "dev/", b'5', 0o755, "", &[]);
    push_tar_entry(&mut tar, "dev/null", b'3', 0o666, "", &[]);
    push_tar_entry(&mut tar, "dev/tty_reg", b'0', 0o644, "", b"nope");
    push_tar_entry(&mut tar, "../escape.txt", b'0', 0o644, "", b"evil");
    tar.resize(tar.len() + 1024, 0);

    let sandbox = tempfile::tempdir().unwrap();
    let dest_root = sandbox.path().join("rootfs");
    let outside_dir = sandbox.path().join("outside");
    fs::create_dir_all(&outside_dir).unwrap();
    let precious = outside_dir.join("precious.txt");
    fs::write(&precious, b"keep-me").unwrap();

    let mut cb_calls = 0usize;
    let mut cb = |_entries: u64, _bytes: u64| cb_calls += 1;
    let stats = extract_tar(
        &tar[..],
        &dest_root,
        ExtractOptions { skip_dev_entries: true },
        None,
        Some(&mut cb),
    )
    .unwrap();
    assert!(stats.entries_extracted >= 5);
    assert!(cb_calls >= 1);

    let sub_mode = fs::metadata(dest_root.join("sub")).unwrap().permissions().mode();
    assert_eq!(sub_mode & 0o700, 0o700);
    let hello_mode = fs::metadata(dest_root.join("sub/hello.txt")).unwrap().permissions().mode();
    assert_eq!(hello_mode & 0o600, 0o600);
    assert_eq!(fs::read(dest_root.join("sub/hello.txt")).unwrap(), b"hola-debian12\n");
    assert!(fs::symlink_metadata(dest_root.join("sub/link.txt")).unwrap().file_type().is_symlink());
    assert_eq!(fs::read(dest_root.join("sub/hard.txt")).unwrap(), b"hola-debian12\n");
    assert_eq!(fs::read(dest_root.join(long_path)).unwrap(), b"pax-ok");
    assert!(!dest_root.join("dev/null").exists());
    assert!(!dest_root.join("dev/tty_reg").exists());
    assert!(!sandbox.path().join("escape.txt").exists());

    std::os::unix::fs::symlink(&outside_dir, dest_root.join("sym_outside")).unwrap();
    delete_recursively_no_follow(&dest_root).unwrap();
    assert!(!dest_root.exists());
    assert!(precious.exists(), "external symlink target must never be deleted");
}

#[test]
fn tar_gnu_long_names_base256_pax_multiline_and_cancel() {
    // PAX record with embedded newline must be preserved by POSIX byte-length parsing.
    let rec = format_pax_record("comment", "line1\nline2");
    let mut map = HashMap::new();
    parse_pax_records(&rec, &mut map);
    assert_eq!(map.get("comment").map(String::as_str), Some("line1\nline2"));

    // Numeric field: stops at first NUL, handles GNU base-256 positive, rejects negative.
    assert_eq!(parse_numeric_field(b"0000755\09999"), Some(0o755));
    assert_eq!(parse_numeric_field(&[0x80, 0, 0, 0, 0, 0, 0, 0x04, 0x00]), Some(1024));
    assert_eq!(parse_numeric_field(&[0xFF, 0xFF, 0, 0, 0, 0, 0, 0]), None);

    // Global PAX comment + per-entry PAX size on directory must not corrupt stream or next file
    let mut tar = Vec::new();
    let global_pax = format_pax_record("comment", "global-ok");
    push_tar_entry(&mut tar, "pax_global_header", b'g', 0o644, "", &global_pax);
    let dir_pax = format_pax_record("size", "999");
    push_tar_entry(&mut tar, "PaxHeaders.0/d", b'x', 0o644, "", &dir_pax);
    push_tar_entry(&mut tar, "d/", b'5', 0o755, "", &[]);
    push_tar_entry(&mut tar, "././@LongLink", b'L', 0o644, "", b"d/very_long_target_file.txt\0");
    push_tar_entry(&mut tar, "x", b'0', 0o644, "", b"abc");
    push_tar_entry(&mut tar, "././@LongLink", b'K', 0o644, "", b"very_long_target_file.txt\0");
    push_tar_entry(&mut tar, "d/long_sym", b'2', 0o777, "x", &[]);
    tar.resize(tar.len() + 1024, 0);

    let dir = tempfile::tempdir().unwrap();
    extract_tar(&tar[..], dir.path(), ExtractOptions::default(), None, None).unwrap();
    assert_eq!(fs::read(dir.path().join("d/very_long_target_file.txt")).unwrap(), b"abc");

    // Cancellation
    let cancelled = AtomicBool::new(true);
    let err = extract_tar(&tar[..], dir.path(), ExtractOptions::default(), Some(&cancelled), None)
        .unwrap_err();
    assert!(matches!(err, CoreError::Cancelled));
}

#[test]
fn tar_xz_fixture_extraction_and_corrupt_xz_error() {
    let fixture = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../parity/fixtures/bench_fixture.tar.xz");
    assert!(fixture.exists(), "fixture missing: {}", fixture.display());
    let dir = tempfile::tempdir().unwrap();
    let stats = extract_tar_xz_file(&fixture, dir.path(), ExtractOptions::default(), None, None).unwrap();
    assert!(stats.entries_extracted > 100);
    assert!(stats.bytes_read > 0);
    assert!(dir.path().join("usr/share/pkg_0/item_0.dat").is_file());

    let bad_xz = b"not-an-xz-stream";
    let err = extract_tar_xz(&bad_xz[..], dir.path(), ExtractOptions::default(), None, None).unwrap_err();
    assert!(matches!(err, CoreError::Io(_)));
}

#[test]
fn tar_edge_cases_ustar_prefix_conflicts_symlinks_and_errors() {
    use debianterm_core::tar::header::{EntryType, parse_header_block};
    use std::error::Error;
    use std::io;

    // Exercise all CoreError Display & source implementations
    let errors: Vec<CoreError> = vec![
        CoreError::Io(io::Error::other("disk")),
        CoreError::InvalidTarHeader("bad".into()),
        CoreError::PathTraversal("../x".into()),
        CoreError::Cancelled,
        CoreError::InvalidRfbProtocol("rfb".into()),
        CoreError::RfbAuthFailed("auth".into()),
        CoreError::UnsupportedRfbEncoding(99),
        CoreError::ZlibError("z".into()),
        CoreError::IntegerOverflow,
        CoreError::InvalidDimensions { width: 0, height: 10 },
    ];
    for e in &errors {
        assert!(!e.to_string().is_empty());
        let _ = e.source();
    }

    // USTAR prefix + empty name, overflow numeric, malformed PAX fallback
    let mut blk = [0u8; 512];
    blk[156] = b'6';
    assert_eq!(EntryType::from_raw(b'6'), EntryType::Fifo);
    assert_eq!(EntryType::from_raw(b'4'), EntryType::BlockDevice);
    assert_eq!(EntryType::from_raw(b'V'), EntryType::Other(b'V'));
    blk[257..262].copy_from_slice(b"ustar");
    blk[345..348].copy_from_slice(b"opt");
    blk[124..136].copy_from_slice(b"00000000000\0");
    blk[100..108].copy_from_slice(b"   \0\0\0\0\0");
    let hdr = parse_header_block(&blk).unwrap();
    assert_eq!(hdr.name, "opt");
    assert_eq!(parse_numeric_field(b"0009\0"), None);
    assert_eq!(parse_numeric_field(&[]), Some(0));
    assert_eq!(parse_numeric_field(b"   \0"), Some(0));
    assert_eq!(parse_numeric_field(&[0x81, 0, 0, 0, 0, 0, 0, 0, 1]), None);

    let mut pax_map = HashMap::new();
    parse_pax_records(b"999 bad=1\n99 k=v\nbroken", &mut pax_map);
    assert_eq!(pax_map.get("bad").map(String::as_str), Some("1"));
    assert_eq!(pax_map.get("k").map(String::as_str), Some("v"));

    // Hardlink-to-symlink, hardlink missing/dev skip, file<->dir overwrite, unknown 'V' entry
    let mut tar = Vec::new();
    push_tar_entry(&mut tar, "vol", b'V', 0o644, "", b"volume");
    tar.resize(tar.len() + 512, 0); // single zero block followed by valid entry resets zero count
    push_tar_entry(&mut tar, "target_sym", b'2', 0o777, "dest.txt", &[]);
    push_tar_entry(&mut tar, "hard_to_sym", b'1', 0o644, "target_sym", &[]);
    push_tar_entry(&mut tar, "hard_missing", b'1', 0o644, "does_not_exist", &[]);
    push_tar_entry(&mut tar, "hard_dev", b'1', 0o644, "dev/null", &[]);
    push_tar_entry(&mut tar, "swap", b'0', 0o644, "", b"was-file");
    push_tar_entry(&mut tar, "swap", b'5', 0o755, "", &[]); // dir overwrites file
    push_tar_entry(&mut tar, "dev/ok", b'0', 0o644, "", b"ok");
    push_tar_entry(&mut tar, "fifo", b'6', 0o644, "", &[]);
    tar.resize(tar.len() + 1024, 0);

    let dir = tempfile::tempdir().unwrap();
    extract_tar(&tar[..], dir.path(), ExtractOptions { skip_dev_entries: false }, None, None).unwrap();
    assert!(fs::symlink_metadata(dir.path().join("hard_to_sym")).unwrap().file_type().is_symlink());
    assert!(dir.path().join("swap").is_dir());
    assert!(dir.path().join("dev/ok").is_file());
    assert!(!dir.path().join("fifo").exists());

    // Parent path escaping symlink inside rootfs is blocked (both direct parent and nested parent)
    let out = tempfile::tempdir().unwrap();
    let root = dir.path().join("escaped_test");
    fs::create_dir_all(&root).unwrap();
    std::os::unix::fs::symlink(out.path(), root.join("esc")).unwrap();
    let mut esc_tar1 = Vec::new();
    push_tar_entry(&mut esc_tar1, "esc/pwn.txt", b'0', 0o644, "", b"bad");
    esc_tar1.resize(esc_tar1.len() + 1024, 0);
    extract_tar(&esc_tar1[..], &root, ExtractOptions::default(), None, None).unwrap();
    assert!(!out.path().join("pwn.txt").exists());

    let mut esc_tar2 = Vec::new();
    push_tar_entry(&mut esc_tar2, "esc/sub/pwn2.txt", b'0', 0o644, "", b"bad");
    esc_tar2.resize(esc_tar2.len() + 1024, 0);
    let esc_err = extract_tar(&esc_tar2[..], &root, ExtractOptions::default(), None, None).unwrap_err();
    assert!(matches!(esc_err, CoreError::PathTraversal(_)));
    assert!(!out.path().join("sub/pwn2.txt").exists());

    // Truncated file payload returns InvalidTarHeader
    let mut trunc = Vec::new();
    push_tar_entry(&mut trunc, "short.bin", b'0', 0o644, "", b"1234567890");
    trunc.truncate(512 + 4);
    let err = extract_tar(&trunc[..], dir.path(), ExtractOptions::default(), None, None).unwrap_err();
    assert!(matches!(err, CoreError::InvalidTarHeader(_)));

    // Missing path safe delete is Ok(())
    delete_recursively_no_follow(&dir.path().join("nonexistent_12345")).unwrap();
}
