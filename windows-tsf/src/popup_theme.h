#pragma once

#include <cstdint>

namespace jizhu {

struct PopupColor {
    std::uint8_t a = 255;
    std::uint8_t r = 0;
    std::uint8_t g = 0;
    std::uint8_t b = 0;

    bool operator==(const PopupColor&) const = default;
};

constexpr PopupColor popupColorFromColorRef(std::uint32_t colorRef, std::uint8_t alpha = 255) {
    return {
        alpha,
        static_cast<std::uint8_t>(colorRef & 0xFFu),
        static_cast<std::uint8_t>((colorRef >> 8u) & 0xFFu),
        static_cast<std::uint8_t>((colorRef >> 16u) & 0xFFu),
    };
}

enum class PopupThemeMode {
    light,
    dark,
    highContrast,
};

struct HighContrastColors {
    std::uint32_t window = 0x00000000u;         // COLOR_WINDOW
    std::uint32_t windowText = 0x00FFFFFFu;     // COLOR_WINDOWTEXT
    std::uint32_t windowFrame = 0x00FFFFFFu;    // COLOR_WINDOWFRAME
    std::uint32_t highlight = 0x00FFFF00u;      // COLOR_HIGHLIGHT
    std::uint32_t highlightText = 0x00000000u;  // COLOR_HIGHLIGHTTEXT
    std::uint32_t grayText = 0x0000FF00u;       // COLOR_GRAYTEXT
    std::uint32_t hotlight = 0x0000FFFFu;       // COLOR_HOTLIGHT
};

struct PopupThemeQuery {
    bool highContrast = false;
    bool hasAppsUseLightTheme = false;
    bool appsUseLightTheme = true;
    HighContrastColors highContrastColors{};
};

enum class PopupBorderStyle {
    none,
    solid,
    dashed,
};

struct PopupItemVisual {
    PopupColor fill{};
    bool hasFill = false;
    PopupColor border{};
    PopupBorderStyle borderStyle = PopupBorderStyle::none;
    float borderWidth = 0.0f;
    PopupColor text{};
    PopupColor digit{};
    bool underline = false;

    bool operator==(const PopupItemVisual&) const = default;
};

struct PopupTheme {
    PopupThemeMode mode = PopupThemeMode::light;
    PopupColor cardFill{};
    PopupColor cardBorder{};
    PopupColor shadowColor{};
    bool drawShadow = true;
    PopupColor ink{};
    PopupColor muted{};
    PopupColor accent{};
    PopupColor caret{};
    PopupColor arrowEnabled{};
    PopupColor arrowDisabled{};
    PopupColor arrowHover{};
    PopupColor hoverFill{};
    PopupColor hoverInk{};
    PopupColor hoverDigit{};
    PopupColor hoverBorder{};
    PopupBorderStyle hoverBorderStyle = PopupBorderStyle::none;
    bool hoverUnderline = false;
    PopupColor selectedFill{};
    PopupColor selectedInk{};
    PopupColor selectedDigit{};
    PopupColor selectedBorder{};
    PopupBorderStyle selectedBorderStyle = PopupBorderStyle::none;

