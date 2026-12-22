package dev.tanner.jizhu;

import org.junit.Test;

import static org.junit.Assert.*;

public class KeyPreviewTest {
    @Test public void centersAboveKeyWithinWindowBounds() {
        int[] coords = KeyPreview.position(150, 400, 40, 400, 56, 64, 8, 4);
        assertEquals(142, coords[0]);
        assertEquals(328, coords[1]);
    }

    @Test public void clampsLeftAndRightEdgesToWindowBounds() {
        int[] left = KeyPreview.position(0, 400, 36, 400, 56, 64, 8, 4);
        assertEquals(4, left[0]);
        assertEquals(328, left[1]);

        int[] right = KeyPreview.position(364, 400, 36, 400, 56, 64, 8, 4);
        assertEquals(340, right[0]);
        assertEquals(328, right[1]);
    }

    @Test public void clampsTopCoordinateToNonNegative() {
        int[] top = KeyPreview.position(100, 40, 40, 400, 56, 64, 8, 4);
        assertEquals(92, top[0]);
        assertEquals(0, top[1]);
    }
}
