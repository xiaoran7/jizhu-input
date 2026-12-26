package dev.tanner.jizhu;

import org.junit.Test;
import static org.junit.Assert.*;

public class ImeLayoutTest {
    @Test public void longPressFollowsQwertyAndEnglishSymbolsUseFourColumns() {
        assertEquals(26, ImeLayout.hints(true).length());
        assertEquals(26, ImeLayout.hints(false).length());
        assertEquals("1234567890", ImeLayout.hints(true).substring(0, 10));
        assertEquals("~!@#%'&*?", ImeLayout.hints(false).substring(10, 19));
        assertEquals('/', ImeLayout.hints(false).charAt(25));
        assertArrayEquals(new String[]{",", ".", "?", "!", ":", ";", "...", "~",
                "_", "-", "\"\"", "'", "/", "@", "*", "+", "()", "<>", "{}", "[]"},
                java.util.Arrays.copyOf(Symbols.Category.ENGLISH.keys, 20));
    }

    @Test public void portraitKeyHeightAndTopBarStayStandard() {
        assertEquals(48, ImeLayout.keyHeightDp(false, 800));
        assertEquals(48, ImeLayout.keyHeightDp(false, 360));
        assertEquals(24, ImeLayout.preeditBarHeightDp(false));
        assertEquals(48, ImeLayout.candidateBarHeightDp(false));
        assertEquals(72, ImeLayout.toolbarHeightDp(false));
        assertEquals(56, ImeLayout.APOSTROPHE_KEY_WIDTH_DP);
        assertTrue("apostrophe key width must meet 48dp touch target",
                ImeLayout.APOSTROPHE_KEY_WIDTH_DP >= ImeLayout.MIN_TOUCH_TARGET_DP);
        assertTrue("portrait candidate bar height must meet 48dp touch target",
                ImeLayout.candidateBarHeightDp(false) >= ImeLayout.MIN_TOUCH_TARGET_DP);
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
        assertEquals(10.0f, ImeLayout.row2TotalWeight(), 0.0001f);

        float letterWidth = ImeLayout.row2LetterWidthDp(360);
        assertEquals(31.6f, letterWidth, 0.01f);

        float zLeft = ImeLayout.row2FirstLetterLeftDp(360);
        assertEquals(57.4f, zLeft, 0.01f);

        // Standard QWERTY stagger: 'z' aligns closely under 's' on row 1.
        float row1LetterWidth = ImeLayout.keyWidthDp(360, ImeLayout.ROW1_HORIZONTAL_PADDING_DP, 9,
                ImeLayout.LETTER_KEY_WEIGHT, 9.0f);
        float row1SLeft = ImeLayout.ROOT_HORIZONTAL_PADDING_DP + ImeLayout.ROW1_HORIZONTAL_PADDING_DP
                + 2f * ImeLayout.KEY_HORIZONTAL_MARGIN_DP + row1LetterWidth + ImeLayout.KEY_HORIZONTAL_MARGIN_DP;
        assertTrue(Math.abs(zLeft - row1SLeft) < 0.5f);
    }

    @Test public void controlRowKeepsRoomForSpaceGestures() {
        assertEquals(10.0f, ImeLayout.controlRowTotalWeight(false), 0.0001f);
        assertEquals(8.7f, ImeLayout.controlRowTotalWeight(true), 0.0001f);

        float minWidth = ImeLayout.row2LetterWidthDp(360);
        float space = ImeLayout.controlKeyWidthDp(360, false, ImeLayout.SPACE_KEY_WEIGHT);
        assertTrue("non-direct spacebar must be at least 95dp on 360dp screens", space >= 95.0f);
        assertEquals(97.2f, space, 0.01f);

        float[] nonDirectWeights = {
                ImeLayout.SYMBOLS_KEY_WEIGHT,
                ImeLayout.COMMA_KEY_WEIGHT,
                ImeLayout.SPACE_KEY_WEIGHT,
                ImeLayout.PERIOD_KEY_WEIGHT,
                ImeLayout.LANG_KEY_WEIGHT,
                ImeLayout.ENTER_KEY_WEIGHT
        };
        for (float weight : nonDirectWeights) {
            assertTrue("non-direct control key weight " + weight + " must be >= " + minWidth + "dp",
                    ImeLayout.controlKeyWidthDp(360, false, weight) >= minWidth);
        }

        float[] directWeights = {
                ImeLayout.SYMBOLS_KEY_WEIGHT,
                ImeLayout.COMMA_KEY_WEIGHT,
                ImeLayout.SPACE_KEY_WEIGHT,
                ImeLayout.PERIOD_KEY_WEIGHT,
                ImeLayout.ENTER_KEY_WEIGHT
        };
        for (float weight : directWeights) {
            assertTrue("direct control key weight " + weight + " must be >= " + minWidth + "dp",
                    ImeLayout.controlKeyWidthDp(360, true, weight) >= minWidth);
        }

        assertTrue(ImeLayout.controlKeyWidthDp(360, true, ImeLayout.SPACE_KEY_WEIGHT) > space);
    }

