//! Android `KeyEvent` and `termcap` VT/XTerm escape sequence encoder.
//!
//! Direct port of Termux `KeyHandler.java` with exact Android SDK keycode constants.

/// Alt key modifier bit matching `KeyHandler.KEYMOD_ALT`.
pub const KEYMOD_ALT: i32 = i32::MIN; // 0x8000_0000
/// Ctrl key modifier bit matching `KeyHandler.KEYMOD_CTRL`.
pub const KEYMOD_CTRL: i32 = 0x4000_0000;
/// Shift key modifier bit matching `KeyHandler.KEYMOD_SHIFT`.
pub const KEYMOD_SHIFT: i32 = 0x2000_0000;
/// NumLock modifier bit matching `KeyHandler.KEYMOD_NUM_LOCK`.
pub const KEYMOD_NUM_LOCK: i32 = 0x1000_0000;

/// Android `KeyEvent.KEYCODE_*` constants verified against `/opt/android-sdk/android.jar`.
#[allow(missing_docs)]
pub mod keycode {
    pub const BACK: i32 = 4;
    pub const DPAD_UP: i32 = 19;
    pub const DPAD_DOWN: i32 = 20;
    pub const DPAD_LEFT: i32 = 21;
    pub const DPAD_RIGHT: i32 = 22;
    pub const DPAD_CENTER: i32 = 23;
    pub const TAB: i32 = 61;
    pub const SPACE: i32 = 62;
    pub const ENTER: i32 = 66;
    pub const DEL: i32 = 67;
    pub const PAGE_UP: i32 = 92;
    pub const PAGE_DOWN: i32 = 93;
    pub const ESCAPE: i32 = 111;
    pub const FORWARD_DEL: i32 = 112;
    pub const SYSRQ: i32 = 120;
    pub const BREAK: i32 = 121;
    pub const MOVE_HOME: i32 = 122;
    pub const MOVE_END: i32 = 123;
    pub const INSERT: i32 = 124;
    pub const F1: i32 = 131;
    pub const F2: i32 = 132;
    pub const F3: i32 = 133;
    pub const F4: i32 = 134;
    pub const F5: i32 = 135;
    pub const F6: i32 = 136;
    pub const F7: i32 = 137;
    pub const F8: i32 = 138;
    pub const F9: i32 = 139;
    pub const F10: i32 = 140;
    pub const F11: i32 = 141;
    pub const F12: i32 = 142;
    pub const NUM_LOCK: i32 = 143;
    pub const NUMPAD_0: i32 = 144;
    pub const NUMPAD_1: i32 = 145;
    pub const NUMPAD_2: i32 = 146;
    pub const NUMPAD_3: i32 = 147;
    pub const NUMPAD_4: i32 = 148;
    pub const NUMPAD_5: i32 = 149;
    pub const NUMPAD_6: i32 = 150;
    pub const NUMPAD_7: i32 = 151;
    pub const NUMPAD_8: i32 = 152;
    pub const NUMPAD_9: i32 = 153;
    pub const NUMPAD_DIVIDE: i32 = 154;
    pub const NUMPAD_MULTIPLY: i32 = 155;
    pub const NUMPAD_SUBTRACT: i32 = 156;
    pub const NUMPAD_ADD: i32 = 157;
    pub const NUMPAD_DOT: i32 = 158;
    pub const NUMPAD_COMMA: i32 = 159;
    pub const NUMPAD_ENTER: i32 = 160;
    pub const NUMPAD_EQUALS: i32 = 161;
}

