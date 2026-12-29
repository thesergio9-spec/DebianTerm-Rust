#![forbid(unsafe_code)]

use std::collections::{HashMap, HashSet, VecDeque};
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::thread;
use std::time::{Duration, Instant};

use crate::procfs::{
    count_live_sessions_and_prune, current_euid, default_session_dir_for_chroot, normalize_path,
    parse_proc_stat, root_matches_chroot, scan_chroot_procs, scan_chroot_procs_with_opts,
};

/// Options for single-pass native session teardown (`session-exit`).
pub struct SessionExitArgs {
    pub chroot: String,
    pub session_dir: Option<String>,
    pub session_id: String,
    pub owner_pid: Option<u32>,
    pub kill_all: bool,
    pub allow_stale_ns: bool,
}

/// Fast single-pass session exit (~15-25 ms vs 8-12 s in shell):
/// removes session marker, reaps current session leftovers, reaps orphans when last session exits,
/// and reports exact mounted paths to unmount ONLY when zero chroot processes remain.
pub fn run_session_exit(args: &SessionExitArgs) -> i32 {
    if current_euid() != Some(0) {
        return 13;
    }
    let clean_c = normalize_path(&args.chroot);
    let sess_dir = resolve_session_dir(&clean_c, args.session_dir.as_deref());

    if let Some(opid) = args.owner_pid {
        let _ = fs::remove_file(sess_dir.join(opid.to_string()));
    }

    let remaining_sessions = count_live_sessions_and_prune(&sess_dir);
    let scan = scan_chroot_procs_with_opts(&clean_c, &sess_dir, None, args.allow_stale_ns);

    let mut targets: HashSet<u32> = HashSet::new();
    let has_sid = !args.session_id.trim().is_empty();
    let target_sid = args.session_id.trim();

    for p in &scan.procs {
        if has_sid && !p.is_keepalive && p.session_id == target_sid {
            targets.insert(p.pid);
        }
        if remaining_sessions == 0 && (args.kill_all || p.role.is_reapable()) {
            targets.insert(p.pid);
        }
    }

    // Expand descendants inside this chroot.
    if !targets.is_empty() {
        let mut added = true;
        while added {
            added = false;
            for p in &scan.procs {
                if !targets.contains(&p.pid) && targets.contains(&p.ppid) {
                    targets.insert(p.pid);
                    added = true;
                }
            }
        }
        let pids: Vec<u32> = targets.iter().copied().collect();
        reap_pids_safely(&pids, Duration::from_millis(800));
    }

    let left_procs = scan
        .procs
        .iter()
        .filter(|p| !targets.contains(&p.pid) && Path::new(&format!("/proc/{}", p.pid)).exists())
        .count();

    let should_umount = remaining_sessions == 0 && (args.kill_all || left_procs == 0);
    println!("REMAINING_SESSIONS={remaining_sessions}");
    println!("REAPED={}", targets.len());
    println!("LEFT_PROCS={left_procs}");
    println!("SHOULD_UMOUNT={}", if should_umount { 1 } else { 0 });

    if should_umount {
        let mounts_raw = fs::read_to_string("/proc/mounts").unwrap_or_default();
        for mp in collect_umount_targets(&clean_c, &mounts_raw) {
            println!("UMOUNT={mp}");
        }
    }
    0
}

/// Fast native process-tree termination replacing multi-pass shell BFS (`kill-tree`).
pub fn run_kill_tree(roots: &[u32], grace_ms: u64) -> i32 {
    let my_pid = std::process::id();
    let valid_roots: Vec<u32> = roots
        .iter()
        .copied()
        .filter(|&p| p > 1 && p != my_pid)
        .collect();
    if valid_roots.is_empty() {
        return 0;
    }

    let ppid_map = build_host_ppid_map();
    let descendants = collect_descendants_from_ppid_map(&ppid_map, &valid_roots, my_pid);

    if !descendants.is_empty() {
        send_signal("-HUP", &descendants);
        send_signal("-TERM", &descendants);
    }
    for &rp in &valid_roots {
        if Path::new(&format!("/proc/{rp}")).exists() {
            send_signal_raw("-HUP", &[format!("-{rp}"), rp.to_string()]);
            send_signal("-TERM", &[rp]);
        }
    }

    let clamped = grace_ms.clamp(150, 5000);
    let deadline = Instant::now() + Duration::from_millis(clamped);
    while Instant::now() < deadline {
        if valid_roots
            .iter()
            .all(|rp| !Path::new(&format!("/proc/{rp}")).exists())
        {
            break;
        }
        thread::sleep(Duration::from_millis(25));
    }

    let live_roots: Vec<u32> = valid_roots
        .iter()
        .copied()
        .filter(|rp| Path::new(&format!("/proc/{rp}")).exists())
        .collect();
    if !live_roots.is_empty() {
        let ppid_map2 = build_host_ppid_map();
        let desc2 = collect_descendants_from_ppid_map(&ppid_map2, &live_roots, my_pid);
        if !desc2.is_empty() {
            send_signal("-KILL", &desc2);
        }
        for &rp in &live_roots {
            send_signal_raw("-KILL", &[format!("-{rp}"), rp.to_string()]);
        }
    }
    let live_desc: Vec<u32> = descendants
        .into_iter()
        .filter(|dp| Path::new(&format!("/proc/{dp}")).exists())
        .collect();
    if !live_desc.is_empty() {
        send_signal("-KILL", &live_desc);
    }
    0
}