    @Test public void numericKeypadMeetsPortraitTouchTargetsAndLandscapeHeightBudget() {
        assertEquals(0, ImeLayout.numericColumnCount(null));
        assertEquals(0, ImeLayout.numericColumnCount(InputPolicy.NumericVariant.NONE));
        assertEquals(0f, ImeLayout.numericMinKeyWidthDp(360, InputPolicy.NumericVariant.NONE), 0.001f);

        assertEquals(3, ImeLayout.numericColumnCount(InputPolicy.NumericVariant.PIN));
        assertEquals(113.33f, ImeLayout.numericMinKeyWidthDp(360, InputPolicy.NumericVariant.PIN), 0.05f);

        InputPolicy.NumericVariant[] standardVariants = {
                InputPolicy.NumericVariant.NUMBER,
                InputPolicy.NumericVariant.NUMBER_DECIMAL,
                InputPolicy.NumericVariant.NUMBER_SIGNED,
                InputPolicy.NumericVariant.NUMBER_SIGNED_DECIMAL
        };
        for (InputPolicy.NumericVariant variant : standardVariants) {
            assertEquals(4, ImeLayout.numericColumnCount(variant));
            assertEquals(4.0f, ImeLayout.numericRowTotalWeight(variant), 0.0001f);
            assertEquals(84.0f, ImeLayout.numericMinKeyWidthDp(360, variant), 0.01f);
        }

        InputPolicy.NumericVariant[] extendedVariants = {
                InputPolicy.NumericVariant.PHONE,
                InputPolicy.NumericVariant.DATETIME
        };
        for (InputPolicy.NumericVariant variant : extendedVariants) {
            assertEquals(5, ImeLayout.numericColumnCount(variant));
            assertEquals(5.0f, ImeLayout.numericRowTotalWeight(variant), 0.0001f);
            float auxWidth = ImeLayout.numericKeyWidthDp(360, variant, ImeLayout.NUMERIC_AUX_KEY_WEIGHT);
            float digitWidth = ImeLayout.numericKeyWidthDp(360, variant, ImeLayout.NUMERIC_DIGIT_KEY_WEIGHT);
            float actionWidth = ImeLayout.numericKeyWidthDp(360, variant, ImeLayout.NUMERIC_ACTION_KEY_WEIGHT);
            assertEquals(56.44f, auxWidth, 0.05f);
            assertEquals(66.40f, digitWidth, 0.05f);
            assertEquals(76.36f, actionWidth, 0.05f);
            assertEquals(auxWidth, ImeLayout.numericMinKeyWidthDp(360, variant), 0.001f);
        }

        for (InputPolicy.NumericVariant variant : InputPolicy.NumericVariant.values()) {
            if (variant == InputPolicy.NumericVariant.NONE) continue;
            assertTrue("variant " + variant + " must meet 48dp touch target width on 360dp phone",
                    ImeLayout.numericMinKeyWidthDp(360, variant) >= ImeLayout.MIN_TOUCH_TARGET_DP);
        }
        assertTrue("portrait key height must meet 48dp touch target",
                ImeLayout.keyHeightDp(false, 800) >= ImeLayout.MIN_TOUCH_TARGET_DP);

        assertEquals(ImeLayout.totalKeyboardHeightDp(false, 800),
                ImeLayout.numericTotalKeyboardHeightDp(false, 800));
        int landscape360 = ImeLayout.numericTotalKeyboardHeightDp(true, 360);
        assertEquals(ImeLayout.totalKeyboardHeightDp(true, 360), landscape360);
        assertTrue("360dp landscape numeric keypad height must stay within 65% budget",
                landscape360 <= (int) (360 * ImeLayout.LANDSCAPE_MAX_KEYBOARD_RATIO));
    }

    @Test public void boundedTextSizePreventsClippingAcrossAllAuditedSurfacesFrom1xTo2x() {
        float[] fontScales = {1.00f, 1.15f, 1.30f, 1.50f, 1.75f, 2.00f};
        float robotoLineHeight = 1.33f;
        float cjkLineHeight = 1.42f;
        int portraitPreedit = ImeLayout.preeditBarHeightDp(false);
        int landscapePreedit = ImeLayout.preeditBarHeightDp(true);
        int portraitCandidate = ImeLayout.candidateBarHeightDp(false);
        int landscapeCandidate = ImeLayout.candidateBarHeightDp(true);
        int portraitToolbar = ImeLayout.toolbarHeightDp(false);
        int landscapeToolbar = ImeLayout.toolbarHeightDp(true);
        int portraitKey = ImeLayout.keyHeightDp(false, 800);
        int compactLandscapeKey = ImeLayout.keyHeightDp(true, 360);
        int minLandscapeKey = ImeLayout.LANDSCAPE_MIN_KEY_HEIGHT_DP;

        int[][] surfaces = {
                {14, portraitPreedit},
                {14, landscapePreedit},
                {13, portraitCandidate},
                {13, landscapeCandidate},
                {12, portraitPreedit},
                {12, landscapePreedit},
                {24, portraitCandidate},
                {24, landscapeCandidate},
                {19, portraitCandidate},
                {19, landscapeCandidate},
                {18, portraitCandidate},
                {18, landscapeCandidate},
                {21, portraitKey},
                {21, compactLandscapeKey},
                {21, minLandscapeKey},
                {15, portraitKey},
                {15, compactLandscapeKey},
                {15, minLandscapeKey},
                {10, 16},
                {8, 13},
                {24, 43},
                {24, 38},
                {18, 43},
                {18, 38},
                {16, 43},
                {16, 38},
                {15, portraitToolbar},
                {15, landscapeToolbar},
                {15, ImeLayout.MIN_TOUCH_TARGET_DP},
                {28, Math.max(portraitKey + 12, 56)},
                {28, Math.max(compactLandscapeKey + 12, 56)}
        };

        for (float scale : fontScales) {
            for (int[] surface : surfaces) {
                int nominalSp = surface[0];
                int containerHeightDp = surface[1];
                float boundedDp = ImeLayout.boundedTextSizeDp(nominalSp, scale, containerHeightDp);
                assertTrue("bounded size must be positive", boundedDp > 0f);
                assertTrue("Roboto line height must fit inside " + containerHeightDp + "dp at " + scale + "x",
                        boundedDp * robotoLineHeight < containerHeightDp);
                assertTrue("CJK line height must fit inside " + containerHeightDp + "dp at " + scale + "x",
                        boundedDp * cjkLineHeight < containerHeightDp);
            }
        }
    }

