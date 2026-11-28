//! Thin JNI `cdylib` exposing `debianterm-core` and `debianterm-pty` engines as `libdebianterm_core.so`.

pub mod terminal_jni;

use debianterm_core::rfb::{FrameRect, decode_bgrx_into_argb};
use debianterm_core::sixel::{SixelConfig, SixelDecoder};
use debianterm_core::tar::{ExtractOptions, delete_recursively_no_follow, extract_tar_xz_file};
use debianterm_pty::{close_raw_fd, create_subprocess, set_pty_window_size_fd, wait_for_pid};
use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JIntArray, JObject, JObjectArray, JString};
use jni::sys::{jboolean, jint, jintArray, jlong, jstring};
use std::path::Path;
use std::ptr;

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeCoreVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    match env.new_string("debianterm-core/0.2.0 (safe-rust+pty+jni)") {
        Ok(s) => s.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeDecodeSixel(
    env: JNIEnv,
    _class: JClass,
    payload: JByteArray,
    transparent_bg: jboolean,
    default_bg_argb: jint,
) -> jintArray {
    let Ok(bytes) = env.convert_byte_array(&payload) else {
        return ptr::null_mut();
    };
    let bg = default_bg_argb as u32;
    let cfg = if transparent_bg != 0 {
        SixelConfig::transparent(bg)
    } else {
        SixelConfig::opaque(bg)
    };
    let mut dec = SixelDecoder::new(cfg);
    dec.feed_bytes(&bytes);
    let Some(img) = dec.finish() else {
        return ptr::null_mut();
    };
    let Some(total_ints) = img.pixels.len().checked_add(2) else {
        return ptr::null_mut();
    };
    let Ok(out) = env.new_int_array(total_ints as i32) else {
        return ptr::null_mut();
    };
    let mut packed = Vec::with_capacity(total_ints);
    packed.push(img.width_px as jint);
    packed.push(img.height_px as jint);
    packed.extend(img.pixels.iter().map(|&px| px as jint));
    if env.set_int_array_region(&out, 0, &packed).is_err() {
        return ptr::null_mut();
    }
    out.into_raw()
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeExtractTarXz(
    mut env: JNIEnv,
    _class: JClass,
    tar_xz_path: JString,
    dest_root: JString,
    skip_dev_entries: jboolean,
) -> jlong {
    let Ok(src_jstr) = env.get_string(&tar_xz_path) else {
        return -1;
    };
    let Ok(dst_jstr) = env.get_string(&dest_root) else {
        return -1;
    };
    let src: String = src_jstr.into();
    let dst: String = dst_jstr.into();
    let opts = ExtractOptions {
        skip_dev_entries: skip_dev_entries != 0,
    };
    match extract_tar_xz_file(Path::new(&src), Path::new(&dst), opts, None, None) {
        Ok(stats) => stats.entries_extracted as jlong,
        Err(err) => {
            let _ = env.throw_new("java/io/IOException", err.to_string());
            -1
        }
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeDeleteRecursivelyNoFollow(
    mut env: JNIEnv,
    _class: JClass,
    target_path: JString,
) -> jboolean {
    let Ok(p_jstr) = env.get_string(&target_path) else {
        return 0;
    };
    let path_str: String = p_jstr.into();
    if delete_recursively_no_follow(Path::new(&path_str)).is_ok() {
        1
    } else {
        0
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeDecodeRfbBgrx(
    env: JNIEnv,
    _class: JClass,
    src_bgrx: JByteArray,
    dst_pixels: JIntArray,
    fb_w: jint,
    fb_h: jint,
    rx: jint,
    ry: jint,
    rw: jint,
    rh: jint,
) -> jboolean {
    if fb_w <= 0 || fb_h <= 0 || rx < 0 || ry < 0 || rw <= 0 || rh <= 0 {
        return 0;
    }
    let Ok(src) = env.convert_byte_array(&src_bgrx) else {
        return 0;
    };
    let Some(pixel_count) = (fb_w as usize).checked_mul(fb_h as usize) else {
        return 0;
    };
    let mut existing = vec![0i32; pixel_count];
    if env.get_int_array_region(&dst_pixels, 0, &mut existing).is_err() {
        return 0;
    }
    let mut argb: Vec<u32> = existing.iter().map(|&p| p as u32).collect();
    decode_bgrx_into_argb(
        &src,
        &mut argb,
        fb_w as usize,
        fb_h as usize,
        FrameRect {
            x: rx as usize,
            y: ry as usize,
            width: rw as usize,
            height: rh as usize,
        },
    );
    for (dst, &px) in existing.iter_mut().zip(argb.iter()) {
        *dst = px as jint;
    }
    if env.set_int_array_region(&dst_pixels, 0, &existing).is_err() {
        return 0;
    }
    1
}

fn read_jstring_array(env: &mut JNIEnv, arr: &JObjectArray) -> Option<Vec<String>> {
    if arr.is_null() {
        return Some(Vec::new());
    }
    let len = env.get_array_length(arr).ok()?;
    let mut out = Vec::with_capacity(len as usize);
    for i in 0..len {
        let obj: JObject = env.get_object_array_element(arr, i).ok()?;
        if obj.is_null() {
            continue;
        }
        let jstr = JString::from(obj);
        let s: String = env.get_string(&jstr).ok()?.into();
        out.push(s);
    }
    Some(out)
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeCreateSubprocess(
    mut env: JNIEnv,
    _class: JClass,
    cmd: JString,
    cwd: JString,
    args: JObjectArray,
    env_vars: JObjectArray,
    process_id: JIntArray,
    rows: jint,
    cols: jint,
    cell_width: jint,
    cell_height: jint,
) -> jint {
    let Ok(cmd_s) = env.get_string(&cmd) else { return -1; };
    let Ok(cwd_s) = env.get_string(&cwd) else { return -1; };
    let cmd_str: String = cmd_s.into();
    let cwd_str: String = cwd_s.into();
    let arg_vec = read_jstring_array(&mut env, &args).unwrap_or_default();
    let env_vec = read_jstring_array(&mut env, &env_vars).unwrap_or_default();
    let arg_refs: Vec<&str> = arg_vec.iter().map(String::as_str).collect();
    let env_refs: Vec<&str> = env_vec.iter().map(String::as_str).collect();

    match create_subprocess(
        &cmd_str,
        &cwd_str,
        &arg_refs,
        &env_refs,
        rows.max(1) as u16,
        cols.max(1) as u16,
        cell_width.max(1) as u16,
        cell_height.max(1) as u16,
    ) {
        Ok(proc_handle) => {
            let (fd, pid) = proc_handle.into_raw_fd_and_pid();
            let _ = env.set_int_array_region(&process_id, 0, &[pid as jint]);
            fd as jint
        }
        Err(_) => -1,
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeSetPtyWindowSize(
    _env: JNIEnv,
    _class: JClass,
    fd: jint,
    rows: jint,
    cols: jint,
    cell_width: jint,
    cell_height: jint,
) {
    let _ = set_pty_window_size_fd(
        fd,
        rows.max(1) as u16,
        cols.max(1) as u16,
        cell_width.max(1) as u16,
        cell_height.max(1) as u16,
    );
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeWaitFor(
    _env: JNIEnv,
    _class: JClass,
    pid: jint,
) -> jint {
    wait_for_pid(pid).unwrap_or(-1) as jint
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeClose(
    _env: JNIEnv,
    _class: JClass,
    fd: jint,
) {
    let _ = close_raw_fd(fd);
}
