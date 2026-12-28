#pragma once

#include <cstdint>

namespace jizhu {

// Windows virtual-key values used by popup hit targets and mouse wheel paging.
inline constexpr std::uint32_t kVkPrior = 0x21u;
inline constexpr std::uint32_t kVkNext = 0x22u;
inline constexpr std::uint32_t kVkNumpad1 = 0x61u;
inline constexpr std::uint32_t kVkNumpad9 = 0x69u;

enum class PopupActionKind {
    none,
    selectCandidate,
    previousPage,
    nextPage,
};

constexpr PopupActionKind classifyPopupAction(std::uint32_t key) noexcept {
    if (key == kVkPrior) return PopupActionKind::previousPage;
    if (key == kVkNext) return PopupActionKind::nextPage;
    if (key >= kVkNumpad1 && key <= kVkNumpad9) return PopupActionKind::selectCandidate;
    return PopupActionKind::none;
}

constexpr bool isPopupActionKey(std::uint32_t key) noexcept {
    return classifyPopupAction(key) != PopupActionKind::none;
}

enum class PopupActionRoute {
    ignore,
    dictation,
    editor,
};

// Routing state for pointer-originated popup actions. Physical keyboard modifiers
// (Ctrl, Alt, Win, Caps Lock) are intentionally excluded so popup clicks and wheel
// paging never trigger keyboard shortcut resets or dictation cancellation.
struct PopupActionContext {
    std::uint32_t key = 0;
    bool hasEditor = false;
    bool hasContext = false;
    bool editorComposing = false;
    bool editorAccepts = false;
    bool dictationActive = false;
    bool dictationAccepts = false;
};

constexpr PopupActionRoute routePopupAction(const PopupActionContext& ctx) noexcept {
    if (!ctx.hasEditor || !ctx.hasContext) return PopupActionRoute::ignore;
    if (!isPopupActionKey(ctx.key)) return PopupActionRoute::ignore;
    if (ctx.dictationActive) {
        if (ctx.editorComposing && ctx.editorAccepts && ctx.dictationAccepts) {
            return PopupActionRoute::dictation;
        }
        return PopupActionRoute::ignore;
    }
    if (ctx.editorComposing && ctx.editorAccepts) {
        return PopupActionRoute::editor;
    }
    return PopupActionRoute::ignore;
}

}  // namespace jizhu
