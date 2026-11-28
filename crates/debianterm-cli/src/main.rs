//! Parity verification and 4-stage benchmark CLI for `debianterm-core`.

#![forbid(unsafe_code)]

mod term_parity;

use debianterm_core::rfb::{ENCODING_COPYRECT, ENCODING_DESKTOP_SIZE, ENCODING_RAW, ENCODING_ZLIB, RfbEvent, RfbSession};
use debianterm_core::rfb::protocol::vnc_auth_encrypt;
use debianterm_core::sixel::{SixelConfig, SixelDecoder};
use debianterm_core::tar::{ExtractOptions, delete_recursively_no_follow, extract_tar, extract_tar_xz_file};
use flate2::{Compress, Compression, FlushCompress};
use sha2::{Digest, Sha256};
use std::env;
use std::fs;
use std::io::{Read, Write};
use std::net::TcpListener;
use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicBool;
use std::thread;
use std::time::Instant;

struct SplitMix64 {
    state: u64,
}

impl SplitMix64 {
    fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.state;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    fn next_usize(&mut self, bound: usize) -> usize {
        (self.next_u64() % (bound as u64)) as usize
    }
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = env::args().collect();
    if args.len() < 2 {
        return Err("Usage: debianterm-cli parity --seed <N> --workdir <dir> | bench --iters <K> --workdir <dir>".into());
    }
    match args[1].as_str() {
        "parity" => {
            let mut seed = 1u64;
            let mut workdir = PathBuf::from("/tmp/dt_parity_rust");
            let mut i = 2;
            while i < args.len() {
                if args[i] == "--seed" && i + 1 < args.len() {
                    seed = args[i + 1].parse()?;
                    i += 2;
                } else if args[i] == "--workdir" && i + 1 < args.len() {
                    workdir = PathBuf::from(&args[i + 1]);
                    i += 2;
                } else {
                    i += 1;
                }
            }
            run_parity_seed(seed, &workdir)?;
        }
        "bench" => {
            let mut iters = 5usize;
            let mut workdir = PathBuf::from("/tmp/dt_bench_rust");
            let mut i = 2;
            while i < args.len() {
                if args[i] == "--iters" && i + 1 < args.len() {
                    iters = args[i + 1].parse()?;
                    i += 2;
                } else if args[i] == "--workdir" && i + 1 < args.len() {
                    workdir = PathBuf::from(&args[i + 1]);
                    i += 2;
                } else {
                    i += 1;
                }
            }
            run_benchmark(iters, &workdir)?;
        }
        "parity-term" => {
            let mut seed = 1u64;
            let mut i = 2;
            while i < args.len() {
                if args[i] == "--seed" && i + 1 < args.len() {
                    seed = args[i + 1].parse()?;
                    i += 2;
                } else {
                    i += 1;
                }
            }
            term_parity::run_parity_term(seed);
        }
        "bench-term" => {
            let mut iters = 10usize;
            let mut i = 2;
            while i < args.len() {
                if args[i] == "--iters" && i + 1 < args.len() {
                    iters = args[i + 1].parse()?;
                    i += 2;
                } else {
                    i += 1;
                }
            }
            term_parity::run_bench_term(iters);
        }
        other => return Err(format!("unknown mode: {other}").into()),
    }
    Ok(())
}

fn run_parity_seed(seed: u64, workdir: &Path) -> Result<(), Box<dyn std::error::Error>> {
    fs::create_dir_all(workdir)?;
    let sixel = run_sixel_parity(seed, workdir)?;
    let tar = run_tar_parity(seed, workdir)?;
    let rfb = run_rfb_parity(seed, workdir)?;
    println!("SEED={seed}");
    println!("{sixel}");
    println!("{tar}");
    println!("{rfb}");
    Ok(())
}

