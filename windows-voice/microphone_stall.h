#pragma once

#include <cstddef>
#include <cstdint>

namespace jizhu::voice {

inline constexpr std::uint64_t kDefaultMaxCaptureMs = 90000;
inline constexpr std::uint64_t kDefaultInitialAudioStallMs = 4000;
inline constexpr std::uint64_t kDefaultActiveAudioStallMs = 3000;

struct MicrophoneStallConfig {
    std::uint64_t maxCaptureMs = kDefaultMaxCaptureMs;
    std::uint64_t initialAudioStallMs = kDefaultInitialAudioStallMs;
    std::uint64_t activeAudioStallMs = kDefaultActiveAudioStallMs;
};

enum class MicrophoneStallState {
    ok,
    initial_stall,
    mid_stream_stall,
    deadline_without_audio,
};

constexpr bool isMicrophoneStalled(MicrophoneStallState state) noexcept {
    return state != MicrophoneStallState::ok;
}

constexpr const char* microphoneStallDetail(MicrophoneStallState state) noexcept {
    switch (state) {
        case MicrophoneStallState::initial_stall:
            return "microphone produced no initial audio";
        case MicrophoneStallState::mid_stream_stall:
            return "microphone audio stream stalled";
        case MicrophoneStallState::deadline_without_audio:
            return "microphone capture ended with no audio";
        case MicrophoneStallState::ok:
            return "";
    }
    return "";
}

class MicrophoneStallWatchdog {
public:
    explicit constexpr MicrophoneStallWatchdog(
        std::uint64_t startMs,
        MicrophoneStallConfig config = {}) noexcept
        : startMs_(startMs), lastAudioMs_(startMs), config_(config) {}

    constexpr void onAudio(std::uint64_t nowMs, std::size_t bytes) noexcept {
        if (bytes == 0) return;
        capturedBytes_ += bytes;
        hasAudio_ = true;
        if (nowMs >= lastAudioMs_) lastAudioMs_ = nowMs;
    }

    constexpr bool deadlineReached(std::uint64_t nowMs) const noexcept {
        return elapsedSince(startMs_, nowMs) >= config_.maxCaptureMs;
    }

    constexpr MicrophoneStallState check(std::uint64_t nowMs) const noexcept {
        if (!hasAudio_) {
            if (elapsedSince(startMs_, nowMs) >= config_.initialAudioStallMs) {
                return MicrophoneStallState::initial_stall;
            }
            if (deadlineReached(nowMs)) {
                return MicrophoneStallState::deadline_without_audio;
            }
            return MicrophoneStallState::ok;
        }
        if (elapsedSince(lastAudioMs_, nowMs) >= config_.activeAudioStallMs) {
            return MicrophoneStallState::mid_stream_stall;
        }
        return MicrophoneStallState::ok;
    }

    constexpr MicrophoneStallState checkOnFinish(bool reachedDeadline) const noexcept {
        if (reachedDeadline && capturedBytes_ == 0) {
            return MicrophoneStallState::deadline_without_audio;
        }
        return MicrophoneStallState::ok;
    }

    constexpr std::uint64_t startMs() const noexcept { return startMs_; }
    constexpr std::uint64_t lastAudioMs() const noexcept { return lastAudioMs_; }
    constexpr std::size_t capturedBytes() const noexcept { return capturedBytes_; }
    constexpr bool hasAudio() const noexcept { return hasAudio_; }

private:
    static constexpr std::uint64_t elapsedSince(std::uint64_t startMs,
                                                std::uint64_t nowMs) noexcept {
        return nowMs >= startMs ? (nowMs - startMs) : 0;
    }

    std::uint64_t startMs_ = 0;
    std::uint64_t lastAudioMs_ = 0;
    std::size_t capturedBytes_ = 0;
    bool hasAudio_ = false;
    MicrophoneStallConfig config_{};
};

}  // namespace jizhu::voice
