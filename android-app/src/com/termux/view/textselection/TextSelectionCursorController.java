package com.termux.view.textselection;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Rect;
import android.text.TextUtils;
import android.view.ActionMode;
import android.view.InputDevice;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;

import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.WcWidth;
import com.termux.view.R;
import com.termux.view.TerminalView;

public class TextSelectionCursorController implements CursorController {

    private final TerminalView terminalView;
    private final TextSelectionHandleView mStartHandle, mEndHandle;
    private String mStoredSelectedText;
    private boolean mIsSelectingText = false;
    private long mShowStartTime = System.currentTimeMillis();

    private final int mHandleHeight;
    private int mSelX1 = -1, mSelX2 = -1, mSelY1 = -1, mSelY2 = -1;

    private ActionMode mActionMode;
    public final int ACTION_COPY = 1;
    public final int ACTION_PASTE = 2;
    public final int ACTION_MORE = 3;

    public TextSelectionCursorController(TerminalView terminalView) {
        this.terminalView = terminalView;
        mStartHandle = new TextSelectionHandleView(terminalView, this, TextSelectionHandleView.LEFT);
        mEndHandle = new TextSelectionHandleView(terminalView, this, TextSelectionHandleView.RIGHT);

        mHandleHeight = Math.max(mStartHandle.getHandleHeight(), mEndHandle.getHandleHeight());
    }

    @Override
    public void show(MotionEvent event) {
        setInitialTextSelectionPosition(event);
        mStartHandle.positionAtCursor(mSelX1, mSelY1, true);
        mEndHandle.positionAtCursor(mSelX2 + 1, mSelY2, true);

        setActionModeCallBacks();
        mShowStartTime = System.currentTimeMillis();
        mIsSelectingText = true;
    }

    @Override
    public boolean hide() {
        if (!isActive()) return false;

        // prevent hide calls right after a show call, like long pressing the down key
        // 300ms seems long enough that it wouldn't cause hide problems if action button
        // is quickly clicked after the show, otherwise decrease it
        if (System.currentTimeMillis() - mShowStartTime < 300) {
            return false;
        }

        mStartHandle.hide();
        mEndHandle.hide();

        if (mActionMode != null) {
            // This will hide the TextSelectionCursorController
            mActionMode.finish();
        }

        mSelX1 = mSelY1 = mSelX2 = mSelY2 = -1;
        mIsSelectingText = false;

        return true;
    }

    @Override
    public void render() {
        if (!isActive()) return;

        mStartHandle.positionAtCursor(mSelX1, mSelY1, false);
        mEndHandle.positionAtCursor(mSelX2 + 1, mSelY2, false);

        if (mActionMode != null) {
            mActionMode.invalidate();
        }
    }

    public void setInitialTextSelectionPosition(MotionEvent event) {
        int[] columnAndRow = terminalView.getColumnAndRow(event, true);
        mSelX1 = mSelX2 = columnAndRow[0];
        mSelY1 = mSelY2 = columnAndRow[1];

        if (!" ".equals(terminalView.mEmulator.getSelectedText(mSelX1, mSelY1, mSelX1, mSelY1))) {
            // Selecting something other than whitespace. Expand to word.
            while (mSelX1 > 0 && !"".equals(terminalView.mEmulator.getSelectedText(mSelX1 - 1, mSelY1, mSelX1 - 1, mSelY1))) {
                mSelX1--;
            }
            while (mSelX2 < terminalView.mEmulator.mColumns - 1 && !"".equals(terminalView.mEmulator.getSelectedText(mSelX2 + 1, mSelY1, mSelX2 + 1, mSelY1))) {
                mSelX2++;
            }
        }
    }
    
    public void setActionModeCallBacks() {
        final ActionMode.Callback callback = new ActionMode.Callback() {
            @Override
            public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                int show = MenuItem.SHOW_AS_ACTION_IF_ROOM | MenuItem.SHOW_AS_ACTION_WITH_TEXT;

                ClipboardManager clipboard = (ClipboardManager) terminalView.getContext().getSystemService(Context.CLIPBOARD_SERVICE);
                menu.add(Menu.NONE, ACTION_COPY, Menu.NONE, R.string.copy_text).setShowAsAction(show);
                menu.add(Menu.NONE, ACTION_PASTE, Menu.NONE, R.string.paste_text).setEnabled(clipboard != null && clipboard.hasPrimaryClip()).setShowAsAction(show);
                menu.add(Menu.NONE, ACTION_MORE, Menu.NONE, R.string.text_selection_more);
                return true;
            }

            @Override
            public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
                return false;
            }

