#![forbid(unsafe_code)]

use std::collections::{BTreeSet, HashSet};
use std::fs;
use std::os::unix::fs::{MetadataExt, PermissionsExt};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::thread;
use std::time::{Duration, Instant};

use crate::procfs::{
    count_live_sessions_readonly, current_euid, default_session_dir_for_chroot, normalize_path,
    scan_chroot_procs, snapshot_all_proc_roots,
};

const MARKER_BEGIN: &str = "===DT_CNT_BEGIN===";
const MARKER_END: &str = "===DT_CNT_END===";

/// Arguments for single-target unified inspection (`inspect`).
pub struct InspectArgs {
    pub chroot: String,
    pub script: String,
    pub image: String,
    pub su_path: String,
    pub include_phantom: bool,
}

/// Runs single-target unified root/chroot inspection in native Rust (~5-20 ms).
pub fn run_inspect(args: &InspectArgs) -> i32 {
    if current_euid() != Some(0) {
        return 13;
    }
    println!("__DT_ROOT_OK__");

    let su_ver = probe_su_version(&args.su_path);
    println!("SU_VER={su_ver}");

    let clean_c = normalize_path(&args.chroot);
    let chroot_path = Path::new(&clean_c);
    let img_path = if args.image.trim().is_empty() {
        None
    } else {
        Some(Path::new(args.image.trim()))
    };

    let rootfs_ok = detect_rootfs_exists(chroot_path);
    if rootfs_ok {
        println!("ROOTFS=1");
        if let Some(pretty) = read_os_pretty_name(chroot_path) {
            println!("PRETTY={pretty}");
        }
        if let Some(ver) = read_distro_version(chroot_path) {
            println!("VER={ver}");
        }
        if is_executable(&chroot_path.join("usr/bin/startxfce4")) {
            println!("DESK_XFCE=1");
        }
        if is_executable(&chroot_path.join("usr/bin/startlxde")) {
            println!("DESK_LXDE=1");
        }
        if is_executable(&chroot_path.join("usr/bin/Xtigervnc"))
            || is_executable(&chroot_path.join("usr/bin/Xvnc"))
        {
            println!("DESK_VNC=1");
        }
    } else if let Some(ip) = img_path.filter(|p| p.is_file()) {
        let _ = ip;
        println!("ROOTFS=1");
        println!("PRETTY=Debian (.img ext4 — stopped)");
    } else {
        println!("ROOTFS=0");
    }

    let script_ok = !args.script.trim().is_empty() && is_executable(Path::new(args.script.trim()));
    println!("SCRIPT={}", if script_ok { 1 } else { 0 });

    let mounts_raw = fs::read_to_string("/proc/mounts").unwrap_or_default();
    let mountinfo_raw = fs::read_to_string("/proc/1/mountinfo").unwrap_or_default();
    let active_mounts = collect_mounts_for(&clean_c, &mounts_raw, &mountinfo_raw);
    for m in &active_mounts {
        println!("MOUNT={m}");
    }

    if let Some(ip) = img_path.filter(|p| p.is_file()) {
        if let Some((used, virt)) = format_image_sizes(ip) {
            println!("SIZE={used} / {virt}");
        }
    } else if chroot_path.is_dir() && clean_c != "/" && clean_c != "/data" {
        let skip_set = build_mount_skip_set(chroot_path, &active_mounts);
        if let Some(bytes) =
            calc_dir_size_same_dev(chroot_path, &skip_set, Duration::from_millis(450))
        {
            println!("SIZE={}", format_human_bytes(bytes));
        }
    }

    let session_dir = default_session_dir_for_chroot(&clean_c);
    let scan = scan_chroot_procs(&clean_c, &session_dir, None);
    println!("PROCS={}", scan.procs.len());
    println!("ORPHANS={}", scan.orphan_count);
    println!("MNT_NS={}", scan.distinct_mnt_ns);
    println!("MEM_KB={}", scan.total_rss_kb);

    if args.include_phantom {
        emit_phantom_block();
    }
    0
}

