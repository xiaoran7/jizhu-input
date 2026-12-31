#include "popup_layout.h"

#include <algorithm>
#include <cassert>
#include <iostream>

namespace {

void testInlineHintLayout() {
    const jizhu::PopupHeaderLayout layout = jizhu::computePopupHeaderLayout({
        /*headingWidth=*/0,
        /*helpWidth=*/0,
        /*inputWidth=*/60,
        /*noteWidth=*/100,
        /*hasNote=*/true,
        /*padding=*/18,
        /*arrows=*/0,
        /*limit=*/400,
    });
    // available = 364, maxInputWidth = 358, 60 + 20 + 100 = 180 <= 358 -> inline.
    assert(layout.inlineNote);
    assert(layout.width == 2 * 18 + 60 + 20 + 100);
}

void testWrappedHintWiderThanPreeditAndCandidates() {
    // Preedit is narrow (24px) while wrapped hint is 180px on a 240px limit.
    // available = 204, maxInputWidth = 198, 24 + 20 + 180 = 224 > 198 -> wrapped.
    const int padding = 18;
    const int noteWidth = 180;
    const jizhu::PopupHeaderLayout layout = jizhu::computePopupHeaderLayout({
        /*headingWidth=*/0,
        /*helpWidth=*/0,
        /*inputWidth=*/24,
        /*noteWidth=*/noteWidth,
        /*hasNote=*/true,
        /*padding=*/padding,
        /*arrows=*/0,
        /*limit=*/240,
    });
    assert(!layout.inlineNote);
    assert(layout.width == 2 * padding + noteWidth + 2);

    // Simulate a narrow candidate row that does not widen the popup further.
    const int candidateRowWidth = 140;
    const int finalWidth = std::max(layout.width, candidateRowWidth);
    const int noteX = padding;
    const int drawWidth = std::max(0, std::min(noteWidth + 2, finalWidth - noteX - padding));
    assert(finalWidth == 218);
    assert(drawWidth == noteWidth + 2);
    assert(noteX + drawWidth <= finalWidth - padding);
}

void testEmptyHintDoesNotAddNoteSlack() {
    const int padding = 18;
    const jizhu::PopupHeaderLayout layout = jizhu::computePopupHeaderLayout({
        /*headingWidth=*/0,
        /*helpWidth=*/0,
        /*inputWidth=*/40,
        /*noteWidth=*/200,
        /*hasNote=*/false,
        /*padding=*/padding,
        /*arrows=*/0,
        /*limit=*/400,
    });
    assert(!layout.inlineNote);
    // Base width = 2 * 18 + (40 + 0 + 6) = 82; no +2 slack or noteWidth expansion.
    assert(layout.width == 2 * padding + 46);
}

void testPagingArrowsTriggerWrappingAndPreserveRoom() {
    const int padding = 18;
    const int arrows = 60;
    // available = 300 - 36 = 264, maxInputWidth = 264 - 60 - 6 = 198.
    // 50 + 20 + 160 = 230 > 198 -> wrapped.
    // Base width = 36 + (50 + 60 + 6) = 152.
    // Wrapped width = 36 + 160 + 2 = 198 (> 152).
    const jizhu::PopupHeaderLayout wideNote = jizhu::computePopupHeaderLayout({
        /*headingWidth=*/0,
        /*helpWidth=*/0,
        /*inputWidth=*/50,
        /*noteWidth=*/160,
        /*hasNote=*/true,
        /*padding=*/padding,
        /*arrows=*/arrows,
        /*limit=*/300,
    });
    assert(!wideNote.inlineNote);
    assert(wideNote.width == 2 * padding + 160 + 2);

    // When input + arrows + 6 is wider than the wrapped note, keep the wider base width.
    // 140 + 20 + 80 = 240 > 198 -> wrapped.
    // Base width = 36 + (140 + 60 + 6) = 242; wrapped width = 36 + 80 + 2 = 118.
    const jizhu::PopupHeaderLayout wideInput = jizhu::computePopupHeaderLayout({
        /*headingWidth=*/0,
        /*helpWidth=*/0,
        /*inputWidth=*/140,
        /*noteWidth=*/80,
        /*hasNote=*/true,
        /*padding=*/padding,
        /*arrows=*/arrows,
        /*limit=*/300,
    });
    assert(!wideInput.inlineNote);
    assert(wideInput.width == 2 * padding + 140 + arrows + 6);
}

void testNarrowHighDpiLimitClampsWrappedNote() {
    // 720px portrait/narrow monitor at 250% DPI (240 DPI, scale 2.5):
    // limit = int(720 / 2.5) - 2 * 10 = 288 - 20 = 268.
    const float scale = jizhu::dpiScale(240u);
    const int limit = jizhu::popupLayoutLimit({0, 0, 720, 1280}, scale, 10);
    assert(limit == 268);

    const int padding = 18;
    const int noteWidth = 240;  // 2 * 18 + 240 + 2 = 278 > 268
    const jizhu::PopupHeaderLayout layout = jizhu::computePopupHeaderLayout({
        /*headingWidth=*/0,
        /*helpWidth=*/0,
        /*inputWidth=*/30,
        /*noteWidth=*/noteWidth,
        /*hasNote=*/true,
        /*padding=*/padding,
        /*arrows=*/0,
        /*limit=*/limit,
    });
    assert(!layout.inlineNote);
    assert(layout.width == limit);

    // Bounding the draw box to width - noteX - padding keeps drawing inside the card.
    const int noteX = padding;
    const int drawWidth = std::max(0, std::min(noteWidth + 2, layout.width - noteX - padding));
    assert(drawWidth == limit - 2 * padding);
    assert(noteX + drawWidth == layout.width - padding);
}

void testHeadingAndHelpCanStillDominateWidth() {
    const int padding = 18;
    const jizhu::PopupHeaderLayout layout = jizhu::computePopupHeaderLayout({
        /*headingWidth=*/220,
        /*helpWidth=*/190,
        /*inputWidth=*/60,
        /*noteWidth=*/150,
        /*hasNote=*/true,
        /*padding=*/padding,
        /*arrows=*/60,
        /*limit=*/300,
    });
    // available = 264, maxInputWidth = 198, 60 + 20 + 150 = 230 > 198 -> wrapped.
    // Base width = 36 + 220 = 256; wrapped width = 36 + 150 + 2 = 188 -> keeps 256.
    assert(!layout.inlineNote);
    assert(layout.width == 2 * padding + 220);
}

void testFocusTrackingGateDistinguishesDictationFromLanguageBanner() {
    using jizhu::shouldTrackPopupFocus;

    // Hidden popup never tracks focus.
    assert(!shouldTrackPopupFocus(/*visible=*/false, /*transientStatus=*/false));
    assert(!shouldTrackPopupFocus(/*visible=*/false, /*transientStatus=*/true));

    // Visible normal composition and all visible dictation cards (loading/recording/stopping/editing/error) track focus.
    assert(shouldTrackPopupFocus(/*visible=*/true, /*transientStatus=*/false));

    // Transient 950 ms language-toggle banner does not arm or run focus polling.
    assert(!shouldTrackPopupFocus(/*visible=*/true, /*transientStatus=*/true));
}

void testResolveFocusTickActionAndAnchorRefreshTransitions() {
    using jizhu::AnchorInput;
    using jizhu::AnchorSource;
    using jizhu::FocusTickAction;
    using jizhu::LayoutRect;
    using jizhu::PopupGeometry;
    using jizhu::resolveAnchorInWorkArea;
    using jizhu::resolveFocusTickAction;
    using jizhu::selectAnchorProbe;

    const PopupGeometry initial{
        /*caret=*/{100, 120, 101, 140},
        /*caretClipped=*/false,
        /*screen=*/{80, 100, 680, 500},
    };

    // Transient banner (tracking == false) ignores stale focusTimer ticks regardless of focus/geometry.
    assert(resolveFocusTickAction(false, false, initial, initial) == FocusTickAction::ignore);
    assert(resolveFocusTickAction(false, true, initial, {{200, 220, 201, 240}, false, initial.screen}) ==
           FocusTickAction::ignore);

    // Focus loss or disallowed input scope cancels active dictation / resets editor.
    assert(resolveFocusTickAction(true, false, initial, initial) == FocusTickAction::cancel);

    // Unchanged geometry (including TF_E_SYNCHRONOUS temporary lock) keeps popup untouched for next tick.
    assert(resolveFocusTickAction(true, true, initial, initial) == FocusTickAction::keep);

    // Host window drag / scroll moves caret -> redraw in place.
    const PopupGeometry movedCaret{
        /*caret=*/{140, 150, 141, 170},
        /*caretClipped=*/false,
        /*screen=*/initial.screen,
    };
    assert(resolveFocusTickAction(true, true, initial, movedCaret) == FocusTickAction::redraw);

    // Caret scrolled out of view toggles caretClipped -> redraw in place and clamp to host screen bounds.
    const PopupGeometry clippedCaret{
        /*caret=*/{-200, 150, -199, 170},
        /*caretClipped=*/true,
        /*screen=*/{120, 140, 420, 180},
    };
    assert(resolveFocusTickAction(true, true, initial, clippedCaret) == FocusTickAction::redraw);
    const LayoutRect work{0, 0, 1920, 1080};
    const auto clippedProbe = selectAnchorProbe(AnchorInput{
        /*tsfCaret=*/clippedCaret.caret,
        /*tsfCaretClipped=*/clippedCaret.caretClipped,
        /*win32Caret=*/{},
        /*hasLastAnchor=*/true,
        /*lastAnchor=*/{100, 140},
        /*screenExt=*/clippedCaret.screen,
        /*windowRect=*/{},
        /*hasCursorPos=*/false,
        /*cursorPos=*/{},
    });
    assert(clippedProbe.source == AnchorSource::caret);
    assert(clippedProbe.lockMonitorToHost);
    assert(clippedProbe.hasClampBounds);
    assert(clippedProbe.clampBounds == clippedCaret.screen);
    const auto clamped = resolveAnchorInWorkArea(clippedProbe, work);
    assert(clamped.anchor.x == clippedCaret.screen.left);
    assert(clamped.anchor.y == clippedCaret.caret.bottom);

    // Host resize/move changes screen bounds while caret stays clipped -> redraw in place.
    const PopupGeometry resizedScreen{
        /*caret=*/clippedCaret.caret,
        /*caretClipped=*/true,
        /*screen=*/{200, 220, 520, 260},
    };
    assert(resolveFocusTickAction(true, true, clippedCaret, resizedScreen) == FocusTickAction::redraw);
}

}  // namespace

int main() {
    testInlineHintLayout();
    testWrappedHintWiderThanPreeditAndCandidates();
    testEmptyHintDoesNotAddNoteSlack();
    testPagingArrowsTriggerWrappingAndPreserveRoom();
    testNarrowHighDpiLimitClampsWrappedNote();
    testHeadingAndHelpCanStillDominateWidth();
    testFocusTrackingGateDistinguishesDictationFromLanguageBanner();
    testResolveFocusTickActionAndAnchorRefreshTransitions();
    std::cout << "Popup layout header width tests passed\n";
    return 0;
}
