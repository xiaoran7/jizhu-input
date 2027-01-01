#include "dictation_state.h"
#include "editor_punctuation.h"

#include <cassert>
#include <cstdint>
#include <initializer_list>
#include <iostream>
#include <string>

namespace {

using jizhu::EditorPunctuationState;
using jizhu::mapEditorPunctuation;
using jizhu::shouldAcceptEditorPunctuation;
using namespace jizhu::editor_vk;

bool acceptsPunctuation(std::uint32_t key, bool shift, bool englishMode, bool preediting,
                        bool composing = false, bool afterDigit = false,
                        bool doubleQuoteOpen = false, bool singleQuoteOpen = false) {
    const EditorPunctuationState primary{
        !englishMode,
        englishMode,
        preediting,
        composing,
        afterDigit,
        doubleQuoteOpen,
        singleQuoteOpen,
    };
    const std::string mark = mapEditorPunctuation(key, shift, primary);
    if (mark.empty()) return false;
    bool differs = false;
    if (!englishMode) {
        EditorPunctuationState ascii = primary;
        ascii.chinese = false;
        differs = mark != mapEditorPunctuation(key, shift, ascii);
    }
    return shouldAcceptEditorPunctuation(englishMode, preediting, key, differs);
}

void testIdleEnglishModePassesThroughPunctuationAndShiftedDigits() {
    const std::initializer_list<std::uint32_t> oemKeys = {
        kOem1, kOemPlus, kOemComma, kOemMinus, kOemPeriod,
        kOem2, kOem3,    kOem4,     kOem5,     kOem6, kOem7,
    };
    for (std::uint32_t key : oemKeys) {
        assert(!acceptsPunctuation(key, false, /*englishMode=*/true, /*preediting=*/false));
        assert(!acceptsPunctuation(key, true, /*englishMode=*/true, /*preediting=*/false));
    }
    for (std::uint32_t digit = '0'; digit <= '9'; ++digit) {
        assert(!acceptsPunctuation(digit, false, /*englishMode=*/true, /*preediting=*/false));
        assert(!acceptsPunctuation(digit, true, /*englishMode=*/true, /*preediting=*/false));
    }
    for (std::uint32_t numpadKey : {kNumpad0, kAdd, kSubtract, kMultiply, kDivide, kDecimal}) {
        assert(!acceptsPunctuation(numpadKey, false, /*englishMode=*/true, /*preediting=*/false));
        assert(!acceptsPunctuation(numpadKey, true, /*englishMode=*/true, /*preediting=*/false));
    }
    // Even if double_quote_open_ or single_quote_open_ was set earlier, idle English still passes through.
    assert(!acceptsPunctuation(kOem7, true, /*englishMode=*/true, /*preediting=*/false, false, false, true, true));
    assert(!acceptsPunctuation(kOem7, false, /*englishMode=*/true, /*preediting=*/false, false, false, true, true));
}

void testActiveEnglishCompositionAcceptsAsciiPunctuationAndApostrophe() {
    const EditorPunctuationState activeEnglish{
        /*chinese=*/false,
        /*englishMode=*/true,
        /*preediting=*/true,
        /*composing=*/true,
        /*afterDigit=*/false,
        /*doubleQuoteOpen=*/false,
        /*singleQuoteOpen=*/false,
    };
    assert(acceptsPunctuation(kOemComma, false, true, true, true));
    assert(mapEditorPunctuation(kOemComma, false, activeEnglish) == ",");
    assert(acceptsPunctuation(kOemPeriod, false, true, true, true));
    assert(mapEditorPunctuation(kOemPeriod, false, activeEnglish) == ".");
    assert(acceptsPunctuation(kOem2, true, true, true, true));
    assert(mapEditorPunctuation(kOem2, true, activeEnglish) == "?");
    assert(acceptsPunctuation('1', true, true, true, true));
    assert(mapEditorPunctuation('1', true, activeEnglish) == "!");
    assert(acceptsPunctuation(kOem7, true, true, true, true));
    assert(mapEditorPunctuation(kOem7, true, activeEnglish) == "\"");
    assert(acceptsPunctuation(kOemMinus, false, true, true, true));
    assert(mapEditorPunctuation(kOemMinus, false, activeEnglish) == "-");
    assert(acceptsPunctuation(kOemPlus, false, true, true, true));
    assert(mapEditorPunctuation(kOemPlus, false, activeEnglish) == "=");

    // Unshifted VK_OEM_7 during active composition returns empty mark so Editor::accepts
    // falls through to case VK_OEM_7 and forwards '\'' to Composer::key (e.g. don't).
    assert(mapEditorPunctuation(kOem7, false, activeEnglish).empty());
}

void testOem7QuoteParityInEnglishAndChineseModes() {
    // English composition never emits a Chinese closing quote even if double_quote_open_ was set earlier.
    EditorPunctuationState engStaleQuote{
        /*chinese=*/false,
        /*englishMode=*/true,
        /*preediting=*/true,
        /*composing=*/true,
        /*afterDigit=*/false,
        /*doubleQuoteOpen=*/true,
        /*singleQuoteOpen=*/true,
    };
    assert(mapEditorPunctuation(kOem7, true, engStaleQuote) == "\"");
    engStaleQuote.preediting = false;
    engStaleQuote.composing = false;
    assert(mapEditorPunctuation(kOem7, true, engStaleQuote) == "\"");
    assert(mapEditorPunctuation(kOem7, false, engStaleQuote) == "'");

    // Chinese mode still toggles Chinese smart quotes when idle and closes “test” after an English candidate.
    EditorPunctuationState zhClosed{
        /*chinese=*/true,
        /*englishMode=*/false,
        /*preediting=*/false,
        /*composing=*/false,
        /*afterDigit=*/false,
        /*doubleQuoteOpen=*/false,
        /*singleQuoteOpen=*/false,
    };
    assert(acceptsPunctuation(kOem7, true, false, false, false, false, false, false));
    assert(acceptsPunctuation(kOem7, false, false, false, false, false, false, false));
    assert(mapEditorPunctuation(kOem7, true, zhClosed) == "“");
    assert(mapEditorPunctuation(kOem7, false, zhClosed) == "‘");

    EditorPunctuationState zhOpen = zhClosed;
    zhOpen.doubleQuoteOpen = true;
    zhOpen.singleQuoteOpen = true;
    assert(mapEditorPunctuation(kOem7, true, zhOpen) == "”");
    assert(mapEditorPunctuation(kOem7, false, zhOpen) == "’");

    // Closing a Chinese double quote right after an English word in Chinese mode (pending_english_ calls chinese=false).
    EditorPunctuationState zhPendingEnglish = zhOpen;
    zhPendingEnglish.chinese = false;
    zhPendingEnglish.preediting = true;
    zhPendingEnglish.composing = true;
    assert(mapEditorPunctuation(kOem7, true, zhPendingEnglish) == "”");
}

void testIdleChineseModeBehaviorPreserved() {
    // Chinese punctuation that differs from ASCII is still intercepted when idle.
    assert(acceptsPunctuation(kOemComma, false, false, false));
    assert(acceptsPunctuation(kOemPeriod, false, false, false));
    assert(acceptsPunctuation(kOem1, false, false, false));
    assert(acceptsPunctuation(kOem1, true, false, false));
    assert(acceptsPunctuation(kOem2, true, false, false));
    assert(acceptsPunctuation(kOem4, false, false, false));
    assert(acceptsPunctuation(kOem5, false, false, false));
    assert(acceptsPunctuation(kOem6, false, false, false));
    assert(acceptsPunctuation('1', true, false, false));
    assert(acceptsPunctuation('9', true, false, false));
    assert(acceptsPunctuation('0', true, false, false));

    // Decimal period after digit in idle Chinese mode produces "." (same as ASCII) so it passes through.
    assert(!acceptsPunctuation(kOemPeriod, false, false, false, false, /*afterDigit=*/true));
    // Identical-to-ASCII punctuation in idle Chinese mode still passes through.
    assert(!acceptsPunctuation(kOem2, false, false, false));
    assert(!acceptsPunctuation(kOem3, false, false, false));
    assert(!acceptsPunctuation(kOem4, true, false, false));
    assert(!acceptsPunctuation('2', true, false, false));
}

void testEnglishDictationEditingMapsAsciiPunctuation() {
    namespace dvk = jizhu::dictation_vk;
    using jizhu::mapDictationEditKey;

    // Dictation::press passes (caps_passthrough || editor_.englishMode()) as the ASCII flag.
    const bool englishAscii = true;
    assert(mapDictationEditKey(dvk::kOem1, false, englishAscii, false, false) == L";");
    assert(mapDictationEditKey(dvk::kOem1, true, englishAscii, false, false) == L":");
    assert(mapDictationEditKey(dvk::kOem7, false, englishAscii, false, false) == L"'");
    assert(mapDictationEditKey(dvk::kOem7, true, englishAscii, false, false) == L"\"");
    assert(mapDictationEditKey(dvk::kOemComma, false, englishAscii, false, false) == L",");
    assert(mapDictationEditKey(dvk::kOemComma, true, englishAscii, false, false) == L"<");
    assert(mapDictationEditKey(dvk::kOemPeriod, false, englishAscii, false, false) == L".");
    assert(mapDictationEditKey(dvk::kOemPeriod, true, englishAscii, false, false) == L">");
    assert(mapDictationEditKey(dvk::kOem2, true, englishAscii, false, false) == L"?");
    assert(mapDictationEditKey('1', true, englishAscii, false, false) == L"!");
}

}  // namespace

int main() {
    testIdleEnglishModePassesThroughPunctuationAndShiftedDigits();
    testActiveEnglishCompositionAcceptsAsciiPunctuationAndApostrophe();
    testOem7QuoteParityInEnglishAndChineseModes();
    testIdleChineseModeBehaviorPreserved();
    testEnglishDictationEditingMapsAsciiPunctuation();
    std::cout << "Editor punctuation acceptance and quote parity tests passed\n";
    return 0;
}
