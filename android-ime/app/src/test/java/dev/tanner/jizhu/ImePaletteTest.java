package dev.tanner.jizhu;

import android.content.res.Configuration;

import org.junit.Test;

import static org.junit.Assert.*;

public class ImePaletteTest {
    private static final double WCAG_AA_NORMAL_TEXT = 4.5;

    @Test public void resolvesLightAndDarkFromUiMode() {
        assertFalse(ImePalette.isNightMode(Configuration.UI_MODE_NIGHT_NO));
        assertFalse(ImePalette.isNightMode(Configuration.UI_MODE_NIGHT_UNDEFINED));
        assertFalse(ImePalette.isNightMode(Configuration.UI_MODE_TYPE_NORMAL | Configuration.UI_MODE_NIGHT_NO));
        assertTrue(ImePalette.isNightMode(Configuration.UI_MODE_NIGHT_YES));
        assertTrue(ImePalette.isNightMode(Configuration.UI_MODE_TYPE_NORMAL | Configuration.UI_MODE_NIGHT_YES));

        assertSame(ImePalette.LIGHT, ImePalette.fromUiMode(Configuration.UI_MODE_NIGHT_NO));
        assertSame(ImePalette.LIGHT, ImePalette.fromUiMode(Configuration.UI_MODE_NIGHT_UNDEFINED));
        assertSame(ImePalette.DARK, ImePalette.fromUiMode(Configuration.UI_MODE_NIGHT_YES));
        assertSame(ImePalette.LIGHT, ImePalette.of(false));
        assertSame(ImePalette.DARK, ImePalette.of(true));
        assertFalse(ImePalette.LIGHT.night);
        assertTrue(ImePalette.DARK.night);
    }

    @Test public void lightPaletteMeetsWcagAaContrastOnAllTextAndIconPairs() {
        assertPaletteContrast("LIGHT", ImePalette.LIGHT);
    }

    @Test public void darkPaletteMeetsWcagAaContrastOnAllTextAndIconPairs() {
        assertPaletteContrast("DARK", ImePalette.DARK);
    }

    @Test public void textAndRippleHelpersMapSurfacesForBothPalettes() {
        assertEquals(ImePalette.LIGHT.onInk, ImePalette.LIGHT.textColorFor(ImePalette.LIGHT.ink));
        assertEquals(ImePalette.LIGHT.onGold, ImePalette.LIGHT.textColorFor(ImePalette.LIGHT.gold));
        assertEquals(ImePalette.LIGHT.onRose, ImePalette.LIGHT.textColorFor(ImePalette.LIGHT.rose));
        assertEquals(ImePalette.LIGHT.onShiftActive, ImePalette.LIGHT.textColorFor(ImePalette.LIGHT.shiftActive));
        assertEquals(ImePalette.LIGHT.text, ImePalette.LIGHT.textColorFor(ImePalette.LIGHT.key));
        assertEquals(ImePalette.LIGHT.text, ImePalette.LIGHT.textColorFor(ImePalette.LIGHT.action));
        assertEquals(ImePalette.LIGHT.ink, ImePalette.LIGHT.textColorFor(ImePalette.LIGHT.paper));
        assertEquals(ImePalette.LIGHT.ink, ImePalette.LIGHT.textColorFor(0));

        assertEquals(ImePalette.LIGHT.rippleLight, ImePalette.LIGHT.rippleColorFor(ImePalette.LIGHT.ink));
        assertEquals(ImePalette.LIGHT.rippleLight, ImePalette.LIGHT.rippleColorFor(ImePalette.LIGHT.shiftActive));
        assertEquals(ImePalette.LIGHT.rippleDark, ImePalette.LIGHT.rippleColorFor(ImePalette.LIGHT.key));
        assertEquals(ImePalette.LIGHT.rippleDark, ImePalette.LIGHT.rippleColorFor(0));

        assertEquals(ImePalette.DARK.onInk, ImePalette.DARK.textColorFor(ImePalette.DARK.ink));
        assertEquals(ImePalette.DARK.onGold, ImePalette.DARK.textColorFor(ImePalette.DARK.gold));
        assertEquals(ImePalette.DARK.onRose, ImePalette.DARK.textColorFor(ImePalette.DARK.rose));
        assertEquals(ImePalette.DARK.onShiftActive, ImePalette.DARK.textColorFor(ImePalette.DARK.shiftActive));
        assertEquals(ImePalette.DARK.text, ImePalette.DARK.textColorFor(ImePalette.DARK.key));
        assertEquals(ImePalette.DARK.text, ImePalette.DARK.textColorFor(ImePalette.DARK.action));
        assertEquals(ImePalette.DARK.ink, ImePalette.DARK.textColorFor(ImePalette.DARK.paper));
        assertEquals(ImePalette.DARK.ink, ImePalette.DARK.textColorFor(0));

        assertEquals(ImePalette.DARK.rippleDark, ImePalette.DARK.rippleColorFor(ImePalette.DARK.ink));
        assertEquals(ImePalette.DARK.rippleLight, ImePalette.DARK.rippleColorFor(ImePalette.DARK.key));
        assertEquals(ImePalette.DARK.rippleLight, ImePalette.DARK.rippleColorFor(ImePalette.DARK.action));
        assertEquals(ImePalette.DARK.rippleLight, ImePalette.DARK.rippleColorFor(0));
    }

