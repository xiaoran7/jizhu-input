#include "popup_theme.h"

#include <algorithm>
#include <cassert>
#include <cmath>
#include <iostream>

namespace {

double linearizeChannel(std::uint8_t value) {
    const double srgb = static_cast<double>(value) / 255.0;
    return srgb <= 0.04045 ? srgb / 12.92 : std::pow((srgb + 0.055) / 1.055, 2.4);
}

double relativeLuminance(jizhu::PopupColor color) {
    return 0.2126 * linearizeChannel(color.r) + 0.7152 * linearizeChannel(color.g) +
           0.0722 * linearizeChannel(color.b);
}

double contrastRatio(jizhu::PopupColor a, jizhu::PopupColor b) {
    const double la = relativeLuminance(a);
    const double lb = relativeLuminance(b);
    const double lighter = std::max(la, lb);
    const double darker = std::min(la, lb);
    return (lighter + 0.05) / (darker + 0.05);
}

void testModePrecedenceAndFallback() {
    using jizhu::PopupThemeMode;

    // High Contrast always takes precedence over Light, Dark, and missing registry preference.
    assert(jizhu::resolvePopupThemeMode(true, true, true) == PopupThemeMode::highContrast);
    assert(jizhu::resolvePopupThemeMode(true, true, false) == PopupThemeMode::highContrast);
    assert(jizhu::resolvePopupThemeMode(true, false, false) == PopupThemeMode::highContrast);

    // Missing/unreadable AppsUseLightTheme falls back to Light even if the bool is false.
    assert(jizhu::resolvePopupThemeMode(false, false, false) == PopupThemeMode::light);
    assert(jizhu::resolvePopupThemeMode(false, false, true) == PopupThemeMode::light);

    // Explicit registry preference selects Dark (0) or Light (non-zero).
    assert(jizhu::resolvePopupThemeMode(false, true, false) == PopupThemeMode::dark);
    assert(jizhu::resolvePopupThemeMode(false, true, true) == PopupThemeMode::light);

    const jizhu::PopupTheme fallback = jizhu::resolvePopupTheme({
        /*highContrast=*/false,
        /*hasAppsUseLightTheme=*/false,
        /*appsUseLightTheme=*/false,
        {},
    });
    assert(fallback == jizhu::lightPopupTheme());

    const jizhu::PopupTheme dark = jizhu::resolvePopupTheme({
        /*highContrast=*/false,
        /*hasAppsUseLightTheme=*/true,
        /*appsUseLightTheme=*/false,
        {},
    });
    assert(dark == jizhu::darkPopupTheme());
}

void testColorRefConversion() {
    // Windows COLORREF uses 0x00BBGGRR byte order.
    const jizhu::PopupColor converted = jizhu::popupColorFromColorRef(0x00345678u);
    assert(converted.a == 255);
    assert(converted.r == 0x78);
    assert(converted.g == 0x56);
    assert(converted.b == 0x34);

    const jizhu::PopupColor withAlpha = jizhu::popupColorFromColorRef(0x00AABBCCu, 128);
    assert(withAlpha.a == 128);
    assert(withAlpha.r == 0xCC);
    assert(withAlpha.g == 0xBB);
    assert(withAlpha.b == 0xAA);
}

void testHighContrastPaletteMapping() {
    // High Contrast Black-like system colors (COLORREF = 0x00BBGGRR).
    const jizhu::HighContrastColors hcBlack{
        /*window=*/0x00000000u,         // #000000
        /*windowText=*/0x00FFFFFFu,     // #FFFFFF
        /*windowFrame=*/0x00FFFFFFu,    // #FFFFFF
        /*highlight=*/0x00FFFF00u,      // #00FFFF (cyan)
        /*highlightText=*/0x00000000u,  // #000000
        /*grayText=*/0x0000FF00u,       // #00FF00
        /*hotlight=*/0x0000FFFFu,       // #FFFF00 (yellow)
    };
    const jizhu::PopupTheme theme = jizhu::resolvePopupTheme({
        /*highContrast=*/true,
        /*hasAppsUseLightTheme=*/true,
        /*appsUseLightTheme=*/false,
        hcBlack,
    });
    assert(theme.mode == jizhu::PopupThemeMode::highContrast);
    assert(!theme.drawShadow);
    assert((theme.cardFill == jizhu::PopupColor{255, 0x00, 0x00, 0x00}));
    assert((theme.cardBorder == jizhu::PopupColor{255, 0xFF, 0xFF, 0xFF}));
    assert((theme.ink == jizhu::PopupColor{255, 0xFF, 0xFF, 0xFF}));
    assert((theme.muted == jizhu::PopupColor{255, 0x00, 0xFF, 0x00}));
    assert((theme.accent == jizhu::PopupColor{255, 0xFF, 0xFF, 0x00}));
    assert((theme.caret == jizhu::PopupColor{255, 0xFF, 0xFF, 0xFF}));
    assert((theme.arrowEnabled == jizhu::PopupColor{255, 0xFF, 0xFF, 0xFF}));
    assert((theme.arrowDisabled == jizhu::PopupColor{255, 0x00, 0xFF, 0x00}));
    assert((theme.selectedFill == jizhu::PopupColor{255, 0x00, 0xFF, 0xFF}));
    assert((theme.selectedInk == jizhu::PopupColor{255, 0x00, 0x00, 0x00}));
    assert((theme.selectedDigit == jizhu::PopupColor{255, 0x00, 0x00, 0x00}));
    assert((theme.selectedBorder == jizhu::PopupColor{255, 0xFF, 0xFF, 0xFF}));
    assert(theme.selectedBorderStyle == jizhu::PopupBorderStyle::solid);
    assert((theme.hoverFill == jizhu::PopupColor{255, 0x00, 0x00, 0x00}));
    assert((theme.hoverInk == jizhu::PopupColor{255, 0xFF, 0xFF, 0xFF}));
    assert((theme.hoverDigit == jizhu::PopupColor{255, 0xFF, 0xFF, 0xFF}));
    assert((theme.hoverBorder == jizhu::PopupColor{255, 0xFF, 0xFF, 0xFF}));
    assert(theme.hoverBorderStyle == jizhu::PopupBorderStyle::dashed);
    assert(theme.hoverUnderline);
    assert(theme.arrowHover == theme.hoverInk);

    // Selected text/digits on COLOR_HIGHLIGHT and hovered text/digits/border/arrow on COLOR_WINDOW
    // must each maintain strong contrast using OS-guaranteed pairs.
    assert(contrastRatio(theme.selectedInk, theme.selectedFill) >= 4.5);
    assert(contrastRatio(theme.selectedDigit, theme.selectedFill) >= 4.5);
    assert(contrastRatio(theme.hoverInk, theme.hoverFill) >= 4.5);
    assert(contrastRatio(theme.hoverDigit, theme.hoverFill) >= 4.5);
    assert(contrastRatio(theme.hoverBorder, theme.hoverFill) >= 3.0);
    assert(contrastRatio(theme.arrowHover, theme.hoverFill) >= 3.0);
    assert(contrastRatio(theme.cardBorder, theme.cardFill) >= 3.0);
}

void testDistinctSelectedAndHoveredCandidates() {
    using jizhu::PopupBorderStyle;
    using jizhu::PopupItemVisual;
    using jizhu::resolveCandidateVisual;

    auto verifyMode = [](const jizhu::PopupTheme& theme, bool expectNonColorDistinction) {
        // Simulate candidate 1 keyboard-selected (view.highlighted == 0) while mouse hovers candidate 2.
        const PopupItemVisual selectedOnly = resolveCandidateVisual(theme, /*selected=*/true, /*hovered=*/false);
        const PopupItemVisual hoveredOnly = resolveCandidateVisual(theme, /*selected=*/false, /*hovered=*/true);
        const PopupItemVisual normal = resolveCandidateVisual(theme, /*selected=*/false, /*hovered=*/false);
        const PopupItemVisual selectedAndHovered =
            resolveCandidateVisual(theme, /*selected=*/true, /*hovered=*/true);

        assert(selectedOnly != hoveredOnly);
        assert(selectedOnly != normal);
        assert(hoveredOnly != normal);
        assert(selectedAndHovered != hoveredOnly);
        assert(selectedAndHovered != normal);

        // Keyboard selection must retain its selected fill/text even when also hovered.
        assert(selectedAndHovered.fill == selectedOnly.fill);
        assert(selectedAndHovered.text == selectedOnly.text);
        assert(selectedAndHovered.digit == selectedOnly.digit);
        assert(selectedAndHovered.borderStyle == selectedOnly.borderStyle);

        if (expectNonColorDistinction) {
            assert(selectedOnly.borderStyle == PopupBorderStyle::solid);
            assert(selectedOnly.borderWidth > 0.0f);
            assert(!selectedOnly.underline);
            assert(hoveredOnly.borderStyle == PopupBorderStyle::dashed);
            assert(hoveredOnly.borderWidth > 0.0f);
            assert(hoveredOnly.underline);
            assert(selectedOnly.borderStyle != hoveredOnly.borderStyle);
            assert(selectedAndHovered.underline);
        }
    };

    verifyMode(jizhu::lightPopupTheme(), /*expectNonColorDistinction=*/false);
    verifyMode(jizhu::darkPopupTheme(), /*expectNonColorDistinction=*/false);

    // High Contrast Black-like system colors.
    const jizhu::PopupTheme hcBlack = jizhu::highContrastPopupTheme({
        /*window=*/0x00000000u,
        /*windowText=*/0x00FFFFFFu,
        /*windowFrame=*/0x00FFFFFFu,
        /*highlight=*/0x00FFFF00u,
        /*highlightText=*/0x00000000u,
        /*grayText=*/0x0000FF00u,
        /*hotlight=*/0x0000FFFFu,
    });
    verifyMode(hcBlack, /*expectNonColorDistinction=*/true);

    // Pathological custom High Contrast theme where highlight/highlightText match window/windowText:
    // non-color border style (solid vs dashed) and hover underline must still distinguish the two items.
    const jizhu::PopupTheme hcIdenticalColors = jizhu::highContrastPopupTheme({
        /*window=*/0x00000000u,
        /*windowText=*/0x00FFFFFFu,
        /*windowFrame=*/0x00FFFFFFu,
        /*highlight=*/0x00000000u,
        /*highlightText=*/0x00FFFFFFu,
        /*grayText=*/0x0000FF00u,
        /*hotlight=*/0x00FFFFFFu,
    });
    verifyMode(hcIdenticalColors, /*expectNonColorDistinction=*/true);
}

void testLightPaletteWcagContrast() {
    const jizhu::PopupTheme light = jizhu::lightPopupTheme();
    assert(light.mode == jizhu::PopupThemeMode::light);
    assert(light.drawShadow);

    const double cardLum = relativeLuminance(light.cardFill);
    assert(std::abs(cardLum - 0.9835) < 0.001);

    // WCAG 2.2 AA normal text >= 4.5:1
    assert(contrastRatio(light.ink, light.cardFill) >= 4.5);
    assert(contrastRatio(light.muted, light.cardFill) >= 4.5);
    assert(contrastRatio(light.accent, light.cardFill) >= 4.5);
    assert(contrastRatio(light.hoverInk, light.hoverFill) >= 4.5);
    assert(contrastRatio(light.hoverDigit, light.hoverFill) >= 4.5);
    assert(contrastRatio(light.selectedInk, light.selectedFill) >= 4.5);
    assert(contrastRatio(light.selectedDigit, light.selectedFill) >= 4.5);

    // WCAG 2.2 AA non-text UI indicators >= 3.0:1
    assert(contrastRatio(light.caret, light.cardFill) >= 3.0);
    assert(contrastRatio(light.arrowEnabled, light.cardFill) >= 3.0);
    assert(contrastRatio(light.arrowHover, light.hoverFill) >= 3.0);
}

void testDarkPaletteWcagContrast() {
    const jizhu::PopupTheme dark = jizhu::darkPopupTheme();
    assert(dark.mode == jizhu::PopupThemeMode::dark);
    assert(dark.drawShadow);

    const double cardLum = relativeLuminance(dark.cardFill);
    assert(std::abs(cardLum - 0.0120) < 0.001);

    // WCAG 2.2 AA normal text >= 4.5:1
    assert(contrastRatio(dark.ink, dark.cardFill) >= 14.0);
    assert(contrastRatio(dark.muted, dark.cardFill) >= 7.0);
    assert(contrastRatio(dark.accent, dark.cardFill) >= 9.0);
    assert(contrastRatio(dark.hoverInk, dark.hoverFill) >= 11.5);
    assert(contrastRatio(dark.hoverDigit, dark.hoverFill) >= 7.5);
    assert(contrastRatio(dark.selectedInk, dark.selectedFill) >= 9.5);
    assert(contrastRatio(dark.selectedDigit, dark.selectedFill) >= 6.0);

    // WCAG 2.2 AA non-text UI indicators >= 3.0:1
    assert(contrastRatio(dark.caret, dark.cardFill) >= 9.0);
    assert(contrastRatio(dark.arrowEnabled, dark.cardFill) >= 10.0);
    assert(contrastRatio(dark.arrowHover, dark.hoverFill) >= 8.0);
}

}  // namespace

int main() {
    testModePrecedenceAndFallback();
    testColorRefConversion();
    testHighContrastPaletteMapping();
    testDistinctSelectedAndHoveredCandidates();
    testLightPaletteWcagContrast();
    testDarkPaletteWcagContrast();
    std::cout << "Popup theme tests passed\n";
    return 0;
}
