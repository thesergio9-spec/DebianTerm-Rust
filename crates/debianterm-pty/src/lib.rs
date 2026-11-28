//! Isolated POSIX pseudoterminal (`/dev/ptmx`) process manager replacing Termux `libtermux.so`.
//!
//! All `libc` FFI and `fork`/`execve`/`ioctl` unsafe blocks live strictly inside this crate so
//! `debianterm-core` remains 100% `#![forbid(unsafe_code)]`.

#![warn(missing_docs)]

use std::ffi::{CStr, CString};
use std::io;
use std::os::fd::{AsRawFd, FromRawFd, IntoRawFd, OwnedFd, RawFd};
use std::ptr;

/// Active POSIX PTY master descriptor and child process handle.
pub struct PtyProcess {
    master_fd: OwnedFd,
    child_pid: libc::pid_t,
    reaped_status: Option<i32>,
}

impl PtyProcess {
    /// Returns the borrowed raw file descriptor of the PTY master.
    #[inline]
    pub fn master_raw_fd(&self) -> RawFd {
        self.master_fd.as_raw_fd()
    }

    /// Consumes `self`, returning ownership of the master `RawFd` and PID without closing it.
    pub fn into_raw_fd_and_pid(self) -> (RawFd, libc::pid_t) {
        (self.master_fd.into_raw_fd(), self.child_pid)
    }

    /// Returns child POSIX process ID.
    #[inline]
    pub fn child_pid(&self) -> libc::pid_t {
        self.child_pid
    }

    /// Reads available bytes from the PTY master.
    pub fn read_bytes(&self, buf: &mut [u8]) -> io::Result<usize> {
        loop {
            // SAFETY: master_fd is open and `buf` points to valid writable storage of `buf.len()` bytes.
            let n = unsafe {
                libc::read(
                    self.master_fd.as_raw_fd(),
                    buf.as_mut_ptr().cast::<libc::c_void>(),
                    buf.len(),
                )
            };
            if n < 0 {
                let err = io::Error::last_os_error();
                if err.raw_os_error() == Some(libc::EINTR) {
                    continue;
                }
                return Err(err);
            }
            return Ok(n as usize);
        }
    }

    /// Writes all bytes to the PTY master.
    pub fn write_all(&self, mut data: &[u8]) -> io::Result<()> {
        while !data.is_empty() {
            // SAFETY: master_fd is open and `data` points to readable slice bytes.
            let n = unsafe {
                libc::write(
                    self.master_fd.as_raw_fd(),
                    data.as_ptr().cast::<libc::c_void>(),
                    data.len(),
                )
            };
            if n < 0 {
                let err = io::Error::last_os_error();
                if err.raw_os_error() == Some(libc::EINTR) {
                    continue;
                }
                return Err(err);
            }
            data = &data[n as usize..];
        }
        Ok(())
    }

    /// Updates terminal window geometry (`TIOCSWINSZ`).
    pub fn set_window_size(
        &self,
        rows: u16,
        cols: u16,
        cell_width: u16,
        cell_height: u16,
    ) -> io::Result<()> {
        set_pty_window_size_fd(self.master_fd.as_raw_fd(), rows, cols, cell_width, cell_height)
    }

    /// Waits synchronously (`waitpid`) for child exit, returning exit code or `-signal`.
    pub fn wait_for(&mut self) -> io::Result<i32> {
        if let Some(code) = self.reaped_status {
            return Ok(code);
        }
        let code = wait_for_pid(self.child_pid)?;
        self.reaped_status = Some(code);
        Ok(code)
    }

    /// Configures `O_NONBLOCK` on the PTY master file descriptor.
    pub fn set_nonblocking(&self, nonblocking: bool) -> io::Result<()> {
        let fd = self.master_fd.as_raw_fd();
        // SAFETY: `fd` is a valid open file descriptor owned by `self`.
        let flags = unsafe { libc::fcntl(fd, libc::F_GETFL) };
        if flags < 0 {
            return Err(io::Error::last_os_error());
        }
        let next = if nonblocking {
            flags | libc::O_NONBLOCK
        } else {
            flags & !libc::O_NONBLOCK
        };
        // SAFETY: `fd` is open and `next` contains valid `fcntl` flags.
        if unsafe { libc::fcntl(fd, libc::F_SETFL, next) } < 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(())
    }
}

