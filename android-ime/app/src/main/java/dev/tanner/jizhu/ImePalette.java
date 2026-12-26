package dev.tanner.jizhu;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;

final class ImePalette {
    static final int HANDLED_CONFIG_CHANGES = ActivityInfo.CONFIG_UI_MODE;
    static final ImePalette LIGHT = new ImePalette(
            false,
            new int[]{0xfff5f9ff, 0xffe8effd, 0xfff6f6ff},
            0xfaffffff,
            0xffd5dae5,
            0xff091122,
            0xff596273,
            0xff474f5e,
            0xff392d30,
            0xfffffdfa,
            0xfffffdfa,
            0xfff4d89c,
            0xff392d30,
            0xffe8d8d2,
            0xff392d30,
            0xff63544e,
            0xffeee4dc,
            0xffd9ccc4,
            0x33392d30,
            0x40fffdfa,
            0xff286bff,
            0xffffffff,
            0xfffffdfa,
            0xff392d30,
            0xe6ffffff,
            0xffffffff,
            0xfff7efe9,
            0xfff7f2ed,
            0xffa17751,
            0xff392d30,
            0xfffffdfa,
            0xffc38b28,
            0xff8a7973,
            0xff4e8065,
            0xffad7540,
            0xff2f6f51,
            0xff8a5010,
            0xfffdf3df,
            0xffa6342a,
            0xfffbece9,
            new int[]{0xff6d4aff, 0xff4b63e6, 0xff2563eb},
            0xffffffff
    );

    static final ImePalette DARK = new ImePalette(
            true,
            new int[]{0xff11151d, 0xff141821, 0xff181d28},
            0xff2c3240,
            0xff202530,
            0xfff1f4f9,
            0xffa7b1c4,
            0xff9ba6bc,
            0xfff1f4f9,
            0xff11151d,
            0xff1c212c,
            0xff5c4516,
            0xfff8e8c8,
            0xff4a3330,
            0xfff5e3de,
            0xffb4bdd0,
            0xff2e3545,
            0xff3d4556,
            0x40000000,
            0x33ffffff,
            0xff2563eb,
            0xffffffff,
            0xff363d4e,
            0xfff1f4f9,
            0xff202530,
            0xff2c3240,
            0xff11151d,
            0xff262c3a,
            0xffd6a456,
            0xfff1f4f9,
            0xffcbd5e1,
            0xffb47d1e,
            0xff475569,
            0xff52b788,
            0xffe09f3e,
            0xff52b788,
            0xfff3c677,
            0xff332712,
            0xfffca5a5,
            0xff3d1e20,
            new int[]{0xff6d4aff, 0xff4b63e6, 0xff2563eb},
            0xffffffff
    );

    final boolean night;
    private final int[] rootGradient;
    final int key;
    final int action;
    final int text;
    final int keyHint;
    final int langInactive;
    final int ink;
    final int onInk;
    final int paper;
    final int gold;
    final int onGold;
    final int rose;
    final int onRose;
    final int muted;
    final int line;
    final int border;
    final int rippleDark;
    final int rippleLight;
    final int shiftActive;
    final int onShiftActive;
    final int previewSurface;
    final int previewText;
    final int toolbarButton;
    final int symbolTabActive;
    final int activityBackground;
    final int fieldSurface;
    final int fieldFocusBorder;
    final int switchThumbOn;
    final int switchThumbOff;
    final int switchTrackOn;
    final int switchTrackOff;
    final int statusReady;
    final int statusPending;
    final int statusSuccess;
    final int statusWarn;
    final int statusWarnBg;
    final int statusError;
    final int statusErrorBg;
    private final int[] dreamGradient;
    final int onDream;

