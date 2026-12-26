package dev.tanner.jizhu;

final class ImeLayout {
    static final int MIN_TOUCH_TARGET_DP = 48;
    static final int CANDIDATE_ACTION_WIDTH_DP = 42;
    static final int APOSTROPHE_KEY_WIDTH_DP = 56;
    static final int PORTRAIT_PREEDIT_BAR_HEIGHT_DP = 24;
    static final int PORTRAIT_CANDIDATE_BAR_HEIGHT_DP = MIN_TOUCH_TARGET_DP;
    static final int LANDSCAPE_PREEDIT_BAR_HEIGHT_DP = 20;
    static final int LANDSCAPE_CANDIDATE_BAR_HEIGHT_DP = 40;
    static final int PORTRAIT_KEY_HEIGHT_DP = 48;
    static final int LANDSCAPE_MIN_KEY_HEIGHT_DP = 34;
    static final int LANDSCAPE_DEFAULT_KEY_HEIGHT_DP = 36;
    private static final int KEYBOARD_VERTICAL_MARGIN_DP = 5 + 4 * 6;
    static final float LANDSCAPE_MAX_KEYBOARD_RATIO = 0.65f;
    static final int ROOT_HORIZONTAL_PADDING_DP = 4;
    static final int KEY_HORIZONTAL_MARGIN_DP = 2;
    static final int ROW1_HORIZONTAL_PADDING_DP = 16;
    static final float LETTER_KEY_WEIGHT = 1.0f;
    static final int ROW2_LETTER_COUNT = 7;
    static final float SHIFT_KEY_WEIGHT = 1.5f;
    static final float BACKSPACE_KEY_WEIGHT = 1.5f;
    static final float SYMBOLS_KEY_WEIGHT = 1.15f;
    static final float LANG_KEY_WEIGHT = 1.30f;
    static final float COMMA_KEY_WEIGHT = 1.0f;
    static final float SPACE_KEY_WEIGHT = 3.0f;
    static final float PERIOD_KEY_WEIGHT = 1.0f;
    static final float ENTER_KEY_WEIGHT = 1.40f;
    static final int NUMERIC_ROWS = 4;
    static final int NUMERIC_PIN_COLUMNS = 3;
    static final int NUMERIC_STANDARD_COLUMNS = 4;
    static final int NUMERIC_EXTENDED_COLUMNS = 5;
    static final float NUMERIC_EQUAL_KEY_WEIGHT = 1.0f;
    static final float NUMERIC_AUX_KEY_WEIGHT = 0.85f;
    static final float NUMERIC_DIGIT_KEY_WEIGHT = 1.0f;
    static final float NUMERIC_ACTION_KEY_WEIGHT = 1.15f;
    static final float MIN_IME_FONT_SCALE = 0.85f;
    static final float MAX_IME_FONT_SCALE = 1.20f;
    static final float MAX_TEXT_TO_CONTAINER_RATIO = 0.65f;
    static final int MIN_AUTOSIZE_TEXT_SIZE_DP = 10;

    private ImeLayout() {}

    static float boundedTextSizeDp(float nominalSp, float fontScale, int containerHeightDp) {
        if (!Float.isFinite(nominalSp) || nominalSp <= 0f) return 0f;
        float safeScale = (!Float.isFinite(fontScale) || fontScale <= 0f) ? 1.0f : fontScale;
        float clampedScale = Math.max(MIN_IME_FONT_SCALE, Math.min(MAX_IME_FONT_SCALE, safeScale));
        float scaled = nominalSp * clampedScale;
        if (containerHeightDp > 0) {
            scaled = Math.min(scaled, containerHeightDp * MAX_TEXT_TO_CONTAINER_RATIO);
        }
        return scaled;
    }

    static int autoSizeMaxTextSizeDp(float nominalSp, float fontScale, int containerHeightDp) {
        return Math.max(1, (int) Math.floor(boundedTextSizeDp(nominalSp, fontScale, containerHeightDp)));
    }

    static int autoSizeMinTextSizeDp(int maxTextSizeDp) {
        if (maxTextSizeDp <= 1) return 1;
        return Math.max(1, Math.min(MIN_AUTOSIZE_TEXT_SIZE_DP, maxTextSizeDp - 1));
    }
    static float row2TotalWeight() {
        return SHIFT_KEY_WEIGHT + ROW2_LETTER_COUNT * LETTER_KEY_WEIGHT + BACKSPACE_KEY_WEIGHT;
    }

