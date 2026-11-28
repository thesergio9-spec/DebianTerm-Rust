//! Path normalization, traversal defense, safe directory creation, permissions, and hardlink resolution.
//!
//! # Examples
//!
//! ```
//! use debianterm_core::tar::security::normalize_relative_path;
//!
//! assert_eq!(normalize_relative_path("./sub//file.txt").as_deref(), Some("sub/file.txt"));
//! assert_eq!(normalize_relative_path("../escape.txt"), None);
//! ```

use crate::CoreError;
use std::fs::{self, File};
use std::io;
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};

/// Deferred hardlink entry resolved after the tar stream completes.
#[derive(Debug, Clone)]
pub struct PendingHardlink {
    /// Normalized relative destination path inside `dest_root`.
    pub dest_rel_path: String,
    /// Normalized relative target path inside `dest_root`.
    pub target_rel_path: String,
    /// Unix file mode bits from the hardlink header.
    pub mode: u32,
}

/// Normalizes a raw tar entry path into a safe relative path, rejecting `..` components.
///
/// Leading slashes, repeated slashes, and `.` components are stripped. Any `..`
/// segment causes `None` to be returned so path traversal attempts are blocked.
#[must_use]
pub fn normalize_relative_path(raw: &str) -> Option<String> {
    let mut clean = Vec::new();
    for seg in raw.split('/') {
        if seg.is_empty() || seg == "." {
            continue;
        }
        if seg == ".." {
            return None;
        }
        clean.push(seg);
    }
    if clean.is_empty() {
        Some(".".to_string())
    } else {
        Some(clean.join("/"))
    }
}

/// Returns `true` when `path` exists as a symbolic link (without following it).
#[must_use]
pub fn is_symlink(path: &Path) -> bool {
    fs::symlink_metadata(path)
        .map(|meta| meta.file_type().is_symlink())
        .unwrap_or(false)
}

/// Sets Unix permission mode bits on `path`, skipping symbolic links.
pub fn apply_unix_mode(path: &Path, mode: u32) -> Result<(), CoreError> {
    if is_symlink(path) {
        return Ok(());
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(mode))?;
    }
    #[cfg(not(unix))]
    let _ = mode;
    Ok(())
}

/// Creates a symbolic link at `dest_file` pointing to `link_target`.
pub fn create_symlink_safe(link_target: &str, dest_file: &Path) -> Result<(), CoreError> {
    #[cfg(unix)]
    {
        std::os::unix::fs::symlink(link_target, dest_file)?;
        Ok(())
    }
    #[cfg(not(unix))]
    {
        let _ = (link_target, dest_file);
        Err(CoreError::Io(io::Error::new(
            io::ErrorKind::Unsupported,
            "symlinks require Unix platform support",
        )))
    }
}

/// Recursively deletes `target` without ever descending into symbolic link targets.
pub fn delete_recursively_no_follow(target: &Path) -> Result<(), CoreError> {
    let meta = match fs::symlink_metadata(target) {
        Ok(m) => m,
        Err(err) if err.kind() == io::ErrorKind::NotFound => return Ok(()),
        Err(err) => return Err(CoreError::Io(err)),
    };

    if meta.file_type().is_symlink() {
        fs::remove_file(target)?;
        return Ok(());
    }

    if meta.is_dir() {
        for entry in fs::read_dir(target)? {
            let entry = entry?;
            delete_recursively_no_follow(&entry.path())?;
        }
        fs::remove_dir(target)?;
    } else {
        fs::remove_file(target)?;
    }
    Ok(())
}

/// Resolves `rel_path` under `dest_root`, rejecting any existing parent that escapes `root_canonical`.
#[must_use]
pub fn resolve_safe_dest(
    dest_root: &Path,
    root_canonical: &Path,
    rel_path: &str,
) -> Option<PathBuf> {
    if rel_path.is_empty() || rel_path == "." {
        return None;
    }
    let candidate = dest_root.join(rel_path);
    if let Some(parent) = candidate.parent() {
        if fs::symlink_metadata(parent).is_ok() {
            let canon = fs::canonicalize(parent).ok()?;
            if !canon.starts_with(root_canonical) {
                return None;
            }
        }
    }
    Some(candidate)
}