    private ImePalette(
            boolean night,
            int[] rootGradient,
            int key,
            int action,
            int text,
            int keyHint,
            int langInactive,
            int ink,
            int onInk,
            int paper,
            int gold,
            int onGold,
            int rose,
            int onRose,
            int muted,
            int line,
            int border,
            int rippleDark,
            int rippleLight,
            int shiftActive,
            int onShiftActive,
            int previewSurface,
            int previewText,
            int toolbarButton,
            int symbolTabActive,
            int activityBackground,
            int fieldSurface,
            int fieldFocusBorder,
            int switchThumbOn,
            int switchThumbOff,
            int switchTrackOn,
            int switchTrackOff,
            int statusReady,
            int statusPending,
            int statusSuccess,
            int statusWarn,
            int statusWarnBg,
            int statusError,
            int statusErrorBg,
            int[] dreamGradient,
            int onDream) {
        this.night = night;
        this.rootGradient = rootGradient.clone();
        this.key = key;
        this.action = action;
        this.text = text;
        this.keyHint = keyHint;
        this.langInactive = langInactive;
        this.ink = ink;
        this.onInk = onInk;
        this.paper = paper;
        this.gold = gold;
        this.onGold = onGold;
        this.rose = rose;
        this.onRose = onRose;
        this.muted = muted;
        this.line = line;
        this.border = border;
        this.rippleDark = rippleDark;
        this.rippleLight = rippleLight;
        this.shiftActive = shiftActive;
        this.onShiftActive = onShiftActive;
        this.previewSurface = previewSurface;
        this.previewText = previewText;
        this.toolbarButton = toolbarButton;
        this.symbolTabActive = symbolTabActive;
        this.activityBackground = activityBackground;
        this.fieldSurface = fieldSurface;
        this.fieldFocusBorder = fieldFocusBorder;
        this.switchThumbOn = switchThumbOn;
        this.switchThumbOff = switchThumbOff;
        this.switchTrackOn = switchTrackOn;
        this.switchTrackOff = switchTrackOff;
        this.statusReady = statusReady;
        this.statusPending = statusPending;
        this.statusSuccess = statusSuccess;
        this.statusWarn = statusWarn;
        this.statusWarnBg = statusWarnBg;
        this.statusError = statusError;
        this.statusErrorBg = statusErrorBg;
        this.dreamGradient = dreamGradient.clone();
        this.onDream = onDream;
    }

    static boolean isNightMode(int uiMode) {
        return (uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    static boolean isUiModeOnlyConfigDiff(int configDiff) {
        return configDiff == ActivityInfo.CONFIG_UI_MODE;
    }

    static boolean isHandledConfigDiff(int configDiff, int handledConfigChanges) {
        return (configDiff & ~handledConfigChanges) == 0;
    }

    static ImePalette of(boolean night) {
        return night ? DARK : LIGHT;
    }

    static ImePalette fromUiMode(int uiMode) {
        return of(isNightMode(uiMode));
    }

    static ImePalette from(Context context) {
        if (context == null || context.getResources() == null || context.getResources().getConfiguration() == null) {
            return LIGHT;
        }
        return fromUiMode(context.getResources().getConfiguration().uiMode);
    }

    int[] rootGradient() {
        return rootGradient.clone();
    }

    int[] dreamGradient() {
        return dreamGradient.clone();
    }

    int textColorFor(int surfaceColor) {
        if (surfaceColor == ink) return onInk;
        if (surfaceColor == gold) return onGold;
        if (surfaceColor == rose) return onRose;
        if (surfaceColor == shiftActive) return onShiftActive;
        if (surfaceColor == key || surfaceColor == action) return text;
        return ink;
    }

    int secondaryTextColorFor(int surfaceColor) {
        if (surfaceColor == ink) return onInk;
        if (surfaceColor == shiftActive) return onShiftActive;
        if (surfaceColor == key) return keyHint;
        if (surfaceColor == action) return langInactive;
        return muted;
    }

    int rippleColorFor(int surfaceColor) {
        if (night) {
            return surfaceColor == ink ? rippleDark : rippleLight;
        }
        return (surfaceColor == ink || surfaceColor == shiftActive) ? rippleLight : rippleDark;
    }
}
