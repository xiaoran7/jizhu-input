#pragma once

#include "../../windows-voice/dictation_error.h"

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <type_traits>

namespace jizhu {

enum class DictationPhase { loading, recording, stopping, editing, saving, error };

constexpr bool dictationPhaseVisible(DictationPhase phase) noexcept {
    return phase != DictationPhase::saving && phase != DictationPhase::error;
}

using WorkerReply = voice::WorkerReply;

inline bool parseSessionId(std::string_view token, std::uint64_t& out) noexcept {
    return voice::parseSessionId(token, out);
}

inline bool parseReply(std::string_view line, WorkerReply& out) noexcept {
    return voice::parseWorkerReply(line, out);
}

enum class DictationErrorKind {
    fatal,
    saveFailed,
    emptyRecognition,
    workerFailed,
};

constexpr voice::ErrorAction dictationErrorAction(DictationErrorKind kind, voice::ErrorCode code,
                                                  bool saving) noexcept {
    if (saving || kind == DictationErrorKind::saveFailed) return voice::ErrorAction::dismiss;
    return voice::errorActionFor(code, true);
}

constexpr bool dictationErrorAcceptsEnter(voice::ErrorAction action) noexcept {
    return action != voice::ErrorAction::dismiss;
}

constexpr bool shouldKeepDictationPolling(bool foregroundActive, std::uint64_t savingSession,
                                          bool hasPendingSaveAlert) noexcept {
    return foregroundActive || savingSession != 0 || hasPendingSaveAlert;
}

constexpr bool canShowBackgroundSaveAlert(bool foregroundActive, bool editorIdle,
                                          bool editorFocused) noexcept {
    return !foregroundActive && editorIdle && editorFocused;
}

constexpr bool shouldEatEscapeForSaveAlert(bool ctrl, bool otherModifier, bool editorComposing,
                                           bool showingSaveAlert) noexcept {
    return !ctrl && !otherModifier && !editorComposing && showingSaveAlert;
}

template <typename OnDraft, typename OnSaved, typename OnError, typename OnSaveError>
bool processDictationBuffer(std::string& buffer, DictationPhase& phase, std::uint64_t session,
                            std::uint64_t& savingSession, bool& reusedWorker, OnDraft&& onDraft,
                            OnSaved&& onSaved, OnError&& onError, OnSaveError&& onSaveError) {
    auto reportError = [&](DictationErrorKind kind, voice::ErrorCode code) {
        if constexpr (std::is_invocable_v<OnError&, DictationErrorKind, voice::ErrorCode>) {
            onError(kind, code);
        } else {
            onError(kind);
        }
    };
    auto reportSaveError = [&](DictationErrorKind kind, voice::ErrorCode code) {
        if constexpr (std::is_invocable_v<OnSaveError&, DictationErrorKind, voice::ErrorCode>) {
            onSaveError(kind, code);
        } else {
            onSaveError(kind);
        }
    };
    bool visibleChanged = false;
    std::size_t end = 0;
    while ((end = buffer.find('\n')) != std::string::npos) {
        auto line = buffer.substr(0, end);
        if (!line.empty() && line.back() == '\r') line.pop_back();
        buffer.erase(0, end + 1);
        WorkerReply reply;
        if (!parseReply(line, reply)) continue;
        if (reply.fatal) {
            if (savingSession != 0) {
                savingSession = 0;
                reportSaveError(DictationErrorKind::fatal, reply.error);
            }
            if (session != 0) {
                reportError(DictationErrorKind::fatal, reply.error);
            }
            return false;
        }
        if (savingSession != 0 && reply.id == savingSession) {
            savingSession = 0;
            if (reply.verb == "saved") {
                onSaved();
            } else {
                reportSaveError(DictationErrorKind::saveFailed, reply.error);
            }
            if (session == 0) return false;
            continue;
        }
        if (session == 0 || reply.id != session) continue;
        if (phase == DictationPhase::saving) {
            if (reply.verb == "saved") onSaved();
            else reportError(DictationErrorKind::saveFailed, reply.error);
            return false;
        }
        if (reply.verb == "ready") {
            if (phase == DictationPhase::loading) {
                phase = DictationPhase::recording;
                reusedWorker = false;
                visibleChanged = true;
            }
        } else if (reply.verb == "partial" || reply.verb == "final") {
            const bool isFinal = reply.verb == "final";
            if (!onDraft(reply.payload, isFinal)) return false;
            if (isFinal) phase = DictationPhase::editing;
            visibleChanged = true;
        } else if (reply.verb == "error") {
            const bool empty = reply.error == voice::ErrorCode::empty_speech;
            reportError(empty ? DictationErrorKind::emptyRecognition : DictationErrorKind::workerFailed, reply.error);
            return false;
        }
    }
    return session != 0 && visibleChanged && dictationPhaseVisible(phase);
}

template <typename OnDraft, typename OnSaved, typename OnError>
bool processDictationBuffer(std::string& buffer, DictationPhase& phase, std::uint64_t session,
                            bool& reusedWorker, OnDraft&& onDraft, OnSaved&& onSaved, OnError&& onError) {
    std::uint64_t noSaving = 0;
    return processDictationBuffer(buffer, phase, session, noSaving, reusedWorker,
                                  std::forward<OnDraft>(onDraft), std::forward<OnSaved>(onSaved),
                                  std::forward<OnError>(onError), [](DictationErrorKind, voice::ErrorCode) {});
}

struct QuoteParity {
    bool double_open = false;
    bool single_open = false;
    constexpr bool operator==(const QuoteParity&) const noexcept = default;
};

constexpr QuoteParity applyQuoteParity(std::wstring_view text, QuoteParity parity = {}) noexcept {
    for (wchar_t ch : text) {
        if (ch == L'\u201C') parity.double_open = true;
        else if (ch == L'\u201D') parity.double_open = false;
        else if (ch == L'\u2018') parity.single_open = true;
        else if (ch == L'\u2019') parity.single_open = false;
    }
    // ASCII quotes do not alter Chinese smart-quote parity.
    return parity;
}

constexpr bool isCtrlOrAltVirtualKey(std::uint64_t key) noexcept {
    return key == 0x11u || key == 0xA2u || key == 0xA3u ||  // VK_CONTROL, VK_LCONTROL, VK_RCONTROL
           key == 0x12u || key == 0xA4u || key == 0xA5u;    // VK_MENU, VK_LMENU, VK_RMENU
}

constexpr bool modifierKeydownPreservesQuotes(std::uint64_t key, bool ctrl, bool alt, bool win) noexcept {
    if (win) return false;
    if (ctrl && !alt && key == static_cast<std::uint64_t>('V')) return true;
    return (ctrl || alt) && isCtrlOrAltVirtualKey(key);
}

namespace dictation_vk {
inline constexpr std::uint32_t kSpace = 0x20;
inline constexpr std::uint32_t kNumpad0 = 0x60;
inline constexpr std::uint32_t kNumpad9 = 0x69;
inline constexpr std::uint32_t kMultiply = 0x6A;
inline constexpr std::uint32_t kAdd = 0x6B;
inline constexpr std::uint32_t kSubtract = 0x6D;
inline constexpr std::uint32_t kDecimal = 0x6E;
inline constexpr std::uint32_t kDivide = 0x6F;
inline constexpr std::uint32_t kOem1 = 0xBA;
inline constexpr std::uint32_t kOemPlus = 0xBB;
inline constexpr std::uint32_t kOemComma = 0xBC;
inline constexpr std::uint32_t kOemMinus = 0xBD;
inline constexpr std::uint32_t kOemPeriod = 0xBE;
inline constexpr std::uint32_t kOem2 = 0xBF;
inline constexpr std::uint32_t kOem3 = 0xC0;
inline constexpr std::uint32_t kOem4 = 0xDB;
inline constexpr std::uint32_t kOem5 = 0xDC;
inline constexpr std::uint32_t kOem6 = 0xDD;
inline constexpr std::uint32_t kOem7 = 0xDE;
}  // namespace dictation_vk

inline std::wstring mapDictationEditKey(std::uint32_t key, bool shift, bool capsPassthrough,
                                        bool numpad, bool afterDigit) {
    if (key >= dictation_vk::kNumpad0 && key <= dictation_vk::kNumpad9) {
        numpad = true;
        key = '0' + (key - dictation_vk::kNumpad0);
    }
    switch (key) {
        case dictation_vk::kSpace: return L" ";
        case dictation_vk::kOemComma:
            if (capsPassthrough) return shift ? L"<" : L",";
            return shift ? L"《" : L"，";
        case dictation_vk::kOemPeriod:
            if (capsPassthrough) return shift ? L">" : L".";
            if (shift) return L"》";
            return afterDigit ? L"." : L"。";
        case dictation_vk::kOem1:
            if (capsPassthrough) return shift ? L":" : L";";
            return shift ? L"：" : L"；";
        case dictation_vk::kOem7:
            return capsPassthrough ? (shift ? L"\"" : L"'") : L"";
        case dictation_vk::kOemMinus: return shift ? L"_" : L"-";
        case dictation_vk::kOem2: return shift ? L"?" : L"/";
        case dictation_vk::kOemPlus: return shift ? L"+" : L"=";
        case dictation_vk::kOem3: return shift ? L"~" : L"`";
        case dictation_vk::kOem4: return shift ? L"{" : L"[";
        case dictation_vk::kOem5: return shift ? L"|" : L"\\";
        case dictation_vk::kOem6: return shift ? L"}" : L"]";
        case dictation_vk::kAdd: return L"+";
        case dictation_vk::kSubtract: return L"-";
        case dictation_vk::kMultiply: return L"*";
        case dictation_vk::kDivide: return L"/";
        case dictation_vk::kDecimal: return L".";
        default:
            if (key >= 'A' && key <= 'Z') {
                return std::wstring(1, static_cast<wchar_t>(shift ? key + ('a' - 'A') : key));
            }
            if (key >= '0' && key <= '9') {
                if (shift && !numpad) return std::wstring(1, L")!@#$%^&*("[key - '0']);
                return std::wstring(1, static_cast<wchar_t>(key));
            }
            return {};
    }
}

struct DictationDisplayView {
    bool visible = false;
    std::wstring status;
    std::wstring hint;
    std::size_t caret = std::wstring::npos;
};

inline bool isLowSurrogateCodeUnit(wchar_t ch) noexcept {
    const auto unit = static_cast<std::uint32_t>(ch);
    return unit >= 0xDC00u && unit <= 0xDFFFu;
}

constexpr bool shouldCancelEmptyDraftOnEnter(DictationPhase phase, bool composing, bool draftEmpty) noexcept {
    return phase == DictationPhase::editing && !composing && draftEmpty;
}

inline DictationDisplayView buildDictationDisplay(DictationPhase phase, const std::wstring& draft,
                                                  std::size_t cursor, bool retry) {
    if (!dictationPhaseVisible(phase)) return {};
    if (phase == DictationPhase::loading) {
        return {true, L"正在加载语音模型", L"Esc 取消", std::wstring::npos};
    }
    const std::size_t clampedCursor = std::min(cursor, draft.size());
    std::size_t begin = clampedCursor > 50 ? clampedCursor - 50 : 0;
    if (begin && begin < draft.size() && isLowSurrogateCodeUnit(draft[begin])) ++begin;
    std::wstring text = begin ? L"…" : L"";
    text += draft.substr(begin, clampedCursor - begin);
    if (phase == DictationPhase::editing) {
        const std::size_t caret = text.size();
        auto end = std::min(clampedCursor + 50, draft.size());
        if (end < draft.size() && isLowSurrogateCodeUnit(draft[end])) ++end;
        text += draft.substr(clampedCursor, end - clampedCursor);
        if (end < draft.size()) text += L"…";
        return {true, std::move(text),
                retry ? L"上屏失败    Enter 重试    Esc 取消"
                      : draft.empty() ? L"继续输入    Enter / Esc 取消"
                                      : L"← → 改稿    Enter 上屏    Esc 取消",
                caret};
    }
    if (text.empty()) text = L"正在听…";
    return {true, std::move(text),
            phase == DictationPhase::stopping ? L"正在识别…    Esc 取消"
                                              : L"Enter 说完了    Esc 取消",
            std::wstring::npos};
}

enum class EditSessionStatus {
    ok,
    synchronous_lock,
    failed,
};

enum class VoiceKeyAction {
    none,
    press,
    inserted,
    failed,
    cancel,
};

constexpr VoiceKeyAction resolveVoiceKeyAction(EditSessionStatus status, bool commit, bool test) noexcept {
    if (status == EditSessionStatus::synchronous_lock) {
        return (commit && !test) ? VoiceKeyAction::failed : VoiceKeyAction::none;
    }
    if (status != EditSessionStatus::ok) {
        if (commit) return test ? VoiceKeyAction::none : VoiceKeyAction::failed;
        return VoiceKeyAction::cancel;
    }
    if (test) return VoiceKeyAction::none;
    return commit ? VoiceKeyAction::inserted : VoiceKeyAction::press;
}

enum class PreservedKeyAction {
    start,
    keep,
    cancel,
};

constexpr PreservedKeyAction resolvePreservedKeyAction(EditSessionStatus status) noexcept {
    if (status == EditSessionStatus::ok) return PreservedKeyAction::start;
    if (status == EditSessionStatus::synchronous_lock) return PreservedKeyAction::keep;
    return PreservedKeyAction::cancel;
}

enum class FocusPollMode {
    selection,
    dictation,
};

struct FocusPollOutcome {
    bool focused = false;
    bool selectionFresh = false;
    constexpr bool operator==(const FocusPollOutcome&) const noexcept = default;
};

constexpr FocusPollOutcome resolveFocusPollOutcome(FocusPollMode mode, bool contextFocused,
                                                   EditSessionStatus status) noexcept {
    if (!contextFocused) return {false, false};
    if (status == EditSessionStatus::ok) {
        return {true, mode == FocusPollMode::selection};
    }
    if (status == EditSessionStatus::synchronous_lock) {
        return {true, false};
    }
    return {false, false};
}

}  // namespace jizhu
