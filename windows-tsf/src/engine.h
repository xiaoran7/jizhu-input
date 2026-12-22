#pragma once

#include <windows.h>
#include <filesystem>
#include <memory>
#include <functional>
#include "composer.h"

namespace jizhu {
std::filesystem::path module_path();
std::string utf8(const std::wstring& value);
std::wstring wide(const std::string& value);
std::wstring guid_string(REFGUID guid);

class Runtime {
public:
    static std::shared_ptr<Runtime> acquire();
    ~Runtime();
    RimeApi* api = nullptr;
    Spellings spellings;
    std::filesystem::path home;
private:
    HMODULE library_ = nullptr;
    bool load();
};

class Editor {
public:
    ~Editor();
    bool start();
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
    bool preediting() const { return !view_.input.empty(); }
    bool composing() const { return preediting() || !text_.empty(); }
    bool idle() const;
    HWND popup() const { return popup_; }
    void display(const std::wstring& status = {}, const std::wstring& hint = {},
                 std::size_t caret = std::wstring::npos);

private:
    std::string punctuation(WPARAM key, bool chinese) const;
    static LRESULT CALLBACK popupMessage(HWND, UINT, WPARAM, LPARAM, UINT_PTR, DWORD_PTR);

    std::shared_ptr<Runtime> runtime_;
    std::unique_ptr<Composer> engine_;
    View view_;
    HWND popup_ = nullptr;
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
