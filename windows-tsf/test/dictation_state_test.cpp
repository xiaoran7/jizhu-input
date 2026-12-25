#include "dictation_state.h"

#include <cassert>
#include <iostream>
#include <optional>
#include <string>
#include <string_view>

namespace {

std::wstring asciiToWide(std::string_view value) {
    return std::wstring(value.begin(), value.end());
}

struct PollHarness {
    jizhu::DictationPhase phase = jizhu::DictationPhase::loading;
    std::uint64_t session = 1;
    bool reusedWorker = false;
    std::string buffer;
    std::wstring draft;
    std::size_t cursor = 0;
    bool retry = false;
    std::size_t maxDraft = 4096;

    int displayCalls = 0;
    int savedCalls = 0;
    std::optional<jizhu::DictationErrorKind> lastError;
    jizhu::DictationDisplayView lastView;

    void feed(std::string_view chunk) {
        buffer.append(chunk.data(), chunk.size());
        const bool shouldDisplay = jizhu::processDictationBuffer(
            buffer, phase, session, reusedWorker,
            [this](std::string_view payload, bool) {
                draft = asciiToWide(payload);
                if (draft.size() > maxDraft) {
                    phase = jizhu::DictationPhase::error;
                    return false;
                }
                cursor = draft.size();
                return true;
            },
            [this]() { ++savedCalls; },
            [this](jizhu::DictationErrorKind kind) {
                lastError = kind;
                phase = jizhu::DictationPhase::error;
            });
        if (shouldDisplay) display();
    }

