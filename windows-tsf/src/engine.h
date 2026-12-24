#pragma once

#include <windows.h>
#include <chrono>
#include <filesystem>
#include <memory>
#include <functional>
#include <string>
#include "composer.h"
#include "persistence.h"

namespace jizhu {
std::filesystem::path module_path();
std::string utf8(const std::wstring& value);
std::wstring wide(const std::string& value);
std::wstring guid_string(REFGUID guid);

class Runtime {
public:
    static std::shared_ptr<Runtime> acquire();
    static size_t active_workers();
    ~Runtime();
    bool enqueue_event(std::string line);
    uint64_t remember_history(std::string spelling, std::string text);
    bool copy_loaded_history(PersistenceWorker::HistoryEntries& out, uint64_t& version) const;
    bool wait_for_history(std::chrono::milliseconds timeout) const;
    bool flush(std::chrono::milliseconds timeout = PersistenceWorker::default_timeout);
    RimeApi* api = nullptr;
    Spellings spellings;
    std::filesystem::path home;
    std::string app_id;
    std::string device_id;
    std::string model_version;
private:
    HMODULE library_ = nullptr;
    std::unique_ptr<PersistenceWorker> persistence_;
    bool load();
};

class Editor {
public:
    ~Editor();
    bool start();
    std::shared_ptr<Runtime> runtime() const { return runtime_; }
    void clearComposition();
    void reset(WPARAM passthrough = 0, bool keep_quotes = false);
    bool accepts(WPARAM key) const;
    bool press(WPARAM key);
    std::function<void(WPARAM)> click;
    std::function<bool()> focused;
    RECT caret{};
    bool caret_clipped = false;
    RECT screen{};
    const std::string& commit() const { return text_; }
    void inserted();
    void finishCommit();
    void flush();
    bool preediting() const { return !view_.input.empty(); }
    bool composing() const { return preediting() || !text_.empty(); }
    bool idle() const;
    HWND popup() const { return popup_; }
    void display(const std::wstring& status = {}, const std::wstring& hint = {},
                 std::size_t caret = std::wstring::npos);

private:
    void syncHistory(bool wait_once = false);
    std::string punctuation(WPARAM key, bool chinese) const;
    static LRESULT CALLBACK popupMessage(HWND, UINT, WPARAM, LPARAM, UINT_PTR, DWORD_PTR);

    std::shared_ptr<Runtime> runtime_;
    std::unique_ptr<Composer> engine_;
    View view_;
    HWND popup_ = nullptr;
    uint64_t history_version_ = 0;
    bool waited_for_history_ = false;
    bool pending_english_ = false;
    bool after_digit_ = false;
    bool double_quote_open_ = false;
    bool single_quote_open_ = false;
    POINT anchor_{};
    bool has_anchor_ = false;
    WPARAM hover_ = 0;
    WPARAM pressed_ = 0;
    int wheel_ = 0;
    std::wstring status_, hint_;
    std::size_t status_caret_ = std::wstring::npos;
    void draw(bool raise = true);
    ULONG_PTR graphics_ = 0;
    HBITMAP frame_ = nullptr;
    std::string text_;
    std::string source_;
    std::vector<std::pair<RECT, WPARAM>> targets_;
};
}  // namespace jizhu