fn build_host_ppid_map() -> HashMap<u32, Vec<u32>> {
    let mut children: HashMap<u32, Vec<u32>> = HashMap::new();
    let Ok(rd) = fs::read_dir("/proc") else {
        return children;
    };
    for entry in rd.flatten() {
        let Some(name) = entry.file_name().to_str().map(str::to_string) else {
            continue;
        };
        let Ok(pid) = name.parse::<u32>() else {
            continue;
        };
        if let Ok(st) = fs::read_to_string(entry.path().join("stat")) {
            if let Some((_, ppid, _)) = parse_proc_stat(&st) {
                children.entry(ppid).or_default().push(pid);
            }
        }
    }
    children
}

pub fn collect_descendants_from_ppid_map(
    children: &HashMap<u32, Vec<u32>>,
    roots: &[u32],
    skip_pid: u32,
) -> Vec<u32> {
    let mut seen: HashSet<u32> = roots.iter().copied().collect();
    let mut queue: VecDeque<u32> = roots.iter().copied().collect();
    let mut out: Vec<u32> = Vec::new();
    while let Some(cur) = queue.pop_front() {
        if let Some(kids) = children.get(&cur) {
            for &kid in kids {
                if kid <= 1 || kid == skip_pid || !seen.insert(kid) {
                    continue;
                }
                out.push(kid);
                queue.push_back(kid);
            }
        }
    }
    out.reverse();
    out
}

pub fn collect_umount_targets(chroot: &str, mounts_raw: &str) -> Vec<String> {
    const ORDER: [&str; 8] = [
        "external_sd",
        "sdcard",
        "dev/shm",
        "dev/pts",
        "dev",
        "proc",
        "sys",
        "tmp",
    ];
    let prefix = format!("{chroot}/");
    let mut mounted: HashSet<&str> = HashSet::new();
    for line in mounts_raw.lines() {
        if let Some(mp) = line.split_whitespace().nth(1) {
            mounted.insert(mp);
        }
    }

    let std_paths: HashSet<String> = ORDER.iter().map(|sub| format!("{chroot}/{sub}")).collect();
    // Unmount any custom bind mounts under chroot/ first, deepest nested paths first.
    let mut custom: Vec<String> = mounted
        .iter()
        .copied()
        .filter(|mp| mp.starts_with(&prefix) && !std_paths.contains(*mp))
        .map(str::to_string)
        .collect();
    custom.sort_by(|a, b| b.len().cmp(&a.len()).then_with(|| a.cmp(b)));

    let mut out = custom;
    for sub in ORDER {
        let candidate = format!("{chroot}/{sub}");
        if mounted.contains(candidate.as_str()) {
            out.push(candidate);
        }
    }
    out
}

/// Prints sorted live process list (highest RSS first) + summary for a chroot/container.
pub fn run_procs(chroot: &str, session_dir_override: Option<&str>) -> i32 {
    if current_euid() != Some(0) {
        return 13;
    }
    let clean_c = normalize_path(chroot);
    let sess_dir = resolve_session_dir(&clean_c, session_dir_override);
    let mut scan = scan_chroot_procs(&clean_c, &sess_dir, None);
    scan.procs
        .sort_by(|a, b| b.rss_kb.cmp(&a.rss_kb).then_with(|| a.pid.cmp(&b.pid)));

    println!(
        "SUMMARY={}|{}|{}|{}",
        scan.procs.len(),
        scan.orphan_count,
        scan.total_rss_kb,
        scan.distinct_mnt_ns
    );
    for p in &scan.procs {
        println!(
            "PROC={}|{}|{}|{}|{}|{}|{}",
            p.pid,
            p.ppid,
            p.rss_kb,
            p.state,
            p.role.as_str(),
            sanitize_pipe(&p.comm),
            sanitize_pipe(&p.cmdline)
        );
    }
    0
}

/// Reaps all orphaned/zombie processes (and their descendant trees) inside `chroot`.
pub fn run_cleanup(chroot: &str, session_dir_override: Option<&str>) -> i32 {
    if current_euid() != Some(0) {
        return 13;
    }
    let clean_c = normalize_path(chroot);
    let sess_dir = resolve_session_dir(&clean_c, session_dir_override);
    let scan = scan_chroot_procs(&clean_c, &sess_dir, None);

    let mut targets: HashSet<u32> = scan
        .procs
        .iter()
        .filter(|p| p.role.is_reapable())
        .map(|p| p.pid)
        .collect();

    // Expand full descendant tree inside this chroot so child processes of orphans are reaped too.
    let mut added = true;
    while added {
        added = false;
        for p in &scan.procs {
            if !targets.contains(&p.pid) && targets.contains(&p.ppid) {
                targets.insert(p.pid);
                added = true;
            }
        }
    }

    if targets.is_empty() {
        println!("REAPED=0");
        println!("FREED_KB=0");
        return 0;
    }

    let freed_kb: u64 = scan
        .procs
        .iter()
        .filter(|p| targets.contains(&p.pid))
        .map(|p| p.rss_kb)
        .sum();
    let pids: Vec<u32> = targets.into_iter().collect();
    reap_pids_safely(&pids, Duration::from_millis(1500));

    println!("REAPED={}", pids.len());
    println!("FREED_KB={freed_kb}");
    0
}

