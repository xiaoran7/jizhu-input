package dev.tanner.jizhu;

import java.util.function.BooleanSupplier;

final class KeyTouch {
    static final long BACKSPACE_INITIAL_DELAY_MS = 300L;
    static final long BACKSPACE_REPEAT_INTERVAL_MS = 65L;
    static final int BACKSPACE_DRIFT_SLOP_DP = 24;

    private static final int TYPE_MASK_CLASS = 0x0000000f;
    private static final int TYPE_MASK_VARIATION = 0x00000ff0;
    private static final int TYPE_CLASS_TEXT = 0x00000001;
    private static final int TYPE_CLASS_NUMBER = 0x00000002;
    private static final int TYPE_TEXT_VARIATION_PASSWORD = 0x00000080;
    private static final int TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090;
    private static final int TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000e0;
    private static final int TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010;

    private KeyTouch() {}

    static boolean isPasswordInputType(int inputType) {
        int kind = inputType & TYPE_MASK_CLASS;
        int variation = inputType & TYPE_MASK_VARIATION;
        if (kind == TYPE_CLASS_TEXT) {
            return variation == TYPE_TEXT_VARIATION_PASSWORD
                    || variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    || variation == TYPE_TEXT_VARIATION_WEB_PASSWORD;
        }
        if (kind == TYPE_CLASS_NUMBER) {
            return variation == TYPE_NUMBER_VARIATION_PASSWORD;
        }
        return false;
    }

    static boolean isWithinDrift(float x, float y, int width, int height, int driftSlop) {
        int slop = Math.max(0, driftSlop);
        return x >= -slop && x < width + slop && y >= -slop && y < height + slop;
    }

    record PreviewPosition(int x, int y) {}

    static PreviewPosition previewPosition(int keyX, int keyY, int keyWidth, int keyHeight,
                                           int popupWidth, int popupHeight, int gap, int windowWidth) {
        int x = keyX + (keyWidth - popupWidth) / 2;
        if (windowWidth > 0) {
            int maxX = Math.max(0, windowWidth - popupWidth);
            x = Math.max(0, Math.min(maxX, x));
        }
        int y = keyY - popupHeight - Math.max(0, gap);
        return new PreviewPosition(x, y);
    }

    static final class TouchDownGate {
        private boolean active;

        boolean onDown() {
            if (active) return false;
            active = true;
            return true;
        }

        boolean onUp() {
            if (!active) return false;
            active = false;
            return true;
        }

        boolean onCancel() {
            if (!active) return false;
            active = false;
            return true;
        }

        boolean shouldRunClick() {
            return !active;
        }

        boolean isActive() {
            return active;
        }

        void reset() {
            active = false;
        }
    }

    record RepeatAction(boolean fire, long nextDelayMs, boolean pressed, boolean cancelScheduled) {
        static final RepeatAction NONE_PRESSED = new RepeatAction(false, -1L, true, false);
        static final RepeatAction NONE_RELEASED = new RepeatAction(false, -1L, false, false);
        static final RepeatAction CANCELLED = new RepeatAction(false, -1L, false, true);
    }

    static final class RepeatKeyState {
        private boolean active;
        private boolean repeating;
        private int generation;

        RepeatAction onDown() {
            if (active) return RepeatAction.NONE_PRESSED;
            active = true;
            repeating = true;
            generation++;
            return new RepeatAction(true, BACKSPACE_INITIAL_DELAY_MS, true, false);
        }

        RepeatAction onMove(float x, float y, int width, int height, int driftSlop) {
            if (!active || !repeating) return RepeatAction.NONE_RELEASED;
            if (isWithinDrift(x, y, width, height, driftSlop)) {
                return RepeatAction.NONE_PRESSED;
            }
            repeating = false;
            generation++;
            return RepeatAction.CANCELLED;
        }

        RepeatAction onRepeatTick(int expectedGeneration) {
            if (!active || !repeating || expectedGeneration != generation) {
                return RepeatAction.NONE_RELEASED;
            }
            return new RepeatAction(true, BACKSPACE_REPEAT_INTERVAL_MS, true, false);
        }

        boolean onUp() {
            if (!active) return false;
            active = false;
            repeating = false;
            generation++;
            return true;
        }

        boolean onCancel() {
            if (!active && !repeating) return false;
            active = false;
            repeating = false;
            generation++;
            return true;
        }

