#include "dictation_state.h"

#include <cassert>
#include <initializer_list>
#include <iostream>
#include <optional>
#include <string>
#include <string_view>
#include <utility>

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

void testPermissionDeniedSelectsPrivacySettingsAction() {
    std::string buffer = "error 10 permission_denied microphone access denied for desktop apps\n";
    auto phase = jizhu::DictationPhase::loading;
    bool reusedWorker = true;
    bool errorSeen = false;
    jizhu::DictationErrorKind observedKind = jizhu::DictationErrorKind::fatal;
    jizhu::voice::ErrorCode observedCode = jizhu::voice::ErrorCode::unknown;
    jizhu::voice::ErrorAction observedAction = jizhu::voice::ErrorAction::dismiss;

    const bool shouldDisplay = jizhu::processDictationBuffer(
        buffer, phase, 10, reusedWorker,
        [](std::string_view, bool) { return true; },
        []() {},
        [&](jizhu::DictationErrorKind kind, jizhu::voice::ErrorCode code) {
            errorSeen = true;
            observedKind = kind;
            observedCode = code;
            observedAction = jizhu::dictationErrorAction(kind, code, phase == jizhu::DictationPhase::saving);
            phase = jizhu::DictationPhase::error;
        });

    assert(!shouldDisplay);
    assert(errorSeen);
    assert(phase == jizhu::DictationPhase::error);
    assert(observedKind == jizhu::DictationErrorKind::workerFailed);
    assert(observedCode == jizhu::voice::ErrorCode::permission_denied);
    assert(observedAction == jizhu::voice::ErrorAction::open_privacy_settings);
    assert(jizhu::dictationErrorAcceptsEnter(observedAction));
    assert(std::wstring_view(jizhu::voice::errorMessage(observedCode)) ==
           L"未获得麦克风权限，请在系统隐私设置中开启");
    assert(std::wstring_view(jizhu::voice::errorHint(observedAction)) ==
           L"Enter 打开隐私设置    Esc 关闭");

    // Non-permission errors keep retryable action, while save failures stay dismiss-only.
    assert(jizhu::dictationErrorAction(jizhu::DictationErrorKind::workerFailed,
                                       jizhu::voice::ErrorCode::microphone_unavailable,
                                       false) == jizhu::voice::ErrorAction::retry);
    assert(jizhu::dictationErrorAcceptsEnter(jizhu::voice::ErrorAction::retry));
    assert(jizhu::dictationErrorAction(jizhu::DictationErrorKind::saveFailed,
                                       jizhu::voice::ErrorCode::permission_denied,
                                       false) == jizhu::voice::ErrorAction::dismiss);
    assert(jizhu::dictationErrorAction(jizhu::DictationErrorKind::fatal,
                                       jizhu::voice::ErrorCode::permission_denied,
                                       true) == jizhu::voice::ErrorAction::dismiss);
    assert(!jizhu::dictationErrorAcceptsEnter(jizhu::voice::ErrorAction::dismiss));
}