fn run_sixel_parity(seed: u64, workdir: &Path) -> Result<String, Box<dyn std::error::Error>> {
    let mut rng = SplitMix64::new(seed ^ 0x5178_E101);
    let transparent = (seed & 1) == 0;
    let default_bg = 0xFF00_0000
        | ((rng.next_usize(256) as u32) << 16)
        | ((rng.next_usize(256) as u32) << 8)
        | (rng.next_usize(256) as u32);

    let mut seq = String::new();
    if !seed.is_multiple_of(5) {
        let rw = 64 + rng.next_usize(192);
        let rh = 36 + rng.next_usize(144);
        seq.push_str(&format!("\"1;1;{rw};{rh}"));
    }
    for idx in 0..8usize {
        if (idx + seed as usize).is_multiple_of(2) {
            let r = rng.next_usize(101);
            let g = rng.next_usize(101);
            let b = rng.next_usize(101);
            seq.push_str(&format!("#{idx};2;{r};{g};{b}"));
        } else {
            let h = rng.next_usize(361);
            let l = rng.next_usize(101);
            let s = rng.next_usize(101);
            seq.push_str(&format!("#{idx};1;{h};{l};{s}"));
        }
    }
    let bands = 4 + rng.next_usize(20);
    for b in 0..bands {
        let segs = 2 + rng.next_usize(5);
        for _ in 0..segs {
            let color = rng.next_usize(8);
            seq.push_str(&format!("#{color}"));
            let rep = 1 + rng.next_usize(32);
            if rep > 1 {
                seq.push_str(&format!("!{rep}"));
            }
            let ch = (0x3F + rng.next_usize(64)) as u8 as char;
            seq.push(ch);
            if rng.next_usize(6) == 0 {
                seq.push('$');
            }
        }
        if b + 1 < bands {
            seq.push('-');
        }
    }

    let cfg = if transparent {
        SixelConfig::transparent(default_bg)
    } else {
        SixelConfig::opaque(default_bg)
    };
    let mut dec = SixelDecoder::new(cfg);
    dec.feed_bytes(seq.as_bytes());
    let Some(img) = dec.finish() else {
        return Ok("SIXEL=NULL".to_string());
    };
    let raw = u32s_to_be_bytes(&img.pixels);
    fs::write(workdir.join("sixel_rust.bin"), &raw)?;
    Ok(format!("SIXEL={}x{}:{}", img.width_px, img.height_px, sha256_hex(&raw)))
}

fn run_tar_parity(seed: u64, workdir: &Path) -> Result<String, Box<dyn std::error::Error>> {
    let mut rng = SplitMix64::new(seed ^ 0x7A9E_4721);
    let mut tar = Vec::new();
    write_tar_entry(&mut tar, "sub/", b'5', 0o555, "", &[]);
    let len1 = 128 + rng.next_usize(2048);
    let data1 = deterministic_bytes(&mut rng, len1);
    write_tar_entry(&mut tar, "sub/alpha.bin", b'0', 0o400, "", &data1);
    write_tar_entry(&mut tar, "sub/alpha_link", b'2', 0o777, "alpha.bin", &[]);
    write_tar_entry(&mut tar, "sub/alpha_hard", b'1', 0o644, "sub/alpha.bin", &[]);

    let pax_path = format!(
        "deep/pax_structure/with_many_characters_over_120_bytes_limit/segment_seed_{seed}/payload_file.dat"
    );
    let pax_rec = format_pax_record("path", &pax_path);
    write_tar_entry(&mut tar, "PaxHeaders.0/payload", b'x', 0o644, "", pax_rec.as_bytes());
    let len2 = 64 + rng.next_usize(512);
    let data2 = deterministic_bytes(&mut rng, len2);
    write_tar_entry(&mut tar, "placeholder", b'0', 0o644, "", &data2);

    let gnu_path = format!(
        "gnu_long_dir/very_long_subdirectory_name_exceeding_one_hundred_bytes_to_exercise_type_L_header/entry_{seed}.txt\0"
    );
    write_tar_entry(&mut tar, "././@LongLink", b'L', 0o644, "", gnu_path.as_bytes());
    let len3 = 32 + rng.next_usize(256);
    let data3 = deterministic_bytes(&mut rng, len3);
    write_tar_entry(&mut tar, "truncated_gnu", b'0', 0o640, "", &data3);

    write_tar_entry(&mut tar, "dev/", b'5', 0o755, "", &[]);
    write_tar_entry(&mut tar, "dev/null", b'3', 0o666, "", &[]);
    write_tar_entry(&mut tar, "dev/fake_reg", b'0', 0o644, "", b"skip");
    write_tar_entry(&mut tar, &format!("../evil_escape_{seed}.txt"), b'0', 0o644, "", b"evil");
    tar.resize(tar.len() + 1024, 0);

    let dest_root = workdir.join("tar_rust");
    delete_recursively_no_follow(&dest_root)?;
    extract_tar(&tar[..], &dest_root, ExtractOptions { skip_dev_entries: true }, None, None)?;

    if workdir.join(format!("evil_escape_{seed}.txt")).exists() {
        return Err("traversal file created".into());
    }

    let mut entries = Vec::new();
    collect_tar_manifest(&dest_root, &dest_root, &mut entries)?;
    entries.sort();
    let joined = entries.join("|");
    Ok(format!("TAR={}:{}", entries.len(), sha256_hex(joined.as_bytes())))
}

