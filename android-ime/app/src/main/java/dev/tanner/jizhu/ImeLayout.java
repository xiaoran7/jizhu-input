package dev.tanner.jizhu;

final class ImeLayout {
    static final int MIN_TOUCH_TARGET_DP = 48;
    static final int CANDIDATE_ACTION_WIDTH_DP = 42;
    static final int PORTRAIT_PREEDIT_BAR_HEIGHT_DP = 24;
    static final int PORTRAIT_CANDIDATE_BAR_HEIGHT_DP = MIN_TOUCH_TARGET_DP;
    static final int LANDSCAPE_PREEDIT_BAR_HEIGHT_DP = 20;
    static final int LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP = 40;
    static final int PORTRAIT_KEY_HEIGHT_DP = 48;
    static final int LANDSCAPE_MIN_KEY_HEIGHT_DP = 34;
    static final int LANDSCAPE_DEFAULT_KEY_HEIGHT_DP = 36;
    private static final int KEYBOARD_VERTICAL_MARGIN_DP = 5 + 4 * 6;
    static final float LANDSCAPE_MAX_KEYBOARD_RATIO = 0.65f;

    private ImeLayout() {}

    static int preeditBarHeightDp(boolean landscape) {
        return landscape ? LANDSCAPE_PREEDIT_BAR_HEIGHT_DP : PORTRAIT_PREEDIT_BAR_HEIGHT_DP;
    }

    static int candidateBarHeightDp(boolean landscape) {
        return landscape ? LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP : PORTRAIT_CANDIDATE_BAR_HEIGHT_DP;
    }

    static int toolbarHeightDp(boolean landscape) {
        return preeditBarHeightDp(landscape) + candidateBarHeightDp(landscape);
    }

    static int keyHeightDp(boolean landscape, int screenHeightDp) {
        if (!landscape) return PORTRAIT_KEY_HEIGHT_DP;
        if (screenHeightDp <= 0) return LANDSCAPE_DEFAULT_KEY_HEIGHT_DP;
        int chrome = toolbarHeightDp(true) + KEYBOARD_VERTICAL_MARGIN_DP;
        int available = (int) (screenHeightDp * LANDSCAPE_MAX_KEYBOARD_RATIO) - chrome;
        int height = available / 4;
        return Math.max(LANDSCAPE_MIN_KEY_HEIGHT_DP, Math.min(PORTRAIT_KEY_HEIGHT_DP, height));
    }

    static int totalKeyboardHeightDp(boolean landscape, int screenHeightDp) {
        return toolbarHeightDp(landscape) + KEYBOARD_VERTICAL_MARGIN_DP + 4 * keyHeightDp(landscape, screenHeightDp);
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
            int steps = 0;
            float travel = x - origin;
            if (!sliding && Math.abs(travel) > slop) {
                sliding = true;
                int direction = travel > 0 ? 1 : -1;
                origin += direction * slop;
                int extra = (int) ((x - origin) / step);
                if (extra != 0) origin += extra * step;
                steps = direction + extra;
            } else if (sliding) {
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
