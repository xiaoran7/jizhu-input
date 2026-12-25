#include "microphone.h"
#include "dictation_error.h"

#include <windows.h>
#include <mmsystem.h>
#include <array>
#include <stdexcept>

namespace jizhu::voice {
namespace {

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
        WAVEFORMATEX format{WAVE_FORMAT_PCM, 1, 16000, 32000, 2, 16, 0};
        if (!ready || waveInOpen(&input, WAVE_MAPPER, &format, reinterpret_cast<DWORD_PTR>(ready),
                                 0, CALLBACK_EVENT) != MMSYSERR_NOERROR) {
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
    const auto deadline = GetTickCount64() + 90000;
    for (;;) {
        const auto action = control();
        if (action == Control::cancel) return false;
        if (action == Control::stop || GetTickCount64() >= deadline) break;
        auto& header = mic.headers[mic.current];
        if (!(header.dwFlags & WHDR_DONE)) {
            if (WaitForSingleObject(mic.ready, 50) == WAIT_FAILED) {
                throw VoiceError(ErrorCode::audio_read_failed, "microphone error");
            }
            continue;
        }
        if (header.dwBytesRecorded) audio(header.lpData, header.dwBytesRecorded);
        mic.queue(header);
        mic.current = (mic.current + 1) % mic.headers.size();
    }
    // Reset returns the last, partly filled buffer too. Drain in recording order.
    if (waveInReset(mic.input) != MMSYSERR_NOERROR) {
        throw VoiceError(ErrorCode::audio_read_failed, "cannot stop microphone");
    }
    for (std::size_t i = 0; i < mic.headers.size(); ++i) {
        auto& header = mic.headers[(mic.current + i) % mic.headers.size()];
        if (header.dwBytesRecorded) audio(header.lpData, header.dwBytesRecorded);
    }
    return true;
}

}  // namespace jizhu::voice
