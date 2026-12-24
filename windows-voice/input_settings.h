#pragma once

#include <windows.h>
#include <string>

namespace jizhu {
inline std::wstring environment(const wchar_t* name) {
    std::wstring value(GetEnvironmentVariableW(name, nullptr, 0), L'\0');
    if (!value.empty()) value.resize(GetEnvironmentVariableW(name, value.data(), value.size()));
    return value;
}

inline std::wstring serverAddress(std::wstring value) {
    while (value.ends_with(L'/')) value.pop_back();
    return value;
}

struct InputSettings {
    std::wstring server = serverAddress(environment(L"JIZHU_INPUT_SERVER"));
    bool pinyin = environment(L"JIZHU_INPUT_SYNC") == L"1";
    bool english = environment(L"JIZHU_ENGLISH_SYNC") == L"1";
    bool dream = environment(L"JIZHU_DREAM") == L"1";

    bool enabled() const { return !server.empty() && (pinyin || english || dream); }
};
}  // namespace jizhu
