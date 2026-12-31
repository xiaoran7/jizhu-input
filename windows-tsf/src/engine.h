#pragma once

#include <windows.h>
#include <atomic>
#include <cstdint>
#include <filesystem>
#include <memory>
#include <mutex>
#include <functional>
#include <string>
#include <string_view>
#include <utility>
#include "composer.h"
#include "ledger_buffer.h"
#include "popup_theme.h"
#include "../../windows-voice/input_settings.h"

namespace jizhu {
std::filesystem::path module_path();
std::string utf8(const std::wstring& value);
std::wstring wide(const std::string& value);
std::wstring guid_string(REFGUID guid);
bool launchVoice(const std::wstring& arguments, HANDLE& commands, HANDLE& replies);

class Runtime {
public:
    static std::shared_ptr<Runtime> acquire();
    ~Runtime();
    RimeApi* api = nullptr;
    Spellings spellings;
    std::filesystem::path home;
    const InputSettings settings;
    const std::string server = utf8(settings.server);
    std::string app_id;
    std::string device_id;
    std::string model_version;

    std::uint64_t historyVersion() const { return history_version_.load(std::memory_order_acquire); }
    bool syncHistory(History& target, std::uint64_t& version, bool check_disk);
    std::uint64_t rememberHistory(const std::string& spelling, const std::string& text);
    bool recordSelection(const std::string& input, const Suggestion& choice);
    bool flushLedger();
    bool hasPendingLedger() const;

private:
    struct FileStamp {
        bool exists = false;
        std::uint64_t size = 0;
        std::uint64_t mtime = 0;
        bool operator==(const FileStamp&) const = default;
    };

    HMODULE library_ = nullptr;
    mutable std::mutex state_mutex_;
    bool history_loaded_ = false;
    FileStamp history_stamp_{};
    std::atomic<std::uint64_t> history_version_{0};
    History history_;
    LedgerBuffer ledger_;
    bool load();
    void ensureHistoryLocked(bool check_disk);
    bool writeLedgerLocked(std::string_view data);
};

class Editor {
public:
    ~Editor();
    bool start();
    void flush();
    void clearComposition();
    void reset(WPARAM passthrough = 0, bool keep_quotes = false);
    bool accepts(WPARAM key) const;
    bool press(WPARAM key);
    void toggleLanguage();
    bool englishMode() const { return engine_->englishMode(); }
    std::pair<bool, bool> quoteParity() const { return {double_quote_open_, single_quote_open_}; }
    void setQuoteParity(bool double_open, bool single_open) {
        double_quote_open_ = double_open;
        single_quote_open_ = single_open;
    }
    std::function<void(WPARAM)> click;
    std::function<bool()> focused;
    std::function<void()> blur;
    RECT caret{};
    bool caret_clipped = false;
    RECT screen{};
    const std::string& commit() const { return text_; }
    void inserted();
    void finishCommit();
    bool preediting() const { return !view_.input.empty(); }
    bool composing() const { return preediting() || !text_.empty(); }
    bool idle() const;
    const std::wstring& status() const { return status_; }
    HWND popup() const { return popup_; }
    void display(const std::wstring& status = {}, const std::wstring& hint = {},
                 std::size_t caret = std::wstring::npos, bool transient = false);

private:
    std::string punctuation(WPARAM key, bool chinese) const;
    void ensureHistory(bool check_disk);
    void updateFlushTimer();
    static LRESULT CALLBACK popupMessage(HWND, UINT, WPARAM, LPARAM, UINT_PTR, DWORD_PTR);

    std::shared_ptr<Runtime> runtime_;
    std::unique_ptr<Composer> engine_;
    std::uint64_t history_version_ = 0;
    View view_;
    HWND popup_ = nullptr;
    HANDLE worker_ = nullptr;
    HANDLE habits_ = nullptr;
    std::string updates_;
    void applyHabits();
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
    bool track_focus_ = false;
    void loseFocus();
    void draw(bool raise = true);
    void refreshTheme();
    PopupTheme theme_ = lightPopupTheme();
    bool theme_dirty_ = true;
    ULONG_PTR graphics_ = 0;
    HBITMAP frame_ = nullptr;
    std::string text_;
    std::string source_;
    std::vector<std::pair<RECT, WPARAM>> targets_;
};
}  // namespace jizhu
