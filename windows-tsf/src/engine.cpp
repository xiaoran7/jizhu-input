#include "engine.h"
#include "../../windows-voice/device_id.h"

#include <chrono>
#include <mutex>
#include <fstream>
#include "../../.deps/windows-voice/json.hpp"

namespace fs = std::filesystem;
namespace jizhu {

static fs::path binary(HMODULE module) {
    wchar_t name[MAX_PATH]{};
    DWORD length = GetModuleFileNameW(module, name, MAX_PATH);
    return length && length < MAX_PATH ? fs::path(name) : fs::path();
}

fs::path module_path() {
    HMODULE module = nullptr;
    if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                            reinterpret_cast<LPCWSTR>(&module_path), &module)) return {};
    return binary(module);
}

std::wstring guid_string(REFGUID guid) {
    wchar_t buffer[40]{};
    StringFromGUID2(guid, buffer, 40);
    return buffer;
}

std::string utf8(const std::wstring& value) {
    const int size = WideCharToMultiByte(CP_UTF8, 0, value.data(), value.size(), nullptr, 0, nullptr, nullptr);
    std::string result(size, '\0');
    WideCharToMultiByte(CP_UTF8, 0, value.data(), value.size(), result.data(), size, nullptr, nullptr);
    return result;
}

std::wstring wide(const std::string& value) {
    const int size = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, value.data(), value.size(), nullptr, 0);
    std::wstring result(size, L'\0');
    MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, value.data(), value.size(), result.data(), size);
    return result;
}

using Json = nlohmann::json;

static constexpr std::size_t kMaxRestoreBytes = 256 * 1024;
static constexpr std::size_t kMaxHistoryRestore = 200;

static bool validHistoryEntry(std::string_view spelling, std::string_view text) {
    return !spelling.empty() && spelling.size() <= 64 && !text.empty() && text.size() <= 256 &&
           spelling.find_first_not_of("abcdefghijklmnopqrstuvwxyz'") == std::string_view::npos &&
           text != spelling;
}

static bool parseSelectionLine(std::string_view line, const std::string& server,
                               std::string& spelling, std::string& candidate) {
    if (line.find("candidate_accepted") == std::string_view::npos) return false;
    auto event = Json::parse(line.begin(), line.end(), nullptr, false);
    if (!event.is_object() || event["event_type"] != "candidate_accepted") return false;
    if (event.contains("habit_server") && event["habit_server"] != server) return false;
    if (event.contains("sync_server") && event["sync_server"] != server) return false;
    auto& data = event["payload"];
    if (!data.is_object() || !data["candidate"].is_string() || data["kind"] == "english") return false;
    auto& code = data.contains("spelling") ? data["spelling"] : data["input"];
    if (!code.is_string()) return false;
    spelling = code.get<std::string>();
    candidate = data["candidate"].get<std::string>();
    return validHistoryEntry(spelling, candidate);
}

static void restoreTail(const fs::path& path, History& history, const std::string& server) {
    std::ifstream file(path, std::ios::binary);
    if (!file) return;
    file.seekg(0, std::ios::end);
    const auto end_pos = file.tellg();
    if (end_pos <= 0) return;
    std::streamoff start_pos = 0;
    bool skip_first = false;
    if (end_pos > static_cast<std::streamoff>(kMaxRestoreBytes)) {
        start_pos = end_pos - static_cast<std::streamoff>(kMaxRestoreBytes);
        skip_first = true;
    }
    file.seekg(start_pos);
    std::string chunk(static_cast<std::size_t>(end_pos - start_pos), '\0');
    file.read(chunk.data(), static_cast<std::streamsize>(chunk.size()));
    chunk.resize(static_cast<std::size_t>(file.gcount()));
    std::string_view view(chunk);
    if (skip_first) {
        const auto nl = view.find('\n');
        if (nl == std::string_view::npos) return;
        view.remove_prefix(nl + 1);
    }
    std::vector<std::pair<std::string, std::string>> recent;
    recent.reserve(kMaxHistoryRestore);
    std::size_t end = view.size();
    while (end > 0 && recent.size() < kMaxHistoryRestore) {
        if (view[end - 1] == '\n') {
            --end;
            continue;
        }
        const auto nl = view.rfind('\n', end - 1);
        const std::size_t start = nl == std::string_view::npos ? 0 : nl + 1;
        std::string_view line = view.substr(start, end - start);
        if (!line.empty() && line.back() == '\r') line.remove_suffix(1);
        std::string spelling;
        std::string candidate;
        if (parseSelectionLine(line, server, spelling, candidate)) {
            recent.emplace_back(std::move(spelling), std::move(candidate));
        }
        end = start;
    }
    for (auto it = recent.rbegin(); it != recent.rend(); ++it) {
        history.remember(it->first, it->second);
    }
}