void testApplyQuoteParityTracksDraftPrefixAndHostParity() {
    using jizhu::QuoteParity;
    using jizhu::applyQuoteParity;

    // Empty prefix keeps default closed parity or preserves initial host parity.
    assert((applyQuoteParity(L"") == QuoteParity{false, false}));
    assert((applyQuoteParity(L"", QuoteParity{true, false}) == QuoteParity{true, false}));
    assert((applyQuoteParity(L"", QuoteParity{false, true}) == QuoteParity{false, true}));
    assert((applyQuoteParity(L"", QuoteParity{true, true}) == QuoteParity{true, true}));

    // Deleting an opening quote returns the prefix to closed parity.
    std::wstring draft = L"\u201C\u4F60\u597D";  // “你好
    assert((applyQuoteParity(draft) == QuoteParity{true, false}));
    draft.erase(0, 1);  // delete opening “ -> 你好
    assert((applyQuoteParity(draft) == QuoteParity{false, false}));

    // Cursor moves before, inside, and after quote pairs compute prefix-only parity.
    const std::wstring paired = L"\u524D\u201C\u4E2D\u201D\u540E";  // 前“中”后
    assert((applyQuoteParity(std::wstring_view(paired).substr(0, 1)) == QuoteParity{false, false}));
    assert((applyQuoteParity(std::wstring_view(paired).substr(0, 2)) == QuoteParity{true, false}));
    assert((applyQuoteParity(std::wstring_view(paired).substr(0, 3)) == QuoteParity{true, false}));
    assert((applyQuoteParity(std::wstring_view(paired).substr(0, 4)) == QuoteParity{false, false}));
    assert((applyQuoteParity(paired) == QuoteParity{false, false}));

    // Nested single and double quotes track independently across cursor positions.
    const std::wstring nested = L"\u201C\u5916\u2018\u5185\u2019\u5C3E\u201D";  // “外‘内’尾”
    assert((applyQuoteParity(std::wstring_view(nested).substr(0, 1)) == QuoteParity{true, false}));
    assert((applyQuoteParity(std::wstring_view(nested).substr(0, 3)) == QuoteParity{true, true}));
    assert((applyQuoteParity(std::wstring_view(nested).substr(0, 4)) == QuoteParity{true, true}));
    assert((applyQuoteParity(std::wstring_view(nested).substr(0, 5)) == QuoteParity{true, false}));
    assert((applyQuoteParity(nested) == QuoteParity{false, false}));

    // Initial host parity carries into the draft and can be closed or reopened.
    const QuoteParity hostDoubleOpen{true, false};
    assert((applyQuoteParity(L"\u6B63\u6587", hostDoubleOpen) == QuoteParity{true, false}));
    assert((applyQuoteParity(L"\u6B63\u6587\u201D", hostDoubleOpen) == QuoteParity{false, false}));
    assert((applyQuoteParity(L"\u6B63\u6587\u201D\u201C", hostDoubleOpen) == QuoteParity{true, false}));

    // Unclosed committed draft carries open parity into the host field.
    const std::wstring unclosedDouble = L"\u4ED6\u8BF4\u201C\u4F60\u597D";  // 他说“你好
    assert((applyQuoteParity(unclosedDouble) == QuoteParity{true, false}));
    const std::wstring unclosedBoth = L"\u201C\u5F15\u7528\u2018\u8BCD";  // “引用‘词
    assert((applyQuoteParity(unclosedBoth) == QuoteParity{true, true}));

    // ASCII quotes do not alter Chinese smart-quote parity.
    assert((applyQuoteParity(L"\"hello\" 'world'", QuoteParity{true, true}) == QuoteParity{true, true}));
}

void testModifierKeydownQuotePreservation() {
    using jizhu::QuoteParity;
    using jizhu::applyQuoteParity;
    using jizhu::modifierKeydownPreservesQuotes;

    constexpr std::uint64_t kVkControl = 0x11u;
    constexpr std::uint64_t kVkMenu = 0x12u;
    constexpr std::uint64_t kVkLeft = 0x25u;
    constexpr std::uint64_t kVkLWin = 0x5Bu;
    constexpr std::uint64_t kVkRWin = 0x5Cu;
    constexpr std::uint64_t kVkLControl = 0xA2u;
    constexpr std::uint64_t kVkRControl = 0xA3u;
    constexpr std::uint64_t kVkLMenu = 0xA4u;
    constexpr std::uint64_t kVkRMenu = 0xA5u;

    // Pure Ctrl keydowns preserve quote parity.
    assert(modifierKeydownPreservesQuotes(kVkControl, true, false, false));
    assert(modifierKeydownPreservesQuotes(kVkLControl, true, false, false));
    assert(modifierKeydownPreservesQuotes(kVkRControl, true, false, false));

    // Pure Alt keydowns preserve quote parity.
    assert(modifierKeydownPreservesQuotes(kVkMenu, false, true, false));
    assert(modifierKeydownPreservesQuotes(kVkLMenu, false, true, false));
    assert(modifierKeydownPreservesQuotes(kVkRMenu, false, true, false));

    // Ctrl-then-Alt sequence leading into Ctrl+Alt+J keeps open double-quote parity intact.
    {
        QuoteParity editorQuotes = applyQuoteParity(L"\u201C");  // “
        assert((editorQuotes == QuoteParity{true, false}));
        if (!modifierKeydownPreservesQuotes(kVkControl, true, false, false)) editorQuotes = {};
        if (!modifierKeydownPreservesQuotes(kVkMenu, true, true, false)) editorQuotes = {};
        assert((editorQuotes == QuoteParity{true, false}));
        // Draft editing, commit, and cancel all see hostQuotes_ = {true, false}.
        assert((applyQuoteParity(L"\u4F60\u597D", editorQuotes) == QuoteParity{true, false}));
        assert((applyQuoteParity(L"\u4F60\u597D\u201D", editorQuotes) == QuoteParity{false, false}));
    }

    // Alt-then-Ctrl sequence leading into Ctrl+Alt+J keeps open single-quote parity intact.
    {
        QuoteParity editorQuotes = applyQuoteParity(L"\u2018");  // ‘
        assert((editorQuotes == QuoteParity{false, true}));
        if (!modifierKeydownPreservesQuotes(kVkLMenu, false, true, false)) editorQuotes = {};
        if (!modifierKeydownPreservesQuotes(kVkLControl, true, true, false)) editorQuotes = {};
        assert((editorQuotes == QuoteParity{false, true}));
        // Nested double quote inside open single quote preserves both during draft editing and commit.
        assert((applyQuoteParity(L"\u201C\u5185", editorQuotes) == QuoteParity{true, true}));
        assert((applyQuoteParity(L"\u201C\u5185\u201D", editorQuotes) == QuoteParity{false, true}));
        assert((applyQuoteParity(L"\u201C\u5185\u201D\u2019", editorQuotes) == QuoteParity{false, false}));
    }

    // Ctrl+V preserves quote parity, while Alt+V, Ctrl+Alt+V, and Win+V clear it.
    assert(modifierKeydownPreservesQuotes('V', true, false, false));
    assert(!modifierKeydownPreservesQuotes('V', false, true, false));
    assert(!modifierKeydownPreservesQuotes('V', true, true, false));
    assert(!modifierKeydownPreservesQuotes('V', false, false, true));
    assert(!modifierKeydownPreservesQuotes('V', true, false, true));

    // Win modifier keys clear quote parity alone or combined with Ctrl/Alt.
    assert(!modifierKeydownPreservesQuotes(kVkLWin, false, false, true));
    assert(!modifierKeydownPreservesQuotes(kVkRWin, false, false, true));
    assert(!modifierKeydownPreservesQuotes(kVkControl, true, false, true));
    assert(!modifierKeydownPreservesQuotes(kVkMenu, false, true, true));
    assert(!modifierKeydownPreservesQuotes(kVkLWin, true, true, true));

    // Non-modifier shortcut chords clear quote parity.
    assert(!modifierKeydownPreservesQuotes('Z', true, false, false));
    assert(!modifierKeydownPreservesQuotes('A', true, false, false));
    assert(!modifierKeydownPreservesQuotes('C', true, false, false));
    assert(!modifierKeydownPreservesQuotes('J', true, false, false));
    assert(!modifierKeydownPreservesQuotes(kVkLeft, false, true, false));
    assert(!modifierKeydownPreservesQuotes('A', false, true, false));
    assert(!modifierKeydownPreservesQuotes('J', true, true, false));
    assert(!modifierKeydownPreservesQuotes('D', false, false, true));

    // Calls without active modifiers do not claim modifier quote preservation.
    assert(!modifierKeydownPreservesQuotes(kVkControl, false, false, false));
    assert(!modifierKeydownPreservesQuotes(kVkMenu, false, false, false));
    assert(!modifierKeydownPreservesQuotes('V', false, false, false));
}

