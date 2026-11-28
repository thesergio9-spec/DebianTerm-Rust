//! Streaming USTAR / GNU-LongName / POSIX PAX tar and `.tar.xz` extractor.
//!
//! # Examples
//!
//! ```
//! use debianterm_core::tar::{ExtractOptions, delete_recursively_no_follow, extract_tar};
//!
//! let dir = tempfile::tempdir().unwrap();
//! let empty_tar = vec![0u8; 1024];
//! let stats = extract_tar(&empty_tar[..], dir.path(), ExtractOptions::default(), None, None).unwrap();
//! assert_eq!(stats.entries_extracted, 0);
//! delete_recursively_no_follow(dir.path()).unwrap();
//! ```

pub mod header;
pub mod security;

pub use security::delete_recursively_no_follow;

use crate::CoreError;
use header::{
    BLOCK_SIZE, EntryType, is_all_zero, padding_for, parse_header_block, parse_pax_records,
};
use lzma_rust2::XzReader;
use security::{
    PendingHardlink, apply_unix_mode, create_symlink_safe, ensure_parent_dirs_safe,
    normalize_relative_path, resolve_pending_hardlinks, resolve_safe_dest,
};
use std::collections::HashMap;
use std::fs::{self, File};
use std::io::{self, BufReader, BufWriter, Read, Write};
use std::path::Path;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::time::Instant;

/// Options controlling streaming tar extraction behavior.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ExtractOptions {
    /// Skip `dev/*` entries and character/block/FIFO special nodes (required for PRoot).
    pub skip_dev_entries: bool,
}

impl Default for ExtractOptions {
    fn default() -> Self {
        Self {
            skip_dev_entries: true,
        }
    }
}

/// Summary statistics returned after extracting an archive.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ExtractStats {
    /// Number of filesystem entries extracted (including resolved hardlinks).
    pub entries_extracted: u64,
    /// Total input bytes read from the stream (compressed bytes for `.tar.xz`).
    pub bytes_read: u64,
}

struct CountingReader<R> {
    inner: R,
    bytes: Arc<AtomicU64>,
}

impl<R: Read> Read for CountingReader<R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let n = self.inner.read(buf)?;
        if n > 0 {
            self.bytes.fetch_add(n as u64, Ordering::Relaxed);
        }
        Ok(n)
    }
}

/// Extracts a `.tar.xz` file from disk into `dest_root` using pure-Rust `lzma_rust2::XzReader`.
pub fn extract_tar_xz_file(
    tar_xz_path: &Path,
    dest_root: &Path,
    options: ExtractOptions,
    cancelled: Option<&AtomicBool>,
    progress: Option<&mut dyn FnMut(u64, u64)>,
) -> Result<ExtractStats, CoreError> {
    let file = File::open(tar_xz_path)?;
    let reader = BufReader::with_capacity(65_536, file);
    extract_tar_xz(reader, dest_root, options, cancelled, progress)
}

/// Extracts a `.tar.xz` stream into `dest_root`, tracking compressed bytes read.
pub fn extract_tar_xz<R: Read>(
    xz_stream: R,
    dest_root: &Path,
    options: ExtractOptions,
    cancelled: Option<&AtomicBool>,
    progress: Option<&mut dyn FnMut(u64, u64)>,
) -> Result<ExtractStats, CoreError> {
    let compressed_bytes = Arc::new(AtomicU64::new(0));
    let counting = CountingReader {
        inner: xz_stream,
        bytes: Arc::clone(&compressed_bytes),
    };
    let xz = XzReader::new(counting, true);
    let mut stats = extract_tar_with_counter(
        xz,
        dest_root,
        options,
        cancelled,
        progress,
        Some(&compressed_bytes),
    )?;
    stats.bytes_read = compressed_bytes.load(Ordering::Relaxed);
    Ok(stats)
}

/// Extracts an uncompressed tar stream into `dest_root`.
pub fn extract_tar<R: Read>(
    tar_stream: R,
    dest_root: &Path,
    options: ExtractOptions,
    cancelled: Option<&AtomicBool>,
    progress: Option<&mut dyn FnMut(u64, u64)>,
) -> Result<ExtractStats, CoreError> {
    extract_tar_with_counter(tar_stream, dest_root, options, cancelled, progress, None)
}

