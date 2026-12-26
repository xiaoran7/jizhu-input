#include "../../windows-voice/microphone_consent.h"

#include <cassert>
#include <iostream>
#include <string_view>

using jizhu::voice::MicrophoneConsentCheckStage;
using jizhu::voice::MicrophoneConsentDecision;
using jizhu::voice::MicrophoneConsentReadings;
using jizhu::voice::evaluateMicrophoneConsent;
using jizhu::voice::isConsentValueDenied;
using jizhu::voice::isMicrophoneConsentDenied;
using jizhu::voice::kPolicyForceDeny;
using jizhu::voice::microphoneConsentDeniedDetail;

namespace {

void testAllAllowedAndMissingKeysFailOpen() {
    {
        const MicrophoneConsentReadings empty{};
        const auto preOpen = evaluateMicrophoneConsent(empty);
        assert(preOpen == MicrophoneConsentDecision::allowed_or_unknown);
        assert(!isMicrophoneConsentDenied(preOpen));
        assert(std::string_view(microphoneConsentDeniedDetail(preOpen)).empty());
        assert(evaluateMicrophoneConsent(empty, MicrophoneConsentCheckStage::open_failed) ==
               MicrophoneConsentDecision::allowed_or_unknown);
    }
    {
        MicrophoneConsentReadings allowed;
        allowed.deviceConsent = L"Allow";
        allowed.userConsent = L"Allow";
        allowed.nonPackagedConsent = L"Allow";
        allowed.policyLetAppsAccessMicrophone = 0u;
        const auto decision = evaluateMicrophoneConsent(allowed);
        assert(decision == MicrophoneConsentDecision::allowed_or_unknown);
        assert(!isMicrophoneConsentDenied(decision));
        assert(evaluateMicrophoneConsent(allowed, MicrophoneConsentCheckStage::open_failed) ==
               MicrophoneConsentDecision::allowed_or_unknown);
    }
    {
        MicrophoneConsentReadings policyForceAllow;
        policyForceAllow.deviceConsent = L"Allow";
        policyForceAllow.userConsent = L"Allow";
        policyForceAllow.nonPackagedConsent = L"Allow";
        policyForceAllow.policyLetAppsAccessMicrophone = 1u;
        assert(evaluateMicrophoneConsent(policyForceAllow) ==
               MicrophoneConsentDecision::allowed_or_unknown);
        assert(evaluateMicrophoneConsent(policyForceAllow,
                                         MicrophoneConsentCheckStage::open_failed) ==
               MicrophoneConsentDecision::allowed_or_unknown);
    }
    {
        MicrophoneConsentReadings unexpectedValues;
        unexpectedValues.deviceConsent = L"";
        unexpectedValues.userConsent = L"Prompt";
        unexpectedValues.nonPackagedConsent = L"Denied";
        unexpectedValues.policyLetAppsAccessMicrophone = 99u;
        assert(evaluateMicrophoneConsent(unexpectedValues) ==
               MicrophoneConsentDecision::allowed_or_unknown);
        assert(evaluateMicrophoneConsent(unexpectedValues,
                                         MicrophoneConsentCheckStage::open_failed) ==
               MicrophoneConsentDecision::allowed_or_unknown);
    }
}

void testDesktopApplicableAndUncertainConsentCombinations() {
    {
        // Device-wide microphone switch off: definite desktop denial before waveInOpen.
        MicrophoneConsentReadings readings;
        readings.deviceConsent = L"Deny";
        readings.userConsent = L"Allow";
        readings.nonPackagedConsent = L"Allow";
        readings.policyLetAppsAccessMicrophone = 0u;
        const auto preOpen = evaluateMicrophoneConsent(readings);
        assert(preOpen == MicrophoneConsentDecision::denied_by_device);
        assert(isMicrophoneConsentDenied(preOpen));
        assert(!std::string_view(microphoneConsentDeniedDetail(preOpen)).empty());
        assert(evaluateMicrophoneConsent(readings, MicrophoneConsentCheckStage::open_failed) ==
               MicrophoneConsentDecision::denied_by_device);
    }
    {
        // Desktop apps switch off: definite desktop denial before waveInOpen.
        MicrophoneConsentReadings readings;
        readings.deviceConsent = L"Allow";
        readings.userConsent = L"Allow";
        readings.nonPackagedConsent = L"Deny";
        const auto preOpen = evaluateMicrophoneConsent(readings);
        assert(preOpen == MicrophoneConsentDecision::denied_by_desktop_apps);
        assert(isMicrophoneConsentDenied(preOpen));
        assert(!std::string_view(microphoneConsentDeniedDetail(preOpen)).empty());
        assert(evaluateMicrophoneConsent(readings, MicrophoneConsentCheckStage::open_failed) ==
               MicrophoneConsentDecision::denied_by_desktop_apps);
    }
    {
        // Desktop allowed while Store/app-layer switch is off:
        // must not pre-emptively block waveInOpen; only diagnose if waveInOpen fails.
        MicrophoneConsentReadings readings;
        readings.deviceConsent = L"Allow";
        readings.userConsent = L"Deny";
        readings.nonPackagedConsent = L"Allow";
        const auto preOpen = evaluateMicrophoneConsent(readings);
        assert(preOpen == MicrophoneConsentDecision::allowed_or_unknown);
        assert(!isMicrophoneConsentDenied(preOpen));

        const auto openFailed =
            evaluateMicrophoneConsent(readings, MicrophoneConsentCheckStage::open_failed);
        assert(openFailed == MicrophoneConsentDecision::denied_by_user);
        assert(isMicrophoneConsentDenied(openFailed));
        assert(!std::string_view(microphoneConsentDeniedDetail(openFailed)).empty());
    }
    {
        // AppPrivacy policy Force Deny is app-layer on some Windows versions:
        // preserve waveInOpen result pre-open, and diagnose denied_by_policy if open fails.
        MicrophoneConsentReadings readings;
        readings.deviceConsent = L"Allow";
        readings.userConsent = L"Allow";
        readings.nonPackagedConsent = L"Allow";
        readings.policyLetAppsAccessMicrophone = kPolicyForceDeny;
        assert(evaluateMicrophoneConsent(readings) ==
               MicrophoneConsentDecision::allowed_or_unknown);

        const auto openFailed =
            evaluateMicrophoneConsent(readings, MicrophoneConsentCheckStage::open_failed);
        assert(openFailed == MicrophoneConsentDecision::denied_by_policy);
        assert(isMicrophoneConsentDenied(openFailed));
        assert(!std::string_view(microphoneConsentDeniedDetail(openFailed)).empty());
    }
    {
        // Partial missing keys still deny pre-open when NonPackaged is explicitly Deny.
        MicrophoneConsentReadings readings;
        readings.nonPackagedConsent = L"Deny";
        assert(evaluateMicrophoneConsent(readings) ==
               MicrophoneConsentDecision::denied_by_desktop_apps);
    }
    {
        // Partial missing keys with only userConsent Deny are uncertain pre-open,
        // and diagnosed as denied_by_user only if waveInOpen fails.
        MicrophoneConsentReadings readings;
        readings.userConsent = L"Deny";
        assert(evaluateMicrophoneConsent(readings) ==
               MicrophoneConsentDecision::allowed_or_unknown);
        assert(evaluateMicrophoneConsent(readings, MicrophoneConsentCheckStage::open_failed) ==
               MicrophoneConsentDecision::denied_by_user);
    }
}

void testCaseInsensitiveDenyMatching() {
    assert(isConsentValueDenied(L"Deny"));
    assert(isConsentValueDenied(L"deny"));
    assert(isConsentValueDenied(L"DENY"));
    assert(isConsentValueDenied(L"DeNy"));
    assert(!isConsentValueDenied(L"Allow"));
    assert(!isConsentValueDenied(L""));
    assert(!isConsentValueDenied(L"Deny "));
    assert(!isConsentValueDenied(L" Deny"));
    assert(!isConsentValueDenied(L"Denied"));

    {
        MicrophoneConsentReadings readings;
        readings.deviceConsent = L"deny";
        assert(evaluateMicrophoneConsent(readings) ==
               MicrophoneConsentDecision::denied_by_device);
    }
    {
        MicrophoneConsentReadings readings;
        readings.userConsent = L"DENY";
        assert(evaluateMicrophoneConsent(readings) ==
               MicrophoneConsentDecision::allowed_or_unknown);
        assert(evaluateMicrophoneConsent(readings, MicrophoneConsentCheckStage::open_failed) ==
               MicrophoneConsentDecision::denied_by_user);
    }
    {
        MicrophoneConsentReadings readings;
        readings.nonPackagedConsent = L"dEnY";
        assert(evaluateMicrophoneConsent(readings) ==
               MicrophoneConsentDecision::denied_by_desktop_apps);
    }
}

void testPrecedenceWhenMultipleSourcesDeny() {
    MicrophoneConsentReadings readings;
    readings.policyLetAppsAccessMicrophone = kPolicyForceDeny;
    readings.deviceConsent = L"Deny";
    readings.userConsent = L"Deny";
    readings.nonPackagedConsent = L"Deny";
    assert(evaluateMicrophoneConsent(readings) == MicrophoneConsentDecision::denied_by_device);
    assert(evaluateMicrophoneConsent(readings, MicrophoneConsentCheckStage::open_failed) ==
           MicrophoneConsentDecision::denied_by_device);

    readings.deviceConsent = L"Allow";
    assert(evaluateMicrophoneConsent(readings) ==
           MicrophoneConsentDecision::denied_by_desktop_apps);
    assert(evaluateMicrophoneConsent(readings, MicrophoneConsentCheckStage::open_failed) ==
           MicrophoneConsentDecision::denied_by_desktop_apps);

    readings.nonPackagedConsent = L"Allow";
    assert(evaluateMicrophoneConsent(readings) == MicrophoneConsentDecision::allowed_or_unknown);
    assert(evaluateMicrophoneConsent(readings, MicrophoneConsentCheckStage::open_failed) ==
           MicrophoneConsentDecision::denied_by_policy);

    readings.policyLetAppsAccessMicrophone = std::nullopt;
    assert(evaluateMicrophoneConsent(readings) == MicrophoneConsentDecision::allowed_or_unknown);
    assert(evaluateMicrophoneConsent(readings, MicrophoneConsentCheckStage::open_failed) ==
           MicrophoneConsentDecision::denied_by_user);
}

}  // namespace

int main() {
    testAllAllowedAndMissingKeysFailOpen();
    testDesktopApplicableAndUncertainConsentCombinations();
    testCaseInsensitiveDenyMatching();
    testPrecedenceWhenMultipleSourcesDeny();
    std::cout << "microphone_consent_test passed\n";
    return 0;
}
