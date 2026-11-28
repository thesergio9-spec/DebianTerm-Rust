use debianterm_core::CoreError;
use debianterm_core::rfb::protocol::{
    checked_rect_byte_len, encode_client_cut_text, negotiate_version_minor, vnc_auth_encrypt,
};
use debianterm_core::rfb::{
    ENCODING_COPYRECT, ENCODING_DESKTOP_SIZE, ENCODING_EXTENDED_DESKTOP_SIZE, ENCODING_RAW,
    ENCODING_ZLIB, FrameRect, Framebuffer, RfbEvent, RfbSession,
};
use flate2::{Compress, Compression, FlushCompress};
use std::io::{Read, Write};
use std::net::TcpListener;
use std::thread;

fn compress_sync(comp: &mut Compress, data: &[u8]) -> Vec<u8> {
    let mut out = vec![0u8; data.len() * 2 + 128];
    let mut in_off = 0;
    let mut out_off = 0;
    while in_off < data.len() {
        let bi = comp.total_in();
        let bo = comp.total_out();
        let _ = comp.compress(&data[in_off..], &mut out[out_off..], FlushCompress::Sync);
        in_off += (comp.total_in() - bi) as usize;
        out_off += (comp.total_out() - bo) as usize;
    }
    let bo = comp.total_out();
    let _ = comp.compress(&[], &mut out[out_off..], FlushCompress::Sync);
    out_off += (comp.total_out() - bo) as usize;
    out.truncate(out_off);
    out
}

fn write_rect(s: &mut impl Write, x: u16, y: u16, w: u16, h: u16, enc: i32) {
    s.write_all(&x.to_be_bytes()).unwrap();
    s.write_all(&y.to_be_bytes()).unwrap();
    s.write_all(&w.to_be_bytes()).unwrap();
    s.write_all(&h.to_be_bytes()).unwrap();
    s.write_all(&enc.to_be_bytes()).unwrap();
}

#[test]
fn rfb_protocol_raw_zlib_copyrect_cuttext_and_input() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();

    let srv = thread::spawn(move || {
        let (mut s, _) = listener.accept().unwrap();
        s.write_all(b"RFB 003.008\n").unwrap();
        let mut cver = [0u8; 12];
        s.read_exact(&mut cver).unwrap();
        assert_eq!(&cver, b"RFB 003.008\n");

        s.write_all(&[1u8, 1u8]).unwrap(); // 1 type: None
        let mut chosen = [0u8; 1];
        s.read_exact(&mut chosen).unwrap();
        assert_eq!(chosen[0], 1);
        s.write_all(&0u32.to_be_bytes()).unwrap();

        let mut cinit = [0u8; 1];
        s.read_exact(&mut cinit).unwrap();
        s.write_all(&4u16.to_be_bytes()).unwrap();
        s.write_all(&4u16.to_be_bytes()).unwrap();
        s.write_all(&[0u8; 16]).unwrap();
        s.write_all(&10u32.to_be_bytes()).unwrap();
        s.write_all(b"MockDebian").unwrap();

        s.read_exact(&mut [0u8; 20]).unwrap();
        let mut eh = [0u8; 4];
        s.read_exact(&mut eh).unwrap();
        let ne = u16::from_be_bytes([eh[2], eh[3]]) as usize;
        s.read_exact(&mut vec![0u8; ne * 4]).unwrap();
        s.read_exact(&mut [0u8; 10]).unwrap();

        // Send FramebufferUpdate with 3 rects
        s.write_all(&[0u8, 0u8]).unwrap();
        s.write_all(&3u16.to_be_bytes()).unwrap();

        // 1: Raw red at (0,0) 2x2
        write_rect(&mut s, 0, 0, 2, 2, ENCODING_RAW);
        let red_bgrx = [0x00, 0x00, 0xFF, 0x00].repeat(4);
        s.write_all(&red_bgrx).unwrap();

        // 2: Zlib green at (2,0) 2x2
        let mut comp = Compress::new(Compression::default(), true);
        let green_bgrx = [0x00, 0xFF, 0x00, 0x00].repeat(4);
        let z = compress_sync(&mut comp, &green_bgrx);
        write_rect(&mut s, 2, 0, 2, 2, ENCODING_ZLIB);
        s.write_all(&(z.len() as u32).to_be_bytes()).unwrap();
        s.write_all(&z).unwrap();

        // 3: CopyRect (0,0) -> (2,2) 2x2
        write_rect(&mut s, 2, 2, 2, 2, ENCODING_COPYRECT);
        s.write_all(&0u16.to_be_bytes()).unwrap();
        s.write_all(&0u16.to_be_bytes()).unwrap();

        // ServerCutText + Bell
        s.write_all(&[2u8]).unwrap();
        s.write_all(&[3u8, 0, 0, 0]).unwrap();
        s.write_all(&12u32.to_be_bytes()).unwrap();
        s.write_all(b"clipboard-ok").unwrap();
        s.flush().unwrap();

        // Read incremental FBUR + pointer + key
        let mut got_ptr = false;
        let mut got_key = false;
        while !got_ptr || !got_key {
            let mut mt = [0u8; 1];
            if s.read_exact(&mut mt).is_err() {
                break;
            }
            match mt[0] {
                3 => s.read_exact(&mut [0u8; 9]).unwrap(),
                5 => {
                    let mut pe = [0u8; 5];
                    s.read_exact(&mut pe).unwrap();
                    if pe[0] == 1 {
                        got_ptr = true;
                    }
                }
                4 => {
                    let mut ke = [0u8; 7];
                    s.read_exact(&mut ke).unwrap();
                    if ke[0] == 1 && ke[6] == 0x0D {
                        got_key = true;
                    }
                }
                _ => break,
            }
        }
        assert!(got_ptr && got_key);
    });

    let stream = std::net::TcpStream::connect(addr).unwrap();
    let mut session = RfbSession::connect(stream, "").unwrap();
    assert_eq!(session.info().desktop_name, "MockDebian");

    let ev1 = session.process_next_message().unwrap();
    assert_eq!(ev1.len(), 3);
    assert_eq!(session.framebuffer().pixels()[0], 0xFFFF_0000);
    assert_eq!(session.framebuffer().pixels()[2], 0xFF00_FF00);
    assert_eq!(session.framebuffer().pixels()[2 * 4 + 2], 0xFFFF_0000);

    let ev2 = session.process_next_message().unwrap();
    assert_eq!(ev2, vec![RfbEvent::Bell]);

    let ev3 = session.process_next_message().unwrap();
    assert_eq!(ev3, vec![RfbEvent::ServerCutText("clipboard-ok".into())]);

    session.send_pointer_event(1, 2, 2).unwrap();
    session.send_key_event(true, 0xFF0D).unwrap();
    srv.join().unwrap();
}