fn collect_tar_manifest(
    root: &Path,
    cur: &Path,
    out: &mut Vec<String>,
) -> Result<(), Box<dyn std::error::Error>> {
    for entry in fs::read_dir(cur)? {
        let entry = entry?;
        let path = entry.path();
        let meta = fs::symlink_metadata(&path)?;
        let rel = path.strip_prefix(root)?.to_string_lossy().replace('\\', "/");
        if meta.file_type().is_symlink() {
            let target = fs::read_link(&path)?.to_string_lossy().replace('\\', "/");
            out.push(format!("SYM:{rel}->{target}"));
        } else if meta.is_dir() {
            let w = (meta.permissions().mode() & 0o200) != 0;
            out.push(format!("DIR:{rel}:w={w}"));
            collect_tar_manifest(root, &path, out)?;
        } else {
            let bytes = fs::read(&path)?;
            let rw = (meta.permissions().mode() & 0o600) == 0o600;
            out.push(format!(
                "FILE:{rel}:len={}:rw={rw}:{}",
                bytes.len(),
                sha256_hex(&bytes)
            ));
        }
    }
    Ok(())
}

fn run_rfb_parity(seed: u64, workdir: &Path) -> Result<String, Box<dyn std::error::Error>> {
    let mut rng = SplitMix64::new(seed ^ 0x9FB3_8001);
    let use_vnc_auth = !seed.is_multiple_of(2);
    let password = if use_vnc_auth { format!("pw{seed}") } else { String::new() };
    let mut challenge = [0u8; 16];
    challenge.copy_from_slice(&deterministic_bytes(&mut rng, 16));

    let init_w = 64 + rng.next_usize(65);
    let init_h = 48 + rng.next_usize(49);
    let do_resize = seed.is_multiple_of(3);
    let resize_w = init_w + 16;
    let resize_h = init_h + 8;
    let desktop_name = format!("TermSeed-{seed}");

    let raw1_bytes = deterministic_bytes(&mut rng, 24 * 16 * 4);
    let zlib1_bytes = deterministic_bytes(&mut rng, 32 * 24 * 4);
    let zlib2_bytes = if do_resize {
        deterministic_bytes(&mut rng, resize_w * resize_h * 4)
    } else {
        Vec::new()
    };
    let expected_cut = format!("cut-{seed}:done");

    let listener = TcpListener::bind("127.0.0.1:0")?;
    let addr = listener.local_addr()?;

    let password_srv = password.clone();
    let dname_srv = desktop_name.clone();
    let cut_srv = expected_cut.clone();
    let handle = thread::spawn(move || -> Result<(), String> {
        let (mut s, _) = listener.accept().map_err(|e| e.to_string())?;
        s.write_all(b"RFB 003.008\n").map_err(|e| e.to_string())?;
        s.flush().map_err(|e| e.to_string())?;
        let mut cver = [0u8; 12];
        s.read_exact(&mut cver).map_err(|e| e.to_string())?;

        if use_vnc_auth {
            s.write_all(&[1u8, 2u8]).map_err(|e| e.to_string())?;
            s.flush().map_err(|e| e.to_string())?;
            let mut chosen = [0u8; 1];
            s.read_exact(&mut chosen).map_err(|e| e.to_string())?;
            s.write_all(&challenge).map_err(|e| e.to_string())?;
            s.flush().map_err(|e| e.to_string())?;
            let mut resp = [0u8; 16];
            s.read_exact(&mut resp).map_err(|e| e.to_string())?;
            if resp != vnc_auth_encrypt(&password_srv, &challenge) {
                return Err("VNCAuth mismatch".to_string());
            }
        } else {
            s.write_all(&[1u8, 1u8]).map_err(|e| e.to_string())?;
            s.flush().map_err(|e| e.to_string())?;
            let mut chosen = [0u8; 1];
            s.read_exact(&mut chosen).map_err(|e| e.to_string())?;
        }
        s.write_all(&0u32.to_be_bytes()).map_err(|e| e.to_string())?;
        s.flush().map_err(|e| e.to_string())?;

        let mut cinit = [0u8; 1];
        s.read_exact(&mut cinit).map_err(|e| e.to_string())?;
        s.write_all(&(init_w as u16).to_be_bytes()).map_err(|e| e.to_string())?;
        s.write_all(&(init_h as u16).to_be_bytes()).map_err(|e| e.to_string())?;
        s.write_all(&[0u8; 16]).map_err(|e| e.to_string())?;
        s.write_all(&(dname_srv.len() as u32).to_be_bytes()).map_err(|e| e.to_string())?;
        s.write_all(dname_srv.as_bytes()).map_err(|e| e.to_string())?;
        s.flush().map_err(|e| e.to_string())?;

        // SetPixelFormat (20), SetEncodings (4 + 4*n), FBUR (10)
        let mut set_pf = [0u8; 20];
        s.read_exact(&mut set_pf).map_err(|e| e.to_string())?;
        let mut enc_hdr = [0u8; 4];
        s.read_exact(&mut enc_hdr).map_err(|e| e.to_string())?;
        let n_enc = u16::from_be_bytes([enc_hdr[2], enc_hdr[3]]) as usize;
        let mut encs = vec![0u8; n_enc * 4];
        s.read_exact(&mut encs).map_err(|e| e.to_string())?;
        let mut fbur = [0u8; 10];
        s.read_exact(&mut fbur).map_err(|e| e.to_string())?;

        let mut comp = Compress::new(Compression::default(), true);
        let z1 = compress_sync_flush(&mut comp, &zlib1_bytes);

        let rect_count: u16 = if do_resize { 4 } else { 3 };
        s.write_all(&[0u8, 0u8]).map_err(|e| e.to_string())?;
        s.write_all(&rect_count.to_be_bytes()).map_err(|e| e.to_string())?;

        write_rect_hdr(&mut s, 0, 0, 24, 16, ENCODING_RAW).map_err(|e| e.to_string())?;
        s.write_all(&raw1_bytes).map_err(|e| e.to_string())?;

        write_rect_hdr(&mut s, 24, 0, 32, 24, ENCODING_ZLIB).map_err(|e| e.to_string())?;
        s.write_all(&(z1.len() as u32).to_be_bytes()).map_err(|e| e.to_string())?;
        s.write_all(&z1).map_err(|e| e.to_string())?;

        write_rect_hdr(&mut s, 12, 8, 24, 16, ENCODING_COPYRECT).map_err(|e| e.to_string())?;
        s.write_all(&0u16.to_be_bytes()).map_err(|e| e.to_string())?;
        s.write_all(&0u16.to_be_bytes()).map_err(|e| e.to_string())?;

        if do_resize {
            write_rect_hdr(&mut s, 0, 0, resize_w as u16, resize_h as u16, ENCODING_DESKTOP_SIZE)
                .map_err(|e| e.to_string())?;
            s.flush().map_err(|e| e.to_string())?;
            let mut fbur2 = [0u8; 10];
            s.read_exact(&mut fbur2).map_err(|e| e.to_string())?;

            let z2 = compress_sync_flush(&mut comp, &zlib2_bytes);
            s.write_all(&[0u8, 0u8]).map_err(|e| e.to_string())?;
            s.write_all(&1u16.to_be_bytes()).map_err(|e| e.to_string())?;
            write_rect_hdr(&mut s, 0, 0, resize_w as u16, resize_h as u16, ENCODING_ZLIB)
                .map_err(|e| e.to_string())?;
            s.write_all(&(z2.len() as u32).to_be_bytes()).map_err(|e| e.to_string())?;
            s.write_all(&z2).map_err(|e| e.to_string())?;
        }

        s.write_all(&[3u8, 0, 0, 0]).map_err(|e| e.to_string())?;
        s.write_all(&(cut_srv.len() as u32).to_be_bytes()).map_err(|e| e.to_string())?;
        s.write_all(cut_srv.as_bytes()).map_err(|e| e.to_string())?;
        s.flush().map_err(|e| e.to_string())?;
        Ok(())
    });

    let stream = std::net::TcpStream::connect(addr)?;
    stream.set_nodelay(true)?;
    let mut session = RfbSession::connect(stream, &password)?;
    let mut got_cut = String::new();
    loop {
        let events = session.process_next_message()?;
        let mut finished = false;
        for ev in events {
            if let RfbEvent::ServerCutText(t) = ev {
                if t == expected_cut {
                    got_cut = t;
                    finished = true;
                }
            }
        }
        if finished {
            break;
        }
    }
    handle.join().map_err(|_| "mock rfb thread panic")??;

    let px_bytes = u32s_to_be_bytes(session.framebuffer().pixels());
    fs::write(workdir.join("rfb_rust.bin"), &px_bytes)?;
    Ok(format!(
        "RFB={}x{}:{}:{}:{}",
        session.framebuffer().width(),
        session.framebuffer().height(),
        session.info().desktop_name,
        got_cut,
        sha256_hex(&px_bytes)
    ))
}