    static float controlRowTotalWeight(boolean direct) {
        return 2 * SYMBOLS_KEY_WEIGHT
                + COMMA_KEY_WEIGHT
                + SPACE_KEY_WEIGHT
                + PERIOD_KEY_WEIGHT
                + (direct ? 0f : LANG_KEY_WEIGHT)
                + ENTER_KEY_WEIGHT;
    }

    static float keyWidthDp(int screenWidthDp, int rowHorizontalPaddingDp, int keyCount,
                            float keyWeight, float totalWeight) {
        float rowInnerWidth = screenWidthDp - 2f * ROOT_HORIZONTAL_PADDING_DP - 2f * rowHorizontalPaddingDp;
        float distributable = rowInnerWidth - keyCount * 2f * KEY_HORIZONTAL_MARGIN_DP;
        return distributable * (keyWeight / totalWeight);
    }

    static float row2LetterWidthDp(int screenWidthDp) {
        return keyWidthDp(screenWidthDp, 0, ROW2_LETTER_COUNT + 2, LETTER_KEY_WEIGHT, row2TotalWeight());
    }

    static float row2FirstLetterLeftDp(int screenWidthDp) {
        float shiftWidth = keyWidthDp(screenWidthDp, 0, ROW2_LETTER_COUNT + 2, SHIFT_KEY_WEIGHT, row2TotalWeight());
        return ROOT_HORIZONTAL_PADDING_DP + 2f * KEY_HORIZONTAL_MARGIN_DP + shiftWidth + KEY_HORIZONTAL_MARGIN_DP;
    }

    static float controlKeyWidthDp(int screenWidthDp, boolean direct, float keyWeight) {
        int keyCount = direct ? 6 : 7;
        return keyWidthDp(screenWidthDp, 0, keyCount, keyWeight, controlRowTotalWeight(direct));
    }

    static int numericColumnCount(InputPolicy.NumericVariant variant) {
        if (variant == null || variant == InputPolicy.NumericVariant.NONE) return 0;
        return switch (variant) {
            case PIN -> NUMERIC_PIN_COLUMNS;
            case PHONE, DATETIME -> NUMERIC_EXTENDED_COLUMNS;
            default -> NUMERIC_STANDARD_COLUMNS;
        };
    }

    static float numericRowTotalWeight(InputPolicy.NumericVariant variant) {
        int cols = numericColumnCount(variant);
        if (cols == NUMERIC_EXTENDED_COLUMNS) {
            return NUMERIC_AUX_KEY_WEIGHT + 3 * NUMERIC_DIGIT_KEY_WEIGHT + NUMERIC_ACTION_KEY_WEIGHT;
        }
        return cols * NUMERIC_EQUAL_KEY_WEIGHT;
    }

    static float numericKeyWidthDp(int screenWidthDp, InputPolicy.NumericVariant variant, float keyWeight) {
        int cols = numericColumnCount(variant);
        float totalWeight = numericRowTotalWeight(variant);
        if (cols <= 0 || totalWeight <= 0f) return 0f;
        return keyWidthDp(screenWidthDp, 0, cols, keyWeight, totalWeight);
    }

    static float numericMinKeyWidthDp(int screenWidthDp, InputPolicy.NumericVariant variant) {
        int cols = numericColumnCount(variant);
        if (cols <= 0) return 0f;
        float minWeight = cols == NUMERIC_EXTENDED_COLUMNS ? NUMERIC_AUX_KEY_WEIGHT : NUMERIC_EQUAL_KEY_WEIGHT;
        return numericKeyWidthDp(screenWidthDp, variant, minWeight);
    }

    static int numericTotalKeyboardHeightDp(boolean landscape, int screenHeightDp) {
        return toolbarHeightDp(landscape) + KEYBOARD_VERTICAL_MARGIN_DP
                + NUMERIC_ROWS * keyHeightDp(landscape, screenHeightDp);
    }

    static String hints(boolean chinese) {
        return chinese ? "1234567890~!@/%'\"*?()-_:," + "\u0060" : "1234567890~!@#%'&*?()-_:,/";
    }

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