void testSynchronousLockToleranceInDictationHandlers() {
    using jizhu::EditSessionStatus;
    using jizhu::PreservedKeyAction;
    using jizhu::VoiceKeyAction;
    using jizhu::resolvePreservedKeyAction;
    using jizhu::resolveVoiceKeyAction;

    // 1. Direct decision-table verification for resolveVoiceKeyAction.
    // OnTestKeyDown (test == true) with TF_E_SYNCHRONOUS never cancels or flags commit failure.
    assert(resolveVoiceKeyAction(EditSessionStatus::synchronous_lock, true, true) == VoiceKeyAction::none);
    assert(resolveVoiceKeyAction(EditSessionStatus::synchronous_lock, false, true) == VoiceKeyAction::none);

    // OnKeyDown (test == false) with TF_E_SYNCHRONOUS keeps non-commit keys open and flags retry on commit.
    assert(resolveVoiceKeyAction(EditSessionStatus::synchronous_lock, false, false) == VoiceKeyAction::none);
    assert(resolveVoiceKeyAction(EditSessionStatus::synchronous_lock, true, false) == VoiceKeyAction::failed);

    // Non-transient failure (e.g. S_FALSE or E_FAIL) cancels non-commit keys and triggers commit retry on OnKeyDown.
    assert(resolveVoiceKeyAction(EditSessionStatus::failed, false, true) == VoiceKeyAction::cancel);
    assert(resolveVoiceKeyAction(EditSessionStatus::failed, false, false) == VoiceKeyAction::cancel);
    assert(resolveVoiceKeyAction(EditSessionStatus::failed, true, true) == VoiceKeyAction::none);
    assert(resolveVoiceKeyAction(EditSessionStatus::failed, true, false) == VoiceKeyAction::failed);

    // Normal S_OK behavior remains unchanged.
    assert(resolveVoiceKeyAction(EditSessionStatus::ok, true, true) == VoiceKeyAction::none);
    assert(resolveVoiceKeyAction(EditSessionStatus::ok, false, true) == VoiceKeyAction::none);
    assert(resolveVoiceKeyAction(EditSessionStatus::ok, true, false) == VoiceKeyAction::inserted);
    assert(resolveVoiceKeyAction(EditSessionStatus::ok, false, false) == VoiceKeyAction::press);

    // 2. Direct decision-table verification for resolvePreservedKeyAction.
    assert(resolvePreservedKeyAction(EditSessionStatus::synchronous_lock) == PreservedKeyAction::keep);
    assert(resolvePreservedKeyAction(EditSessionStatus::failed) == PreservedKeyAction::cancel);
    assert(resolvePreservedKeyAction(EditSessionStatus::ok) == PreservedKeyAction::start);

    // 3. Simulated processor/dictation state harness matching JizhuInputProcessor::voice_key and OnPreservedKey.
    struct HandlerHarness {
        bool active = true;
        bool composing = false;
        std::wstring draft = L"机杼听写";
        std::size_t cursor = 4;
        bool retry = false;
        int cancelCalls = 0;
        int failedCalls = 0;
        int insertedCalls = 0;
        int pressCalls = 0;
        int editorResetCalls = 0;
        int startCalls = 0;

        bool voiceKey(EditSessionStatus status, bool scopeAllowed, bool commit, bool test) {
            bool eaten = true;
            if (status == EditSessionStatus::ok && !scopeAllowed) {
                active = false;
                draft.clear();
                cursor = 0;
                retry = false;
                ++cancelCalls;
                eaten = false;
                return eaten;
            }
            if (!active) return eaten;
            switch (resolveVoiceKeyAction(status, commit, test)) {
                case VoiceKeyAction::none:
                    break;
                case VoiceKeyAction::press:
                    ++pressCalls;
                    break;
                case VoiceKeyAction::inserted:
                    ++insertedCalls;
                    break;
                case VoiceKeyAction::failed:
                    retry = true;
                    ++failedCalls;
                    break;
                case VoiceKeyAction::cancel:
                    active = false;
                    draft.clear();
                    cursor = 0;
                    retry = false;
                    ++cancelCalls;
                    break;
            }
            return eaten;
        }

        bool preservedKey(EditSessionStatus status) {
            bool eaten = false;
            switch (resolvePreservedKeyAction(status)) {
                case PreservedKeyAction::keep:
                    break;
                case PreservedKeyAction::cancel:
                    active = false;
                    draft.clear();
                    cursor = 0;
                    retry = false;
                    composing = false;
                    ++cancelCalls;
                    ++editorResetCalls;
                    break;
                case PreservedKeyAction::start:
                    if (!composing) {
                        ++startCalls;
                        eaten = true;
                    }
                    break;
            }
            return eaten;
        }
    };

    // Acceptance criterion 1: TF_E_SYNCHRONOUS during OnTestKeyDown for commit key keeps eaten == true and skips failed().
    {
        HandlerHarness h;
        assert(h.voiceKey(EditSessionStatus::synchronous_lock, true, true, true));
        assert(h.active && h.draft == L"机杼听写" && !h.retry);
        assert(h.failedCalls == 0 && h.cancelCalls == 0 && h.insertedCalls == 0 && h.pressCalls == 0);
        const auto view = jizhu::buildDictationDisplay(jizhu::DictationPhase::editing, h.draft, h.cursor, h.retry);
        assert(view.visible && view.hint == L"← → 改稿    Enter 上屏    Esc 取消");
    }

    // Acceptance criterion 2: TF_E_SYNCHRONOUS during OnTestKeyDown or OnKeyDown for non-commit keys keeps active & draft.
    {
        HandlerHarness h;
        assert(h.voiceKey(EditSessionStatus::synchronous_lock, true, false, true));
        assert(h.voiceKey(EditSessionStatus::synchronous_lock, true, false, false));
        assert(h.active && h.draft == L"机杼听写" && !h.retry);
        assert(h.cancelCalls == 0 && h.failedCalls == 0 && h.pressCalls == 0);
    }

    // Acceptance criterion 3: TF_E_SYNCHRONOUS during OnKeyDown for commit key preserves draft and shows retry hint.
    {
        HandlerHarness h;
        assert(h.voiceKey(EditSessionStatus::synchronous_lock, true, true, false));
        assert(h.active && h.draft == L"机杼听写" && h.retry);
        assert(h.failedCalls == 1 && h.cancelCalls == 0 && h.insertedCalls == 0);
        const auto view = jizhu::buildDictationDisplay(jizhu::DictationPhase::editing, h.draft, h.cursor, h.retry);
        assert(view.visible && view.hint == L"上屏失败    Enter 重试    Esc 取消");
    }

    // Acceptance criterion 4: TF_E_SYNCHRONOUS in OnPreservedKey leaves dictation and editor untouched.
    {
        HandlerHarness h;
        h.composing = true;
        assert(!h.preservedKey(EditSessionStatus::synchronous_lock));
        assert(h.active && h.composing && h.draft == L"机杼听写");
        assert(h.cancelCalls == 0 && h.editorResetCalls == 0 && h.startCalls == 0);
    }

    // Acceptance criterion 5: Disallowed input scope (S_FALSE) in voice_key or OnPreservedKey cancels dictation and clears editor.
    {
        HandlerHarness h;
        assert(!h.voiceKey(EditSessionStatus::ok, false, true, false));
        assert(!h.active && h.draft.empty() && h.cancelCalls == 1);

        HandlerHarness h2;
        h2.composing = true;
        assert(!h2.preservedKey(EditSessionStatus::failed));
        assert(!h2.active && !h2.composing && h2.draft.empty());
        assert(h2.cancelCalls == 1 && h2.editorResetCalls == 1 && h2.startCalls == 0);
    }
}