fn run_benchmark(iters: usize, workdir: &Path) -> Result<(), Box<dyn std::error::Error>> {
    fs::create_dir_all(workdir)?;
    let fixture_xz = workdir.join("bench_fixture.tar.xz");
    if !fixture_xz.exists() {
        return Err(format!("missing fixture: {}", fixture_xz.display()).into());
    }

    let mut sixel_seq = String::from("\"1;1;640;360");
    for c in 0..16usize {
        sixel_seq.push_str(&format!("#{c};2;{};{};{}", (c * 7) % 101, (c * 13) % 101, (c * 19) % 101));
    }
    for band in 0..60usize {
        for seg in 0..10usize {
            let ch = (0x3F + ((band * 7 + seg) % 64)) as u8 as char;
            sixel_seq.push_str(&format!("#{}!64{ch}", (band + seg) % 16));
        }
        if band + 1 < 60 {
            sixel_seq.push('-');
        }
    }

    let mut rng = SplitMix64::new(999);
    let mut rfb_raw = deterministic_bytes(&mut rng, 1280 * 720 * 4);
    let mut comp = Compress::new(Compression::fast(), true);
    let mut rfb_zlib_frames = Vec::with_capacity(4);
    for f in 0..4usize {
        rfb_raw[f * 1024] ^= (f + 1) as u8;
        rfb_zlib_frames.push(compress_sync_flush(&mut comp, &rfb_raw));
    }

    let tar_out = workdir.join("tar_bench");
    // Warmup 1 iteration (matching LegacyBaselineHarness)
    let _ = run_bench_one_iter(sixel_seq.as_bytes(), &fixture_xz, &tar_out, &rfb_zlib_frames, 1280, 720)?;

    let t0 = Instant::now();
    let mut sink = 0u64;
    for _ in 0..iters {
        sink ^= run_bench_one_iter(sixel_seq.as_bytes(), &fixture_xz, &tar_out, &rfb_zlib_frames, 1280, 720)?;
    }
    let ms = t0.elapsed().as_secs_f64() * 1000.0;
    println!("RUST_BENCH_MS={ms:.2} SINK={sink}");
    Ok(())
}

