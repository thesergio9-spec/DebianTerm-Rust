use debianterm_pty::create_subprocess;
use std::io::ErrorKind;

#[test]
fn test_pty_spawn_echo_and_wait() {
    let args = ["/bin/sh", "-c", "echo RUST_PTY_OK; exit 0"];
    let env = [
        "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "TERM=xterm-256color",
    ];
    let mut proc_handle = match create_subprocess("/bin/sh", "/tmp", &args, &env, 24, 80, 10, 20) {
        Ok(p) => p,
        Err(err) if matches!(err.kind(), ErrorKind::PermissionDenied | ErrorKind::NotFound) => {
            eprintln!("Skipping PTY spawn test cleanly: {err}");
            return;
        }
        Err(err) => panic!("unexpected PTY error: {err}"),
    };

    proc_handle
        .set_window_size(30, 100, 10, 20)
        .expect("TIOCSWINSZ resize");
    let status = proc_handle.wait_for().expect("waitpid");
    assert_eq!(status, 0);

    let _ = proc_handle.set_nonblocking(true);
    let mut out = String::new();
    let mut buf = [0u8; 256];
    while let Ok(n) = proc_handle.read_bytes(&mut buf) {
        if n == 0 {
            break;
        }
        out.push_str(&String::from_utf8_lossy(&buf[..n]));
    }
    assert!(out.contains("RUST_PTY_OK"), "got PTY output: {out:?}");
}