/// Resolves an XTerm `termcap` / `XTGETTCAP` key capability name to a VT sequence.
///
/// ```
/// use debianterm_core::terminal::key_handler::get_code_from_termcap;
///
/// assert_eq!(get_code_from_termcap("ku", false, false).as_deref(), Some("\x1b[A"));
/// assert_eq!(get_code_from_termcap("ku", true, false).as_deref(), Some("\x1bOA"));
/// assert_eq!(get_code_from_termcap("kB", false, false).as_deref(), Some("\x1b[Z"));
/// ```
pub fn get_code_from_termcap(
    termcap: &str,
    cursor_keys_application: bool,
    keypad_application: bool,
) -> Option<String> {
    let coded = match termcap {
        "%i" => KEYMOD_SHIFT | keycode::DPAD_RIGHT,
        "#2" => KEYMOD_SHIFT | keycode::MOVE_HOME,
        "#4" => KEYMOD_SHIFT | keycode::DPAD_LEFT,
        "*7" => KEYMOD_SHIFT | keycode::MOVE_END,
        "k1" => keycode::F1,
        "k2" => keycode::F2,
        "k3" => keycode::F3,
        "k4" => keycode::F4,
        "k5" => keycode::F5,
        "k6" => keycode::F6,
        "k7" => keycode::F7,
        "k8" => keycode::F8,
        "k9" => keycode::F9,
        "k;" => keycode::F10,
        "F1" => keycode::F11,
        "F2" => keycode::F12,
        "F3" => KEYMOD_SHIFT | keycode::F1,
        "F4" => KEYMOD_SHIFT | keycode::F2,
        "F5" => KEYMOD_SHIFT | keycode::F3,
        "F6" => KEYMOD_SHIFT | keycode::F4,
        "F7" => KEYMOD_SHIFT | keycode::F5,
        "F8" => KEYMOD_SHIFT | keycode::F6,
        "F9" => KEYMOD_SHIFT | keycode::F7,
        "FA" => KEYMOD_SHIFT | keycode::F8,
        "FB" => KEYMOD_SHIFT | keycode::F9,
        "FC" => KEYMOD_SHIFT | keycode::F10,
        "FD" => KEYMOD_SHIFT | keycode::F11,
        "FE" => KEYMOD_SHIFT | keycode::F12,
        "kb" => keycode::DEL,
        "kd" => keycode::DPAD_DOWN,
        "kh" => keycode::MOVE_HOME,
        "kl" => keycode::DPAD_LEFT,
        "kr" => keycode::DPAD_RIGHT,
        "K1" => keycode::MOVE_HOME,
        "K3" => keycode::PAGE_UP,
        "K4" => keycode::MOVE_END,
        "K5" => keycode::PAGE_DOWN,
        "ku" => keycode::DPAD_UP,
        "kB" => KEYMOD_SHIFT | keycode::TAB,
        "kD" => keycode::FORWARD_DEL,
        "kDN" | "kF" => KEYMOD_SHIFT | keycode::DPAD_DOWN,
        "kI" => keycode::INSERT,
        "kN" => keycode::PAGE_UP,
        "kP" => keycode::PAGE_DOWN,
        "kR" | "kUP" => KEYMOD_SHIFT | keycode::DPAD_UP,
        "@7" => keycode::MOVE_END,
        "@8" => keycode::NUMPAD_ENTER,
        _ => return None,
    };

    let mut key_mod = 0i32;
    let mut kc = coded;
    for flag in [KEYMOD_SHIFT, KEYMOD_CTRL, KEYMOD_ALT, KEYMOD_NUM_LOCK] {
        if (kc & flag) != 0 {
            key_mod |= flag;
            kc &= !flag;
        }
    }
    get_code(kc, key_mod, cursor_keys_application, keypad_application)
}