fn extract_tar_with_counter<R: Read>(
    tar_stream: R,
    dest_root: &Path,
    options: ExtractOptions,
    cancelled: Option<&AtomicBool>,
    mut progress: Option<&mut dyn FnMut(u64, u64)>,
    override_counter: Option<&Arc<AtomicU64>>,
) -> Result<ExtractStats, CoreError> {
    fs::create_dir_all(dest_root)?;
    let root_canonical = fs::canonicalize(dest_root)?;

    let tar_bytes = Arc::new(AtomicU64::new(0));
    let mut reader = CountingReader {
        inner: tar_stream,
        bytes: Arc::clone(&tar_bytes),
    };
    let mut header_buf = [0u8; BLOCK_SIZE];
    let mut copy_buf = vec![0u8; 65_536];
    let mut consecutive_zeros = 0u8;
    let mut entries_extracted = 0u64;
    let mut last_progress = Instant::now();

    let mut next_long_name: Option<String> = None;
    let mut next_long_link: Option<String> = None;
    let mut global_pax: HashMap<String, String> = HashMap::new();
    let mut next_pax: HashMap<String, String> = HashMap::new();
    let mut pending_hardlinks: Vec<PendingHardlink> = Vec::new();

    while !cancelled.is_some_and(|c| c.load(Ordering::Relaxed)) {
        if !read_fully_or_eof(&mut reader, &mut header_buf)? {
            break;
        }
        if is_all_zero(&header_buf) {
            consecutive_zeros += 1;
            if consecutive_zeros >= 2 {
                break;
            }
            continue;
        }
        consecutive_zeros = 0;

        let mut parsed = parse_header_block(&header_buf)
            .ok_or_else(|| CoreError::InvalidTarHeader("invalid numeric header field".into()))?;

        match parsed.entry_type {
            EntryType::GnuLongName => {
                next_long_name = Some(read_bounded_text(&mut reader, parsed.size, 65_536)?);
                skip_exactly(&mut reader, padding_for(parsed.size))?;
                continue;
            }
            EntryType::GnuLongLink => {
                next_long_link = Some(read_bounded_text(&mut reader, parsed.size, 65_536)?);
                skip_exactly(&mut reader, padding_for(parsed.size))?;
                continue;
            }
            EntryType::PaxExtended => {
                let raw = read_bounded_bytes(&mut reader, parsed.size, 262_144)?;
                skip_exactly(&mut reader, padding_for(parsed.size))?;
                parse_pax_records(&raw, &mut next_pax);
                continue;
            }
            EntryType::PaxGlobal => {
                let raw = read_bounded_bytes(&mut reader, parsed.size, 262_144)?;
                skip_exactly(&mut reader, padding_for(parsed.size))?;
                parse_pax_records(&raw, &mut global_pax);
                continue;
            }
            _ => {}
        }

        if let Some(p) = next_pax.get("path").or_else(|| global_pax.get("path")) {
            parsed.name = p.clone();
        }
        if let Some(lp) = next_pax
            .get("linkpath")
            .or_else(|| global_pax.get("linkpath"))
        {
            parsed.link_name = lp.clone();
        }
        if parsed.entry_type != EntryType::Directory {
            if let Some(sz_str) = next_pax.get("size").or_else(|| global_pax.get("size")) {
                if let Ok(sz) = sz_str.trim().parse::<u64>() {
                    parsed.size = sz;
                }
            }
        }
        if let Some(ln) = next_long_name.take() {
            parsed.name = ln;
        }
        if let Some(ll) = next_long_link.take() {
            parsed.link_name = ll;
        }
        next_pax.clear();

        let Some(rel_path) = normalize_relative_path(&parsed.name) else {
            skip_exactly(&mut reader, parsed.size + padding_for(parsed.size))?;
            continue;
        };
        let skip_dev = options.skip_dev_entries && rel_path.starts_with("dev/");
        if rel_path == "." || skip_dev || parsed.entry_type.is_special_node() {
            skip_exactly(&mut reader, parsed.size + padding_for(parsed.size))?;
            continue;
        }

        let Some(dest_file) = resolve_safe_dest(dest_root, &root_canonical, &rel_path) else {
            skip_exactly(&mut reader, parsed.size + padding_for(parsed.size))?;
            continue;
        };

        match parsed.entry_type {
            EntryType::Directory => {
                ensure_parent_dirs_safe(dest_root, &root_canonical, &dest_file)?;
                if !security::is_symlink(&dest_file) {
                    if let Ok(meta) = fs::symlink_metadata(&dest_file) {
                        if meta.is_file() {
                            fs::remove_file(&dest_file)?;
                        }
                    }
                    fs::create_dir_all(&dest_file)?;
                    apply_unix_mode(&dest_file, (parsed.mode & 0o777) | 0o700)?;
                }
                skip_exactly(&mut reader, parsed.size + padding_for(parsed.size))?;
                entries_extracted += 1;
            }
            EntryType::Regular => {
                ensure_parent_dirs_safe(dest_root, &root_canonical, &dest_file)?;
                delete_recursively_no_follow(&dest_file)?;
                let out_file = File::create(&dest_file)?;
                let mut writer = BufWriter::with_capacity(65_536, out_file);
                let mut remaining = parsed.size;
                while remaining > 0 {
                    if cancelled.is_some_and(|c| c.load(Ordering::Relaxed)) {
                        return Err(CoreError::Cancelled);
                    }
                    let want = copy_buf.len().min(remaining as usize);
                    let n = reader.read(&mut copy_buf[..want])?;
                    if n == 0 {
                        return Err(CoreError::InvalidTarHeader(format!(
                            "unexpected EOF in entry: {rel_path}"
                        )));
                    }
                    writer.write_all(&copy_buf[..n])?;
                    remaining -= n as u64;
                }
                writer.flush()?;
                skip_exactly(&mut reader, padding_for(parsed.size))?;
                apply_unix_mode(&dest_file, (parsed.mode & 0o777) | 0o600)?;
                entries_extracted += 1;
            }
            EntryType::Symlink => {
                ensure_parent_dirs_safe(dest_root, &root_canonical, &dest_file)?;
                delete_recursively_no_follow(&dest_file)?;
                create_symlink_safe(&parsed.link_name, &dest_file)?;
                skip_exactly(&mut reader, parsed.size + padding_for(parsed.size))?;
                entries_extracted += 1;
            }
            EntryType::Hardlink => {
                if let Some(target_rel) = normalize_relative_path(&parsed.link_name) {
                    if target_rel != "." {
                        pending_hardlinks.push(PendingHardlink {
                            dest_rel_path: rel_path,
                            target_rel_path: target_rel,
                            mode: parsed.mode,
                        });
                    }
                }
                skip_exactly(&mut reader, parsed.size + padding_for(parsed.size))?;
            }
            _ => {
                skip_exactly(&mut reader, parsed.size + padding_for(parsed.size))?;
            }
        }

        if let Some(cb) = progress.as_mut() {
            if last_progress.elapsed().as_millis() >= 250 {
                last_progress = Instant::now();
                let bytes = override_counter
                    .map_or_else(|| tar_bytes.load(Ordering::Relaxed), |c| c.load(Ordering::Relaxed));
                cb(entries_extracted, bytes);
            }
        }
    }

    if cancelled.is_some_and(|c| c.load(Ordering::Relaxed)) {
        return Err(CoreError::Cancelled);
    }

    entries_extracted += resolve_pending_hardlinks(
        &pending_hardlinks,
        dest_root,
        &root_canonical,
        options.skip_dev_entries,
        cancelled,
        &mut copy_buf,
    )?;

    let final_bytes = override_counter
        .map_or_else(|| tar_bytes.load(Ordering::Relaxed), |c| c.load(Ordering::Relaxed));
    if let Some(cb) = progress.as_mut() {
        cb(entries_extracted, final_bytes);
    }

    Ok(ExtractStats {
        entries_extracted,
        bytes_read: final_bytes,
    })
}

