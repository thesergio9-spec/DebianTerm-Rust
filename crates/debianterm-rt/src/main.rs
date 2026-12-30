#![forbid(unsafe_code)]

mod inspect;
mod procfs;
mod reap;
mod services;
mod sparse;

use std::env;
use std::process::ExitCode;

use inspect::{run_inspect, run_inspect_all, InspectArgs};
use reap::{
    run_cleanup, run_kill_pid, run_kill_tree, run_procs, run_session_exit, SessionExitArgs,
};
use services::run_services;
use sparse::run_copy_sparse;

const VERSION: &str = env!("CARGO_PKG_VERSION");

fn main() -> ExitCode {
    let args: Vec<String> = env::args().skip(1).collect();
    let Some(cmd) = args.first().map(String::as_str) else {
        print_usage();
        return ExitCode::from(2);
    };

    let code = match cmd {
        "version" | "--version" | "-v" => {
            println!("debianterm-rt {VERSION}");
            0
        }
        "inspect" => parse_and_run_inspect(&args[1..]),
        "inspect-all" => run_inspect_all(&args[1..]),
        "procs" => parse_and_run_procs(&args[1..]),
        "cleanup" => parse_and_run_cleanup(&args[1..]),
        "kill" => parse_and_run_kill(&args[1..]),
        "session-exit" => parse_and_run_session_exit(&args[1..]),
        "kill-tree" => parse_and_run_kill_tree(&args[1..]),
        "services" => parse_and_run_services(&args[1..]),
        "copy-sparse" => parse_and_run_copy_sparse(&args[1..]),
        _ => {
            eprintln!("Unknown subcommand: {cmd}");
            print_usage();
            2
        }
    };

    ExitCode::from(u8::try_from(code).unwrap_or(1))
}

fn parse_and_run_inspect(args: &[String]) -> i32 {
    let mut cfg = InspectArgs {
        chroot: "/data/local/debian".to_string(),
        script: "/data/local/bin/debian".to_string(),
        image: String::new(),
        su_path: "su".to_string(),
        include_phantom: false,
    };
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--chroot" if i + 1 < args.len() => {
                cfg.chroot = args[i + 1].clone();
                i += 2;
            }
            "--script" if i + 1 < args.len() => {
                cfg.script = args[i + 1].clone();
                i += 2;
            }
            "--image" if i + 1 < args.len() => {
                cfg.image = args[i + 1].clone();
                i += 2;
            }
            "--su" if i + 1 < args.len() => {
                cfg.su_path = args[i + 1].clone();
                i += 2;
            }
            "--phantom" => {
                cfg.include_phantom = true;
                i += 1;
            }
            _ => i += 1,
        }
    }
    run_inspect(&cfg)
}

fn parse_and_run_procs(args: &[String]) -> i32 {
    let mut chroot = "/data/local/debian".to_string();
    let mut session_dir: Option<String> = None;
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--chroot" if i + 1 < args.len() => {
                chroot = args[i + 1].clone();
                i += 2;
            }
            "--session-dir" if i + 1 < args.len() => {
                session_dir = Some(args[i + 1].clone());
                i += 2;
            }
            _ => i += 1,
        }
    }
    run_procs(&chroot, session_dir.as_deref())
}

fn parse_and_run_cleanup(args: &[String]) -> i32 {
    let mut chroot = "/data/local/debian".to_string();
    let mut session_dir: Option<String> = None;
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--chroot" if i + 1 < args.len() => {
                chroot = args[i + 1].clone();
                i += 2;
            }
            "--session-dir" if i + 1 < args.len() => {
                session_dir = Some(args[i + 1].clone());
                i += 2;
            }
            _ => i += 1,
        }
    }
    run_cleanup(&chroot, session_dir.as_deref())
}

fn parse_and_run_kill(args: &[String]) -> i32 {
    let mut chroot = "/data/local/debian".to_string();
    let mut pid: Option<u32> = None;
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--chroot" if i + 1 < args.len() => {
                chroot = args[i + 1].clone();
                i += 2;
            }
            "--pid" if i + 1 < args.len() => {
                pid = args[i + 1].parse::<u32>().ok();
                i += 2;
            }
            _ => i += 1,
        }
    }
    let Some(target_pid) = pid else {
        eprintln!("Missing valid --pid <PID>");
        return 2;
    };
    run_kill_pid(&chroot, target_pid)
}