void testMapDictationEditKeyCapsLockAndFallback() {
    using namespace jizhu::dictation_vk;
    using jizhu::mapDictationEditKey;

    auto seqCaps = [](std::initializer_list<std::pair<std::uint32_t, bool>> keys) {
        std::wstring out;
        for (auto [vk, shift] : keys) {
            const bool afterDigit = !out.empty() && out.back() >= L'0' && out.back() <= L'9';
            out += mapDictationEditKey(vk, shift, /*capsPassthrough=*/true, /*numpad=*/false, afterDigit);
        }
        return out;
    };

    // Caps Lock ASCII punctuation sequences in Chinese dictation editing.
    assert(seqCaps({{'A', false}, {'P', false}, {'I', false}, {kOemMinus, true}, {'K', false}, {'E', false}, {'Y', false}}) ==
           L"API_KEY");
    assert(seqCaps({{'H', false}, {'T', false}, {'T', false}, {'P', false}, {kOem1, true}, {kOem2, false}, {kOem2, false}}) ==
           L"HTTP://");
    assert(seqCaps({{'F', false}, {'O', false}, {'O', false}, {'9', true}, {'B', false}, {'A', false}, {'R', false}, {'0', true}}) ==
           L"FOO(BAR)");
    assert(seqCaps({{'F', false}, {'O', false}, {'O', false}, {kOemPeriod, false}, {'B', false}, {'A', false}, {'R', false}}) ==
           L"FOO.BAR");

    // Full ASCII OEM punctuation matrix under Caps Lock.
    assert(mapDictationEditKey(kOemComma, false, true, false, false) == L",");
    assert(mapDictationEditKey(kOemComma, true, true, false, false) == L"<");
    assert(mapDictationEditKey(kOemPeriod, false, true, false, false) == L".");
    assert(mapDictationEditKey(kOemPeriod, true, true, false, false) == L">");
    assert(mapDictationEditKey(kOem1, false, true, false, false) == L";");
    assert(mapDictationEditKey(kOem1, true, true, false, false) == L":");
    assert(mapDictationEditKey(kOem7, false, true, false, false) == L"'");
    assert(mapDictationEditKey(kOem7, true, true, false, false) == L"\"");
    assert(mapDictationEditKey(kOemMinus, false, true, false, false) == L"-");
    assert(mapDictationEditKey(kOemMinus, true, true, false, false) == L"_");
    assert(mapDictationEditKey(kOem2, false, true, false, false) == L"/");
    assert(mapDictationEditKey(kOem2, true, true, false, false) == L"?");
    assert(mapDictationEditKey(kOemPlus, false, true, false, false) == L"=");
    assert(mapDictationEditKey(kOemPlus, true, true, false, false) == L"+");
    assert(mapDictationEditKey(kOem3, false, true, false, false) == L"`");
    assert(mapDictationEditKey(kOem3, true, true, false, false) == L"~");
    assert(mapDictationEditKey(kOem4, false, true, false, false) == L"[");
    assert(mapDictationEditKey(kOem4, true, true, false, false) == L"{");
    assert(mapDictationEditKey(kOem5, false, true, false, false) == L"\\");
    assert(mapDictationEditKey(kOem5, true, true, false, false) == L"|");
    assert(mapDictationEditKey(kOem6, false, true, false, false) == L"]");
    assert(mapDictationEditKey(kOem6, true, true, false, false) == L"}");
    assert(mapDictationEditKey(kSpace, false, true, false, false) == L" ");

    // Shifted digits '0'-'9' map to ASCII symbols; unshifted stay digits.
    const std::wstring_view shiftedDigits = L")!@#$%^&*(";
    for (std::uint32_t d = 0; d < 10; ++d) {
        assert(mapDictationEditKey('0' + d, true, true, false, false) == std::wstring(1, shiftedDigits[d]));
        assert(mapDictationEditKey('0' + d, false, true, false, false) == std::wstring(1, static_cast<wchar_t>(L'0' + d)));
    }

    // Numpad keys always ignore Shift (both via VK_NUMPAD* and pre-normalized numpad=true).
    for (std::uint32_t d = 0; d < 10; ++d) {
        const std::wstring expected(1, static_cast<wchar_t>(L'0' + d));
        assert(mapDictationEditKey(kNumpad0 + d, true, true, false, false) == expected);
        assert(mapDictationEditKey(kNumpad0 + d, true, false, false, false) == expected);
        assert(mapDictationEditKey('0' + d, true, true, true, false) == expected);
    }
    assert(mapDictationEditKey(kAdd, true, true, false, false) == L"+");
    assert(mapDictationEditKey(kSubtract, true, true, false, false) == L"-");
    assert(mapDictationEditKey(kMultiply, true, true, false, false) == L"*");
    assert(mapDictationEditKey(kDivide, true, true, false, false) == L"/");
    assert(mapDictationEditKey(kDecimal, true, true, false, false) == L".");

    // Caps Lock off preserves Chinese comma, Chinese period, and decimal period after digits.
    assert(mapDictationEditKey(kOemComma, false, false, false, false) == L"，");
    assert(mapDictationEditKey(kOemPeriod, false, false, false, false) == L"。");
    assert(mapDictationEditKey(kOemPeriod, false, false, false, true) == L".");

    // VK_OEM_1 and VK_OEM_7 never fall through to raw wchar_t(key) even when Caps Lock is off.
    assert(mapDictationEditKey(kOem1, false, false, false, false) == L"；");
    assert(mapDictationEditKey(kOem1, true, false, false, false) == L"：");
    assert(mapDictationEditKey(kOem7, false, false, false, false).empty());
    assert(mapDictationEditKey(kOem7, true, false, false, false).empty());
}

