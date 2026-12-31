#pragma once

#include <algorithm>

namespace jizhu {

struct LayoutRect {
    long left = 0;
    long top = 0;
    long right = 0;
    long bottom = 0;
    constexpr bool operator==(const LayoutRect&) const noexcept = default;
};

struct LayoutPoint {
    long x = 0;
    long y = 0;
};

inline bool validCaretRect(LayoutRect rect) {
    return rect.right >= rect.left && rect.bottom > rect.top;
}

inline bool validAreaRect(LayoutRect rect) {
    return rect.right > rect.left && rect.bottom > rect.top;
}

inline LayoutRect clampRect(LayoutRect rect, LayoutRect work) {
    return {
        std::clamp(rect.left, work.left, work.right),
        std::clamp(rect.top, work.top, work.bottom),
        std::clamp(rect.right, work.left, work.right),
        std::clamp(rect.bottom, work.top, work.bottom),
    };
}

inline LayoutPoint clampPoint(LayoutPoint point, LayoutRect work) {
    return {
        std::clamp(point.x, work.left, work.right),
        std::clamp(point.y, work.top, work.bottom),
    };
}

inline bool rectsIntersect(LayoutRect a, LayoutRect b) {
    return a.left <= b.right && a.right >= b.left && a.top <= b.bottom && a.bottom >= b.top;
}

inline bool pointInRect(LayoutPoint point, LayoutRect rect) {
    return point.x >= rect.left && point.x <= rect.right && point.y >= rect.top && point.y <= rect.bottom;
}

inline bool isLocalScreenExt(LayoutRect screenExt, LayoutRect windowRect) {
    if (!validAreaRect(screenExt)) return false;
    const long long sw = static_cast<long long>(screenExt.right) - screenExt.left;
    const long long sh = static_cast<long long>(screenExt.bottom) - screenExt.top;
    if (validAreaRect(windowRect)) {
        const long long ww = static_cast<long long>(windowRect.right) - windowRect.left;
        const long long wh = static_cast<long long>(windowRect.bottom) - windowRect.top;
        return !(sw * 10 >= ww * 8 && sh * 10 >= wh * 6);
    }
    return !(sw >= 800 && sh >= 500);
}

inline unsigned resolveDpi(unsigned fieldDpi, unsigned monitorDpi, unsigned popupDpi, bool perMonitorAware) {
    unsigned dpi = fieldDpi ? fieldDpi : ((perMonitorAware && monitorDpi) ? monitorDpi : popupDpi);
    return dpi >= 96u ? dpi : 96u;
}

inline float dpiScale(unsigned dpi) {
    return static_cast<float>(dpi >= 96u ? dpi : 96u) / 96.f;
}

inline int popupLayoutLimit(LayoutRect work, float scale, int shadow) {
    const float safeScale = scale >= 1.f ? scale : 1.f;
    const int width = static_cast<int>((work.right - work.left) / safeScale) - 2 * shadow;
    return std::max(1, std::min(820, width));
}

struct PopupHeaderMetrics {
    int headingWidth = 0;
    int helpWidth = 0;
    int inputWidth = 0;
    int noteWidth = 0;
    bool hasNote = false;
    int padding = 0;
    int arrows = 0;
    int limit = 0;
};

struct PopupHeaderLayout {
    bool inlineNote = false;
    int width = 0;
};

inline PopupHeaderLayout computePopupHeaderLayout(const PopupHeaderMetrics& metrics) {
    const int available = metrics.limit - 2 * metrics.padding;
    const int maxInputWidth = available - metrics.arrows - 6;
    const bool inlineNote = metrics.hasNote && metrics.inputWidth + 20 + metrics.noteWidth <= maxInputWidth;
    int width = 2 * metrics.padding +
                std::max({metrics.headingWidth, metrics.helpWidth, metrics.inputWidth + metrics.arrows + 6});
    if (inlineNote) {
        width = std::max(width, 2 * metrics.padding + metrics.inputWidth + 20 + metrics.noteWidth + metrics.arrows);
    } else if (metrics.hasNote) {
        const int wrappedWidth = std::min(metrics.limit, 2 * metrics.padding + metrics.noteWidth + 2);
        width = std::max(width, wrappedWidth);
    }
    return {inlineNote, width};
}

struct AnchorInput {
    LayoutRect tsfCaret{};
    bool tsfCaretClipped = false;
    LayoutRect win32Caret{};
    bool hasLastAnchor = false;
    LayoutPoint lastAnchor{};
    LayoutRect screenExt{};
    LayoutRect windowRect{};
    bool hasCursorPos = false;
    LayoutPoint cursorPos{};
};

enum class AnchorSource {
    caret,
    lastAnchor,
    editorBounds,
    cursor,
    workArea,
};

struct AnchorProbe {
    AnchorSource source = AnchorSource::workArea;
    LayoutRect bounds{};
    LayoutPoint point{};
    bool hasProbePoint = false;
    bool lockMonitorToHost = false;
    bool hasClampBounds = false;
    LayoutRect clampBounds{};
};

inline AnchorProbe selectAnchorProbe(const AnchorInput& input) {
    if (validCaretRect(input.tsfCaret)) {
        const bool lockToHost = input.tsfCaretClipped;
        const bool clampToScreen = input.tsfCaretClipped && validAreaRect(input.screenExt);
        return {
            AnchorSource::caret,
            input.tsfCaret,
            {input.tsfCaret.left, input.tsfCaret.bottom},
            true,
            lockToHost,
            clampToScreen,
            clampToScreen ? input.screenExt : LayoutRect{},
        };
    }
    if (validCaretRect(input.win32Caret)) {
        return {AnchorSource::caret, input.win32Caret, {input.win32Caret.left, input.win32Caret.bottom}, true};
    }
    if (input.hasLastAnchor) {
        return {AnchorSource::lastAnchor, {}, input.lastAnchor, true};
    }
    if (isLocalScreenExt(input.screenExt, input.windowRect)) {
        return {AnchorSource::editorBounds, input.screenExt, {input.screenExt.left, input.screenExt.bottom}, true};
    }
    if (input.hasCursorPos && (!validAreaRect(input.windowRect) || pointInRect(input.cursorPos, input.windowRect))) {
        return {AnchorSource::cursor, {}, input.cursorPos, true};
    }
    if (validAreaRect(input.screenExt)) {
        return {AnchorSource::editorBounds, input.screenExt, {input.screenExt.left, input.screenExt.bottom}, true};
    }
    if (validAreaRect(input.windowRect)) {
        return {AnchorSource::editorBounds, input.windowRect, {input.windowRect.left, input.windowRect.bottom}, true};
    }
    return {AnchorSource::workArea, {}, {}, false};
}

struct ResolvedAnchor {
    AnchorSource source = AnchorSource::workArea;
    LayoutPoint anchor{};
    long caretHeight = 0;
    bool rememberAnchor = false;
};

inline ResolvedAnchor resolveAnchorInWorkArea(const AnchorProbe& probe, LayoutRect work) {
    switch (probe.source) {
        case AnchorSource::caret: {
            const LayoutRect constrained = probe.hasClampBounds ? clampRect(probe.bounds, probe.clampBounds) : probe.bounds;
            const LayoutRect clamped = clampRect(constrained, work);
            const long rawHeight = probe.bounds.bottom - probe.bounds.top;
            const long clampedHeight = clamped.bottom - clamped.top;
            const long workHeight = std::max(0L, work.bottom - work.top);
            const long height = clampedHeight > 0 ? clampedHeight : std::min(rawHeight, workHeight);
            return {AnchorSource::caret, {clamped.left, clamped.bottom}, height, true};
        }
        case AnchorSource::lastAnchor:
            return {AnchorSource::lastAnchor, clampPoint(probe.point, work), 0, false};
        case AnchorSource::cursor:
            return {AnchorSource::cursor, clampPoint(probe.point, work), 0, true};
        case AnchorSource::editorBounds: {
            const LayoutRect clamped = clampRect(probe.bounds, work);
            return {AnchorSource::editorBounds, {clamped.left, clamped.bottom}, 0, false};
        }
        case AnchorSource::workArea:
        default:
            return {AnchorSource::workArea, {work.left, work.top}, 0, false};
    }
}

inline LayoutPoint computePopupOrigin(LayoutPoint anchor, long caretHeight, long width, long height,
                                      LayoutRect work, float scale, int shadow) {
    const float safeScale = scale >= 1.f ? scale : 1.f;
    const long clampedWidth = std::min(width, std::max(0L, work.right - work.left));
    const long clampedHeight = std::min(height, std::max(0L, work.bottom - work.top));
    const long offset = static_cast<long>(shadow * safeScale);
    const long spacing = static_cast<long>(5 * safeScale);
    LayoutPoint target{anchor.x - offset, anchor.y + spacing - offset};
    if (target.y + clampedHeight > work.bottom) {
        const long lineHeight = caretHeight > 0 ? caretHeight : static_cast<long>(19 * safeScale);
        target.y = anchor.y - lineHeight - spacing - clampedHeight + offset;
    }
    target.x = std::clamp(target.x, work.left, work.right - clampedWidth);
    target.y = std::clamp(target.y, work.top, work.bottom - clampedHeight);
    return target;
}

struct PopupGeometry {
    LayoutRect caret{};
    bool caretClipped = false;
    LayoutRect screen{};
    constexpr bool operator==(const PopupGeometry&) const noexcept = default;
};

constexpr bool shouldTrackPopupFocus(bool visible, bool transientStatus) noexcept {
    return visible && !transientStatus;
}

enum class FocusTickAction {
    ignore,
    keep,
    redraw,
    cancel,
};

constexpr FocusTickAction resolveFocusTickAction(bool tracking, bool focused,
                                                 const PopupGeometry& before,
                                                 const PopupGeometry& after) noexcept {
    if (!tracking) return FocusTickAction::ignore;
    if (!focused) return FocusTickAction::cancel;
    return before == after ? FocusTickAction::keep : FocusTickAction::redraw;
}

}  // namespace jizhu
