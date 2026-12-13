//! RFB wire-format packet builders, version parser, VNCAuth DES, and checked size math.
//!
//! # Examples
//!
//! ```
//! use debianterm_core::rfb::protocol::{checked_rect_byte_len, negotiate_version_minor};
//!
//! assert_eq!(negotiate_version_minor(b"RFB 003.008\n").unwrap(), 8);
//! assert!(checked_rect_byte_len(65_535, 65_535).is_err());
//! ```

use super::types::{
    ENCODING_COPYRECT, ENCODING_DESKTOP_SIZE, ENCODING_EXTENDED_DESKTOP_SIZE, ENCODING_RAW,
    ENCODING_ZLIB,
};
use crate::CoreError;
use cipher::{BlockEncrypt, KeyInit, generic_array::GenericArray};
use des::Des;

/// Default supported encodings ordered by preference for TigerVNC / Xtigervnc.
pub const DEFAULT_ENCODINGS: [i32; 5] = [
    ENCODING_COPYRECT,
    ENCODING_ZLIB,
    ENCODING_RAW,
    ENCODING_EXTENDED_DESKTOP_SIZE,
    ENCODING_DESKTOP_SIZE,
];

/// Parses the server's 12-byte RFB banner (`"RFB MMM.NNN\n"`) and selects minor version `3`, `7`, or `8`.
pub fn negotiate_version_minor(banner: &[u8; 12]) -> Result<u8, CoreError> {
    if !banner.starts_with(b"RFB ") {
        let s = String::from_utf8_lossy(banner);
        return Err(CoreError::InvalidRfbProtocol(format!(
            "not an RFB server banner: {s}"
        )));
    }
    let major = parse_ascii_digits(&banner[4..7]);
    let minor = parse_ascii_digits(&banner[8..11]);
    if major > 3 || minor >= 8 {
        Ok(8)
    } else if minor == 7 {
        Ok(7)
    } else {
        Ok(3)
    }
}

fn parse_ascii_digits(slice: &[u8]) -> u32 {
    std::str::from_utf8(slice)
        .ok()
        .and_then(|s| s.parse::<u32>().ok())
        .unwrap_or(0)
}

/// Encrypts a 16-byte RFB VNCAuth challenge using DES-ECB with bit-reversed key bytes.
#[must_use]
pub fn vnc_auth_encrypt(password: &str, challenge: &[u8; 16]) -> [u8; 16] {
    let mut key = [0u8; 8];
    for (dst, ch) in key.iter_mut().zip(password.chars()) {
        let byte = if u32::from(ch) <= 0xFF {
            ch as u8
        } else {
            b'?'
        };
        // RFB VNCAuth reverses the bit order within each DES key byte.
        *dst = byte.reverse_bits();
    }

    let cipher = Des::new_from_slice(&key).expect("8-byte DES key");
    let mut response = *challenge;
    cipher.encrypt_block(GenericArray::from_mut_slice(&mut response[..8]));
    cipher.encrypt_block(GenericArray::from_mut_slice(&mut response[8..16]));
    response
}

/// Computes `rw * rh * 4` using checked `u32` + `usize` arithmetic to prevent signed overflow.
///
/// Replaces Java's unchecked `rw * rh * 4` signed `int` product which could wrap negative.
pub fn checked_rect_byte_len(rw: u16, rh: u16) -> Result<usize, CoreError> {
    let pixels = u32::from(rw)
        .checked_mul(u32::from(rh))
        .ok_or(CoreError::IntegerOverflow)?;
    let bytes = pixels.checked_mul(4).ok_or(CoreError::IntegerOverflow)?;
    usize::try_from(bytes).map_err(|_| CoreError::IntegerOverflow)
}

