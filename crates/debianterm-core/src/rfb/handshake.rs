//! RFB 3.3 / 3.7 / 3.8 connection handshake, security negotiation, and big-endian wire readers.

use super::framebuffer::Framebuffer;
use super::protocol::{
    DEFAULT_ENCODINGS, encode_framebuffer_update_request, encode_set_encodings,
    encode_set_pixel_format_32bgrx, negotiate_version_minor, vnc_auth_encrypt,
};
use super::types::RfbSessionInfo;
use crate::CoreError;
use std::io::{Read, Write};

const MAX_DESKTOP_NAME_BYTES: usize = 65_536;

/// Executes the full RFB version, security, `ClientInit`, `ServerInit`, and initial setup handshake.
pub(crate) fn perform_handshake<S: Read + Write>(
    stream: &mut S,
    password: &str,
) -> Result<(Framebuffer, RfbSessionInfo), CoreError> {
    let mut banner = [0u8; 12];
    stream.read_exact(&mut banner)?;
    let minor = negotiate_version_minor(&banner)?;
    let reply_ver = format!("RFB 003.{minor:03}\n");
    stream.write_all(reply_ver.as_bytes())?;
    stream.flush()?;

    perform_security_handshake(stream, minor, password)?;

    // ClientInit: shared = 1
    stream.write_all(&[1u8])?;
    stream.flush()?;

    // ServerInit
    let width = usize::from(read_u16(stream)?);
    let height = usize::from(read_u16(stream)?);
    let mut server_pf = [0u8; 16];
    stream.read_exact(&mut server_pf)?;
    let name_len = read_u32(stream)? as usize;
    let desktop_name = if name_len > 0 && name_len <= MAX_DESKTOP_NAME_BYTES {
        let buf = read_exact_vec(stream, name_len)?;
        String::from_utf8_lossy(&buf).into_owned()
    } else if name_len > MAX_DESKTOP_NAME_BYTES {
        if name_len > 16 * 1024 * 1024 {
            return Err(CoreError::InvalidRfbProtocol(format!(
                "desktop name length exceeds limit: {name_len}"
            )));
        }
        skip_exact(stream, u64::try_from(name_len).unwrap_or(0))?;
        "Debian".to_string()
    } else {
        "Debian".to_string()
    };

    let fb = Framebuffer::new(width, height)?;
    stream.write_all(&encode_set_pixel_format_32bgrx())?;
    stream.write_all(&encode_set_encodings(&DEFAULT_ENCODINGS))?;
    let req = encode_framebuffer_update_request(
        false,
        0,
        0,
        u16::try_from(width).unwrap_or(u16::MAX),
        u16::try_from(height).unwrap_or(u16::MAX),
    );
    stream.write_all(&req)?;
    stream.flush()?;

    let info = RfbSessionInfo {
        width,
        height,
        desktop_name,
        protocol_minor: minor,
    };
    Ok((fb, info))
}

fn perform_security_handshake<S: Read + Write>(
    stream: &mut S,
    minor: u8,
    password: &str,
) -> Result<(), CoreError> {
    if minor == 3 {
        let sec_type = read_u32(stream)?;
        match sec_type {
            0 => return Err(CoreError::RfbAuthFailed(read_reason_string(stream)?)),
            1 => return Ok(()),
            2 => {
                let mut challenge = [0u8; 16];
                stream.read_exact(&mut challenge)?;
                stream.write_all(&vnc_auth_encrypt(password, &challenge))?;
                stream.flush()?;
                if read_u32(stream)? != 0 {
                    return Err(CoreError::RfbAuthFailed("VNCAuth rejected".into()));
                }
                return Ok(());
            }
            other => {
                return Err(CoreError::RfbAuthFailed(format!(
                    "unsupported RFB 3.3 security type: {other}"
                )));
            }
        }
    }

    let n_types = read_u8(stream)?;
    if n_types == 0 {
        return Err(CoreError::RfbAuthFailed(read_reason_string(stream)?));
    }
    let offered = read_exact_vec(stream, usize::from(n_types))?;
    let has_none = offered.contains(&1);
    let has_vnc_auth = offered.contains(&2);

    let chosen = if password.is_empty() && has_none {
        1u8
    } else if has_vnc_auth {
        2u8
    } else if has_none {
        1u8
    } else {
        return Err(CoreError::RfbAuthFailed(
            "server offered no supported security type".into(),
        ));
    };

    stream.write_all(&[chosen])?;
    stream.flush()?;
    if chosen == 2 {
        let mut challenge = [0u8; 16];
        stream.read_exact(&mut challenge)?;
        stream.write_all(&vnc_auth_encrypt(password, &challenge))?;
        stream.flush()?;
    }

    let sec_result = read_u32(stream)?;
    if sec_result != 0 {
        if minor >= 8 {
            return Err(CoreError::RfbAuthFailed(read_reason_string(stream)?));
        }
        return Err(CoreError::RfbAuthFailed(format!(
            "VNC authentication failed (code {sec_result})"
        )));
    }
    Ok(())
}

pub(crate) fn read_u8<R: Read>(r: &mut R) -> Result<u8, CoreError> {
    let mut b = [0u8; 1];
    r.read_exact(&mut b)?;
    Ok(b[0])
}

pub(crate) fn read_u16<R: Read>(r: &mut R) -> Result<u16, CoreError> {
    let mut b = [0u8; 2];
    r.read_exact(&mut b)?;
    Ok(u16::from_be_bytes(b))
}

pub(crate) fn read_u32<R: Read>(r: &mut R) -> Result<u32, CoreError> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b)?;
    Ok(u32::from_be_bytes(b))
}

pub(crate) fn read_i32<R: Read>(r: &mut R) -> Result<i32, CoreError> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b)?;
    Ok(i32::from_be_bytes(b))
}

pub(crate) fn read_exact_vec<R: Read>(r: &mut R, len: usize) -> Result<Vec<u8>, CoreError> {
    let mut buf = vec![0u8; len];
    r.read_exact(&mut buf)?;
    Ok(buf)
}

pub(crate) fn skip_exact<R: Read>(r: &mut R, mut rem: u64) -> Result<(), CoreError> {
    let mut scratch = [0u8; 4096];
    while rem > 0 {
        let want = scratch.len().min(rem as usize);
        r.read_exact(&mut scratch[..want])?;
        rem -= want as u64;
    }
    Ok(())
}

fn read_reason_string<R: Read>(r: &mut R) -> Result<String, CoreError> {
    let len = read_u32(r)? as usize;
    if len == 0 {
        return Ok("No details".to_string());
    }
    if len > 4096 {
        let head = read_exact_vec(r, 4096)?;
        skip_exact(r, u64::try_from(len - 4096).unwrap_or(0))?;
        return Ok(String::from_utf8_lossy(&head).into_owned());
    }
    let buf = read_exact_vec(r, len)?;
    Ok(String::from_utf8_lossy(&buf).into_owned())
}
