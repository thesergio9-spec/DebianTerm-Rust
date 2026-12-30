//! Sparse block-level file copier for ext4 `.img` container imports.
//!
//! Copies multi-gigabyte sparse `.img` files at native sequential I/O speed while
//! skipping all-zero 64 KiB blocks so sparse holes are preserved on Android F2FS/ext4.
//! 100% Safe Rust (`#![forbid(unsafe_code)]`) with zero external dependencies.

use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Seek, SeekFrom, Write};
use std::path::Path;
use std::time::Instant;

const READ_BUF_SIZE: usize = 2 * 1024 * 1024; // 2 MiB sequential read window
const SPARSE_GRANULARITY: usize = 64 * 1024; // 64 KiB hole detection granularity

/// Statistics returned after a successful sparse copy.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SparseCopyStats {
    pub src_bytes: u64,
    pub written_bytes: u64,
    pub skipped_zero_bytes: u64,
    pub elapsed_ms: u128,
}

/// Fast Safe-Rust zero check using 8-byte word accumulation (auto-vectorizes to NEON/SIMD).
#[inline]
pub fn is_all_zero(slice: &[u8]) -> bool {
    let (chunks, remainder) = slice.as_chunks::<8>();
    for chunk in chunks {
        if u64::from_ne_bytes(*chunk) != 0 {
            return false;
        }
    }
    remainder.iter().all(|&b| b == 0)
}

/// Copies `src_path` to `dst_path` preserving exact virtual length and sparse zero holes.
/// On any I/O error, removes any partially created destination file.
pub fn copy_sparse_file(src_path: &Path, dst_path: &Path) -> io::Result<SparseCopyStats> {
    if src_path == dst_path {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "source and destination paths must differ",
        ));
    }
    if let (Ok(cs), Ok(cd)) = (fs::canonicalize(src_path), fs::canonicalize(dst_path)) {
        if cs == cd {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "source and destination resolve to the same file",
            ));
        }
    }

    let start = Instant::now();
    let mut src = File::open(src_path)?;
    let src_len = src.metadata()?.len();
    if src_len == 0 {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "source image is empty (0 bytes)",
        ));
    }

    if let Some(parent) = dst_path.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent)?;
        }
    }

    let result = copy_sparse_inner(&mut src, dst_path, src_len, start);
    if result.is_err() {
        let _ = fs::remove_file(dst_path);
    }
    result
}

fn copy_sparse_inner(
    src: &mut File,
    dst_path: &Path,
    src_len: u64,
    start: Instant,
) -> io::Result<SparseCopyStats> {
    let mut dst = OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .open(dst_path)?;

    // Pre-allocate virtual length without writing blocks (creates sparse file of exact size).
    dst.set_len(src_len)?;

    let mut buf = vec![0u8; READ_BUF_SIZE];
    let mut offset: u64 = 0;
    let mut written_bytes: u64 = 0;
    let mut skipped_zero_bytes: u64 = 0;
    let mut dst_pos: u64 = 0;

    loop {
        let n = read_full_or_eof(src, &mut buf)?;
        if n == 0 {
            break;
        }
        let data = &buf[..n];

        // Scan in 64 KiB sub-blocks and coalesce contiguous non-zero spans into single writes.
        let mut sub_off: usize = 0;
        let mut run_start: Option<usize> = None;

        while sub_off < n {
            let sub_end = (sub_off + SPARSE_GRANULARITY).min(n);
            let sub = &data[sub_off..sub_end];
            if is_all_zero(sub) {
                if let Some(rs) = run_start.take() {
                    write_span(&mut dst, &mut dst_pos, offset + rs as u64, &data[rs..sub_off])?;
                    written_bytes += (sub_off - rs) as u64;
                }
                skipped_zero_bytes += (sub_end - sub_off) as u64;
            } else if run_start.is_none() {
                run_start = Some(sub_off);
            }
            sub_off = sub_end;
        }

        if let Some(rs) = run_start {
            write_span(&mut dst, &mut dst_pos, offset + rs as u64, &data[rs..n])?;
            written_bytes += (n - rs) as u64;
        }

        offset += n as u64;
    }

    dst.sync_all()?;

    Ok(SparseCopyStats {
        src_bytes: src_len,
        written_bytes,
        skipped_zero_bytes,
        elapsed_ms: start.elapsed().as_millis(),
    })
}

