#include "engine.h"

#include <chrono>
#include <deque>
#include <iterator>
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

static PersistenceWorker::HistoryEntries load_history(const fs::path& path,
                                                      const PersistenceWorker::StopFlag& stop_requested) {
    if (stop_requested.load(std::memory_order_acquire)) return {};
    std::ifstream file(path, std::ios::binary);
    if (!file) return {};
    file.seekg(0, std::ios::end);
    std::string line;
    if (file.tellg() > 256 * 1024) {
        file.seekg(-256 * 1024, std::ios::end);
        std::getline(file, line);
    } else file.seekg(0);
    std::deque<std::pair<std::string, std::string>> entries;
    while (std::getline(file, line)) {
        if (stop_requested.load(std::memory_order_acquire)) return {};
        auto event = Json::parse(line, nullptr, false);
        if (!event.is_object() || event["event_type"] != "candidate_accepted") continue;
        auto& data = event["payload"];
        if (!data.is_object() || !data["candidate"].is_string()) continue;
        auto& code = data.contains("spelling") ? data["spelling"] : data["input"];
        if (!code.is_string()) continue;
        std::string spelling = code.get<std::string>();
        std::string candidate = data["candidate"].get<std::string>();
        if (!History::valid(spelling, candidate)) continue;
        entries.emplace_back(std::move(spelling), std::move(candidate));
        if (entries.size() > History::capacity) entries.pop_front();
    }
    return {std::make_move_iterator(entries.begin()), std::make_move_iterator(entries.end())};
}

