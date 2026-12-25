package dev.tanner.jizhu;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class WindowInsetsHelperTest {
    @Test public void activityInsetsUseModernApiOnApi30AndNewer() {
        AtomicInteger modernCalls = new AtomicInteger();
        AtomicInteger legacyCalls = new AtomicInteger();
        AtomicInteger lastMask = new AtomicInteger();
        WindowInsetsHelper.ActivityInsetReader reader = new WindowInsetsHelper.ActivityInsetReader() {
            @Override public WindowInsetsHelper.Edges modern(int insetMask) {
                modernCalls.incrementAndGet();
                lastMask.set(insetMask);
                return new WindowInsetsHelper.Edges(12, 48, 16, 320);
            }

            @Override public WindowInsetsHelper.Edges legacy() {
                legacyCalls.incrementAndGet();
                return new WindowInsetsHelper.Edges(1, 2, 3, 4);
            }
        };

        assertEquals(new WindowInsetsHelper.Edges(12, 48, 16, 320),
                WindowInsetsHelper.resolveActivityInsets(30, reader));
        assertEquals(new WindowInsetsHelper.Edges(12, 48, 16, 320),
                WindowInsetsHelper.resolveActivityInsets(35, reader));
        assertEquals(new WindowInsetsHelper.Edges(12, 48, 16, 320),
                WindowInsetsHelper.resolveActivityInsets(37, reader));
        assertEquals(3, modernCalls.get());
        assertEquals(0, legacyCalls.get());
        assertEquals(WindowInsetsHelper.ACTIVITY_MODERN_INSET_MASK, lastMask.get());
    }

    @Test public void activityInsetsIncludeLandscapeSideDisplayCutoutIndependentOfSystemBars() {
        WindowInsetsHelper.Edges systemBars = new WindowInsetsHelper.Edges(0, 48, 0, 24);
        WindowInsetsHelper.Edges leftCutout = new WindowInsetsHelper.Edges(88, 0, 0, 0);
        WindowInsetsHelper.Edges rightCutout = new WindowInsetsHelper.Edges(0, 0, 96, 0);
        WindowInsetsHelper.Edges imeClosed = WindowInsetsHelper.Edges.ZERO;
        WindowInsetsHelper.Edges imeOpen = new WindowInsetsHelper.Edges(0, 0, 0, 280);

        WindowInsetsHelper.ActivityInsetReader leftCutoutReader = new WindowInsetsHelper.ActivityInsetReader() {
            @Override public WindowInsetsHelper.Edges modern(int insetMask) {
                assertTrue((insetMask & WindowInsetsHelper.INSET_SYSTEM_BARS) != 0);
                assertTrue((insetMask & WindowInsetsHelper.INSET_DISPLAY_CUTOUT) != 0);
                assertTrue((insetMask & WindowInsetsHelper.INSET_IME) != 0);
                return combineInsets(insetMask, systemBars, leftCutout, imeClosed);
            }

            @Override public WindowInsetsHelper.Edges legacy() {
                fail("Legacy insets must not be queried on API 30+");
                return null;
            }
        };

        assertEquals(new WindowInsetsHelper.Edges(88, 48, 0, 24),
                WindowInsetsHelper.resolveActivityInsets(30, leftCutoutReader));
        assertEquals(new WindowInsetsHelper.Edges(88, 48, 0, 24),
                WindowInsetsHelper.resolveActivityInsets(35, leftCutoutReader));
        assertEquals(new WindowInsetsHelper.Edges(88, 48, 0, 24),
                WindowInsetsHelper.resolveActivityInsets(37, leftCutoutReader));

        WindowInsetsHelper.ActivityInsetReader rightCutoutWithImeReader = new WindowInsetsHelper.ActivityInsetReader() {
            @Override public WindowInsetsHelper.Edges modern(int insetMask) {
                return combineInsets(insetMask, systemBars, rightCutout, imeOpen);
            }

            @Override public WindowInsetsHelper.Edges legacy() {
                fail("Legacy insets must not be queried on API 30+");
                return null;
            }
        };

        assertEquals(new WindowInsetsHelper.Edges(0, 48, 96, 280),
                WindowInsetsHelper.resolveActivityInsets(35, rightCutoutWithImeReader));
        assertEquals(new WindowInsetsHelper.Edges(0, 48, 96, 280),
                WindowInsetsHelper.resolveActivityInsets(37, rightCutoutWithImeReader));
    }

    @Test public void activityInsetsUseLegacyApiBelowApi30() {
        AtomicInteger modernCalls = new AtomicInteger();
        AtomicInteger legacyCalls = new AtomicInteger();
        WindowInsetsHelper.ActivityInsetReader reader = new WindowInsetsHelper.ActivityInsetReader() {
            @Override public WindowInsetsHelper.Edges modern(int insetMask) {
                modernCalls.incrementAndGet();
                return new WindowInsetsHelper.Edges(99, 99, 99, 99);
            }

            @Override public WindowInsetsHelper.Edges legacy() {
                legacyCalls.incrementAndGet();
                return new WindowInsetsHelper.Edges(8, 24, 10, 128);
            }
        };

        assertEquals(new WindowInsetsHelper.Edges(8, 24, 10, 128),
                WindowInsetsHelper.resolveActivityInsets(26, reader));
        assertEquals(new WindowInsetsHelper.Edges(8, 24, 10, 128),
                WindowInsetsHelper.resolveActivityInsets(29, reader));
        assertEquals(0, modernCalls.get());
        assertEquals(2, legacyCalls.get());
    }

    @Test public void activityInsetsHandleNullInputs() {
        assertEquals(WindowInsetsHelper.Edges.ZERO, WindowInsetsHelper.activityInsets(null));
        assertEquals(WindowInsetsHelper.Edges.ZERO, WindowInsetsHelper.resolveActivityInsets(35, null));
        WindowInsetsHelper.ActivityInsetReader nullEdges = new WindowInsetsHelper.ActivityInsetReader() {
            @Override public WindowInsetsHelper.Edges modern(int insetMask) { return null; }
            @Override public WindowInsetsHelper.Edges legacy() { return null; }
        };
        assertEquals(WindowInsetsHelper.Edges.ZERO, WindowInsetsHelper.resolveActivityInsets(30, nullEdges));
        assertEquals(WindowInsetsHelper.Edges.ZERO, WindowInsetsHelper.resolveActivityInsets(29, nullEdges));
    }

    @Test public void keyboardInsetsUseModernApiAndZeroTopOnApi30AndNewer() {
        AtomicInteger modernCalls = new AtomicInteger();
        AtomicInteger legacyCalls = new AtomicInteger();
        AtomicInteger cutoutCalls = new AtomicInteger();
        AtomicInteger lastMask = new AtomicInteger();
        WindowInsetsHelper.KeyboardInsetReader reader = new WindowInsetsHelper.KeyboardInsetReader() {
            @Override public WindowInsetsHelper.Edges modern(int insetMask) {
                modernCalls.incrementAndGet();
                lastMask.set(insetMask);
                return new WindowInsetsHelper.Edges(44, 96, 20, 72);
            }

            @Override public WindowInsetsHelper.Edges legacySystemWindow() {
                legacyCalls.incrementAndGet();
                return new WindowInsetsHelper.Edges(1, 2, 3, 4);
            }

            @Override public WindowInsetsHelper.Edges displayCutout() {
                cutoutCalls.incrementAndGet();
                return new WindowInsetsHelper.Edges(100, 0, 100, 0);
            }
        };

        assertEquals(new WindowInsetsHelper.Edges(44, 0, 20, 72),
                WindowInsetsHelper.resolveKeyboardInsets(30, reader));
        assertEquals(new WindowInsetsHelper.Edges(44, 0, 20, 72),
                WindowInsetsHelper.resolveKeyboardInsets(37, reader));
        assertEquals(2, modernCalls.get());
        assertEquals(0, legacyCalls.get());
        assertEquals(0, cutoutCalls.get());
        assertEquals(WindowInsetsHelper.KEYBOARD_MODERN_INSET_MASK, lastMask.get());
        assertEquals(0, lastMask.get() & WindowInsetsHelper.INSET_IME);
    }

    @Test public void keyboardInsetsMergeDisplayCutoutOnApi28And29Only() {
        AtomicInteger cutoutCalls = new AtomicInteger();
        WindowInsetsHelper.KeyboardInsetReader reader = new WindowInsetsHelper.KeyboardInsetReader() {
            @Override public WindowInsetsHelper.Edges modern(int insetMask) {
                fail("Modern insets must not be queried below API 30");
                return null;
            }

            @Override public WindowInsetsHelper.Edges legacySystemWindow() {
                return new WindowInsetsHelper.Edges(16, 48, 32, 64);
            }

            @Override public WindowInsetsHelper.Edges displayCutout() {
                cutoutCalls.incrementAndGet();
                return new WindowInsetsHelper.Edges(42, 0, 18, 0);
            }
        };

        // API 26-27: legacy only, display cutout API not queried.
        assertEquals(new WindowInsetsHelper.Edges(16, 0, 32, 64),
                WindowInsetsHelper.resolveKeyboardInsets(26, reader));
        assertEquals(new WindowInsetsHelper.Edges(16, 0, 32, 64),
                WindowInsetsHelper.resolveKeyboardInsets(27, reader));
        assertEquals(0, cutoutCalls.get());

        // API 28-29: max(legacy, cutout) on left/right, top forced to 0.
        assertEquals(new WindowInsetsHelper.Edges(42, 0, 32, 64),
                WindowInsetsHelper.resolveKeyboardInsets(28, reader));
        assertEquals(new WindowInsetsHelper.Edges(42, 0, 32, 64),
                WindowInsetsHelper.resolveKeyboardInsets(29, reader));
        assertEquals(2, cutoutCalls.get());
    }

    @Test public void keyboardInsetsHandleNullCutoutAndNullInputs() {
        assertEquals(WindowInsetsHelper.Edges.ZERO, WindowInsetsHelper.keyboardInsets(null));
        assertEquals(WindowInsetsHelper.Edges.ZERO, WindowInsetsHelper.resolveKeyboardInsets(30, null));
        WindowInsetsHelper.KeyboardInsetReader noCutout = new WindowInsetsHelper.KeyboardInsetReader() {
            @Override public WindowInsetsHelper.Edges modern(int insetMask) { return null; }
            @Override public WindowInsetsHelper.Edges legacySystemWindow() {
                return new WindowInsetsHelper.Edges(10, 20, 30, 40);
            }
            @Override public WindowInsetsHelper.Edges displayCutout() { return null; }
        };
        assertEquals(WindowInsetsHelper.Edges.ZERO, WindowInsetsHelper.resolveKeyboardInsets(30, noCutout));
        assertEquals(new WindowInsetsHelper.Edges(10, 0, 30, 40),
                WindowInsetsHelper.resolveKeyboardInsets(29, noCutout));
    }

    private static WindowInsetsHelper.Edges combineInsets(
            int insetMask,
            WindowInsetsHelper.Edges systemBars,
            WindowInsetsHelper.Edges displayCutout,
            WindowInsetsHelper.Edges ime) {
        int left = 0;
        int top = 0;
        int right = 0;
        int bottom = 0;
        if ((insetMask & WindowInsetsHelper.INSET_SYSTEM_BARS) != 0) {
            left = Math.max(left, systemBars.left());
            top = Math.max(top, systemBars.top());
            right = Math.max(right, systemBars.right());
            bottom = Math.max(bottom, systemBars.bottom());
        }
        if ((insetMask & WindowInsetsHelper.INSET_DISPLAY_CUTOUT) != 0) {
            left = Math.max(left, displayCutout.left());
            top = Math.max(top, displayCutout.top());
            right = Math.max(right, displayCutout.right());
            bottom = Math.max(bottom, displayCutout.bottom());
        }
        if ((insetMask & WindowInsetsHelper.INSET_IME) != 0) {
            left = Math.max(left, ime.left());
            top = Math.max(top, ime.top());
            right = Math.max(right, ime.right());
            bottom = Math.max(bottom, ime.bottom());
        }
        return new WindowInsetsHelper.Edges(left, top, right, bottom);
    }

    @Test public void navigationBarAppearanceDispatchesLightAndDarkBySdkAndReportsDeferredAttachment() {
        AtomicInteger modernCalls = new AtomicInteger();
        AtomicInteger legacyCalls = new AtomicInteger();
        boolean[] lastLight = new boolean[1];

        WindowInsetsHelper.NavigationBarAppearanceTarget attachedTarget =
                new WindowInsetsHelper.NavigationBarAppearanceTarget() {
            @Override public boolean applyModern(boolean light) {
                modernCalls.incrementAndGet();
                lastLight[0] = light;
                return true;
            }

            @Override public void applyLegacy(boolean light) {
                legacyCalls.incrementAndGet();
                lastLight[0] = light;
            }
        };

        assertTrue(WindowInsetsHelper.applyNavigationBarAppearance(30, attachedTarget, true));
        assertTrue(lastLight[0]);
        assertTrue(WindowInsetsHelper.applyNavigationBarAppearance(35, attachedTarget, false));
        assertFalse(lastLight[0]);
        assertTrue(WindowInsetsHelper.applyNavigationBarAppearance(37, attachedTarget, true));
        assertTrue(lastLight[0]);
        assertEquals(3, modernCalls.get());
        assertEquals(0, legacyCalls.get());

        assertTrue(WindowInsetsHelper.applyNavigationBarAppearance(26, attachedTarget, true));
        assertTrue(lastLight[0]);
        assertTrue(WindowInsetsHelper.applyNavigationBarAppearance(29, attachedTarget, false));
        assertFalse(lastLight[0]);
        assertEquals(3, modernCalls.get());
        assertEquals(2, legacyCalls.get());

        WindowInsetsHelper.NavigationBarAppearanceTarget detachedTarget =
                new WindowInsetsHelper.NavigationBarAppearanceTarget() {
            @Override public boolean applyModern(boolean light) {
                modernCalls.incrementAndGet();
                lastLight[0] = light;
                return false;
            }

            @Override public void applyLegacy(boolean light) {
                fail("Legacy flag must not be called on API 30+");
            }
        };

        assertFalse(WindowInsetsHelper.applyNavigationBarAppearance(30, detachedTarget, true));
        assertTrue(lastLight[0]);
        assertFalse(WindowInsetsHelper.applyNavigationBarAppearance(37, detachedTarget, false));
        assertFalse(lastLight[0]);
        assertEquals(5, modernCalls.get());
        assertFalse(WindowInsetsHelper.applyNavigationBarAppearance(30, null, true));
        assertFalse(WindowInsetsHelper.applyNavigationBarAppearance(30, null, false));
    }

    @Test public void legacySystemBarColorsOnlyApplyBelowApi35() {
        assertTrue(WindowInsetsHelper.shouldApplyLegacySystemBarColors(26));
        assertTrue(WindowInsetsHelper.shouldApplyLegacySystemBarColors(29));
        assertTrue(WindowInsetsHelper.shouldApplyLegacySystemBarColors(30));
        assertTrue(WindowInsetsHelper.shouldApplyLegacySystemBarColors(34));
        assertFalse(WindowInsetsHelper.shouldApplyLegacySystemBarColors(35));
        assertFalse(WindowInsetsHelper.shouldApplyLegacySystemBarColors(36));
        assertFalse(WindowInsetsHelper.shouldApplyLegacySystemBarColors(37));
    }
}