fn read_full_or_eof(reader: &mut File, buf: &mut [u8]) -> io::Result<usize> {
    let mut total = 0usize;
    while total < buf.len() {
        match reader.read(&mut buf[total..]) {
            Ok(0) => break,
            Ok(n) => total += n,
            Err(ref e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e),
        }
    }
    Ok(total)
}

fn write_span(dst: &mut File, dst_pos: &mut u64, target_offset: u64, data: &[u8]) -> io::Result<()> {
    if *dst_pos != target_offset {
        dst.seek(SeekFrom::Start(target_offset))?;
        *dst_pos = target_offset;
    }
    dst.write_all(data)?;
    *dst_pos += data.len() as u64;
    Ok(())
}

pub fn run_copy_sparse(src: &str, dst: &str) -> i32 {
    if src.is_empty() || dst.is_empty() {
        eprintln!("copy-sparse requires --src <path> and --dst <path>");
        return 2;
    }
    match copy_sparse_file(Path::new(src), Path::new(dst)) {
        Ok(st) => {
            println!(
                "COPY_SPARSE_OK src_bytes={} written_bytes={} skipped_zero_bytes={} elapsed_ms={}",
                st.src_bytes, st.written_bytes, st.skipped_zero_bytes, st.elapsed_ms
            );
            0
        }
        Err(e) => {
            eprintln!("copy-sparse error: {e}");
            if e.raw_os_error() == Some(28) {
                // ENOSPC
                28
            } else {
                1
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn unique_tmp_dir(tag: &str) -> std::path::PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos();
        let dir = std::env::temp_dir().join(format!("dt_sparse_{tag}_{}_{nanos}", std::process::id()));
        fs::create_dir_all(&dir).expect("create temp dir");
        dir
    }

    #[test]
    fn is_all_zero_handles_aligned_and_tail_bytes() {
        assert!(is_all_zero(&[]));
        assert!(is_all_zero(&[0u8; 7]));
        assert!(is_all_zero(&[0u8; 1024]));
        let mut buf = vec![0u8; 67];
        buf[0] = 1;
        assert!(!is_all_zero(&buf));
        buf[0] = 0;
        buf[66] = 0x80;
        assert!(!is_all_zero(&buf));
    }

    #[test]
    fn copy_sparse_preserves_exact_bytes_and_skips_holes() {
        let dir = unique_tmp_dir("roundtrip");
        let src = dir.join("src.img");
        let dst = dir.join("dst.img");

        // Build a 4 MiB + 13 bytes sparse file with 3 small non-zero islands.
        let total_len: u64 = 4 * 1024 * 1024 + 13;
        {
            let mut f = File::create(&src).expect("create src");
            f.set_len(total_len).expect("set_len");
            f.seek(SeekFrom::Start(0)).unwrap();
            f.write_all(b"EXT4_HEADER_TEST").unwrap();
            f.seek(SeekFrom::Start(1024 * 1024 + 512)).unwrap();
            f.write_all(b"MIDDLE_PAYLOAD_1234567890").unwrap();
            f.seek(SeekFrom::Start(total_len - 13)).unwrap();
            f.write_all(b"TAIL_END_MARK").unwrap();
            f.sync_all().unwrap();
        }

        let stats = copy_sparse_file(&src, &dst).expect("copy_sparse_file");
        assert_eq!(stats.src_bytes, total_len);
        assert!(stats.skipped_zero_bytes >= 3 * 1024 * 1024);
        assert!(stats.written_bytes <= 256 * 1024);

        let src_data = fs::read(&src).expect("read src");
        let dst_data = fs::read(&dst).expect("read dst");
        assert_eq!(src_data, dst_data);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn copy_sparse_rejects_same_source_and_destination() {
        let dir = unique_tmp_dir("same");
        let img = dir.join("same.img");
        fs::write(&img, b"abc").unwrap();
        let err = copy_sparse_file(&img, &img).unwrap_err();
        assert_eq!(err.kind(), io::ErrorKind::InvalidInput);
        let _ = fs::remove_dir_all(&dir);
    }
}