fn read_fully_or_eof<R: Read>(reader: &mut R, dst: &mut [u8]) -> io::Result<bool> {
    let mut off = 0usize;
    while off < dst.len() {
        let n = reader.read(&mut dst[off..])?;
        if n == 0 {
            return Ok(false);
        }
        off += n;
    }
    Ok(true)
}

fn read_bounded_bytes<R: Read>(
    reader: &mut R,
    size: u64,
    max_bytes: usize,
) -> Result<Vec<u8>, CoreError> {
    let cap = size.min(max_bytes as u64) as usize;
    let mut buf = vec![0u8; cap];
    let mut off = 0usize;
    while off < cap {
        let n = reader.read(&mut buf[off..])?;
        if n == 0 {
            if size <= max_bytes as u64 {
                return Err(CoreError::InvalidTarHeader(
                    "unexpected EOF reading tar metadata".into(),
                ));
            }
            break;
        }
        off += n;
    }
    buf.truncate(off);
    if size > off as u64 {
        skip_exactly(reader, size - off as u64)?;
    }
    Ok(buf)
}

fn read_bounded_text<R: Read>(
    reader: &mut R,
    size: u64,
    max_bytes: usize,
) -> Result<String, CoreError> {
    let mut raw = read_bounded_bytes(reader, size, max_bytes)?;
    while raw.last() == Some(&0) {
        raw.pop();
    }
    Ok(String::from_utf8_lossy(&raw).into_owned())
}

fn skip_exactly<R: Read>(reader: &mut R, mut rem: u64) -> io::Result<()> {
    let mut discard = [0u8; 4096];
    while rem > 0 {
        let want = discard.len().min(rem as usize);
        let n = reader.read(&mut discard[..want])?;
        if n == 0 {
            return Ok(());
        }
        rem -= n as u64;
    }
    Ok(())
}
