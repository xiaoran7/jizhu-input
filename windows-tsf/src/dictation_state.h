#pragma once

#include <algorithm>
#include <charconv>
#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>

namespace jizhu {

enum class DictationPhase { loading, recording, stopping, editing, saving, error };

constexpr bool dictationPhaseVisible(DictationPhase phase) noexcept {
    return phase != DictationPhase::saving && phase != DictationPhase::error;
}

inline bool parseSessionId(std::string_view token, std::uint64_t& out) {
    if (token.empty()) return false;
    std::uint64_t value = 0;
    const auto* begin = token.data();
    const auto* end = begin + token.size();
    auto [ptr, ec] = std::from_chars(begin, end, value);
    if (ec != std::errc{} || ptr != end || value == 0) return false;
    out = value;
    return true;
}

struct WorkerReply {
    std::string_view verb;
    std::uint64_t id = 0;
    std::string_view payload;
    bool fatal = false;
};

inline bool parseReply(std::string_view line, WorkerReply& out) {
    if (line.starts_with("jizhu-windows-voice:") || line.starts_with("fatal ")) {
        out = {line, 0, {}, true};
        return true;
    }
    const auto sp1 = line.find(' ');
    if (sp1 == std::string_view::npos) return false;
    const auto verb = line.substr(0, sp1);
    const auto rest = line.substr(sp1 + 1);
    const auto sp2 = rest.find(' ');
    const auto idToken = sp2 == std::string_view::npos ? rest : rest.substr(0, sp2);
    std::uint64_t id = 0;
    if (!parseSessionId(idToken, id)) return false;
    out = {verb, id, sp2 == std::string_view::npos ? std::string_view{} : rest.substr(sp2 + 1), false};
    return true;
}

enum class DictationErrorKind {
    fatal,
    saveFailed,
    emptyRecognition,
    workerFailed,
};

template <typename OnDraft, typename OnSaved, typename OnError>
bool processDictationBuffer(std::string& buffer, DictationPhase& phase, std::uint64_t session,
                            bool& reusedWorker, OnDraft&& onDraft, OnSaved&& onSaved, OnError&& onError) {
    bool visibleChanged = false;
    std::size_t end = 0;
    while ((end = buffer.find('\n')) != std::string::npos) {
        auto line = buffer.substr(0, end);
        if (!line.empty() && line.back() == '\r') line.pop_back();
        buffer.erase(0, end + 1);
        WorkerReply reply;
        if (!parseReply(line, reply)) continue;
        if (reply.fatal) {
            onError(DictationErrorKind::fatal);
            return false;
        }
        if (reply.id != session) continue;
        if (phase == DictationPhase::saving) {
            if (reply.verb == "saved") onSaved();
            else onError(DictationErrorKind::saveFailed);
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
            const bool empty = reply.payload.find("empty recognition result") != std::string_view::npos;
            onError(empty ? DictationErrorKind::emptyRecognition : DictationErrorKind::workerFailed);
            return false;
        }
    }
    return visibleChanged && dictationPhaseVisible(phase);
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
                      : L"← → 改稿    Enter 上屏    Esc 取消",
                caret};
    }
    if (text.empty()) text = L"正在听…";
    return {true, std::move(text),
            phase == DictationPhase::stopping ? L"正在识别…    Esc 取消"
                                              : L"Enter 说完了    Esc 取消",
            std::wstring::npos};
}

}  // namespace jizhu
