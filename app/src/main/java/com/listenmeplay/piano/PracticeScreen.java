package com.listenmeplay.piano;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class PracticeScreen extends ScrollView {
    private static final int TIP_PREVIEW_LINES = 3;

    final int ink, muted, accent, success, surface, raised;
    final TextView demo, mode, bpm, reference, metronome, planStatus, chatGpt;
    final TextView noteMetric, rhythmMetric, velocityMetric, live, tip, next;
    final RollView roll;
    private final TextView connection, protocol, rhythmLabel, tipToggle, source, measurements;
    private final Button connect, disconnect;
    private final LinearLayout input;
    private final View midiIndicator;
    private boolean tipExpanded;

    PracticeScreen(Context context, Runnable connectAction, Runnable demoAction, Runnable lessonAction,
                   Runnable metronomeAction, Runnable settingsAction, Runnable historyAction, Runnable nextAction,
                   Runnable chatGptAction) {
        super(context);
        ink = context.getColor(R.color.studio_ink);
        muted = context.getColor(R.color.studio_muted);
        accent = context.getColor(R.color.studio_accent);
        success = context.getColor(R.color.studio_success);
        surface = context.getColor(R.color.studio_surface);
        raised = context.getColor(R.color.studio_raised);
        setFillViewport(true);
        setBackgroundColor(context.getColor(R.color.studio_background));
        LinearLayout body = new LinearLayout(context) {
            @Override protected void onMeasure(int width, int height) {
                int cap = Math.min(MeasureSpec.getSize(width), dp(600));
                super.onMeasure(MeasureSpec.makeMeasureSpec(cap, MeasureSpec.EXACTLY), height);
            }
        };
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(24));
        addView(body, new LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        LinearLayout top = row();
        ImageView mark = new ImageView(context);
        mark.setImageResource(R.drawable.app_icon);
        mark.setBackground(panel(context.getColor(R.color.studio_on_accent), 10, 0));
        mark.setClipToOutline(true);
        mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        top.addView(mark, new LinearLayout.LayoutParams(dp(32), dp(32)));
        TextView name = label("Listen Me Play", 16, ink, "sans-serif-medium");
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0, -2, 1);
        nameParams.setMarginStart(dp(8));
        nameParams.setMarginEnd(dp(8));
        top.addView(name, nameParams);
        iconAction(top, R.drawable.ic_history, "Історія занять", historyAction);
        iconAction(top, R.drawable.ic_settings, "Налаштування", settingsAction);
        body.addView(top);
        TextView title = label("За піаніно", 38, ink, "serif");
        title.setAccessibilityHeading(true);
        append(body, title, 16);

        LinearLayout instrument = column();
        LinearLayout identity = row();
        ImageView bluetooth = new ImageView(context);
        bluetooth.setImageResource(R.drawable.ic_bluetooth);
        bluetooth.setScaleType(ImageView.ScaleType.CENTER);
        bluetooth.setBackground(panel(context.getColor(R.color.studio_recessed), 10, 0));
        bluetooth.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        identity.addView(bluetooth, new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout device = column();
        connection = label("Піаніно не підключено", 16, ink, "sans-serif-medium");
        connection.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        device.addView(connection);
        protocol = label("Bluetooth MIDI", 13, muted, "sans-serif");
        protocol.setVisibility(GONE);
        device.addView(protocol);
        flexible(identity, device, 8);
        midiIndicator = new View(context);
        midiIndicator.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotParams.setMarginStart(dp(8));
        identity.addView(midiIndicator, dotParams);
        disconnect = action("Від’єднати", false, connectAction);
        LinearLayout.LayoutParams disconnectParams = new LinearLayout.LayoutParams(-2, -2);
        disconnectParams.setMarginStart(dp(8));
        identity.addView(disconnect, disconnectParams);
        instrument.addView(identity);
        input = controlRow();
        connect = action("Підключити MIDI", true, connectAction);
        demo = action("Демо", false, demoAction);
        flexible(input, connect, 0);
        flexible(input, demo, 8);
        append(instrument, input, 8);
        planStatus = label("", 14, success, "sans-serif-medium");
        append(instrument, planStatus, 12);
        planStatus.setVisibility(GONE);
        chatGpt = action("Continue with ChatGPT", false, chatGptAction);
        append(instrument, chatGpt, 8);
        card(body, instrument, 12);
        setConnection("Піаніно не підключено", false, false);

        LinearLayout lesson = column();
        LinearLayout lessonTop = controlRow();
        mode = action("Вільна гра", false, lessonAction);
        mode.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        mode.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_expand, 0);
        mode.setCompoundDrawablePadding(dp(8));
        flexible(lessonTop, mode, 0);
        metronome = action("Метроном", false, metronomeAction);
        flexible(lessonTop, metronome, 8);
        lesson.addView(lessonTop);
        bpm = label("", 14, muted, "sans-serif");
        append(lesson, bpm, 8);
        reference = label("", 14, accent, "sans-serif-medium");
        reference.setLineSpacing(dp(4), 1);
        append(lesson, reference, 8);
        append(body, lesson, 12);

        LinearLayout performance = column();
        live = label("Зіграні ноти", 22, ink, "sans-serif-medium");
        live.setAccessibilityHeading(true);
        performance.addView(live);
        roll = new RollView(context);
        int chartHeight = getResources().getConfiguration().fontScale >= 1.5f ? 200 : 180;
        LinearLayout.LayoutParams chart = new LinearLayout.LayoutParams(-1, dp(chartHeight));
        chart.topMargin = dp(12);
        performance.addView(roll, chart);
        LinearLayout stats = controlRow();
        stats.setGravity(Gravity.TOP);
        noteMetric = metric(stats, label("Ноти", 13, muted, "sans-serif"), 0);
        rhythmLabel = label("Рівність ритму", 13, muted, "sans-serif");
        rhythmMetric = metric(stats, rhythmLabel, 8);
        velocityMetric = metric(stats, label("Сила", 13, muted, "sans-serif"), 8);
        append(performance, stats, 12);
        measurements = label("", 13, muted, "sans-serif");
        append(performance, measurements, 8);
        measurements.setVisibility(GONE);
        card(body, performance, 16);

        LinearLayout feedback = column();
        TextView feedbackTitle = label("Поради", 25, ink, "serif");
        feedbackTitle.setAccessibilityHeading(true);
        feedback.addView(feedbackTitle);
        source = label("", 13, accent, "sans-serif-medium");
        append(feedback, source, 4);
        source.setVisibility(GONE);
        tip = label("Після паузи тут з’явиться порада.", 16, ink, "sans-serif");
        tip.setLineSpacing(dp(4), 1.12f);
        tip.setMaxLines(TIP_PREVIEW_LINES);
        tip.setEllipsize(TextUtils.TruncateAt.END);
        append(feedback, tip, 6);
        tipToggle = action("Читати повністю", false, this::toggleTip);
        tipToggle.setVisibility(GONE);
        append(feedback, tipToggle, 8);
        tip.getViewTreeObserver().addOnGlobalLayoutListener(this::updateTipToggle);
        next = action("", true, nextAction);
        append(feedback, next, 10);
        next.setVisibility(GONE);
        card(body, feedback, 16);
    }

    void setConnection(String text, boolean connected, boolean busy) {
        connection.setText(text);
        if (connected) connection.setContentDescription("Підключено: " + text);
        else connection.setContentDescription(null);
        protocol.setVisibility(connected ? VISIBLE : GONE);
        midiIndicator.setBackground(panel(connected ? success : busy ? accent : muted, 8, 0));
        boolean inlineDisconnect = connected && input.getOrientation() == LinearLayout.HORIZONTAL;
        disconnect.setVisibility(inlineDisconnect ? VISIBLE : GONE);
        input.setVisibility(inlineDisconnect ? GONE : VISIBLE);
        connect.setText(connected ? "Від’єднати" : busy ? "Скасувати" : "Підключити MIDI");
        styleControl(connect, !connected && !busy);
    }

    void setMeasurements(String text) { setOptionalText(measurements, text); }
    void setAdviceSource(String text) { setOptionalText(source, text); }

    private void setOptionalText(TextView view, String text) {
        if (!TextUtils.equals(view.getText(), text)) view.setText(text);
        int visibility = text.isEmpty() ? GONE : VISIBLE;
        if (view.getVisibility() != visibility) view.setVisibility(visibility);
    }

    void exercise(Lesson lesson, boolean ticking) {
        mode.setText(lesson.title());
        mode.setContentDescription("Режим заняття: " + lesson.title());
        boolean free = lesson.beats().isEmpty();
        rhythmLabel.setText(free ? "Рівність ритму" : "Точність ритму");
        setOptionalText(bpm, free ? "" : lesson.bpm() + " BPM · " + lesson.instruction());
        metronome.setVisibility(free ? GONE : VISIBLE);
        metronome.setText(ticking ? "Вимкнути метроном" : "Метроном");
        reference.setVisibility(free ? GONE : VISIBLE);
        if (!free) {
            StringBuilder notes = new StringBuilder();
            for (Lesson.Beat beat : lesson.beats()) {
                if (notes.length() > 0) notes.append("   ·   ");
                String count = java.math.BigDecimal.valueOf(beat.offset() + 1).stripTrailingZeros().toPlainString();
                notes.append(count.replace('.', ',')).append("  ");
                for (int i = 0; i < beat.pitches().size(); i++) {
                    if (i > 0) notes.append("+");
                    notes.append(Lesson.name(beat.pitches().get(i)));
                }
            }
            reference.setText(notes.toString());
        }
    }

    void setTip(String text) {
        if (tipExpanded) toggleTip();
        tip.setText(text);
    }

    private void toggleTip() {
        tipExpanded = !tipExpanded;
        tip.setMaxLines(tipExpanded ? Integer.MAX_VALUE : TIP_PREVIEW_LINES);
        tip.setEllipsize(tipExpanded ? null : TextUtils.TruncateAt.END);
        tipToggle.setText(tipExpanded ? "Згорнути" : "Читати повністю");
    }

    private void updateTipToggle() {
        var layout = tip.getLayout();
        int lines = layout == null ? 0 : layout.getLineCount();
        boolean truncated = lines > TIP_PREVIEW_LINES || (lines > 0 && layout.getEllipsisCount(lines - 1) > 0);
        int visibility = tipExpanded || truncated ? VISIBLE : GONE;
        if (tipToggle.getVisibility() != visibility) tipToggle.setVisibility(visibility);
    }

    private TextView metric(LinearLayout row, TextView title, int margin) {
        LinearLayout tile = column();
        tile.setBackground(panel(raised, 12, 0));
        tile.setPadding(dp(8), dp(8), dp(8), dp(8));
        TextView value = label("—", 22, ink, "sans-serif-medium");
        value.setFontFeatureSettings("tnum");
        tile.addView(value);
        append(tile, title, 4);
        flexible(row, tile, margin);
        if (row.getOrientation() == LinearLayout.HORIZONTAL) tile.getLayoutParams().height = -1;
        return value;
    }

    TextView label(String text, int size, int color, String font) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(font, Typeface.NORMAL));
        return view;
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private LinearLayout controlRow() {
        if (getResources().getConfiguration().fontScale >= 1.5f) return column();
        return row();
    }

    private void flexible(LinearLayout parent, View view, int gap) {
        LinearLayout.LayoutParams params;
        if (parent.getOrientation() == LinearLayout.VERTICAL) {
            params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = dp(gap);
        } else {
            params = new LinearLayout.LayoutParams(0, -2, 1);
            params.setMarginStart(dp(gap));
        }
        parent.addView(view, params);
    }

    private void iconAction(LinearLayout parent, int icon, String label, Runnable onClick) {
        ImageButton button = new ImageButton(getContext());
        button.setImageResource(icon);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setOnClickListener(ignored -> onClick.run());
        styleControl(button, false);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(48), dp(48));
        params.setMarginStart(dp(8));
        parent.addView(button, params);
    }

    Button action(String text, boolean primary, Runnable onClick) {
        Button view = new Button(getContext(), null, android.R.attr.borderlessButtonStyle);
        view.setAllCaps(false);
        view.setText(text);
        view.setTextSize(14);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setPadding(dp(12), dp(8), dp(12), dp(8));
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setMinimumWidth(dp(48));
        view.setStateListAnimator(null);
        styleControl(view, primary);
        view.setOnClickListener(ignored -> onClick.run());
        return view;
    }

    private void styleControl(View view, boolean primary) {
        int fill = primary ? accent : raised;
        int outline = primary ? accent : getContext().getColor(R.color.studio_control_outline);
        StateListDrawable states = new StateListDrawable();
        int[] disabled = {-android.R.attr.state_enabled};
        states.addState(disabled, panel(surface, 12, getContext().getColor(R.color.studio_outline)));
        states.addState(new int[]{android.R.attr.state_focused}, panel(fill, 12, primary ? ink : accent, 2));
        states.addState(new int[]{}, panel(fill, 12, outline));
        int press = primary ? 0x3932200d : 0x34ffca8b;
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(press), states, null));
        view.setDefaultFocusHighlightEnabled(false);
        if (view instanceof TextView label) {
            int foreground = primary ? getContext().getColor(R.color.studio_on_accent) : ink;
            label.setTextColor(new ColorStateList(new int[][]{disabled, new int[]{}}, new int[]{muted, foreground}));
        }
    }

    private void card(LinearLayout parent, LinearLayout content, int top) {
        content.setBackground(panel(surface, 20, getContext().getColor(R.color.studio_outline)));
        content.setPadding(dp(12), dp(12), dp(12), dp(12));
        append(parent, content, top);
    }

    void append(LinearLayout container, View view, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(gap);
        container.addView(view, params);
    }

    GradientDrawable panel(int color, int radius, int stroke) {
        return panel(color, radius, stroke, 1);
    }

    private GradientDrawable panel(int color, int radius, int stroke, int strokeWidth) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        if (stroke != 0) background.setStroke(dp(strokeWidth), stroke);
        return background;
    }

    int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
}
