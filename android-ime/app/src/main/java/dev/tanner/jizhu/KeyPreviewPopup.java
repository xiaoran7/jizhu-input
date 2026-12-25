package dev.tanner.jizhu;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.util.function.BooleanSupplier;

final class KeyPreviewPopup implements Ui.KeyPreview {
    private final Ui ui;
    private final View keys;
    private final BooleanSupplier passwordField;
    private final PopupWindow popup;
    private final TextView text;
    private View anchor;
    private final int[] location = new int[2];

    KeyPreviewPopup(Ui ui, View keys, int keyHeightDp, BooleanSupplier passwordField) {
        this.passwordField = passwordField;
        this.ui = ui;
        this.keys = keys;
        text = ui.imeLabel("", 28, Math.max(keyHeightDp + 12, 56));
        text.setGravity(Gravity.CENTER);
        text.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        text.setTextColor(ui.palette.previewText);
        text.setBackground(ui.surface(ui.palette.previewSurface, 12, 1, ui.palette.border));
        text.setElevation(ui.dp(6));
        popup = new PopupWindow(text,
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false);
        popup.setTouchable(false);
        popup.setFocusable(false);
        popup.setClippingEnabled(false);
        popup.setBackgroundDrawable(null);
        popup.setElevation(ui.dp(6));
    }

    @Override public void show(View key) {
        if (passwordField.getAsBoolean()) return;
        if (keys.getWindowToken() == null || !key.isAttachedToWindow()) return;
        if (!(key instanceof Button button)) return;
        CharSequence label = button.getText();
        if (label == null || label.length() == 0) return;
        text.setText(label);
        anchor = key;
        key.getLocationInWindow(location);
        int popupWidth = Math.max(key.getWidth() + ui.dp(12), ui.dp(48));
        int popupHeight = Math.max(key.getHeight() + ui.dp(12), ui.dp(56));
        View rootView = keys.getRootView();
        int windowWidth = rootView != null && rootView.getWidth() > 0 ? rootView.getWidth() : keys.getWidth();
        KeyTouch.PreviewPosition pos = KeyTouch.previewPosition(
                location[0], location[1],
                key.getWidth(), key.getHeight(),
                popupWidth, popupHeight, ui.dp(6), windowWidth);
        if (popup.isShowing()) {
            popup.update(pos.x(), pos.y(), popupWidth, popupHeight);
        } else {
            popup.setWidth(popupWidth);
            popup.setHeight(popupHeight);
            popup.showAtLocation(keys, Gravity.NO_GRAVITY, pos.x(), pos.y());
        }
    }

    @Override public void hide(View key) {
        if (anchor == key) dismiss();
    }

    void dismiss() {
        anchor = null;
        if (popup.isShowing()) {
            popup.dismiss();
        }
    }

}
