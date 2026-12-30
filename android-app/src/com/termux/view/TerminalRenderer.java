package com.termux.view;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Typeface;

import com.debianchroot.term.RustBridge;
import com.termux.terminal.SixelImage;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.TextStyle;
import com.termux.terminal.WcWidth;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Renderer of a {@link TerminalEmulator} into a {@link Canvas}.
 * <p/>
 * Saves font metrics, so needs to be recreated each time the typeface or font size changes.
 */
public final class TerminalRenderer {

    final int mTextSize;
    final Typeface mTypeface;
    private final Paint mTextPaint = new Paint();
    private final Paint mImagePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF mImageDestRect = new RectF();
    private final Map<String, Bitmap> mRustSixelBitmaps = new HashMap<>();

    /** The width of a single mono spaced character obtained by {@link Paint#measureText(String)} on a single 'X'. */
    final float mFontWidth;
    /** The {@link Paint#getFontSpacing()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    final int mFontLineSpacing;
    /** The {@link Paint#ascent()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    private final int mFontAscent;
    /** The {@link #mFontLineSpacing} + {@link #mFontAscent}. */
    final int mFontLineSpacingAndAscent;

    private final float[] asciiMeasures = new float[127];

    public TerminalRenderer(int textSize, Typeface typeface) {
        mTextSize = textSize;
        mTypeface = typeface;

        mTextPaint.setTypeface(typeface);
        mTextPaint.setAntiAlias(true);
        mTextPaint.setTextSize(textSize);

        mFontLineSpacing = (int) Math.ceil(mTextPaint.getFontSpacing());
        mFontAscent = (int) Math.ceil(mTextPaint.ascent());
        mFontLineSpacingAndAscent = mFontLineSpacing + mFontAscent;
        mFontWidth = mTextPaint.measureText("X");

        StringBuilder sb = new StringBuilder(" ");
        for (int i = 0; i < asciiMeasures.length; i++) {
            sb.setCharAt(0, (char) i);
            asciiMeasures[i] = mTextPaint.measureText(sb, 0, 1);
        }
    }

    /** Render the terminal to a canvas with at a specified row scroll, and an optional rectangular selection. */
    public final void render(TerminalEmulator mEmulator, Canvas canvas, int topRow,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2) {
        render(mEmulator, canvas, topRow, 0f, selectionY1, selectionY2, selectionX1, selectionX2);
    }