void testDecoupledBackgroundSaveReceiptsAndFailures() {
    struct DecoupledHarness {
        jizhu::DictationPhase phase = jizhu::DictationPhase::loading;
        std::uint64_t session = 0;
        std::uint64_t savingSession = 0;
        bool reusedWorker = false;
        std::string buffer;
        std::wstring draft;
        int savedCalls = 0;
        int foregroundErrorCalls = 0;
        int saveErrorCalls = 0;
        std::optional<jizhu::DictationErrorKind> lastForegroundError;
        std::optional<jizhu::DictationErrorKind> lastSaveError;
        std::optional<jizhu::voice::ErrorCode> lastSaveErrorCode;

        bool feed(std::string_view chunk) {
            buffer.append(chunk.data(), chunk.size());
            return jizhu::processDictationBuffer(
                buffer, phase, session, savingSession, reusedWorker,
                [this](std::string_view payload, bool) {
                    draft = asciiToWide(payload);
                    return true;
                },
                [this]() { ++savedCalls; },
                [this](jizhu::DictationErrorKind kind, jizhu::voice::ErrorCode) {
                    ++foregroundErrorCalls;
                    lastForegroundError = kind;
                    phase = jizhu::DictationPhase::error;
                },
                [this](jizhu::DictationErrorKind kind, jizhu::voice::ErrorCode code) {
                    ++saveErrorCalls;
                    lastSaveError = kind;
                    lastSaveErrorCode = code;
                });
        }
    };

    // 1. Decoupled background save receipt completes silently without foreground redraws or errors.
    {
        DecoupledHarness h;
        h.savingSession = 3;
        assert(jizhu::shouldKeepDictationPolling(false, h.savingSession, false));

        assert(!h.feed("LOG diagnostic line\npartial 2 stale\nsaved 2\nsaved 3"));
        assert(h.savingSession == 3);
        assert(h.savedCalls == 0 && h.saveErrorCalls == 0 && h.foregroundErrorCalls == 0);
        assert(h.buffer == "saved 3");

        assert(!h.feed("\n"));
        assert(h.savingSession == 0);
        assert(h.savedCalls == 1 && h.saveErrorCalls == 0 && h.foregroundErrorCalls == 0);
        assert(!jizhu::shouldKeepDictationPolling(false, h.savingSession, false));
    }

    // 2. Background save storage_failed reports save failure without touching foreground state.
    {
        DecoupledHarness h;
        h.savingSession = 4;
        assert(!h.feed("error 4 storage_failed disk full\n"));
        assert(h.savingSession == 0);
        assert(h.savedCalls == 0 && h.foregroundErrorCalls == 0);
        assert(h.saveErrorCalls == 1);
        assert(h.lastSaveError == jizhu::DictationErrorKind::saveFailed);
        assert(h.lastSaveErrorCode == jizhu::voice::ErrorCode::storage_failed);
    }

    // 3. Fatal worker line during background-only save reports fatal save error only.
    {
        DecoupledHarness h;
        h.savingSession = 5;
        assert(!h.feed("fatal storage_failed cannot write\n"));
        assert(h.savingSession == 0);
        assert(h.savedCalls == 0 && h.foregroundErrorCalls == 0);
        assert(h.saveErrorCalls == 1);
        assert(h.lastSaveError == jizhu::DictationErrorKind::fatal);
        assert(h.lastSaveErrorCode == jizhu::voice::ErrorCode::storage_failed);
    }

    // 4. Concurrent new dictation session while prior save succeeds on reused worker.
    {
        DecoupledHarness h;
        h.savingSession = 6;
        h.session = 7;
        h.phase = jizhu::DictationPhase::loading;
        h.reusedWorker = true;

        assert(h.feed("partial 5 stale\nsaved 6\nready 7\n"));
        assert(h.savingSession == 0);
        assert(h.savedCalls == 1 && h.saveErrorCalls == 0 && h.foregroundErrorCalls == 0);
        assert(h.phase == jizhu::DictationPhase::recording);
        assert(!h.reusedWorker);
    }

    // 5. Concurrent new dictation session survives prior save failure without losing ready reply.
    {
        DecoupledHarness h;
        h.savingSession = 8;
        h.session = 9;
        h.phase = jizhu::DictationPhase::loading;
        h.reusedWorker = true;

        assert(h.feed("error 8 storage_failed disk full\nready 9\npartial 9 hello\n"));
        assert(h.savingSession == 0);
        assert(h.savedCalls == 0 && h.foregroundErrorCalls == 0);
        assert(h.saveErrorCalls == 1);
        assert(h.lastSaveError == jizhu::DictationErrorKind::saveFailed);
        assert(h.lastSaveErrorCode == jizhu::voice::ErrorCode::storage_failed);
        assert(h.phase == jizhu::DictationPhase::recording);
        assert(!h.reusedWorker);
        assert(h.draft == L"hello");
    }

    // 6. Fatal worker crash while both background save and foreground dictation are active notifies both.
    {
        DecoupledHarness h;
        h.savingSession = 10;
        h.session = 11;
        h.phase = jizhu::DictationPhase::loading;

        assert(!h.feed("jizhu-windows-voice: fatal crash\n"));
        assert(h.savingSession == 0);
        assert(h.saveErrorCalls == 1 && h.lastSaveError == jizhu::DictationErrorKind::fatal);
        assert(h.foregroundErrorCalls == 1 && h.lastForegroundError == jizhu::DictationErrorKind::fatal);
        assert(h.phase == jizhu::DictationPhase::error);
    }

    // 7. Background polling, deferred alert presentation, and non-blocking Escape dismissal policies.
    assert(!jizhu::shouldKeepDictationPolling(false, 0, false));
    assert(jizhu::shouldKeepDictationPolling(true, 0, false));
    assert(jizhu::shouldKeepDictationPolling(false, 12, false));
    assert(jizhu::shouldKeepDictationPolling(false, 0, true));

    assert(jizhu::canShowBackgroundSaveAlert(false, true, true));
    assert(!jizhu::canShowBackgroundSaveAlert(true, true, true));
    assert(!jizhu::canShowBackgroundSaveAlert(false, false, true));
    assert(!jizhu::canShowBackgroundSaveAlert(false, true, false));

    assert(jizhu::shouldEatEscapeForSaveAlert(false, false, false, true));
    assert(!jizhu::shouldEatEscapeForSaveAlert(false, false, true, true));
    assert(!jizhu::shouldEatEscapeForSaveAlert(true, false, false, true));
    assert(!jizhu::shouldEatEscapeForSaveAlert(false, true, false, true));
    assert(!jizhu::shouldEatEscapeForSaveAlert(false, false, false, false));
}

