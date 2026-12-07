package com.listenmeplay.piano;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;

import java.util.List;

final class RollView extends View {
    private static final long TIME_WINDOW_MS = 8_000;
    private static final int OCTAVES = 2;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int plot, laneColor, grid, muted, accent, soft, whiteKey, blackKey;
    private List<Phrase.Note> notes = List.of();
    private final int[] active = new int[128];
    private int low = 48;
    private long position;

    RollView(Context context) {
        super(context);
        plot = context.getColor(R.color.studio_recessed);
        laneColor = context.getColor(R.color.studio_plot_lane);
        grid = context.getColor(R.color.studio_plot_grid);
        muted = context.getColor(R.color.studio_muted);
        accent = context.getColor(R.color.studio_accent);
        soft = context.getColor(R.color.studio_note_soft);
        whiteKey = context.getColor(R.color.studio_white_key);
        blackKey = context.getColor(R.color.studio_black_key);
        setContentDescription("Графік зіграних нот. Ще немає нот.");
        paint.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
    }

    void note(int pitch, boolean down) {
        active[pitch] = Math.max(0, active[pitch] + (down ? 1 : -1));
        if (down && (pitch < low || pitch >= low + OCTAVES * 12)) {
            low = Math.max(0, Math.min(96, Math.floorDiv(pitch, 12) * 12 - 12));
        }
        invalidate();
    }

    void clearKeys() {
        java.util.Arrays.fill(active, 0);
        invalidate();
    }

    void update(List<Phrase.Note> notes, long position) {
        if (this.position == position && this.notes.equals(notes)) return;
        this.notes = notes;
        this.position = position;
        if (notes.isEmpty()) setContentDescription("Графік зіграних нот. Ще немає нот.");
        invalidate();
    }

    void describePhrase() {
        if (notes.isEmpty()) return;
        int min = 127, max = 0;
        for (Phrase.Note note : notes) {
            min = Math.min(min, note.pitch());
            max = Math.max(max, note.pitch());
        }
        String range = min == max ? Lesson.name(min) : Lesson.name(min) + " — " + Lesson.name(max);
        setContentDescription("Графік останньої фрази. Нот: " + notes.size() + ". Діапазон: " + range + ".");
    }

    @Override protected void onDraw(Canvas canvas) {
        int width = getWidth(), fullHeight = getHeight();
        float keyHeight = dp(42), keyTop = fullHeight - keyHeight;
        float textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11, getResources().getDisplayMetrics());
        paint.setTextSize(textSize);
        float labelWidth = Math.max(dp(32), paint.measureText("До-1") + dp(8));
        float top = dp(5), chartBottom = keyTop - textSize - dp(14), chartRight = width - dp(2);
        float chartWidth = chartRight - labelWidth, lane = (chartBottom - top) / (OCTAVES * 12);
        if (chartWidth <= 0 || lane <= 0) return;
        long start = Math.max(0, position - TIME_WINDOW_MS + 200);
        paint.setColor(plot);
        canvas.drawRoundRect(0, 0, width, keyTop - dp(7), dp(12), dp(12), paint);

        canvas.save();
        canvas.clipRect(labelWidth, top, chartRight, chartBottom);
        for (int row = 0; row < OCTAVES * 12; row++) {
            if (isBlack(low + row)) continue;
            float y = chartBottom - row * lane;
            paint.setColor(laneColor);
            canvas.drawRect(labelWidth, y - lane + 1, chartRight, y, paint);
        }
        paint.setColor(grid);
        paint.setStrokeWidth(dp(1));
        for (long tick = (start / 1000 + 1) * 1000; tick < start + TIME_WINDOW_MS; tick += 1000) {
            float x = labelWidth + (tick - start) * chartWidth / TIME_WINDOW_MS;
            canvas.drawLine(x, top, x, chartBottom, paint);
        }
        for (Phrase.Note note : notes) {
            int row = note.pitch() - low;
            if (row < 0 || row >= OCTAVES * 12) continue;
            float x = labelWidth + (note.onset() - start) * chartWidth / TIME_WINDOW_MS;
            float y = chartBottom - (row + 1) * lane + dp(.5f);
            float end = x + Math.max(dp(3), note.duration() * chartWidth / TIME_WINDOW_MS);
            paint.setColor(noteColor(note.velocity()));
            canvas.drawRoundRect(x, y, end, y + Math.max(dp(2), lane - dp(1)), dp(2), dp(2), paint);
        }
        canvas.restore();

        paint.setColor(muted);
        for (int octave = 0; octave < OCTAVES; octave++) {
            float baseline = chartBottom - octave * 12 * lane;
            canvas.drawText(Lesson.name(low + octave * 12), dp(4), baseline, paint);
        }
        long step = chartWidth < dp(192) || textSize > dp(14) ? 4_000 : 2_000;
        for (long tick = ((start + step - 1) / step) * step; tick < start + TIME_WINDOW_MS; tick += step) {
            String stamp = tick / 1000 + " с";
            float x = labelWidth + (tick - start) * chartWidth / TIME_WINDOW_MS;
            if (x + paint.measureText(stamp) <= chartRight) canvas.drawText(stamp, x, chartBottom + textSize + dp(3), paint);
        }
        if (notes.isEmpty()) {
            String hint = "Ще немає нот";
            float baseline = (top + chartBottom) / 2 - (paint.ascent() + paint.descent()) / 2;
            canvas.drawText(hint, labelWidth + Math.max(0, (chartWidth - paint.measureText(hint)) / 2), baseline, paint);
        }

        float white = width / (7f * OCTAVES);
        int index = 0;
        for (int pitch = low; pitch < low + 12 * OCTAVES; pitch++) {
            if (isBlack(pitch)) continue;
            float x = index++ * white;
            paint.setColor(active[pitch] > 0 ? accent : whiteKey);
            canvas.drawRoundRect(x, keyTop, x + white - dp(1.5f), fullHeight, dp(3), dp(3), paint);
        }
        index = 0;
        for (int pitch = low; pitch < low + 12 * OCTAVES; pitch++) {
            if (!isBlack(pitch)) { index++; continue; }
            float x = index * white;
            paint.setColor(active[pitch] > 0 ? accent : blackKey);
            canvas.drawRoundRect(x - white * .31f, keyTop, x + white * .31f, keyTop + keyHeight * .62f,
                    dp(2), dp(2), paint);
        }
    }

    private int noteColor(int velocity) {
        float share = velocity / 127f;
        return Color.rgb(Math.round(Color.red(soft) + (Color.red(accent) - Color.red(soft)) * share),
                Math.round(Color.green(soft) + (Color.green(accent) - Color.green(soft)) * share),
                Math.round(Color.blue(soft) + (Color.blue(accent) - Color.blue(soft)) * share));
    }

    private static boolean isBlack(int pitch) {
        return switch (pitch % 12) { case 1, 3, 6, 8, 10 -> true; default -> false; };
    }

    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
}
