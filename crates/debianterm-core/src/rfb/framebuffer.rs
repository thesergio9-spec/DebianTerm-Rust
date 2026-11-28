//! Owned ARGB framebuffer with persistent RFB Zlib decompression, BGRX decoding, and CopyRect.
//!
//! # Examples
//!
//! ```
//! use debianterm_core::rfb::{FrameRect, Framebuffer};
//!
//! let mut fb = Framebuffer::new(4, 4).unwrap();
//! let mut bgrx = [0u8; 16];
//! for px in bgrx.chunks_exact_mut(4) {
//!     px[2] = 0xFF; // Red
//! }
//! fb.decode_bgrx_rect(&bgrx, FrameRect { x: 0, y: 0, width: 2, height: 2 });
//! assert_eq!(fb.pixels()[0], 0xFFFF_0000);
//! ```

use crate::CoreError;
use flate2::{Decompress, FlushDecompress, Status};

const DEFAULT_BG_PIXEL: u32 = 0xFF0D_1117;
/// Maximum allowed framebuffer dimension on either axis.
pub const MAX_FB_DIM: usize = 8192;

/// Rectangle coordinates and dimensions inside a framebuffer.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FrameRect {
    /// Destination X coordinate in pixels.
    pub x: usize,
    /// Destination Y coordinate in pixels.
    pub y: usize,
    /// Rectangle width in pixels.
    pub width: usize,
    /// Rectangle height in pixels.
    pub height: usize,
}

/// Owned `ARGB_8888` framebuffer state and persistent Zlib stream for an RFB connection.
#[derive(Debug)]
pub struct Framebuffer {
    width: usize,
    height: usize,
    pixels: Vec<u32>,
    zlib: Decompress,
    raw_scratch: Vec<u8>,
    zlib_comp_scratch: Vec<u8>,
    zlib_decomp_scratch: Vec<u8>,
}

impl Framebuffer {
    /// Creates a new framebuffer initialized to `#FF0D1117` with persistent Zlib state.
    pub fn new(width: usize, height: usize) -> Result<Self, CoreError> {
        if width == 0 || height == 0 || width > MAX_FB_DIM || height > MAX_FB_DIM {
            return Err(CoreError::InvalidDimensions {
                width: width as u32,
                height: height as u32,
            });
        }
        Ok(Self {
            width,
            height,
            pixels: vec![DEFAULT_BG_PIXEL; width * height],
            zlib: Decompress::new(true),
            raw_scratch: Vec::with_capacity(65_536),
            zlib_comp_scratch: Vec::with_capacity(65_536),
            zlib_decomp_scratch: Vec::with_capacity(65_536),
        })
    }

    /// Returns the framebuffer width in pixels.
    #[must_use]
    pub const fn width(&self) -> usize {
        self.width
    }

    /// Returns the framebuffer height in pixels.
    #[must_use]
    pub const fn height(&self) -> usize {
        self.height
    }

    /// Returns an immutable slice of `ARGB_8888` framebuffer pixels.
    #[must_use]
    pub fn pixels(&self) -> &[u32] {
        &self.pixels
    }

    /// Overwrites framebuffer pixels from `src` up to the minimum slice length.
    pub fn copy_from_slice(&mut self, src: &[u32]) {
        let len = self.pixels.len().min(src.len());
        self.pixels[..len].copy_from_slice(&src[..len]);
    }

    /// Resizes the backing pixel buffer, clearing pixels to `#FF0D1117`.
    pub fn resize(&mut self, width: usize, height: usize) -> Result<(), CoreError> {
        if width == 0 || height == 0 || width > MAX_FB_DIM || height > MAX_FB_DIM {
            return Err(CoreError::InvalidDimensions {
                width: width as u32,
                height: height as u32,
            });
        }
        self.width = width;
        self.height = height;
        self.pixels.resize(width * height, DEFAULT_BG_PIXEL);
        self.pixels.fill(DEFAULT_BG_PIXEL);
        Ok(())
    }

    /// Returns mutable access to a scratch buffer sized to `len` bytes without zero-reinitializing.
    pub fn ensure_raw_scratch(&mut self, len: usize) -> &mut [u8] {
        if self.raw_scratch.len() < len {
            self.raw_scratch.resize(len, 0);
        }
        &mut self.raw_scratch[..len]
    }

    /// Decodes a `rect.width * rect.height` 32-bpp BGRX byte buffer into the framebuffer.
    ///
    /// Pre-clips the destination rectangle against `(width, height)` before entering
    /// the inner loop so LLVM can auto-vectorize contiguous row conversions with zero
    /// per-pixel bounds checks.
    pub fn decode_bgrx_rect(&mut self, src: &[u8], rect: FrameRect) {
        decode_bgrx_into_argb(src, &mut self.pixels, self.width, self.height, rect);
    }

    /// Copies a `rw * rh` region inside the framebuffer from `(src_x, src_y)` to `(dst_x, dst_y)`.
    ///
    /// Iterates bottom-to-top when `dst_y > src_y` and uses `copy_within` per row so
    /// overlapping vertical and horizontal moves remain exact.
    pub fn apply_copy_rect(
        &mut self,
        src_x: usize,
        src_y: usize,
        dst_x: usize,
        dst_y: usize,
        rw: usize,
        rh: usize,
    ) {
        if rw == 0 || rh == 0 {
            return;
        }
        let fb_w = self.width;
        let fb_h = self.height;
        if src_x + rw > fb_w || src_y + rh > fb_h || dst_x + rw > fb_w || dst_y + rh > fb_h {
            return;
        }

        if dst_y > src_y {
            for row in (0..rh).rev() {
                let src_start = (src_y + row) * fb_w + src_x;
                let dst_start = (dst_y + row) * fb_w + dst_x;
                self.pixels.copy_within(src_start..src_start + rw, dst_start);
            }
        } else {
            for row in 0..rh {
                let src_start = (src_y + row) * fb_w + src_x;
                let dst_start = (dst_y + row) * fb_w + dst_x;
                self.pixels.copy_within(src_start..src_start + rw, dst_start);
            }
        }
    }

