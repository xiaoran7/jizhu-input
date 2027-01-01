#pragma once

#include <cstdint>
#include <string>

namespace jizhu {

namespace editor_vk {
inline constexpr std::uint32_t kNumpad0 = 0x60;
inline constexpr std::uint32_t kMultiply = 0x6A;
inline constexpr std::uint32_t kAdd = 0x6B;
inline constexpr std::uint32_t kSubtract = 0x6D;
inline constexpr std::uint32_t kDecimal = 0x6E;
inline constexpr std::uint32_t kDivide = 0x6F;
inline constexpr std::uint32_t kOem1 = 0xBA;
inline constexpr std::uint32_t kOemPlus = 0xBB;
inline constexpr std::uint32_t kOemComma = 0xBC;
inline constexpr std::uint32_t kOemMinus = 0xBD;
inline constexpr std::uint32_t kOemPeriod = 0xBE;
inline constexpr std::uint32_t kOem2 = 0xBF;
inline constexpr std::uint32_t kOem3 = 0xC0;
inline constexpr std::uint32_t kOem4 = 0xDB;
inline constexpr std::uint32_t kOem5 = 0xDC;
inline constexpr std::uint32_t kOem6 = 0xDD;
inline constexpr std::uint32_t kOem7 = 0xDE;
}  // namespace editor_vk

struct EditorPunctuationState {
    bool chinese = true;
    bool englishMode = false;
    bool preediting = false;
    bool composing = false;
    bool afterDigit = false;
    bool doubleQuoteOpen = false;
    bool singleQuoteOpen = false;
};

inline std::string mapEditorPunctuation(std::uint32_t key, bool shift,
                                        const EditorPunctuationState& state) {
    using namespace editor_vk;
    switch (key) {
        case kOemComma:
            if (shift) return state.chinese ? "《" : "<";
            return state.chinese ? "，" : ",";
        case kOemPeriod:
            if (shift) return state.chinese ? "》" : ">";
            if (state.afterDigit && !state.composing) return ".";
            return state.chinese ? "。" : ".";
        case kOem1:
            if (shift) return state.chinese ? "：" : ":";
            return state.chinese ? "；" : ";";
        case kOem2: return shift ? (state.chinese ? "？" : "?") : "/";
        case kOem3: return shift ? "~" : "`";
        case kOem4: return shift ? "{" : (state.chinese ? "【" : "[");
        case kOem5: return shift ? "|" : (state.chinese ? "、" : "\\");
        case kOem6: return shift ? "}" : (state.chinese ? "】" : "]");
        case kOem7:
            if (shift && !state.englishMode && state.doubleQuoteOpen) return "”";
            if (shift) return state.chinese ? "“" : "\"";
            if (state.preediting) return {};  // xi'an and don't
            return state.chinese ? (state.singleQuoteOpen ? "’" : "‘") : "'";
        case kOemMinus: return shift ? (state.chinese ? "——" : "_") : (state.englishMode ? "-" : "");
        case kOemPlus: return shift ? "+" : (state.englishMode ? "=" : "");
        case kNumpad0: return "0";
        case kAdd: return "+";
        case kSubtract: return "-";
        case kMultiply: return "*";
        case kDivide: return "/";
        case kDecimal: return ".";
        case '0': return shift ? (state.chinese ? "）" : ")") : "0";
        case '9': if (shift) return state.chinese ? "（" : "("; break;
        case '1': if (shift) return state.chinese ? "！" : "!"; break;
        case '4': if (shift) return state.chinese ? "￥" : "$"; break;
        case '6': if (shift) return state.chinese ? "……" : "^"; break;
        default:
            if (shift && key >= '2' && key <= '8') return std::string(1, "@#$%^&*"[key - '2']);
    }
    return {};
}

constexpr bool shouldAcceptEditorPunctuation(bool englishMode, bool preediting,
                                             std::uint32_t key, bool differsFromAscii) noexcept {
    if (englishMode) return preediting;
    return preediting || key == editor_vk::kOem7 || differsFromAscii;
}

}  // namespace jizhu
