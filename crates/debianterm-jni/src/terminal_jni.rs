//! Terminal emulator, rendering snapshot, search, viewport, and key/width JNI exports.

use debianterm_core::terminal::key_handler::get_code;
use debianterm_core::terminal::style::NUM_INDEXED_COLORS;
use debianterm_core::terminal::{RecordingOutput, TerminalEmulator, TerminalSearch, wcwidth};
use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JIntArray, JString};
use jni::sys::{jboolean, jbyteArray, jdouble, jint, jintArray, jlong, jlongArray, jobjectArray, jstring};
use std::collections::HashMap;
use std::ptr;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, OnceLock};

static NEXT_TERM_HANDLE: AtomicI64 = AtomicI64::new(1);
static TERM_REGISTRY: OnceLock<Mutex<HashMap<jlong, TerminalEmulator<RecordingOutput>>>> =
    OnceLock::new();

fn registry() -> &'static Mutex<HashMap<jlong, TerminalEmulator<RecordingOutput>>> {
    TERM_REGISTRY.get_or_init(|| Mutex::new(HashMap::new()))
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermCreate(
    _env: JNIEnv,
    _class: JClass,
    cols: jint,
    rows: jint,
    cell_w: jint,
    cell_h: jint,
    transcript_rows: jint,
) -> jlong {
    let tx = if transcript_rows > 0 { Some(transcript_rows as usize) } else { None };
    let emu = TerminalEmulator::new(
        RecordingOutput::default(),
        cols.max(2) as usize,
        rows.max(2) as usize,
        cell_w.max(1) as usize,
        cell_h.max(1) as usize,
        tx,
    );
    let handle = NEXT_TERM_HANDLE.fetch_add(1, Ordering::Relaxed);
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    map.insert(handle, emu);
    handle
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermAppend(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    data: JByteArray,
) -> jbyteArray {
    let Ok(len) = env.get_array_length(&data) else {
        return ptr::null_mut();
    };
    native_term_append_slice(env, handle, &data, len)
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermAppendLen(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    data: JByteArray,
    length: jint,
) -> jbyteArray {
    native_term_append_slice(env, handle, &data, length)
}

fn native_term_append_slice(
    env: JNIEnv,
    handle: jlong,
    data: &JByteArray,
    length: jint,
) -> jbyteArray {
    let Ok(arr_len) = env.get_array_length(data) else {
        return ptr::null_mut();
    };
    let copy_len = length.max(0).min(arr_len) as usize;
    let mut raw = vec![0i8; copy_len];
    if copy_len > 0 && env.get_byte_array_region(data, 0, &mut raw).is_err() {
        return ptr::null_mut();
    }
    let bytes: Vec<u8> = raw.into_iter().map(|b| b as u8).collect();
    let reply = {
        let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get_mut(&handle) else {
            return ptr::null_mut();
        };
        emu.append(&bytes);
        std::mem::take(&mut emu.output.written)
    };
    match env.byte_array_from_slice(&reply) {
        Ok(arr) => arr.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermResize(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    cols: jint,
    rows: jint,
    cell_w: jint,
    cell_h: jint,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.resize(
            cols.max(2) as usize,
            rows.max(2) as usize,
            cell_w.max(1) as usize,
            cell_h.max(1) as usize,
        );
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermGetState(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jintArray {
    let state = {
        let map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get(&handle) else {
            return ptr::null_mut();
        };
        let base_abs = emu.screen().base_absolute_row as u64;
        let flags: jint = (i32::from(emu.should_cursor_be_visible()))
            | (i32::from(emu.is_reverse_video()) << 1)
            | (i32::from(emu.is_following_output()) << 2)
            | (i32::from(emu.is_auto_scroll_disabled()) << 3)
            | (i32::from(emu.is_cursor_keys_application_mode()) << 4)
            | (i32::from(emu.is_keypad_application_mode()) << 5)
            | (i32::from(emu.is_mouse_tracking_active()) << 6)
            | (i32::from(emu.is_cursor_enabled()) << 7)
            | (i32::from(emu.is_sixel_enabled()) << 8)
            | (i32::from(emu.is_erase_settle_active()) << 9);
        [
            emu.get_cursor_row() as jint,
            emu.get_cursor_col() as jint,
            emu.get_cursor_style() as jint,
            i32::from(emu.is_alternate_buffer_active()),
            emu.get_top_row() as jint,
            emu.get_max_top_row() as jint,
            i32::from(emu.is_synchronized_output_active()),
            emu.output.bell_count as jint,
            emu.get_scroll_counter() as jint,
            emu.screen().active_transcript_rows as jint,
            (base_abs >> 32) as jint,
            (base_abs & 0xFFFF_FFFF) as jint,
            flags,
            emu.get_visual_rows() as jint,
            emu.output.colors_changed as jint,
        ]
    };
    let Ok(arr) = env.new_int_array(state.len() as i32) else {
        return ptr::null_mut();
    };
    if env.set_int_array_region(&arr, 0, &state).is_err() {
        return ptr::null_mut();
    }
    arr.into_raw()
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermGetPalette(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jintArray {
    let palette: Vec<jint> = {
        let map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get(&handle) else {
            return ptr::null_mut();
        };
        emu.colors.current_colors.iter().map(|&c| c as jint).collect()
    };
    let Ok(arr) = env.new_int_array(palette.len() as i32) else {
        return ptr::null_mut();
    };
    if env.set_int_array_region(&arr, 0, &palette).is_err() {
        return ptr::null_mut();
    }
    arr.into_raw()
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermGetRowsText(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    start_row: jint,
    end_row_excl: jint,
) -> jobjectArray {
    let rows_vec: Vec<String> = {
        let map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get(&handle) else {
            return ptr::null_mut();
        };
        let screen = emu.screen();
        let count = (end_row_excl - start_row).max(0) as usize;
        let mut out = Vec::with_capacity(count);
        for r in start_row..end_row_excl {
            if let Some(line) = screen.line_at_external(r) {
                out.push(line.slice_str().iter().collect());
            } else {
                out.push(String::new());
            }
        }
        out
    };
    let Ok(initial) = env.new_string("") else {
        return ptr::null_mut();
    };
    let Ok(arr) = env.new_object_array(rows_vec.len() as i32, "java/lang/String", initial) else {
        return ptr::null_mut();
    };
    for (idx, text) in rows_vec.iter().enumerate() {
        let Ok(js) = env.new_string(text) else {
            return ptr::null_mut();
        };
        if env.set_object_array_element(&arr, idx as i32, js).is_err() {
            return ptr::null_mut();
        }
    }
    arr.into_raw()
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermGetRowsStyles(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    start_row: jint,
    end_row_excl: jint,
) -> jlongArray {
    let styles: Vec<jlong> = {
        let map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get(&handle) else {
            return ptr::null_mut();
        };
        let screen = emu.screen();
        let row_cnt = (end_row_excl - start_row).max(0) as usize;
        let mut out = Vec::with_capacity(row_cnt * screen.columns);
        for r in start_row..end_row_excl {
            for c in 0..screen.columns {
                out.push(screen.get_style_at(r, c) as jlong);
            }
        }
        out
    };
    let Ok(arr) = env.new_long_array(styles.len() as i32) else {
        return ptr::null_mut();
    };
    if !styles.is_empty() && env.set_long_array_region(&arr, 0, &styles).is_err() {
        return ptr::null_mut();
    }
    arr.into_raw()
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermGetSixelMeta(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jintArray {
    let packed: Vec<jint> = {
        let map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get(&handle) else {
            return ptr::null_mut();
        };
        let sixels = &emu.screen().sixel_images;
        let mut out = Vec::with_capacity(sixels.len() * 7);
        for img in sixels {
            let abs = img.anchor_absolute_row as u64;
            out.push(img.width_px as jint);
            out.push(img.height_px as jint);
            out.push((abs >> 32) as jint);
            out.push((abs & 0xFFFF_FFFF) as jint);
            out.push(img.anchor_col as jint);
            out.push(img.row_span as jint);
            out.push(img.col_span as jint);
        }
        out
    };
    let Ok(arr) = env.new_int_array(packed.len() as i32) else {
        return ptr::null_mut();
    };
    if !packed.is_empty() && env.set_int_array_region(&arr, 0, &packed).is_err() {
        return ptr::null_mut();
    }
    arr.into_raw()
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermGetSixelPixels(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    index: jint,
) -> jintArray {
    if index < 0 {
        return ptr::null_mut();
    }
    let pixels: Vec<jint> = {
        let map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get(&handle) else {
            return ptr::null_mut();
        };
        let Some(img) = emu.screen().sixel_images.get(index as usize) else {
            return ptr::null_mut();
        };
        img.pixels.iter().map(|&p| p as jint).collect()
    };
    let Ok(arr) = env.new_int_array(pixels.len() as i32) else {
        return ptr::null_mut();
    };
    if !pixels.is_empty() && env.set_int_array_region(&arr, 0, &pixels).is_err() {
        return ptr::null_mut();
    }
    arr.into_raw()
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermGetTranscript(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    let text = {
        let map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get(&handle) else {
            return ptr::null_mut();
        };
        emu.screen().get_transcript_text_with_full_lines_joined()
    };
    match env.new_string(&text) {
        Ok(s) => s.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermGetTitle(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    let title = {
        let map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get(&handle) else {
            return ptr::null_mut();
        };
        emu.get_title().to_string()
    };
    match env.new_string(&title) {
        Ok(s) => s.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermPopClipboard(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    let popped = {
        let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get_mut(&handle) else {
            return ptr::null_mut();
        };
        if emu.output.clipboard_copies.is_empty() {
            return ptr::null_mut();
        }
        emu.output.clipboard_copies.remove(0)
    };
    match env.new_string(&popped) {
        Ok(s) => s.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermGetSelectedText(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    x1: jint,
    y1: jint,
    x2: jint,
    y2: jint,
    join_back: jboolean,
    join_full: jboolean,
) -> jstring {
    let text = {
        let map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get(&handle) else {
            return ptr::null_mut();
        };
        emu.screen()
            .get_selected_text(x1, y1, x2, y2, join_back != 0, join_full != 0)
    };
    match env.new_string(&text) {
        Ok(s) => s.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermSearch(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    query: JString,
    case_sensitive: jboolean,
) -> jintArray {
    let Ok(q_jstr) = env.get_string(&query) else {
        return ptr::null_mut();
    };
    let q: String = q_jstr.into();
    let packed: Vec<jint> = {
        let map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get(&handle) else {
            return ptr::null_mut();
        };
        let hits = TerminalSearch::search(emu.screen(), &q, case_sensitive != 0);
        let mut out = Vec::with_capacity(hits.len() * 4);
        for m in hits {
            out.push((m.absolute_row as u64 >> 32) as jint);
            out.push((m.absolute_row as u64 & 0xFFFF_FFFF) as jint);
            out.push(m.external_row as jint);
            out.push(((m.start_col as jint) << 16) | (m.end_col as jint & 0xFFFF));
        }
        out
    };
    let Ok(arr) = env.new_int_array(packed.len() as i32) else {
        return ptr::null_mut();
    };
    if !packed.is_empty() && env.set_int_array_region(&arr, 0, &packed).is_err() {
        return ptr::null_mut();
    }
    arr.into_raw()
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermSendMouseEvent(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    button: jint,
    col: jint,
    row: jint,
    pressed: jboolean,
) -> jbyteArray {
    let reply = {
        let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get_mut(&handle) else {
            return ptr::null_mut();
        };
        emu.send_mouse_event(button, col, row, pressed != 0);
        std::mem::take(&mut emu.output.written)
    };
    match env.byte_array_from_slice(&reply) {
        Ok(arr) => arr.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermPaste(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    text: JString,
) -> jbyteArray {
    let Ok(t_jstr) = env.get_string(&text) else {
        return ptr::null_mut();
    };
    let txt: String = t_jstr.into();
    let reply = {
        let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
        let Some(emu) = map.get_mut(&handle) else {
            return ptr::null_mut();
        };
        emu.paste(&txt);
        std::mem::take(&mut emu.output.written)
    };
    match env.byte_array_from_slice(&reply) {
        Ok(arr) => arr.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermReset(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.reset();
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermSetCursorBlink(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    blinking: jboolean,
    visible: jboolean,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.set_cursor_blinking_enabled(blinking != 0);
        emu.set_cursor_blink_state(visible != 0);
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermSetVisualRows(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    visual_rows: jint,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.set_visual_rows(visual_rows.max(1) as usize);
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermGetViewportOffset(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jdouble {
    let map = registry().lock().unwrap_or_else(|e| e.into_inner());
    map.get(&handle).map(|e| e.get_viewport_offset()).unwrap_or(0.0)
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermSetViewportOffset(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    offset: jdouble,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.set_viewport_offset(offset);
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermFreezeViewportAtOffset(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    offset: jdouble,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.freeze_viewport_at_offset(offset);
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermPinViewportToBottom(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.pin_viewport_to_bottom();
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermToggleAutoScrollDisabled(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.toggle_auto_scroll_disabled();
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermResolvePendingClearScrollRestore(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.resolve_pending_clear_scroll_restore();
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermGetDeferredScreenUpdateDelayMs(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jlong {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    map.get_mut(&handle)
        .map(|e| e.get_deferred_screen_update_delay_ms() as jlong)
        .unwrap_or(0)
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermClearScrollCounter(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.clear_scroll_counter();
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermSetCursorStyle(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    style: jint,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.set_cursor_style(style.max(0) as u32);
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermSetSixelEnabled(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.set_sixel_enabled(enabled != 0);
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermSetPalette(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    colors: JIntArray,
) {
    let Ok(len) = env.get_array_length(&colors) else {
        return;
    };
    if len <= 0 {
        return;
    }
    let count = (len as usize).min(NUM_INDEXED_COLORS);
    let mut raw = vec![0i32; count];
    if env.get_int_array_region(&colors, 0, &mut raw).is_err() {
        return;
    }
    let u32_palette: Vec<u32> = raw.into_iter().map(|c| c as u32).collect();
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(emu) = map.get_mut(&handle) {
        emu.colors.set_default_palette(&u32_palette);
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermHasRecentOutputScroll(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    window_ns: jlong,
) -> jboolean {
    let map = registry().lock().unwrap_or_else(|e| e.into_inner());
    let recent = map
        .get(&handle)
        .map(|e| e.has_recent_output_scroll(window_ns.max(0)))
        .unwrap_or(false);
    u8::from(recent)
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeTermDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    map.remove(&handle);
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeKeyGetCode(
    env: JNIEnv,
    _class: JClass,
    key_code: jint,
    key_mode: jint,
    cursor_app: jboolean,
    keypad_app: jboolean,
) -> jstring {
    let Some(seq) = get_code(key_code, key_mode, cursor_app != 0, keypad_app != 0) else {
        return ptr::null_mut();
    };
    match env.new_string(&seq) {
        Ok(s) => s.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[no_mangle]
#[allow(non_snake_case)]
pub extern "system" fn Java_com_debianchroot_term_RustBridge_nativeWcWidth(
    _env: JNIEnv,
    _class: JClass,
    code_point: jint,
) -> jint {
    if code_point < 0 {
        return 0;
    }
    wcwidth(code_point as u32) as jint
}