/// Safely kills a single PID ONLY after verifying its `/proc/<pid>/root` belongs to `chroot`.
pub fn run_kill_pid(chroot: &str, pid: u32) -> i32 {
    if current_euid() != Some(0) {
        return 13;
    }
    if pid <= 1 || pid == std::process::id() {
        eprintln!("Refusing to signal protected PID {pid}");
        return 2;
    }
    let clean_c = normalize_path(chroot);
    let real_c = fs::canonicalize(&clean_c)
        .ok()
        .and_then(|p| p.to_str().map(str::to_string))
        .unwrap_or_else(|| clean_c.clone());

    let root_link = match fs::read_link(format!("/proc/{pid}/root")) {
        Ok(p) => p.to_string_lossy().into_owned(),
        Err(_) => {
            eprintln!("PID {pid} not found");
            return 3;
        }
    };
    if !root_matches_chroot(&root_link, &clean_c, &real_c) {
        eprintln!("Refusing to kill PID {pid}: outside target chroot {clean_c}");
        return 4;
    }

    reap_pids_safely(&[pid], Duration::from_millis(1200));
    println!("KILLED={pid}");
    0
}

fn reap_pids_safely(pids: &[u32], grace: Duration) {
    if pids.is_empty() {
        return;
    }
    send_signal("-TERM", pids);
    let deadline = Instant::now() + grace;
    while Instant::now() < deadline {
        if pids.iter().all(|p| !Path::new(&format!("/proc/{p}")).exists()) {
            return;
        }
        thread::sleep(Duration::from_millis(25));
    }
    let survivors: Vec<u32> = pids
        .iter()
        .copied()
        .filter(|p| Path::new(&format!("/proc/{p}")).exists())
        .collect();
    if !survivors.is_empty() {
        send_signal("-KILL", &survivors);
        thread::sleep(Duration::from_millis(25));
    }
}

fn send_signal(sig: &str, pids: &[u32]) {
    let args: Vec<String> = pids.iter().map(u32::to_string).collect();
    send_signal_raw(sig, &args);
}

fn send_signal_raw(sig: &str, targets: &[String]) {
    if targets.is_empty() {
        return;
    }
    let mut args = Vec::with_capacity(targets.len() + 1);
    args.push(sig.to_string());
    args.extend(targets.iter().cloned());
    let _ = Command::new("kill")
        .args(&args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status();
}

fn resolve_session_dir(clean_c: &str, override_dir: Option<&str>) -> PathBuf {
    if let Some(d) = override_dir.filter(|s| !s.trim().is_empty()) {
        PathBuf::from(d.trim())
    } else {
        default_session_dir_for_chroot(clean_c)
    }
}

fn sanitize_pipe(s: &str) -> String {
    s.chars()
        .map(|c| match c {
            '|' | '\n' | '\r' | '\t' => ' ',
            _ => c,
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn collects_umount_targets_in_reverse_dependency_order() {
        let mounts = "tmpfs /data/local/debian/dev tmpfs rw 0 0\n\
                      devpts /data/local/debian/dev/pts devpts rw 0 0\n\
                      tmpfs /data/local/debian/dev/shm tmpfs rw 0 0\n\
                      proc /data/local/debian/proc proc rw 0 0\n\
                      /dev/fuse /data/local/debian/sdcard fuse rw 0 0\n\
                      /dev/fuse /data/local/debian/mnt/docs fuse rw 0 0\n\
                      /dev/fuse /data/local/debian/mnt/docs/sub fuse rw 0 0\n";
        let targets = collect_umount_targets("/data/local/debian", mounts);
        assert_eq!(
            targets,
            vec![
                "/data/local/debian/mnt/docs/sub",
                "/data/local/debian/mnt/docs",
                "/data/local/debian/sdcard",
                "/data/local/debian/dev/shm",
                "/data/local/debian/dev/pts",
                "/data/local/debian/dev",
                "/data/local/debian/proc",
            ]
        );
    }

    #[test]
    fn expands_descendant_tree_safely_bottom_up() {
        let mut map: HashMap<u32, Vec<u32>> = HashMap::new();
        map.insert(100, vec![200, 201]);
        map.insert(200, vec![300]);
        map.insert(300, vec![999]);
        let desc = collect_descendants_from_ppid_map(&map, &[100], 999);
        assert_eq!(desc, vec![300, 201, 200]);
    }
}
