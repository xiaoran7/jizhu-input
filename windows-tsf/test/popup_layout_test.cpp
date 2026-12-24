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

}  // namespace

int main() {
    testInlineHintLayout();
    testWrappedHintWiderThanPreeditAndCandidates();
    testEmptyHintDoesNotAddNoteSlack();
    testPagingArrowsTriggerWrappingAndPreserveRoom();
    testNarrowHighDpiLimitClampsWrappedNote();
    testHeadingAndHelpCanStillDominateWidth();
    std::cout << "Popup layout header width tests passed\n";
    return 0;
}