        int generation() {
            return generation;
        }

        boolean isActive() {
            return active;
        }

        boolean isRepeating() {
            return repeating;
        }

        boolean shouldRunClick() {
            return !active;
        }
    }

    static final class ShiftKeyState {
        private boolean active;
        private boolean longPressPending;
        private int generation;

        boolean onDown() {
            if (active) return false;
            active = true;
            longPressPending = true;
            generation++;
            return true;
        }

        boolean onMove(float x, float y, int width, int height, int driftSlop) {
            if (!active || !longPressPending) return false;
            if (isWithinDrift(x, y, width, height, driftSlop)) return false;
            longPressPending = false;
            generation++;
            return true;
        }

        boolean onOtherKeyDown() {
            if (!active || !longPressPending) return false;
            longPressPending = false;
            generation++;
            return true;
        }

        boolean onLongPressTimeout(int expectedGeneration) {
            if (!active || !longPressPending || expectedGeneration != generation) return false;
            longPressPending = false;
            return true;
        }

        boolean onUp() {
            if (!active) return false;
            active = false;
            longPressPending = false;
            generation++;
            return true;
        }

        boolean onCancel() {
            if (!active && !longPressPending) return false;
            active = false;
            longPressPending = false;
            generation++;
            return true;
        }

        int generation() {
            return generation;
        }

        boolean isActive() {
            return active;
        }

        boolean isLongPressPending() {
            return longPressPending;
        }

        boolean shouldRunClick() {
            return !active;
        }
    }

    static final class HintedKeyState {
        private boolean active;
        private boolean pending;
        private int generation;

        boolean onDown() {
            if (active) return false;
            active = true;
            pending = true;
            generation++;
            return true;
        }

        boolean onMove(float x, float y, int width, int height, int driftSlop) {
            if (!active || !pending) return false;
            if (isWithinDrift(x, y, width, height, driftSlop)) return false;
            pending = false;
            generation++;
            return true;
        }

        boolean onLongPressTimeout(int expectedGeneration) {
            if (!active || !pending || expectedGeneration != generation) return false;
            pending = false;
            generation++;
            return true;
        }

        boolean onSettle() {
            if (!active || !pending) return false;
            pending = false;
            generation++;
            return true;
        }

        boolean onUp() {
            if (!active) return false;
            boolean fireTap = pending;
            active = false;
            pending = false;
            generation++;
            return fireTap;
        }

        boolean onCancel() {
            if (!active && !pending) return false;
            active = false;
            pending = false;
            generation++;
            return true;
        }

        int generation() {
            return generation;
        }

        boolean isActive() {
            return active;
        }

        boolean isPending() {
            return pending;
        }

        boolean shouldRunClick() {
            return !active;
        }
    }

    enum SpaceDownAction { NONE, DISPATCH_NOW, START_SLIDE }

    static final class SpaceKeyState {
        private enum Mode { IDLE, IMMEDIATE, SLIDING, SETTLED }
        private Mode mode = Mode.IDLE;

        SpaceDownAction onDown(boolean canSlide) {
            if (mode != Mode.IDLE) return SpaceDownAction.NONE;
            if (!canSlide) {
                mode = Mode.IMMEDIATE;
                return SpaceDownAction.DISPATCH_NOW;
            }
            mode = Mode.SLIDING;
            return SpaceDownAction.START_SLIDE;
        }

        SpaceDownAction onDown(Runnable settleBeforeDown, BooleanSupplier canSlide) {
            if (mode != Mode.IDLE) return SpaceDownAction.NONE;
            if (settleBeforeDown != null) settleBeforeDown.run();
            return onDown(canSlide.getAsBoolean());
        }

        boolean isSlideActive() {
            return mode == Mode.SLIDING;
        }

        boolean isActive() {
            return mode != Mode.IDLE;
        }

        boolean settleOnOtherKeyDown(boolean hasSlid) {
            if (mode != Mode.SLIDING || hasSlid) return false;
            mode = Mode.SETTLED;
            return true;
        }

        boolean onUp() {
            if (mode == Mode.IDLE) return false;
            mode = Mode.IDLE;
            return true;
        }

        boolean onCancel() {
            if (mode == Mode.IDLE) return false;
            mode = Mode.IDLE;
            return true;
        }

        boolean shouldRunClick() {
            return mode == Mode.IDLE;
        }
    }
}
