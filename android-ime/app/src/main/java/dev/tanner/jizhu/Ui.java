package dev.tanner.jizhu;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int INK = 0xff392d30;
    static final int PAPER = 0xfffffdfa;
    static final int ROSE = 0xffe8d8d2;
    static final int GOLD = 0xfff4d89c;
    static final int MUTED = 0xff796861;
    static final int LINE = 0xffeee4dc;
    static final int BORDER = 0xffd9ccc4;
    static final int GOLD_BORDER = 0xff8c5e14;
    static final int RIPPLE_DARK = 0x33392d30;
    static final int RIPPLE_LIGHT = 0x40fffdfa;
    final Context context;

    Ui(Context context) { this.context = context; }

    int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    LinearLayout row() {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    LinearLayout column() {
        var column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    GradientDrawable surface(int color, int radius) {
        return surface(color, radius, 0, 0);
    }

    GradientDrawable surface(int color, int radius, int strokeDp, int strokeColor) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(radius));
        shape.setColor(color);
        if (strokeDp > 0 && strokeColor != 0) shape.setStroke(dp(strokeDp), strokeColor);
        return shape;
    }

    TextView label(String text, int size) {
        TextView label = new TextView(context);
        label.setText(text);
        label.setTextColor(INK);
        label.setTextSize(size);
        label.setGravity(Gravity.CENTER_VERTICAL);
        return label;
    }

    TextView heading(String text) {
        TextView label = label(text, 18);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        return label;
    }

    void icon(TextView label, int resource) {
        label.setCompoundDrawablesRelativeWithIntrinsicBounds(resource, 0, 0, 0);
        label.setCompoundDrawablePadding(dp(6));
    }

    RippleDrawable ripple(int color, int radius) {
        return ripple(color, radius, 0, 0);
    }

    RippleDrawable ripple(int color, int radius, int strokeDp, int strokeColor) {
        int tint = color == INK ? RIPPLE_LIGHT : RIPPLE_DARK;
        return new RippleDrawable(ColorStateList.valueOf(tint),
                surface(color, radius, strokeDp, strokeColor), surface(INK, radius));
    }

    ImageButton iconButton(int resource, String description, int color, View.OnClickListener action) {
        var button = new ImageButton(context);
        button.setImageResource(resource);
        button.setContentDescription(description);
        button.setBackground(ripple(color, 10));
        button.setPadding(0, 0, 0, 0);
        button.setOnClickListener(action);
        return button;
    }

    Button button(String title, int color, int size, View.OnClickListener action) {
        Button button = new Button(context);
        button.setAllCaps(false);
        button.setStateListAnimator(null);
        button.setText(title);
        button.setSingleLine();
        button.setTextColor(color == INK ? PAPER : INK);
        button.setTextSize(size);
        button.setTypeface(Typeface.SANS_SERIF);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(0);
        button.setPadding(0, 0, 0, 0);
        button.setBackground(ripple(color, color == INK ? 14 : 10));
        button.setTag(color);
        button.setOnClickListener(action);
        return button;
    }

    void setButtonColor(Button button, int color) {
        if (button.getTag() instanceof Integer current && current == color) return;
        button.setTextColor(color == INK ? PAPER : INK);
        button.setBackground(ripple(color, color == INK ? 14 : 10));
        button.setTag(color);
    }

    interface KeyPreview {
        void show(View key);
        void hide(View key);
    }

    Runnable attachTouchDown(View view, View.OnClickListener action, KeyPreview preview) {
        KeyTouch.TouchDownGate gate = new KeyTouch.TouchDownGate();
        view.setOnClickListener(clicked -> {
            if (!gate.shouldRunClick()) return;
            clicked.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (action != null) action.onClick(clicked);
        });
        Runnable reset = () -> {
            boolean wasActive = gate.isActive();
            gate.reset();
            if (wasActive) {
                view.setPressed(false);
                if (preview != null) preview.hide(view);
            }
        };
        view.setOnTouchListener((v, event) -> {
            if (!v.isEnabled()) return false;
            int eventAction = event.getActionMasked();
            if (eventAction == MotionEvent.ACTION_DOWN) {
                if (gate.onDown()) {
                    v.drawableHotspotChanged(event.getX(), event.getY());
                    v.setPressed(true);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    if (preview != null) preview.show(v);
                    if (action != null) action.onClick(v);
                }
                return true;
            }
            if (eventAction == MotionEvent.ACTION_MOVE) {
                return gate.isActive();
            }
            if (eventAction == MotionEvent.ACTION_UP) {
                if (gate.onUp()) {
                    v.setPressed(false);
                    if (preview != null) preview.hide(v);
                    gate.beginSuppressedClick();
                    try {
                        v.performClick();
                    } finally {
                        gate.endSuppressedClick();
                    }
                }
                return true;
            }
            if (eventAction == MotionEvent.ACTION_CANCEL) {
                if (gate.onCancel()) {
                    v.setPressed(false);
                    if (preview != null) preview.hide(v);
                }
                return true;
            }
            return false;
        });
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { reset.run(); }
        });
        return reset;
    }

    void attachTouchHaptic(View view) {
        view.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN && v.isEnabled()) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            }
            return false;
        });
    }

    Runnable attachRepeatingKey(View view, Runnable action, int driftSlopPx) {
        KeyTouch.RepeatKeyState state = new KeyTouch.RepeatKeyState();
        int[] scheduledGen = {0};
        Runnable repeat = new Runnable() {
            @Override public void run() {
                if (!view.isShown() || !view.isAttachedToWindow()) {
                    state.onCancel();
                    view.setPressed(false);
                    return;
                }
                KeyTouch.RepeatAction tick = state.onRepeatTick(scheduledGen[0]);
                if (!tick.fire()) return;
                action.run();
                if (tick.nextDelayMs() >= 0) view.postDelayed(this, tick.nextDelayMs());
            }
        };
        Runnable cancel = () -> {
            view.removeCallbacks(repeat);
            if (state.onCancel()) view.setPressed(false);
        };
        view.setOnClickListener(clicked -> {
            if (!state.shouldRunClick()) return;
            clicked.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            action.run();
        });
        view.setOnTouchListener((v, event) -> {
            if (!v.isEnabled()) return false;
            int eventAction = event.getActionMasked();
            if (eventAction == MotionEvent.ACTION_DOWN) {
                KeyTouch.RepeatAction down = state.onDown();
                if (down.fire()) {
                    v.removeCallbacks(repeat);
                    v.drawableHotspotChanged(event.getX(), event.getY());
                    v.setPressed(down.pressed());
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    action.run();
                    if (down.nextDelayMs() >= 0) {
                        scheduledGen[0] = state.generation();
                        v.postDelayed(repeat, down.nextDelayMs());
                    }
                }
                return true;
            }
            if (eventAction == MotionEvent.ACTION_MOVE) {
                KeyTouch.RepeatAction move = state.onMove(
                        event.getX(), event.getY(), v.getWidth(), v.getHeight(), driftSlopPx);
                if (move.cancelScheduled()) {
                    v.removeCallbacks(repeat);
                    v.setPressed(move.pressed());
                }
                return state.isActive();
            }
            if (eventAction == MotionEvent.ACTION_UP) {
                v.removeCallbacks(repeat);
                if (state.onUp()) {
                    v.setPressed(false);
                    state.beginSuppressedClick();
                    try {
                        v.performClick();
                    } finally {
                        state.endSuppressedClick();
                    }
                }
                return true;
            }
            if (eventAction == MotionEvent.ACTION_CANCEL) {
                cancel.run();
                return true;
            }
            return false;
        });
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { cancel.run(); }
        });
        return cancel;
    }

    LinearLayout.LayoutParams cell(float weight, int height) {
        var params = new LinearLayout.LayoutParams(0, dp(height), weight);
        params.setMargins(dp(2), dp(3), dp(2), dp(3));
        return params;
    }
}
