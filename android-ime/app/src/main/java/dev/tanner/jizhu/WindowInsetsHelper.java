package dev.tanner.jizhu;

import android.annotation.TargetApi;
import android.graphics.Insets;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

final class WindowInsetsHelper {
    static final int API_DISPLAY_CUTOUT = 28;
    static final int API_WINDOW_INSETS_TYPE = 30;
    static final int API_EDGE_TO_EDGE_BARS = 35;

    static final int INSET_SYSTEM_BARS = 1;
    static final int INSET_DISPLAY_CUTOUT = 1 << 1;
    static final int INSET_IME = 1 << 2;
    static final int ACTIVITY_MODERN_INSET_MASK = INSET_SYSTEM_BARS | INSET_DISPLAY_CUTOUT | INSET_IME;
    static final int KEYBOARD_MODERN_INSET_MASK = INSET_SYSTEM_BARS | INSET_DISPLAY_CUTOUT;

    record Edges(int left, int top, int right, int bottom) {
        static final Edges ZERO = new Edges(0, 0, 0, 0);
    }

    interface ActivityInsetReader {
        Edges modern(int insetMask);
        Edges legacy();
    }

    interface KeyboardInsetReader {
        Edges modern(int insetMask);
        Edges legacySystemWindow();
        Edges displayCutout();
    }

    interface NavigationBarAppearanceTarget {
        boolean applyModern(boolean light);
        void applyLegacy(boolean light);
    }

    private WindowInsetsHelper() {}

    static Edges activityInsets(WindowInsets insets) {
        if (insets == null) return Edges.ZERO;
        return resolveActivityInsets(Build.VERSION.SDK_INT, new ActivityInsetReader() {
            @Override public Edges modern(int insetMask) {
                return Api30.activityInsets(insets, insetMask);
            }

            @Override public Edges legacy() {
                return legacySystemWindowInsets(insets);
            }
        });
    }

    static Edges resolveActivityInsets(int sdkInt, ActivityInsetReader reader) {
        if (reader == null) return Edges.ZERO;
        Edges edges = sdkInt >= API_WINDOW_INSETS_TYPE
                ? reader.modern(ACTIVITY_MODERN_INSET_MASK)
                : reader.legacy();
        return edges == null ? Edges.ZERO : edges;
    }

    static Edges keyboardInsets(WindowInsets insets) {
        if (insets == null) return Edges.ZERO;
        return resolveKeyboardInsets(Build.VERSION.SDK_INT, new KeyboardInsetReader() {
            @Override public Edges modern(int insetMask) {
                return Api30.keyboardInsets(insets, insetMask);
            }

            @Override public Edges legacySystemWindow() {
                return legacySystemWindowInsets(insets);
            }

            @Override public Edges displayCutout() {
                return Api28.displayCutoutSideInsets(insets);
            }
        });
    }

    static Edges resolveKeyboardInsets(int sdkInt, KeyboardInsetReader reader) {
        if (reader == null) return Edges.ZERO;
        if (sdkInt >= API_WINDOW_INSETS_TYPE) {
            Edges edges = reader.modern(KEYBOARD_MODERN_INSET_MASK);
            return edges == null ? Edges.ZERO : new Edges(edges.left(), 0, edges.right(), edges.bottom());
        }
        Edges legacy = reader.legacySystemWindow();
        int left = legacy == null ? 0 : legacy.left();
        int right = legacy == null ? 0 : legacy.right();
        int bottom = legacy == null ? 0 : legacy.bottom();
        if (sdkInt >= API_DISPLAY_CUTOUT) {
            Edges cutout = reader.displayCutout();
            if (cutout != null) {
                left = Math.max(left, cutout.left());
                right = Math.max(right, cutout.right());
            }
        }
        return new Edges(left, 0, right, bottom);
    }

