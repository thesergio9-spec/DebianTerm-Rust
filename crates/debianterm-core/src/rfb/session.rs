//! Synchronous RFB 3.3 / 3.7 / 3.8 session state machine over any `Read + Write` stream.
//!
//! # Examples
//!
//! ```no_run
//! use std::net::TcpStream;
//! use debianterm_core::rfb::RfbSession;
//!
//! let stream = TcpStream::connect("127.0.0.1:5901").unwrap();
//! let mut session = RfbSession::connect(stream, "").unwrap();
//! while let Ok(events) = session.process_next_message() {
//!     if events.is_empty() {
//!         break;
//!     }
//! }
//! ```

use super::framebuffer::{FrameRect, Framebuffer, MAX_FB_DIM};
use super::handshake::{
    perform_handshake, read_exact_vec, read_i32, read_u8, read_u16, read_u32, skip_exact,
};
use super::protocol::{
    checked_rect_byte_len, encode_client_cut_text, encode_framebuffer_update_request,
    encode_key_event, encode_pointer_event, encode_set_desktop_size,
};
use super::types::{
    ENCODING_COPYRECT, ENCODING_DESKTOP_SIZE, ENCODING_EXTENDED_DESKTOP_SIZE, ENCODING_RAW,
    ENCODING_ZLIB, RfbEvent, RfbSessionInfo,
};
use crate::CoreError;
use std::io::{Read, Write};

const MAX_ZLIB_RECT_BYTES: usize = 64 * 1024 * 1024;
const MAX_CUT_TEXT_BYTES: usize = 1_048_576;

/// Active RFB client session owning the transport stream and decoded [`Framebuffer`].
#[derive(Debug)]
pub struct RfbSession<S: Read + Write> {
    stream: S,
    fb: Framebuffer,
    info: RfbSessionInfo,
    supports_extended_desktop_size: bool,
    has_primary_screen: bool,
    primary_screen_id: u32,
    primary_screen_flags: u32,
    pending_resize: Option<(u16, u16)>,
    paused: bool,
    deferred_update_pending: bool,
    deferred_need_full: bool,
}

impl<S: Read + Write> RfbSession<S> {
    /// Connects over `stream`, completes RFB handshake + VNCAuth, and requests the first frame.
    pub fn connect(mut stream: S, password: &str) -> Result<Self, CoreError> {
        let (fb, info) = perform_handshake(&mut stream, password)?;
        Ok(Self {
            stream,
            fb,
            info,
            supports_extended_desktop_size: false,
            has_primary_screen: false,
            primary_screen_id: 0,
            primary_screen_flags: 0,
            pending_resize: None,
            paused: false,
            deferred_update_pending: false,
            deferred_need_full: false,
        })
    }

    /// Returns negotiated session metadata.
    #[must_use]
    pub const fn info(&self) -> &RfbSessionInfo {
        &self.info
    }

    /// Returns a read-only reference to the owned [`Framebuffer`].
    #[must_use]
    pub const fn framebuffer(&self) -> &Framebuffer {
        &self.fb
    }

    /// Returns `true` when the server advertised `ExtendedDesktopSize` with a primary screen.
    #[must_use]
    pub const fn supports_desktop_resize(&self) -> bool {
        self.supports_extended_desktop_size && self.has_primary_screen
    }

    /// Pauses or resumes outgoing `FramebufferUpdateRequest` messages while keeping the stream alive.
    pub fn set_paused(&mut self, paused: bool) -> Result<(), CoreError> {
        if self.paused == paused {
            return Ok(());
        }
        self.paused = paused;
        if !paused && self.deferred_update_pending {
            let incremental = !self.deferred_need_full;
            self.deferred_update_pending = false;
            self.deferred_need_full = false;
            let req = encode_framebuffer_update_request(
                incremental,
                0,
                0,
                self.fb.width() as u16,
                self.fb.height() as u16,
            );
            self.stream.write_all(&req)?;
            self.stream.flush()?;
        }
        Ok(())
    }

    /// Sends a mouse pointer event clamped within framebuffer bounds.
    pub fn send_pointer_event(
        &mut self,
        button_mask: u8,
        x: i32,
        y: i32,
    ) -> Result<(), CoreError> {
        let max_x = self.fb.width().saturating_sub(1) as i32;
        let max_y = self.fb.height().saturating_sub(1) as i32;
        let cx = x.clamp(0, max_x) as u16;
        let cy = y.clamp(0, max_y) as u16;
        self.stream
            .write_all(&encode_pointer_event(button_mask, cx, cy))?;
        self.stream.flush()?;
        Ok(())
    }

