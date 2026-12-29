#![forbid(unsafe_code)]

use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};

/// Classification role of a process running inside a chroot/container.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProcRole {
    /// Normal interactive or active container process.
    Active,
    /// Persistent service / keepalive daemon (e.g. tailscaled, sshd, DEBIANTERM_KEEP_ALIVE=1).
    Daemon,
    /// Orphaned ephemeral process (dead session, idle opencode/opencode-pty, stale namespace).
    Orphan,
    /// Detached mount-namespace zombie missing `$CHROOT/proc` in its own mount table.
    ZombieNs,
}

impl ProcRole {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Active => "active",
            Self::Daemon => "daemon",
            Self::Orphan => "orphan",
            Self::ZombieNs => "zombie-ns",
        }
    }

    pub fn is_reapable(self) -> bool {
        matches!(self, Self::Orphan | Self::ZombieNs)
    }
}

/// Snapshot of a process whose `/proc/<pid>/root` resides inside a target chroot.
#[derive(Debug, Clone)]
pub struct ChrootProc {
    pub pid: u32,
    pub ppid: u32,
    pub rss_kb: u64,
    pub state: char,
    pub comm: String,
    pub cmdline: String,
    pub session_id: String,
    pub is_keepalive: bool,
    pub role: ProcRole,
}

/// Aggregated runtime scan summary for a single chroot/container.
#[derive(Debug, Clone, Default)]
pub struct ProcScanSummary {
    pub procs: Vec<ChrootProc>,
    pub orphan_count: usize,
    pub total_rss_kb: u64,
    pub distinct_mnt_ns: usize,
}

/// Returns effective UID by reading `/proc/self/status` without unsafe syscalls.
pub fn current_euid() -> Option<u32> {
    let text = fs::read_to_string("/proc/self/status").ok()?;
    parse_euid_from_status(&text)
}

pub fn parse_euid_from_status(status_text: &str) -> Option<u32> {
    for line in status_text.lines() {
        if let Some(rest) = line.strip_prefix("Uid:") {
            let mut cols = rest.split_whitespace();
            let _real = cols.next()?;
            let eff = cols.next()?;
            return eff.parse::<u32>().ok();
        }
    }
    None
}

/// Parses `(state, ppid, starttime)` from a Linux `/proc/<pid>/stat` line.
pub fn parse_proc_stat(stat_text: &str) -> Option<(char, u32, u64)> {
    let close = stat_text.rfind(") ")?;
    let rest = &stat_text[close + 2..];
    let mut fields = rest.split_whitespace();
    let state = fields.next()?.chars().next().unwrap_or('?');
    let ppid = fields.next()?.parse::<u32>().ok()?;
    // After ") ": field 0 = state (stat #3), field 1 = ppid (stat #4), ..., field 19 = starttime (stat #22).
    let starttime = fields.nth(17)?.parse::<u64>().ok()?;
    Some((state, ppid, starttime))
}

/// Parses `VmRSS:` (in kB) from `/proc/<pid>/status`.
pub fn parse_vm_rss_kb(status_text: &str) -> u64 {
    for line in status_text.lines() {
        if let Some(rest) = line.strip_prefix("VmRSS:") {
            if let Some(tok) = rest.split_whitespace().next() {
                if let Ok(kb) = tok.parse::<u64>() {
                    return kb;
                }
            }
        }
    }
    0
}

pub fn is_persistent_daemon_comm(comm: &str) -> bool {
    matches!(
        comm,
        "tailscaled"
            | "tailscale-fwmar"
            | "sshd"
            | "nginx"
            | "mariadbd"
            | "mariadbd-safe"
            | "mysqld"
            | "mysqld_safe"
            | "postgres"
            | "redis-server"
            | "cron"
            | "crond"
            | "screen"
            | "dockerd"
            | "containerd"
            | "dbus-daemon"
            | "systemd"
    ) || comm.starts_with("php-fpm")
        || comm.starts_with("tmux")
}

