package com.debianchroot.term;

import java.io.IOException;

/**
 * Drop-in Android JNI bridge to {@code libdebianterm_core.so} ({@code debianterm-jni}).
 * Combines Phase 1 (Sixel/Tar/RFB) and Phase 2 (TerminalEmulator + Renderer Snapshots + POSIX PTY).
 */
public final class RustBridge {

    private static volatile boolean sLoaded = false;

    private RustBridge() {}

    public static synchronized boolean ensureLoaded() {
        if (sLoaded) {
            return true;
        }
        try {
            System.loadLibrary("debianterm_core");
            sLoaded = true;
            try {
                android.util.Log.i("DebianTermRust", "Loaded libdebianterm_core.so: " + nativeCoreVersion());
            } catch (Throwable ignored) {
            }
            return true;
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    /** Loads a shared library by explicit path (primarily for host JVM verification). */
    public static synchronized boolean ensureLoadedFromPath(String absoluteSoPath) {
        if (sLoaded) {
            return true;
        }
        if (absoluteSoPath == null || absoluteSoPath.isEmpty()) {
            return false;
        }
        try {
            System.load(absoluteSoPath);
            sLoaded = true;
            return true;
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static boolean isLoaded() {
        return sLoaded;
    }

    public static native String nativeCoreVersion();

    /** Decodes a Sixel payload slice (between DCS q and ST) into {@code [w, h, argb0, ...]}. */
    public static native int[] nativeDecodeSixel(byte[] payload, boolean transparentBg, int defaultBgArgb);

    /** Extracts a {@code .tar.xz} archive to {@code destRoot} using Safe Rust + lzma-rust2. */
    public static native long nativeExtractTarXz(String tarXzPath, String destRoot, boolean skipDevEntries)
        throws IOException;

    /** Safely removes files, symlinks, or trees without following symbolic links. */
    public static native boolean nativeDeleteRecursivelyNoFollow(String targetPath);

    /** Decodes a 32-bpp BGRX RFB rectangle directly into an existing {@code int[]} ARGB framebuffer. */
    public static native boolean nativeDecodeRfbBgrx(
        byte[] srcBgrx,
        int[] dstPixels,
        int fbW,
        int fbH,
        int rx,
        int ry,
        int rw,
        int rh
    );

    /** Creates a native Rust {@code TerminalEmulator} instance and returns its opaque handle. */
    public static native long nativeTermCreate(int cols, int rows, int cellW, int cellH, int transcriptRows);

    /** Feeds PTY bytes into the terminal emulator and returns any generated response bytes (DA/DSR/etc.). */
    public static native byte[] nativeTermAppend(long handle, byte[] data);

    /** Feeds the first {@code length} bytes of {@code data} into the terminal emulator. */
    public static native byte[] nativeTermAppendLen(long handle, byte[] data, int length);

    /** Resizes an existing native terminal emulator handle. */
    public static native void nativeTermResize(long handle, int cols, int rows, int cellW, int cellH);

    /**
     * Returns 15 packed state ints:
     * [cursorRow, cursorCol, cursorStyle, isAlt, topRow, maxTopRow, syncActive,
     *  bellCount, scrollCounter, txRows, baseAbsHi, baseAbsLo, flagsMask, visualRows, colorsChanged].
     */
    public static native int[] nativeTermGetState(long handle);

    /** Returns all 259 ARGB_8888 entries of the active color scheme. */
    public static native int[] nativeTermGetPalette(long handle);

    /** Returns row strings for external rows in {@code [startRow, endRowExcl)}. */
    public static native String[] nativeTermGetRowsText(long handle, int startRow, int endRowExcl);

    /** Returns packed 64-bit style words for external rows in {@code [startRow, endRowExcl)}. */
    public static native long[] nativeTermGetRowsStyles(long handle, int startRow, int endRowExcl);

    /** Returns 7 ints per attached Sixel image: [w, h, absHi, absLo, anchorCol, rowSpan, colSpan]. */
    public static native int[] nativeTermGetSixelMeta(long handle);

    /** Returns ARGB_8888 pixel array for attached Sixel image {@code index}. */
    public static native int[] nativeTermGetSixelPixels(long handle, int index);

    /** Returns full transcript text with wrapped lines joined. */
    public static native String nativeTermGetTranscript(long handle);

    /** Returns current OSC 0/2 window title. */
    public static native String nativeTermGetTitle(long handle);

    /** Pops the oldest pending OSC 52 clipboard text copy, or {@code null} if none. */
    public static native String nativeTermPopClipboard(long handle);

    /** Returns selected text for the given external rectangle. */
    public static native String nativeTermGetSelectedText(
        long handle, int x1, int y1, int x2, int y2, boolean joinBack, boolean joinFull
    );

    /** Searches transcript + screen, returning 4 ints per hit: [absHi, absLo, extRow, packedCols]. */
    public static native int[] nativeTermSearch(long handle, String query, boolean caseSensitive);

    /** Emits a mouse event and returns any generated PTY protocol bytes. */
    public static native byte[] nativeTermSendMouseEvent(long handle, int button, int col, int row, boolean pressed);

    /** Pastes text (respecting bracketed paste mode) and returns PTY output bytes. */
    public static native byte[] nativeTermPaste(long handle, String text);

    /** Resets emulator modes, margins, tabs, and color scheme. */
    public static native void nativeTermReset(long handle);

    /** Sets cursor blink config and current blink visibility state. */
    public static native void nativeTermSetCursorBlink(long handle, boolean blinking, boolean visible);

    /** Sets visible rows above soft keyboard. */
    public static native void nativeTermSetVisualRows(long handle, int visualRows);

    /** Returns current fractional viewport row offset. */
    public static native double nativeTermGetViewportOffset(long handle);

    /** Sets fractional viewport row offset (pins if near bottom). */
    public static native void nativeTermSetViewportOffset(long handle, double offset);

    /** Freezes viewport at an exact fractional row offset. */
    public static native void nativeTermFreezeViewportAtOffset(long handle, double offset);

    /** Pins viewport immediately to bottom. */
    public static native void nativeTermPinViewportToBottom(long handle);

    /** Toggles manual auto-scroll lock. */
    public static native void nativeTermToggleAutoScrollDisabled(long handle);

    /** Resolves pending scroll restore after CSI 3 J scrollback clear. */
    public static native void nativeTermResolvePendingClearScrollRestore(long handle);

    /** Returns recommended Anti-Rewind UI defer delay in milliseconds. */
    public static native long nativeTermGetDeferredScreenUpdateDelayMs(long handle);

    /** Resets unconsumed scroll line delta counter. */
    public static native void nativeTermClearScrollCounter(long handle);

    /** Sets cursor style (0 = block, 1 = underline, 2 = bar). */
    public static native void nativeTermSetCursorStyle(long handle, int style);

    /** Enables or disables inline DCS Sixel parsing. */
    public static native void nativeTermSetSixelEnabled(long handle, boolean enabled);

    /** Replaces default + current 259-color scheme palette in the native emulator. */
    public static native void nativeTermSetPalette(long handle, int[] colors);

    /** Returns whether main buffer scrolled due to output within {@code windowNs} nanoseconds. */
    public static native boolean nativeTermHasRecentOutputScroll(long handle, long windowNs);

    /** Releases native {@code TerminalEmulator} memory for {@code handle}. */
    public static native void nativeTermDestroy(long handle);

    /** Encodes an Android KeyEvent code + modifier mask to a VT/XTerm escape sequence. */
    public static native String nativeKeyGetCode(int keyCode, int keyMode, boolean cursorApp, boolean keypadApp);

    /** Returns terminal column width (`0`, `1`, or `2`) of a Unicode code point. */
    public static native int nativeWcWidth(int codePoint);

    /** Drop-in replacement for {@code JNI.createSubprocess}. Returns master PTY fd or {@code -1}. */
    public static native int nativeCreateSubprocess(
        String cmd,
        String cwd,
        String[] args,
        String[] envVars,
        int[] processId,
        int rows,
        int cols,
        int cellWidth,
        int cellHeight
    );

    /** Drop-in replacement for {@code JNI.setPtyWindowSize}. */
    public static native void nativeSetPtyWindowSize(int fd, int rows, int cols, int cellWidth, int cellHeight);

    /** Drop-in replacement for {@code JNI.waitFor}. */
    public static native int nativeWaitFor(int processId);

    /** Drop-in replacement for {@code JNI.close}. */
    public static native void nativeClose(int fd);
}
