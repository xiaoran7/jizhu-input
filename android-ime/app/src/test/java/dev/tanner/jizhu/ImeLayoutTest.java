package dev.tanner.jizhu;

import org.junit.Test;

import static org.junit.Assert.*;

public class ImeLayoutTest {
    @Test public void portraitKeyHeightAndTopBarStayStandard() {
        assertEquals(48, ImeLayout.keyHeightDp(false, 800));
        assertEquals(48, ImeLayout.keyHeightDp(false, 360));
        assertEquals(24, ImeLayout.preeditBarHeightDp(false));
        assertEquals(48, ImeLayout.candidateBarHeightDp(false));
        assertEquals(72, ImeLayout.toolbarHeightDp(false));
    }

    @Test public void landscapeHeightRespectsRatioBudgetOn360dpAndScalesUp() {
        assertEquals(20, ImeLayout.preeditBarHeightDp(true));
        assertEquals(40, ImeLayout.candidateBarHeightDp(true));
        assertEquals(60, ImeLayout.toolbarHeightDp(true));

        int compact = ImeLayout.keyHeightDp(true, 360);
        int compactTotal = ImeLayout.totalKeyboardHeightDp(true, 360);
        int standard = ImeLayout.keyHeightDp(true, 412);
        int large = ImeLayout.keyHeightDp(true, 430);
        int tablet = ImeLayout.keyHeightDp(true, 600);
        int fallback = ImeLayout.keyHeightDp(true, 0);

        assertEquals(36, compact);
        assertTrue("360dp landscape total height must stay within 65% budget",
                compactTotal <= (int) (360 * ImeLayout.LANDSCAPE_MAX_KEYBOARD_RATIO));
        assertEquals(233, compactTotal);
        assertEquals(44, standard);
        assertEquals(47, large);
        assertEquals(48, tablet);
        assertEquals(36, fallback);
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

    @Test public void spacebarSlidesImmediatelyOnCrossingTouchSlopWithNoDeadZone() {
        var gesture = new ImeLayout.SpacebarGesture();
        int slop = 24;
        int step = 42;
        gesture.onDown(200f);

        // Crossing touchSlop immediately produces the first cursor step (no dead zone).
        var enter = gesture.onMoveOrUp(225f, 50f, 120, slop, step, false);
        assertTrue(gesture.isSliding());
        assertEquals(1, enter.steps());
        assertFalse(enter.click());

        // Releasing right after crossing slop does not also commit a space tap.
        var earlyRelease = gesture.onMoveOrUp(225f, 50f, 120, slop, step, true);
        assertEquals(0, earlyRelease.steps());
        assertFalse(earlyRelease.click());
        assertFalse(gesture.isSliding());

        // Continuing past a full step after slop emits subsequent steps smoothly.
        gesture.onDown(200f);
        assertEquals(1, gesture.onMoveOrUp(225f, 50f, 120, slop, step, false).steps());
        assertEquals(1, gesture.onMoveOrUp(266f, 50f, 120, slop, step, false).steps());
        assertEquals(-1, gesture.onMoveOrUp(224f, 50f, 120, slop, step, false).steps());
        var release = gesture.onMoveOrUp(224f, 50f, 120, slop, step, true);
        assertEquals(0, release.steps());
        assertFalse(release.click());
        assertFalse(gesture.isSliding());
    }

    @Test public void spacebarLargeSingleDragEmitsInitialAndExtraSteps() {
        var gesture = new ImeLayout.SpacebarGesture();
        int slop = 24;
        int step = 42;

        gesture.onDown(200f);
        assertEquals(2, gesture.onMoveOrUp(267f, 50f, 120, slop, step, false).steps());

        gesture.onDown(200f);
        assertEquals(-2, gesture.onMoveOrUp(133f, 50f, 120, slop, step, false).steps());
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

    @Test public void row2WeightAndGeometryStayAlignedAcrossLanguageModes() {
        assertEquals(10.0f, ImeLayout.row2TotalWeight(true), 0.0001f);
        assertEquals(10.0f, ImeLayout.row2TotalWeight(false), 0.0001f);

        float chineseLetterWidth = ImeLayout.row2LetterWidthDp(360, true);
        float englishLetterWidth = ImeLayout.row2LetterWidthDp(360, false);
        assertEquals(31.6f, chineseLetterWidth, 0.01f);
        assertEquals(31.6f, englishLetterWidth, 0.01f);

        float chineseZLeft = ImeLayout.row2FirstLetterLeftDp(360, true);
        float englishZLeft = ImeLayout.row2FirstLetterLeftDp(360, false);
        assertEquals(0.0f, Math.abs(chineseZLeft - englishZLeft), 0.0001f);
        assertEquals(57.4f, chineseZLeft, 0.01f);

        // Standard QWERTY stagger: 'z' aligns closely under 's' on row 1.
        float row1LetterWidth = ImeLayout.keyWidthDp(360, ImeLayout.ROW1_HORIZONTAL_PADDING_DP, 9,
                ImeLayout.LETTER_KEY_WEIGHT, 9.0f);
        float row1SLeft = ImeLayout.ROOT_HORIZONTAL_PADDING_DP + ImeLayout.ROW1_HORIZONTAL_PADDING_DP
                + 2f * ImeLayout.KEY_HORIZONTAL_MARGIN_DP + row1LetterWidth + ImeLayout.KEY_HORIZONTAL_MARGIN_DP;
        assertTrue(Math.abs(chineseZLeft - row1SLeft) < 0.5f);
    }

    @Test public void controlRowKeepsTotalWeightAndProportionalDirectScaling() {
        assertEquals(10.1f, ImeLayout.controlRowTotalWeight(false), 0.0001f);
        assertEquals(8.85f, ImeLayout.controlRowTotalWeight(true), 0.0001f);

        float spaceWidth = ImeLayout.controlKeyWidthDp(360, false, ImeLayout.SPACE_KEY_WEIGHT);
        float apostropheWidth = ImeLayout.controlKeyWidthDp(360, false, ImeLayout.APOSTROPHE_KEY_WEIGHT);
        assertEquals(83.41f, spaceWidth, 0.1f);
        assertEquals(28.87f, apostropheWidth, 0.1f);

        float directSpaceWidth = ImeLayout.controlKeyWidthDp(360, true, ImeLayout.SPACE_KEY_WEIGHT);
        float directApostropheWidth = ImeLayout.controlKeyWidthDp(360, true, ImeLayout.APOSTROPHE_KEY_WEIGHT);
        assertTrue("space widens when langKey is hidden in direct fields", directSpaceWidth > spaceWidth);
        assertTrue("apostrophe widens when langKey is hidden in direct fields", directApostropheWidth > apostropheWidth);
    }
}