    /// Sends an X11 keysym key press or release event.
    pub fn send_key_event(&mut self, down: bool, keysym: u32) -> Result<(), CoreError> {
        self.stream.write_all(&encode_key_event(down, keysym))?;
        self.stream.flush()?;
        Ok(())
    }

    /// Sends client clipboard text (`ClientCutText`).
    pub fn send_client_cut_text(&mut self, text: &str) -> Result<(), CoreError> {
        let pkt = encode_client_cut_text(text);
        self.stream.write_all(&pkt)?;
        self.stream.flush()?;
        Ok(())
    }

    /// Requests a live desktop resize (`SetDesktopSize`); defers if server support isn't active yet.
    pub fn request_desktop_resize(&mut self, width: u16, height: u16) -> Result<bool, CoreError> {
        let w = width.clamp(480, 3840);
        let h = height.clamp(480, 3840);
        if !self.supports_desktop_resize() {
            self.pending_resize = Some((w, h));
            return Ok(false);
        }
        self.pending_resize = None;
        if usize::from(w) == self.fb.width() && usize::from(h) == self.fb.height() {
            return Ok(false);
        }
        let pkt =
            encode_set_desktop_size(w, h, self.primary_screen_id, self.primary_screen_flags);
        self.stream.write_all(&pkt)?;
        self.request_next_frame_or_defer(false)?;
        Ok(true)
    }

    /// Forces an immediate non-incremental full framebuffer update request.
    pub fn request_full_update(&mut self) -> Result<(), CoreError> {
        let req = encode_framebuffer_update_request(
            false,
            0,
            0,
            self.fb.width() as u16,
            self.fb.height() as u16,
        );
        self.stream.write_all(&req)?;
        self.stream.flush()?;
        Ok(())
    }

    /// Reads and processes the next RFB server message, returning emitted [`RfbEvent`] items.
    pub fn process_next_message(&mut self) -> Result<Vec<RfbEvent>, CoreError> {
        let mut events = Vec::new();
        let msg_type = read_u8(&mut self.stream)?;
        match msg_type {
            0 => {
                let _pad = read_u8(&mut self.stream)?;
                let num_rects = read_u16(&mut self.stream)?;
                let mut need_full_after_resize = false;

                for _ in 0..num_rects {
                    let rx = read_u16(&mut self.stream)?;
                    let ry = read_u16(&mut self.stream)?;
                    let rw = read_u16(&mut self.stream)?;
                    let rh = read_u16(&mut self.stream)?;
                    let enc = read_i32(&mut self.stream)?;
                    if self.process_rect(rx, ry, rw, rh, enc, &mut events)? {
                        need_full_after_resize = true;
                    }
                }
                self.request_next_frame_or_defer(need_full_after_resize)?;
            }
            1 => {
                let _pad = read_u8(&mut self.stream)?;
                let _first_color = read_u16(&mut self.stream)?;
                let num_colors = read_u16(&mut self.stream)?;
                skip_exact(&mut self.stream, u64::from(num_colors) * 6)?;
            }
            2 => events.push(RfbEvent::Bell),
            3 => {
                let mut pad = [0u8; 3];
                self.stream.read_exact(&mut pad)?;
                let len = read_u32(&mut self.stream)? as usize;
                if len > 0 && len <= MAX_CUT_TEXT_BYTES {
                    let raw = read_exact_vec(&mut self.stream, len)?;
                    let text: String = raw.into_iter().map(char::from).collect();
                    events.push(RfbEvent::ServerCutText(text));
                } else if len > MAX_CUT_TEXT_BYTES {
                    return Err(CoreError::InvalidRfbProtocol(format!(
                        "ServerCutText exceeds safety limit: {len}"
                    )));
                }
            }
            other => {
                return Err(CoreError::InvalidRfbProtocol(format!(
                    "unknown RFB server message type: {other}"
                )));
            }
        }
        Ok(events)
    }