    void display() {
        if (!jizhu::dictationPhaseVisible(phase)) return;
        const auto view = jizhu::buildDictationDisplay(phase, draft, cursor, retry);
        if (!view.visible) return;
        ++displayCalls;
        lastView = view;
    }
};

void testSavingPhaseIgnoresStderrStaleAndPartialChunks() {
    PollHarness harness;
    harness.phase = jizhu::DictationPhase::saving;
    harness.session = 3;
    harness.draft = L"committed text";
    harness.cursor = harness.draft.size();

    // Direct display() during saving must stay hidden.
    harness.display();
    assert(harness.displayCalls == 0);
    assert(!jizhu::buildDictationDisplay(jizhu::DictationPhase::saving, harness.draft, harness.cursor, false).visible);

    // Merged stderr lines must not reopen the popup.
    harness.feed("LOG (VoskAPI:ReadDataFiles():model.cc:213) Decoding params\r\n");
    assert(harness.displayCalls == 0);
    assert(harness.savedCalls == 0);
    assert(!harness.lastError.has_value());
    assert(harness.phase == jizhu::DictationPhase::saving);
    assert(harness.buffer.empty());

    // Stale replies from older sessions must not reopen the popup.
    harness.feed("partial 2 old text\nfinal 2 older final\nsaved 2\n");
    assert(harness.displayCalls == 0);
    assert(harness.savedCalls == 0);
    assert(!harness.lastError.has_value());
    assert(harness.phase == jizhu::DictationPhase::saving);
    assert(harness.buffer.empty());

    // Incomplete chunk without a newline stays buffered and does not redraw.
    harness.feed("saved 3");
    assert(harness.displayCalls == 0);
    assert(harness.savedCalls == 0);
    assert(!harness.lastError.has_value());
    assert(harness.buffer == "saved 3");

    // Completing the newline triggers saved completion without reopening the popup.
    harness.feed("\n");
    assert(harness.displayCalls == 0);
    assert(harness.savedCalls == 1);
    assert(!harness.lastError.has_value());
    assert(harness.buffer.empty());
}

void testSavingPhaseNonSavedReplyReportsSaveError() {
    PollHarness harness;
    harness.phase = jizhu::DictationPhase::saving;
    harness.session = 4;

    harness.feed("LOG diagnostic line\nerror 4 disk full\n");
    assert(harness.displayCalls == 0);
    assert(harness.savedCalls == 0);
    assert(harness.lastError == jizhu::DictationErrorKind::saveFailed);
    assert(harness.phase == jizhu::DictationPhase::error);

    // Direct display() during error must not overwrite the active error toast.
    harness.display();
    assert(harness.displayCalls == 0);
    assert(!jizhu::buildDictationDisplay(jizhu::DictationPhase::error, L"draft", 5, false).visible);
}

void testSavingPhaseFatalLineReportsFatalError() {
    PollHarness harness;
    harness.phase = jizhu::DictationPhase::saving;
    harness.session = 5;

    harness.feed("jizhu-windows-voice: fatal crash\n");
    assert(harness.displayCalls == 0);
    assert(harness.savedCalls == 0);
    assert(harness.lastError == jizhu::DictationErrorKind::fatal);
    assert(harness.phase == jizhu::DictationPhase::error);
}

void testNormalLifecycleAndDisplayViews() {
    PollHarness harness;
    harness.phase = jizhu::DictationPhase::loading;
    harness.session = 2;
    harness.reusedWorker = true;

    // Initial loading prompt.
    const auto loadingView = jizhu::buildDictationDisplay(harness.phase, harness.draft, harness.cursor, false);
    assert(loadingView.visible);
    assert(loadingView.status == L"正在加载语音模型");
    assert(loadingView.hint == L"Esc 取消");
    assert(loadingView.caret == std::wstring::npos);

    // Stderr and stale lines during loading do not trigger redraws or state changes.
    harness.feed("LOG loading model\nready 1\n");
    assert(harness.phase == jizhu::DictationPhase::loading);
    assert(harness.reusedWorker);
    assert(harness.displayCalls == 0);

    // Ready for current session transitions loading -> recording and updates popup.
    harness.feed("ready 2\n");
    assert(harness.phase == jizhu::DictationPhase::recording);
    assert(!harness.reusedWorker);
    assert(harness.displayCalls == 1);
    assert(harness.lastView.status == L"正在听…");
    assert(harness.lastView.hint == L"Enter 说完了    Esc 取消");
    assert(harness.lastView.caret == std::wstring::npos);

    // Duplicate ready in recording does not trigger a redundant redraw.
    harness.feed("ready 2\n");
    assert(harness.displayCalls == 1);

    // Incomplete partial chunk stays buffered without redraw until newline arrives.
    harness.feed("partial 2 hel");
    assert(harness.displayCalls == 1);
    assert(harness.buffer == "partial 2 hel");

    harness.feed("lo\n");
    assert(harness.displayCalls == 2);
    assert(harness.draft == L"hello");
    assert(harness.cursor == 5);
    assert(harness.lastView.status == L"hello");
    assert(harness.lastView.hint == L"Enter 说完了    Esc 取消");

    // Stopping phase preserves stopping hint on partial updates.
    harness.phase = jizhu::DictationPhase::stopping;
    harness.feed("partial 2 hello world\n");
    assert(harness.phase == jizhu::DictationPhase::stopping);
    assert(harness.displayCalls == 3);
    assert(harness.lastView.status == L"hello world");
    assert(harness.lastView.hint == L"正在识别…    Esc 取消");

    // Final transitions to editing with caret and editing hint.
    harness.feed("final 2 hello world!\n");
    assert(harness.phase == jizhu::DictationPhase::editing);
    assert(harness.displayCalls == 4);
    assert(harness.lastView.status == L"hello world!");
    assert(harness.lastView.hint == L"← → 改稿    Enter 上屏    Esc 取消");
    assert(harness.lastView.caret == 12);

    // Retry state in editing shows retry hint.
    harness.retry = true;
    harness.display();
    assert(harness.displayCalls == 5);
    assert(harness.lastView.hint == L"上屏失败    Enter 重试    Esc 取消");
}

void testErrorRepliesAndDraftCap() {
    {
        PollHarness harness;
        harness.phase = jizhu::DictationPhase::stopping;
        harness.session = 7;
        harness.feed("error 7 empty recognition result\n");
        assert(harness.displayCalls == 0);
        assert(harness.lastError == jizhu::DictationErrorKind::emptyRecognition);
        assert(harness.phase == jizhu::DictationPhase::error);
    }
    {
        PollHarness harness;
        harness.phase = jizhu::DictationPhase::recording;
        harness.session = 8;
        harness.feed("error 8 microphone unavailable\n");
        assert(harness.displayCalls == 0);
        assert(harness.lastError == jizhu::DictationErrorKind::workerFailed);
        assert(harness.phase == jizhu::DictationPhase::error);
    }
    {
        PollHarness harness;
        harness.phase = jizhu::DictationPhase::recording;
        harness.session = 9;
        harness.maxDraft = 4;
        harness.feed("partial 9 12345\n");
        assert(harness.displayCalls == 0);
        assert(harness.phase == jizhu::DictationPhase::error);
    }
}

}  // namespace

int main() {
    testSavingPhaseIgnoresStderrStaleAndPartialChunks();
    testSavingPhaseNonSavedReplyReportsSaveError();
    testSavingPhaseFatalLineReportsFatalError();
    testNormalLifecycleAndDisplayViews();
    testErrorRepliesAndDraftCap();
    std::cout << "Dictation poll and display phase guard tests passed\n";
    return 0;
}