/// Runs batched inspection of all containers (`id|rootfs|image|script|is_img`) with ONE `/proc` walk.
pub fn run_inspect_all(specs: &[String]) -> i32 {
    if current_euid() != Some(0) {
        return 13;
    }
    let mounts_raw = fs::read_to_string("/proc/mounts").unwrap_or_default();
    let mountinfo_raw = fs::read_to_string("/proc/1/mountinfo").unwrap_or_default();
    let all_roots = snapshot_all_proc_roots();

    for raw in specs {
        let parts: Vec<&str> = raw.split('|').collect();
        if parts.len() < 5 {
            continue;
        }
        let id = parts[0].trim();
        let chroot = normalize_path(parts[1]);
        let image = parts[2].trim();
        let script = parts[3].trim();
        let is_img = parts[4].trim() == "1";
        let chroot_path = Path::new(&chroot);

        println!("{MARKER_BEGIN}{id}");
        let mut exists = detect_rootfs_exists(chroot_path);
        let mlist = collect_mounts_for(&chroot, &mounts_raw, &mountinfo_raw);
        let mounted = if is_img && !image.is_empty() && Path::new(image).is_file() {
            exists = true;
            let exact_mnt = format!(" {chroot} ");
            if let Some(ld) = find_loop_device_for_image(image) {
                println!("LOOP={ld}");
            }
            if let Some((used, virt)) = format_image_sizes(Path::new(image)) {
                println!("IMG_USED={used}");
                println!("IMG_VIRT={virt}");
            }
            mounts_raw.contains(&exact_mnt) || mountinfo_raw.contains(&exact_mnt)
        } else {
            let proc_mnt = format!(" {chroot}/proc ");
            if chroot_path.is_dir() && chroot != "/" && chroot != "/data" {
                let skip_set = build_mount_skip_set(chroot_path, &mlist);
                if let Some(bytes) =
                    calc_dir_size_same_dev(chroot_path, &skip_set, Duration::from_millis(350))
                {
                    println!("SIZE={}", format_human_bytes(bytes));
                }
            }
            mounts_raw.contains(&proc_mnt) || mountinfo_raw.contains(&proc_mnt)
        };

        println!("EXISTS={}", if exists { 1 } else { 0 });
        println!("MOUNTED={}", if mounted { 1 } else { 0 });
        let script_ok = !script.is_empty() && is_executable(Path::new(script));
        println!("SCRIPT={}", if script_ok { 1 } else { 0 });

        if let Some(pretty) = read_os_pretty_name(chroot_path) {
            println!("PRETTY={pretty}");
        }
        if let Some(ver) = read_distro_version(chroot_path) {
            println!("VER={ver}");
        }

        println!("MOUNTS={}", mlist.len());

        let sess_dir = if id == "default" {
            default_session_dir_for_chroot(&chroot)
        } else {
            PathBuf::from(format!("/dev/chroot_sessions/dt_{id}"))
        };
        let sess_count = count_live_sessions_readonly(&sess_dir);
        println!("SESSIONS={sess_count}");

        let scan = scan_chroot_procs(&chroot, &sess_dir, Some(&all_roots));
        println!("PROCS={}", scan.procs.len());
        println!("ORPHANS={}", scan.orphan_count);
        println!("MEM_KB={}", scan.total_rss_kb);
        println!("{MARKER_END}");
    }
    0
}

pub fn detect_rootfs_exists(chroot: &Path) -> bool {
    let has_shell = is_guest_executable(chroot, "bin/bash")
        || is_guest_executable(chroot, "usr/bin/bash")
        || is_guest_executable(chroot, "bin/ash")
        || is_guest_executable(chroot, "bin/sh")
        || is_guest_executable(chroot, "bin/busybox");
    let has_release = chroot.join("etc/debian_version").is_file()
        || chroot.join("etc/os-release").is_file()
        || chroot.join("usr/lib/os-release").is_file()
        || chroot.join("etc/alpine-release").is_file()
        || chroot.join("etc/arch-release").is_file();
    has_shell && has_release
}