    static void applyNavigationBarAppearance(View root, Window window, boolean light) {
        if (root == null) return;
        boolean applied = applyNavigationBarAppearance(Build.VERSION.SDK_INT, new NavigationBarAppearanceTarget() {
            @Override public boolean applyModern(boolean isLight) {
                return Api30.applyNavigationBarAppearance(root, window, isLight);
            }

            @Override public void applyLegacy(boolean isLight) {
                applyLegacyNavigationBarAppearance(root, isLight);
            }
        }, light);
        if (!applied && Build.VERSION.SDK_INT >= API_WINDOW_INSETS_TYPE) {
            root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {
                    v.removeOnAttachStateChangeListener(this);
                    Api30.applyNavigationBarAppearance(v, window, light);
                }

                @Override public void onViewDetachedFromWindow(View v) {}
            });
        }
    }

    static boolean applyNavigationBarAppearance(int sdkInt, NavigationBarAppearanceTarget target, boolean light) {
        if (target == null) return false;
        if (sdkInt >= API_WINDOW_INSETS_TYPE) {
            return target.applyModern(light);
        }
        target.applyLegacy(light);
        return true;
    }

    static boolean shouldApplyLegacySystemBarColors(int sdkInt) {
        return sdkInt < API_EDGE_TO_EDGE_BARS;
    }

    static void applyLegacySystemBarColors(Window window, int color) {
        if (window == null || !shouldApplyLegacySystemBarColors(Build.VERSION.SDK_INT)) return;
        setLegacySystemBarColors(window, color);
    }

    @SuppressWarnings("deprecation")
    private static Edges legacySystemWindowInsets(WindowInsets insets) {
        return new Edges(
                insets.getSystemWindowInsetLeft(),
                insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(),
                insets.getSystemWindowInsetBottom());
    }

    @SuppressWarnings("deprecation")
    private static void applyLegacyNavigationBarAppearance(View root, boolean light) {
        int flags = root.getSystemUiVisibility();
        if (light) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        root.setSystemUiVisibility(flags);
    }

    @SuppressWarnings("deprecation")
    private static void setLegacySystemBarColors(Window window, int color) {
        window.setStatusBarColor(color);
        window.setNavigationBarColor(color);
    }

    @TargetApi(Build.VERSION_CODES.P)
    private static final class Api28 {
        private static Edges displayCutoutSideInsets(WindowInsets insets) {
            DisplayCutout cutout = insets.getDisplayCutout();
            if (cutout == null) return null;
            return new Edges(cutout.getSafeInsetLeft(), 0, cutout.getSafeInsetRight(), 0);
        }
    }

    @TargetApi(Build.VERSION_CODES.R)
    private static final class Api30 {
        private static int toPlatformTypeMask(int insetMask) {
            int types = 0;
            if ((insetMask & INSET_SYSTEM_BARS) != 0) types |= WindowInsets.Type.systemBars();
            if ((insetMask & INSET_DISPLAY_CUTOUT) != 0) types |= WindowInsets.Type.displayCutout();
            if ((insetMask & INSET_IME) != 0) types |= WindowInsets.Type.ime();
            return types;
        }

        private static Edges activityInsets(WindowInsets insets, int insetMask) {
            Insets edges = insets.getInsets(toPlatformTypeMask(insetMask));
            return new Edges(edges.left, edges.top, edges.right, edges.bottom);
        }

        private static Edges keyboardInsets(WindowInsets insets, int insetMask) {
            // Android can draw the IME switcher in a caption bar above the gesture area.
            Insets edges = insets.getInsets(toPlatformTypeMask(insetMask));
            return new Edges(edges.left, 0, edges.right, edges.bottom);
        }

        private static boolean applyNavigationBarAppearance(View root, Window window, boolean light) {
            WindowInsetsController controller = root.getWindowInsetsController();
            if (controller == null && window != null) {
                controller = window.getInsetsController();
            }
            if (controller == null) return false;
            controller.setSystemBarsAppearance(
                    light ? WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS : 0,
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            return true;
        }
    }
}
