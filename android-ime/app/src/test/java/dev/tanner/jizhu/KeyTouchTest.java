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

        // Lifting B first must suppress its synthesized click and not re-dispatch.
        assertTrue(keyB.onUp());
        keyB.beginSuppressedClick();
        assertFalse(keyB.shouldRunClick());
        keyB.endSuppressedClick();
        assertFalse(keyB.isActive());

        // Lifting A second must also suppress its synthesized click.
        assertTrue(keyA.onUp());
        keyA.beginSuppressedClick();
        assertFalse(keyA.shouldRunClick());
        keyA.endSuppressedClick();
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

        // Touch up ends active state; suppressed performClick() does not double-fire.
        assertTrue(gate.onUp());
        gate.beginSuppressedClick();
        assertFalse(gate.shouldRunClick());
        gate.endSuppressedClick();

        // Subsequent TalkBack performClick() works normally.
        assertTrue(gate.shouldRunClick());

        // Cancel also resets state cleanly for future taps and TalkBack clicks.
        assertTrue(gate.onDown());
        assertTrue(gate.onCancel());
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

        // Lifting after drift still suppresses synthesized click so no extra delete occurs.
        assertTrue(state.onUp());
        state.beginSuppressedClick();
        assertFalse(state.shouldRunClick());
        state.endSuppressedClick();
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
}
