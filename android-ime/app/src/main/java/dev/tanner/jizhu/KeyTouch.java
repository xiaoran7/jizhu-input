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

    private static abstract class HoldKeyState {
        private boolean active;
        private boolean armed;
        private int generation;

        final boolean startHold() {
            if (active) return false;
            active = true;
            armed = true;
            generation++;
            return true;
        }

        final boolean isArmed() {
            return armed;
        }

        final boolean isArmedActive() {
            return active && armed;
        }

        final boolean disarm() {
            if (!active || !armed) return false;
            armed = false;
            generation++;
            return true;
        }

        final boolean disarmOnDrift(float x, float y, int width, int height, int driftSlop) {
            if (!active || !armed) return false;
            if (isWithinDrift(x, y, width, height, driftSlop)) return false;
            armed = false;
            generation++;
            return true;
        }

        final boolean matchesArmedGeneration(int expectedGeneration) {
            return active && armed && expectedGeneration == generation;
        }

        final boolean disarmOnTimeout(int expectedGeneration, boolean incrementGeneration) {
            if (!matchesArmedGeneration(expectedGeneration)) return false;
            armed = false;
            if (incrementGeneration) generation++;
            return true;
        }

        boolean onUp() {
            if (!active) return false;
            active = false;
            armed = false;
            generation++;
            return true;
        }

        boolean onCancel() {
            if (!active && !armed) return false;
            active = false;
            armed = false;
            generation++;
            return true;
        }

        int generation() {
            return generation;
        }

        boolean isActive() {
            return active;
        }

        boolean shouldRunClick() {
            return !active;
        }
    }

    static final class RepeatKeyState extends HoldKeyState {
        RepeatAction onDown() {
            if (!startHold()) return RepeatAction.NONE_PRESSED;
            return new RepeatAction(true, BACKSPACE_INITIAL_DELAY_MS, true, false);
        }

        RepeatAction onMove(float x, float y, int width, int height, int driftSlop) {
            if (!isArmedActive()) return RepeatAction.NONE_RELEASED;
            if (disarmOnDrift(x, y, width, height, driftSlop)) {
                return RepeatAction.CANCELLED;
            }
            return RepeatAction.NONE_PRESSED;
        }

        RepeatAction onRepeatTick(int expectedGeneration) {
            if (!matchesArmedGeneration(expectedGeneration)) {
                return RepeatAction.NONE_RELEASED;
            }
            return new RepeatAction(true, BACKSPACE_REPEAT_INTERVAL_MS, true, false);
        }

        boolean isRepeating() {
            return isArmed();
        }
    }

    static final class ShiftKeyState extends HoldKeyState {
        boolean onDown() {
            return startHold();
        }

        boolean onMove(float x, float y, int width, int height, int driftSlop) {
            return disarmOnDrift(x, y, width, height, driftSlop);
        }

        boolean onOtherKeyDown() {
            return disarm();
        }

        boolean onLongPressTimeout(int expectedGeneration) {
            return disarmOnTimeout(expectedGeneration, false);
        }

        boolean isLongPressPending() {
            return isArmed();
        }
    }

    static final class HintedKeyState extends HoldKeyState {
        boolean onDown() {
            return startHold();
        }

        boolean onMove(float x, float y, int width, int height, int driftSlop) {
            return disarmOnDrift(x, y, width, height, driftSlop);
        }

        boolean onLongPressTimeout(int expectedGeneration) {
            return disarmOnTimeout(expectedGeneration, true);
        }

        boolean onSettle() {
            return disarm();
        }

        @Override boolean onUp() {
            boolean fireTap = isArmed();
            if (!super.onUp()) return false;
            return fireTap;
        }

        boolean isPending() {
            return isArmed();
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
