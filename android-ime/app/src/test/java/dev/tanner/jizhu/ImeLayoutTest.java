package dev.tanner.jizhu;

import org.junit.Test;

import static org.junit.Assert.*;

public class ImeLayoutTest {
    @Test public void portraitKeyHeightStays48dp() {
        assertEquals(48, ImeLayout.keyHeightDp(false, 800));
        assertEquals(48, ImeLayout.keyHeightDp(false, 360));
    }

    @Test public void landscapeKeyHeightAdaptsAbove34dpWithoutCrowding() {
        int compact = ImeLayout.keyHeightDp(true, 360);
        int standard = ImeLayout.keyHeightDp(true, 412);
        int large = ImeLayout.keyHeightDp(true, 430);
        int tablet = ImeLayout.keyHeightDp(true, 600);
        int fallback = ImeLayout.keyHeightDp(true, 0);

        assertTrue("compact landscape height should exceed 34dp", compact > 34);
        assertEquals(38, compact);
        assertTrue("standard phone landscape should be taller than compact", standard >= compact);
        assertEquals(41, standard);
        assertEquals(44, large);
        assertEquals(48, tablet);
        assertEquals(40, fallback);
    }

    @Test public void spacebarDoesNotSlideWithinTouchSlop() {
        var gesture = new ImeLayout.SpacebarGesture();
        int slop = 24;
        int step = 42;
        gesture.onDown(200f);

        var jitter = gesture.onMoveOrUp(224f, 50f, 120, slop, step, false);
        assertFalse(gesture.isSliding());
        assertEquals(0, jitter.steps());
        assertFalse(jitter.click());

        var release = gesture.onMoveOrUp(215f, 50f, 120, slop, step, true);
        assertFalse(gesture.isSliding());
        assertEquals(0, release.steps());
        assertTrue(release.click());
    }

    @Test public void spacebarSlidesAfterExceedingTouchSlop() {
        var gesture = new ImeLayout.SpacebarGesture();
        int slop = 24;
        int step = 42;
        gesture.onDown(200f);

        // Just past slop enters sliding without moving until a full step is covered.
        var enter = gesture.onMoveOrUp(225f, 50f, 120, slop, step, false);
        assertTrue(gesture.isSliding());
        assertEquals(0, enter.steps());

        // Advancing a full step past origin + slop emits +1 step.
        var moveRight = gesture.onMoveOrUp(266f, 50f, 120, slop, step, false);
        assertEquals(1, moveRight.steps());

        // Releasing after sliding does not commit a tap.
        var release = gesture.onMoveOrUp(266f, 50f, 120, slop, step, true);
        assertEquals(0, release.steps());
        assertFalse(release.click());
        assertFalse(gesture.isSliding());
    }

    @Test public void spacebarAllowsVerticalSlopToleranceOnRelease() {
        var gesture = new ImeLayout.SpacebarGesture();
        int slop = 24;
        int step = 42;
        int keyHeight = 120;

        // Minor upward drift above the key edge still commits tap.
        gesture.onDown(200f);
        assertTrue(gesture.onMoveOrUp(202f, -10f, keyHeight, slop, step, true).click());

        // Exact upper boundary commits tap.
        gesture.onDown(200f);
        assertTrue(gesture.onMoveOrUp(200f, -24f, keyHeight, slop, step, true).click());

        // Minor downward drift below the key edge still commits tap.
        gesture.onDown(200f);
        assertTrue(gesture.onMoveOrUp(200f, keyHeight + 23f, keyHeight, slop, step, true).click());

        // Drift beyond vertical slop cancels tap.
        gesture.onDown(200f);
        assertFalse(gesture.onMoveOrUp(200f, -25f, keyHeight, slop, step, true).click());

        gesture.onDown(200f);
        assertFalse(gesture.onMoveOrUp(200f, keyHeight + 24f, keyHeight, slop, step, true).click());
    }

    @Test public void spacebarCancelResetsState() {
        var gesture = new ImeLayout.SpacebarGesture();
        gesture.onDown(200f);
        gesture.onMoveOrUp(260f, 50f, 120, 24, 42, false);
        assertTrue(gesture.isSliding());
        gesture.onCancel();
        assertFalse(gesture.isSliding());
    }

    @Test public void caretScrollKeepsCaretVisibleAtStartMiddleAndEnd() {
        // Short text needs no scrolling.
        assertEquals(0, ImeLayout.caretScrollX(0, 300, 180, 180f, 48));

        // Typing at the end of overflowing text scrolls to reveal the end.
        assertEquals(300, ImeLayout.caretScrollX(0, 300, 600, 600f, 48));

        // Moving caret to the start scrolls back to 0 so early syllables and caret are visible.
        assertEquals(0, ImeLayout.caretScrollX(300, 300, 600, 10f, 48));

        // Moving caret into the middle keeps it within the margin.
        int middle = ImeLayout.caretScrollX(300, 300, 600, 200f, 48);
        assertEquals(152, middle);
        assertTrue(200 >= middle && 200 <= middle + 300);
    }
}