/// Spawns `cmd` inside a fresh POSIX PTY session with UTF-8 `IUTF8` and `TIOCSWINSZ`.
#[allow(clippy::too_many_arguments)]
pub fn create_subprocess(
    cmd: &str,
    cwd: &str,
    args: &[&str],
    env_vars: &[&str],
    rows: u16,
    cols: u16,
    cell_width: u16,
    cell_height: u16,
) -> io::Result<PtyProcess> {
    let c_cmd = CString::new(cmd).map_err(|e| io::Error::new(io::ErrorKind::InvalidInput, e))?;
    let c_cwd = CString::new(cwd).map_err(|e| io::Error::new(io::ErrorKind::InvalidInput, e))?;

    let mut c_args: Vec<CString> = Vec::with_capacity(args.len().max(1));
    if args.is_empty() {
        c_args.push(c_cmd.clone());
    } else {
        for &a in args {
            c_args.push(CString::new(a).map_err(|e| io::Error::new(io::ErrorKind::InvalidInput, e))?);
        }
    }
    let mut argv_ptrs: Vec<*const libc::c_char> = c_args.iter().map(|s| s.as_ptr()).collect();
    argv_ptrs.push(ptr::null());

    let mut c_envs: Vec<CString> = Vec::with_capacity(env_vars.len());
    for &e in env_vars {
        c_envs.push(CString::new(e).map_err(|err| io::Error::new(io::ErrorKind::InvalidInput, err))?);
    }
    let mut envp_ptrs: Vec<*const libc::c_char> = c_envs.iter().map(|s| s.as_ptr()).collect();
    envp_ptrs.push(ptr::null());

    let ptmx_path = CString::new("/dev/ptmx").expect("static cstr");
    // SAFETY: Valid NUL-terminated path with POSIX open flags.
    let ptm_raw = unsafe { libc::open(ptmx_path.as_ptr(), libc::O_RDWR | libc::O_CLOEXEC) };
    if ptm_raw < 0 {
        return Err(io::Error::last_os_error());
    }
    // SAFETY: `ptm_raw >= 0` is a freshly opened owned FD.
    let ptm = unsafe { OwnedFd::from_raw_fd(ptm_raw) };

    let mut pts_buf = [0 as libc::c_char; 256];
    // SAFETY: `ptm` is a valid PTY master descriptor and `pts_buf` holds 256 bytes.
    unsafe {
        if libc::grantpt(ptm.as_raw_fd()) != 0
            || libc::unlockpt(ptm.as_raw_fd()) != 0
            || libc::ptsname_r(ptm.as_raw_fd(), pts_buf.as_mut_ptr(), pts_buf.len()) != 0
        {
            return Err(io::Error::last_os_error());
        }
        let mut tios: libc::termios = std::mem::zeroed();
        if libc::tcgetattr(ptm.as_raw_fd(), &mut tios) == 0 {
            tios.c_iflag |= libc::IUTF8;
            tios.c_iflag &= !(libc::IXON | libc::IXOFF);
            libc::cfsetispeed(&mut tios, libc::B38400);
            libc::cfsetospeed(&mut tios, libc::B38400);
            let _ = libc::tcsetattr(ptm.as_raw_fd(), libc::TCSANOW, &tios);
        }
    }
    let _ = set_pty_window_size_fd(ptm.as_raw_fd(), rows, cols, cell_width, cell_height);

    // SAFETY: `pts_buf` was populated and NUL-terminated by `ptsname_r`.
    let devname_cstr = unsafe { CStr::from_ptr(pts_buf.as_ptr()) }.to_owned();

    // SAFETY: Pre-allocated all CStrings/ptrs above; child uses only async-signal-safe syscalls.
    let pid = unsafe { libc::fork() };
    if pid < 0 {
        return Err(io::Error::last_os_error());
    }
    if pid == 0 {
        // SAFETY: Running in forked child process prior to `execve`.
        unsafe {
            libc::setsid();
            let mut empty_set: libc::sigset_t = std::mem::zeroed();
            libc::sigemptyset(&mut empty_set);
            libc::sigprocmask(libc::SIG_SETMASK, &empty_set, ptr::null_mut());
            libc::signal(libc::SIGHUP, libc::SIG_DFL);
            libc::signal(libc::SIGINT, libc::SIG_DFL);
            libc::signal(libc::SIGQUIT, libc::SIG_DFL);
            libc::signal(libc::SIGTERM, libc::SIG_DFL);
            libc::signal(libc::SIGPIPE, libc::SIG_DFL);
            libc::signal(libc::SIGCHLD, libc::SIG_DFL);

            let pts = libc::open(devname_cstr.as_ptr(), libc::O_RDWR);
            if pts < 0 {
                libc::_exit(126);
            }
            if libc::ioctl(pts, libc::TIOCSCTTY as libc::Ioctl, 0) < 0 {
                // Non-fatal in restricted containers without controlling-tty privilege.
            }
            let _ = set_pty_window_size_fd(pts, rows, cols, cell_width, cell_height);
            let _ = libc::dup2(pts, libc::STDIN_FILENO);
            let _ = libc::dup2(pts, libc::STDOUT_FILENO);
            let _ = libc::dup2(pts, libc::STDERR_FILENO);
            if pts > libc::STDERR_FILENO {
                libc::close(pts);
            }
            for fd in 3..1024 {
                libc::close(fd);
            }
            if !cwd.is_empty() {
                let _ = libc::chdir(c_cwd.as_ptr());
            }
            libc::execve(c_cmd.as_ptr(), argv_ptrs.as_ptr(), envp_ptrs.as_ptr());
            libc::_exit(127);
        }
    }

    Ok(PtyProcess {
        master_fd: ptm,
        child_pid: pid,
        reaped_status: None,
    })
}