fn parse_and_run_session_exit(args: &[String]) -> i32 {
    let mut cfg = SessionExitArgs {
        chroot: "/data/local/debian".to_string(),
        session_dir: None,
        session_id: String::new(),
        owner_pid: None,
        kill_all: false,
        allow_stale_ns: true,
    };
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--chroot" if i + 1 < args.len() => {
                cfg.chroot = args[i + 1].clone();
                i += 2;
            }
            "--session-dir" if i + 1 < args.len() => {
                cfg.session_dir = Some(args[i + 1].clone());
                i += 2;
            }
            "--session-id" if i + 1 < args.len() => {
                cfg.session_id = args[i + 1].clone();
                i += 2;
            }
            "--owner-pid" if i + 1 < args.len() => {
                cfg.owner_pid = args[i + 1].parse::<u32>().ok();
                i += 2;
            }
            "--kill-all" => {
                cfg.kill_all = true;
                i += 1;
            }
            "--no-stale-ns" => {
                cfg.allow_stale_ns = false;
                i += 1;
            }
            _ => i += 1,
        }
    }
    run_session_exit(&cfg)
}

fn parse_and_run_kill_tree(args: &[String]) -> i32 {
    let mut pids: Vec<u32> = Vec::new();
    let mut grace_ms: u64 = 1000;
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--pids" if i + 1 < args.len() => {
                for tok in args[i + 1].split([',', ' ']) {
                    if let Ok(p) = tok.trim().parse::<u32>() {
                        pids.push(p);
                    }
                }
                i += 2;
            }
            "--grace-ms" if i + 1 < args.len() => {
                if let Ok(g) = args[i + 1].parse::<u64>() {
                    grace_ms = g;
                }
                i += 2;
            }
            _ => i += 1,
        }
    }
    run_kill_tree(&pids, grace_ms)
}

fn parse_and_run_services(args: &[String]) -> i32 {
    let mut chroot = "/data/local/debian".to_string();
    let mut session_dir: Option<String> = None;
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--chroot" if i + 1 < args.len() => {
                chroot = args[i + 1].clone();
                i += 2;
            }
            "--session-dir" if i + 1 < args.len() => {
                session_dir = Some(args[i + 1].clone());
                i += 2;
            }
            _ => i += 1,
        }
    }
    run_services(&chroot, session_dir.as_deref())
}

fn parse_and_run_copy_sparse(args: &[String]) -> i32 {
    let mut src = String::new();
    let mut dst = String::new();
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--src" if i + 1 < args.len() => {
                src = args[i + 1].clone();
                i += 2;
            }
            "--dst" if i + 1 < args.len() => {
                dst = args[i + 1].clone();
                i += 2;
            }
            _ => i += 1,
        }
    }
    run_copy_sparse(&src, &dst)
}

fn print_usage() {
    eprintln!(
        "debianterm-rt {VERSION}\n\
         Usage:\n\
           debianterm-rt version\n\
           debianterm-rt inspect --chroot <path> --script <path> [--image <path>] [--su <path>] [--phantom]\n\
           debianterm-rt inspect-all <id|rootfs|image|script|is_img>...\n\
           debianterm-rt procs --chroot <path> [--session-dir <path>]\n\
           debianterm-rt cleanup --chroot <path> [--session-dir <path>]\n\
           debianterm-rt kill --chroot <path> --pid <pid>\n\
           debianterm-rt session-exit --chroot <path> [--session-dir <dir>] [--session-id <sid>] [--owner-pid <pid>] [--kill-all] [--no-stale-ns]\n\
           debianterm-rt kill-tree --pids <p1,p2,...> [--grace-ms <ms>]\n\
           debianterm-rt services --chroot <path> [--session-dir <path>]\n\
           debianterm-rt copy-sparse --src <path> --dst <path>"
    );
}