void testFocusPollOutcomeForDictationAndSelection() {
    using jizhu::EditSessionStatus;
    using jizhu::FocusPollMode;
    using jizhu::FocusPollOutcome;
    using jizhu::resolveFocusPollOutcome;

    // Dictation mode refreshes caret/screen on S_OK without marking selectionFresh.
    assert((resolveFocusPollOutcome(FocusPollMode::dictation, true, EditSessionStatus::ok) ==
            FocusPollOutcome{true, false}));

    // Temporary TF_E_SYNCHRONOUS lock during dictation does not report focus loss.
    assert((resolveFocusPollOutcome(FocusPollMode::dictation, true, EditSessionStatus::synchronous_lock) ==
            FocusPollOutcome{true, false}));

    // Disallowed input scope (S_FALSE) or edit-session failure reports focus loss to cancel dictation.
    assert((resolveFocusPollOutcome(FocusPollMode::dictation, true, EditSessionStatus::failed) ==
            FocusPollOutcome{false, false}));

    // Unfocused context always reports focus loss regardless of edit session status.
    assert((resolveFocusPollOutcome(FocusPollMode::dictation, false, EditSessionStatus::ok) ==
            FocusPollOutcome{false, false}));
    assert((resolveFocusPollOutcome(FocusPollMode::dictation, false, EditSessionStatus::synchronous_lock) ==
            FocusPollOutcome{false, false}));

    // Normal selection mode marks selectionFresh only on S_OK, tolerates TF_E_SYNCHRONOUS, and fails on S_FALSE.
    assert((resolveFocusPollOutcome(FocusPollMode::selection, true, EditSessionStatus::ok) ==
            FocusPollOutcome{true, true}));
    assert((resolveFocusPollOutcome(FocusPollMode::selection, true, EditSessionStatus::synchronous_lock) ==
            FocusPollOutcome{true, false}));
    assert((resolveFocusPollOutcome(FocusPollMode::selection, true, EditSessionStatus::failed) ==
            FocusPollOutcome{false, false}));
    assert((resolveFocusPollOutcome(FocusPollMode::selection, false, EditSessionStatus::ok) ==
            FocusPollOutcome{false, false}));

    // Every visible dictation phase produces non-empty status or valid caret, so popup stays tracked.
    for (jizhu::DictationPhase phase : {jizhu::DictationPhase::loading, jizhu::DictationPhase::recording,
                                        jizhu::DictationPhase::stopping, jizhu::DictationPhase::editing}) {
        const auto view = jizhu::buildDictationDisplay(phase, L"测试草稿", 4, false);
        assert(view.visible);
        assert(!view.status.empty() || view.caret != std::wstring::npos);
    }
}

