package dev.tanner.jizhu;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Dedicated themed dictation panel displayed in place of the soft key grid during active recording. */
final class DictationPanel {
    private static final int BAR_COUNT = 13;

    private final Ui ui;
    final FrameLayout root;
    private final TextView statusView;
    private final TextView timerView;
    private final AudioLevelView meterView;
    private final Button finishButton;
    private final Button cancelButton;
    private DictationState.RecordingPhase lastPhase;
    private boolean lastWarning;
    private String lastTimerText = "";

    DictationPanel(Ui ui, boolean landscape, int keyHeightDp, Runnable onFinish, Runnable onCancel) {
        this.ui = ui;
        root = new FrameLayout(ui.context);
        root.setVisibility(View.GONE);

        LinearLayout card = ui.column();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(ui.surface(ui.palette.paper, 12, 1, ui.palette.border));
        int padX = ui.dp(landscape ? 14 : 16);
        int padY = ui.dp(landscape ? 8 : 14);
        card.setPadding(padX, padY, padX, padY);

        int headerHeightDp = landscape ? 24 : 28;
        LinearLayout header = ui.row();
        header.setGravity(Gravity.CENTER_VERTICAL);

        statusView = ui.imeLabel(DictationState.recordingStatusLabel(DictationState.RecordingPhase.LOADING),
                landscape ? 14 : 16, headerHeightDp);
        statusView.setTypeface(Typeface.DEFAULT_BOLD);
        statusView.setSingleLine();
        header.addView(statusView, new LinearLayout.LayoutParams(0, -2, 1));

        timerView = ui.imeLabel(DictationState.formatTimer(0L), landscape ? 12 : 14, headerHeightDp);
        timerView.setTypeface(Typeface.MONOSPACE);
        timerView.setSingleLine();
        timerView.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2));
        header.addView(timerView, new LinearLayout.LayoutParams(-2, -2));
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));

        meterView = new AudioLevelView(ui.context, ui.dp(4), ui.dp(4));
        meterView.setContentDescription("麦克风音量指示");
        LinearLayout.LayoutParams meterParams = new LinearLayout.LayoutParams(-1, 0, 1);
        meterParams.topMargin = ui.dp(landscape ? 6 : 10);
        meterParams.bottomMargin = ui.dp(landscape ? 6 : 10);
        card.addView(meterView, meterParams);

        int buttonHeightDp = Math.max(landscape ? 34 : 44, Math.min(keyHeightDp, 46));
        LinearLayout actions = ui.row();
        actions.setGravity(Gravity.CENTER_VERTICAL);

        finishButton = ui.imeButton("说完了", ui.palette.gold, landscape ? 15 : 16, buttonHeightDp, v -> {
            if (onFinish != null) onFinish.run();
        });
        finishButton.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams finishParams = new LinearLayout.LayoutParams(0, ui.dp(buttonHeightDp), 1);
        finishParams.setMarginEnd(ui.dp(10));
        actions.addView(finishButton, finishParams);

        cancelButton = ui.imeButton("取消", ui.palette.rose, landscape ? 15 : 16, buttonHeightDp, v -> {
            if (onCancel != null) onCancel.run();
        });
        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(0, ui.dp(buttonHeightDp), 1);
        actions.addView(cancelButton, cancelParams);

        card.addView(actions, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(-1, -1);
        int marginX = ui.dp(ImeLayout.KEY_HORIZONTAL_MARGIN_DP);
        int marginY = ui.dp(3);
        cardParams.setMargins(marginX, marginY, marginX, marginY);
        root.addView(card, cardParams);

        render(DictationState.RecordingPhase.IDLE, 0L, 0f);
    }

    void render(DictationState.RecordingPhase phase, long elapsedMs, float audioLevel) {
        DictationState.RecordingPhase effective = phase == null ? DictationState.RecordingPhase.IDLE : phase;
        boolean listening = effective == DictationState.RecordingPhase.LISTENING;
        boolean finalizing = effective == DictationState.RecordingPhase.FINALIZING;
        boolean warning = listening && DictationState.isCountdownWarning(elapsedMs);

        if (effective != lastPhase || warning != lastWarning) {
            lastPhase = effective;
            lastWarning = warning;

            statusView.setText(DictationState.recordingStatusLabel(effective));
            int statusColor = warning ? ui.palette.statusWarn : (listening ? ui.palette.ink : ui.palette.muted);
            int iconTint = warning ? ui.palette.statusWarn : (listening ? ui.palette.shiftActive : ui.palette.muted);
            statusView.setTextColor(statusColor);
            ui.icon(statusView, R.drawable.ic_mic, iconTint);

            if (warning) {
                timerView.setTextColor(ui.palette.statusWarn);
                timerView.setBackground(ui.surface(ui.palette.statusWarnBg, 8));
            } else {
                timerView.setTextColor(ui.palette.muted);
                timerView.setBackground(null);
            }

            finishButton.setText(finalizing ? "正在识别…" : "说完了");
            finishButton.setEnabled(listening);
            finishButton.setAlpha(listening ? 1f : 0.55f);
            cancelButton.setEnabled(true);
            cancelButton.setAlpha(1f);

            int barColor = warning ? ui.palette.statusWarn : (listening ? ui.palette.shiftActive : ui.palette.muted);
            meterView.setStyle(barColor, ui.palette.line, listening);
        }

        String timerText = warning
                ? DictationState.countdownWarningText(elapsedMs) + " · " + DictationState.formatTimer(elapsedMs)
                : DictationState.formatTimer(elapsedMs);
        if (!timerText.equals(lastTimerText)) {
            lastTimerText = timerText;
            timerView.setText(timerText);
        }

        meterView.setLevel(listening ? audioLevel : 0f);
    }

    private static final class AudioLevelView extends View {
        private static final float[] WEIGHTS = {
                0.28f, 0.42f, 0.58f, 0.74f, 0.88f, 0.96f, 1.0f,
                0.96f, 0.88f, 0.74f, 0.58f, 0.42f, 0.28f
        };

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF barRect = new RectF();
        private final float[] barLevels = new float[BAR_COUNT];
        private final float barWidthPx;
        private final float barGapPx;
        private int activeColor;
        private int trackColor;
        private boolean listening;
        private float smoothedLevel;
        private int tick;

        AudioLevelView(Context context, int barWidthPx, int barGapPx) {
            super(context);
            this.barWidthPx = Math.max(2f, barWidthPx);
            this.barGapPx = Math.max(2f, barGapPx);
        }

        void setStyle(int activeColor, int trackColor, boolean listening) {
            this.activeColor = activeColor;
            this.trackColor = trackColor;
            this.listening = listening;
            if (!listening) {
                smoothedLevel = 0f;
                for (int i = 0; i < barLevels.length; i++) barLevels[i] = 0f;
            }
            invalidate();
        }

        void setLevel(float rawLevel) {
            float clamped = Math.max(0f, Math.min(1f, Float.isFinite(rawLevel) ? rawLevel : 0f));
            if (clamped >= smoothedLevel) {
                smoothedLevel = smoothedLevel * 0.35f + clamped * 0.65f;
            } else {
                smoothedLevel = smoothedLevel * 0.65f + clamped * 0.35f;
            }
            tick++;
            for (int i = 0; i < barLevels.length; i++) {
                float ripple = 0.82f + 0.18f * (float) Math.sin((tick * 0.75) + (i * 0.65));
                float target = listening ? Math.min(1f, smoothedLevel * WEIGHTS[i] * ripple) : 0f;
                barLevels[i] = barLevels[i] * 0.3f + target * 0.7f;
            }
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) return;

            float totalWidth = BAR_COUNT * barWidthPx + (BAR_COUNT - 1) * barGapPx;
            float scale = totalWidth > width ? (width / totalWidth) : 1f;
            float w = barWidthPx * scale;
            float gap = barGapPx * scale;
            float startX = (width - (BAR_COUNT * w + (BAR_COUNT - 1) * gap)) * 0.5f;
            float centerY = height * 0.5f;
            float minHeight = Math.max(w, height * 0.14f);
            float maxHeight = Math.max(minHeight, height * 0.88f);
            float radius = w * 0.5f;

            paint.setColor(listening ? activeColor : trackColor);
            for (int i = 0; i < BAR_COUNT; i++) {
                float barH = minHeight + (maxHeight - minHeight) * barLevels[i];
                float left = startX + i * (w + gap);
                barRect.set(left, centerY - barH * 0.5f, left + w, centerY + barH * 0.5f);
                canvas.drawRoundRect(barRect, radius, radius, paint);
            }
        }
    }
}