#[test]
fn rfb_vncauth_33_extended_desktop_resize_pause_and_overflow() {
    // Overflow & protocol guards
    assert!(matches!(checked_rect_byte_len(65_535, 65_535), Err(CoreError::IntegerOverflow)));
    assert!(negotiate_version_minor(b"HTTP/1.1 200").is_err());
    assert_eq!(negotiate_version_minor(b"RFB 003.003\n").unwrap(), 3);
    assert_eq!(negotiate_version_minor(b"RFB 003.007\n").unwrap(), 7);
    assert_ne!(vnc_auth_encrypt("secret", &[1u8; 16]), [1u8; 16]);
    assert_eq!(&encode_client_cut_text("hi€")[8..], b"hi?");

    // RFB 3.3 + VNCAuth + ExtendedDesktopSize + SetDesktopSize + Pause/Resume
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    let challenge = [7u8; 16];

    let srv = thread::spawn(move || {
        let (mut s, _) = listener.accept().unwrap();
        s.write_all(b"RFB 003.003\n").unwrap();
        let mut cver = [0u8; 12];
        s.read_exact(&mut cver).unwrap();
        assert_eq!(&cver, b"RFB 003.003\n");

        s.write_all(&2u32.to_be_bytes()).unwrap(); // VNCAuth
        s.write_all(&challenge).unwrap();
        let mut resp = [0u8; 16];
        s.read_exact(&mut resp).unwrap();
        assert_eq!(resp, vnc_auth_encrypt("pass", &challenge));
        s.write_all(&0u32.to_be_bytes()).unwrap();

        s.read_exact(&mut [0u8; 1]).unwrap();
        s.write_all(&800u16.to_be_bytes()).unwrap();
        s.write_all(&600u16.to_be_bytes()).unwrap();
        s.write_all(&[0u8; 16]).unwrap();
        s.write_all(&0u32.to_be_bytes()).unwrap(); // empty desktop name

        s.read_exact(&mut [0u8; 20]).unwrap();
        let mut eh = [0u8; 4];
        s.read_exact(&mut eh).unwrap();
        let ne = u16::from_be_bytes([eh[2], eh[3]]) as usize;
        s.read_exact(&mut vec![0u8; ne * 4]).unwrap();
        s.read_exact(&mut [0u8; 10]).unwrap();

        // Send ExtendedDesktopSize + DesktopSize
        s.write_all(&[0u8, 0u8]).unwrap();
        s.write_all(&1u16.to_be_bytes()).unwrap();
        write_rect(&mut s, 0, 0, 1024, 768, ENCODING_EXTENDED_DESKTOP_SIZE);
        s.write_all(&[1u8, 0, 0, 0]).unwrap(); // 1 screen
        s.write_all(&42u32.to_be_bytes()).unwrap();
        s.write_all(&[0u8; 8]).unwrap();
        s.write_all(&1u32.to_be_bytes()).unwrap();
        s.flush().unwrap();

        // Client is paused so it won't send FBUR immediately, until resumed & resize requested
        let mut resize_pkt = [0u8; 24];
        s.read_exact(&mut resize_pkt).unwrap();
        assert_eq!(resize_pkt[0], 251);
        assert_eq!(u16::from_be_bytes([resize_pkt[2], resize_pkt[3]]), 1280);
    });

    let stream = std::net::TcpStream::connect(addr).unwrap();
    let mut session = RfbSession::connect(stream, "pass").unwrap();
    session.set_paused(true).unwrap();
    let ev = session.process_next_message().unwrap();
    assert_eq!(ev, vec![RfbEvent::FramebufferResize { width: 1024, height: 768 }]);
    assert!(session.supports_desktop_resize());
    assert!(session.request_desktop_resize(1280, 720).unwrap());
    session.set_paused(false).unwrap();
    srv.join().unwrap();

    // Overlapping CopyRect directions & Framebuffer invalid dimension error
    assert!(Framebuffer::new(0, 10).is_err());
    let mut fb = Framebuffer::new(8, 8).unwrap();
    let bgrx = [0x11, 0x22, 0x33, 0x00].repeat(4);
    fb.decode_bgrx_rect(&bgrx, FrameRect { x: 0, y: 0, width: 2, height: 2 });
    fb.apply_copy_rect(0, 0, 0, 1, 2, 2); // dst_y > src_y
    fb.apply_copy_rect(0, 1, 0, 0, 2, 2); // dst_y <= src_y
    assert_eq!(fb.pixels()[0], 0xFF33_2211);
    assert!(matches!(
        fb.inflate_exact(&[0x78, 0x9C, 0x03], 16),
        Err(CoreError::ZlibError(_))
    ));
    fb.copy_from_slice(&[0xDEAD_BEEF]);
    assert_eq!(fb.pixels()[0], 0xDEAD_BEEF);
    fb.apply_copy_rect(0, 0, 0, 0, 0, 0);
    fb.apply_copy_rect(7, 7, 0, 0, 4, 4); // out of bounds no-op
    assert!(fb.resize(0, 8).is_err());
    assert!(fb.inflate_exact(&[], 0).is_ok());
}

