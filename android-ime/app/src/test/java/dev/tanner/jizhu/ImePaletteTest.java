package dev.tanner.jizhu;

import android.content.pm.ActivityInfo;
import android.content.res.Configuration;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.io.File;
import java.util.Arrays;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;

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

        assertEquals(ImePalette.LIGHT.onInk, ImePalette.LIGHT.secondaryTextColorFor(ImePalette.LIGHT.ink));
        assertEquals(ImePalette.LIGHT.onShiftActive, ImePalette.LIGHT.secondaryTextColorFor(ImePalette.LIGHT.shiftActive));
        assertEquals(ImePalette.LIGHT.keyHint, ImePalette.LIGHT.secondaryTextColorFor(ImePalette.LIGHT.key));
        assertEquals(ImePalette.LIGHT.langInactive, ImePalette.LIGHT.secondaryTextColorFor(ImePalette.LIGHT.action));
        assertEquals(ImePalette.LIGHT.muted, ImePalette.LIGHT.secondaryTextColorFor(ImePalette.LIGHT.gold));
        assertEquals(ImePalette.LIGHT.muted, ImePalette.LIGHT.secondaryTextColorFor(ImePalette.LIGHT.rose));
        assertEquals(ImePalette.LIGHT.muted, ImePalette.LIGHT.secondaryTextColorFor(0));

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

        assertEquals(ImePalette.DARK.onInk, ImePalette.DARK.secondaryTextColorFor(ImePalette.DARK.ink));
        assertEquals(ImePalette.DARK.onShiftActive, ImePalette.DARK.secondaryTextColorFor(ImePalette.DARK.shiftActive));
        assertEquals(ImePalette.DARK.keyHint, ImePalette.DARK.secondaryTextColorFor(ImePalette.DARK.key));
        assertEquals(ImePalette.DARK.langInactive, ImePalette.DARK.secondaryTextColorFor(ImePalette.DARK.action));
        assertEquals(ImePalette.DARK.muted, ImePalette.DARK.secondaryTextColorFor(ImePalette.DARK.gold));
        assertEquals(ImePalette.DARK.muted, ImePalette.DARK.secondaryTextColorFor(ImePalette.DARK.rose));
        assertEquals(ImePalette.DARK.muted, ImePalette.DARK.secondaryTextColorFor(0));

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

    @Test public void methodXmlDeclaresUiModeConfigChangesAndPreservesActiveRimeCompositionOnThemeSwitch() throws Exception {
        // 1. Verify res/xml/method.xml declares android:configChanges including uiMode so Android 12-16+
        //    ImsConfigurationTracker does not invoke InputMethodService.resetStateForNewConfiguration().
        int declaredConfigChanges = parseDeclaredMethodConfigChanges();
        assertTrue("res/xml/method.xml must declare uiMode in android:configChanges",
                (declaredConfigChanges & ActivityInfo.CONFIG_UI_MODE) == ActivityInfo.CONFIG_UI_MODE);
        assertEquals(ImePalette.HANDLED_CONFIG_CHANGES, declaredConfigChanges);

        // 2. Verify config diff classification: only pure CONFIG_UI_MODE is treated as uiMode-only.
        assertTrue(ImePalette.isUiModeOnlyConfigDiff(ActivityInfo.CONFIG_UI_MODE));
        assertTrue(ImePalette.isHandledConfigDiff(ActivityInfo.CONFIG_UI_MODE, declaredConfigChanges));
        assertFalse(ImePalette.isUiModeOnlyConfigDiff(0));
        assertFalse(ImePalette.isUiModeOnlyConfigDiff(ActivityInfo.CONFIG_ORIENTATION));
        assertFalse(ImePalette.isUiModeOnlyConfigDiff(ActivityInfo.CONFIG_UI_MODE | ActivityInfo.CONFIG_ORIENTATION));
        assertFalse(ImePalette.isHandledConfigDiff(ActivityInfo.CONFIG_ORIENTATION, declaredConfigChanges));
        assertFalse(ImePalette.isHandledConfigDiff(
                ActivityInfo.CONFIG_UI_MODE | ActivityInfo.CONFIG_ORIENTATION, declaredConfigChanges));

        // 3. Regression: active normal Rime composition (no dictation recording or transcript) switching
        //    from light to dark (and back) on a uiMode-only configuration change.
        Rime.State activeComposition = new Rime.State(
                "ni", "ni", "", new String[]{"你", "泥"}, false, true, "", "chinese", "ni");
        assertTrue(activeComposition.active());
        boolean hasRecording = false;
        boolean hasTranscript = false;
        boolean directOnly = false;
        boolean policyChanged = false;
        boolean sameField = true;

        // API 31+ (Android 12-16+): ImsConfigurationTracker checks (diff & ~handledConfigChanges) == 0
        // and skips resetStateForNewConfiguration() / doStartInput(..., true) altogether.
        int uiModeOnlyDiff = ActivityInfo.CONFIG_UI_MODE;
        boolean frameworkResetsOnApi31Plus = !ImePalette.isHandledConfigDiff(uiModeOnlyDiff, declaredConfigChanges);
        assertFalse(frameworkResetsOnApi31Plus);
        ImePalette darkPalette = ImePalette.fromUiMode(Configuration.UI_MODE_TYPE_NORMAL | Configuration.UI_MODE_NIGHT_YES);
        assertSame(ImePalette.DARK, darkPalette);
        Rime.State afterApi31ThemeSwitch = frameworkResetsOnApi31Plus ? Rime.IDLE : activeComposition;
        assertTrue(afterApi31ThemeSwitch.active());
        assertEquals("ni", afterApi31ThemeSwitch.preedit());
        assertArrayEquals(new String[]{"你", "泥"}, afterApi31ThemeSwitch.words());

        // API 26-30 fallback: even when super.onConfigurationChanged synchronously invokes
        // onFinishInputView(false) and onStartInput(info, true), the uiMode-only guard preserves composition.
        boolean uiModeOnly = ImePalette.isUiModeOnlyConfigDiff(uiModeOnlyDiff);
        assertTrue(uiModeOnly);
        assertTrue(DictationState.shouldPreserveOnFinishInputView(uiModeOnly, false));
        assertTrue(DictationState.shouldPreserveOnUiModeConfigRestart(uiModeOnly, true, directOnly, policyChanged));
        ImePalette lightPalette = ImePalette.fromUiMode(Configuration.UI_MODE_TYPE_NORMAL | Configuration.UI_MODE_NIGHT_NO);
        assertSame(ImePalette.LIGHT, lightPalette);

        // 4. Non-uiMode configuration change, real field switch, or genuine non-config restartInput
        //    must still reset normal Rime composition.
        int combinedDiff = ActivityInfo.CONFIG_UI_MODE | ActivityInfo.CONFIG_ORIENTATION;
        assertFalse(ImePalette.isHandledConfigDiff(combinedDiff, declaredConfigChanges));
        assertFalse(DictationState.shouldPreserveOnUiModeConfigRestart(
                ImePalette.isUiModeOnlyConfigDiff(combinedDiff), true, directOnly, policyChanged));

        // Real field switch (restarting == false): resets composition.
        assertFalse(DictationState.shouldPreserveOnUiModeConfigRestart(false, false, directOnly, policyChanged));
        assertTrue(DictationState.shouldCancelOnStartInput(false, directOnly, false));

        // Genuine restartInput on same field without dictation (uiModeOnly == false): still clears composition.
        assertFalse(DictationState.shouldPreserveOnUiModeConfigRestart(false, true, directOnly, policyChanged));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(
                true, directOnly, sameField, hasRecording, hasTranscript, policyChanged));
    }

    private static int parseDeclaredMethodConfigChanges() throws Exception {
        File methodXml = new File("src/main/res/xml/method.xml");
        if (!methodXml.isFile()) {
            methodXml = new File("android-ime/app/src/main/res/xml/method.xml");
        }
        assertTrue("Expected method.xml at " + methodXml.getPath(), methodXml.isFile());
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document doc = factory.newDocumentBuilder().parse(methodXml);
        Element root = doc.getDocumentElement();
        assertEquals("input-method", root.getTagName());
        String raw = root.getAttributeNS("http://schemas.android.com/apk/res/android", "configChanges");
        assertNotNull(raw);
        List<String> flags = Arrays.stream(raw.split("\\|"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        int mask = 0;
        for (String flag : flags) {
            if ("uiMode".equals(flag)) {
                mask |= ActivityInfo.CONFIG_UI_MODE;
            } else {
                fail("Unexpected configChanges flag in method.xml: " + flag);
            }
        }
        return mask;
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
            assertContrast(name + " secondary(0) on root[" + i + "]", palette.secondaryTextColorFor(0), rootBg);
            assertContrast(name + " ink on root[" + i + "]", palette.ink, rootBg);
            assertContrast(name + " ink on toolbarButton[" + i + "]", palette.ink, toolbarSurface);
            assertContrast(name + " ink on symbolTabActive[" + i + "]", palette.ink, tabActiveSurface);
        }

        assertContrast(name + " onGold on gold", palette.onGold, palette.gold);
        assertContrast(name + " secondary(gold) on gold", palette.secondaryTextColorFor(palette.gold), palette.gold);
        assertContrast(name + " onRose on rose", palette.onRose, palette.rose);
        assertContrast(name + " secondary(rose) on rose", palette.secondaryTextColorFor(palette.rose), palette.rose);
        assertContrast(name + " onShiftActive on shiftActive", palette.onShiftActive, palette.shiftActive);
        assertContrast(name + " previewText on previewSurface", palette.previewText, palette.previewSurface);
        assertContrast(name + " onInk on ink", palette.onInk, palette.ink);
        assertContrast(name + " ink on paper", palette.ink, palette.paper);
        assertContrast(name + " muted on paper", palette.muted, palette.paper);
        assertContrast(name + " ink on activityBackground", palette.ink, palette.activityBackground);
        assertContrast(name + " muted on activityBackground", palette.muted, palette.activityBackground);
        assertContrast(name + " ink on fieldSurface", palette.ink, palette.fieldSurface);
        assertContrast(name + " muted on fieldSurface", palette.muted, palette.fieldSurface);
        assertContrast(name + " statusSuccess on paper", palette.statusSuccess, palette.paper);
        assertContrast(name + " statusWarn on paper", palette.statusWarn, palette.paper);
        assertContrast(name + " statusWarn on statusWarnBg", palette.statusWarn, palette.statusWarnBg);
        assertContrast(name + " muted on statusWarnBg", palette.muted, palette.statusWarnBg);
        assertContrast(name + " statusError on paper", palette.statusError, palette.paper);
        assertContrast(name + " statusError on statusErrorBg", palette.statusError, palette.statusErrorBg);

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
