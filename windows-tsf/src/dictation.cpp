#include "dictation.h"

#include <commctrl.h>
#include <algorithm>
#include <charconv>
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

bool parseSessionId(std::string_view token, uint64_t& out) {
    if (token.empty()) return false;
    uint64_t value = 0;
    const auto* begin = token.data();
    const auto* end = begin + token.size();
    auto [ptr, ec] = std::from_chars(begin, end, value);
    if (ec != std::errc{} || ptr != end || value == 0) return false;
    out = value;
    return true;
}

struct WorkerReply {
    std::string_view verb;
    uint64_t id = 0;
    std::string_view payload;
    bool fatal = false;
};

bool parseReply(std::string_view line, WorkerReply& out) {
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
    uint64_t id = 0;
    if (!parseSessionId(idToken, id)) return false;
    out = {verb, id, sp2 == std::string_view::npos ? std::string_view{} : rest.substr(sp2 + 1), false};
    return true;
}

std::size_t previous(const std::wstring& text, std::size_t position) {
    if (!position) return 0;
    return position - (position > 1 && IS_LOW_SURROGATE(text[position - 1]) ? 2 : 1);
}

std::size_t next(const std::wstring& text, std::size_t position) {
    if (position >= text.size()) return text.size();
    return position + (IS_HIGH_SURROGATE(text[position]) ? 2 : 1);
}
}  // namespace

Dictation::Dictation(Editor& editor, ITfThreadMgr* manager) : editor_(editor), manager_(manager) {
    manager_->AddRef();
}

