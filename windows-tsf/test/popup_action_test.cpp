#include "popup_action.h"

#include <cassert>
#include <cstdint>
#include <iostream>

namespace {

void testClassification() {
    using jizhu::PopupActionKind;

    assert(jizhu::classifyPopupAction(jizhu::kVkPrior) == PopupActionKind::previousPage);
    assert(jizhu::classifyPopupAction(jizhu::kVkNext) == PopupActionKind::nextPage);
    assert(jizhu::isPopupActionKey(jizhu::kVkPrior));
    assert(jizhu::isPopupActionKey(jizhu::kVkNext));

    for (std::uint32_t key = jizhu::kVkNumpad1; key <= jizhu::kVkNumpad9; ++key) {
        assert(jizhu::classifyPopupAction(key) == PopupActionKind::selectCandidate);
        assert(jizhu::isPopupActionKey(key));
    }

    // Non-popup keys must never be classified as popup actions.
    constexpr std::uint32_t kNonPopupKeys[] = {
        0x00u,  // no hit target
        0x08u,  // VK_BACK
        0x0Du,  // VK_RETURN
        0x10u,  // VK_SHIFT
        0x11u,  // VK_CONTROL
        0x12u,  // VK_MENU
        0x14u,  // VK_CAPITAL
        0x1Bu,  // VK_ESCAPE
        0x20u,  // VK_SPACE
        0x31u,  // '1'
        0x41u,  // 'A'
        0x5Bu,  // VK_LWIN
        0x5Cu,  // VK_RWIN
        0x60u,  // VK_NUMPAD0
        0x6Au,  // VK_MULTIPLY
        0x70u,  // VK_F1
    };
    for (std::uint32_t key : kNonPopupKeys) {
        assert(jizhu::classifyPopupAction(key) == PopupActionKind::none);
        assert(!jizhu::isPopupActionKey(key));
    }
}

void testNormalCompositionRouting() {
    using jizhu::PopupActionContext;
    using jizhu::PopupActionRoute;

    for (std::uint32_t key : {jizhu::kVkNumpad1, jizhu::kVkNumpad9, jizhu::kVkPrior, jizhu::kVkNext}) {
        const PopupActionContext ctx{
            /*key=*/key,
            /*hasEditor=*/true,
            /*hasContext=*/true,
            /*editorComposing=*/true,
            /*editorAccepts=*/true,
            /*dictationActive=*/false,
            /*dictationAccepts=*/false,
        };
        assert(jizhu::routePopupAction(ctx) == PopupActionRoute::editor);
    }
}

void testDictationEditingRouting() {
    using jizhu::PopupActionContext;
    using jizhu::PopupActionRoute;

    // Active dictation editing with active composition routes candidate clicks and paging to dictation.
    for (std::uint32_t key : {jizhu::kVkNumpad1, jizhu::kVkNumpad1 + 4u, jizhu::kVkPrior, jizhu::kVkNext}) {
        const PopupActionContext active{
            /*key=*/key,
            /*hasEditor=*/true,
            /*hasContext=*/true,
            /*editorComposing=*/true,
            /*editorAccepts=*/true,
            /*dictationActive=*/true,
            /*dictationAccepts=*/true,
        };
        assert(jizhu::routePopupAction(active) == PopupActionRoute::dictation);
    }

    // Stale popup click after composition closed during dictation editing must be ignored so
    // Dictation::press never inserts raw numpad digits and dictation is never canceled.
    for (std::uint32_t key : {jizhu::kVkNumpad1, jizhu::kVkPrior, jizhu::kVkNext}) {
        const PopupActionContext staleAfterClose{
            /*key=*/key,
            /*hasEditor=*/true,
            /*hasContext=*/true,
            /*editorComposing=*/false,
            /*editorAccepts=*/false,
            /*dictationActive=*/true,
            /*dictationAccepts=*/true,
        };
        assert(jizhu::routePopupAction(staleAfterClose) == PopupActionRoute::ignore);
    }

    // Dictation in non-editing phases (loading/recording/stopping/saving/error) ignores popup actions.
    const PopupActionContext nonEditing{
        /*key=*/jizhu::kVkNumpad1,
        /*hasEditor=*/true,
        /*hasContext=*/true,
        /*editorComposing=*/true,
        /*editorAccepts=*/true,
        /*dictationActive=*/true,
        /*dictationAccepts=*/false,
    };
    assert(jizhu::routePopupAction(nonEditing) == PopupActionRoute::ignore);

    // Failed-commit retry state (editorComposing true, editorAccepts false) ignores popup actions.
    const PopupActionContext dictationUnaccepted{
        /*key=*/jizhu::kVkNumpad1,
        /*hasEditor=*/true,
        /*hasContext=*/true,
        /*editorComposing=*/true,
        /*editorAccepts=*/false,
        /*dictationActive=*/true,
        /*dictationAccepts=*/true,
    };
    assert(jizhu::routePopupAction(dictationUnaccepted) == PopupActionRoute::ignore);
}

void testStaleAndInvalidContextsIgnored() {
    using jizhu::PopupActionContext;
    using jizhu::PopupActionRoute;

    // Missing editor.
    assert(jizhu::routePopupAction({jizhu::kVkNumpad1, false, true, true, true, false, false}) ==
           PopupActionRoute::ignore);

    // Focus/context already cleared.
    assert(jizhu::routePopupAction({jizhu::kVkNumpad1, true, false, true, true, false, false}) ==
           PopupActionRoute::ignore);
    assert(jizhu::routePopupAction({jizhu::kVkNext, true, false, true, true, true, true}) ==
           PopupActionRoute::ignore);

    // Composition already closed in normal typing: ignore without resetting quote parity.
    assert(jizhu::routePopupAction({jizhu::kVkNumpad1, true, true, false, false, false, false}) ==
           PopupActionRoute::ignore);
    assert(jizhu::routePopupAction({jizhu::kVkPrior, true, true, false, false, false, false}) ==
           PopupActionRoute::ignore);

    // Failed-commit retry state in normal typing (editorComposing true, editorAccepts false).
    assert(jizhu::routePopupAction({jizhu::kVkNumpad1, true, true, true, false, false, false}) ==
           PopupActionRoute::ignore);

    // Non-popup key even when editor and dictation are active.
    assert(jizhu::routePopupAction({0x20u, true, true, true, true, false, false}) ==
           PopupActionRoute::ignore);
    assert(jizhu::routePopupAction({0x60u, true, true, true, true, true, true}) ==
           PopupActionRoute::ignore);
}

}  // namespace

int main() {
    testClassification();
    testNormalCompositionRouting();
    testDictationEditingRouting();
    testStaleAndInvalidContextsIgnored();
    std::cout << "Popup action tests passed\n";
    return 0;
}
