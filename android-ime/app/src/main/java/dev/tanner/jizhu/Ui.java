package dev.tanner.jizhu;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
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

    LinearLayout.LayoutParams cell(float weight, int height) {
        var params = new LinearLayout.LayoutParams(0, dp(height), weight);
        int horizontalMargin = dp(ImeLayout.KEY_HORIZONTAL_MARGIN_DP);
        params.setMargins(horizontalMargin, dp(3), horizontalMargin, dp(3));
        return params;
    }
}