    fn process_rect(
        &mut self,
        rx: u16,
        ry: u16,
        rw: u16,
        rh: u16,
        enc: i32,
        events: &mut Vec<RfbEvent>,
    ) -> Result<bool, CoreError> {
        let rect = FrameRect {
            x: usize::from(rx),
            y: usize::from(ry),
            width: usize::from(rw),
            height: usize::from(rh),
        };
        match enc {
            ENCODING_EXTENDED_DESKTOP_SIZE => {
                if self.handle_extended_desktop_size(ry, rw, rh)? {
                    events.push(RfbEvent::FramebufferResize {
                        width: self.fb.width(),
                        height: self.fb.height(),
                    });
                    return Ok(true);
                }
            }
            ENCODING_DESKTOP_SIZE => {
                if rect.width > 0
                    && rect.height > 0
                    && rect.width <= MAX_FB_DIM
                    && rect.height <= MAX_FB_DIM
                {
                    self.fb.resize(rect.width, rect.height)?;
                    self.info.width = rect.width;
                    self.info.height = rect.height;
                    events.push(RfbEvent::FramebufferResize {
                        width: rect.width,
                        height: rect.height,
                    });
                    return Ok(true);
                }
            }
            ENCODING_RAW => {
                let byte_count = checked_rect_byte_len(rw, rh)?;
                self.stream.read_exact(self.fb.ensure_raw_scratch(byte_count))?;
                self.fb.decode_raw_scratch(rect);
                push_frame_event(rect, events);
            }
            ENCODING_COPYRECT => {
                let src_x = usize::from(read_u16(&mut self.stream)?);
                let src_y = usize::from(read_u16(&mut self.stream)?);
                self.fb.apply_copy_rect(src_x, src_y, rect.x, rect.y, rect.width, rect.height);
                push_frame_event(rect, events);
            }
            ENCODING_ZLIB => {
                let zlib_len = read_u32(&mut self.stream)? as usize;
                if zlib_len > MAX_ZLIB_RECT_BYTES {
                    return Err(CoreError::InvalidRfbProtocol(format!(
                        "zlib rectangle exceeds safety cap: {zlib_len}"
                    )));
                }
                let expected_raw = checked_rect_byte_len(rw, rh)?;
                let stream = &mut self.stream;
                self.fb.inflate_and_decode_zlib_rect(zlib_len, expected_raw, rect, |buf| {
                    Ok(stream.read_exact(buf)?)
                })?;
                push_frame_event(rect, events);
            }
            other => return Err(CoreError::UnsupportedRfbEncoding(other)),
        }
        Ok(false)
    }

    fn handle_extended_desktop_size(
        &mut self,
        ry: u16,
        rw: u16,
        rh: u16,
    ) -> Result<bool, CoreError> {
        let num_screens = read_u8(&mut self.stream)?;
        let mut pad = [0u8; 3];
        self.stream.read_exact(&mut pad)?;
        for idx in 0..num_screens {
            let sid = read_u32(&mut self.stream)?;
            let mut geom = [0u8; 8];
            self.stream.read_exact(&mut geom)?;
            let sflags = read_u32(&mut self.stream)?;
            if idx == 0 {
                self.primary_screen_id = sid;
                self.primary_screen_flags = sflags;
                self.has_primary_screen = true;
            }
        }
        self.supports_extended_desktop_size = true;

        let mut resized = false;
        let w = usize::from(rw);
        let h = usize::from(rh);
        if ry == 0
            && w > 0
            && h > 0
            && w <= MAX_FB_DIM
            && h <= MAX_FB_DIM
            && (w != self.fb.width() || h != self.fb.height())
        {
            self.fb.resize(w, h)?;
            self.info.width = w;
            self.info.height = h;
            resized = true;
        }

        if let Some((pw, ph)) = self.pending_resize.take() {
            if usize::from(pw) != self.fb.width() || usize::from(ph) != self.fb.height() {
                let pkt = encode_set_desktop_size(
                    pw,
                    ph,
                    self.primary_screen_id,
                    self.primary_screen_flags,
                );
                self.stream.write_all(&pkt)?;
                self.stream.flush()?;
            }
        }
        Ok(resized)
    }

    fn request_next_frame_or_defer(&mut self, need_full: bool) -> Result<(), CoreError> {
        if self.paused {
            self.deferred_update_pending = true;
            if need_full {
                self.deferred_need_full = true;
            }
            return Ok(());
        }
        let incremental = !(need_full || self.deferred_need_full);
        self.deferred_need_full = false;
        self.deferred_update_pending = false;
        let req = encode_framebuffer_update_request(
            incremental,
            0,
            0,
            self.fb.width() as u16,
            self.fb.height() as u16,
        );
        self.stream.write_all(&req)?;
        self.stream.flush()?;
        Ok(())
    }
}

fn push_frame_event(rect: FrameRect, events: &mut Vec<RfbEvent>) {
    if rect.width > 0 && rect.height > 0 {
        events.push(RfbEvent::FrameUpdated {
            x: rect.x,
            y: rect.y,
            width: rect.width,
            height: rect.height,
        });
    }
}