            @Override
            public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                if (!isActive()) {
                    // Fix issue where the dialog is pressed while being dismissed.
                    return true;
                }

                switch (item.getItemId()) {
                    case ACTION_COPY:
                        String selectedText = getSelectedText();
                        terminalView.mTermSession.onCopyTextToClipboard(selectedText);
                        terminalView.stopTextSelectionMode();
                        break;
                    case ACTION_PASTE:
                        terminalView.stopTextSelectionMode();
                        terminalView.mTermSession.onPasteTextFromClipboard();
                        break;
                    case ACTION_MORE:
                        // We first store the selected text in case TerminalViewClient needs the
                        // selected text before MORE button was pressed since we are going to
                        // stop selection mode
                        mStoredSelectedText = getSelectedText();
                        // The text selection needs to be stopped before showing context menu,
                        // otherwise handles will show above popup
                        terminalView.stopTextSelectionMode();
                        terminalView.showContextMenu();
                        break;
                }

                return true;
            }

            @Override
            public void onDestroyActionMode(ActionMode mode) {
            }

        };

        mActionMode = terminalView.startActionMode(new ActionMode.Callback2() {
            @Override
            public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                return callback.onCreateActionMode(mode, menu);
            }

            @Override
            public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
                return false;
            }

            @Override
            public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                return callback.onActionItemClicked(mode, item);
            }

            @Override
            public void onDestroyActionMode(ActionMode mode) {
                // Ignore.
            }

            @Override
            public void onGetContentRect(ActionMode mode, View view, Rect outRect) {
                int x1 = Math.round(mSelX1 * terminalView.mRenderer.getFontWidth());
                int x2 = Math.round(mSelX2 * terminalView.mRenderer.getFontWidth());
                float subRowOffset = terminalView.getSubRowOffsetPixels();
                int y1 = Math.round((mSelY1 - 1 - terminalView.getTopRow()) * terminalView.mRenderer.getFontLineSpacing() - subRowOffset);
                int y2 = Math.round((mSelY2 + 1 - terminalView.getTopRow()) * terminalView.mRenderer.getFontLineSpacing() - subRowOffset);

                if (x1 > x2) {
                    int tmp = x1;
                    x1 = x2;
                    x2 = tmp;
                }

                int terminalBottom = terminalView.getBottom();
                int top = y1 + mHandleHeight;
                int bottom = y2 + mHandleHeight;
                if (top > terminalBottom) top = terminalBottom;
                if (bottom > terminalBottom) bottom = terminalBottom;

                outRect.set(x1, top, x2, bottom);
            }
        }, ActionMode.TYPE_FLOATING);
    }

    @Override
    public void updatePosition(TextSelectionHandleView handle, int x, int y) {
        final int scrollRows = terminalView.mEmulator.getActiveRows() - terminalView.mEmulator.mRows;
        if (handle == mStartHandle) {
            mSelX1 = terminalView.getCursorX(x);
            mSelY1 = terminalView.getCursorY(y);
            if (mSelX1 < 0) {
                mSelX1 = 0;
            }

            if (mSelY1 < -scrollRows) {
                mSelY1 = -scrollRows;

            } else if (mSelY1 > terminalView.mEmulator.mRows - 1) {
                mSelY1 = terminalView.mEmulator.mRows - 1;

            }

            if (mSelY1 > mSelY2) {
                mSelY1 = mSelY2;
            }
            if (mSelY1 == mSelY2 && mSelX1 > mSelX2) {
                mSelX1 = mSelX2;
            }

            if (!terminalView.mEmulator.isAlternateBufferActive()) {
                int topRow = terminalView.getTopRow();
                int visRows = terminalView.mEmulator.getVisualRows();
                int maxTopRow = terminalView.mEmulator.getMaxTopRow();

                if (mSelY1 <= topRow) {
                    topRow--;
                    if (topRow < -scrollRows) {
                        topRow = -scrollRows;
                    }
                } else if (mSelY1 >= topRow + visRows) {
                    topRow++;
                    if (topRow > maxTopRow) {
                        topRow = maxTopRow;
                    }
                }

                terminalView.setTopRow(topRow);
            }

            mSelX1 = getValidCurX(mSelY1, mSelX1);

        } else {
            mSelX2 = terminalView.getCursorX(x);
            mSelY2 = terminalView.getCursorY(y);
            if (mSelX2 < 0) {
                mSelX2 = 0;
            }

            if (mSelY2 < -scrollRows) {
                mSelY2 = -scrollRows;
            } else if (mSelY2 > terminalView.mEmulator.mRows - 1) {
                mSelY2 = terminalView.mEmulator.mRows - 1;
            }

            if (mSelY1 > mSelY2) {
                mSelY2 = mSelY1;
            }
            if (mSelY1 == mSelY2 && mSelX1 > mSelX2) {
                mSelX2 = mSelX1;
            }

            if (!terminalView.mEmulator.isAlternateBufferActive()) {
                int topRow = terminalView.getTopRow();
                int visRows = terminalView.mEmulator.getVisualRows();
                int maxTopRow = terminalView.mEmulator.getMaxTopRow();

                if (mSelY2 <= topRow) {
                    topRow--;
                    if (topRow < -scrollRows) {
                        topRow = -scrollRows;
                    }
                } else if (mSelY2 >= topRow + visRows) {
                    topRow++;
                    if (topRow > maxTopRow) {
                        topRow = maxTopRow;
                    }
                }

                terminalView.setTopRow(topRow);
            }

            mSelX2 = getValidCurX(mSelY2, mSelX2);
        }

        terminalView.invalidate();
    }

    private int getValidCurX(int cy, int cx) {
        String line = terminalView.mEmulator.getSelectedText(0, cy, cx, cy);
        if (!TextUtils.isEmpty(line)) {
            int col = 0;
            for (int i = 0, len = line.length(); i < len; i++) {
                char ch1 = line.charAt(i);
                if (ch1 == 0) {
                    break;
                }

                int wc;
                if (Character.isHighSurrogate(ch1) && i + 1 < len) {
                    char ch2 = line.charAt(++i);
                    wc = WcWidth.width(Character.toCodePoint(ch1, ch2));
                } else {
                    wc = WcWidth.width(ch1);
                }

                final int cend = col + wc;
                if (cx > col && cx < cend) {
                    return cend;
                }
                if (cend == col) {
                    return col;
                }
                col = cend;
            }
        }
        return cx;
    }

    public void decrementYTextSelectionCursors(int decrement) {
        mSelY1 -= decrement;
        mSelY2 -= decrement;
    }

    public boolean onTouchEvent(MotionEvent event) {
        return false;
    }

    public void onTouchModeChanged(boolean isInTouchMode) {
        if (!isInTouchMode) {
            terminalView.stopTextSelectionMode();
        }
    }

    @Override
    public void onDetached() {
    }

    @Override
    public boolean isActive() {
        return mIsSelectingText;
    }

    public void getSelectors(int[] sel) {
        if (sel == null || sel.length != 4) {
            return;
        }

        sel[0] = mSelY1;
        sel[1] = mSelY2;
        sel[2] = mSelX1;
        sel[3] = mSelX2;
    }

    /** Get the currently selected text, cleaned for clipboard copy without trailing padding or common TUI margins. */
    public String getSelectedText() {
        int topY = Math.min(mSelY1, mSelY2);
        int botY = Math.max(mSelY1, mSelY2);
        int topX = (mSelY1 <= mSelY2) ? mSelX1 : mSelX2;
        int botX = (mSelY1 <= mSelY2) ? mSelX2 : mSelX1;
        String raw = terminalView.mEmulator.getSelectedText(topX, topY, botX, botY);
        String firstFullRow = terminalView.mEmulator.getSelectedText(
            0, topY, terminalView.mEmulator.mColumns - 1, topY, false, false);
        return cleanSelectedText(raw, firstFullRow, topX, topY, botY);
    }

    private static boolean isHorizontalSpace(char c) {
        return c == ' ' || c == '\t' || c == '\u00A0'
            || (c >= '\u2000' && c <= '\u200B')
            || c == '\u202F' || c == '\u205F' || c == '\u3000';
    }

    private static String normalizeHorizontalSpaces(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = null;
        int len = s.length();
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            boolean replace = (c == '\u00A0' || c == '\u2007' || c == '\u202F' || c == '\u205F');
            if (replace || sb != null) {
                if (sb == null) {
                    sb = new StringBuilder(len);
                    sb.append(s, 0, i);
                }
                sb.append(replace ? ' ' : c);
            }
        }
        return sb != null ? sb.toString() : s;
    }

    private static String rtrimHorizontal(String s) {
        int end = s.length();
        while (end > 0 && isHorizontalSpace(s.charAt(end - 1))) {
            end--;
        }
        return end == s.length() ? s : s.substring(0, end);
    }

    private static int countLeadingHorizontalSpaces(String s) {
        if (s == null) return 0;
        int i = 0;
        int len = s.length();
        while (i < len && isHorizontalSpace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    /**
     * Cleans terminal selection text for clipboard copy:
     * 1. Normalizes NBSP/narrow spaces to ASCII space and removes trailing spaces on every line.
     * 2. Strips accidental leading/trailing blank lines while preserving internal blank lines.
     * 3. For single logical lines, trims accidental outer spaces.
     * 4. For multi-line selections, strips the common left margin (dedent) across lines while
     *    preserving relative indentation (e.g., Python/YAML/code blocks).
     */
    public static String cleanSelectedText(String rawText, String firstFullRow, int selX1, int selY1, int selY2) {
        if (rawText == null || rawText.isEmpty()) return "";
        String norm = normalizeHorizontalSpaces(rawText).replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = norm.split("\n", -1);

        for (int i = 0; i < lines.length; i++) {
            lines[i] = rtrimHorizontal(lines[i]);
        }

        int firstNonEmpty = -1;
        int lastNonEmpty = -1;
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].isEmpty()) {
                if (firstNonEmpty == -1) firstNonEmpty = i;
                lastNonEmpty = i;
            }
        }
        if (firstNonEmpty == -1) return "";

        if (firstNonEmpty == lastNonEmpty) {
            String single = lines[firstNonEmpty];
            int lead = countLeadingHorizontalSpaces(single);
            return lead > 0 ? single.substring(lead) : single;
        }

        int safeSelX1 = Math.max(0, selX1);
        int commonMargin = Integer.MAX_VALUE;
        for (int i = firstNonEmpty; i <= lastNonEmpty; i++) {
            if (lines[i].isEmpty()) continue;
            int lead;
            if (i == 0 && firstFullRow != null && !firstFullRow.isEmpty()) {
                String normFirst = rtrimHorizontal(normalizeHorizontalSpaces(firstFullRow));
                lead = normFirst.isEmpty()
                    ? countLeadingHorizontalSpaces(lines[0])
                    : countLeadingHorizontalSpaces(normFirst);
            } else {
                lead = countLeadingHorizontalSpaces(lines[i]);
            }
            if (lead < commonMargin) {
                commonMargin = lead;
                if (commonMargin == 0) break;
            }
        }
        if (commonMargin == Integer.MAX_VALUE) commonMargin = 0;

        StringBuilder out = new StringBuilder(norm.length());
        for (int i = firstNonEmpty; i <= lastNonEmpty; i++) {
            if (i > firstNonEmpty) out.append('\n');
            String line = lines[i];
            if (line.isEmpty()) continue;
            int strip = (i == 0) ? Math.max(0, commonMargin - safeSelX1) : commonMargin;
            int avail = countLeadingHorizontalSpaces(line);
            int actualStrip = Math.min(strip, avail);
            out.append(actualStrip > 0 ? line.substring(actualStrip) : line);
        }
        return out.toString();
    }

    /** Get the selected text stored before "MORE" button was pressed on the context menu. */
    @Nullable
    public String getStoredSelectedText() {
        return mStoredSelectedText;
    }

    /** Unset the selected text stored before "MORE" button was pressed on the context menu. */
    public void unsetStoredSelectedText() {
        mStoredSelectedText = null;
    }

    public ActionMode getActionMode() {
        return mActionMode;
    }

    /**
     * @return true if this controller is currently used to move the start selection.
     */
    public boolean isSelectionStartDragged() {
        return mStartHandle.isDragging();
    }

    /**
     * @return true if this controller is currently used to move the end selection.
     */
    public boolean isSelectionEndDragged() {
        return mEndHandle.isDragging();
    }

}
