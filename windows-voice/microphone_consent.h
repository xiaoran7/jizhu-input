#pragma once

#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>

namespace jizhu::voice {

inline constexpr const wchar_t* kMicrophoneConsentSubkey =
    L"SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\CapabilityAccessManager\\ConsentStore\\microphone";
inline constexpr const wchar_t* kNonPackagedMicrophoneConsentSubkey =
    L"SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\CapabilityAccessManager\\ConsentStore\\microphone\\NonPackaged";
inline constexpr const wchar_t* kConsentValueName = L"Value";
inline constexpr const wchar_t* kAppPrivacyPolicySubkey =
    L"SOFTWARE\\Policies\\Microsoft\\Windows\\AppPrivacy";
inline constexpr const wchar_t* kLetAppsAccessMicrophoneValueName = L"LetAppsAccessMicrophone";
inline constexpr std::uint32_t kPolicyForceDeny = 2u;

struct MicrophoneConsentReadings {
    std::optional<std::wstring> deviceConsent;
    std::optional<std::wstring> userConsent;
    std::optional<std::wstring> nonPackagedConsent;
    std::optional<std::uint32_t> policyLetAppsAccessMicrophone;
};

enum class MicrophoneConsentDecision {
    allowed_or_unknown,
    denied_by_policy,
    denied_by_device,
    denied_by_user,
    denied_by_desktop_apps,
};

enum class MicrophoneConsentCheckStage {
    pre_open,
    open_failed,
};

constexpr wchar_t asciiLowerWide(wchar_t ch) noexcept {
    return (ch >= L'A' && ch <= L'Z') ? static_cast<wchar_t>(ch + (L'a' - L'A')) : ch;
}

inline bool isConsentValueDenied(std::wstring_view value) noexcept {
    constexpr std::wstring_view kDeny = L"deny";
    if (value.size() != kDeny.size()) return false;
    for (std::size_t i = 0; i < kDeny.size(); ++i) {
        if (asciiLowerWide(value[i]) != kDeny[i]) return false;
    }
    return true;
}

inline MicrophoneConsentDecision evaluateMicrophoneConsent(
    const MicrophoneConsentReadings& readings,
    MicrophoneConsentCheckStage stage = MicrophoneConsentCheckStage::pre_open) noexcept {
    if (readings.deviceConsent && isConsentValueDenied(*readings.deviceConsent)) {
        return MicrophoneConsentDecision::denied_by_device;
    }
    if (readings.nonPackagedConsent && isConsentValueDenied(*readings.nonPackagedConsent)) {
        return MicrophoneConsentDecision::denied_by_desktop_apps;
    }
    if (stage == MicrophoneConsentCheckStage::open_failed) {
        if (readings.policyLetAppsAccessMicrophone &&
            *readings.policyLetAppsAccessMicrophone == kPolicyForceDeny) {
            return MicrophoneConsentDecision::denied_by_policy;
        }
        if (readings.userConsent && isConsentValueDenied(*readings.userConsent)) {
            return MicrophoneConsentDecision::denied_by_user;
        }
    }
    return MicrophoneConsentDecision::allowed_or_unknown;
}

constexpr bool isMicrophoneConsentDenied(MicrophoneConsentDecision decision) noexcept {
    return decision != MicrophoneConsentDecision::allowed_or_unknown;
}

constexpr const char* microphoneConsentDeniedDetail(MicrophoneConsentDecision decision) noexcept {
    switch (decision) {
        case MicrophoneConsentDecision::denied_by_policy:
            return "microphone access denied by system policy";
        case MicrophoneConsentDecision::denied_by_device:
            return "microphone access denied by device privacy setting";
        case MicrophoneConsentDecision::denied_by_user:
            return "microphone access denied by user privacy setting";
        case MicrophoneConsentDecision::denied_by_desktop_apps:
            return "microphone access denied for desktop apps";
        case MicrophoneConsentDecision::allowed_or_unknown:
            return "";
    }
    return "";
}

}  // namespace jizhu::voice
