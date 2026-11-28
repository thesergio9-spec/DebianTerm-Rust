package com.debianchroot.term;

import java.io.Closeable;

/**
 * Java 8 AutoCloseable wrapper around {@link RustBridge}'s native Rust {@code TerminalEmulator}.
 * Ready for UI view/renderer integration once Android ABI {@code libdebianterm_core.so} is bundled.
 */
public final class RustTerminalEmulator implements Closeable {

    private long mHandle;

    public RustTerminalEmulator(int cols, int rows, int cellWidthPx, int cellHeightPx, int transcriptRows) {
        if (!RustBridge.ensureLoaded()) {
            throw new IllegalStateException("libdebianterm_core.so is not loaded");
        }
        mHandle = RustBridge.nativeTermCreate(cols, rows, cellWidthPx, cellHeightPx, transcriptRows);
        if (mHandle <= 0L) {
            throw new IllegalStateException("Failed to allocate native TerminalEmulator");
        }
    }

    public byte[] append(byte[] ptyBytes) {
        return RustBridge.nativeTermAppend(requireHandle(), ptyBytes);
    }

    public byte[] append(byte[] ptyBytes, int length) {
        return RustBridge.nativeTermAppendLen(requireHandle(), ptyBytes, length);
    }

    public void resize(int cols, int rows, int cellWidthPx, int cellHeightPx) {
        RustBridge.nativeTermResize(requireHandle(), cols, rows, cellWidthPx, cellHeightPx);
    }

    public int[] getState() {
        return RustBridge.nativeTermGetState(requireHandle());
    }

    public int[] getPalette() {
        return RustBridge.nativeTermGetPalette(requireHandle());
    }

    public String[] getRowsText(int startRow, int endRowExcl) {
        return RustBridge.nativeTermGetRowsText(requireHandle(), startRow, endRowExcl);
    }

    public long[] getRowsStyles(int startRow, int endRowExcl) {
        return RustBridge.nativeTermGetRowsStyles(requireHandle(), startRow, endRowExcl);
    }

    public int[] getSixelMeta() {
        return RustBridge.nativeTermGetSixelMeta(requireHandle());
    }

    public int[] getSixelPixels(int index) {
        return RustBridge.nativeTermGetSixelPixels(requireHandle(), index);
    }

    public String getTitle() {
        return RustBridge.nativeTermGetTitle(requireHandle());
    }

    public String popClipboard() {
        return RustBridge.nativeTermPopClipboard(requireHandle());
    }

    public String getSelectedText(int x1, int y1, int x2, int y2, boolean joinBack, boolean joinFull) {
        return RustBridge.nativeTermGetSelectedText(requireHandle(), x1, y1, x2, y2, joinBack, joinFull);
    }

    public String getTranscriptText() {
        return RustBridge.nativeTermGetTranscript(requireHandle());
    }

    public int[] search(String query, boolean caseSensitive) {
        return RustBridge.nativeTermSearch(requireHandle(), query, caseSensitive);
    }

    public byte[] sendMouseEvent(int button, int col, int row, boolean pressed) {
        return RustBridge.nativeTermSendMouseEvent(requireHandle(), button, col, row, pressed);
    }

    public byte[] paste(String text) {
        return RustBridge.nativeTermPaste(requireHandle(), text);
    }

    public void reset() {
        RustBridge.nativeTermReset(requireHandle());
    }

    public void setCursorBlink(boolean blinking, boolean visible) {
        RustBridge.nativeTermSetCursorBlink(requireHandle(), blinking, visible);
    }

    public void setVisualRows(int visualRows) {
        RustBridge.nativeTermSetVisualRows(requireHandle(), visualRows);
    }

    public double getViewportOffset() {
        return RustBridge.nativeTermGetViewportOffset(requireHandle());
    }

    public void setViewportOffset(double offset) {
        RustBridge.nativeTermSetViewportOffset(requireHandle(), offset);
    }

    public void freezeViewportAtOffset(double offset) {
        RustBridge.nativeTermFreezeViewportAtOffset(requireHandle(), offset);
    }

    public void pinViewportToBottom() {
        RustBridge.nativeTermPinViewportToBottom(requireHandle());
    }

    public void toggleAutoScrollDisabled() {
        RustBridge.nativeTermToggleAutoScrollDisabled(requireHandle());
    }

    public void resolvePendingClearScrollRestore() {
        RustBridge.nativeTermResolvePendingClearScrollRestore(requireHandle());
    }

    public long getDeferredScreenUpdateDelayMs() {
        return RustBridge.nativeTermGetDeferredScreenUpdateDelayMs(requireHandle());
    }

    public void clearScrollCounter() {
        RustBridge.nativeTermClearScrollCounter(requireHandle());
    }

    public void setCursorStyle(int style) {
        RustBridge.nativeTermSetCursorStyle(requireHandle(), style);
    }

    public void setSixelEnabled(boolean enabled) {
        RustBridge.nativeTermSetSixelEnabled(requireHandle(), enabled);
    }

    public void setPalette(int[] colors) {
        RustBridge.nativeTermSetPalette(requireHandle(), colors);
    }

    public boolean hasRecentOutputScroll(long windowNs) {
        return RustBridge.nativeTermHasRecentOutputScroll(requireHandle(), windowNs);
    }

    private long requireHandle() {
        if (mHandle <= 0L) {
            throw new IllegalStateException("RustTerminalEmulator already closed");
        }
        return mHandle;
    }

    @Override
    public synchronized void close() {
        if (mHandle > 0L) {
            RustBridge.nativeTermDestroy(mHandle);
            mHandle = 0L;
        }
    }
}
