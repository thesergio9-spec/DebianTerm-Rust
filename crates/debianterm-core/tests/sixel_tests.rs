use debianterm_core::sixel::{
    MAX_HEIGHT, MAX_WIDTH, SixelConfig, SixelDecoder, SixelImage, generate_demo_sixel_sequence,
};

#[test]
fn sixel_rgb_hls_raster_and_transparent_gap() {
    let mut dec = SixelDecoder::new(SixelConfig::transparent(0xFF00_0000));
    dec.feed_bytes(b"\"1;1;12;12#1;2;100;0;0#2;1;240;50;100#1!6~-#2!6~");
    let img = dec.finish().expect("expected 12x12 sixel image");
    assert_eq!((img.width_px, img.height_px), (12, 12));
    assert_eq!(img.pixels[0], 0xFFFF_0000);
    assert_eq!(img.pixels[6], 0x0000_0000);
    assert_eq!(img.pixels[6 * 12], 0xFF00_FF00);
}

#[test]
fn sixel_opaque_dynamic_growth_and_cr() {
    let mut dec = SixelDecoder::new(SixelConfig::opaque(0xFF11_2233));
    dec.feed_bytes(b"#3;2;0;0;100!4~$!2C");
    let img = dec.finish().expect("expected 4x6 opaque image");
    assert_eq!((img.width_px, img.height_px), (4, 6));
    assert_eq!(img.pixels[0], 0xFF00_00FF);
    assert_eq!(img.pixels[2 * 4 + 1], 0xFF00_00FF);

    let mut bg_dec = SixelDecoder::new(SixelConfig::opaque(0xFF11_2233));
    bg_dec.feed_bytes(b"#3;2;0;0;100!4C");
    let bg_img = bg_dec.finish().expect("expected 4x3 opaque image");
    assert_eq!(bg_img.pixels[0], 0xFF11_2233);
    assert_eq!(bg_img.pixels[2 * 4 + 3], 0xFF00_00FF);
}

#[test]
fn sixel_repeat_safety_cap_and_height_bounds() {
    let mut dec = SixelDecoder::new(SixelConfig::transparent(0xFF00_0000));
    dec.feed_bytes(b"#1;2;100;100;100!50000~");
    let img = dec.finish().expect("capped sixel image");
    assert_eq!(img.width_px, MAX_WIDTH);
    assert_eq!(img.height_px, 6);

    let mut tall = SixelDecoder::new(SixelConfig::transparent(0));
    for _ in 0..340 {
        tall.feed_byte(b'-');
    }
    tall.feed_bytes(b"#7~");
    let tall_img = tall.finish().expect("clamped tall sixel");
    assert_eq!(tall_img.height_px, MAX_HEIGHT - 2);

    let mut past = SixelDecoder::new(SixelConfig::transparent(0));
    for _ in 0..400 {
        past.feed_byte(b'-');
    }
    past.feed_bytes(b"#7~");
    assert!(past.finish().is_none());
}

#[test]
fn sixel_demo_sequence_and_edge_cases() {
    let demo = generate_demo_sixel_sequence();
    let q = demo.find('q').unwrap();
    let st = demo.rfind("\x1b\\").unwrap();
    let mut dec = SixelDecoder::new(SixelConfig::transparent(0xFF00_0000));
    dec.feed_bytes(&demo.as_bytes()[q + 1..st]);
    let img = dec.finish().expect("demo sixel");
    assert_eq!((img.width_px, img.height_px), (240, 72));

    // Empty stream produces None
    let empty = SixelDecoder::new(SixelConfig::transparent(0));
    assert!(empty.finish().is_none());

    // Whitespace, trailing un-flushed parameter command, and grayscale HLS s=0
    let mut edge = SixelDecoder::new(SixelConfig::opaque(0xFF22_3344));
    edge.feed_bytes(b" \t\r\n\"1;1;8;6#9;1;120;50;0#9~#10");
    let eimg = edge.finish().expect("edge image");
    assert_eq!((eimg.width_px, eimg.height_px), (8, 6));
    assert_eq!(eimg.pixels[0], 0xFF80_8080);

    // Span clamp invariant
    let meta = SixelImage::new(1, 1, vec![0xFFFF_FFFF], -5, 2, 0, 0);
    assert_eq!((meta.row_span, meta.col_span, meta.anchor_absolute_row), (1, 1, -5));

    // Raster-only stream (no painted pixels) still emits filled raster canvas
    let mut raster_only = SixelDecoder::new(SixelConfig::opaque(0xFFAA_BBCC));
    raster_only.feed_bytes(b"\"1;1;5;4#0;");
    let rimg = raster_only.finish().expect("raster-only image");
    assert_eq!((rimg.width_px, rimg.height_px), (5, 4));
    assert!(rimg.pixels.iter().all(|&p| p == 0xFFAA_BBCC));

    // Repeated dynamic expansion without raster header (width > 64, height > 36)
    let mut grow = SixelDecoder::new(SixelConfig::transparent(0));
    grow.feed_bytes(b"#1!80~");
    for _ in 0..8 {
        grow.feed_byte(b'-');
    }
    grow.feed_bytes(b"#2!10~");
    let gimg = grow.finish().expect("expanded image");
    assert_eq!(gimg.width_px, 80);
    assert_eq!(gimg.height_px, 54);
}
