package dev.tanner.jizhu;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class KeyTouchTest {
    @Test public void touchDownRolloverPreservesPressOrder() {
        var keyA = new KeyTouch.TouchDownGate();
        var keyB = new KeyTouch.TouchDownGate();
        List<String> dispatched = new ArrayList<>();

        // Thumb 1 presses A, thumb 2 presses B before A lifts, thumb 2 lifts B first.
        if (keyA.onDown()) dispatched.add("a");
        if (keyB.onDown()) dispatched.add("b");

        assertTrue(keyA.isActive());
        assertTrue(keyB.isActive());

        // Lifting B first must not re-dispatch.
        assertTrue(keyB.onUp());
        assertFalse(keyB.isActive());

        // Lifting A second must not re-dispatch.
        assertTrue(keyA.onUp());
        assertFalse(keyA.isActive());

        assertEquals(List.of("a", "b"), dispatched);
    }

    @Test public void touchDownGateIgnoresDuplicateDownAndAllowsTalkBackClick() {
        var gate = new KeyTouch.TouchDownGate();

        // Direct TalkBack performClick() without touch events is allowed.
        assertTrue(gate.shouldRunClick());

        // Touch down dispatches once; second down while active is ignored.
        assertTrue(gate.onDown());
        assertFalse(gate.onDown());
        assertFalse(gate.shouldRunClick());

        // Touch up ends active state; subsequent TalkBack performClick() works normally.
        assertTrue(gate.onUp());
        assertTrue(gate.shouldRunClick());

        // Cancel and reset also clear active state cleanly for future taps and TalkBack clicks.
        assertTrue(gate.onDown());
        assertTrue(gate.onCancel());
        assertFalse(gate.isActive());
        assertTrue(gate.shouldRunClick());

        assertTrue(gate.onDown());
        gate.reset();
        assertFalse(gate.isActive());
        assertTrue(gate.shouldRunClick());
    }

    @Test public void repeatKeyDeletesImmediatelyAndRepeatsAtConfiguredIntervals() {
        var state = new KeyTouch.RepeatKeyState();

        var down = state.onDown();
        assertTrue(down.fire());
        assertEquals(KeyTouch.BACKSPACE_INITIAL_DELAY_MS, down.nextDelayMs());
        assertTrue(down.pressed());
        assertFalse(down.cancelScheduled());
        assertTrue(state.isActive());
        assertTrue(state.isRepeating());

        int gen = state.generation();
        var firstTick = state.onRepeatTick(gen);
        assertTrue(firstTick.fire());
        assertEquals(KeyTouch.BACKSPACE_REPEAT_INTERVAL_MS, firstTick.nextDelayMs());
        assertTrue(firstTick.pressed());

        var secondTick = state.onRepeatTick(gen);
        assertTrue(secondTick.fire());
        assertEquals(KeyTouch.BACKSPACE_REPEAT_INTERVAL_MS, secondTick.nextDelayMs());

        // Release stops repeat and invalidates stale ticks.
        assertTrue(state.onUp());
        assertFalse(state.isActive());
        assertFalse(state.isRepeating());
        assertFalse(state.onRepeatTick(gen).fire());
    }

    @Test public void repeatKeyToleratesMinorDriftAndCancelsOnFarDrift() {
        var state = new KeyTouch.RepeatKeyState();
        int width = 120;
        int height = 100;
        int slop = 48;

        assertTrue(state.onDown().fire());
        int gen = state.generation();

        // Minor drift past each edge within slop continues repeating.
        var slightLeft = state.onMove(-slop, 50f, width, height, slop);
        assertFalse(slightLeft.cancelScheduled());
        assertTrue(slightLeft.pressed());
        assertTrue(state.isRepeating());
        assertTrue(state.onRepeatTick(gen).fire());

        var slightBottom = state.onMove(60f, height + slop - 1f, width, height, slop);
        assertFalse(slightBottom.cancelScheduled());
        assertTrue(slightBottom.pressed());
        assertTrue(state.isRepeating());

        // Drift beyond slop cancels scheduled repeat and releases pressed state.
        var farDrift = state.onMove(-slop - 1f, 50f, width, height, slop);
        assertTrue(farDrift.cancelScheduled());
        assertFalse(farDrift.pressed());
        assertFalse(state.isRepeating());
        assertTrue(state.isActive());

        // Stale tick and moving back inside bounds do not restart repeat for the same gesture.
        assertFalse(state.onRepeatTick(gen).fire());
        var backInside = state.onMove(60f, 50f, width, height, slop);
        assertFalse(backInside.pressed());
        assertFalse(state.isRepeating());

        // Lifting after drift ends active state and re-enables TalkBack clicks without extra delete.
        assertTrue(state.onUp());
        assertFalse(state.isActive());
        assertTrue(state.shouldRunClick());
    }

    @Test public void repeatKeyCancelAndTalkBackClickWorkCleanly() {
        var state = new KeyTouch.RepeatKeyState();
        assertTrue(state.shouldRunClick());

        assertTrue(state.onDown().fire());
        int gen = state.generation();
        assertFalse(state.shouldRunClick());

        assertTrue(state.onCancel());
        assertFalse(state.isActive());
        assertFalse(state.isRepeating());
        assertFalse(state.onRepeatTick(gen).fire());
        assertTrue(state.shouldRunClick());
    }

    @Test public void spaceKeyNonComposingDispatchesOnDownAndPreservesRolloverOrder() {
        var space = new KeyTouch.SpaceKeyState();
        var keyW = new KeyTouch.TouchDownGate();
        List<String> dispatched = new ArrayList<>();

        // Non-composing ("hello world"): thumb 1 presses Space, thumb 2 presses 'w' before Space lifts.
        assertEquals(KeyTouch.SpaceDownAction.DISPATCH_NOW, space.onDown(false));
        dispatched.add(" ");
        assertFalse(space.isSlideActive());
        assertTrue(space.isActive());
        assertFalse(space.shouldRunClick());

        // Rollover onto 'w' does not settle an already-dispatched immediate space.
        assertFalse(space.settleOnOtherKeyDown(false));
        if (keyW.onDown()) dispatched.add("w");

        // Lifting Space and 'w' must not double-fire.
        assertTrue(space.onUp());
        assertFalse(space.isActive());
        assertTrue(space.shouldRunClick());
        assertTrue(keyW.onUp());

        assertEquals(List.of(" ", "w"), dispatched);
    }

    @Test public void spaceKeyComposingSettlesOnRolloverAndPreservesSliding() {
        var space = new KeyTouch.SpaceKeyState();
        List<String> dispatched = new ArrayList<>();

        // Composing state: Space enters slide mode; thumb 2 presses 'w' before Space slides.
        assertEquals(KeyTouch.SpaceDownAction.START_SLIDE, space.onDown(true));
        assertTrue(space.isSlideActive());
        assertTrue(space.settleOnOtherKeyDown(false));
        dispatched.add(" ");
        assertFalse(space.isSlideActive());
        assertTrue(space.isActive());
        dispatched.add("w");

        // Subsequent settle or up must not fire space again.
        assertFalse(space.settleOnOtherKeyDown(false));
        assertTrue(space.onUp());
        assertFalse(space.isActive());
        assertEquals(List.of(" ", "w"), dispatched);

        // Once sliding has started, another key down does not commit a space click.
        assertEquals(KeyTouch.SpaceDownAction.START_SLIDE, space.onDown(true));
        assertFalse(space.settleOnOtherKeyDown(true));
        assertTrue(space.isSlideActive());
        assertTrue(space.onCancel());
        assertTrue(space.shouldRunClick());
    }

    @Test public void spaceKeyCommaRolloverSettlesBeforeSlideCheckAndSurvivesThumbDrift() {
        var space = new KeyTouch.SpaceKeyState();
        var gesture = new ImeLayout.SpacebarGesture();
        List<String> dispatched = new ArrayList<>();
        boolean[] composing = {true};
        boolean[] pendingComma = {true};

        // Comma is held during active composition; thumb 2 rolls onto Space.
        // Settling the comma commits and clears composition before evaluating canSlide.
        var down = space.onDown(() -> {
            if (pendingComma[0]) {
                pendingComma[0] = false;
                dispatched.add(",");
                composing[0] = false;
            }
        }, () -> composing[0]);

        assertEquals(KeyTouch.SpaceDownAction.DISPATCH_NOW, down);
        assertFalse(space.isSlideActive());
        assertTrue(space.isActive());
        dispatched.add(" ");

        // Thumb drifts horizontally past touchSlop before lifting: must not cancel or double-fire.
        int touchSlop = 24;
        int stepDistance = 36;
        int keyHeight = 100;
        if (space.isSlideActive()) {
            gesture.onMoveOrUp(100f + touchSlop + 12f, 50f, keyHeight, touchSlop, stepDistance, false);
        }
        boolean click = false;
        if (space.isSlideActive()) {
            click = gesture.onMoveOrUp(100f + touchSlop + 12f, 50f, keyHeight, touchSlop, stepDistance, true).click();
        }
        assertTrue(space.onUp());
        if (click) dispatched.add(" ");

        assertFalse(space.isActive());
        assertTrue(space.shouldRunClick());
        assertEquals(List.of(",", " "), dispatched);
    }

    @Test public void spaceKeyLetterRolloverFromIdleEnablesSlideAfterSettlement() {
        var space = new KeyTouch.SpaceKeyState();
        List<String> dispatched = new ArrayList<>();
        boolean[] composing = {false};
        boolean[] pendingLetter = {true};

        // Letter is held from idle; thumb 2 rolls onto Space.
        // Settling the letter activates composition before evaluating canSlide.
        var down = space.onDown(() -> {
            if (pendingLetter[0]) {
                pendingLetter[0] = false;
                dispatched.add("a");
                composing[0] = true;
            }
        }, () -> composing[0]);

        assertEquals(KeyTouch.SpaceDownAction.START_SLIDE, down);
        assertTrue(space.isSlideActive());
        assertTrue(space.isActive());
        assertEquals(List.of("a"), dispatched);
        assertTrue(space.onUp());
        assertFalse(space.isActive());
    }

    @Test public void spaceKeyDuplicateDownWhileActiveSkipsSettlementAndCanSlide() {
        var space = new KeyTouch.SpaceKeyState();
        int[] settleCalls = {0};
        int[] canSlideCalls = {0};

        // Active in SLIDING mode: duplicate ACTION_DOWN returns NONE without settling or checking canSlide.
        assertEquals(KeyTouch.SpaceDownAction.START_SLIDE, space.onDown(true));
        assertEquals(KeyTouch.SpaceDownAction.NONE, space.onDown(() -> settleCalls[0]++, () -> {
            canSlideCalls[0]++;
            return false;
        }));
        assertEquals(0, settleCalls[0]);
        assertEquals(0, canSlideCalls[0]);
        assertTrue(space.isSlideActive());
        assertTrue(space.onUp());

        // Active in IMMEDIATE mode: duplicate ACTION_DOWN also returns NONE without callbacks.
        assertEquals(KeyTouch.SpaceDownAction.DISPATCH_NOW, space.onDown(false));
        assertEquals(KeyTouch.SpaceDownAction.NONE, space.onDown(() -> settleCalls[0]++, () -> {
            canSlideCalls[0]++;
            return true;
        }));
        assertEquals(0, settleCalls[0]);
        assertEquals(0, canSlideCalls[0]);
        assertTrue(space.isActive());
        assertFalse(space.isSlideActive());
        assertTrue(space.onUp());
    }

    @Test public void shiftKeyDispatchesOnDownCancelsLongPressOnChordAndSupportsCapsLock() {
        var shift = new KeyTouch.ShiftKeyState();
        assertTrue(shift.shouldRunClick());

        // Hold Shift + press letter: toggles immediately on down, letter cancels pending Caps Lock.
        assertTrue(shift.onDown());
        int gen1 = shift.generation();
        assertTrue(shift.isActive());
        assertTrue(shift.isLongPressPending());
        assertFalse(shift.shouldRunClick());
        assertTrue(shift.onOtherKeyDown());
        assertFalse(shift.isLongPressPending());
        assertFalse(shift.onLongPressTimeout(gen1));
        assertTrue(shift.onUp());
        assertFalse(shift.isActive());
        assertTrue(shift.shouldRunClick());

        // Hold Shift alone until long-press timeout engages Caps Lock.
        assertTrue(shift.onDown());
        int gen2 = shift.generation();
        assertFalse(shift.onMove(10f, 10f, 100, 100, 24));
        assertTrue(shift.onLongPressTimeout(gen2));
        assertEquals(gen2, shift.generation());
        assertFalse(shift.onLongPressTimeout(gen2));
        assertTrue(shift.onUp());

        // Far drift cancels pending long-press timeout.
        assertTrue(shift.onDown());
        int gen3 = shift.generation();
        assertTrue(shift.onMove(-30f, 50f, 100, 100, 24));
        assertFalse(shift.onLongPressTimeout(gen3));
        assertTrue(shift.onCancel());
        assertTrue(shift.shouldRunClick());
    }

    @Test public void hintedKeyTapIgnoresDuplicateDownAndFiresOnceOnUp() {
        var state = new KeyTouch.HintedKeyState();
        assertTrue(state.shouldRunClick());
        assertFalse(state.isActive());
        assertFalse(state.isPending());

        assertTrue(state.onDown());
        assertFalse(state.onDown());
        assertTrue(state.isActive());
        assertTrue(state.isPending());
        assertFalse(state.shouldRunClick());

        assertTrue(state.onUp());
        assertFalse(state.isActive());
        assertFalse(state.isPending());
        assertTrue(state.shouldRunClick());
        assertFalse(state.onUp());
    }

    @Test public void hintedKeyToleratesMinorDriftAndCancelsOnFarDrift() {
        var state = new KeyTouch.HintedKeyState();
        int width = 100;
        int height = 100;
        int slop = 48;

        assertTrue(state.onDown());
        int gen = state.generation();

        // Minor drift within slop keeps tap and long-press pending.
        assertFalse(state.onMove(-slop, 50f, width, height, slop));
        assertFalse(state.onMove(50f, height + slop - 1f, width, height, slop));
        assertTrue(state.isPending());
        assertEquals(gen, state.generation());

        // Drift beyond slop cancels pending tap and long-press while staying active until up.
        assertTrue(state.onMove(-slop - 1f, 50f, width, height, slop));
        assertFalse(state.isPending());
        assertTrue(state.isActive());
        assertFalse(state.shouldRunClick());
        assertFalse(state.onLongPressTimeout(gen));

        // Moving back inside bounds during the same gesture must not re-arm tap or long-press.
        assertFalse(state.onMove(50f, 50f, width, height, slop));
        assertFalse(state.isPending());
        assertFalse(state.onSettle());

        // Lifting after drift does not fire tap and re-enables TalkBack clicks.
        assertFalse(state.onUp());
        assertFalse(state.isActive());
        assertTrue(state.shouldRunClick());
    }

    @Test public void hintedKeyLongPressEnforcesGenerationAndSuppressesUpTap() {
        var state = new KeyTouch.HintedKeyState();

        assertTrue(state.onDown());
        int gen = state.generation();
        assertFalse(state.onLongPressTimeout(gen - 1));
        assertTrue(state.isPending());

        assertTrue(state.onLongPressTimeout(gen));
        assertEquals(gen + 1, state.generation());
        assertFalse(state.isPending());
        assertTrue(state.isActive());
        assertFalse(state.onLongPressTimeout(gen));
        assertFalse(state.onSettle());

        // Lifting after long-press must not fire tap.
        assertFalse(state.onUp());
        assertFalse(state.isActive());
        assertTrue(state.shouldRunClick());
    }

    @Test public void hintedKeyRolloverSettlePreservesOrderAndBlocksDoubleFire() {
        var keyA = new KeyTouch.HintedKeyState();
        var keyB = new KeyTouch.HintedKeyState();
        List<String> dispatched = new ArrayList<>();

        assertTrue(keyA.onDown());
        int genA = keyA.generation();

        // Second finger presses key B, settling key A before key B runs.
        assertTrue(keyA.onSettle());
        dispatched.add("a");
        assertFalse(keyA.isPending());
        assertTrue(keyA.isActive());
        assertFalse(keyA.shouldRunClick());
        assertFalse(keyA.onLongPressTimeout(genA));
        assertFalse(keyA.onSettle());
        assertFalse(keyA.onMove(-100f, 50f, 100, 100, 24));

        assertTrue(keyB.onDown());
        if (keyB.onUp()) dispatched.add("b");

        // Lifting key A afterwards must not fire again.
        assertFalse(keyA.onUp());
        assertFalse(keyA.isActive());
        assertTrue(keyA.shouldRunClick());
        assertEquals(List.of("a", "b"), dispatched);
    }

    @Test public void hintedKeyCancelAndTalkBackClickWorkCleanly() {
        var state = new KeyTouch.HintedKeyState();
        assertTrue(state.shouldRunClick());
        assertFalse(state.onCancel());

        assertTrue(state.onDown());
        int gen = state.generation();
        assertFalse(state.shouldRunClick());

        assertTrue(state.onCancel());
        assertFalse(state.isActive());
        assertFalse(state.isPending());
        assertFalse(state.onLongPressTimeout(gen));
        assertFalse(state.onUp());
        assertTrue(state.shouldRunClick());
        assertFalse(state.onCancel());

        // Cancel after drift (active but not pending) still resets active state cleanly.
        assertTrue(state.onDown());
        assertTrue(state.onMove(-50f, 50f, 100, 100, 24));
        assertTrue(state.isActive());
        assertFalse(state.isPending());
        assertTrue(state.onCancel());
        assertFalse(state.isActive());
        assertTrue(state.shouldRunClick());
    }

    @Test public void passwordInputTypesAreDetectedAccurately() {
        // Text password variations
        assertTrue(KeyTouch.isPasswordInputType(0x00000001 | 0x00000080)); // TYPE_TEXT_VARIATION_PASSWORD
        assertTrue(KeyTouch.isPasswordInputType(0x00000001 | 0x00000090)); // TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        assertTrue(KeyTouch.isPasswordInputType(0x00000001 | 0x000000e0)); // TYPE_TEXT_VARIATION_WEB_PASSWORD
        // Number password variation
        assertTrue(KeyTouch.isPasswordInputType(0x00000002 | 0x00000010)); // TYPE_NUMBER_VARIATION_PASSWORD

        // Non-password variations
        assertFalse(KeyTouch.isPasswordInputType(0x00000001)); // TYPE_CLASS_TEXT normal
        assertFalse(KeyTouch.isPasswordInputType(0x00000001 | 0x00000010)); // TYPE_TEXT_VARIATION_URI
        assertFalse(KeyTouch.isPasswordInputType(0x00000001 | 0x00000020)); // TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        assertFalse(KeyTouch.isPasswordInputType(0x00000002)); // TYPE_CLASS_NUMBER normal
        assertFalse(KeyTouch.isPasswordInputType(0x00000003)); // TYPE_CLASS_PHONE
    }

    @Test public void previewPositionCentersAndClampsWithinWindow() {
        // Middle key centers horizontally and sits above key with gap.
        var mid = KeyTouch.previewPosition(400, 300, 100, 120, 130, 150, 18, 1080);
        assertEquals(385, mid.x());
        assertEquals(132, mid.y());

        // Left-edge key clamps to 0.
        var left = KeyTouch.previewPosition(4, 300, 90, 120, 130, 150, 18, 1080);
        assertEquals(0, left.x());
        assertEquals(132, left.y());

        // Right-edge key clamps to windowWidth - popupWidth.
        var right = KeyTouch.previewPosition(986, 300, 90, 120, 130, 150, 18, 1080);
        assertEquals(950, right.x());
        assertEquals(132, right.y());
    }

    @Test public void previewPositionHandlesTopRowNegativeYAndNarrowWindow() {
        // Top-row key in compact/landscape top bar produces negative y (relying on setClippingEnabled(false)).
        var topRowMid = KeyTouch.previewPosition(320, 40, 80, 48, 92, 60, 6, 1080);
        assertEquals(314, topRowMid.x());
        assertEquals(-26, topRowMid.y());

        // Top-row left-edge ('q') and right-edge ('p') still clamp x while preserving negative y.
        var topRowLeft = KeyTouch.previewPosition(2, 32, 80, 48, 96, 60, 6, 1080);
        assertEquals(0, topRowLeft.x());
        assertEquals(-34, topRowLeft.y());

        var topRowRight = KeyTouch.previewPosition(998, 32, 80, 48, 96, 60, 6, 1080);
        assertEquals(984, topRowRight.x());
        assertEquals(-34, topRowRight.y());

        // Small/split-screen window narrower than popupWidth clamps x to 0 without going negative.
        var narrowWindow = KeyTouch.previewPosition(40, 36, 48, 44, 120, 60, 6, 100);
        assertEquals(0, narrowWindow.x());
        assertEquals(-30, narrowWindow.y());

        // Negative gap is treated as 0.
        var negativeGap = KeyTouch.previewPosition(100, 50, 80, 48, 92, 60, -10, 1080);
        assertEquals(94, negativeGap.x());
        assertEquals(-10, negativeGap.y());
    }
}