/// Checks whether `chroot/<rel>` is executable, resolving absolute guest symlinks
/// (such as Alpine's `/bin/sh -> /bin/busybox`) relative to `chroot`.
pub fn is_guest_executable(chroot: &Path, rel: &str) -> bool {
    let path = chroot.join(rel);
    if is_executable(&path) {
        return true;
    }
    if let Ok(target) = fs::read_link(&path) {
        if let Some(target_str) = target.to_str() {
            if let Some(stripped) = target_str.strip_prefix('/') {
                return is_executable(&chroot.join(stripped));
            }
        }
    }
    false
}

pub fn is_executable(path: &Path) -> bool {
    let Ok(meta) = fs::metadata(path) else {
        return false;
    };
    meta.is_file() && (meta.permissions().mode() & 0o111) != 0
}

pub fn read_os_pretty_name(chroot: &Path) -> Option<String> {
    let text = fs::read_to_string(chroot.join("etc/os-release"))
        .or_else(|_| fs::read_to_string(chroot.join("usr/lib/os-release")))
        .ok()?;
    for line in text.lines() {
        if let Some(rest) = line.strip_prefix("PRETTY_NAME=") {
            let trimmed = rest.trim().trim_matches('"').trim_matches('\'');
            if !trimmed.is_empty() {
                return Some(trimmed.to_string());
            }
        }
    }
    None
}

pub fn read_distro_version(chroot: &Path) -> Option<String> {
    for rel in ["etc/debian_version", "etc/alpine-release"] {
        if let Ok(txt) = fs::read_to_string(chroot.join(rel)) {
            if let Some(first) = txt.lines().next() {
                let t = first.trim();
                if !t.is_empty() {
                    return Some(t.to_string());
                }
            }
        }
    }
    None
}

pub fn collect_mounts_for(chroot: &str, mounts_raw: &str, mountinfo_raw: &str) -> Vec<String> {
    let mut set = BTreeSet::new();
    for line in mounts_raw.lines() {
        if !line.contains(chroot) {
            continue;
        }
        if let Some(mp) = line.split_whitespace().nth(1) {
            if mp == chroot || mp.starts_with(&format!("{chroot}/")) {
                set.insert(mp.to_string());
            }
        }
    }
    for line in mountinfo_raw.lines() {
        if !line.contains(chroot) {
            continue;
        }
        if let Some(mp) = line.split_whitespace().nth(4) {
            if mp == chroot || mp.starts_with(&format!("{chroot}/")) {
                set.insert(mp.to_string());
            }
        }
    }
    set.into_iter().collect()
}

fn format_image_sizes(img: &Path) -> Option<(String, String)> {
    let meta = fs::metadata(img).ok()?;
    let used_bytes = meta.blocks().saturating_mul(512);
    let virt_bytes = meta.len();
    Some((
        format_human_bytes(used_bytes),
        format_human_bytes(virt_bytes),
    ))
}

fn build_mount_skip_set(root: &Path, active_mounts: &[String]) -> HashSet<PathBuf> {
    let mut skip = HashSet::new();
    for m in active_mounts {
        let p = PathBuf::from(m);
        if p != root {
            skip.insert(p);
        }
    }
    for rel in [
        "proc",
        "sys",
        "dev",
        "tmp",
        "sdcard",
        "storage",
        "external_sd",
    ] {
        skip.insert(root.join(rel));
    }
    skip
}