/// Converts an Android keycode + modifier mask into a VT/XTerm escape sequence.
///
/// ```
/// use debianterm_core::terminal::key_handler::{get_code, keycode, KEYMOD_CTRL};
///
/// assert_eq!(get_code(keycode::DPAD_UP, KEYMOD_CTRL, false, false).as_deref(), Some("\x1b[1;5A"));
/// assert_eq!(get_code(keycode::TAB, 0, false, false).as_deref(), Some("\t"));
/// ```
pub fn get_code(
    key_code: i32,
    mut key_mode: i32,
    cursor_app: bool,
    keypad_app: bool,
) -> Option<String> {
    let num_lock_on = (key_mode & KEYMOD_NUM_LOCK) != 0;
    key_mode &= !KEYMOD_NUM_LOCK;

    let cursor_arrow = |app_seq: &str, norm_seq: &str, ch: char| -> String {
        if key_mode == 0 {
            if cursor_app {
                app_seq.to_string()
            } else {
                norm_seq.to_string()
            }
        } else {
            transform_for_modifiers("\x1b[1", key_mode, ch)
        }
    };

    let numpad_char = |normal: &str, ch: char| -> String {
        if keypad_app {
            transform_for_modifiers("\x1bO", key_mode, ch)
        } else {
            normal.to_string()
        }
    };

    let out = match key_code {
        keycode::DPAD_CENTER => "\r".to_string(),
        keycode::DPAD_UP => cursor_arrow("\x1bOA", "\x1b[A", 'A'),
        keycode::DPAD_DOWN => cursor_arrow("\x1bOB", "\x1b[B", 'B'),
        keycode::DPAD_RIGHT => cursor_arrow("\x1bOC", "\x1b[C", 'C'),
        keycode::DPAD_LEFT => cursor_arrow("\x1bOD", "\x1b[D", 'D'),
        keycode::MOVE_HOME => cursor_arrow("\x1bOH", "\x1b[H", 'H'),
        keycode::MOVE_END => cursor_arrow("\x1bOF", "\x1b[F", 'F'),

        keycode::F1 => {
            if key_mode == 0 {
                "\x1bOP".into()
            } else {
                transform_for_modifiers("\x1b[1", key_mode, 'P')
            }
        }
        keycode::F2 => {
            if key_mode == 0 {
                "\x1bOQ".into()
            } else {
                transform_for_modifiers("\x1b[1", key_mode, 'Q')
            }
        }
        keycode::F3 => {
            if key_mode == 0 {
                "\x1bOR".into()
            } else {
                transform_for_modifiers("\x1b[1", key_mode, 'R')
            }
        }
        keycode::F4 => {
            if key_mode == 0 {
                "\x1bOS".into()
            } else {
                transform_for_modifiers("\x1b[1", key_mode, 'S')
            }
        }
        keycode::F5 => transform_for_modifiers("\x1b[15", key_mode, '~'),
        keycode::F6 => transform_for_modifiers("\x1b[17", key_mode, '~'),
        keycode::F7 => transform_for_modifiers("\x1b[18", key_mode, '~'),
        keycode::F8 => transform_for_modifiers("\x1b[19", key_mode, '~'),
        keycode::F9 => transform_for_modifiers("\x1b[20", key_mode, '~'),
        keycode::F10 => transform_for_modifiers("\x1b[21", key_mode, '~'),
        keycode::F11 => transform_for_modifiers("\x1b[23", key_mode, '~'),
        keycode::F12 => transform_for_modifiers("\x1b[24", key_mode, '~'),

        keycode::SYSRQ => "\x1b[32~".into(),
        keycode::BREAK => "\x1b[34~".into(),
        keycode::ESCAPE | keycode::BACK => "\x1b".into(),
        keycode::INSERT => transform_for_modifiers("\x1b[2", key_mode, '~'),
        keycode::FORWARD_DEL => transform_for_modifiers("\x1b[3", key_mode, '~'),
        keycode::PAGE_UP => "\x1b[5~".into(),
        keycode::PAGE_DOWN => "\x1b[6~".into(),
        keycode::DEL => {
            let prefix = if (key_mode & KEYMOD_ALT) == 0 {
                ""
            } else {
                "\x1b"
            };
            let suffix = if (key_mode & KEYMOD_CTRL) == 0 {
                "\x7f"
            } else {
                "\x08"
            };
            format!("{prefix}{suffix}")
        }
        keycode::NUM_LOCK => {
            if keypad_app {
                "\x1bOP".into()
            } else {
                return None;
            }
        }
        keycode::SPACE => {
            if (key_mode & KEYMOD_CTRL) == 0 {
                return None;
            }
            "\0".into()
        }
        keycode::TAB => {
            if (key_mode & KEYMOD_SHIFT) == 0 {
                "\t".into()
            } else {
                "\x1b[Z".into()
            }
        }
        keycode::ENTER => {
            if (key_mode & KEYMOD_ALT) == 0 {
                "\r".into()
            } else {
                "\x1b\r".into()
            }
        }

        keycode::NUMPAD_ENTER => numpad_char("\n", 'M'),
        keycode::NUMPAD_MULTIPLY => numpad_char("*", 'j'),
        keycode::NUMPAD_ADD => numpad_char("+", 'k'),
        keycode::NUMPAD_COMMA => ",".into(),
        keycode::NUMPAD_DOT => {
            if num_lock_on {
                if keypad_app { "\x1bOn".into() } else { ".".into() }
            } else {
                transform_for_modifiers("\x1b[3", key_mode, '~')
            }
        }
        keycode::NUMPAD_SUBTRACT => numpad_char("-", 'm'),
        keycode::NUMPAD_DIVIDE => numpad_char("/", 'o'),
        keycode::NUMPAD_0 => {
            if num_lock_on {
                numpad_char("0", 'p')
            } else {
                transform_for_modifiers("\x1b[2", key_mode, '~')
            }
        }
        keycode::NUMPAD_1 => {
            if num_lock_on {
                numpad_char("1", 'q')
            } else {
                cursor_arrow("\x1bOF", "\x1b[F", 'F')
            }
        }
        keycode::NUMPAD_2 => {
            if num_lock_on {
                numpad_char("2", 'r')
            } else {
                cursor_arrow("\x1bOB", "\x1b[B", 'B')
            }
        }
        keycode::NUMPAD_3 => {
            if num_lock_on {
                numpad_char("3", 's')
            } else {
                "\x1b[6~".into()
            }
        }
        keycode::NUMPAD_4 => {
            if num_lock_on {
                numpad_char("4", 't')
            } else {
                cursor_arrow("\x1bOD", "\x1b[D", 'D')
            }
        }
        keycode::NUMPAD_5 => numpad_char("5", 'u'),
        keycode::NUMPAD_6 => {
            if num_lock_on {
                numpad_char("6", 'v')
            } else {
                cursor_arrow("\x1bOC", "\x1b[C", 'C')
            }
        }
        keycode::NUMPAD_7 => {
            if num_lock_on {
                numpad_char("7", 'w')
            } else {
                cursor_arrow("\x1bOH", "\x1b[H", 'H')
            }
        }
        keycode::NUMPAD_8 => {
            if num_lock_on {
                numpad_char("8", 'x')
            } else {
                cursor_arrow("\x1bOA", "\x1b[A", 'A')
            }
        }
        keycode::NUMPAD_9 => {
            if num_lock_on {
                numpad_char("9", 'y')
            } else {
                "\x1b[5~".into()
            }
        }
        keycode::NUMPAD_EQUALS => numpad_char("=", 'X'),
        _ => return None,
    };
    Some(out)
}

fn transform_for_modifiers(start: &str, keymod: i32, last_char: char) -> String {
    let modifier = match keymod {
        m if m == KEYMOD_SHIFT => 2,
        m if m == KEYMOD_ALT => 3,
        m if m == (KEYMOD_SHIFT | KEYMOD_ALT) => 4,
        m if m == KEYMOD_CTRL => 5,
        m if m == (KEYMOD_SHIFT | KEYMOD_CTRL) => 6,
        m if m == (KEYMOD_ALT | KEYMOD_CTRL) => 7,
        m if m == (KEYMOD_SHIFT | KEYMOD_ALT | KEYMOD_CTRL) => 8,
        _ => return format!("{start}{last_char}"),
    };
    format!("{start};{modifier}{last_char}")
}
