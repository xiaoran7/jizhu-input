package dev.tanner.jizhu;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableString;
import android.text.style.ImageSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    final Context context;
    final ImePalette palette;

    Ui(Context context) { this(context, ImePalette.from(context)); }

    Ui(Context context, ImePalette palette) {
        this.context = context;
        this.palette = palette;
    }

    int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    float fontScale() {
        return context.getResources().getConfiguration().fontScale;
    }

    void applyImeTextSize(TextView view, int nominalSp, int containerHeightDp) {
        view.setIncludeFontPadding(false);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP,
                ImeLayout.boundedTextSizeDp(nominalSp, fontScale(), containerHeightDp));
    }

    void applyImeAutoSize(TextView view, int nominalSp, int containerHeightDp) {
        view.setIncludeFontPadding(false);
        view.setMaxLines(1);
        view.setHorizontallyScrolling(false);
        int maxDp = ImeLayout.autoSizeMaxTextSizeDp(nominalSp, fontScale(), containerHeightDp);
        int minDp = ImeLayout.autoSizeMinTextSizeDp(maxDp);
        if (maxDp > minDp) {
            view.setAutoSizeTextTypeUniformWithConfiguration(minDp, maxDp, 1, TypedValue.COMPLEX_UNIT_DIP);
        } else {
            view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, maxDp);
        }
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
        label.setTextColor(palette.ink);
        label.setTextSize(size);
        label.setGravity(Gravity.CENTER_VERTICAL);
        return label;
    }

    TextView imeLabel(String text, int nominalSp, int containerHeightDp) {
        TextView label = new TextView(context);
        label.setText(text);
        label.setTextColor(palette.ink);
        applyImeTextSize(label, nominalSp, containerHeightDp);
        label.setGravity(Gravity.CENTER_VERTICAL);
        return label;
    }

    TextView heading(String text) {
        TextView label = label(text, 18);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        return label;
    }

    void icon(TextView label, int resource, int tint) {
        var icon = context.getDrawable(resource).mutate();
        if (tint != 0) icon.setTint(tint);
        label.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
        label.setCompoundDrawablePadding(dp(6));
    }

    void keyIcon(Button button, int resource, int tint) {
        var icon = context.getDrawable(resource).mutate();
        if (tint != 0) icon.setTint(tint);
        icon.setBounds(0, 0, icon.getIntrinsicWidth(), icon.getIntrinsicHeight());
        var label = new SpannableString("\ufffc");
        label.setSpan(new ImageSpan(icon, ImageSpan.ALIGN_CENTER), 0, 1, 0);
        button.setText(label);
    }

    RippleDrawable ripple(int color, int radius) {
        return ripple(color, radius, 0, 0);
    }

    RippleDrawable ripple(int color, int radius, int strokeDp, int strokeColor) {
        int tint = palette.rippleColorFor(color);
        return new RippleDrawable(ColorStateList.valueOf(tint),
                surface(color, radius, strokeDp, strokeColor), surface(0xffffffff, radius));
    }

    static final class KeyButton extends Button {
        private View.OnTouchListener touchHandler;

        KeyButton(Context context) { super(context); }

        void setTouchHandler(View.OnTouchListener handler) {
            this.touchHandler = handler;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (touchHandler != null && touchHandler.onTouch(this, event)) {
                return true;
            }
            return super.onTouchEvent(event);
        }

        @Override public boolean performClick() {
            return super.performClick();
        }
    }

    static final class KeyImageButton extends ImageButton {
        private View.OnTouchListener touchHandler;

        KeyImageButton(Context context) { super(context); }

        void setTouchHandler(View.OnTouchListener handler) {
            this.touchHandler = handler;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (touchHandler != null && touchHandler.onTouch(this, event)) {
                return true;
            }
            return super.onTouchEvent(event);
        }

        @Override public boolean performClick() {
            return super.performClick();
        }
    }

    private void configureIconButton(ImageButton button, int resource, String description,
                                     int color, int tint, View.OnClickListener action) {
        button.setImageResource(resource);
        if (tint != 0) button.setImageTintList(ColorStateList.valueOf(tint));
        button.setContentDescription(description);
        button.setBackground(ripple(color, 10));
        button.setPadding(0, 0, 0, 0);
        button.setOnClickListener(action);
    }

    ImageButton iconButton(int resource, String description, int color, View.OnClickListener action) {
        return iconButton(resource, description, color, palette.textColorFor(color), action);
    }

    ImageButton iconButton(int resource, String description, int color, int tint, View.OnClickListener action) {
        var button = new ImageButton(context);
        configureIconButton(button, resource, description, color, tint, action);
        return button;
    }

    KeyImageButton keyIconButton(int resource, String description, int color, View.OnClickListener action) {
        return keyIconButton(resource, description, color, palette.textColorFor(color), action);
    }

    KeyImageButton keyIconButton(int resource, String description, int color, int tint, View.OnClickListener action) {
        var button = new KeyImageButton(context);
        configureIconButton(button, resource, description, color, tint, action);
        return button;
    }

    private void configureButtonBase(Button button, CharSequence title, int color, View.OnClickListener action) {
        button.setAllCaps(false);
        button.setStateListAnimator(null);
        button.setText(title);
        button.setTextColor(palette.textColorFor(color));
        button.setTypeface(Typeface.SANS_SERIF);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(0);
        button.setPadding(0, 0, 0, 0);
        button.setBackground(ripple(color, color == palette.ink ? 14 : 10));
        button.setTag(color);
        button.setOnClickListener(action);
    }

    private void configureButton(Button button, String title, int color, int size, View.OnClickListener action) {
        configureButtonBase(button, title, color, action);
        button.setSingleLine();
        button.setTextSize(size);
    }

    private void configureImeButton(Button button, CharSequence title, int color, int nominalSp,
                                    int containerHeightDp, boolean autoSize, View.OnClickListener action) {
        configureButtonBase(button, title, color, action);
        if (autoSize) {
            applyImeAutoSize(button, nominalSp, containerHeightDp);
        } else {
            button.setSingleLine();
            applyImeTextSize(button, nominalSp, containerHeightDp);
        }
    }

    Button button(String title, int color, int size, View.OnClickListener action) {
        Button button = new Button(context);
        configureButton(button, title, color, size, action);
        return button;
    }

    Button imeButton(CharSequence title, int color, int nominalSp, int containerHeightDp, View.OnClickListener action) {
        Button button = new Button(context);
        configureImeButton(button, title, color, nominalSp, containerHeightDp, false, action);
        return button;
    }

    Button imeAutoSizeButton(String title, int color, int nominalSp, int containerHeightDp,
                             View.OnClickListener action) {
        Button button = new Button(context);
        configureImeButton(button, title, color, nominalSp, containerHeightDp, true, action);
        return button;
    }

    KeyButton imeKeyButton(String title, int color, int nominalSp, int containerHeightDp,
                           View.OnClickListener action) {
        KeyButton button = new KeyButton(context);
        configureImeButton(button, title, color, nominalSp, containerHeightDp, true, action);
        return button;
    }

    void setButtonColor(Button button, int color) {
        if (button.getTag() instanceof Integer current && current == color) return;
        button.setTextColor(palette.textColorFor(color));
        button.setBackground(ripple(color, color == palette.ink ? 14 : 10));
        button.setTag(color);
    }

    interface KeyPreview {
        void show(View key);
        void hide(View key);
    }

    record ShiftHandle(Runnable reset, Runnable onOtherKeyDown) {}

    private void setTouchHandler(View view, View.OnTouchListener handler) {
        if (view instanceof KeyButton keyButton) {
            keyButton.setTouchHandler(handler);
        } else if (view instanceof KeyImageButton keyImageButton) {
            keyImageButton.setTouchHandler(handler);
        } else {
            view.setOnTouchListener(handler);
        }
    }

    interface HintedTouchHandler {
        boolean onTouch(int actionMasked, float x, float y);
    }

    interface HintedKeyTarget {
        boolean isEnabled();
        boolean isShown();
        boolean isAttachedToWindow();
        int getWidth();
        int getHeight();
        void setPressed(boolean pressed);
        void drawableHotspotChanged(float x, float y);
        void performHapticFeedback(int feedbackConstant);
        void playSoundEffect(int soundConstant);
        boolean isSoundEffectsEnabled();
        void setSoundEffectsEnabled(boolean enabled);
        boolean performClick();
        boolean performLongClick();
        void postDelayed(Runnable action, long delayMillis);
        void removeCallbacks(Runnable action);
        void setOnClickListener(Runnable listener);
        void setTouchHandler(HintedTouchHandler handler);
        void setOnDetachListener(Runnable onDetach);
    }

    // A second finger settles the previous tap before the next key changes the composition.
    private Object pendingKey;
    private Runnable pendingSettle;

    private void clearPendingHintedKey() {
        pendingKey = null;
        pendingSettle = null;
    }

    void settleHintedKey() {
        if (pendingSettle == null) return;
        Runnable settle = pendingSettle;
        clearPendingHintedKey();
        settle.run();
    }

    Runnable attachHintedKey(View key, View.OnClickListener tap, KeyPreview preview,
                             int driftSlopPx, Runnable beforeDown) {
        HintedKeyTarget target = new HintedKeyTarget() {
            @Override public boolean isEnabled() { return key.isEnabled(); }
            @Override public boolean isShown() { return key.isShown(); }
            @Override public boolean isAttachedToWindow() { return key.isAttachedToWindow(); }
            @Override public int getWidth() { return key.getWidth(); }
            @Override public int getHeight() { return key.getHeight(); }
            @Override public void setPressed(boolean pressed) { key.setPressed(pressed); }
            @Override public void drawableHotspotChanged(float x, float y) { key.drawableHotspotChanged(x, y); }
            @Override public void performHapticFeedback(int feedbackConstant) { key.performHapticFeedback(feedbackConstant); }
            @Override public void playSoundEffect(int soundConstant) { key.playSoundEffect(soundConstant); }
            @Override public boolean isSoundEffectsEnabled() { return key.isSoundEffectsEnabled(); }
            @Override public void setSoundEffectsEnabled(boolean enabled) { key.setSoundEffectsEnabled(enabled); }
            @Override public boolean performClick() { return key.performClick(); }
            @Override public boolean performLongClick() { return key.performLongClick(); }
            @Override public void postDelayed(Runnable action, long delayMillis) { key.postDelayed(action, delayMillis); }
            @Override public void removeCallbacks(Runnable action) { key.removeCallbacks(action); }
            @Override public void setOnClickListener(Runnable listener) {
                key.setOnClickListener(clicked -> listener.run());
            }
            @Override public void setTouchHandler(HintedTouchHandler handler) {
                Ui.this.setTouchHandler(key, (v, event) ->
                        handler.onTouch(event.getActionMasked(), event.getX(), event.getY()));
            }
            @Override public void setOnDetachListener(Runnable onDetach) {
                key.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override public void onViewAttachedToWindow(View v) {}
                    @Override public void onViewDetachedFromWindow(View v) { onDetach.run(); }
                });
            }
        };
        return attachHintedKey(
                target,
                tap != null ? () -> tap.onClick(key) : null,
                preview != null ? () -> preview.show(key) : null,
                preview != null ? () -> preview.hide(key) : null,
                driftSlopPx,
                android.view.ViewConfiguration.getLongPressTimeout(),
                beforeDown);
    }

    Runnable attachHintedKey(HintedKeyTarget key, Runnable tap, Runnable showPreview, Runnable hidePreview,
                             int driftSlopPx, long longPressTimeoutMs, Runnable beforeDown) {
        KeyTouch.HintedKeyState state = new KeyTouch.HintedKeyState();
        int[] scheduledGen = {0};
        boolean[] touchCommit = {false};
        Runnable commitTouchClick = () -> {
            boolean soundEnabled = key.isSoundEffectsEnabled();
            touchCommit[0] = true;
            if (soundEnabled) key.setSoundEffectsEnabled(false);
            try {
                key.performClick();
            } finally {
                touchCommit[0] = false;
                if (soundEnabled) key.setSoundEffectsEnabled(true);
            }
        };
        Runnable hold = () -> {
            if (!key.isShown() || !key.isAttachedToWindow()) {
                if (pendingKey == key) clearPendingHintedKey();
                state.onCancel();
                key.setPressed(false);
                if (hidePreview != null) hidePreview.run();
                return;
            }
            if (!state.onLongPressTimeout(scheduledGen[0])) return;
            if (pendingKey == key) clearPendingHintedKey();
            if (hidePreview != null) hidePreview.run();
            key.setPressed(false);
            key.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            key.performLongClick();
        };
        Runnable settle = () -> {
            key.removeCallbacks(hold);
            if (!state.onSettle()) return;
            if (hidePreview != null) hidePreview.run();
            commitTouchClick.run();
        };
        Runnable reset = () -> {
            key.removeCallbacks(hold);
            if (pendingKey == key) clearPendingHintedKey();
            if (state.onCancel()) {
                key.setPressed(false);
                if (hidePreview != null) hidePreview.run();
            }
        };
        key.setOnClickListener(() -> {
            if (touchCommit[0]) {
                touchCommit[0] = false;
                if (tap != null) tap.run();
                return;
            }
            if (!state.shouldRunClick()) return;
            if (beforeDown != null) beforeDown.run();
            key.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (tap != null) tap.run();
        });
        key.setTouchHandler((eventAction, x, y) -> {
            if (!key.isEnabled()) return false;
            if (eventAction == MotionEvent.ACTION_DOWN) {
                if (state.onDown()) {
                    if (beforeDown != null) beforeDown.run();
                    key.removeCallbacks(hold);
                    pendingKey = key;
                    pendingSettle = settle;
                    scheduledGen[0] = state.generation();
                    key.drawableHotspotChanged(x, y);
                    key.setPressed(true);
                    key.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    key.playSoundEffect(SoundEffectConstants.CLICK);
                    if (showPreview != null) showPreview.run();
                    key.postDelayed(hold, longPressTimeoutMs);
                }
                return true;
            }
            if (eventAction == MotionEvent.ACTION_MOVE) {
                if (state.onMove(x, y, key.getWidth(), key.getHeight(), driftSlopPx)) {
                    key.removeCallbacks(hold);
                    if (pendingKey == key) clearPendingHintedKey();
                    key.setPressed(false);
                    if (hidePreview != null) hidePreview.run();
                }
                return state.isActive();
            }
            if (eventAction == MotionEvent.ACTION_UP) {
                key.removeCallbacks(hold);
                if (pendingKey == key) clearPendingHintedKey();
                boolean fireTap = state.onUp();
                key.setPressed(false);
                if (hidePreview != null) hidePreview.run();
                if (fireTap) commitTouchClick.run();
                return true;
            }
            if (eventAction == MotionEvent.ACTION_CANCEL) {
                reset.run();
                return true;
            }
            return false;
        });
        key.setOnDetachListener(reset);
        return reset;
    }

    Runnable attachTouchDown(View view, View.OnClickListener action, KeyPreview preview, Runnable beforeDown) {
        KeyTouch.TouchDownGate gate = new KeyTouch.TouchDownGate();
        view.setOnClickListener(clicked -> {
            if (!gate.shouldRunClick()) return;
            if (beforeDown != null) beforeDown.run();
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
        setTouchHandler(view, (v, event) -> {
            if (!v.isEnabled()) return false;
            int eventAction = event.getActionMasked();
            if (eventAction == MotionEvent.ACTION_DOWN) {
                if (gate.onDown()) {
                    if (beforeDown != null) beforeDown.run();
                    v.drawableHotspotChanged(event.getX(), event.getY());
                    v.setPressed(true);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    v.playSoundEffect(SoundEffectConstants.CLICK);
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

    ShiftHandle attachShiftKey(View view, Runnable onTap, Runnable onLongPress,
                               int driftSlopPx, int longPressTimeoutMs, Runnable beforeDown) {
        KeyTouch.ShiftKeyState state = new KeyTouch.ShiftKeyState();
        int[] scheduledGen = {0};
        Runnable longPress = () -> {
            if (!view.isShown() || !view.isAttachedToWindow()) {
                state.onCancel();
                view.setPressed(false);
                return;
            }
            if (!state.onLongPressTimeout(scheduledGen[0])) return;
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            onLongPress.run();
        };
        Runnable cancel = () -> {
            view.removeCallbacks(longPress);
            if (state.onCancel()) view.setPressed(false);
        };
        Runnable onOtherKeyDown = () -> {
            if (state.onOtherKeyDown()) view.removeCallbacks(longPress);
        };
        view.setOnClickListener(clicked -> {
            if (!state.shouldRunClick()) return;
            if (beforeDown != null) beforeDown.run();
            clicked.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            onTap.run();
        });
        view.setOnLongClickListener(clicked -> {
            if (!state.shouldRunClick()) return false;
            if (beforeDown != null) beforeDown.run();
            clicked.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            onLongPress.run();
            return true;
        });
        setTouchHandler(view, (v, event) -> {
            if (!v.isEnabled()) return false;
            int eventAction = event.getActionMasked();
            if (eventAction == MotionEvent.ACTION_DOWN) {
                if (state.onDown()) {
                    if (beforeDown != null) beforeDown.run();
                    v.removeCallbacks(longPress);
                    v.drawableHotspotChanged(event.getX(), event.getY());
                    v.setPressed(true);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    v.playSoundEffect(SoundEffectConstants.CLICK);
                    onTap.run();
                    scheduledGen[0] = state.generation();
                    v.postDelayed(longPress, longPressTimeoutMs);
                }
                return true;
            }
            if (eventAction == MotionEvent.ACTION_MOVE) {
                if (state.onMove(event.getX(), event.getY(), v.getWidth(), v.getHeight(), driftSlopPx)) {
                    v.removeCallbacks(longPress);
                    v.setPressed(false);
                }
                return state.isActive();
            }
            if (eventAction == MotionEvent.ACTION_UP) {
                v.removeCallbacks(longPress);
                if (state.onUp()) v.setPressed(false);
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
        return new ShiftHandle(cancel, onOtherKeyDown);
    }

    Runnable attachRepeatingKey(View view, Runnable action, int driftSlopPx, Runnable beforeDown) {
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
            if (beforeDown != null) beforeDown.run();
            clicked.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            action.run();
        });
        setTouchHandler(view, (v, event) -> {
            if (!v.isEnabled()) return false;
            int eventAction = event.getActionMasked();
            if (eventAction == MotionEvent.ACTION_DOWN) {
                KeyTouch.RepeatAction down = state.onDown();
                if (down.fire()) {
                    if (beforeDown != null) beforeDown.run();
                    v.removeCallbacks(repeat);
                    v.drawableHotspotChanged(event.getX(), event.getY());
                    v.setPressed(down.pressed());
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    v.playSoundEffect(SoundEffectConstants.CLICK);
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
                if (state.onUp()) v.setPressed(false);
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
        int horizontalMargin = dp(ImeLayout.KEY_HORIZONTAL_MARGIN_DP);
        params.setMargins(horizontalMargin, dp(3), horizontalMargin, dp(3));
        return params;
    }
}
