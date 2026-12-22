package dev.tanner.jizhu;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.PopupWindow;
import android.widget.TextView;

import static dev.tanner.jizhu.Ui.*;

final class KeyPreview {
    private final Ui ui;
    private final TextView label;
    private final PopupWindow popup;

    KeyPreview(Ui ui) {
        this.ui = ui;
        label = new TextView(ui.context);
        label.setGravity(Gravity.CENTER);
        label.setTextColor(INK);
        label.setTextSize(26);
        label.setTypeface(Typeface.SANS_SERIF);
        label.setSingleLine();
        var background = ui.surface(PAPER, 10);
        background.setStroke(ui.dp(1), ROSE);
        label.setBackground(background);
        label.setElevation(ui.dp(4));

        popup = new PopupWindow(label, ui.dp(48), ui.dp(56), false);
        popup.setTouchable(false);
        popup.setFocusable(false);
        popup.setClippingEnabled(true);
        popup.setBackgroundDrawable(null);
    }

    static int[] position(int keyLeft, int keyTop, int keyWidth, int rootWidth,
                          int popupWidth, int popupHeight, int gap, int margin) {
        int x = keyLeft + (keyWidth - popupWidth) / 2;
        if (rootWidth > 0) {
            int maxX = Math.max(margin, rootWidth - popupWidth - margin);
            x = Math.max(margin, Math.min(x, maxX));
        } else {
            x = Math.max(margin, x);
        }
        int y = Math.max(0, keyTop - popupHeight - gap);
        return new int[]{x, y};
    }

    void show(View key, CharSequence text) {
        if (text == null || text.length() == 0) return;
        if (key.getWindowToken() == null || !key.isAttachedToWindow()) return;
        if (key.getWidth() <= 0 || key.getHeight() <= 0) return;
        int[] location = new int[2];
        key.getLocationInWindow(location);
        int width = Math.max(key.getWidth() + ui.dp(12), ui.dp(48));
        int height = ui.dp(56);
        View root = key.getRootView();
        int rootWidth = root != null ? root.getWidth() : 0;
        int[] coords = position(location[0], location[1], key.getWidth(), rootWidth,
                width, height, ui.dp(6), ui.dp(2));
        label.setText(text);
        if (popup.isShowing()) {
            popup.update(coords[0], coords[1], width, height);
        } else {
            popup.setWidth(width);
            popup.setHeight(height);
            popup.showAtLocation(key, Gravity.NO_GRAVITY, coords[0], coords[1]);
        }
    }

    void dismiss() {
        if (popup.isShowing()) popup.dismiss();
    }
}
