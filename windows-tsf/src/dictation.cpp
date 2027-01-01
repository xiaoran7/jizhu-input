#include "dictation.h"
#include "../../windows-voice/dictation_error.h"

#include <commctrl.h>
#include <shellapi.h>
#include <algorithm>
#include <string_view>
#include <vector>

namespace jizhu {
namespace {
constexpr UINT_PTR kTimer = 1;
constexpr std::size_t kMaxDraft = 4096;

// Only pass the two child endpoints, even when the host has other inheritable handles.
bool spawn(const std::filesystem::path& path, const std::wstring& options, HANDLE input, HANDLE output,
           HANDLE* worker = nullptr) {
    if (worker) *worker = nullptr;
    auto arguments = L"\"" + path.wstring() + L"\" " + options;
    STARTUPINFOEXW info{};
    info.StartupInfo.cb = sizeof(info);
    info.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
    info.StartupInfo.hStdInput = input;
    info.StartupInfo.hStdOutput = output;
    info.StartupInfo.hStdError = output;
    SIZE_T bytes = 0;
    InitializeProcThreadAttributeList(nullptr, 1, 0, &bytes);
    std::vector<BYTE> storage(bytes);
    info.lpAttributeList = reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(storage.data());
    if (!InitializeProcThreadAttributeList(info.lpAttributeList, 1, 0, &bytes)) return false;
    HANDLE handles[]{input, output};
    PROCESS_INFORMATION process{};
    bool ok = UpdateProcThreadAttribute(info.lpAttributeList, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST,
                                       handles, sizeof(handles), nullptr, nullptr) &&
              CreateProcessW(path.c_str(), arguments.data(), nullptr, nullptr, TRUE,
                             CREATE_NO_WINDOW | EXTENDED_STARTUPINFO_PRESENT, nullptr,
                             path.parent_path().c_str(), &info.StartupInfo, &process);
    DeleteProcThreadAttributeList(info.lpAttributeList);
    if (ok) {
        CloseHandle(process.hThread);
        if (worker) *worker = process.hProcess;
        else CloseHandle(process.hProcess);
    }
    return ok;
}

bool launchVoiceProcess(const std::wstring& options, HANDLE& commands, HANDLE& replies, HANDLE* worker) {
    commands = nullptr;
    replies = nullptr;
    if (worker) *worker = nullptr;
    const auto program = module_path().parent_path() / "voice" / "jizhu-voice.exe";
    if (!program.is_absolute()) return false;
    SECURITY_ATTRIBUTES security{sizeof(SECURITY_ATTRIBUTES), nullptr, TRUE};
    HANDLE input = nullptr, output = nullptr;
    bool ok = CreatePipe(&input, &commands, &security, 65536) &&
              CreatePipe(&replies, &output, &security, 65536) &&
              SetHandleInformation(commands, HANDLE_FLAG_INHERIT, 0) &&
              SetHandleInformation(replies, HANDLE_FLAG_INHERIT, 0) &&
              spawn(program, options, input, output, worker);
    if (input) CloseHandle(input);
    if (output) CloseHandle(output);
    if (!ok) {
        if (commands) CloseHandle(commands);
        if (replies) CloseHandle(replies);
        if (worker && *worker) CloseHandle(*worker);
        commands = nullptr;
        replies = nullptr;
        if (worker) *worker = nullptr;
    }
    return ok;
}

std::size_t previous(const std::wstring& text, std::size_t position) {
    if (!position) return 0;
    return position - (position > 1 && IS_LOW_SURROGATE(text[position - 1]) ? 2 : 1);
}

std::size_t next(const std::wstring& text, std::size_t position) {
    if (position >= text.size()) return text.size();
    return position + (IS_HIGH_SURROGATE(text[position]) ? 2 : 1);
}

bool openMicrophonePrivacySettings() {
    const auto result = reinterpret_cast<INT_PTR>(
        ShellExecuteW(nullptr, L"open", voice::kMicrophonePrivacySettingsUri,
                      nullptr, nullptr, SW_SHOWNORMAL));
    return result > 32;
}
}  // namespace

Dictation::Dictation(Editor& editor, ITfThreadMgr* manager) : editor_(editor), manager_(manager) {
    manager_->AddRef();
}

Dictation::~Dictation() {
    cancel();
    savingSession_ = 0;
    pendingSaveAlert_.clear();
    shownSaveAlert_.clear();
    stopPolling();
    if (commands_) send("shutdown\n");
    closeWorker();
    manager_->Release();
}

bool Dictation::launch() {
    closeWorker();
    wchar_t app[MAX_PATH]{};
    const DWORD length = GetModuleFileNameW(nullptr, app, MAX_PATH);
    if (!length || length >= MAX_PATH) return false;
    const auto options = L"--tsf-worker \"" + std::filesystem::path(app).filename().wstring() + L"\"";
    if (!launchVoiceProcess(options, commands_, replies_, &worker_)) {
        closeWorker();
        return false;
    }
    return true;
}

bool launchVoice(const std::wstring& options, HANDLE& commands, HANDLE& replies) {
    return launchVoiceProcess(options, commands, replies, nullptr);
}

bool Dictation::workerAlive() const {
    if (!commands_ || !replies_) return false;
    if (worker_ && WaitForSingleObject(worker_, 0) != WAIT_TIMEOUT) return false;
    DWORD available = 0;
    return PeekNamedPipe(replies_, nullptr, 0, nullptr, &available, nullptr) != FALSE;
}

bool Dictation::startSession() {
    const std::string command = "start " + std::to_string(session_) + "\n";
    if (workerAlive()) {
        if (send(command)) {
            reusedWorker_ = true;
            return true;
        }
        if (savingSession_ != 0) queueSaveAlert(L"文字已上屏，未收到本机保存回执", true);
        else closeWorker();
    } else if (commands_ || replies_ || worker_) {
        if (savingSession_ != 0) queueSaveAlert(L"文字已上屏，未收到本机保存回执", true);
        else closeWorker();
    }
    reusedWorker_ = false;
    if (!launch()) return false;
    if (!send(command)) {
        closeWorker();
        return false;
    }
    return true;
}

void Dictation::closeWorker() {
    if (commands_) CloseHandle(commands_);
    if (replies_) CloseHandle(replies_);
    if (worker_) CloseHandle(worker_);
    commands_ = replies_ = worker_ = nullptr;
    buffer_.clear();
}

bool Dictation::focused() const {
    return active() && GetFocus() == field_ && focusedContext(manager_, context_);
}

bool focusedContext(ITfThreadMgr* manager, ITfContext* context) {
    BOOL foreground = FALSE;
    if (manager->IsThreadFocus(&foreground) != S_OK || !foreground) return false;
    ITfDocumentMgr* document = nullptr;
    if (manager->GetFocus(&document) != S_OK || !document) return false;
    ITfContext* current = nullptr;
    bool match = document->GetTop(&current) == S_OK && current && current == context;
    if (current) current->Release();
    document->Release();
    return match;
}

void Dictation::clearForegroundState() {
    context_ = nullptr;
    field_ = nullptr;
    session_ = 0;
    phase_ = Phase::loading;
    reusedWorker_ = false;
    draft_.clear();
    cursor_ = 0;
    hostQuotes_ = {};
    committed_ = false;
    retry_ = false;
    errorAction_ = voice::ErrorAction::dismiss;
}

bool Dictation::ensurePolling() {
    auto window = editor_.popup();
    if (!window) return false;
    if (pollWindow_ != window) {
        stopPolling();
        if (!SetWindowSubclass(window, onMessage, kTimer, reinterpret_cast<DWORD_PTR>(this))) return false;
        pollWindow_ = window;
    }
    if (!SetTimer(pollWindow_, kTimer, 60, nullptr)) {
        stopPolling();
        return false;
    }
    return true;
}

void Dictation::stopPolling() {
    if (!pollWindow_) return;
    KillTimer(pollWindow_, kTimer);
    RemoveWindowSubclass(pollWindow_, onMessage, kTimer);
    pollWindow_ = nullptr;
}

void Dictation::updatePolling() {
    if (!shouldKeepDictationPolling(active(), savingSession_, !pendingSaveAlert_.empty())) {
        stopPolling();
    }
}

bool Dictation::showingSaveAlert() const {
    return !shownSaveAlert_.empty() && !active() && !editor_.composing() &&
           editor_.status() == shownSaveAlert_;
}

void Dictation::dismissSaveAlert() {
    const bool visible = showingSaveAlert();
    shownSaveAlert_.clear();
    if (visible) editor_.display();
}

void Dictation::queueSaveAlert(const wchar_t* text, bool closeWorkerPipes) {
    if (closeWorkerPipes) closeWorker();
    savingSession_ = 0;
    pendingSaveAlert_ = text;
    flushSaveAlert();
    updatePolling();
}

void Dictation::flushSaveAlert() {
    if (pendingSaveAlert_.empty()) return;
    const bool editorFocused = !editor_.focused || editor_.focused();
    if (!canShowBackgroundSaveAlert(active(), editor_.idle(), editorFocused)) return;
    shownSaveAlert_ = std::move(pendingSaveAlert_);
    pendingSaveAlert_.clear();
    editor_.display(shownSaveAlert_, voice::errorHint(voice::ErrorAction::dismiss));
}

bool Dictation::start(ITfContext* context) {
    if (active() && (phase_ == Phase::saving || phase_ == Phase::error)) finishUtterance(false);
    if (active()) return true;
    dismissSaveAlert();
    context_ = context;
    field_ = GetFocus();
    if (!focused()) {
        context_ = nullptr;
        field_ = nullptr;
        return false;
    }
    phase_ = Phase::loading;
    committed_ = false;
    editor_.reset(0, true);
    const auto [doubleOpen, singleOpen] = editor_.quoteParity();
    hostQuotes_ = {doubleOpen, singleOpen};
    display();
    auto window = editor_.popup();
    if (!IsWindowVisible(window) || !ensurePolling()) {
        finishUtterance(false);
        return false;
    }
    session_ = nextSession_++;
    if (!startSession()) error(voice::errorMessage(voice::ErrorCode::worker_launch_failed), true);
    return true;
}

void Dictation::finishUtterance(bool notifyWorker) {
    if (!active()) return;
    const uint64_t activeSession = session_;
    const Phase previousPhase = phase_;
    const bool wasCommitted = committed_;
    const QuoteParity previousHostQuotes = hostQuotes_;
    clearForegroundState();
    if (notifyWorker && commands_ && activeSession != 0 &&
        previousPhase != Phase::saving && previousPhase != Phase::error) {
        if (!send("cancel " + std::to_string(activeSession) + "\n")) {
            if (savingSession_ != 0) queueSaveAlert(L"文字已上屏，未收到本机保存回执", true);
            else closeWorker();
        }
    }
    if (!wasCommitted) {
        editor_.setQuoteParity(previousHostQuotes.double_open, previousHostQuotes.single_open);
    }
    editor_.reset(0, true);
    flushSaveAlert();
    updatePolling();
}

void Dictation::cancel() {
    finishUtterance(true);
}

LRESULT CALLBACK Dictation::onMessage(HWND window, UINT msg, WPARAM w, LPARAM l, UINT_PTR, DWORD_PTR data) {
    auto* self = reinterpret_cast<Dictation*>(data);
    if (msg == WM_TIMER && w == kTimer) {
        self->poll();
        return 0;
    }
    if (msg == WM_NCDESTROY) {
        if (self->pollWindow_ == window) self->pollWindow_ = nullptr;
        RemoveWindowSubclass(window, onMessage, kTimer);
    }
    return DefSubclassProc(window, msg, w, l);
}

bool Dictation::send(const std::string& line) {
    if (!commands_) return false;
    DWORD written = 0;
    return WriteFile(commands_, line.data(), line.size(), &written, nullptr) && written == line.size();
}

void Dictation::error(const wchar_t* text, bool closeWorkerPipes, voice::ErrorAction action) {
    if (closeWorkerPipes) closeWorker();
    session_ = 0;
    reusedWorker_ = false;
    phase_ = Phase::error;
    errorAction_ = action;
    editor_.display(text, voice::errorHint(action));
}

void Dictation::poll() {
    if (active() && !focused()) {
        cancel();
    }
    if (!active() && !pendingSaveAlert_.empty()) {
        flushSaveAlert();
    }
    if (!shouldKeepDictationPolling(active(), savingSession_, !pendingSaveAlert_.empty())) {
        stopPolling();
        return;
    }
    const bool pollForeground = active() && phase_ != Phase::error && session_ != 0;
    const bool pollBackground = savingSession_ != 0;
    if (!pollForeground && !pollBackground) return;
    if (!replies_) {
        if (pollBackground) {
            queueSaveAlert(L"文字已上屏，未收到本机保存回执", false);
        }
        return;
    }
    DWORD available = 0;
    if (!PeekNamedPipe(replies_, nullptr, 0, nullptr, &available, nullptr)) {
        if (pollBackground) {
            queueSaveAlert(L"文字已上屏，未收到本机保存回执", true);
        }
        if (pollForeground) {
            if (phase_ == Phase::loading && reusedWorker_) {
                reusedWorker_ = false;
                closeWorker();
                session_ = nextSession_++;
                if (launch() && send("start " + std::to_string(session_) + "\n")) return;
                error(voice::errorMessage(voice::ErrorCode::worker_launch_failed), true);
                return;
            }
            error(L"听写已中断，请重试", true, voice::ErrorAction::retry);
        }
        return;
    }
    if (!available) return;
    char bytes[16384];
    DWORD read = 0;
    if (!ReadFile(replies_, bytes, std::min<DWORD>(available, sizeof(bytes)), &read, nullptr) ||
        buffer_.size() + read > 65536) {
        if (pollBackground) {
            queueSaveAlert(L"文字已上屏，未收到本机保存回执", true);
        }
        if (pollForeground) {
            error(L"无法读取听写结果", true, voice::ErrorAction::retry);
        }
        return;
    }
    buffer_.append(bytes, read);
    const uint64_t foregroundSession = pollForeground ? session_ : 0;
    const bool shouldDisplay = processDictationBuffer(
        buffer_, phase_, foregroundSession, savingSession_, reusedWorker_,
        [this](std::string_view payload, bool) {
            draft_ = wide(std::string(payload));
            if (draft_.size() > kMaxDraft) {
                if (!send("cancel " + std::to_string(session_) + "\n")) closeWorker();
                error(L"听写过长，请分段重说", false);
                return false;
            }
            cursor_ = draft_.size();
            return true;
        },
        [this]() { updatePolling(); },
        [this](DictationErrorKind kind, voice::ErrorCode code) {
            const auto action = dictationErrorAction(kind, code, false);
            switch (kind) {
                case DictationErrorKind::fatal:
                    error(voice::errorMessage(code), true, action);
                    break;
                case DictationErrorKind::saveFailed:
                    error(L"文字已上屏，听写记录保存失败", false, voice::ErrorAction::dismiss);
                    break;
                case DictationErrorKind::emptyRecognition:
                case DictationErrorKind::workerFailed:
                    error(voice::errorMessage(code), false, action);
                    break;
            }
        },
        [this](DictationErrorKind kind, voice::ErrorCode) {
            queueSaveAlert(L"文字已上屏，听写记录保存失败", kind == DictationErrorKind::fatal);
        });
    if (shouldDisplay) display();
    updatePolling();
}

void Dictation::display() {
    if (!dictationPhaseVisible(phase_)) return;
    const auto view = buildDictationDisplay(phase_, draft_, cursor_, retry_);
    if (!view.visible) return;
    editor_.display(view.status, view.hint, view.caret);
}

bool Dictation::accepts(WPARAM key) const {
    if (phase_ == Phase::saving) return false;
    if (key == VK_ESCAPE) return true;
    if (phase_ == Phase::error) return dictationErrorAcceptsEnter(errorAction_) && key == VK_RETURN;
    if (key == VK_RETURN) return true;
    if (phase_ != Phase::editing) return false;
    return editor_.accepts(key) || (key >= '0' && key <= '9') || (key >= VK_NUMPAD0 && key <= VK_NUMPAD9) ||
           key == VK_LEFT || key == VK_RIGHT || key == VK_HOME || key == VK_END ||
           key == VK_UP || key == VK_DOWN || key == VK_TAB || key == VK_PRIOR || key == VK_NEXT ||
           key == VK_BACK || key == VK_DELETE || key == VK_SPACE ||
           key == VK_OEM_COMMA || key == VK_OEM_PERIOD ||
           key == VK_OEM_1 || key == VK_OEM_7 ||
           key == VK_OEM_MINUS || key == VK_OEM_2 || key == VK_OEM_PLUS ||
           key == VK_OEM_3 || key == VK_OEM_4 || key == VK_OEM_5 || key == VK_OEM_6 ||
           key == VK_DECIMAL || key == VK_ADD || key == VK_SUBTRACT ||
           key == VK_MULTIPLY || key == VK_DIVIDE;
}

bool Dictation::confirming(WPARAM key) const {
    return key == VK_RETURN && phase_ == Phase::editing && !editor_.composing() && !draft_.empty();
}

void Dictation::press(WPARAM key) {
    if (phase_ == Phase::error) {
        if (key == VK_RETURN) {
            if (errorAction_ == voice::ErrorAction::retry) {
                ITfContext* target = context_;
                if (target) start(target);
            } else if (errorAction_ == voice::ErrorAction::open_privacy_settings) {
                finishUtterance(false);
                (void)openMicrophonePrivacySettings();
            }
        }
        return;
    }
    if (phase_ != Phase::editing) {
        if (phase_ == Phase::recording) {
            phase_ = Phase::stopping;
            if (!send("stop " + std::to_string(session_) + "\n")) error(L"听写已中断", true);
            else display();
        }
        return;
    }
    if (key == VK_RETURN && !editor_.composing()) {
        if (shouldCancelEmptyDraftOnEnter(phase_, editor_.composing(), draft_.empty())) {
            cancel();
        }
        return;
    }
    retry_ = false;
    if (key == VK_ESCAPE) {
        editor_.clearComposition();
        display();
        return;
    }
    static_assert(dictation_vk::kSpace == VK_SPACE);
    static_assert(dictation_vk::kNumpad0 == VK_NUMPAD0 && dictation_vk::kNumpad9 == VK_NUMPAD9);
    static_assert(dictation_vk::kMultiply == VK_MULTIPLY && dictation_vk::kAdd == VK_ADD);
    static_assert(dictation_vk::kSubtract == VK_SUBTRACT && dictation_vk::kDecimal == VK_DECIMAL);
    static_assert(dictation_vk::kDivide == VK_DIVIDE);
    static_assert(dictation_vk::kOem1 == VK_OEM_1 && dictation_vk::kOemPlus == VK_OEM_PLUS);
    static_assert(dictation_vk::kOemComma == VK_OEM_COMMA && dictation_vk::kOemMinus == VK_OEM_MINUS);
    static_assert(dictation_vk::kOemPeriod == VK_OEM_PERIOD && dictation_vk::kOem2 == VK_OEM_2);
    static_assert(dictation_vk::kOem3 == VK_OEM_3 && dictation_vk::kOem4 == VK_OEM_4);
    static_assert(dictation_vk::kOem5 == VK_OEM_5 && dictation_vk::kOem6 == VK_OEM_6);
    static_assert(dictation_vk::kOem7 == VK_OEM_7);

    std::wstring insert;
    const bool shift = (GetKeyState(VK_SHIFT) & 0x8000) != 0;
    const bool caps = (GetKeyState(VK_CAPITAL) & 1) != 0;
    const bool caps_passthrough = caps && !editor_.englishMode() && !editor_.composing();
    const bool period =
        !caps_passthrough && key == VK_OEM_PERIOD && !shift && !editor_.composing() && !editor_.englishMode();
    if (!period && !caps_passthrough && editor_.accepts(key)) {
        const QuoteParity prefixQuotes =
            applyQuoteParity(std::wstring_view(draft_).substr(0, std::min(cursor_, draft_.size())), hostQuotes_);
        editor_.setQuoteParity(prefixQuotes.double_open, prefixQuotes.single_open);
        editor_.press(key);
        insert = wide(editor_.commit());
    } else if (!editor_.composing()) {
        switch (key) {
            case VK_LEFT: cursor_ = previous(draft_, cursor_); break;
            case VK_RIGHT: cursor_ = next(draft_, cursor_); break;
            case VK_HOME: cursor_ = 0; break;
            case VK_END: cursor_ = draft_.size(); break;
            case VK_UP:
            case VK_DOWN:
            case VK_TAB:
            case VK_PRIOR:
            case VK_NEXT: break;
            case VK_BACK: {
                auto before = previous(draft_, cursor_);
                draft_.erase(before, cursor_ - before);
                cursor_ = before;
                break;
            }
            case VK_DELETE: draft_.erase(cursor_, next(draft_, cursor_) - cursor_); break;
            default: {
                const bool numpad = key >= VK_NUMPAD0 && key <= VK_NUMPAD9;
                const bool afterDigit = cursor_ > 0 && draft_[cursor_ - 1] >= L'0' && draft_[cursor_ - 1] <= L'9';
                insert = mapDictationEditKey(static_cast<std::uint32_t>(key), shift,
                                             caps_passthrough || editor_.englishMode(), numpad, afterDigit);
                break;
            }
        }
    }
    if (draft_.size() + insert.size() <= kMaxDraft) {
        draft_.insert(cursor_, insert);
        cursor_ += insert.size();
        if (!editor_.commit().empty()) editor_.finishCommit();
    } else if (!editor_.commit().empty()) editor_.clearComposition();
    display();
}

void Dictation::inserted() {
    const uint64_t committedSession = session_;
    const std::wstring committedDraft = std::move(draft_);
    const QuoteParity parity = applyQuoteParity(committedDraft, hostQuotes_);
    clearForegroundState();
    editor_.setQuoteParity(parity.double_open, parity.single_open);
    editor_.reset(0, true);
    if (committedSession == 0 ||
        !send("commit " + std::to_string(committedSession) + " " + utf8(committedDraft) + "\n")) {
        queueSaveAlert(L"文字已上屏，听写记录保存失败", true);
        return;
    }
    savingSession_ = committedSession;
    if (!ensurePolling()) {
        queueSaveAlert(L"文字已上屏，未收到本机保存回执", true);
    }
}

void Dictation::failed() {
    retry_ = true;
    display();
}
}  // namespace jizhu