/// Computes single-filesystem disk usage excluding active bind mounts within a strict wall-clock budget.
fn calc_dir_size_same_dev(
    root: &Path,
    skip_mounts: &HashSet<PathBuf>,
    budget: Duration,
) -> Option<u64> {
    let root_meta = fs::symlink_metadata(root).ok()?;
    let root_dev = root_meta.dev();
    let deadline = Instant::now() + budget;
    let mut total: u64 = 0;
    let mut stack = vec![root.to_path_buf()];
    let mut steps: u32 = 0;

    while let Some(dir) = stack.pop() {
        steps = steps.wrapping_add(1);
        if (steps & 0xFF) == 0 && Instant::now() >= deadline {
            return None;
        }
        let Ok(rd) = fs::read_dir(&dir) else {
            continue;
        };
        for entry in rd.flatten() {
            let p = entry.path();
            if skip_mounts.contains(&p) {
                continue;
            }
            let Ok(md) = fs::symlink_metadata(&p) else {
                continue;
            };
            if md.dev() != root_dev {
                continue;
            }
            total = total.saturating_add(md.blocks().saturating_mul(512));
            if md.is_dir() {
                stack.push(p);
            }
        }
    }
    Some(total)
}

pub fn format_human_bytes(bytes: u64) -> String {
    const KB: f64 = 1024.0;
    const MB: f64 = 1024.0 * 1024.0;
    const GB: f64 = 1024.0 * 1024.0 * 1024.0;
    let b = bytes as f64;
    if b >= GB {
        format!("{:.1}G", b / GB)
    } else if b >= MB {
        format!("{:.0}M", b / MB)
    } else if b >= KB {
        format!("{:.0}K", b / KB)
    } else {
        format!("{bytes}B")
    }
}

fn find_loop_device_for_image(image_path: &str) -> Option<String> {
    let out = run_cmd_bounded("losetup", &["-j", image_path], Duration::from_secs(2))?;
    if let Some(first) = out.lines().next() {
        if let Some((dev, _)) = first.split_once(':') {
            let d = dev.trim();
            if !d.is_empty() {
                return Some(d.to_string());
            }
        }
    }
    None
}

fn probe_su_version(su_path: &str) -> String {
    let cand = if su_path.trim().is_empty() {
        "su"
    } else {
        su_path.trim()
    };
    if let Some(out) = run_cmd_bounded(cand, &["-v"], Duration::from_secs(2)) {
        if let Some(line) = out.lines().next() {
            let t = line.trim();
            if !t.is_empty() {
                return t.to_string();
            }
        }
    }
    if let Some(out) = run_cmd_bounded(cand, &["--version"], Duration::from_secs(2)) {
        if let Some(line) = out.lines().next() {
            let t = line.trim();
            if !t.is_empty() {
                return t.to_string();
            }
        }
    }
    String::new()
}

fn emit_phantom_block() {
    let (mon, dc, amc) = thread::scope(|s| {
        let h1 = s.spawn(|| {
            run_cmd_bounded(
                "settings",
                &["get", "global", "settings_enable_monitor_phantom_procs"],
                Duration::from_secs(2),
            )
        });
        let h2 = s.spawn(|| {
            run_cmd_bounded(
                "/system/bin/device_config",
                &["get", "activity_manager", "max_phantom_processes"],
                Duration::from_secs(2),
            )
            .or_else(|| {
                run_cmd_bounded(
                    "device_config",
                    &["get", "activity_manager", "max_phantom_processes"],
                    Duration::from_secs(2),
                )
            })
        });
        let h3 = s.spawn(|| {
            run_cmd_bounded(
                "settings",
                &["get", "global", "activity_manager_constants"],
                Duration::from_secs(2),
            )
        });
        (
            h1.join().ok().flatten(),
            h2.join().ok().flatten(),
            h3.join().ok().flatten(),
        )
    });

    println!("__DT_PHANTOM_BEGIN__");
    if let Some(v) = mon {
        print!("{v}");
        if !v.ends_with('\n') && !v.is_empty() {
            println!();
        }
    }
    println!("__DT_PHANTOM_SEP__");
    if let Some(v) = dc {
        print!("{v}");
        if !v.ends_with('\n') && !v.is_empty() {
            println!();
        }
    }
    println!("__DT_PHANTOM_SEP__");
    if let Some(v) = amc {
        print!("{v}");
        if !v.ends_with('\n') && !v.is_empty() {
            println!();
        }
    }
    println!("__DT_PHANTOM_END__");
}