/// Checks whether a chrooted process's `/proc/<pid>/mounts` still sees a mounted `/proc`.
/// Linux prints mountpoints relative to the process's own chroot root (`proc /proc proc ...`),
/// while non-chrooted or host-relative views may show `<chroot>/proc`.
pub fn has_chroot_proc_mount(mounts: &str, proc_needle_a: &str, proc_needle_b: &str) -> bool {
    if mounts.contains(proc_needle_a) || mounts.contains(proc_needle_b) {
        return true;
    }
    for line in mounts.lines() {
        let mut cols = line.split_whitespace();
        let _src = cols.next();
        if let Some(mp) = cols.next() {
            if mp == "/proc" {
                return true;
            }
        }
    }
    false
}

pub fn default_session_dir_for_chroot(chroot: &str) -> PathBuf {
    let clean = normalize_path(chroot);
    if clean == "/data/local/debian" {
        PathBuf::from("/dev/chroot_sessions")
    } else {
        let slug: String = clean
            .chars()
            .map(|c| {
                if c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-') {
                    c
                } else {
                    '_'
                }
            })
            .collect();
        PathBuf::from("/dev/chroot_sessions").join(slug)
    }
}

pub fn normalize_path(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return "/data/local/debian".to_string();
    }
    let mut s = trimmed.to_string();
    while s.len() > 1 && s.ends_with('/') {
        s.pop();
    }
    s
}

pub fn root_matches_chroot(root_link: &str, chroot: &str, chroot_real: &str) -> bool {
    path_is_same_or_inside(root_link, chroot) || path_is_same_or_inside(root_link, chroot_real)
}

fn path_is_same_or_inside(path: &str, base: &str) -> bool {
    if path == base {
        return true;
    }
    if base == "/" {
        return path.starts_with('/');
    }
    path.starts_with(base) && path.as_bytes().get(base.len()) == Some(&b'/')
}

/// Checks whether a recorded session owner PID is still alive and matches its recorded starttime.
pub fn session_marker_alive(session_dir: &Path, spid: u32, expected_start: Option<u64>) -> bool {
    let marker_path = session_dir.join(spid.to_string());
    if !marker_path.is_file() {
        return false;
    }
    let stat_path = format!("/proc/{spid}/stat");
    let Ok(stat_txt) = fs::read_to_string(stat_path) else {
        return false;
    };
    let Some((_, _, actual_start)) = parse_proc_stat(&stat_txt) else {
        return false;
    };
    if let Some(exp) = expected_start {
        if exp != 0 && actual_start != exp {
            return false;
        }
    }
    if let Ok(rec) = fs::read_to_string(&marker_path) {
        if let Some(first) = rec.lines().next() {
            if let Ok(rec_start) = first.trim().parse::<u64>() {
                if rec_start != 0 && actual_start != rec_start {
                    return false;
                }
            }
        }
    }
    true
}

/// Counts live valid sessions registered in `session_dir` (pruning nothing; read-only).
pub fn count_live_sessions_readonly(session_dir: &Path) -> usize {
    count_live_sessions_inner(session_dir, false)
}

/// Counts live valid sessions in `session_dir`, pruning stale/PID-reused marker files.
pub fn count_live_sessions_and_prune(session_dir: &Path) -> usize {
    count_live_sessions_inner(session_dir, true)
}

fn count_live_sessions_inner(session_dir: &Path, prune_stale: bool) -> usize {
    let Ok(entries) = fs::read_dir(session_dir) else {
        return 0;
    };
    let mut count = 0usize;
    for entry in entries.flatten() {
        let path = entry.path();
        if !path.is_file() {
            continue;
        }
        let Some(name) = entry.file_name().to_str().map(str::to_string) else {
            continue;
        };
        let Ok(spid) = name.parse::<u32>() else {
            if prune_stale {
                let _ = fs::remove_file(&path);
            }
            continue;
        };
        if session_marker_alive(session_dir, spid, None) {
            count += 1;
        } else if prune_stale {
            let _ = fs::remove_file(&path);
        }
    }
    count
}