fn run_bench_one_iter(
    sixel_bytes: &[u8],
    fixture_xz: &Path,
    tar_out: &Path,
    rfb_zlib_frames: &[Vec<u8>],
    rfb_w: usize,
    rfb_h: usize,
) -> Result<u64, Box<dyn std::error::Error>> {
    let mut sink = 0u64;
    for k in 0..15 {
        let cfg = if k % 2 == 0 {
            SixelConfig::transparent(0xFF10_1010)
        } else {
            SixelConfig::opaque(0xFF10_1010)
        };
        let mut dec = SixelDecoder::new(cfg);
        dec.feed_bytes(sixel_bytes);
        if let Some(img) = dec.finish() {
            if let Some(&px) = img.pixels.first() {
                sink ^= u64::from(px);
            }
        }
    }

    let cancel = AtomicBool::new(false);
    for _ in 0..2 {
        delete_recursively_no_follow(tar_out)?;
        extract_tar_xz_file(
            fixture_xz,
            tar_out,
            ExtractOptions { skip_dev_entries: true },
            Some(&cancel),
            None,
        )?;
        sink ^= u64::from(tar_out.join("usr/share/pkg_0/item_0.dat").exists());
    }
    delete_recursively_no_follow(tar_out)?;

    sink ^= run_rfb_bench_loopback(rfb_zlib_frames, rfb_w, rfb_h)?;
    Ok(sink)
}