static void restoreDelta(const fs::path& path, std::uint64_t offset, History& history, const std::string& server) {
    std::ifstream file(path, std::ios::binary);
    if (!file) return;
    file.seekg(static_cast<std::streamoff>(offset), std::ios::beg);
    std::string line;
    std::string spelling;
    std::string candidate;
    while (std::getline(file, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (parseSelectionLine(line, server, spelling, candidate)) {
            history.remember(spelling, candidate);
        }
    }
}

static bool readFileStamp(const fs::path& path, bool& exists, std::uint64_t& size, std::uint64_t& mtime) {
    WIN32_FILE_ATTRIBUTE_DATA data{};
    if (!GetFileAttributesExW(path.c_str(), GetFileExInfoStandard, &data) ||
        (data.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_DEVICE)) != 0) {
        exists = false;
        size = 0;
        mtime = 0;
        return false;
    }
    exists = true;
    size = (static_cast<std::uint64_t>(data.nFileSizeHigh) << 32) | static_cast<std::uint64_t>(data.nFileSizeLow);
    mtime = (static_cast<std::uint64_t>(data.ftLastWriteTime.dwHighDateTime) << 32) |
            static_cast<std::uint64_t>(data.ftLastWriteTime.dwLowDateTime);
    return true;
}

bool Runtime::writeLedgerLocked(std::string_view data) {
    if (data.empty()) return true;
    const auto path = home / "input-events.ndjson";
    auto file = CreateFileW(path.c_str(), FILE_APPEND_DATA,
                            FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (file == INVALID_HANDLE_VALUE) return false;
    DWORD written = 0;
    const bool ok = data.size() <= MAXDWORD &&
                    WriteFile(file, data.data(), static_cast<DWORD>(data.size()), &written, nullptr) &&
                    written == static_cast<DWORD>(data.size());
    CloseHandle(file);
    if (ok && history_loaded_) {
        const auto expected_size = (history_stamp_.exists ? history_stamp_.size : 0) + data.size();
        FileStamp after{};
        readFileStamp(path, after.exists, after.size, after.mtime);
        if (after.exists && after.size == expected_size) {
            history_stamp_ = after;
        } else {
            history_stamp_ = {};
        }
    }
    return ok;
}

void Runtime::ensureHistoryLocked(bool check_disk) {
    const auto path = home / "input-events.ndjson";
    if (!history_loaded_) {
        FileStamp stamp{};
        readFileStamp(path, stamp.exists, stamp.size, stamp.mtime);
        if (stamp.exists) restoreTail(path, history_, server);
        history_stamp_ = stamp;
        history_loaded_ = true;
        history_version_.fetch_add(1, std::memory_order_release);
        return;
    }
    if (!check_disk) return;
    FileStamp stamp{};
    readFileStamp(path, stamp.exists, stamp.size, stamp.mtime);
    if (stamp == history_stamp_) return;
    if (!stamp.exists) {
        history_ = {};
    } else if (history_stamp_.exists && stamp.size > history_stamp_.size &&
               (stamp.size - history_stamp_.size) <= kMaxRestoreBytes) {
        restoreDelta(path, history_stamp_.size, history_, server);
    } else {
        history_ = {};
        restoreTail(path, history_, server);
    }
    history_stamp_ = stamp;
    history_version_.fetch_add(1, std::memory_order_release);
}

bool Runtime::syncHistory(History& target, std::uint64_t& version, bool check_disk) {
    std::lock_guard lock(state_mutex_);
    ensureHistoryLocked(check_disk);
    const auto current = history_version_.load(std::memory_order_relaxed);
    if (version == current) return false;
    target = history_;
    version = current;
    return true;
}

std::uint64_t Runtime::rememberHistory(const std::string& spelling, const std::string& text) {
    std::lock_guard lock(state_mutex_);
    ensureHistoryLocked(false);
    history_.remember(spelling, text);
    return history_version_.fetch_add(1, std::memory_order_acq_rel) + 1;
}

bool Runtime::recordSelection(const std::string& input, const Suggestion& choice) {
    using namespace std::chrono;
    GUID id{};
    if (FAILED(CoCreateGuid(&id))) {
        OutputDebugStringW(L"Jizhu: could not save selection\n");
        return false;
    }
    const auto now = duration_cast<milliseconds>(system_clock::now().time_since_epoch()).count();
    const bool english = choice.kind == "english";
    Json event = {
        {"event_type", "candidate_accepted"}, {"event_id", utf8(guid_string(id))},
        {"device_id", device_id}, {"platform", "windows"},
        {"app_id", app_id},
        {"language", english ? "en-US" : "zh-CN"}, {"occurred_at_ms", now},
        {"model_id", "librime"}, {"model_version", model_version},
        {"payload", {{"input", input}, {"candidate", choice.text}, {"kind", choice.kind},
                     {"spelling", english ? lowerEnglish(choice.text) : choice.spelling}, {"ranker_version", 4}}}
    };
    if (!device_id.empty() && settings.enabled()) {
        const bool pureChinese = choice.text.find_first_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ") == std::string::npos;
        if (english ? settings.english : settings.pinyin && pureChinese) event["sync_server"] = server;
        else if (settings.dream) event["habit_server"] = server;
    }
    const auto line = event.dump() + '\n';
    std::lock_guard lock(state_mutex_);
    const bool ok = ledger_.append(line, [&](std::string_view batch) { return writeLedgerLocked(batch); });
    if (!ok) {
        OutputDebugStringW(L"Jizhu: could not save selection\n");
    }
    return ok;
}

bool Runtime::flushLedger() {
    std::lock_guard lock(state_mutex_);
    const bool ok = ledger_.flush([&](std::string_view batch) { return writeLedgerLocked(batch); });
    if (!ok) {
        OutputDebugStringW(L"Jizhu: could not save selection\n");
    }
    return ok;
}

bool Runtime::hasPendingLedger() const {
    std::lock_guard lock(state_mutex_);
    return ledger_.hasPending();
}

std::shared_ptr<Runtime> Runtime::acquire() {
    static std::mutex guard;
    static std::weak_ptr<Runtime> current;
    std::lock_guard lock(guard);
    if (auto runtime = current.lock()) return runtime;
    auto runtime = std::make_shared<Runtime>();
    if (!runtime->load()) return {};
    current = runtime;
    return runtime;
}

bool Runtime::load() {
    auto folder = module_path().parent_path();
    wchar_t local[MAX_PATH]{};
    auto length = GetEnvironmentVariableW(L"LOCALAPPDATA", local, MAX_PATH);
    if (!length || length >= MAX_PATH || !folder.is_absolute()) return false;
    home = fs::path(local) / "Jizhu" / "Input";
    const auto profile = home / "rime";
    const auto shared = folder / "rime";
    std::error_code error;
    fs::create_directories(profile, error);
    if (error || !fs::is_regular_file(shared / "jizhu.schema.yaml", error)) return false;
    library_ = LoadLibraryExW((folder / "rime.dll").c_str(), nullptr,
                              LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (!library_) return false;
    const auto get = reinterpret_cast<decltype(&rime_get_api)>(
        reinterpret_cast<void*>(GetProcAddress(library_, "rime_get_api")));
    if (!get) return false;
    api = get();
    const auto built = profile / "build" / "jizhu.table.bin";
    bool deploy = !fs::is_regular_file(built, error);
    if (!deploy) {
        const auto timestamp = fs::last_write_time(built, error);
        for (auto name : {"jizhu.dict.yaml", "jizhu.schema.yaml", "jizhu_private.schema.yaml", "default.yaml", "pinyin_simp.dict.yaml"}) {
            if (fs::last_write_time(shared / name, error) > timestamp) deploy = true;
            if (error) return false;
        }
    }
    if (!api || !spellings.load(shared) || !initialize(api, utf8(shared.wstring()), utf8(profile.wstring()), deploy)) {
        return false;
    }
    try {
        device_id = "windows-" + jizhu::deviceId(home / "input-device.id").substr(1, 36);
    } catch (const std::exception&) {
        OutputDebugStringW(L"Jizhu: cannot load input device ID, sync disabled\n");
    }
    const char* version = api->get_version();
    app_id = utf8(binary(nullptr).filename().wstring());
    model_version = version ? version : "";
    return true;
}

Runtime::~Runtime() {
    flushLedger();
    if (api) api->finalize();
    if (library_) FreeLibrary(library_);
}

bool Editor::start() {
    runtime_ = Runtime::acquire();
    if (!runtime_) return false;
    engine_ = std::make_unique<Composer>(runtime_->api, runtime_->spellings);
    history_version_ = 0;
    if (!engine_->ready()) return false;
    if (!runtime_->device_id.empty() && runtime_->settings.enabled() &&
        !launchVoice(L"--input-worker " + wide(runtime_->device_id), worker_, habits_))
        OutputDebugStringW(L"Jizhu: cannot launch input sync\n");
    return true;
}

// Read only bytes already queued by our worker. Replace suggestions between words.
void Editor::applyHabits() {
    if (!runtime_->settings.dream || !habits_) return;
    DWORD available = 0, read = 0;
    if (!PeekNamedPipe(habits_, nullptr, 0, nullptr, &available, nullptr) || !available) return;
    char bytes[16384];
    if (!ReadFile(habits_, bytes, std::min<DWORD>(available, sizeof(bytes)), &read, nullptr)) return;
    updates_.append(bytes, read);
    size_t end;
    while ((end = updates_.find('\n')) != std::string::npos) {
        auto items = Json::parse(updates_.substr(0, end), nullptr, false);
        updates_.erase(0, end + 1);
        if (!items.is_array()) continue;
        std::vector<Suggestion> habits;
        for (const auto& item : items) {
            habits.push_back({item.at("text"), item.at("kind"), item.at("spelling")});
        }
        engine_->setHabits(habits);
    }
    if (updates_.size() > sizeof(bytes)) updates_.clear();
}

void Editor::ensureHistory(bool check_disk) {
    if (!runtime_ || !engine_) return;
    if (!check_disk && history_version_ != 0 && history_version_ == runtime_->historyVersion()) {
        return;
    }
    runtime_->syncHistory(engine_->history, history_version_, check_disk);
}

static bool preserves_quotes(WPARAM key) {
    if ((key >= '0' && key <= '9') || (key >= 'A' && key <= 'Z') ||
        (key >= VK_NUMPAD0 && key <= VK_NUMPAD9)) return true;
    switch (key) {
        case VK_CAPITAL: case VK_SPACE:
        case VK_MULTIPLY: case VK_ADD: case VK_SEPARATOR:
        case VK_SUBTRACT: case VK_DECIMAL: case VK_DIVIDE:
        case VK_OEM_1: case VK_OEM_PLUS: case VK_OEM_COMMA: case VK_OEM_MINUS:
        case VK_OEM_PERIOD: case VK_OEM_2: case VK_OEM_3: case VK_OEM_4:
        case VK_OEM_5: case VK_OEM_6: case VK_OEM_8: case VK_OEM_102:
            return true;
        default: return false;
    }
}

void Editor::clearComposition() {
    if (engine_ && engine_->ready()) engine_->clear();
    source_.clear();
    text_.clear();
    view_ = {};
    pending_english_ = false;
    wheel_ = 0;
}

bool Editor::idle() const {
    return !composing() && source_.empty() && !pending_english_ &&
           status_.empty() && hint_.empty() && status_caret_ == std::wstring::npos &&
           (!popup_ || !IsWindowVisible(popup_)) && !frame_ &&
           !(engine_ && engine_->englishContext());
}

void Editor::reset(WPARAM passthrough, bool keep_quotes) {
    const bool was_idle = idle();
    if (!was_idle) clearComposition();
    const bool shift = GetKeyState(VK_SHIFT) & 0x8000;
    const bool digit = (!shift && passthrough >= '0' && passthrough <= '9') ||
                       (passthrough >= VK_NUMPAD0 && passthrough <= VK_NUMPAD9);
    const bool keep = keep_quotes || preserves_quotes(passthrough);
    const bool active = (digit || keep) && focused && focused();
    after_digit_ = digit && active;
    if (!keep || !active) {
        double_quote_open_ = single_quote_open_ = false;
    }
    if (!was_idle) display();
}

std::string Editor::punctuation(WPARAM key, bool chinese) const {
    const bool shift = GetKeyState(VK_SHIFT) & 0x8000;
    switch (key) {
        case VK_OEM_COMMA:
            if (shift) return chinese ? "《" : "<";
            return chinese ? "，" : ",";
        case VK_OEM_PERIOD:
            if (shift) return chinese ? "》" : ">";
            if (after_digit_ && !composing()) return ".";
            return chinese ? "。" : ".";
        case VK_OEM_1:
            if (shift) return chinese ? "：" : ":";
            return chinese ? "；" : ";";
        case VK_OEM_2: return shift ? (chinese ? "？" : "?") : "/";
        case VK_OEM_3: return shift ? "~" : "`";
        case VK_OEM_4: return shift ? "{" : (chinese ? "【" : "[");
        case VK_OEM_5: return shift ? "|" : (chinese ? "、" : "\\");
        case VK_OEM_6: return shift ? "}" : (chinese ? "】" : "]");
        case VK_OEM_7:
            if (shift && double_quote_open_) return "”";
            if (shift) return chinese ? "“" : "\"";
            if (!view_.input.empty()) return {};  // xi'an and don't
            return chinese ? (single_quote_open_ ? "’" : "‘") : "'";
        case VK_OEM_MINUS: return shift ? (chinese ? "——" : "_") : (englishMode() ? "-" : "");
        case VK_OEM_PLUS: return shift ? "+" : (englishMode() ? "=" : "");
        case VK_NUMPAD0: return "0";
        case VK_ADD: return "+";
        case VK_SUBTRACT: return "-";
        case VK_MULTIPLY: return "*";
        case VK_DIVIDE: return "/";
        case VK_DECIMAL: return ".";
        case '0': return shift ? (chinese ? "）" : ")") : "0";
        case '9': if (shift) return chinese ? "（" : "("; break;
        case '1': if (shift) return chinese ? "！" : "!"; break;
        case '4': if (shift) return chinese ? "￥" : "$"; break;
        case '6': if (shift) return chinese ? "……" : "^"; break;
        default:
            if (shift && key >= '2' && key <= '8') return std::string(1, "@#$%^&*"[key - '2']);
    }
    return {};
}

bool Editor::accepts(WPARAM key) const {
    if (!engine_ || !engine_->ready()) return false;
    if ('A' <= key && key <= 'Z') return true;
    auto mark = punctuation(key, !englishMode());
    if (!text_.empty()) {
        return key == VK_SPACE || key == VK_RETURN || key == VK_ESCAPE || key == VK_BACK || !mark.empty();
    }
    if (!mark.empty()) {
        if (englishMode()) return preediting() || key >= VK_OEM_1 || (GetKeyState(VK_SHIFT) & 0x8000);
        return preediting() || key == VK_OEM_7 || mark != punctuation(key, false);
    }
    if (view_.input.empty()) return false;
    if (key == VK_PRIOR || key == VK_NEXT || key == VK_SPACE ||
        (key >= VK_NUMPAD1 && key <= VK_NUMPAD9)) return true;
    if ('1' <= key && key <= '9') return true;
    switch (key) {
        case VK_BACK: case VK_ESCAPE: case VK_RETURN: case VK_OEM_7:
        case VK_OEM_MINUS: case VK_OEM_PLUS:
        case VK_LEFT: case VK_RIGHT: case VK_HOME: case VK_END: case VK_DELETE:
        case VK_UP: case VK_DOWN: return true;
        default: return false;
    }
}

bool Editor::press(WPARAM key) {
    if (!accepts(key)) return false;
    if (!composing() && key >= 'A' && key <= 'Z') applyHabits();
    if (key == VK_ESCAPE || (key == VK_BACK && !text_.empty())) {
        reset();
        return true;
    }
    if (!text_.empty()) {
        auto mark = punctuation(key, !englishMode() && !pending_english_);
        if (!mark.empty() && !text_.ends_with(mark)) text_ += mark;
        return true;
    }
    auto mark = punctuation(key, !englishMode());
    if (!mark.empty() && view_.input.empty()) {
        text_ = mark;
        return true;
    }
    auto highlighted = view_.highlighted;
    if (key == VK_UP || key == VK_DOWN) {
        if (view_.candidates.empty()) return true;
        if (key == VK_UP && highlighted) --view_.highlighted;
        else if (key == VK_DOWN && highlighted + 1 < view_.candidates.size()) ++view_.highlighted;
        else if ((key == VK_UP && view_.previous) || (key == VK_DOWN && view_.next)) {
            engine_->page(key == VK_UP);
            view_ = engine_->view();
            if (key == VK_UP) view_.highlighted = view_.candidates.size() - 1;
        }
        return true;
    }
    if (key >= VK_NUMPAD1 && key <= VK_NUMPAD9) key = '1' + key - VK_NUMPAD1;
    const bool digit = '1' <= key && key <= '9';
    if (key == VK_RETURN || ((key == VK_SPACE || !mark.empty()) && view_.candidates.empty())) {
        text_ = view_.input + punctuation(key, false);
        engine_->clear(true);
        pending_english_ = key != VK_RETURN;
    } else if (key == VK_SPACE || digit || !mark.empty()) {
        size_t index = digit && mark.empty() ? key - '1' : highlighted;
        if (index >= view_.candidates.size()) return true;
        auto mode = key == VK_SPACE ? Confirm::space : mark.empty() ? Confirm::candidate : Confirm::punctuation;
        if (!engine_->select(index, mode)) return false;
        text_ = engine_->takeCommit();
        if (!text_.empty()) {
            pending_english_ = engine_->selection().kind == "english";
            if (!pending_english_ || engine_->selection().text != view_.input) source_ = view_.input;
            if (!mark.empty()) text_ += pending_english_ ? punctuation(key, false) : mark;
        }
    } else if (key == VK_PRIOR || key == VK_NEXT || key == VK_OEM_MINUS || key == VK_OEM_PLUS) {
        bool previous = key == VK_PRIOR || key == VK_OEM_MINUS;
        if (previous ? !view_.previous : !view_.next) return true;
        engine_->page(previous);
    } else if (key == VK_LEFT || key == VK_RIGHT || key == VK_HOME || key == VK_END) {
        size_t pos = engine_->caret();
        if (key == VK_LEFT && pos) --pos;
        if (key == VK_RIGHT) ++pos;
        if (key == VK_HOME) pos = 0;
        if (key == VK_END) pos = view_.input.size();
        engine_->move(pos);
    } else {
        ensureHistory(view_.input.empty());
        int code = int(key);
        if (key == VK_BACK) code = 0xff08;
        else if (key == VK_DELETE) code = 0xffff;
        else if (key == VK_OEM_7) code = '\'';
        else {
            const bool shift = GetKeyState(VK_SHIFT) & 0x8000;
            const bool caps = englishMode() && (GetKeyState(VK_CAPITAL) & 1);
            if (shift == caps) code += 'a' - 'A';
        }
        if (!engine_->key(code)) return false;
    }
    auto next = engine_->view();
    if (englishMode() && !next.input.empty()) next.hint = next.hint.empty() ? "英文" : "英文    " + next.hint;
    if (next.input == view_.input && next.candidates == view_.candidates) next.highlighted = highlighted;
    view_ = std::move(next);
    return true;
}

void Editor::inserted() {
    const auto& choice = engine_->selection();
    if (!source_.empty()) {
        if (choice.kind != "english") {
            engine_->history.remember(choice.spelling, choice.text);
            const auto updated = runtime_->rememberHistory(choice.spelling, choice.text);
            if (history_version_ != 0 && history_version_ + 1 == updated) {
                history_version_ = updated;
            }
        }
        runtime_->recordSelection(source_, choice);
        updateFlushTimer();
    }
    finishCommit();
}

void Editor::finishCommit() {
    after_digit_ = !text_.empty() && text_.back() >= '0' && text_.back() <= '9';
    if (text_.find("“") != std::string::npos) double_quote_open_ = true;
    if (text_.find("”") != std::string::npos) double_quote_open_ = false;
    if (text_.find("‘") != std::string::npos) single_quote_open_ = true;
    if (text_.find("’") != std::string::npos) single_quote_open_ = false;
    pending_english_ = false;
    source_.clear();
    text_.clear();
}

}  // namespace jizhu
