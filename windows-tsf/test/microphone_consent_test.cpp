#include "../../windows-voice/microphone_consent.h"

#include <cassert>
#include <iostream>
#include <string_view>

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
        const auto decision = evaluateMicrophoneConsent(empty);
        assert(decision == MicrophoneConsentDecision::allowed_or_unknown);
        assert(!isMicrophoneConsentDenied(decision));
        assert(std::string_view(microphoneConsentDeniedDetail(decision)).empty());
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
    }
    {
        MicrophoneConsentReadings policyForceAllow;
        policyForceAllow.deviceConsent = L"Allow";
        policyForceAllow.userConsent = L"Allow";
        policyForceAllow.nonPackagedConsent = L"Allow";
        policyForceAllow.policyLetAppsAccessMicrophone = 1u;
        assert(evaluateMicrophoneConsent(policyForceAllow) ==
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
    }
}

void testIndividualDenySources() {
    {
        MicrophoneConsentReadings readings;
        readings.deviceConsent = L"Deny";
        readings.userConsent = L"Allow";
        readings.nonPackagedConsent = L"Allow";
        readings.policyLetAppsAccessMicrophone = 0u;
        const auto decision = evaluateMicrophoneConsent(readings);
        assert(decision == MicrophoneConsentDecision::denied_by_device);
        assert(isMicrophoneConsentDenied(decision));
        assert(!std::string_view(microphoneConsentDeniedDetail(decision)).empty());
    }
    {
        MicrophoneConsentReadings readings;
        readings.deviceConsent = L"Allow";
        readings.userConsent = L"Deny";
        readings.nonPackagedConsent = L"Allow";
        const auto decision = evaluateMicrophoneConsent(readings);
        assert(decision == MicrophoneConsentDecision::denied_by_user);
        assert(isMicrophoneConsentDenied(decision));
        assert(!std::string_view(microphoneConsentDeniedDetail(decision)).empty());
    }
    {
        MicrophoneConsentReadings readings;
        readings.deviceConsent = L"Allow";
        readings.userConsent = L"Allow";
        readings.nonPackagedConsent = L"Deny";
        const auto decision = evaluateMicrophoneConsent(readings);
        assert(decision == MicrophoneConsentDecision::denied_by_desktop_apps);
        assert(isMicrophoneConsentDenied(decision));
        assert(!std::string_view(microphoneConsentDeniedDetail(decision)).empty());
    }
    {
        MicrophoneConsentReadings readings;
        readings.deviceConsent = L"Allow";
        readings.userConsent = L"Allow";
        readings.nonPackagedConsent = L"Allow";
        readings.policyLetAppsAccessMicrophone = kPolicyForceDeny;
        const auto decision = evaluateMicrophoneConsent(readings);
        assert(decision == MicrophoneConsentDecision::denied_by_policy);
        assert(isMicrophoneConsentDenied(decision));
        assert(!std::string_view(microphoneConsentDeniedDetail(decision)).empty());
    }
    {
        // Partial missing keys still deny when one present key is Deny.
        MicrophoneConsentReadings readings;
        readings.nonPackagedConsent = L"Deny";
        assert(evaluateMicrophoneConsent(readings) ==
               MicrophoneConsentDecision::denied_by_desktop_apps);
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
    assert(evaluateMicrophoneConsent(readings) == MicrophoneConsentDecision::denied_by_policy);

    readings.policyLetAppsAccessMicrophone = std::nullopt;
    assert(evaluateMicrophoneConsent(readings) == MicrophoneConsentDecision::denied_by_device);

    readings.deviceConsent = L"Allow";
    assert(evaluateMicrophoneConsent(readings) == MicrophoneConsentDecision::denied_by_user);

    readings.userConsent = L"Allow";
    assert(evaluateMicrophoneConsent(readings) ==
           MicrophoneConsentDecision::denied_by_desktop_apps);
}

}  // namespace

int main() {
    testAllAllowedAndMissingKeysFailOpen();
    testIndividualDenySources();
    testCaseInsensitiveDenyMatching();
    testPrecedenceWhenMultipleSourcesDeny();
    std::cout << "microphone_consent_test passed\n";
    return 0;
}