/// Applies `TIOCSWINSZ` geometry to a raw PTY master or slave descriptor.
pub fn set_pty_window_size_fd(
    fd: RawFd,
    rows: u16,
    cols: u16,
    cell_width: u16,
    cell_height: u16,
) -> io::Result<()> {
    let ws = libc::winsize {
        ws_row: rows,
        ws_col: cols,
        ws_xpixel: cols.saturating_mul(cell_width),
        ws_ypixel: rows.saturating_mul(cell_height),
    };
    // SAFETY: `fd` is checked by kernel `ioctl` and `ws` points to a valid `libc::winsize`.
    let rc = unsafe { libc::ioctl(fd, libc::TIOCSWINSZ as libc::Ioctl, &ws) };
    if rc < 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}

/// Waits for `pid` via `waitpid`, returning normalized exit code (`>= 0`) or `-signal` (`< 0`).
pub fn wait_for_pid(pid: libc::pid_t) -> io::Result<i32> {
    let mut status: libc::c_int = 0;
    loop {
        // SAFETY: `pid` is a valid child PID and `&mut status` points to writable `c_int`.
        let rc = unsafe { libc::waitpid(pid, &mut status, 0) };
        if rc < 0 {
            let err = io::Error::last_os_error();
            if err.raw_os_error() == Some(libc::EINTR) {
                continue;
            }
            return Err(err);
        }
        if libc::WIFEXITED(status) {
            return Ok(libc::WEXITSTATUS(status));
        }
        if libc::WIFSIGNALED(status) {
            return Ok(-libc::WTERMSIG(status));
        }
        return Ok(0);
    }
}

/// Closes a raw file descriptor cleanly (matching `JNI.close`).
pub fn close_raw_fd(fd: RawFd) -> io::Result<()> {
    // SAFETY: Caller passes an owned raw FD from JNI `createSubprocess`.
    let rc = unsafe { libc::close(fd) };
    if rc < 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}
