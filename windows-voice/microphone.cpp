#include "microphone.h"
#include "dictation_error.h"
#include "microphone_consent.h"
#include "microphone_stall.h"

#include <windows.h>
#include <mmsystem.h>
#include <array>
#include <cstdint>
#include <optional>
#include <stdexcept>
#include <string>

namespace jizhu::voice {
namespace {

std::optional<std::wstring> readRegistryString(HKEY root, const wchar_t* subkey,
                                               const wchar_t* valueName) {
    DWORD bytes = 0;
    const LSTATUS queryStatus =
        RegGetValueW(root, subkey, valueName, RRF_RT_REG_SZ, nullptr, nullptr, &bytes);
    if (queryStatus != ERROR_SUCCESS || bytes < sizeof(wchar_t) || bytes > 4096) {
        return std::nullopt;
    }
    std::wstring value((bytes + sizeof(wchar_t) - 1) / sizeof(wchar_t), L'\0');
    DWORD readBytes = bytes;
    const LSTATUS readStatus =
        RegGetValueW(root, subkey, valueName, RRF_RT_REG_SZ, nullptr, value.data(), &readBytes);
    if (readStatus != ERROR_SUCCESS) return std::nullopt;
    value.resize(readBytes / sizeof(wchar_t));
    while (!value.empty() && value.back() == L'\0') value.pop_back();
    return value;
}

std::optional<std::uint32_t> readRegistryDword(HKEY root, const wchar_t* subkey,
                                               const wchar_t* valueName) {
    DWORD value = 0;
    DWORD bytes = sizeof(value);
    const LSTATUS status =
        RegGetValueW(root, subkey, valueName, RRF_RT_REG_DWORD, nullptr, &value, &bytes);
    if (status != ERROR_SUCCESS || bytes != sizeof(value)) return std::nullopt;
    return static_cast<std::uint32_t>(value);
}

void throwIfMicrophoneConsentDenied(MicrophoneConsentCheckStage stage) {
    MicrophoneConsentReadings readings;
    readings.deviceConsent = readRegistryString(
        HKEY_LOCAL_MACHINE, kMicrophoneConsentSubkey, kConsentValueName);
    readings.nonPackagedConsent = readRegistryString(
        HKEY_CURRENT_USER, kNonPackagedMicrophoneConsentSubkey, kConsentValueName);
    if (stage == MicrophoneConsentCheckStage::open_failed) {
        readings.policyLetAppsAccessMicrophone = readRegistryDword(
            HKEY_LOCAL_MACHINE, kAppPrivacyPolicySubkey, kLetAppsAccessMicrophoneValueName);
        readings.userConsent = readRegistryString(
            HKEY_CURRENT_USER, kMicrophoneConsentSubkey, kConsentValueName);
    }
    const auto decision = evaluateMicrophoneConsent(readings, stage);
    if (isMicrophoneConsentDenied(decision)) {
        throw VoiceError(ErrorCode::permission_denied, microphoneConsentDeniedDetail(decision));
    }
}

// WinMM signals an event. Only the capture thread touches the device or requeues buffers.
struct Microphone {
    HANDLE ready = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    HWAVEIN input = nullptr;
    std::array<std::array<char, 3200>, 10> storage{};
    std::array<WAVEHDR, 10> headers{};
    std::size_t current = 0;

    ~Microphone() {
        if (input) {
            waveInReset(input);
            for (auto& header : headers) {
                if (header.dwFlags & WHDR_PREPARED) waveInUnprepareHeader(input, &header, sizeof(header));
            }
            waveInClose(input);
        }
        if (ready) CloseHandle(ready);
    }

    void queue(WAVEHDR& header, ErrorCode failureCode = ErrorCode::audio_read_failed) {
        header.dwBytesRecorded = 0;
        if (waveInAddBuffer(input, &header, sizeof(header)) != MMSYSERR_NOERROR) {
            throw VoiceError(failureCode, "cannot queue microphone buffer");
        }
    }

