//! USTAR, GNU LongName/LongLink, GNU base-256 numeric, and POSIX PAX metadata parsing.
//!
//! # Examples
//!
//! ```
//! use debianterm_core::tar::header::{padding_for, parse_numeric_field};
//!
//! assert_eq!(parse_numeric_field(b"0000644\0"), Some(0o644));
//! assert_eq!(padding_for(513), 511);
//! ```

use std::collections::HashMap;

/// Size in bytes of every tar header and data-padding block.
pub const BLOCK_SIZE: usize = 512;

/// Parsed entry type flag from byte 156 of a 512-byte tar header block.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EntryType {
    /// Regular file (`'0'` or `0x00`).
    Regular,
    /// Hardlink (`'1'`).
    Hardlink,
    /// Symbolic link (`'2'`).
    Symlink,
    /// Character device node (`'3'`).
    CharDevice,
    /// Block device node (`'4'`).
    BlockDevice,
    /// Directory (`'5'`).
    Directory,
    /// FIFO named pipe (`'6'`).
    Fifo,
    /// GNU long path override (`'L'`).
    GnuLongName,
    /// GNU long linkname override (`'K'`).
    GnuLongLink,
    /// Per-entry POSIX PAX extended header (`'x'`).
    PaxExtended,
    /// Global POSIX PAX extended header (`'g'`).
    PaxGlobal,
    /// Any other vendor/metadata type flag (`'V'`, `'D'`, `'M'`, etc.).
    Other(u8),
}

impl EntryType {
    /// Decodes raw byte 156 of a tar header into [`EntryType`].
    #[must_use]
    pub const fn from_raw(raw: u8) -> Self {
        match raw {
            0 | b'0' => Self::Regular,
            b'1' => Self::Hardlink,
            b'2' => Self::Symlink,
            b'3' => Self::CharDevice,
            b'4' => Self::BlockDevice,
            b'5' => Self::Directory,
            b'6' => Self::Fifo,
            b'L' => Self::GnuLongName,
            b'K' => Self::GnuLongLink,
            b'x' => Self::PaxExtended,
            b'g' => Self::PaxGlobal,
            other => Self::Other(other),
        }
    }

    /// Returns `true` for special device/FIFO entries that PRoot/Android must skip.
    #[must_use]
    pub const fn is_special_node(self) -> bool {
        matches!(self, Self::CharDevice | Self::BlockDevice | Self::Fifo)
    }
}

/// Decoded fields from a single 512-byte tar header block.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TarHeader {
    /// Entry path assembled from USTAR prefix + name.
    pub name: String,
    /// Link target name (for symlinks and hardlinks).
    pub link_name: String,
    /// Entry type flag.
    pub entry_type: EntryType,
    /// Unix file permissions mode bits.
    pub mode: u32,
    /// Payload size in bytes.
    pub size: u64,
}

/// Checks whether a 512-byte tar block is completely zero-filled using 64-bit chunks.
#[must_use]
pub fn is_all_zero(block: &[u8; BLOCK_SIZE]) -> bool {
    block
        .as_chunks::<8>()
        .0
        .iter()
        .all(|&c| u64::from_ne_bytes(c) == 0)
}

/// Returns `true` when the block carries the `"ustar"` magic signature at offset 257.
#[must_use]
pub fn has_ustar_magic(header: &[u8; BLOCK_SIZE]) -> bool {
    &header[257..262] == b"ustar"
}

/// Extracts a NUL-terminated UTF-8 string (lossy on invalid bytes) from a fixed tar header slice.
#[must_use]
pub fn parse_header_string(field: &[u8]) -> String {
    let end = field.iter().position(|&b| b == 0).unwrap_or(field.len());
    String::from_utf8_lossy(&field[..end]).into_owned()
}