#[test]
fn rfb_handshake_errors_colourmap_cuttext_and_deferred_resize() {
    // 1) Server rejects RFB 3.8 auth with reason string; 2) RFB 3.3 empty types/unsupported
    for (banner, body) in [
        (&b"RFB 003.008\n"[..], vec![0u8, 0, 0, 0, 3, b'b', b'a', b'd']),
        (&b"RFB 003.008\n"[..], vec![1u8, 99]), // unsupported security type
        (&b"RFB 003.003\n"[..], vec![0u8, 0, 0, 0, 0, 0, 0, 0]), // 3.3 fail empty reason
        (&b"RFB 003.003\n"[..], vec![0u8, 0, 0, 99]), // 3.3 unsupported sec type
    ] {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let b = banner.to_vec();
        let srv = thread::spawn(move || {
            let (mut s, _) = listener.accept().unwrap();
            s.write_all(&b).unwrap();
            s.read_exact(&mut [0u8; 12]).unwrap();
            s.write_all(&body).unwrap();
            s.flush().unwrap();
        });
        let stream = std::net::TcpStream::connect(addr).unwrap();
        assert!(matches!(RfbSession::connect(stream, "pw"), Err(CoreError::RfbAuthFailed(_))));
        srv.join().unwrap();
    }

    // RFB 3.7 auth rejected without reason + SetColourMapEntries + deferred resize + full update + unknown msg
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    let srv = thread::spawn(move || {
        let (mut s, _) = listener.accept().unwrap();
        s.write_all(b"RFB 003.007\n").unwrap();
        s.read_exact(&mut [0u8; 12]).unwrap();
        s.write_all(&[1u8, 1u8]).unwrap(); // None
        s.read_exact(&mut [0u8; 1]).unwrap();
        s.write_all(&0u32.to_be_bytes()).unwrap();
        s.read_exact(&mut [0u8; 1]).unwrap(); // ClientInit
        s.write_all(&480u16.to_be_bytes()).unwrap();
        s.write_all(&480u16.to_be_bytes()).unwrap();
        s.write_all(&[0u8; 16]).unwrap();
        s.write_all(&70_000u32.to_be_bytes()).unwrap(); // > MAX_DESKTOP_NAME_BYTES skipped
        s.write_all(&vec![b'A'; 70_000]).unwrap();
        s.read_exact(&mut [0u8; 20]).unwrap();
        let mut eh = [0u8; 4];
        s.read_exact(&mut eh).unwrap();
        let ne = u16::from_be_bytes([eh[2], eh[3]]) as usize;
        s.read_exact(&mut vec![0u8; ne * 4]).unwrap();
        s.read_exact(&mut [0u8; 10]).unwrap();

        // SetColourMapEntries (1): 2 colors * 6 bytes = 12 bytes
        s.write_all(&[1u8, 0]).unwrap();
        s.write_all(&0u16.to_be_bytes()).unwrap();
        s.write_all(&2u16.to_be_bytes()).unwrap();
        s.write_all(&[0u8; 12]).unwrap();

        // ExtendedDesktopSize triggering deferred pending_resize
        s.write_all(&[0u8, 0u8]).unwrap();
        s.write_all(&1u16.to_be_bytes()).unwrap();
        write_rect(&mut s, 0, 0, 480, 480, ENCODING_EXTENDED_DESKTOP_SIZE);
        s.write_all(&[1u8, 0, 0, 0]).unwrap();
        s.write_all(&1u32.to_be_bytes()).unwrap();
        s.write_all(&[0u8; 8]).unwrap();
        s.write_all(&0u32.to_be_bytes()).unwrap();

        // Unknown message type 99
        s.write_all(&[99u8]).unwrap();
        s.flush().unwrap();

        // Read ClientCutText + SetDesktopSize + FBURs until client drops connection
        let mut buf = [0u8; 128];
        while matches!(s.read(&mut buf), Ok(n) if n > 0) {}
    });

    let stream = std::net::TcpStream::connect(addr).unwrap();
    let mut session = RfbSession::connect(stream, "ignored").unwrap();
    assert_eq!(session.info().desktop_name, "Debian");
    assert!(!session.request_desktop_resize(800, 600).unwrap()); // queued as pending
    assert!(session.process_next_message().unwrap().is_empty()); // SetColourMapEntries
    session.send_client_cut_text("hello").unwrap();
    session.request_full_update().unwrap();
    let _ = session.process_next_message().unwrap(); // processes ExtendedDesktopSize & sends pending resize
    assert!(!session.request_desktop_resize(64, 64).unwrap()); // clamped to 480x480
    assert!(matches!(session.process_next_message(), Err(CoreError::InvalidRfbProtocol(_))));
    drop(session);
    srv.join().unwrap();
}

