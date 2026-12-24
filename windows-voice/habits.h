#pragma once

#include <windows.h>
#include <json.hpp>

namespace jizhu::voice {
inline bool hanWord(const std::string& text) {
    wchar_t units[32];
    const int length = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, text.data(), text.size(), units, 32);
    if (!length) return false;
    int count = 0;
    for (int i = 0; i < length; ++i) {
        unsigned c = units[i];
        if (IS_HIGH_SURROGATE(c)) c = 0x10000 + ((c - 0xd800) << 10) + (units[++i] - 0xdc00);
        if (!((c >= 0x3400 && c <= 0x4dbf) || (c >= 0x4e00 && c <= 0x9fff) ||
              (c >= 0xf900 && c <= 0xfaff) || (c >= 0x20000 && c <= 0x2ee5f) ||
              (c >= 0x2f800 && c <= 0x2fa1f) || (c >= 0x30000 && c <= 0x3347f))) return false;
        if (++count > 16) return false;
    }
    return true;
}

inline bool validHabits(const nlohmann::json& snapshot) {
    if (!snapshot.contains("version") || !snapshot["version"].is_number_unsigned() ||
        !snapshot.contains("habits") || !snapshot["habits"].is_array() || snapshot["habits"].size() > 32)
        return false;
    for (const auto& item : snapshot["habits"]) {
        for (auto key : {"kind", "text", "spelling"}) {
            if (!item.contains(key) || !item[key].is_string()) return false;
        }
        const auto& code = item["spelling"].get_ref<const std::string&>();
        const auto& text = item["text"].get_ref<const std::string&>();
        if (code.empty() || code.size() > 64 || code.find_first_not_of("abcdefghijklmnopqrstuvwxyz") != std::string::npos)
            return false;
        if (item["kind"] == "english") {
            if (text.size() < 2 || text.size() > 32 ||
                text.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ") != std::string::npos)
                return false;
        } else if (item["kind"] != "pinyin" || !hanWord(text)) return false;
    }
    return true;
}
}  // namespace jizhu::voice