void testEmptyDraftEditingHintAndEnterCancelHelper() {
    using jizhu::DictationPhase;
    using jizhu::buildDictationDisplay;
    using jizhu::shouldCancelEmptyDraftOnEnter;

    // Empty editing draft without retry shows non-commit cancel hint and caret at 0.
    {
        const auto view = buildDictationDisplay(DictationPhase::editing, L"", 0, false);
        assert(view.visible);
        assert(view.status.empty());
        assert(view.hint == L"继续输入    Enter / Esc 取消");
        assert(view.caret == 0);
    }

    // Non-empty editing draft keeps the standard commit hint.
    {
        const auto view = buildDictationDisplay(DictationPhase::editing, L"测试草稿", 4, false);
        assert(view.visible);
        assert(view.status == L"测试草稿");
        assert(view.hint == L"← → 改稿    Enter 上屏    Esc 取消");
        assert(view.caret == 4);
    }

    // Retry mode keeps the retry hint regardless of draft content.
    {
        const auto nonEmptyRetry = buildDictationDisplay(DictationPhase::editing, L"测试草稿", 4, true);
        assert(nonEmptyRetry.visible);
        assert(nonEmptyRetry.hint == L"上屏失败    Enter 重试    Esc 取消");
        const auto emptyRetry = buildDictationDisplay(DictationPhase::editing, L"", 0, true);
        assert(emptyRetry.visible);
        assert(emptyRetry.hint == L"上屏失败    Enter 重试    Esc 取消");
    }

    // Enter cancels only when editing, not composing, and draft is empty.
    assert(shouldCancelEmptyDraftOnEnter(DictationPhase::editing, /*composing=*/false, /*draftEmpty=*/true));
    assert(!shouldCancelEmptyDraftOnEnter(DictationPhase::editing, /*composing=*/true, /*draftEmpty=*/true));
    assert(!shouldCancelEmptyDraftOnEnter(DictationPhase::editing, /*composing=*/false, /*draftEmpty=*/false));
    assert(!shouldCancelEmptyDraftOnEnter(DictationPhase::editing, /*composing=*/true, /*draftEmpty=*/false));

    // Other dictation phases never use the empty-draft Enter cancel path.
    for (DictationPhase phase : {DictationPhase::loading, DictationPhase::recording,
                                 DictationPhase::stopping, DictationPhase::saving, DictationPhase::error}) {
        assert(!shouldCancelEmptyDraftOnEnter(phase, false, true));
        assert(!shouldCancelEmptyDraftOnEnter(phase, true, true));
        assert(!shouldCancelEmptyDraftOnEnter(phase, false, false));
    }
}

}  // namespace

int main() {
    testSavingPhaseIgnoresStderrStaleAndPartialChunks();
    testSavingPhaseNonSavedReplyReportsSaveError();
    testSavingPhaseFatalLineReportsFatalError();
    testNormalLifecycleAndDisplayViews();
    testErrorRepliesAndDraftCap();
    testPermissionDeniedSelectsPrivacySettingsAction();
    testApplyQuoteParityTracksDraftPrefixAndHostParity();
    testModifierKeydownQuotePreservation();
    testSynchronousLockToleranceInDictationHandlers();
    testMapDictationEditKeyCapsLockAndFallback();
    testDecoupledBackgroundSaveReceiptsAndFailures();
    testFocusPollOutcomeForDictationAndSelection();
    testEmptyDraftEditingHintAndEnterCancelHelper();
    std::cout << "Dictation poll and display phase guard tests passed\n";
    return 0;
}