fn run_rfb_bench_loopback(
    zlib_frames: &[Vec<u8>],
    w: usize,
    h: usize,
) -> Result<u64, Box<dyn std::error::Error>> {
    let listener = TcpListener::bind("127.0.0.1:0")?;
    let addr = listener.local_addr()?;
    let frames = zlib_frames.to_vec();

    let srv = thread::spawn(move || -> Result<(), String> {
        let (mut s, _) = listener.accept().map_err(|e| e.to_string())?;
        s.set_nodelay(true).map_err(|e| e.to_string())?;
        s.write_all(b"RFB 003.008\n").map_err(|e| e.to_string())?;
        s.flush().map_err(|e| e.to_string())?;
        let mut cver = [0u8; 12];
        s.read_exact(&mut cver).map_err(|e| e.to_string())?;
        s.write_all(&[1u8, 1u8]).map_err(|e| e.to_string())?;
        s.flush().map_err(|e| e.to_string())?;
        let mut chosen = [0u8; 1];
        s.read_exact(&mut chosen).map_err(|e| e.to_string())?;
        s.write_all(&0u32.to_be_bytes()).map_err(|e| e.to_string())?;
        let mut cinit = [0u8; 1];
        s.read_exact(&mut cinit).map_err(|e| e.to_string())?;

        s.write_all(&(w as u16).to_be_bytes()).map_err(|e| e.to_string())?;
        s.write_all(&(h as u16).to_be_bytes()).map_err(|e| e.to_string())?;
        s.write_all(&[0u8; 16]).map_err(|e| e.to_string())?;
        s.write_all(&4u32.to_be_bytes()).map_err(|e| e.to_string())?;
        s.write_all(b"Demo").map_err(|e| e.to_string())?;
        s.flush().map_err(|e| e.to_string())?;

        s.read_exact(&mut [0u8; 20]).map_err(|e| e.to_string())?;
        let mut enc_hdr = [0u8; 4];
        s.read_exact(&mut enc_hdr).map_err(|e| e.to_string())?;
        let n_enc = u16::from_be_bytes([enc_hdr[2], enc_hdr[3]]) as usize;
        s.read_exact(&mut vec![0u8; n_enc * 4]).map_err(|e| e.to_string())?;
        s.read_exact(&mut [0u8; 10]).map_err(|e| e.to_string())?;

        for (f, payload) in frames.iter().enumerate() {
            s.write_all(&[0u8, 0u8]).map_err(|e| e.to_string())?;
            s.write_all(&2u16.to_be_bytes()).map_err(|e| e.to_string())?;
            write_rect_hdr(&mut s, 0, 0, w as u16, h as u16, ENCODING_ZLIB).map_err(|e| e.to_string())?;
            s.write_all(&(payload.len() as u32).to_be_bytes()).map_err(|e| e.to_string())?;
            s.write_all(payload).map_err(|e| e.to_string())?;
            write_rect_hdr(&mut s, (w / 2) as u16, 0, (w / 2) as u16, h as u16, ENCODING_COPYRECT)
                .map_err(|e| e.to_string())?;
            s.write_all(&0u16.to_be_bytes()).map_err(|e| e.to_string())?;
            s.write_all(&0u16.to_be_bytes()).map_err(|e| e.to_string())?;
            s.flush().map_err(|e| e.to_string())?;
            if f + 1 < frames.len() {
                s.read_exact(&mut [0u8; 10]).map_err(|e| e.to_string())?;
            }
        }
        s.write_all(&[3u8, 0, 0, 0]).map_err(|e| e.to_string())?;
        s.write_all(&10u32.to_be_bytes()).map_err(|e| e.to_string())?;
        s.write_all(b"bench-done").map_err(|e| e.to_string())?;
        s.flush().map_err(|e| e.to_string())?;
        Ok(())
    });

    let stream = std::net::TcpStream::connect(addr)?;
    stream.set_nodelay(true)?;
    let mut session = RfbSession::connect(stream, "")?;
    loop {
        let mut done = false;
        for ev in session.process_next_message()? {
            if let RfbEvent::ServerCutText(t) = ev {
                if t == "bench-done" {
                    done = true;
                }
            }
        }
        if done {
            break;
        }
    }
    srv.join().map_err(|_| "rfb bench thread panic")??;
    Ok(u64::from(session.framebuffer().pixels()[0]))
}