Dictation::~Dictation() {
    cancel();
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
        closeWorker();
    } else if (commands_ || replies_ || worker_) {
        closeWorker();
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

bool Dictation::start(ITfContext* context) {
    if (phase_ == Phase::saving || phase_ == Phase::error) finishUtterance(false);
    if (active()) return true;
    context_ = context;
    field_ = GetFocus();
    if (!focused()) {
        context_ = nullptr;
        return false;
    }
    phase_ = Phase::loading;
    editor_.reset();
    display();
    auto window = editor_.popup();
    if (!IsWindowVisible(window) || !SetWindowSubclass(window, onMessage, kTimer, reinterpret_cast<DWORD_PTR>(this)) ||
        !SetTimer(window, kTimer, 60, nullptr)) {
        finishUtterance(false);
        return false;
    }
    session_ = nextSession_++;
    if (!startSession()) error(L"听写程序启动失败，请检查 voice 目录", true);
    return true;
}

void Dictation::finishUtterance(bool notifyWorker) {
    if (!active()) return;
    const uint64_t activeSession = session_;
    const Phase previousPhase = phase_;
    context_ = nullptr;
    session_ = 0;
    reusedWorker_ = false;
    if (auto window = editor_.popup()) {
        KillTimer(window, kTimer);
        RemoveWindowSubclass(window, onMessage, kTimer);
    }
    if (notifyWorker && commands_ && activeSession != 0 &&
        previousPhase != Phase::saving && previousPhase != Phase::error) {
        if (!send("cancel " + std::to_string(activeSession) + "\n")) closeWorker();
    }
    draft_.clear();
    cursor_ = 0;
    retry_ = false;
    editor_.reset();
}

void Dictation::cancel() {
    finishUtterance(true);
}

LRESULT CALLBACK Dictation::onMessage(HWND window, UINT msg, WPARAM w, LPARAM l, UINT_PTR, DWORD_PTR data) {
    if (msg == WM_TIMER && w == kTimer) {
        reinterpret_cast<Dictation*>(data)->poll();
        return 0;
    }
    return DefSubclassProc(window, msg, w, l);
}

bool Dictation::send(const std::string& line) {
    if (!commands_) return false;
    DWORD written = 0;
    return WriteFile(commands_, line.data(), line.size(), &written, nullptr) && written == line.size();
}

void Dictation::error(const wchar_t* text, bool closeWorkerPipes) {
    if (closeWorkerPipes) closeWorker();
    session_ = 0;
    reusedWorker_ = false;
    phase_ = Phase::error;
    dismiss_ = GetTickCount64() + 4000;
    editor_.display(text);
}

void Dictation::poll() {
    if (!focused() || (phase_ == Phase::error && GetTickCount64() >= dismiss_)) {
        cancel();
        return;
    }
    if (phase_ == Phase::error || !replies_) return;
    DWORD available = 0;
    if (!PeekNamedPipe(replies_, nullptr, 0, nullptr, &available, nullptr)) {
        if (phase_ == Phase::loading && reusedWorker_) {
            reusedWorker_ = false;
            closeWorker();
            session_ = nextSession_++;
            if (launch() && send("start " + std::to_string(session_) + "\n")) return;
            error(L"听写程序启动失败，请检查 voice 目录", true);
            return;
        }
        error(phase_ == Phase::saving ? L"文字已上屏，未收到本机保存回执" : L"听写已中断，请检查麦克风和模型", true);
        return;
    }
    if (!available) return;
    char bytes[16384];
    DWORD read = 0;
    if (!ReadFile(replies_, bytes, std::min<DWORD>(available, sizeof(bytes)), &read, nullptr) ||
        buffer_.size() + read > 65536) {
        error(L"无法读取听写结果", true);
        return;
    }
    buffer_.append(bytes, read);
    std::size_t end;
    while ((end = buffer_.find('\n')) != std::string::npos) {
        auto line = buffer_.substr(0, end);
        if (!line.empty() && line.back() == '\r') line.pop_back();
        buffer_.erase(0, end + 1);
        WorkerReply reply;
        if (!parseReply(line, reply)) continue;
        if (reply.fatal) {
            error(L"听写失败，请检查麦克风、模型和同步设置", true);
            return;
        }
        if (reply.id != session_) continue;
        if (phase_ == Phase::saving) {
            if (reply.verb == "saved") finishUtterance(false);
            else error(L"文字已上屏，听写记录保存失败", false);
            return;
        } else if (reply.verb == "ready") {
            if (phase_ == Phase::loading) {
                phase_ = Phase::recording;
                reusedWorker_ = false;
            }
        } else if (reply.verb == "partial" || reply.verb == "final") {
            draft_ = wide(std::string(reply.payload));
            if (draft_.size() > kMaxDraft) {
                if (!send("cancel " + std::to_string(session_) + "\n")) closeWorker();
                error(L"听写过长，请分段重说", false);
                return;
            }
            cursor_ = draft_.size();
            if (reply.verb == "final") phase_ = Phase::editing;
        } else if (reply.verb == "error") {
            if (reply.payload.find("empty recognition result") != std::string_view::npos) {
                error(L"没有听清，请重新听写", false);
            } else {
                error(L"听写失败，请检查麦克风、模型和同步设置", false);
            }
            return;
        }
    }
    display();
}

void Dictation::display() {
    if (phase_ == Phase::loading) {
        editor_.display(L"正在加载语音模型", L"Esc 取消");
        return;
    }
    std::size_t begin = cursor_ > 50 ? cursor_ - 50 : 0;
    if (begin && IS_LOW_SURROGATE(draft_[begin])) ++begin;
    std::wstring text = begin ? L"…" : L"";
    text += draft_.substr(begin, cursor_ - begin);
    if (phase_ == Phase::editing) {
        const std::size_t caret = text.size();
        auto end = std::min(cursor_ + 50, draft_.size());
        if (end < draft_.size() && IS_LOW_SURROGATE(draft_[end])) ++end;
        text += draft_.substr(cursor_, end - cursor_);
        if (end < draft_.size()) text += L"…";
        editor_.display(text, retry_ ? L"上屏失败    Enter 重试    Esc 取消"
                                    : L"← → 改稿    Enter 上屏    Esc 取消",
                        caret);
    } else {
        if (text.empty()) text = L"正在听…";
        editor_.display(text, phase_ == Phase::stopping ? L"正在识别…    Esc 取消"
                                                       : L"Enter 说完了    Esc 取消");
    }
}

bool Dictation::accepts(WPARAM key) const {
    if (phase_ == Phase::saving) return false;
    if (key == VK_ESCAPE) return true;
    if (phase_ == Phase::error) return false;
    if (key == VK_RETURN) return true;
    if (phase_ != Phase::editing) return false;
    return editor_.accepts(key) || (key >= '0' && key <= '9') || (key >= VK_NUMPAD0 && key <= VK_NUMPAD9) ||
           key == VK_LEFT || key == VK_RIGHT || key == VK_HOME || key == VK_END ||
           key == VK_UP || key == VK_DOWN || key == VK_TAB || key == VK_PRIOR || key == VK_NEXT ||
           key == VK_BACK || key == VK_DELETE || key == VK_SPACE ||
           key == VK_OEM_COMMA || key == VK_OEM_PERIOD ||
           key == VK_OEM_MINUS || key == VK_OEM_2 || key == VK_OEM_PLUS ||
           key == VK_OEM_3 || key == VK_OEM_4 || key == VK_OEM_5 || key == VK_OEM_6 ||
           key == VK_DECIMAL || key == VK_ADD || key == VK_SUBTRACT ||
           key == VK_MULTIPLY || key == VK_DIVIDE;
}

bool Dictation::confirming(WPARAM key) const {
    return key == VK_RETURN && phase_ == Phase::editing && !editor_.composing() && !draft_.empty();
}

void Dictation::press(WPARAM key) {
    if (phase_ != Phase::editing) {
        if (phase_ == Phase::recording) {
            phase_ = Phase::stopping;
            if (!send("stop " + std::to_string(session_) + "\n")) error(L"听写已中断", true);
            else display();
        }
        return;
    }
    if (key == VK_RETURN && !editor_.composing()) return;
    retry_ = false;
    if (key == VK_ESCAPE) {
        editor_.clearComposition();
        display();
        return;
    }
    std::wstring insert;
    const bool shift = (GetKeyState(VK_SHIFT) & 0x8000) != 0;
    const bool caps = (GetKeyState(VK_CAPITAL) & 1) != 0;
    const bool ascii_letter = caps && !editor_.englishMode() && !editor_.composing() && key >= 'A' && key <= 'Z';
    const bool period = key == VK_OEM_PERIOD && !shift && !editor_.composing() && !editor_.englishMode();
    if (!period && !ascii_letter && editor_.accepts(key)) {
        editor_.press(key);
        insert = wide(editor_.commit());
    } else if (!editor_.composing()) {
        const bool numpad = key >= VK_NUMPAD0 && key <= VK_NUMPAD9;
        if (numpad) key = '0' + key - VK_NUMPAD0;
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
            case VK_SPACE: insert = L" "; break;
            case VK_OEM_COMMA: insert = L"，"; break;
            case VK_OEM_PERIOD: {
                const bool afterDigit = cursor_ > 0 && draft_[cursor_ - 1] >= L'0' && draft_[cursor_ - 1] <= L'9';
                insert = afterDigit ? L"." : L"。";
                break;
            }
            case VK_OEM_MINUS:
            case VK_SUBTRACT: insert = L"-"; break;
            case VK_OEM_2:
            case VK_DIVIDE: insert = L"/"; break;
            case VK_OEM_PLUS: insert = shift ? L"+" : L"="; break;
            case VK_OEM_3: insert = shift ? L"~" : L"`"; break;
            case VK_OEM_4: insert = shift ? L"{" : L"["; break;
            case VK_OEM_5: insert = shift ? L"|" : L"\\"; break;
            case VK_OEM_6: insert = shift ? L"}" : L"]"; break;
            case VK_ADD: insert = L"+"; break;
            case VK_MULTIPLY: insert = L"*"; break;
            case VK_DECIMAL: insert = L"."; break;
            default:
                if (key >= 'A' && key <= 'Z') insert = static_cast<wchar_t>(shift ? key + ('a' - 'A') : key);
                else if (shift && !numpad && key >= '2' && key <= '8') insert = std::wstring(1, L"@#$%^&*"[key - '2']);
                else insert = static_cast<wchar_t>(key);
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
    if (!send("commit " + std::to_string(session_) + " " + utf8(draft_) + "\n")) {
        error(L"文字已上屏，听写记录保存失败", true);
        return;
    }
    phase_ = Phase::saving;
    editor_.reset();
}

void Dictation::failed() {
    retry_ = true;
    display();
}
}  // namespace jizhu