static bool append_events(const fs::path& path, const std::string& batch) {
    if (batch.empty()) return true;
    auto file = CreateFileW(path.c_str(), FILE_APPEND_DATA,
                            FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (file == INVALID_HANDLE_VALUE) return false;
    size_t offset = 0;
    bool ok = true;
    while (offset < batch.size()) {
        const size_t remaining = batch.size() - offset;
        const DWORD chunk = static_cast<DWORD>(remaining > (1u << 20) ? (1u << 20) : remaining);
        DWORD written = 0;
        if (!WriteFile(file, batch.data() + offset, chunk, &written, nullptr) || written == 0) {
            ok = false;
            break;
        }
        offset += written;
    }
    CloseHandle(file);
    return ok;
}

static bool serialize_event(const Runtime& runtime, const std::string& input, const Suggestion& choice,
                            std::string& out) {
    using namespace std::chrono;
    GUID id{};
    if (FAILED(CoCreateGuid(&id))) return false;
    const auto now = duration_cast<milliseconds>(system_clock::now().time_since_epoch()).count();
    Json event = {
        {"event_type", "candidate_accepted"}, {"event_id", utf8(guid_string(id))},
        {"device_id", runtime.device_id},
        {"app_id", runtime.app_id},
        {"language", "zh-CN"}, {"occurred_at_ms", now},
        {"model_id", "librime"}, {"model_version", runtime.model_version},
        {"payload", {{"input", input}, {"candidate", choice.text}, {"kind", choice.kind},
                     {"spelling", choice.spelling}, {"ranker_version", 4}}}
    };
    out = event.dump() + '\n';
    return true;
}

size_t Runtime::active_workers() {
    return PersistenceWorker::active_workers();
}

bool Runtime::enqueue_event(std::string line) {
    return persistence_ && persistence_->enqueue(std::move(line));
}

uint64_t Runtime::remember_history(std::string spelling, std::string text) {
    return persistence_ ? persistence_->remember_history(std::move(spelling), std::move(text)) : 0;
}

bool Runtime::copy_loaded_history(PersistenceWorker::HistoryEntries& out, uint64_t& version) const {
    return persistence_ && persistence_->copy_loaded_history(out, version);
}

bool Runtime::wait_for_history(std::chrono::milliseconds timeout) const {
    return !persistence_ || persistence_->wait_for_history(timeout);
}

bool Runtime::flush(std::chrono::milliseconds timeout) {
    return !persistence_ || persistence_->flush(timeout);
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
    const auto get = reinterpret_cast<decltype(&rime_get_api)>(GetProcAddress(library_, "rime_get_api"));
    if (!get) return false;
    api = get();
    const auto built = profile / "build" / "jizhu.table.bin";
    bool deploy = !fs::is_regular_file(built, error);
    if (!deploy) {
        const auto timestamp = fs::last_write_time(built, error);
        for (auto name : {"jizhu.dict.yaml", "jizhu.schema.yaml", "default.yaml", "pinyin_simp.dict.yaml"}) {
            if (fs::last_write_time(shared / name, error) > timestamp) deploy = true;
            if (error) return false;
        }
    }
    if (!api || !spellings.load(shared) || !initialize(api, utf8(shared.wstring()), utf8(profile.wstring()), deploy)) {
        return false;
    }
    app_id = utf8(binary(nullptr).filename().wstring());
    const char* user_id = api->get_user_id();
    device_id = std::string("windows-") + (user_id ? user_id : "");
    const char* version = api->get_version();
    model_version = version ? version : "";
    const auto ledger = home / "input-events.ndjson";
    persistence_ = std::make_unique<PersistenceWorker>(
        [ledger](const PersistenceWorker::StopFlag& stop_requested) {
            return load_history(ledger, stop_requested);
        },
        [ledger](const std::string& batch) { return append_events(ledger, batch); },
        PersistenceWorker::default_max_queue,
        [] { OutputDebugStringW(L"Jizhu: could not save selection\n"); },
        History::capacity);
    return true;
}

Runtime::~Runtime() {
    if (persistence_) {
        persistence_->stop();
        persistence_.reset();
    }
    if (api) api->finalize();
    if (library_) FreeLibrary(library_);
}

void Editor::syncHistory(bool wait_once) {
    if (!runtime_ || !engine_) return;
    if (wait_once && history_version_ == 0 && !waited_for_history_) {
        waited_for_history_ = true;
        runtime_->wait_for_history(std::chrono::milliseconds(15));
    }
    PersistenceWorker::HistoryEntries restored;
    uint64_t version = history_version_;
    if (!runtime_->copy_loaded_history(restored, version)) return;
    engine_->history.replace(restored);
    history_version_ = version;
}

bool Editor::start() {
    runtime_ = Runtime::acquire();
    if (!runtime_) return false;
    engine_ = std::make_unique<Composer>(runtime_->api, runtime_->spellings);
    history_version_ = 0;
    waited_for_history_ = false;
    syncHistory(false);
    return engine_->ready();
}

static bool preserves_quotes(WPARAM key) {
    if ((key >= '0' && key <= '9') || (key >= 'A' && key <= 'Z') ||
        (key >= VK_NUMPAD0 && key <= VK_NUMPAD9)) return true;
    switch (key) {
        case VK_SPACE:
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
        case VK_OEM_MINUS: return shift ? (chinese ? "——" : "_") : "";
        case VK_OEM_PLUS: return shift ? "+" : "";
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
    auto mark = punctuation(key, true);
    if (!text_.empty()) {
        return key == VK_SPACE || key == VK_RETURN || key == VK_ESCAPE || key == VK_BACK || !mark.empty();
    }
    if (!mark.empty()) return preediting() || key == VK_OEM_7 || mark != punctuation(key, false);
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
    syncHistory(true);
    if (key == VK_ESCAPE || (key == VK_BACK && !text_.empty())) {
        reset();
        return true;
    }
    if (!text_.empty()) {
        auto mark = punctuation(key, !pending_english_);
        if (!mark.empty() && !text_.ends_with(mark)) text_ += mark;
        return true;
    }
    auto mark = punctuation(key, true);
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
            if (!pending_english_) source_ = view_.input;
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
        int code = int(key);
        if (key == VK_BACK) code = 0xff08;
        else if (key == VK_DELETE) code = 0xffff;
        else if (key == VK_OEM_7) code = '\'';
        else if (!(GetKeyState(VK_SHIFT) & 0x8000)) code += 'a' - 'A';
        if (!engine_->key(code)) return false;
    }
    auto next = engine_->view();
    if (next.input == view_.input && next.candidates == view_.candidates) next.highlighted = highlighted;
    view_ = std::move(next);
    return true;
}

void Editor::inserted() {
    const auto& choice = engine_->selection();
    if (!source_.empty()) {
        syncHistory(false);
        engine_->history.remember(choice.spelling, choice.text);
        if (History::valid(choice.spelling, choice.text)) {
            const uint64_t next_version = runtime_->remember_history(choice.spelling, choice.text);
            if (history_version_ != 0 && next_version == history_version_ + 1) {
                history_version_ = next_version;
            }
        }
        std::string line;
        if (!serialize_event(*runtime_, source_, choice, line) || !runtime_->enqueue_event(std::move(line))) {
            OutputDebugStringW(L"Jizhu: could not save selection\n");
        }
    }
    finishCommit();
}

void Editor::flush() {
    if (runtime_) runtime_->flush();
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