    bool operator==(const PopupTheme&) const = default;
};

constexpr PopupTheme lightPopupTheme() {
    return {
        /*mode=*/PopupThemeMode::light,
        /*cardFill=*/{255, 255, 253, 249},       // #FFFDF9
        /*cardBorder=*/{255, 226, 218, 206},     // #E2DACE
        /*shadowColor=*/{255, 54, 38, 24},       // warm shadow RGB
        /*drawShadow=*/true,
        /*ink=*/{255, 47, 39, 36},               // #2F2724
        /*muted=*/{255, 126, 114, 103},          // #7E7267
        /*accent=*/{255, 133, 82, 19},           // #855213
        /*caret=*/{255, 192, 124, 26},           // #C07C1A
        /*arrowEnabled=*/{255, 108, 91, 75},     // #6C5B4B
        /*arrowDisabled=*/{255, 212, 204, 194},  // #D4CCC2
        /*arrowHover=*/{255, 108, 91, 75},       // #6C5B4B
        /*hoverFill=*/{255, 251, 238, 214},      // #FBEED6
        /*hoverInk=*/{255, 47, 39, 36},          // #2F2724
        /*hoverDigit=*/{255, 133, 82, 19},       // #855213
        /*hoverBorder=*/{0, 0, 0, 0},
        /*hoverBorderStyle=*/PopupBorderStyle::none,
        /*hoverUnderline=*/false,
        /*selectedFill=*/{255, 255, 228, 167},   // #FFE4A7
        /*selectedInk=*/{255, 47, 39, 36},       // #2F2724
        /*selectedDigit=*/{255, 133, 82, 19},    // #855213
        /*selectedBorder=*/{0, 0, 0, 0},
        /*selectedBorderStyle=*/PopupBorderStyle::none,
    };
}

constexpr PopupTheme darkPopupTheme() {
    return {
        /*mode=*/PopupThemeMode::dark,
        /*cardFill=*/{255, 31, 28, 26},         // #1F1C1A
        /*cardBorder=*/{255, 90, 82, 76},       // #5A524C
        /*shadowColor=*/{255, 0, 0, 0},         // dark shadow RGB
        /*drawShadow=*/true,
        /*ink=*/{255, 245, 239, 230},           // #F5EFE6
        /*muted=*/{255, 181, 170, 160},         // #B5AAA0
        /*accent=*/{255, 242, 184, 87},         // #F2B857
        /*caret=*/{255, 242, 184, 87},          // #F2B857
        /*arrowEnabled=*/{255, 214, 204, 194},  // #D6CCC2
        /*arrowDisabled=*/{255, 102, 94, 87},   // #665E57
        /*arrowHover=*/{255, 214, 204, 194},    // #D6CCC2
        /*hoverFill=*/{255, 51, 44, 38},        // #332C26
        /*hoverInk=*/{255, 245, 239, 230},      // #F5EFE6
        /*hoverDigit=*/{255, 242, 184, 87},     // #F2B857
        /*hoverBorder=*/{0, 0, 0, 0},
        /*hoverBorderStyle=*/PopupBorderStyle::none,
        /*hoverUnderline=*/false,
        /*selectedFill=*/{255, 74, 56, 24},     // #4A3818
        /*selectedInk=*/{255, 245, 239, 230},   // #F5EFE6
        /*selectedDigit=*/{255, 242, 184, 87},  // #F2B857
        /*selectedBorder=*/{0, 0, 0, 0},
        /*selectedBorderStyle=*/PopupBorderStyle::none,
    };
}

constexpr PopupTheme highContrastPopupTheme(const HighContrastColors& colors) {
    const PopupColor window = popupColorFromColorRef(colors.window);
    const PopupColor windowText = popupColorFromColorRef(colors.windowText);
    const PopupColor windowFrame = popupColorFromColorRef(colors.windowFrame);
    const PopupColor highlight = popupColorFromColorRef(colors.highlight);
    const PopupColor highlightText = popupColorFromColorRef(colors.highlightText);
    const PopupColor grayText = popupColorFromColorRef(colors.grayText);
    const PopupColor hotlight = popupColorFromColorRef(colors.hotlight);
    return {
        /*mode=*/PopupThemeMode::highContrast,
        /*cardFill=*/window,
        /*cardBorder=*/windowFrame,
        /*shadowColor=*/{0, 0, 0, 0},
        /*drawShadow=*/false,
        /*ink=*/windowText,
        /*muted=*/grayText,
        /*accent=*/hotlight,
        /*caret=*/windowText,
        /*arrowEnabled=*/windowText,
        /*arrowDisabled=*/grayText,
        /*arrowHover=*/windowText,
        /*hoverFill=*/window,
        /*hoverInk=*/windowText,
        /*hoverDigit=*/windowText,
        /*hoverBorder=*/windowText,
        /*hoverBorderStyle=*/PopupBorderStyle::dashed,
        /*hoverUnderline=*/true,
        /*selectedFill=*/highlight,
        /*selectedInk=*/highlightText,
        /*selectedDigit=*/highlightText,
        /*selectedBorder=*/windowFrame,
        /*selectedBorderStyle=*/PopupBorderStyle::solid,
    };
}

constexpr PopupItemVisual resolveCandidateVisual(const PopupTheme& theme, bool selected, bool hovered) {
    if (selected) {
        const bool hasBorder = theme.selectedBorderStyle != PopupBorderStyle::none;
        return {
            /*fill=*/theme.selectedFill,
            /*hasFill=*/true,
            /*border=*/hasBorder ? theme.selectedBorder : PopupColor{0, 0, 0, 0},
            /*borderStyle=*/theme.selectedBorderStyle,
            /*borderWidth=*/hasBorder ? 2.0f : 0.0f,
            /*text=*/theme.selectedInk,
            /*digit=*/theme.selectedDigit,
            /*underline=*/hovered && theme.hoverUnderline,
        };
    }
    if (hovered) {
        const bool hasBorder = theme.hoverBorderStyle != PopupBorderStyle::none;
        return {
            /*fill=*/theme.hoverFill,
            /*hasFill=*/true,
            /*border=*/hasBorder ? theme.hoverBorder : PopupColor{0, 0, 0, 0},
            /*borderStyle=*/theme.hoverBorderStyle,
            /*borderWidth=*/hasBorder ? 2.0f : 0.0f,
            /*text=*/theme.hoverInk,
            /*digit=*/theme.hoverDigit,
            /*underline=*/theme.hoverUnderline,
        };
    }
    return {
        /*fill=*/theme.cardFill,
        /*hasFill=*/false,
        /*border=*/{0, 0, 0, 0},
        /*borderStyle=*/PopupBorderStyle::none,
        /*borderWidth=*/0.0f,
        /*text=*/theme.ink,
        /*digit=*/theme.muted,
        /*underline=*/false,
    };
}

constexpr PopupThemeMode resolvePopupThemeMode(bool highContrast, bool hasAppsUseLightTheme,
                                               bool appsUseLightTheme) {
    if (highContrast) return PopupThemeMode::highContrast;
    if (hasAppsUseLightTheme && !appsUseLightTheme) return PopupThemeMode::dark;
    return PopupThemeMode::light;
}

constexpr PopupTheme resolvePopupTheme(const PopupThemeQuery& query) {
    switch (resolvePopupThemeMode(query.highContrast, query.hasAppsUseLightTheme, query.appsUseLightTheme)) {
        case PopupThemeMode::highContrast:
            return highContrastPopupTheme(query.highContrastColors);
        case PopupThemeMode::dark:
            return darkPopupTheme();
        case PopupThemeMode::light:
        default:
            return lightPopupTheme();
    }
}

}  // namespace jizhu