/// Parses an ASCII octal or GNU base-256 numeric tar header field.
///
/// Stops at the first NUL byte in ASCII octal mode rather than scanning trailing NULs,
/// avoiding corrupt reads when metadata follows an embedded NUL. Returns `None` on
/// negative base-256 values, invalid octal digits, or `u64` overflow.
#[must_use]
pub fn parse_numeric_field(field: &[u8]) -> Option<u64> {
    if field.is_empty() {
        return Some(0);
    }
    if (field[0] & 0x80) != 0 {
        let negative = (field[0] & 0x40) != 0;
        if negative {
            return None;
        }
        let mut val = u64::from(field[0] & 0x3f);
        for &b in &field[1..] {
            if (val >> 56) != 0 {
                return None;
            }
            val = (val << 8) | u64::from(b);
        }
        return Some(val);
    }

    let first_non_pad = field.iter().position(|&b| b != b' ' && b != 0);
    let Some(start) = first_non_pad else {
        return Some(0);
    };
    let rest = &field[start..];
    let nul_pos = rest.iter().position(|&b| b == 0).unwrap_or(rest.len());
    let mut trimmed = &rest[..nul_pos];
    while let Some(&b' ') = trimmed.last() {
        trimmed = &trimmed[..trimmed.len() - 1];
    }
    if trimmed.is_empty() {
        return Some(0);
    }

    let mut result = 0u64;
    for &c in trimmed {
        if !(b'0'..=b'7').contains(&c) {
            return None;
        }
        result = result.checked_mul(8)?.checked_add(u64::from(c - b'0'))?;
    }
    Some(result)
}

/// Parses a 512-byte tar header block into [`TarHeader`].
#[must_use]
pub fn parse_header_block(header: &[u8; BLOCK_SIZE]) -> Option<TarHeader> {
    let entry_type = EntryType::from_raw(header[156]);
    let size = parse_numeric_field(&header[124..136])?;

    let mut name = parse_header_string(&header[0..100]);
    if has_ustar_magic(header) {
        let prefix = parse_header_string(&header[345..500]);
        if !prefix.is_empty() {
            name = if name.is_empty() {
                prefix
            } else {
                format!("{prefix}/{name}")
            };
        }
    }

    let link_name = parse_header_string(&header[157..257]);
    let mode = parse_numeric_field(&header[100..108])
        .map(|m| (m & 0o7777) as u32)
        .unwrap_or(0o644);

    Some(TarHeader {
        name,
        link_name,
        entry_type,
        mode,
        size,
    })
}

/// Parses POSIX PAX extended header records (`<byte-len> <key>=<value>\n`) into `out`.
///
/// Uses the POSIX decimal `<byte-len>` prefix to slice records safely even when values
/// contain embedded newlines, falling back to newline scanning only if malformed.
pub fn parse_pax_records(raw: &[u8], out: &mut HashMap<String, String>) {
    let mut pos = 0usize;
    while pos < raw.len() {
        let Some(sp_rel) = raw[pos..].iter().position(|&b| b == b' ') else {
            break;
        };
        let sp = pos + sp_rel;
        if sp_rel == 0 {
            break;
        }

        let len_str = std::str::from_utf8(&raw[pos..sp]).ok();
        let rec_len = len_str.and_then(|s| s.parse::<usize>().ok());

        let record_end = match rec_len {
            Some(len) if len > sp_rel + 2 && pos.saturating_add(len) <= raw.len() => {
                let candidate_end = pos + len;
                if raw[candidate_end - 1] == b'\n' {
                    candidate_end
                } else {
                    match raw[sp + 1..].iter().position(|&b| b == b'\n') {
                        Some(nl) => sp + 1 + nl + 1,
                        None => break,
                    }
                }
            }
            _ => match raw[sp + 1..].iter().position(|&b| b == b'\n') {
                Some(nl) => sp + 1 + nl + 1,
                None => break,
            },
        };

        let body = &raw[sp + 1..record_end - 1];
        if let Some(eq_rel) = body.iter().position(|&b| b == b'=') {
            let key = String::from_utf8_lossy(&body[..eq_rel]).into_owned();
            let val = String::from_utf8_lossy(&body[eq_rel + 1..]).into_owned();
            out.insert(key, val);
        }
        pos = record_end;
    }
}

/// Computes the 512-byte alignment padding required after `size` payload bytes.
#[must_use]
pub const fn padding_for(size: u64) -> u64 {
    let rem = size % (BLOCK_SIZE as u64);
    if rem == 0 {
        0
    } else {
        (BLOCK_SIZE as u64) - rem
    }
}