/// Encodes `SetPixelFormat` configuring 32-bpp little-endian BGRX (`8:8:8` RGB shifts `16, 8, 0`).
#[must_use]
pub fn encode_set_pixel_format_32bgrx() -> [u8; 20] {
    let mut msg = [0u8; 20];
    msg[0] = 0; // SetPixelFormat
    msg[4] = 32; // bits-per-pixel
    msg[5] = 24; // depth
    msg[6] = 0; // little-endian
    msg[7] = 1; // true-color
    msg[8] = 0;
    msg[9] = 255; // red-max
    msg[10] = 0;
    msg[11] = 255; // green-max
    msg[12] = 0;
    msg[13] = 255; // blue-max
    msg[14] = 16; // red-shift
    msg[15] = 8; // green-shift
    msg[16] = 0; // blue-shift
    msg
}

/// Encodes `SetEncodings` listing supported RFB rectangle encodings.
#[must_use]
pub fn encode_set_encodings(encodings: &[i32]) -> Vec<u8> {
    let count = encodings.len() as u16;
    let mut msg = Vec::with_capacity(4 + encodings.len() * 4);
    msg.push(2);
    msg.push(0);
    msg.extend_from_slice(&count.to_be_bytes());
    for &enc in encodings {
        msg.extend_from_slice(&enc.to_be_bytes());
    }
    msg
}

/// Encodes `FramebufferUpdateRequest`.
#[must_use]
pub fn encode_framebuffer_update_request(
    incremental: bool,
    x: u16,
    y: u16,
    w: u16,
    h: u16,
) -> [u8; 10] {
    let mut msg = [0u8; 10];
    msg[0] = 3;
    msg[1] = u8::from(incremental);
    msg[2..4].copy_from_slice(&x.to_be_bytes());
    msg[4..6].copy_from_slice(&y.to_be_bytes());
    msg[6..8].copy_from_slice(&w.to_be_bytes());
    msg[8..10].copy_from_slice(&h.to_be_bytes());
    msg
}

/// Encodes `PointerEvent`.
#[must_use]
pub fn encode_pointer_event(button_mask: u8, x: u16, y: u16) -> [u8; 6] {
    let mut msg = [0u8; 6];
    msg[0] = 5;
    msg[1] = button_mask;
    msg[2..4].copy_from_slice(&x.to_be_bytes());
    msg[4..6].copy_from_slice(&y.to_be_bytes());
    msg
}

/// Encodes `KeyEvent`.
#[must_use]
pub fn encode_key_event(down: bool, keysym: u32) -> [u8; 8] {
    let mut msg = [0u8; 8];
    msg[0] = 4;
    msg[1] = u8::from(down);
    msg[4..8].copy_from_slice(&keysym.to_be_bytes());
    msg
}

/// Encodes `ClientCutText` converting Unicode characters to ISO-8859-1 bytes.
#[must_use]
pub fn encode_client_cut_text(text: &str) -> Vec<u8> {
    let latin1: Vec<u8> = text
        .chars()
        .map(|c| if u32::from(c) <= 0xFF { c as u8 } else { b'?' })
        .collect();
    let len = latin1.len() as u32;
    let mut msg = Vec::with_capacity(8 + latin1.len());
    msg.push(6);
    msg.extend_from_slice(&[0u8; 3]);
    msg.extend_from_slice(&len.to_be_bytes());
    msg.extend_from_slice(&latin1);
    msg
}

/// Encodes `SetDesktopSize` (message type `251`) for dynamic orientation/screen resizing.
#[must_use]
pub fn encode_set_desktop_size(w: u16, h: u16, screen_id: u32, screen_flags: u32) -> [u8; 24] {
    let mut msg = [0u8; 24];
    msg[0] = 251;
    msg[2..4].copy_from_slice(&w.to_be_bytes());
    msg[4..6].copy_from_slice(&h.to_be_bytes());
    msg[6] = 1; // number of screens
    msg[8..12].copy_from_slice(&screen_id.to_be_bytes());
    msg[16..18].copy_from_slice(&w.to_be_bytes());
    msg[18..20].copy_from_slice(&h.to_be_bytes());
    msg[20..24].copy_from_slice(&screen_flags.to_be_bytes());
    msg
}