struct RawProcEntry {
    pid: u32,
    root: String,
}

/// Reads all `/proc/<pid>/root` symlinks in a single native pass (zero forks).
pub fn snapshot_all_proc_roots() -> Vec<(u32, String)> {
    let my_pid = std::process::id();
    let mut out = Vec::new();
    let Ok(entries) = fs::read_dir("/proc") else {
        return out;
    };
    for entry in entries.flatten() {
        let fname = entry.file_name();
        let Some(s) = fname.to_str() else {
            continue;
        };
        let Ok(pid) = s.parse::<u32>() else {
            continue;
        };
        if pid <= 1 || pid == my_pid {
            continue;
        }
        let root_path = entry.path().join("root");
        if let Ok(target) = fs::read_link(root_path) {
            if let Some(target_str) = target.to_str() {
                out.push((pid, target_str.to_string()));
            }
        }
    }
    out
}

/// Scans and classifies all processes belonging to `chroot` using an optional pre-read root snapshot.
pub fn scan_chroot_procs(
    chroot: &str,
    session_dir: &Path,
    pre_roots: Option<&[(u32, String)]>,
) -> ProcScanSummary {
    scan_chroot_procs_with_opts(chroot, session_dir, pre_roots, true)
}

/// Scans and classifies chroot processes with configurable stale-namespace detection.
pub fn scan_chroot_procs_with_opts(
    chroot: &str,
    session_dir: &Path,
    pre_roots: Option<&[(u32, String)]>,
    allow_stale_ns_check: bool,
) -> ProcScanSummary {
    let clean_c = normalize_path(chroot);
    let real_c = fs::canonicalize(&clean_c)
        .ok()
        .and_then(|p| p.to_str().map(str::to_string))
        .unwrap_or_else(|| clean_c.clone());

    let owned_roots;
    let roots: &[(u32, String)] = match pre_roots {
        Some(slice) => slice,
        None => {
            owned_roots = snapshot_all_proc_roots();
            &owned_roots
        }
    };

    let matched: Vec<RawProcEntry> = roots
        .iter()
        .filter(|(_, r)| root_matches_chroot(r, &clean_c, &real_c))
        .map(|(pid, r)| RawProcEntry {
            pid: *pid,
            root: r.clone(),
        })
        .collect();

    if matched.is_empty() {
        return ProcScanSummary::default();
    }

    let init_ns = fs::read_link("/proc/1/ns/mnt")
        .ok()
        .and_then(|p| p.to_str().map(str::to_string))
        .unwrap_or_default();
    let self_ns = fs::read_link("/proc/self/ns/mnt")
        .ok()
        .and_then(|p| p.to_str().map(str::to_string))
        .unwrap_or_default();
    let check_stale_ns = allow_stale_ns_check && !init_ns.is_empty() && self_ns == init_ns;

    let mut comms: HashMap<u32, String> = HashMap::with_capacity(matched.len());
    let mut stats: HashMap<u32, (char, u32, u64)> = HashMap::with_capacity(matched.len());
    let mut has_interactive_opencode = false;

    for m in &matched {
        let pdir = PathBuf::from(format!("/proc/{}", m.pid));
        let comm = fs::read_to_string(pdir.join("comm"))
            .map(|s| s.trim().to_string())
            .unwrap_or_default();
        if let Ok(st_txt) = fs::read_to_string(pdir.join("stat")) {
            if let Some(parsed) = parse_proc_stat(&st_txt) {
                if comm == "opencode" && parsed.1 != 1 {
                    has_interactive_opencode = true;
                }
                stats.insert(m.pid, parsed);
            }
        }
        comms.insert(m.pid, comm);
    }

    let proc_needle_a = format!(" {clean_c}/proc ");
    let proc_needle_b = format!(" {real_c}/proc ");
    let mut ns_set: HashSet<String> = HashSet::new();
    let mut summary = ProcScanSummary::default();

    for m in &matched {
        let _ = &m.root;
        let pdir = PathBuf::from(format!("/proc/{}", m.pid));
        if !pdir.is_dir() {
            continue;
        }
        let comm = comms.get(&m.pid).cloned().unwrap_or_default();
        let (state, ppid, _starttime) = stats.get(&m.pid).copied().unwrap_or(('?', 0, 0));
        let rss_kb = fs::read_to_string(pdir.join("status"))
            .map(|s| parse_vm_rss_kb(&s))
            .unwrap_or(0);
        let cmdline = read_cmdline_clean(&pdir.join("cmdline"), &comm);
        let mnt_ns = fs::read_link(pdir.join("ns/mnt"))
            .ok()
            .and_then(|p| p.to_str().map(str::to_string))
            .unwrap_or_default();
        if !mnt_ns.is_empty() {
            ns_set.insert(mnt_ns.clone());
        }

        let (role, session_id, is_keepalive) = classify_proc(
            &pdir,
            &comm,
            ppid,
            &mnt_ns,
            &init_ns,
            check_stale_ns,
            has_interactive_opencode,
            &proc_needle_a,
            &proc_needle_b,
            session_dir,
        );

        if role.is_reapable() {
            summary.orphan_count += 1;
        }
        summary.total_rss_kb = summary.total_rss_kb.saturating_add(rss_kb);
        summary.procs.push(ChrootProc {
            pid: m.pid,
            ppid,
            rss_kb,
            state,
            comm,
            cmdline,
            session_id,
            is_keepalive,
            role,
        });
    }

    summary.distinct_mnt_ns = ns_set.len();
    summary
}