    void start() {
        throwIfMicrophoneConsentDenied(MicrophoneConsentCheckStage::pre_open);
        WAVEFORMATEX format{WAVE_FORMAT_PCM, 1, 16000, 32000, 2, 16, 0};
        if (!ready) {
            throw VoiceError(ErrorCode::microphone_unavailable, "cannot open microphone");
        }
        if (waveInOpen(&input, WAVE_MAPPER, &format, reinterpret_cast<DWORD_PTR>(ready),
                       0, CALLBACK_EVENT) != MMSYSERR_NOERROR) {
            throwIfMicrophoneConsentDenied(MicrophoneConsentCheckStage::open_failed);
            throw VoiceError(ErrorCode::microphone_unavailable, "cannot open microphone");
        }
        for (std::size_t index = 0; index < headers.size(); ++index) {
            auto& header = headers[index];
            header.lpData = storage[index].data();
            header.dwBufferLength = static_cast<DWORD>(storage[index].size());
            if (waveInPrepareHeader(input, &header, sizeof(header)) != MMSYSERR_NOERROR) {
                throw VoiceError(ErrorCode::microphone_unavailable, "cannot prepare microphone buffer");
            }
            queue(header, ErrorCode::microphone_unavailable);
        }
        if (waveInStart(input) != MMSYSERR_NOERROR) {
            throw VoiceError(ErrorCode::microphone_unavailable, "cannot start microphone");
        }
    }
};

}  // namespace

bool captureMicrophone(const std::function<Control()>& control,
                       const std::function<void()>& ready,
                       const std::function<void(const char*, std::size_t)>& audio) {
    Microphone mic;
    mic.start();
    ready();
    MicrophoneStallWatchdog watchdog(GetTickCount64());
    bool reachedDeadline = false;
    for (;;) {
        const auto action = control();
        if (action == Control::cancel) return false;
        if (action == Control::stop) break;
        const auto now = GetTickCount64();
        if (watchdog.deadlineReached(now)) {
            reachedDeadline = true;
            break;
        }
        auto& header = mic.headers[mic.current];
        if (!(header.dwFlags & WHDR_DONE)) {
            if (const auto stall = watchdog.check(now); isMicrophoneStalled(stall)) {
                throw VoiceError(ErrorCode::audio_read_failed, microphoneStallDetail(stall));
            }
            if (WaitForSingleObject(mic.ready, 50) == WAIT_FAILED) {
                throw VoiceError(ErrorCode::audio_read_failed, "microphone error");
            }
            continue;
        }
        if (header.dwBytesRecorded > 0) {
            watchdog.onAudio(now, header.dwBytesRecorded);
            audio(header.lpData, header.dwBytesRecorded);
        } else if (const auto stall = watchdog.check(now); isMicrophoneStalled(stall)) {
            throw VoiceError(ErrorCode::audio_read_failed, microphoneStallDetail(stall));
        }
        mic.queue(header);
        mic.current = (mic.current + 1) % mic.headers.size();
    }
    // Reset returns the last, partly filled buffer too. Drain in recording order.
    if (waveInReset(mic.input) != MMSYSERR_NOERROR) {
        throw VoiceError(ErrorCode::audio_read_failed, "cannot stop microphone");
    }
    for (std::size_t i = 0; i < mic.headers.size(); ++i) {
        auto& header = mic.headers[(mic.current + i) % mic.headers.size()];
        if (header.dwBytesRecorded > 0) {
            watchdog.onAudio(GetTickCount64(), header.dwBytesRecorded);
            audio(header.lpData, header.dwBytesRecorded);
        }
    }
    if (const auto stall = watchdog.checkOnFinish(reachedDeadline); isMicrophoneStalled(stall)) {
        throw VoiceError(ErrorCode::audio_read_failed, microphoneStallDetail(stall));
    }
    return true;
}

}  // namespace jizhu::voice