    /// Reads `zlib_len` compressed bytes, inflates them using the persistent Zlib stream, and decodes BGRX.
    pub fn inflate_and_decode_zlib_rect<F>(
        &mut self,
        zlib_len: usize,
        expected_raw: usize,
        rect: FrameRect,
        mut fill_compressed: F,
    ) -> Result<(), CoreError>
    where
        F: FnMut(&mut [u8]) -> Result<(), CoreError>,
    {
        if self.zlib_comp_scratch.len() < zlib_len {
            self.zlib_comp_scratch.resize(zlib_len, 0);
        }
        fill_compressed(&mut self.zlib_comp_scratch[..zlib_len])?;
        self.inflate_exact_internal(zlib_len, expected_raw)?;
        let raw = std::mem::take(&mut self.zlib_decomp_scratch);
        self.decode_bgrx_rect(&raw[..expected_raw], rect);
        self.zlib_decomp_scratch = raw;
        Ok(())
    }

    /// Decodes the reusable `raw_scratch` buffer directly at `rect`.
    pub fn decode_raw_scratch(&mut self, rect: FrameRect) {
        let scratch = std::mem::take(&mut self.raw_scratch);
        self.decode_bgrx_rect(&scratch, rect);
        self.raw_scratch = scratch;
    }

    /// Public helper to inflate `compressed` into `zlib_decomp_scratch` across calls.
    pub fn inflate_exact(&mut self, compressed: &[u8], expected_len: usize) -> Result<&[u8], CoreError> {
        if self.zlib_comp_scratch.len() < compressed.len() {
            self.zlib_comp_scratch.resize(compressed.len(), 0);
        }
        self.zlib_comp_scratch[..compressed.len()].copy_from_slice(compressed);
        self.inflate_exact_internal(compressed.len(), expected_len)?;
        Ok(&self.zlib_decomp_scratch[..expected_len])
    }

    fn inflate_exact_internal(
        &mut self,
        comp_len: usize,
        expected_len: usize,
    ) -> Result<(), CoreError> {
        if expected_len == 0 {
            return Ok(());
        }
        if self.zlib_decomp_scratch.len() < expected_len {
            self.zlib_decomp_scratch.resize(expected_len, 0);
        }

        let mut in_off = 0usize;
        let mut out_off = 0usize;
        while out_off < expected_len {
            let before_in = self.zlib.total_in();
            let before_out = self.zlib.total_out();
            let status = self
                .zlib
                .decompress(
                    &self.zlib_comp_scratch[in_off..comp_len],
                    &mut self.zlib_decomp_scratch[out_off..expected_len],
                    FlushDecompress::Sync,
                )
                .map_err(|err| CoreError::ZlibError(err.to_string()))?;

            let consumed = (self.zlib.total_in() - before_in) as usize;
            let produced = (self.zlib.total_out() - before_out) as usize;
            in_off += consumed;
            out_off += produced;

            if out_off >= expected_len {
                break;
            }
            if status == Status::StreamEnd || (consumed == 0 && produced == 0) {
                return Err(CoreError::ZlibError(format!(
                    "incomplete RFB zlib stream: {out_off}/{expected_len}"
                )));
            }
        }
        Ok(())
    }
}

/// Pre-clipped, auto-vectorizable BGRX (`[B, G, R, _]`) to `ARGB_8888` converter.
///
/// Clips `rect` to `(fb_w, fb_h)` once up front so the innermost loop
/// operates exclusively on contiguous row slices via `as_chunks::<4>()`.
pub fn decode_bgrx_into_argb(
    src: &[u8],
    dst: &mut [u32],
    fb_w: usize,
    fb_h: usize,
    rect: FrameRect,
) {
    let Some(needed) = rect
        .width
        .checked_mul(rect.height)
        .and_then(|p| p.checked_mul(4))
    else {
        return;
    };
    if src.len() < needed || dst.len() < fb_w.saturating_mul(fb_h) {
        return;
    }
    let vis_w = rect.width.min(fb_w.saturating_sub(rect.x));
    let vis_h = rect.height.min(fb_h.saturating_sub(rect.y));
    if vis_w == 0 || vis_h == 0 {
        return;
    }
    let src_stride = rect.width * 4;
    let row_bytes = vis_w * 4;
    for row in 0..vis_h {
        let dst_start = (rect.y + row) * fb_w + rect.x;
        let src_start = row * src_stride;
        let dst_row = &mut dst[dst_start..dst_start + vis_w];
        let src_row = &src[src_start..src_start + row_bytes];
        for (dst_px, bgrx) in dst_row.iter_mut().zip(src_row.as_chunks::<4>().0.iter()) {
            *dst_px = 0xFF00_0000
                | (u32::from(bgrx[2]) << 16)
                | (u32::from(bgrx[1]) << 8)
                | u32::from(bgrx[0]);
        }
    }
}