#[allow(clippy::too_many_arguments)]
fn classify_proc(
    pdir: &Path,
    comm: &str,
    ppid: u32,
    mnt_ns: &str,
    init_ns: &str,
    check_stale_ns: bool,
    has_interactive_opencode: bool,
    proc_needle_a: &str,
    proc_needle_b: &str,
    session_dir: &Path,
) -> (ProcRole, String, bool) {
    let mut is_keepalive = is_persistent_daemon_comm(comm);
    let mut session_id = String::new();
    if let Ok(env_bytes) = fs::read(pdir.join("environ")) {
        let cap = env_bytes.len().min(65536);
        for slice in env_bytes[..cap].split(|&b| b == 0) {
            if slice == b"DEBIANTERM_KEEP_ALIVE=1" {
                is_keepalive = true;
            } else if let Some(val) = slice.strip_prefix(b"DEBIANTERM_SESSION_ID=") {
                if session_id.is_empty() {
                    session_id = String::from_utf8_lossy(val).into_owned();
                }
            }
        }
    }

    if let Ok(mounts) = fs::read_to_string(pdir.join("mounts")) {
        if !has_chroot_proc_mount(&mounts, proc_needle_a, proc_needle_b) {
            return (ProcRole::ZombieNs, session_id, is_keepalive);
        }
    }

    if comm == "opencode-pty" && ppid == 1 {
        return (ProcRole::Orphan, session_id, is_keepalive);
    }
    if comm == "opencode" && ppid == 1 && !has_interactive_opencode {
        return (ProcRole::Orphan, session_id, is_keepalive);
    }

    if is_keepalive {
        return (ProcRole::Daemon, session_id, true);
    }

    if let Some(rest) = session_id.strip_prefix("dt_") {
        if let Some((spid_str, st_str)) = rest.split_once('_') {
            if let Ok(spid) = spid_str.parse::<u32>() {
                let expected_start = st_str.parse::<u64>().ok();
                if !session_marker_alive(session_dir, spid, expected_start) {
                    return (ProcRole::Orphan, session_id, false);
                }
            }
        }
    }

    if check_stale_ns && ppid == 1 && !mnt_ns.is_empty() && mnt_ns != init_ns {
        return (ProcRole::Orphan, session_id, false);
    }

    (ProcRole::Active, session_id, false)
}

