#include "../../windows-voice/microphone_stall.h"

#include <cassert>
#include <cstddef>
#include <cstdint>
#include <iostream>
#include <string_view>

using jizhu::voice::MicrophoneStallConfig;
using jizhu::voice::MicrophoneStallState;
using jizhu::voice::MicrophoneStallWatchdog;
using jizhu::voice::isMicrophoneStalled;
using jizhu::voice::kDefaultActiveAudioStallMs;
using jizhu::voice::kDefaultInitialAudioStallMs;
using jizhu::voice::kDefaultMaxCaptureMs;
using jizhu::voice::microphoneStallDetail;

namespace {

void testInitialFrameStallAndBluetoothGrace() {
    constexpr std::uint64_t kStart = 10000;
    MicrophoneStallWatchdog watchdog(kStart);

    assert(watchdog.startMs() == kStart);
    assert(watchdog.lastAudioMs() == kStart);
    assert(watchdog.capturedBytes() == 0);
    assert(!watchdog.hasAudio());
    assert(!isMicrophoneStalled(MicrophoneStallState::ok));
    assert(std::string_view(microphoneStallDetail(MicrophoneStallState::ok)).empty());

    // Stay healthy during startup grace window (e.g. slower Bluetooth HFP/SCO startup).
    for (std::uint64_t elapsed = 0; elapsed < kDefaultInitialAudioStallMs; elapsed += 50) {
        assert(watchdog.check(kStart + elapsed) == MicrophoneStallState::ok);
        assert(!watchdog.deadlineReached(kStart + elapsed));
    }

    // Stall trips at the bounded initial threshold instead of waiting 90 seconds.
    const auto stalled = watchdog.check(kStart + kDefaultInitialAudioStallMs);
    assert(stalled == MicrophoneStallState::initial_stall);
    assert(isMicrophoneStalled(stalled));
    assert(!std::string_view(microphoneStallDetail(stalled)).empty());

    // Receiving first non-empty buffer just before grace expires keeps capture healthy.
    MicrophoneStallWatchdog bluetooth(kStart);
    assert(bluetooth.check(kStart + kDefaultInitialAudioStallMs - 1) == MicrophoneStallState::ok);
    bluetooth.onAudio(kStart + kDefaultInitialAudioStallMs - 1, 3200);
    assert(bluetooth.hasAudio());
    assert(bluetooth.capturedBytes() == 3200);
    assert(bluetooth.lastAudioMs() == kStart + kDefaultInitialAudioStallMs - 1);
    assert(bluetooth.check(kStart + kDefaultInitialAudioStallMs + 100) == MicrophoneStallState::ok);
}

void testMidRecordingStall() {
    constexpr std::uint64_t kStart = 50000;
    MicrophoneStallWatchdog watchdog(kStart);

    // Deliver 2 seconds of 100 ms PCM frames (3200 bytes each).
    std::uint64_t now = kStart;
    for (int i = 0; i < 20; ++i) {
        now += 100;
        watchdog.onAudio(now, 3200);
        assert(watchdog.check(now) == MicrophoneStallState::ok);
    }
    const std::uint64_t lastAudio = now;
    assert(watchdog.capturedBytes() == 20u * 3200u);
    assert(watchdog.lastAudioMs() == lastAudio);

    // Simulate WinMM stopping WHDR_DONE (e.g. USB/Bluetooth unplug mid-recording).
    for (std::uint64_t wait = 50; wait < kDefaultActiveAudioStallMs; wait += 50) {
        assert(watchdog.check(lastAudio + wait) == MicrophoneStallState::ok);
    }
    const auto stalled = watchdog.check(lastAudio + kDefaultActiveAudioStallMs);
    assert(stalled == MicrophoneStallState::mid_stream_stall);
    assert(isMicrophoneStalled(stalled));
    assert(!std::string_view(microphoneStallDetail(stalled)).empty());
}

void testRepeatedZeroByteBuffersDoNotResetWatchdog() {
    // Initial repeated zero-byte buffers must still trip initial_stall.
    {
        constexpr std::uint64_t kStart = 1000;
        MicrophoneStallWatchdog watchdog(kStart);
        for (std::uint64_t elapsed = 100; elapsed < kDefaultInitialAudioStallMs; elapsed += 100) {
            watchdog.onAudio(kStart + elapsed, 0);
            assert(!watchdog.hasAudio());
            assert(watchdog.capturedBytes() == 0);
            assert(watchdog.lastAudioMs() == kStart);
            assert(watchdog.check(kStart + elapsed) == MicrophoneStallState::ok);
        }
        watchdog.onAudio(kStart + kDefaultInitialAudioStallMs, 0);
        assert(watchdog.check(kStart + kDefaultInitialAudioStallMs) ==
               MicrophoneStallState::initial_stall);
    }

    // Mid-stream repeated zero-byte buffers must still trip mid_stream_stall.
    {
        constexpr std::uint64_t kStart = 2000;
        MicrophoneStallWatchdog watchdog(kStart);
        watchdog.onAudio(kStart + 100, 3200);
        const std::uint64_t lastAudio = kStart + 100;
        for (std::uint64_t elapsed = 100; elapsed < kDefaultActiveAudioStallMs; elapsed += 100) {
            watchdog.onAudio(lastAudio + elapsed, 0);
            assert(watchdog.lastAudioMs() == lastAudio);
            assert(watchdog.capturedBytes() == 3200);
            assert(watchdog.check(lastAudio + elapsed) == MicrophoneStallState::ok);
        }
        watchdog.onAudio(lastAudio + kDefaultActiveAudioStallMs, 0);
        assert(watchdog.check(lastAudio + kDefaultActiveAudioStallMs) ==
               MicrophoneStallState::mid_stream_stall);
    }
}

void testSilentWorkingBuffersCompleteWithoutStall() {
    // Working microphone delivers non-empty 3200-byte silent PCM buffers every 100 ms.
    constexpr std::uint64_t kStart = 0;
    MicrophoneStallWatchdog watchdog(kStart);
    std::uint64_t now = kStart;
    for (int i = 0; i < 150; ++i) {
        now += 100;
        watchdog.onAudio(now, 3200);
        assert(watchdog.check(now) == MicrophoneStallState::ok);
    }
    assert(watchdog.hasAudio());
    assert(watchdog.capturedBytes() == 150u * 3200u);
    assert(watchdog.checkOnFinish(false) == MicrophoneStallState::ok);
    assert(watchdog.checkOnFinish(true) == MicrophoneStallState::ok);
}

void testEarlyCancelAndEarlyStopBehavior() {
    // Early cancel before any audio arrives: caller returns false before checking finish.
    {
        constexpr std::uint64_t kStart = 500;
        MicrophoneStallWatchdog watchdog(kStart);
        assert(watchdog.check(kStart + 250) == MicrophoneStallState::ok);
        assert(!watchdog.deadlineReached(kStart + 250));
    }

    // Early manual stop with captured audio succeeds cleanly.
    {
        constexpr std::uint64_t kStart = 500;
        MicrophoneStallWatchdog watchdog(kStart);
        watchdog.onAudio(kStart + 100, 3200);
        watchdog.onAudio(kStart + 200, 3200);
        assert(watchdog.check(kStart + 250) == MicrophoneStallState::ok);
        assert(watchdog.checkOnFinish(false) == MicrophoneStallState::ok);
    }

    // Early manual stop before first buffer (reachedDeadline == false) does not force
    // audio_read_failed, allowing downstream empty_speech reporting.
    {
        constexpr std::uint64_t kStart = 500;
        MicrophoneStallWatchdog watchdog(kStart);
        assert(watchdog.checkOnFinish(false) == MicrophoneStallState::ok);
    }
}

void testDeadlineWithoutAudioAndNonMonotonicClock() {
    // Reaching 90-second deadline with zero captured bytes reports deadline_without_audio.
    {
        constexpr std::uint64_t kStart = 1000;
        MicrophoneStallWatchdog watchdog(kStart);
        assert(!watchdog.deadlineReached(kStart + kDefaultMaxCaptureMs - 1));
        assert(watchdog.deadlineReached(kStart + kDefaultMaxCaptureMs));
        const auto finish = watchdog.checkOnFinish(true);
        assert(finish == MicrophoneStallState::deadline_without_audio);
        assert(isMicrophoneStalled(finish));
        assert(!std::string_view(microphoneStallDetail(finish)).empty());
    }

    // Custom config where maxCaptureMs < initialAudioStallMs still flags deadline_without_audio.
    {
        constexpr std::uint64_t kStart = 1000;
        MicrophoneStallConfig cfg;
        cfg.maxCaptureMs = 1000;
        cfg.initialAudioStallMs = 4000;
        cfg.activeAudioStallMs = 3000;
        MicrophoneStallWatchdog watchdog(kStart, cfg);
        assert(watchdog.check(kStart + 999) == MicrophoneStallState::ok);
        assert(watchdog.check(kStart + 1000) == MicrophoneStallState::deadline_without_audio);
    }

    // Non-monotonic timestamp before start/lastAudio must not underflow into a false stall.
    {
        constexpr std::uint64_t kStart = 5000;
        MicrophoneStallWatchdog watchdog(kStart);
        assert(!watchdog.deadlineReached(kStart - 100));
        assert(watchdog.check(kStart - 100) == MicrophoneStallState::ok);
        watchdog.onAudio(kStart + 200, 3200);
        assert(watchdog.check(kStart + 100) == MicrophoneStallState::ok);
        // Out-of-order audio timestamp must not move lastAudioMs backwards.
        watchdog.onAudio(kStart + 150, 3200);
        assert(watchdog.lastAudioMs() == kStart + 200);
        assert(watchdog.capturedBytes() == 6400);
    }
}

}  // namespace

int main() {
    testInitialFrameStallAndBluetoothGrace();
    testMidRecordingStall();
    testRepeatedZeroByteBuffersDoNotResetWatchdog();
    testSilentWorkingBuffersCompleteWithoutStall();
    testEarlyCancelAndEarlyStopBehavior();
    testDeadlineWithoutAudioAndNonMonotonicClock();
    std::cout << "microphone_stall_test passed\n";
    return 0;
}