    @Test public void boundedTextSizeAllowsModestGrowthAndHandlesEdgeCases() {
        // Modest growth above 1.00x when headroom exists, capped at MAX_IME_FONT_SCALE.
        float key1x = ImeLayout.boundedTextSizeDp(21f, 1.00f, 48);
        float key115x = ImeLayout.boundedTextSizeDp(21f, 1.15f, 48);
        float key130x = ImeLayout.boundedTextSizeDp(21f, 1.30f, 48);
        float key200x = ImeLayout.boundedTextSizeDp(21f, 2.00f, 48);
        assertEquals(21.0f, key1x, 0.001f);
        assertEquals(24.15f, key115x, 0.001f);
        assertEquals(25.2f, key130x, 0.001f);
        assertEquals(key130x, key200x, 0.001f);

        // Tight container caps size below nominal * MAX_IME_FONT_SCALE.
        assertEquals(13.0f, ImeLayout.boundedTextSizeDp(14f, 1.00f, 20), 0.001f);
        assertEquals(13.0f, ImeLayout.boundedTextSizeDp(14f, 2.00f, 20), 0.001f);
        assertEquals(22.1f, ImeLayout.boundedTextSizeDp(21f, 2.00f, 34), 0.001f);

        // Small font scale respects lower bound; invalid font scales fall back to 1.00x.
        assertEquals(17.85f, ImeLayout.boundedTextSizeDp(21f, 0.85f, 48), 0.001f);
        assertEquals(17.85f, ImeLayout.boundedTextSizeDp(21f, 0.50f, 48), 0.001f);
        assertEquals(21.0f, ImeLayout.boundedTextSizeDp(21f, 0f, 48), 0.001f);
        assertEquals(21.0f, ImeLayout.boundedTextSizeDp(21f, -1.5f, 48), 0.001f);
        assertEquals(21.0f, ImeLayout.boundedTextSizeDp(21f, Float.NaN, 48), 0.001f);
        assertEquals(0f, ImeLayout.boundedTextSizeDp(0f, 1.00f, 48), 0.001f);
    }

    @Test public void autoSizeBoundsStayValidAndWithinContainerCap() {
        int[][] fixedButtons = {
                {21, 48},
                {15, 48},
                {21, 36},
                {15, 36},
                {21, 34},
                {15, 34},
                {13, 48},
                {13, 40},
                {24, 48},
                {24, 40},
                {19, 48},
                {19, 40},
                {24, 43},
                {24, 38},
                {18, 43},
                {18, 38},
                {16, 43},
                {16, 38}
        };
        float[] fontScales = {1.00f, 1.15f, 1.30f, 1.50f, 1.75f, 2.00f};
        for (float scale : fontScales) {
            for (int[] button : fixedButtons) {
                float bounded = ImeLayout.boundedTextSizeDp(button[0], scale, button[1]);
                int maxDp = ImeLayout.autoSizeMaxTextSizeDp(button[0], scale, button[1]);
                int minDp = ImeLayout.autoSizeMinTextSizeDp(maxDp);
                assertTrue("autoSize max must not exceed bounded dp", maxDp <= bounded);
                assertTrue("autoSize min must be strictly less than max", minDp < maxDp);
                assertEquals(ImeLayout.MIN_AUTOSIZE_TEXT_SIZE_DP, minDp);
            }
        }

        // Tiny containers still yield valid non-throwing bounds.
        assertEquals(1, ImeLayout.autoSizeMinTextSizeDp(1));
        assertEquals(1, ImeLayout.autoSizeMinTextSizeDp(2));
        assertEquals(9, ImeLayout.autoSizeMinTextSizeDp(10));
        assertEquals(10, ImeLayout.autoSizeMinTextSizeDp(11));
    }
}