    @Test public void gradientAccessorsReturnDefensiveCopies() {
        int[] lightGrad = ImePalette.LIGHT.rootGradient();
        lightGrad[0] = 0;
        assertEquals(0xfff5f9ff, ImePalette.LIGHT.rootGradient()[0]);

        int[] darkDream = ImePalette.DARK.dreamGradient();
        darkDream[0] = 0;
        assertEquals(0xff6d4aff, ImePalette.DARK.dreamGradient()[0]);
    }

    private static void assertPaletteContrast(String name, ImePalette palette) {
        int[] rootStops = palette.rootGradient();
        for (int i = 0; i < rootStops.length; i++) {
            int rootBg = rootStops[i];
            int keySurface = compositeOver(palette.key, rootBg);
            int actionSurface = compositeOver(palette.action, rootBg);
            int toolbarSurface = compositeOver(palette.toolbarButton, rootBg);
            int tabActiveSurface = compositeOver(palette.symbolTabActive, rootBg);

            assertContrast(name + " text on key[" + i + "]", palette.text, keySurface);
            assertContrast(name + " keyHint on key[" + i + "]", palette.keyHint, keySurface);
            assertContrast(name + " text on action[" + i + "]", palette.text, actionSurface);
            assertContrast(name + " langInactive on action[" + i + "]", palette.langInactive, actionSurface);
            assertContrast(name + " muted on root[" + i + "]", palette.muted, rootBg);
            assertContrast(name + " ink on root[" + i + "]", palette.ink, rootBg);
            assertContrast(name + " ink on toolbarButton[" + i + "]", palette.ink, toolbarSurface);
            assertContrast(name + " ink on symbolTabActive[" + i + "]", palette.ink, tabActiveSurface);
        }

        assertContrast(name + " onGold on gold", palette.onGold, palette.gold);
        assertContrast(name + " onRose on rose", palette.onRose, palette.rose);
        assertContrast(name + " onShiftActive on shiftActive", palette.onShiftActive, palette.shiftActive);
        assertContrast(name + " previewText on previewSurface", palette.previewText, palette.previewSurface);
        assertContrast(name + " onInk on ink", palette.onInk, palette.ink);
        assertContrast(name + " ink on paper", palette.ink, palette.paper);
        assertContrast(name + " muted on paper", palette.muted, palette.paper);
        assertContrast(name + " ink on activityBackground", palette.ink, palette.activityBackground);
        assertContrast(name + " muted on activityBackground", palette.muted, palette.activityBackground);
        assertContrast(name + " ink on fieldSurface", palette.ink, palette.fieldSurface);
        assertContrast(name + " muted on fieldSurface", palette.muted, palette.fieldSurface);

        int[] dreamStops = palette.dreamGradient();
        for (int i = 0; i < dreamStops.length; i++) {
            assertContrast(name + " onDream on dreamGradient[" + i + "]", palette.onDream, dreamStops[i]);
        }
    }

    private static void assertContrast(String label, int foreground, int background) {
        int fg = compositeOver(foreground, background);
        double ratio = contrastRatio(fg, background);
        assertTrue(label + " contrast " + String.format("%.2f", ratio) + ":1 is below " + WCAG_AA_NORMAL_TEXT + ":1",
                ratio >= WCAG_AA_NORMAL_TEXT);
    }

    static int compositeOver(int foreground, int background) {
        int fgA = (foreground >>> 24) & 0xff;
        if (fgA == 0xff) return foreground;
        double alpha = fgA / 255.0;
        int r = (int) Math.round(((foreground >>> 16) & 0xff) * alpha + ((background >>> 16) & 0xff) * (1.0 - alpha));
        int g = (int) Math.round(((foreground >>> 8) & 0xff) * alpha + ((background >>> 8) & 0xff) * (1.0 - alpha));
        int b = (int) Math.round((foreground & 0xff) * alpha + (background & 0xff) * (1.0 - alpha));
        return (0xff << 24) | (r << 16) | (g << 8) | b;
    }

    static double contrastRatio(int argb1, int argb2) {
        double l1 = relativeLuminance(argb1);
        double l2 = relativeLuminance(argb2);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static double relativeLuminance(int argb) {
        double r = linearize(((argb >>> 16) & 0xff) / 255.0);
        double g = linearize(((argb >>> 8) & 0xff) / 255.0);
        double b = linearize((argb & 0xff) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearize(double channel) {
        return channel <= 0.04045 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
    }
}
