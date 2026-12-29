#![forbid(unsafe_code)]

use std::fs;
use std::path::Path;

use crate::inspect::is_executable;
use crate::procfs::{
    current_euid, default_session_dir_for_chroot, normalize_path, scan_chroot_procs, ChrootProc,
};

struct ServiceDef {
    id: &'static str,
    bins: &'static [&'static str],
    comm_exact: &'static [&'static str],
    comm_prefix: &'static str,
}

const CATALOG: &[ServiceDef] = &[
    ServiceDef {
        id: "sshd",
        bins: &["usr/sbin/sshd", "sbin/sshd"],
        comm_exact: &["sshd"],
        comm_prefix: "",
    },
    ServiceDef {
        id: "tailscaled",
        bins: &["usr/sbin/tailscaled", "usr/bin/tailscaled"],
        comm_exact: &["tailscaled"],
        comm_prefix: "",
    },
    ServiceDef {
        id: "nginx",
        bins: &["usr/sbin/nginx", "sbin/nginx"],
        comm_exact: &["nginx"],
        comm_prefix: "",
    },
    ServiceDef {
        id: "mariadb",
        bins: &[
            "usr/sbin/mariadbd",
            "usr/sbin/mysqld",
            "usr/bin/mariadbd",
            "usr/bin/mysqld",
        ],
        comm_exact: &["mariadbd", "mysqld"],
        comm_prefix: "",
    },
    ServiceDef {
        id: "redis",
        bins: &["usr/bin/redis-server", "usr/sbin/redis-server"],
        comm_exact: &["redis-server"],
        comm_prefix: "",
    },
    ServiceDef {
        id: "postgresql",
        bins: &["usr/bin/postgres", "usr/sbin/postgres"],
        comm_exact: &["postgres"],
        comm_prefix: "",
    },
    ServiceDef {
        id: "php-fpm",
        bins: &["usr/sbin/php-fpm", "usr/bin/php-fpm"],
        comm_exact: &[],
        comm_prefix: "php-fpm",
    },
    ServiceDef {
        id: "cron",
        bins: &["usr/sbin/cron", "usr/sbin/crond", "sbin/crond"],
        comm_exact: &["cron", "crond"],
        comm_prefix: "",
    },
    ServiceDef {
        id: "dockerd",
        bins: &["usr/bin/dockerd", "usr/sbin/dockerd"],
        comm_exact: &["dockerd"],
        comm_prefix: "",
    },
];

/// Summarizes live status of a catalog service inside a chroot.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ServiceRuntimeInfo {
    pub id: String,
    pub installed: bool,
    pub running: bool,
    pub main_pid: u32,
    pub proc_count: usize,
    pub total_rss_kb: u64,
}

/// Probes installed & running services inside `chroot` in one native `/proc` pass (~15 ms).
pub fn run_services(chroot: &str, session_dir_override: Option<&str>) -> i32 {
    if current_euid() != Some(0) {
        return 13;
    }
    let clean_c = normalize_path(chroot);
    let chroot_path = Path::new(&clean_c);
    let sess_dir = match session_dir_override.filter(|s| !s.trim().is_empty()) {
        Some(d) => Path::new(d.trim()).to_path_buf(),
        None => default_session_dir_for_chroot(&clean_c),
    };
    let scan = scan_chroot_procs(&clean_c, &sess_dir, None);

    let mut installed_total = 0usize;
    let mut running_total = 0usize;
    let mut rss_total = 0u64;

    for def in CATALOG {
        let info = evaluate_service(def, chroot_path, &scan.procs);
        if info.installed {
            installed_total += 1;
        }
        if info.running {
            running_total += 1;
            rss_total = rss_total.saturating_add(info.total_rss_kb);
        }
        println!(
            "SVC={}|{}|{}|{}|{}|{}",
            info.id,
            if info.installed { 1 } else { 0 },
            if info.running { 1 } else { 0 },
            info.main_pid,
            info.proc_count,
            info.total_rss_kb
        );
    }

    // Also report user custom scripts under /root/.debianterm/services.d/*.sh
    let custom_dir = chroot_path.join("root/.debianterm/services.d");
    if let Ok(rd) = fs::read_dir(&custom_dir) {
        let mut names: Vec<String> = Vec::new();
        for entry in rd.flatten() {
            let p = entry.path();
            if p.is_file() {
                if let Some(name) = entry.file_name().to_str() {
                    if !name.starts_with('.') {
                        names.push(name.to_string());
                    }
                }
            }
        }
        names.sort();
        for name in names {
            println!("CUSTOM_SVC={name}|/root/.debianterm/services.d/{name}");
        }
    }

    println!("TOTAL_SERVICES={installed_total}|{running_total}|{rss_total}");
    0
}