fn read_cmdline_clean(path: &Path, fallback: &str) -> String {
    let Ok(bytes) = fs::read(path) else {
        return fallback.to_string();
    };
    if bytes.is_empty() {
        return fallback.to_string();
    }
    let cap = bytes.len().min(256);
    let mut out = String::new();
    for part in bytes[..cap].split(|&b| b == 0) {
        if part.is_empty() {
            continue;
        }
        if !out.is_empty() {
            out.push(' ');
        }
        let s = String::from_utf8_lossy(part);
        for ch in s.chars() {
            if ch == '\n' || ch == '\r' || ch == '|' || ch == '\t' {
                out.push(' ');
            } else {
                out.push(ch);
            }
        }
    }
    if out.trim().is_empty() {
        fallback.to_string()
    } else {
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_proc_stat_with_spaces_and_parens_in_comm() {
        let sample = "12345 (my (weird) proc) S 42 12345 12345 0 -1 4194304 10 0 0 0 1 2 0 0 20 0 1 0 9876543 100 50";
        let (st, ppid, start) = parse_proc_stat(sample).expect("must parse");
        assert_eq!(st, 'S');
        assert_eq!(ppid, 42);
        assert_eq!(start, 9876543);
    }

    #[test]
    fn parses_euid_and_vmrss_from_status() {
        let status = "Name:\tbash\nUid:\t0\t0\t0\t0\nVmSize:\t12000 kB\nVmRSS:\t45678 kB\n";
        assert_eq!(parse_euid_from_status(status), Some(0));
        assert_eq!(parse_vm_rss_kb(status), 45678);
    }

    #[test]
    fn matches_chroot_boundaries_safely() {
        assert!(root_matches_chroot(
            "/data/local/debian",
            "/data/local/debian",
            "/data/local/debian"
        ));
        assert!(root_matches_chroot(
            "/data/local/debian/sub",
            "/data/local/debian",
            "/data/local/debian"
        ));
        assert!(!root_matches_chroot(
            "/data/local/debian-containers/box",
            "/data/local/debian",
            "/data/local/debian"
        ));
    }

    #[test]
    fn classifies_persistent_daemons() {
        assert!(is_persistent_daemon_comm("tailscaled"));
        assert!(is_persistent_daemon_comm("mariadbd-safe"));
        assert!(is_persistent_daemon_comm("php-fpm8.2"));
        assert!(is_persistent_daemon_comm("tmux: server"));
        assert!(!is_persistent_daemon_comm("opencode-pty"));
    }

    #[test]
    fn detects_chroot_relative_and_detached_proc_mounts() {
        let live_chroot_mounts = "tmpfs /dev tmpfs rw 0 0\nproc /proc proc rw,relatime 0 0\nsys /sys sysfs rw 0 0\n";
        assert!(has_chroot_proc_mount(
            live_chroot_mounts,
            " /data/local/debian/proc ",
            " /data/local/debian/proc "
        ));

        let host_view_mounts = "proc /data/local/debian/proc proc rw 0 0\n";
        assert!(has_chroot_proc_mount(
            host_view_mounts,
            " /data/local/debian/proc ",
            " /data/local/debian/proc "
        ));

        let detached_zombie_mounts = "tmpfs /dev tmpfs rw 0 0\n";
        assert!(!has_chroot_proc_mount(
            detached_zombie_mounts,
            " /data/local/debian/proc ",
            " /data/local/debian/proc "
        ));
        assert!(!has_chroot_proc_mount(
            "",
            " /data/local/debian/proc ",
            " /data/local/debian/proc "
        ));
    }
}
