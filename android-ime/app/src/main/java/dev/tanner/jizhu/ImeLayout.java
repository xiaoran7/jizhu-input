package dev.tanner.jizhu;

final class ImeLayout {
    static final int MIN_TOUCH_TARGET_DP = 48;
    static final int PREEDIT_BAR_HEIGHT_DP = 24;
    static final int TOOLBAR_HEIGHT_DP = PREEDIT_BAR_HEIGHT_DP + MIN_TOUCH_TARGET_DP;
    static final int PORTRAIT_KEY_HEIGHT_DP = 48;
    static final int LANDSCAPE_MIN_KEY_HEIGHT_DP = 38;
    static final int LANDSCAPE_DEFAULT_KEY_HEIGHT_DP = 40;
    private static final int KEYBOARD_CHROME_DP = TOOLBAR_HEIGHT_DP + 5 + 4 * 6;
    private static final float LANDSCAPE_MAX_KEYBOARD_RATIO = 0.65f;

    private ImeLayout() {}

    static int keyHeightDp(boolean landscape, int screenHeightDp) {
        if (!landscape) return PORTRAIT_KEY_HEIGHT_DP;
        if (screenHeightDp <= 0) return LANDSCAPE_DEFAULT_KEY_HEIGHT_DP;
        int available = (int) (screenHeightDp * LANDSCAPE_MAX_KEYBOARD_RATIO) - KEYBOARD_CHROME_DP;
        int height = available / 4;
        return Math.max(LANDSCAPE_MIN_KEY_HEIGHT_DP, Math.min(PORTRAIT_KEY_HEIGHT_DP, height));
    }

    static int caretScrollX(int currentScrollX, int viewportWidth, int contentWidth, float caretX, int margin) {
        if (viewportWidth <= 0 || contentWidth <= viewportWidth) return 0;
        int maxScroll = contentWidth - viewportWidth;
        int scroll = Math.max(0, Math.min(maxScroll, currentScrollX));
        int safeMargin = Math.max(0, Math.min(margin, viewportWidth / 4));
        int caret = Math.round(caretX);
        if (caret < scroll + safeMargin) {
            scroll = caret - safeMargin;
        } else if (caret > scroll + viewportWidth - safeMargin) {
            scroll = caret - viewportWidth + safeMargin;
        }
        return Math.max(0, Math.min(maxScroll, scroll));
    }

    record SpacebarUpdate(int steps, boolean click) {}

    static final class SpacebarGesture {
        private float origin;
        private boolean sliding;

        void onDown(float x) {
            origin = x;
            sliding = false;
        }

        boolean isSliding() {
            return sliding;
        }

        SpacebarUpdate onMoveOrUp(float x, float y, int keyHeight, int touchSlop, int stepDistance, boolean isUp) {
            int slop = Math.max(0, touchSlop);
            int step = Math.max(1, stepDistance);
            float travel = x - origin;
            if (!sliding && Math.abs(travel) > slop) {
                sliding = true;
                origin += Math.signum(travel) * slop;
            }
            int steps = 0;
            if (sliding) {
                steps = (int) ((x - origin) / step);
                if (steps != 0) origin += steps * step;
            }
            boolean click = isUp && !sliding && y >= -slop && y < keyHeight + slop;
            if (isUp) sliding = false;
            return new SpacebarUpdate(steps, click);
        }

        void onCancel() {
            sliding = false;
        }
    }
}