    /** Render the terminal with continuous sub-row pixel offset (`0 <= subRowOffsetPx < mFontLineSpacing`). */
    public final void render(TerminalEmulator mEmulator, Canvas canvas, int topRow, float subRowOffsetPx,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2) {
        if (mEmulator.isRustBacked()) {
            renderRust(mEmulator, canvas, topRow, subRowOffsetPx, selectionY1, selectionY2, selectionX1, selectionX2);
            return;
        }
        final boolean reverseVideo = mEmulator.isReverseVideo();
        final int visRows = mEmulator.getVisualRows();
        final boolean hasSubRowOffset = subRowOffsetPx > 0.5f && topRow < mEmulator.getMaxTopRow();
        final int endRow = Math.min(mEmulator.mRows,
            topRow + visRows + (hasSubRowOffset ? 1 : 0));
        final int columns = mEmulator.mColumns;
        final int cursorCol = mEmulator.getCursorCol();
        final int cursorRow = mEmulator.getCursorRow();
        final boolean cursorVisible = mEmulator.shouldCursorBeVisible();
        final TerminalBuffer screen = mEmulator.getScreen();
        final int[] palette = mEmulator.mColors.mCurrentColors;
        final int cursorShape = mEmulator.getCursorStyle();

        if (reverseVideo)
            canvas.drawColor(palette[TextStyle.COLOR_INDEX_FOREGROUND], PorterDuff.Mode.SRC);

        if (hasSubRowOffset) {
            canvas.save();
            int clipTop = Math.max(0, mFontLineSpacingAndAscent);
            int clipBottom = mFontLineSpacingAndAscent + visRows * mFontLineSpacing;
            canvas.clipRect(0, clipTop, canvas.getWidth(), clipBottom);
        }

        float heightOffset = mFontLineSpacingAndAscent - (hasSubRowOffset ? subRowOffsetPx : 0f);
        for (int row = topRow; row < endRow; row++) {
            heightOffset += mFontLineSpacing;

            final int cursorX = (row == cursorRow && cursorVisible) ? cursorCol : -1;
            int selx1 = -1, selx2 = -1;
            if (row >= selectionY1 && row <= selectionY2) {
                if (row == selectionY1) selx1 = selectionX1;
                selx2 = (row == selectionY2) ? selectionX2 : mEmulator.mColumns;
            }

            TerminalRow lineObject = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
            final char[] line = lineObject.mText;
            final int charsUsedInLine = lineObject.getSpaceUsed();

            long lastRunStyle = 0;
            boolean lastRunInsideCursor = false;
            boolean lastRunInsideSelection = false;
            int lastRunStartColumn = -1;
            int lastRunStartIndex = 0;
            boolean lastRunFontWidthMismatch = false;
            int currentCharIndex = 0;
            float measuredWidthForRun = 0.f;

            for (int column = 0; column < columns; ) {
                final char charAtIndex = line[currentCharIndex];
                final boolean charIsHighsurrogate = Character.isHighSurrogate(charAtIndex);
                final int charsForCodePoint = charIsHighsurrogate ? 2 : 1;
                final int codePoint = charIsHighsurrogate ? Character.toCodePoint(charAtIndex, line[currentCharIndex + 1]) : charAtIndex;
                final int codePointWcWidth = WcWidth.width(codePoint);
                final boolean insideCursor = (cursorX == column || (codePointWcWidth == 2 && cursorX == column + 1));
                final boolean insideSelection = column >= selx1 && column <= selx2;
                final long style = lineObject.getStyle(column);

                // Check if the measured text width for this code point is not the same as that expected by wcwidth().
                // This could happen for some fonts which are not truly monospace, or for more exotic characters such as
                // smileys which android font renders as wide.
                // If this is detected, we draw this code point scaled to match what wcwidth() expects.
                final float measuredCodePointWidth = (codePoint < asciiMeasures.length) ? asciiMeasures[codePoint] : mTextPaint.measureText(line,
                    currentCharIndex, charsForCodePoint);
                final boolean fontWidthMismatch = Math.abs(measuredCodePointWidth / mFontWidth - codePointWcWidth) > 0.01;

                if (style != lastRunStyle || insideCursor != lastRunInsideCursor || insideSelection != lastRunInsideSelection || fontWidthMismatch || lastRunFontWidthMismatch) {
                    if (column == 0) {
                        // Skip first column as there is nothing to draw, just record the current style.
                    } else {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                        int cursorColor = lastRunInsideCursor ? mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = false;
                        if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                            invertCursorTextColor = true;
                        }
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
                    }
                    measuredWidthForRun = 0.f;
                    lastRunStyle = style;
                    lastRunInsideCursor = insideCursor;
                    lastRunInsideSelection = insideSelection;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = fontWidthMismatch;
                }
                measuredWidthForRun += measuredCodePointWidth;
                column += codePointWcWidth;
                currentCharIndex += charsForCodePoint;
                while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex) <= 0) {
                    // Eat combining chars so that they are treated as part of the last non-combining code point,
                    // instead of e.g. being considered inside the cursor in the next run.
                    currentCharIndex += Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
                }
            }

            final int columnWidthSinceLastRun = columns - lastRunStartColumn;
            final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
            int cursorColor = lastRunInsideCursor ? mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] : 0;
            boolean invertCursorTextColor = false;
            if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                invertCursorTextColor = true;
            }
            drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun, lastRunStartIndex, charsSinceLastRun,
                measuredWidthForRun, cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
        }

        List<SixelImage> sixelImages = screen.getSixelImages();
        if (!sixelImages.isEmpty()) {
            long baseAbsRow = screen.getBaseAbsoluteRow();
            float originY = mFontLineSpacingAndAscent - (hasSubRowOffset ? subRowOffsetPx : 0f);
            for (int idx = 0; idx < sixelImages.size(); idx++) {
                SixelImage img = sixelImages.get(idx);
                if (img == null || img.pixels == null || img.widthPx <= 0 || img.heightPx <= 0
                    || img.pixels.length < img.widthPx * img.heightPx) {
                    continue;
                }
                int imgExtRow = (int) (img.anchorAbsoluteRow - baseAbsRow);
                if (imgExtRow + img.rowSpan <= topRow || imgExtRow >= endRow) {
                    continue;
                }
                Bitmap bmp = (img.cachedBitmap instanceof Bitmap) ? (Bitmap) img.cachedBitmap : null;
                if (bmp == null || bmp.isRecycled()) {
                    bmp = Bitmap.createBitmap(img.pixels, img.widthPx, img.heightPx, Bitmap.Config.ARGB_8888);
                    img.cachedBitmap = bmp;
                }
                float left = img.anchorCol * mFontWidth;
                float top = originY + (imgExtRow - topRow) * mFontLineSpacing;
                float maxAvailW = Math.max(mFontWidth, (columns - img.anchorCol) * mFontWidth);
                float scale = (img.widthPx > maxAvailW) ? (maxAvailW / img.widthPx) : 1.0f;
                float drawW = img.widthPx * scale;
                float drawH = img.heightPx * scale;
                mImageDestRect.set(left, top, left + drawW, top + drawH);
                canvas.drawBitmap(bmp, null, mImageDestRect, mImagePaint);
            }
        }

        if (hasSubRowOffset) {
            canvas.restore();
        }
    }

    private void renderRust(TerminalEmulator mEmulator, Canvas canvas, int topRow, float subRowOffsetPx,
                            int selectionY1, int selectionY2, int selectionX1, int selectionX2) {
        final long handle = mEmulator.getRustHandle();
        final boolean reverseVideo = mEmulator.isReverseVideo();
        final int visRows = mEmulator.getVisualRows();
        final boolean hasSubRowOffset = subRowOffsetPx > 0.5f && topRow < mEmulator.getMaxTopRow();
        final int endRow = Math.min(mEmulator.mRows,
            topRow + visRows + (hasSubRowOffset ? 1 : 0));
        final int columns = mEmulator.mColumns;
        final int cursorCol = mEmulator.getCursorCol();
        final int cursorRow = mEmulator.getCursorRow();
        final boolean cursorVisible = mEmulator.shouldCursorBeVisible();
        final int cursorShape = mEmulator.getCursorStyle();

        int[] palette = RustBridge.nativeTermGetPalette(handle);
        if (palette == null || palette.length < TextStyle.NUM_INDEXED_COLORS) {
            palette = mEmulator.mColors.mCurrentColors;
        }

        if (reverseVideo) {
            canvas.drawColor(palette[TextStyle.COLOR_INDEX_FOREGROUND], PorterDuff.Mode.SRC);
        }
        if (endRow <= topRow || columns <= 0) {
            return;
        }

        final String[] rowsText = RustBridge.nativeTermGetRowsText(handle, topRow, endRow);
        final long[] rowsStyles = RustBridge.nativeTermGetRowsStyles(handle, topRow, endRow);

        if (hasSubRowOffset) {
            canvas.save();
            int clipTop = Math.max(0, mFontLineSpacingAndAscent);
            int clipBottom = mFontLineSpacingAndAscent + visRows * mFontLineSpacing;
            canvas.clipRect(0, clipTop, canvas.getWidth(), clipBottom);
        }

        float heightOffset = mFontLineSpacingAndAscent - (hasSubRowOffset ? subRowOffsetPx : 0f);
        char[] blankFallback = null;
        for (int row = topRow, rowIdx = 0; row < endRow; row++, rowIdx++) {
            heightOffset += mFontLineSpacing;

            final int cursorX = (row == cursorRow && cursorVisible) ? cursorCol : -1;
            int selx1 = -1, selx2 = -1;
            if (row >= selectionY1 && row <= selectionY2) {
                if (row == selectionY1) selx1 = selectionX1;
                selx2 = (row == selectionY2) ? selectionX2 : columns;
            }

            String rowStr = (rowsText != null && rowIdx < rowsText.length && rowsText[rowIdx] != null)
                ? rowsText[rowIdx]
                : "";
            char[] line = rowStr.toCharArray();
            int charsUsedInLine = line.length;
            if (charsUsedInLine == 0) {
                if (cursorX < 0 && selx2 < 0 && !reverseVideo) {
                    continue;
                }
                if (blankFallback == null || blankFallback.length != columns) {
                    blankFallback = new char[columns];
                    Arrays.fill(blankFallback, ' ');
                }
                line = blankFallback;
                charsUsedInLine = columns;
            }

            final int styleBase = rowIdx * columns;
            long lastRunStyle = 0;
            boolean lastRunInsideCursor = false;
            boolean lastRunInsideSelection = false;
            int lastRunStartColumn = -1;
            int lastRunStartIndex = 0;
            boolean lastRunFontWidthMismatch = false;
            int currentCharIndex = 0;
            int finalColumn = 0;
            float measuredWidthForRun = 0.f;

            for (int column = 0; column < columns && currentCharIndex < charsUsedInLine; ) {
                final char charAtIndex = line[currentCharIndex];
                final boolean charIsHighsurrogate = Character.isHighSurrogate(charAtIndex)
                    && (currentCharIndex + 1 < charsUsedInLine);
                final int charsForCodePoint = charIsHighsurrogate ? 2 : 1;
                final int codePoint = charIsHighsurrogate
                    ? Character.toCodePoint(charAtIndex, line[currentCharIndex + 1])
                    : charAtIndex;
                final int codePointWcWidth = WcWidth.width(codePoint);
                if (codePointWcWidth <= 0) {
                    currentCharIndex += charsForCodePoint;
                    continue;
                }
                final boolean insideCursor = (cursorX == column || (codePointWcWidth == 2 && cursorX == column + 1));
                final boolean insideSelection = column >= selx1 && column <= selx2;
                final long style = (rowsStyles != null && styleBase + column < rowsStyles.length)
                    ? rowsStyles[styleBase + column]
                    : 0L;

                final float measuredCodePointWidth = (codePoint < asciiMeasures.length)
                    ? asciiMeasures[codePoint]
                    : mTextPaint.measureText(line, currentCharIndex, charsForCodePoint);
                final boolean fontWidthMismatch = Math.abs(measuredCodePointWidth / mFontWidth - codePointWcWidth) > 0.01;

                if (style != lastRunStyle || insideCursor != lastRunInsideCursor
                    || insideSelection != lastRunInsideSelection || fontWidthMismatch || lastRunFontWidthMismatch) {
                    if (lastRunStartColumn >= 0) {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                        int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = lastRunInsideCursor
                            && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle,
                            reverseVideo || invertCursorTextColor || lastRunInsideSelection);
                    }
                    measuredWidthForRun = 0.f;
                    lastRunStyle = style;
                    lastRunInsideCursor = insideCursor;
                    lastRunInsideSelection = insideSelection;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = fontWidthMismatch;
                }
                measuredWidthForRun += measuredCodePointWidth;
                column += codePointWcWidth;
                finalColumn = column;
                currentCharIndex += charsForCodePoint;
                while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex) <= 0) {
                    int step = (Character.isHighSurrogate(line[currentCharIndex]) && currentCharIndex + 1 < charsUsedInLine) ? 2 : 1;
                    currentCharIndex += step;
                }
            }

            if (lastRunStartColumn >= 0) {
                final int columnWidthSinceLastRun = Math.max(1, Math.min(columns, finalColumn) - lastRunStartColumn);
                final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
                boolean invertCursorTextColor = lastRunInsideCursor
                    && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                    lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                    cursorColor, cursorShape, lastRunStyle,
                    reverseVideo || invertCursorTextColor || lastRunInsideSelection);
            }
        }

        final int[] sMeta = RustBridge.nativeTermGetSixelMeta(handle);
        if (sMeta != null && sMeta.length >= 7) {
            final long baseAbsRow = mEmulator.getBaseAbsoluteRow();
            final float originY = mFontLineSpacingAndAscent - (hasSubRowOffset ? subRowOffsetPx : 0f);
            final Set<String> activeKeys = new HashSet<>();
            for (int i = 0; i + 6 < sMeta.length; i += 7) {
                int imgIdx = i / 7;
                int widthPx = sMeta[i];
                int heightPx = sMeta[i + 1];
                long absRow = (((long) sMeta[i + 2]) << 32) | (sMeta[i + 3] & 0xFFFF_FFFFL);
                int anchorCol = sMeta[i + 4];
                int rowSpan = sMeta[i + 5];
                String key = absRow + ":" + anchorCol + ":" + widthPx + "x" + heightPx;
                activeKeys.add(key);

                if (widthPx <= 0 || heightPx <= 0) continue;
                int imgExtRow = (int) (absRow - baseAbsRow);
                if (imgExtRow + rowSpan <= topRow || imgExtRow >= endRow) continue;

                Bitmap bmp = mRustSixelBitmaps.get(key);
                if (bmp == null || bmp.isRecycled()) {
                    int[] px = RustBridge.nativeTermGetSixelPixels(handle, imgIdx);
                    if (px == null || px.length < widthPx * heightPx) continue;
                    bmp = Bitmap.createBitmap(px, widthPx, heightPx, Bitmap.Config.ARGB_8888);
                    mRustSixelBitmaps.put(key, bmp);
                }
                float left = anchorCol * mFontWidth;
                float top = originY + (imgExtRow - topRow) * mFontLineSpacing;
                float maxAvailW = Math.max(mFontWidth, (columns - anchorCol) * mFontWidth);
                float scale = (widthPx > maxAvailW) ? (maxAvailW / widthPx) : 1.0f;
                mImageDestRect.set(left, top, left + widthPx * scale, top + heightPx * scale);
                canvas.drawBitmap(bmp, null, mImageDestRect, mImagePaint);
            }
            for (Iterator<String> it = mRustSixelBitmaps.keySet().iterator(); it.hasNext(); ) {
                if (!activeKeys.contains(it.next())) {
                    it.remove();
                }
            }
        } else if (!mRustSixelBitmaps.isEmpty()) {
            mRustSixelBitmaps.clear();
        }

        if (hasSubRowOffset) {
            canvas.restore();
        }
    }

    private void drawTextRun(Canvas canvas, char[] text, int[] palette, float y, int startColumn, int runWidthColumns,
                             int startCharIndex, int runWidthChars, float mes, int cursor, int cursorStyle,
                             long textStyle, boolean reverseVideo) {
        int foreColor = TextStyle.decodeForeColor(textStyle);
        final int effect = TextStyle.decodeEffect(textStyle);
        int backColor = TextStyle.decodeBackColor(textStyle);
        final boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        final boolean underline = (effect & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE) != 0;
        final boolean italic = (effect & TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0;
        final boolean strikeThrough = (effect & TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0;
        final boolean dim = (effect & TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0;

        if ((foreColor & 0xff000000) != 0xff000000) {
            // Let bold have bright colors if applicable (one of the first 8):
            if (bold && foreColor >= 0 && foreColor < 8) foreColor += 8;
            foreColor = palette[foreColor];
        }

        if ((backColor & 0xff000000) != 0xff000000) {
            backColor = palette[backColor];
        }

        // Reverse video here if _one and only one_ of the reverse flags are set:
        final boolean reverseVideoHere = reverseVideo ^ (effect & (TextStyle.CHARACTER_ATTRIBUTE_INVERSE)) != 0;
        if (reverseVideoHere) {
            int tmp = foreColor;
            foreColor = backColor;
            backColor = tmp;
        }

        float left = startColumn * mFontWidth;
        float right = left + runWidthColumns * mFontWidth;

        mes = mes / mFontWidth;
        boolean savedMatrix = false;
        if (Math.abs(mes - runWidthColumns) > 0.01) {
            canvas.save();
            canvas.scale(runWidthColumns / mes, 1.f);
            left *= mes / runWidthColumns;
            right *= mes / runWidthColumns;
            savedMatrix = true;
        }

        if (backColor != palette[TextStyle.COLOR_INDEX_BACKGROUND]) {
            // Only draw non-default background.
            mTextPaint.setColor(backColor);
            canvas.drawRect(left, y - mFontLineSpacingAndAscent + mFontAscent, right, y, mTextPaint);
        }

        if (cursor != 0) {
            mTextPaint.setColor(cursor);
            float cursorHeight = mFontLineSpacingAndAscent - mFontAscent;
            if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) cursorHeight /= 4.;
            else if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) right -= ((right - left) * 3) / 4.;
            canvas.drawRect(left, y - cursorHeight, right, y, mTextPaint);
        }

        if ((effect & TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) == 0) {
            if (dim) {
                int red = (0xFF & (foreColor >> 16));
                int green = (0xFF & (foreColor >> 8));
                int blue = (0xFF & foreColor);
                // Dim color handling used by libvte which in turn took it from xterm
                // (https://bug735245.bugzilla-attachments.gnome.org/attachment.cgi?id=284267):
                red = red * 2 / 3;
                green = green * 2 / 3;
                blue = blue * 2 / 3;
                foreColor = 0xFF000000 + (red << 16) + (green << 8) + blue;
            }

            mTextPaint.setFakeBoldText(bold);
            mTextPaint.setUnderlineText(underline);
            mTextPaint.setTextSkewX(italic ? -0.35f : 0.f);
            mTextPaint.setStrikeThruText(strikeThrough);
            mTextPaint.setColor(foreColor);

            // The text alignment is the default Paint.Align.LEFT.
            canvas.drawTextRun(text, startCharIndex, runWidthChars, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, false, mTextPaint);
        }

        if (savedMatrix) canvas.restore();
    }

    public float getFontWidth() {
        return mFontWidth;
    }

    public int getFontLineSpacing() {
        return mFontLineSpacing;
    }
}