#[test]
fn rfb_desktop_size_pseudo_encoding() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    let srv = thread::spawn(move || {
        let (mut s, _) = listener.accept().unwrap();
        s.write_all(b"RFB 003.007\n").unwrap();
        let mut cver = [0u8; 12];
        s.read_exact(&mut cver).unwrap();
        s.write_all(&[1u8, 1u8]).unwrap();
        s.read_exact(&mut [0u8; 1]).unwrap();
        s.write_all(&0u32.to_be_bytes()).unwrap();
        s.read_exact(&mut [0u8; 1]).unwrap();
        s.write_all(&64u16.to_be_bytes()).unwrap();
        s.write_all(&64u16.to_be_bytes()).unwrap();
        s.write_all(&[0u8; 16]).unwrap();
        s.write_all(&4u32.to_be_bytes()).unwrap();
        s.write_all(b"Test").unwrap();

        s.read_exact(&mut [0u8; 20]).unwrap();
        let mut eh = [0u8; 4];
        s.read_exact(&mut eh).unwrap();
        let ne = u16::from_be_bytes([eh[2], eh[3]]) as usize;
        s.read_exact(&mut vec![0u8; ne * 4]).unwrap();
        s.read_exact(&mut [0u8; 10]).unwrap();

        s.write_all(&[0u8, 0u8]).unwrap();
        s.write_all(&1u16.to_be_bytes()).unwrap();
        write_rect(&mut s, 0, 0, 100, 80, ENCODING_DESKTOP_SIZE);
        s.flush().unwrap();
    });
    let stream = std::net::TcpStream::connect(addr).unwrap();
    let mut session = RfbSession::connect(stream, "").unwrap();
    let ev = session.process_next_message().unwrap();
    assert_eq!(ev, vec![RfbEvent::FramebufferResize { width: 100, height: 80 }]);
    srv.join().unwrap();
}