/// Ensures every intermediate parent directory of `dest_file` exists inside `root_canonical`.
///
/// Uses `Path::strip_prefix` and `Path::components` rather than string length slicing,
/// blocking symlink parents that resolve outside `dest_root`.
pub fn ensure_parent_dirs_safe(
    dest_root: &Path,
    root_canonical: &Path,
    dest_file: &Path,
) -> Result<(), CoreError> {
    let Some(parent) = dest_file.parent() else {
        return Ok(());
    };
    if parent == dest_root {
        return Ok(());
    }
    if fs::symlink_metadata(parent).is_ok() {
        let canon = fs::canonicalize(parent)?;
        if !canon.starts_with(root_canonical) {
            return Err(CoreError::PathTraversal(dest_file.display().to_string()));
        }
        return Ok(());
    }

    let rel_parent = parent
        .strip_prefix(dest_root)
        .map_err(|_| CoreError::PathTraversal(dest_file.display().to_string()))?;

    let mut cur = dest_root.to_path_buf();
    for comp in rel_parent.components() {
        let Component::Normal(seg) = comp else {
            continue;
        };
        cur.push(seg);
        if is_symlink(&cur) {
            let sym_canon = fs::canonicalize(&cur)?;
            if !sym_canon.starts_with(root_canonical) {
                return Err(CoreError::PathTraversal(cur.display().to_string()));
            }
        } else {
            match fs::symlink_metadata(&cur) {
                Err(err) if err.kind() == io::ErrorKind::NotFound => {
                    fs::create_dir(&cur)?;
                    apply_unix_mode(&cur, 0o755)?;
                }
                Err(err) => return Err(CoreError::Io(err)),
                Ok(meta) if !meta.is_dir() => {
                    return Err(CoreError::InvalidTarHeader(format!(
                        "parent path conflict (not a directory): {}",
                        cur.display()
                    )));
                }
                Ok(_) => {}
            }
        }
    }
    Ok(())
}

/// Resolves deferred tar hardlinks safely by duplicating target files or re-creating symlinks.
pub fn resolve_pending_hardlinks(
    pending: &[PendingHardlink],
    dest_root: &Path,
    root_canonical: &Path,
    skip_dev_entries: bool,
    cancelled: Option<&AtomicBool>,
    copy_buf: &mut [u8],
) -> Result<u64, CoreError> {
    let mut resolved = 0u64;
    for hl in pending {
        if cancelled.is_some_and(|flag| flag.load(Ordering::Relaxed)) {
            return Err(CoreError::Cancelled);
        }
        if skip_dev_entries && hl.target_rel_path.starts_with("dev/") {
            continue;
        }
        let Some(target_file) = resolve_safe_dest(dest_root, root_canonical, &hl.target_rel_path)
        else {
            continue;
        };
        let Some(link_dest) = resolve_safe_dest(dest_root, root_canonical, &hl.dest_rel_path)
        else {
            continue;
        };
        let Ok(target_meta) = fs::symlink_metadata(&target_file) else {
            continue;
        };

        ensure_parent_dirs_safe(dest_root, root_canonical, &link_dest)?;
        if target_meta.file_type().is_symlink() {
            if let Ok(sym_target) = fs::read_link(&target_file) {
                delete_recursively_no_follow(&link_dest)?;
                create_symlink_safe(&sym_target.to_string_lossy(), &link_dest)?;
                resolved += 1;
            }
            continue;
        }
        if !target_meta.is_file() {
            continue;
        }

        delete_recursively_no_follow(&link_dest)?;
        copy_file_with_buf(&target_file, &link_dest, copy_buf)?;
        apply_unix_mode(&link_dest, (hl.mode & 0o777) | 0o600)?;
        resolved += 1;
    }
    Ok(resolved)
}

fn copy_file_with_buf(src: &Path, dst: &Path, buf: &mut [u8]) -> Result<(), CoreError> {
    let mut reader = File::open(src)?;
    let mut writer = File::create(dst)?;
    loop {
        let n = io::Read::read(&mut reader, buf)?;
        if n == 0 {
            break;
        }
        io::Write::write_all(&mut writer, &buf[..n])?;
    }
    Ok(())
}