fn evaluate_service(def: &ServiceDef, chroot: &Path, procs: &[ChrootProc]) -> ServiceRuntimeInfo {
    let mut matching: Vec<&ChrootProc> = Vec::new();
    for p in procs {
        if matches_service_comm(def, &p.comm) {
            matching.push(p);
        }
    }

    let running = !matching.is_empty();
    let installed = running || is_service_binary_present(def, chroot);
    let main_pid = pick_master_pid(&matching);
    let total_rss_kb: u64 = matching.iter().map(|p| p.rss_kb).sum();

    ServiceRuntimeInfo {
        id: def.id.to_string(),
        installed,
        running,
        main_pid,
        proc_count: matching.len(),
        total_rss_kb,
    }
}

fn matches_service_comm(def: &ServiceDef, comm: &str) -> bool {
    if def.comm_exact.contains(&comm) {
        return true;
    }
    !def.comm_prefix.is_empty() && comm.starts_with(def.comm_prefix)
}

fn pick_master_pid(procs: &[&ChrootProc]) -> u32 {
    if procs.is_empty() {
        return 0;
    }
    // Prefer a process whose ppid is 1 (master/init child), otherwise smallest PID.
    procs
        .iter()
        .filter(|p| p.ppid == 1)
        .map(|p| p.pid)
        .min()
        .unwrap_or_else(|| procs.iter().map(|p| p.pid).min().unwrap_or(0))
}

fn is_service_binary_present(def: &ServiceDef, chroot: &Path) -> bool {
    for rel in def.bins {
        if is_executable(&chroot.join(rel)) {
            return true;
        }
    }
    if def.id == "php-fpm" {
        for dir_rel in ["usr/sbin", "usr/bin"] {
            if has_executable_with_prefix(&chroot.join(dir_rel), "php-fpm") {
                return true;
            }
        }
    } else if def.id == "postgresql" {
        let pg_root = chroot.join("usr/lib/postgresql");
        if let Ok(rd) = fs::read_dir(&pg_root) {
            for entry in rd.flatten() {
                if is_executable(&entry.path().join("bin/postgres")) {
                    return true;
                }
            }
        }
    }
    false
}

fn has_executable_with_prefix(dir: &Path, prefix: &str) -> bool {
    let Ok(rd) = fs::read_dir(dir) else {
        return false;
    };
    for entry in rd.flatten() {
        if let Some(name) = entry.file_name().to_str() {
            if name.starts_with(prefix) && is_executable(&entry.path()) {
                return true;
            }
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::procfs::ProcRole;
    use std::os::unix::fs::PermissionsExt;

    fn make_proc(pid: u32, ppid: u32, comm: &str, rss_kb: u64) -> ChrootProc {
        ChrootProc {
            pid,
            ppid,
            rss_kb,
            state: 'S',
            comm: comm.to_string(),
            cmdline: comm.to_string(),
            session_id: String::new(),
            is_keepalive: true,
            role: ProcRole::Daemon,
        }
    }

    #[test]
    fn aggregates_master_pid_and_worker_rss() {
        let procs = vec![
            make_proc(7776, 1, "php-fpm8.4", 2000),
            make_proc(7777, 7776, "php-fpm8.4", 100000),
            make_proc(7778, 7776, "php-fpm8.4", 95000),
            make_proc(7796, 1, "nginx", 8500),
            make_proc(31731, 7796, "nginx", 9500),
        ];
        let php_def = CATALOG.iter().find(|d| d.id == "php-fpm").unwrap();
        let php_info = evaluate_service(php_def, Path::new("/nonexistent"), &procs);
        assert!(php_info.installed && php_info.running);
        assert_eq!(php_info.main_pid, 7776);
        assert_eq!(php_info.proc_count, 3);
        assert_eq!(php_info.total_rss_kb, 197_000);

        let nginx_def = CATALOG.iter().find(|d| d.id == "nginx").unwrap();
        let nginx_info = evaluate_service(nginx_def, Path::new("/nonexistent"), &procs);
        assert_eq!(nginx_info.main_pid, 7796);
        assert_eq!(nginx_info.proc_count, 2);
        assert_eq!(nginx_info.total_rss_kb, 18_000);
    }

    #[test]
    fn detects_versioned_php_fpm_and_postgres_binaries() {
        let base = std::env::temp_dir().join(format!("dt-svc-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(base.join("usr/sbin")).unwrap();
        fs::create_dir_all(base.join("usr/lib/postgresql/17/bin")).unwrap();

        let php = base.join("usr/sbin/php-fpm8.4");
        fs::write(&php, "#!/bin/sh\n").unwrap();
        fs::set_permissions(&php, fs::Permissions::from_mode(0o755)).unwrap();

        let pg = base.join("usr/lib/postgresql/17/bin/postgres");
        fs::write(&pg, "#!/bin/sh\n").unwrap();
        fs::set_permissions(&pg, fs::Permissions::from_mode(0o755)).unwrap();

        let php_def = CATALOG.iter().find(|d| d.id == "php-fpm").unwrap();
        let pg_def = CATALOG.iter().find(|d| d.id == "postgresql").unwrap();
        let ssh_def = CATALOG.iter().find(|d| d.id == "sshd").unwrap();

        assert!(is_service_binary_present(php_def, &base));
        assert!(is_service_binary_present(pg_def, &base));
        assert!(!is_service_binary_present(ssh_def, &base));

        let _ = fs::remove_dir_all(&base);
    }
}