fn compress_sync_flush(comp: &mut Compress, input: &[u8]) -> Vec<u8> {
    let mut out = vec![0u8; input.len() * 2 + 128];
    let mut in_off = 0usize;
    let mut out_off = 0usize;
    while in_off < input.len() {
        let bin = comp.total_in();
        let bout = comp.total_out();
        let _ = comp.compress(&input[in_off..], &mut out[out_off..], FlushCompress::Sync);
        in_off += (comp.total_in() - bin) as usize;
        out_off += (comp.total_out() - bout) as usize;
    }
    let bout = comp.total_out();
    let _ = comp.compress(&[], &mut out[out_off..], FlushCompress::Sync);
    out_off += (comp.total_out() - bout) as usize;
    out.truncate(out_off);
    out
}

fn write_rect_hdr<W: Write>(
    w: &mut W,
    x: u16,
    y: u16,
    rw: u16,
    rh: u16,
    enc: i32,
) -> std::io::Result<()> {
    w.write_all(&x.to_be_bytes())?;
    w.write_all(&y.to_be_bytes())?;
    w.write_all(&rw.to_be_bytes())?;
    w.write_all(&rh.to_be_bytes())?;
    w.write_all(&enc.to_be_bytes())
}

fn deterministic_bytes(rng: &mut SplitMix64, len: usize) -> Vec<u8> {
    let mut out = Vec::with_capacity(len);
    while out.len() < len {
        let bytes = rng.next_u64().to_be_bytes();
        let take = bytes.len().min(len - out.len());
        out.extend_from_slice(&bytes[..take]);
    }
    out
}

fn u32s_to_be_bytes(vals: &[u32]) -> Vec<u8> {
    let mut out = Vec::with_capacity(vals.len() * 4);
    for &v in vals {
        out.extend_from_slice(&v.to_be_bytes());
    }
    out
}

fn sha256_hex(data: &[u8]) -> String {
    let digest = Sha256::digest(data);
    let mut s = String::with_capacity(digest.len() * 2);
    for b in digest {
        s.push_str(&format!("{b:02x}"));
    }
    s
}

fn format_pax_record(key: &str, value: &str) -> String {
    let body = format!(" {key}={value}\n");
    let mut total_len = body.len() + 1;
    loop {
        let rec = format!("{total_len}{body}");
        if rec.len() == total_len {
            return rec;
        }
        total_len = rec.len();
    }
}

fn write_tar_entry(out: &mut Vec<u8>, name: &str, type_flag: u8, mode: u32, link_name: &str, data: &[u8]) {
    let mut hdr = [0u8; 512];
    let nb = name.as_bytes();
    let nlen = nb.len().min(100);
    hdr[..nlen].copy_from_slice(&nb[..nlen]);
    write_octal(&mut hdr[100..108], mode as u64);
    write_octal(&mut hdr[108..116], 0);
    write_octal(&mut hdr[116..124], 0);
    write_octal(&mut hdr[124..136], data.len() as u64);
    write_octal(&mut hdr[136..148], 1_700_000_000);
    hdr[148..156].fill(b' ');
    hdr[156] = type_flag;
    let lb = link_name.as_bytes();
    let llen = lb.len().min(100);
    hdr[157..157 + llen].copy_from_slice(&lb[..llen]);
    hdr[257..263].copy_from_slice(b"ustar\0");
    hdr[263..265].copy_from_slice(b"00");

    let sum: u32 = hdr.iter().map(|&b| u32::from(b)).sum();
    let chk = format!("{sum:06o}\0 ");
    hdr[148..156].copy_from_slice(chk.as_bytes());
    out.extend_from_slice(&hdr);
    if !data.is_empty() {
        out.extend_from_slice(data);
        let rem = data.len() % 512;
        if rem != 0 {
            out.resize(out.len() + (512 - rem), 0);
        }
    }
}

fn write_octal(slot: &mut [u8], value: u64) {
    let width = slot.len() - 1;
    let formatted = format!("{value:0width$o}");
    let bytes = formatted.as_bytes();
    let take = bytes.len().min(width);
    slot[..take].copy_from_slice(&bytes[..take]);
    slot[width] = 0;
}