/// Spawns a subprocess with a hard wall-clock timeout and captures stdout safely.
pub fn run_cmd_bounded(program: &str, args: &[&str], timeout: Duration) -> Option<String> {
    let mut child = Command::new(program)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .ok()?;
    let deadline = Instant::now() + timeout;
    loop {
        match child.try_wait() {
            Ok(Some(_)) => {
                let output = child.wait_with_output().ok()?;
                if output.status.success() {
                    return Some(String::from_utf8_lossy(&output.stdout).into_owned());
                }
                return None;
            }
            Ok(None) => {
                if Instant::now() >= deadline {
                    let _ = child.kill();
                    let _ = child.wait();
                    return None;
                }
                thread::sleep(Duration::from_millis(15));
            }
            Err(_) => return None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn formats_human_bytes_cleanly() {
        assert_eq!(format_human_bytes(512), "512B");
        assert_eq!(format_human_bytes(2048), "2K");
        assert_eq!(format_human_bytes(42 * 1024 * 1024), "42M");
        assert_eq!(format_human_bytes(3 * 1024 * 1024 * 1024), "3.0G");
    }

    #[test]
    fn collects_and_deduplicates_mounts_from_proc() {
        let mounts = "proc /data/local/debian/proc proc rw 0 0\n\
                      tmpfs /data/local/debian-other/tmp tmpfs rw 0 0\n";
        let minfo = "10 1 0:5 / /data/local/debian/proc rw - proc proc rw\n\
                     11 1 0:6 / /data/local/debian/sys rw - sysfs sysfs rw\n";
        let list = collect_mounts_for("/data/local/debian", mounts, minfo);
        assert_eq!(
            list,
            vec!["/data/local/debian/proc", "/data/local/debian/sys"]
        );
    }

    #[test]
    fn detects_alpine_and_debian_rootfs() {
        let base = std::env::temp_dir().join(format!("dt-rt-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(base.join("bin")).unwrap();
        fs::create_dir_all(base.join("etc")).unwrap();
        let sh = base.join("bin/sh");
        fs::write(&sh, "#!/bin/sh\n").unwrap();
        fs::set_permissions(&sh, fs::Permissions::from_mode(0o755)).unwrap();
        fs::write(
            base.join("etc/os-release"),
            "PRETTY_NAME=\"Alpine Linux v3.22\"\n",
        )
        .unwrap();
        fs::write(base.join("etc/alpine-release"), "3.22.0\n").unwrap();

        assert!(detect_rootfs_exists(&base));
        assert_eq!(
            read_os_pretty_name(&base).as_deref(),
            Some("Alpine Linux v3.22")
        );
        assert_eq!(read_distro_version(&base).as_deref(), Some("3.22.0"));

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn detects_alpine_absolute_busybox_symlink_rootfs() {
        let base = std::env::temp_dir().join(format!("dt-rt-alp-sym-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(base.join("bin")).unwrap();
        fs::create_dir_all(base.join("etc")).unwrap();
        let bb = base.join("bin/busybox");
        fs::write(&bb, "#!/bin/sh\n").unwrap();
        fs::set_permissions(&bb, fs::Permissions::from_mode(0o755)).unwrap();
        std::os::unix::fs::symlink("/bin/busybox", base.join("bin/sh")).unwrap();
        std::os::unix::fs::symlink("/bin/busybox", base.join("bin/ash")).unwrap();
        fs::write(base.join("etc/alpine-release"), "3.25.1\n").unwrap();

        assert!(is_guest_executable(&base, "bin/sh"));
        assert!(is_guest_executable(&base, "bin/ash"));
        assert!(detect_rootfs_exists(&base));

        let _ = fs::remove_dir_all(&base);
    }
}
