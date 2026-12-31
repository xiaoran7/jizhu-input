#include "jizhu_tsf.h"
#include "dictation.h"
#include "engine.h"
#include "popup_action.h"
#include <initguid.h>
#include <inputscope.h>
#include <algorithm>
#include <atomic>
#include <functional>
#include <optional>

static_assert(jizhu::kVkPrior == VK_PRIOR && jizhu::kVkNext == VK_NEXT &&
              jizhu::kVkNumpad1 == VK_NUMPAD1 && jizhu::kVkNumpad9 == VK_NUMPAD9);

namespace {
using jizhu::guid_string;
std::atomic<ULONG> g_object_count = 0;
std::atomic<ULONG> g_server_locks = 0;

bool allowed_scope(InputScope scope) {
    switch (scope) {
        case IS_PRIVATE: case IS_PASSWORD: case IS_NUMERIC_PASSWORD: case IS_NUMERIC_PIN:
        case IS_ALPHANUMERIC_PIN: case IS_ALPHANUMERIC_PIN_SET: case IS_LOGINNAME:
        case IS_URL: case IS_EMAIL_USERNAME: case IS_EMAIL_SMTPEMAILADDRESS:
        case IS_EMAILNAME_OR_ADDRESS: return false;
        // The SDK defines the ordinary scopes contiguously. Custom grammars
        // and future values give us no assurance about the input field.
        default: return scope >= IS_DEFAULT && scope <= IS_CHAT_WITHOUT_EMOJI;
    }
}

struct Selection {
    LONG start = -1;
    LONG length = 0;
    bool operator==(const Selection&) const = default;
};

bool is_mouse_cancel_message(WPARAM message) {
    switch (message) {
        case WM_LBUTTONDOWN: case WM_LBUTTONUP: case WM_LBUTTONDBLCLK:
        case WM_RBUTTONDOWN: case WM_RBUTTONUP: case WM_RBUTTONDBLCLK:
        case WM_MBUTTONDOWN: case WM_MBUTTONUP: case WM_MBUTTONDBLCLK:
        case WM_XBUTTONDOWN: case WM_XBUTTONUP: case WM_XBUTTONDBLCLK:
        case WM_NCLBUTTONDOWN: case WM_NCLBUTTONUP: case WM_NCLBUTTONDBLCLK:
        case WM_NCRBUTTONDOWN: case WM_NCRBUTTONUP: case WM_NCRBUTTONDBLCLK:
        case WM_NCMBUTTONDOWN: case WM_NCMBUTTONUP: case WM_NCMBUTTONDBLCLK:
        case WM_NCXBUTTONDOWN: case WM_NCXBUTTONUP: case WM_NCXBUTTONDBLCLK:
        case WM_MOUSEWHEEL: case WM_MOUSEHWHEEL:
            return true;
        default:
            return false;
    }
}

class JizhuInputProcessor;
thread_local JizhuInputProcessor* g_shift_mouse_owner = nullptr;

bool input_allowed(ITfContext* context, TfEditCookie cookie, RECT* caret, Selection* position = nullptr,
                   RECT* screen = nullptr, bool* caret_clipped = nullptr) {
    ITfReadOnlyProperty* property = nullptr;
    HRESULT hr = context->GetAppProperty(GUID_PROP_INPUTSCOPE, &property);
    if (hr != S_OK || !property) {
        if (property) property->Release();
        return false;
    }
    TF_SELECTION selection{};
    ULONG count = 0;
    VARIANT value{};
    hr = context->GetSelection(cookie, TF_DEFAULT_SELECTION, 1, &selection, &count);
    if (hr == S_OK && count == 1 && selection.range) {
        hr = property->GetValue(cookie, selection.range, &value);
    }
    property->Release();
    bool allowed = false;
    if (hr == S_OK && value.vt == VT_UNKNOWN && value.punkVal) {
        ITfInputScope* scope = nullptr;
        hr = value.punkVal->QueryInterface(IID_ITfInputScope, reinterpret_cast<void**>(&scope));
        if (hr == S_OK && scope) {
            InputScope* scopes = nullptr;
            UINT size = 0;
            hr = scope->GetInputScopes(&scopes, &size);
            allowed = hr == S_OK && scopes && size > 0 && std::all_of(scopes, scopes + size, allowed_scope);
            CoTaskMemFree(scopes);
        }
        if (scope) scope->Release();
    }
    if (allowed && position) {
        ITfRangeACP* range = nullptr;
        if (selection.range->QueryInterface(IID_ITfRangeACP, reinterpret_cast<void**>(&range)) == S_OK && range) {
            range->GetExtent(&position->start, &position->length);
            range->Release();
        }
    }
    if (allowed && (caret || screen)) {
        if (caret) *caret = {};
        if (caret_clipped) *caret_clipped = false;
        if (screen) *screen = {};
        ITfContextView* view = nullptr;
        if (context->GetActiveView(&view) == S_OK && view) {
            if (caret) {
                RECT bounds{};
                BOOL clipped = FALSE;
                if (view->GetTextExt(cookie, selection.range, &bounds, &clipped) == S_OK &&
                    bounds.right >= bounds.left && bounds.bottom > bounds.top) {
                    *caret = bounds;
                    if (caret_clipped) *caret_clipped = clipped != FALSE;
                }
            }
            if (screen) {
                RECT ext{};
                if (view->GetScreenExt(&ext) == S_OK && ext.right > ext.left && ext.bottom > ext.top) {
                    *screen = ext;
                }
            }
            view->Release();
        }
    }
    if (selection.range) selection.range->Release();
    VariantClear(&value);
    return allowed;
}

class KeySession final : public ITfEditSession {
public:
    explicit KeySession(std::function<HRESULT(TfEditCookie)> work) : work_(std::move(work)) {
        ++g_object_count;
    }
    ~KeySession() { --g_object_count; }

    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void **object) override {
        if (!object) return E_POINTER;
        *object = nullptr;
        if (riid == IID_IUnknown || riid == IID_ITfEditSession) {
            *object = static_cast<ITfEditSession *>(this);
            AddRef();
            return S_OK;
        }
        return E_NOINTERFACE;
    }

    ULONG STDMETHODCALLTYPE AddRef() override { return ++references_; }

    ULONG STDMETHODCALLTYPE Release() override {
        ULONG value = --references_;
        if (value == 0) delete this;
        return value;
    }

    HRESULT STDMETHODCALLTYPE DoEditSession(TfEditCookie cookie) override {
        return work_(cookie);
    }

private:
    std::atomic<ULONG> references_{1};
    std::function<HRESULT(TfEditCookie)> work_;
};

jizhu::EditSessionStatus edit_session_status(HRESULT result) noexcept {
    if (result == S_OK) return jizhu::EditSessionStatus::ok;
    if (result == TF_E_SYNCHRONOUS) return jizhu::EditSessionStatus::synchronous_lock;
    return jizhu::EditSessionStatus::failed;
}

HRESULT insert_text(ITfContext* context, TfEditCookie cookie, const std::wstring& value) {
    ITfInsertAtSelection* insert = nullptr;
    if (value.empty()) return E_FAIL;
    HRESULT hr = context->QueryInterface(IID_ITfInsertAtSelection, reinterpret_cast<void**>(&insert));
    if (FAILED(hr)) return hr;
    ITfRange* range = nullptr;
    hr = insert->InsertTextAtSelection(cookie, 0, value.c_str(), static_cast<LONG>(value.size()), &range);
    if (range) range->Release();
    insert->Release();
    return hr;
}

class JizhuInputProcessor final : public ITfTextInputProcessor, public ITfKeyEventSink {
public:
    JizhuInputProcessor() { g_object_count.fetch_add(1); }

    ~JizhuInputProcessor() {
        Deactivate();
        g_object_count.fetch_sub(1);
    }

    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void **object) override {
        if (!object) return E_POINTER;
        *object = nullptr;
        if (riid == IID_IUnknown || riid == IID_ITfTextInputProcessor) *object = static_cast<ITfTextInputProcessor *>(this);
        else if (riid == IID_ITfKeyEventSink) *object = static_cast<ITfKeyEventSink *>(this);
        else return E_NOINTERFACE;
        AddRef();
        return S_OK;
    }

    ULONG STDMETHODCALLTYPE AddRef() override { return ++references_; }

    ULONG STDMETHODCALLTYPE Release() override {
        ULONG value = --references_;
        if (value == 0) delete this;
        return value;
    }

    HRESULT STDMETHODCALLTYPE Activate(ITfThreadMgr *thread_manager, TfClientId client_id) override {
        if (!thread_manager) return E_INVALIDARG;
        Deactivate();
        auto editor = std::make_unique<jizhu::Editor>();
        if (!editor->start()) return E_FAIL;
        ITfKeystrokeMgr* keystrokes = nullptr;
        HRESULT hr = thread_manager->QueryInterface(IID_ITfKeystrokeMgr, reinterpret_cast<void**>(&keystrokes));
        if (FAILED(hr)) return hr;
        hr = keystrokes->AdviseKeyEventSink(client_id, this, TRUE);
        if (FAILED(hr)) {
            keystrokes->Release();
            return hr;
        }
        client_id_ = client_id;
        keystrokes_ = keystrokes;
        editor->focused = [this, thread_manager] {
            selection_fresh_ = false;
            const bool dictating = dictation_ && dictation_->active();
            const bool context_focused =
                context_ && GetFocus() == field_ && jizhu::focusedContext(thread_manager, context_) &&
                (!dictating || dictation_->focused());
            if (!context_focused) return false;
            const HRESULT result = edit(context_, TF_ES_READ, [this, dictating](TfEditCookie cookie) {
                const bool ok =
                    dictating
                        ? input_allowed(context_, cookie, &editor_->caret, nullptr, &editor_->screen,
                                        &editor_->caret_clipped)
                        : check_selection(cookie, &editor_->caret, &editor_->screen, &editor_->caret_clipped);
                return ok ? S_OK : S_FALSE;
            });
            const auto outcome = jizhu::resolveFocusPollOutcome(
                dictating ? jizhu::FocusPollMode::dictation : jizhu::FocusPollMode::selection,
                context_focused, edit_session_status(result));
            selection_fresh_ = outcome.selectionFresh;
            // The host may already hold a lock during a layout notification.
            return outcome.focused;
        };
        editor->blur = [this] {
            if (dictation_ && dictation_->active()) dictation_->cancel();
            else if (editor_) editor_->reset();
        };
        editor->click = [this](WPARAM key) {
            popup_action(context_, key);
        };
        editor_ = std::move(editor);
        constexpr wchar_t label[] = L"机杼听写";
        if (keystrokes_->PreserveKey(client_id_, GUID_JIZHU_DICTATION, &JIZHU_DICTATION_KEY,
                                     label, std::size(label) - 1) == S_OK) {
            dictation_ = std::make_unique<jizhu::Dictation>(*editor_, thread_manager);
        } else OutputDebugStringW(L"Jizhu: Ctrl+Alt+J is unavailable\n");
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE Deactivate() override {
        if (dictation_) {
            dictation_.reset();
            keystrokes_->UnpreserveKey(GUID_JIZHU_DICTATION, &JIZHU_DICTATION_KEY);
        }
        if (keystrokes_) {
            keystrokes_->UnadviseKeyEventSink(client_id_);
            keystrokes_->Release();
            keystrokes_ = nullptr;
        }
        change_context(nullptr);
        if (editor_) editor_->flush();
        editor_.reset();
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE OnSetFocus(WINBOOL) override {
        change_context(nullptr);
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE OnTestKeyDown(ITfContext* context, WPARAM key, LPARAM flags, WINBOOL* eaten) override {
        return key_session(context, key, flags, true, eaten);
    }

    HRESULT STDMETHODCALLTYPE OnKeyDown(ITfContext* context, WPARAM key, LPARAM flags, WINBOOL* eaten) override {
        return key_session(context, key, flags, false, eaten);
    }

    HRESULT STDMETHODCALLTYPE OnTestKeyUp(ITfContext* context, WPARAM key, LPARAM, WINBOOL* eaten) override {
        return key_session(context, key, 0, true, eaten, true);
    }

    HRESULT STDMETHODCALLTYPE OnKeyUp(ITfContext* context, WPARAM key, LPARAM, WINBOOL* eaten) override {
        return key_session(context, key, 0, false, eaten, true);
    }

    HRESULT STDMETHODCALLTYPE OnPreservedKey(ITfContext* context, REFGUID id, WINBOOL* eaten) override {
        if (!eaten) return E_POINTER;
        *eaten = FALSE;
        clear_shift_tap();
        if (!context || id != GUID_JIZHU_DICTATION || !dictation_) return S_OK;
        change_context(context);
        const HRESULT allowed = edit(context, TF_ES_READ, [this, context](TfEditCookie cookie) {
            return input_allowed(context, cookie, &editor_->caret, nullptr, &editor_->screen, &editor_->caret_clipped) ? S_OK : S_FALSE;
        });
        switch (jizhu::resolvePreservedKeyAction(edit_session_status(allowed))) {
            case jizhu::PreservedKeyAction::keep:
                break;
            case jizhu::PreservedKeyAction::cancel:
                dictation_->cancel();
                editor_->reset();
                break;
            case jizhu::PreservedKeyAction::start:
                if (!editor_->composing()) *eaten = dictation_->start(context);
                break;
        }
        return S_OK;
    }

private:
    static LRESULT CALLBACK shift_mouse_hook(int code, WPARAM wParam, LPARAM info) {
        HHOOK hook = nullptr;
        if (auto* owner = g_shift_mouse_owner) {
            hook = owner->shift_mouse_hook_;
            if (code >= 0 && info) {
                const auto* msg = reinterpret_cast<const MSG*>(info);
                if (is_mouse_cancel_message(msg->message)) {
                    owner->shift_tap_ = false;
                }
            }
        }
        return CallNextHookEx(hook, code, wParam, info);
    }

    void arm_shift_mouse_hook() {
        if (g_shift_mouse_owner && g_shift_mouse_owner != this) {
            g_shift_mouse_owner->unhook_shift_mouse();
        }
        if (shift_mouse_hook_) return;
        g_shift_mouse_owner = this;
        shift_mouse_hook_ = SetWindowsHookExW(WH_GETMESSAGE, shift_mouse_hook, nullptr, GetCurrentThreadId());
        if (!shift_mouse_hook_) g_shift_mouse_owner = nullptr;
    }

    void unhook_shift_mouse() {
        if (shift_mouse_hook_) {
            UnhookWindowsHookEx(shift_mouse_hook_);
            shift_mouse_hook_ = nullptr;
        }
        if (g_shift_mouse_owner == this) g_shift_mouse_owner = nullptr;
    }

    void clear_shift_tap() {
        shift_tap_ = false;
        unhook_shift_mouse();
    }

    void change_context(ITfContext* next) {
        if (next == context_ && next && field_ == GetFocus()) return;
        clear_shift_tap();
        shift_selection_ = {};
        field_ = GetFocus();
        if (dictation_) dictation_->cancel();
        if (editor_) editor_->reset();
        if (context_) context_->Release();
        context_ = next;
        if (next) next->AddRef();
    }

    HRESULT edit(ITfContext* context, DWORD access, std::function<HRESULT(TfEditCookie)> work) {
        auto session = new KeySession(std::move(work));
        HRESULT result = E_FAIL;
        HRESULT request = context->RequestEditSession(client_id_, session, TF_ES_SYNC | access, &result);
        session->Release();
        return request == S_OK ? result : request;
    }

    void voice_key(ITfContext* context, WPARAM key, LPARAM flags, bool test, WINBOOL* eaten) {
        if (!dictation_->focused()) {
            dictation_->cancel();
            return;
        }
        *eaten = TRUE;
        if (key == VK_RETURN && (flags & (1L << 30))) return;
        if (key == VK_ESCAPE) {
            if (!test) {
                if (editor_->composing()) dictation_->press(key);
                else dictation_->cancel();
            }
            return;
        }
        bool commit = dictation_->confirming(key);
        HRESULT result = edit(context, commit && !test ? TF_ES_READWRITE : TF_ES_READ, [&](TfEditCookie cookie) -> HRESULT {
            if (!input_allowed(context, cookie, &editor_->caret, nullptr, &editor_->screen, &editor_->caret_clipped) || !dictation_->focused()) {
                dictation_->cancel();
                *eaten = FALSE;
                return S_FALSE;
            }
            return commit && !test ? insert_text(context, cookie, dictation_->draft()) : S_OK;
        });
        if (!dictation_ || !dictation_->active()) return;
        switch (jizhu::resolveVoiceKeyAction(edit_session_status(result), commit, test)) {
            case jizhu::VoiceKeyAction::none:
                break;
            case jizhu::VoiceKeyAction::press:
                dictation_->press(key);
                break;
            case jizhu::VoiceKeyAction::inserted:
                dictation_->inserted();
                break;
            case jizhu::VoiceKeyAction::failed:
                dictation_->failed();
                break;
            case jizhu::VoiceKeyAction::cancel:
                dictation_->cancel();
                break;
        }
    }

    // A layout change only moves the popup. A different selection cancels the old composition.
    bool check_selection(TfEditCookie cookie, RECT* caret, RECT* screen = nullptr, bool* caret_clipped = nullptr,
                         std::optional<Selection>* moved = nullptr) {
        if (moved) moved->reset();
        Selection position;
        if (!input_allowed(context_, cookie, caret, &position, screen, caret_clipped)) return false;
        if (editor_->composing() && position != selection_) {
            if (moved) *moved = position;
            return false;
        }
        selection_ = position;
        return true;
    }

    static bool is_passthrough_key(WPARAM key) {
        if ((key >= VK_F1 && key <= VK_F24) ||
            (key >= VK_BROWSER_BACK && key <= VK_BROWSER_HOME) ||
            (key >= VK_VOLUME_MUTE && key <= VK_VOLUME_UP) ||
            (key >= VK_MEDIA_NEXT_TRACK && key <= VK_MEDIA_PLAY_PAUSE) ||
            (key >= VK_LAUNCH_MAIL && key <= VK_LAUNCH_APP2)) return true;
        switch (key) {
            case VK_CAPITAL: case VK_NUMLOCK: case VK_SCROLL: case VK_SNAPSHOT:
            case VK_PAUSE: case VK_PRINT: case VK_SLEEP:
                return true;
            default: return false;
        }
    }

    HRESULT key_session(ITfContext* context, WPARAM key, LPARAM flags, bool test, WINBOOL* eaten,
                        bool release = false) {
        if (!eaten) return E_POINTER;
        *eaten = FALSE;
        if (!editor_) return S_OK;
        const bool shift = key == VK_SHIFT || key == VK_LSHIFT || key == VK_RSHIFT;
        if (release && (!shift || !shift_tap_)) {
            if (shift) unhook_shift_mouse();
            return S_OK;
        }
        change_context(context);
        if (!context) return S_OK;
        if (!shift) clear_shift_tap();
        const bool ctrl = (GetKeyState(VK_CONTROL) & 0x8000) != 0;
        const bool alt = (GetKeyState(VK_MENU) & 0x8000) != 0;
        const bool win = ((GetKeyState(VK_LWIN) | GetKeyState(VK_RWIN)) & 0x8000) != 0;
        const bool other_modifier = alt || win;
        if (shift) {
            const bool composing = editor_->preediting();
            const bool mouse_button = (GetKeyState(VK_LBUTTON) | GetKeyState(VK_RBUTTON) |
                                       GetKeyState(VK_MBUTTON) | GetKeyState(VK_XBUTTON1) |
                                       GetKeyState(VK_XBUTTON2)) & 0x8000;
            if (ctrl || other_modifier || mouse_button ||
                (!composing && (editor_->composing() || (dictation_ && dictation_->active())))) {
                clear_shift_tap();
                return S_OK;
            }
            if (!editor_->focused()) {
                change_context(nullptr);
                return S_OK;
            }
            if (!composing && !selection_fresh_) {
                clear_shift_tap();
                return S_OK;
            }
            if (!release) {
                if (!test) {
                    if (!(flags & (1L << 30)) && !shift_tap_) {
                        shift_tap_ = true;
                        shift_composing_ = composing;
                        shift_started_ = GetTickCount64();
                        shift_selection_ = selection_;
                        arm_shift_mouse_hook();
                    } else {
                        clear_shift_tap();
                    }
                }
                *eaten = TRUE;
                return S_OK;
            }
            if (!shift_tap_ || composing != shift_composing_ ||
                (!composing && (selection_ != shift_selection_ || GetTickCount64() - shift_started_ > 500))) {
                clear_shift_tap();
                return S_OK;
            }
            if (!test) clear_shift_tap();
            if (!composing) {
                if (!test) editor_->toggleLanguage();
                *eaten = TRUE;
                return S_OK;
            }
            key = VK_RETURN;
        }
        if (dictation_ && dictation_->active()) {
            if (key == VK_CAPITAL ||
                key == VK_CONTROL || key == VK_LCONTROL || key == VK_RCONTROL ||
                key == VK_MENU || key == VK_LMENU || key == VK_RMENU) return S_OK;
            const bool modified = ctrl || other_modifier;
            if (!modified && is_passthrough_key(key)) return S_OK;
            if (modified && key == JIZHU_DICTATION_KEY.uVKey) return S_OK;
            if (!modified && dictation_->accepts(key)) {
                voice_key(context, key, flags, test, eaten);
                return S_OK;
            }
            dictation_->cancel();
        }
        if (key == VK_ESCAPE &&
            jizhu::shouldEatEscapeForSaveAlert(ctrl, other_modifier, editor_->composing(),
                                               dictation_ && dictation_->showingSaveAlert())) {
            if (!test) dictation_->dismissSaveAlert();
            *eaten = TRUE;
            return S_OK;
        }
        if (is_passthrough_key(key)) return S_OK;
        if (ctrl || other_modifier) {
            static_assert(jizhu::isCtrlOrAltVirtualKey(VK_CONTROL) &&
                          jizhu::isCtrlOrAltVirtualKey(VK_LCONTROL) &&
                          jizhu::isCtrlOrAltVirtualKey(VK_RCONTROL) &&
                          jizhu::isCtrlOrAltVirtualKey(VK_MENU) &&
                          jizhu::isCtrlOrAltVirtualKey(VK_LMENU) &&
                          jizhu::isCtrlOrAltVirtualKey(VK_RMENU) &&
                          !jizhu::isCtrlOrAltVirtualKey(VK_LWIN) &&
                          !jizhu::isCtrlOrAltVirtualKey(VK_RWIN));
            const bool keep_quotes = jizhu::modifierKeydownPreservesQuotes(key, ctrl, alt, win);
            editor_->reset(0, keep_quotes);
            return S_OK;
        }
        const bool caps_passthrough = !editor_->englishMode() && (GetKeyState(VK_CAPITAL) & 1);
        if ((caps_passthrough && !editor_->composing()) || !editor_->accepts(key)) {
            editor_->reset(key);
            return S_OK;
        }
        return run_editor_session(context, key, test, caps_passthrough, eaten);
    }

    HRESULT run_editor_session(ITfContext* context, WPARAM key, bool test, bool caps_passthrough, WINBOOL* eaten) {
        bool handled = false;
        HRESULT result = edit(context, test ? TF_ES_READ : TF_ES_READWRITE, [&](TfEditCookie cookie) -> HRESULT {
            std::optional<Selection> moved;
            if (!check_selection(cookie, test ? nullptr : &editor_->caret, test ? nullptr : &editor_->screen,
                                 test ? nullptr : &editor_->caret_clipped, &moved)) {
                editor_->reset();
                if (!moved) return S_FALSE;
                selection_ = *moved;
                if (caps_passthrough || !editor_->accepts(key)) return S_FALSE;
            }
            if (test) return S_OK;
            // Retry the pending word before starting another composition in this field.
            if (key >= 'A' && key <= 'Z' && !editor_->commit().empty()) {
                handled = true;
                HRESULT retry = insert_text(context, cookie, jizhu::wide(editor_->commit()));
                if (retry != S_OK) return retry;
                editor_->inserted();
                if (!check_selection(cookie, &editor_->caret, &editor_->screen, &editor_->caret_clipped)) return S_FALSE;
            }
            handled = editor_->press(key);
            if (!handled || editor_->commit().empty()) return handled ? S_OK : S_FALSE;
            return insert_text(context, cookie, jizhu::wide(editor_->commit()));
        });
        if (!handled && result == TF_E_SYNCHRONOUS) return S_OK;
        bool success = result == S_OK;
        if (test) {
            if (!success) editor_->reset();
            *eaten = success;
        } else if (handled) {
            // Keep a failed commit visible so Space can retry it in the same editor.
            if (success && !editor_->commit().empty()) editor_->inserted();
            *eaten = TRUE;
            editor_->display();
        } else if (FAILED(result)) editor_->reset();
        return S_OK;
    }

    void popup_action(ITfContext* context, WPARAM key) {
        if (!editor_) return;
        clear_shift_tap();
        const auto action_key = static_cast<std::uint32_t>(key);
        if (!jizhu::isPopupActionKey(action_key)) return;
        change_context(context);
        if (!context) return;
        const bool dictation_active = dictation_ && dictation_->active();
        const auto route = jizhu::routePopupAction({
            action_key,
            editor_ != nullptr,
            context != nullptr,
            editor_->composing(),
            editor_->accepts(key),
            dictation_active,
            dictation_active && dictation_->accepts(key),
        });
        if (route == jizhu::PopupActionRoute::dictation) {
            BOOL eaten = FALSE;
            voice_key(context, key, 0, false, &eaten);
            return;
        }
        if (route != jizhu::PopupActionRoute::editor) return;
        BOOL eaten = FALSE;
        run_editor_session(context, key, false, false, &eaten);
    }

    std::atomic<ULONG> references_{1};
    ITfKeystrokeMgr* keystrokes_ = nullptr;
    HWND field_ = nullptr;
    bool shift_tap_ = false;
    bool shift_composing_ = false;
    ULONGLONG shift_started_ = 0;
    HHOOK shift_mouse_hook_ = nullptr;
    Selection shift_selection_;
    Selection selection_;
    bool selection_fresh_ = false;
    ITfContext* context_ = nullptr;
    TfClientId client_id_{};
    std::unique_ptr<jizhu::Editor> editor_;
    std::unique_ptr<jizhu::Dictation> dictation_;
};

class ClassFactory final : public IClassFactory {
public:
    ClassFactory() { g_server_locks.fetch_add(1); }
    ~ClassFactory() { g_server_locks.fetch_sub(1); }

    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void **object) override {
        if (!object) return E_POINTER;
        *object = nullptr;
        if (riid == IID_IUnknown || riid == IID_IClassFactory) {
            *object = static_cast<IClassFactory *>(this);
            AddRef();
            return S_OK;
        }
        return E_NOINTERFACE;
    }

    ULONG STDMETHODCALLTYPE AddRef() override { return ++references_; }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG value = --references_;
        if (value == 0) delete this;
        return value;
    }

    HRESULT STDMETHODCALLTYPE CreateInstance(IUnknown *outer, REFIID riid, void **object) override {
        if (outer) return CLASS_E_NOAGGREGATION;
        auto *processor = new JizhuInputProcessor();
        HRESULT result = processor->QueryInterface(riid, object);
        processor->Release();
        return result;
    }

    HRESULT STDMETHODCALLTYPE LockServer(BOOL lock) override {
        if (lock) g_server_locks.fetch_add(1);
        else g_server_locks.fetch_sub(1);
        return S_OK;
    }

private:
    std::atomic<ULONG> references_{1};
};

HRESULT write_registry(bool remove) {
    const auto key = L"Software\\Classes\\CLSID\\" + guid_string(CLSID_JIZHU_TSF);
    if (remove) {
        LONG result = RegDeleteTreeW(HKEY_CURRENT_USER, key.c_str());
        return result == ERROR_FILE_NOT_FOUND ? S_OK : HRESULT_FROM_WIN32(result);
    }
    auto path = jizhu::module_path();
    if (path.empty()) return E_FAIL;
    auto write = [](const std::wstring& key, LPCWSTR name, const std::wstring& value) {
        return HRESULT_FROM_WIN32(RegSetKeyValueW(HKEY_CURRENT_USER, key.c_str(), name, REG_SZ,
                                  value.c_str(), (value.size() + 1) * sizeof(wchar_t)));
    };
    HRESULT result = write(key, nullptr, L"机杼输入 TSF");
    if (SUCCEEDED(result)) result = write(key + L"\\InprocServer32", nullptr, path.wstring());
    if (SUCCEEDED(result)) result = write(key + L"\\InprocServer32", L"ThreadingModel", L"Apartment");
    return result;
}

HRESULT register_profile(bool remove) {
    ITfInputProcessorProfiles* profiles = nullptr;
    ITfCategoryMgr* categories = nullptr;
    HRESULT result = CoCreateInstance(CLSID_TF_InputProcessorProfiles, nullptr, CLSCTX_INPROC_SERVER,
                                      IID_ITfInputProcessorProfiles, reinterpret_cast<void**>(&profiles));
    if (FAILED(result)) return result;
    result = CoCreateInstance(CLSID_TF_CategoryMgr, nullptr, CLSCTX_INPROC_SERVER,
                              IID_ITfCategoryMgr, reinterpret_cast<void**>(&categories));
    if (SUCCEEDED(result)) {
        if (remove) {
            HRESULT category = categories->UnregisterCategory(CLSID_JIZHU_TSF, GUID_TFCAT_TIP_KEYBOARD, CLSID_JIZHU_TSF);
            result = profiles->Unregister(CLSID_JIZHU_TSF);
            if (SUCCEEDED(result)) result = category;
        } else {
            result = profiles->Register(CLSID_JIZHU_TSF);
            if (SUCCEEDED(result)) {
                constexpr wchar_t name[] = L"机杼输入";
                result = profiles->AddLanguageProfile(CLSID_JIZHU_TSF, 0x0804, GUID_JIZHU_PROFILE,
                                                      name, std::size(name) - 1, nullptr, 0, 0);
                if (SUCCEEDED(result)) {
                    result = categories->RegisterCategory(CLSID_JIZHU_TSF, GUID_TFCAT_TIP_KEYBOARD, CLSID_JIZHU_TSF);
                }
                if (FAILED(result)) profiles->Unregister(CLSID_JIZHU_TSF);
            }
        }
        categories->Release();
    }
    profiles->Release();
    return result;
}
}

extern "C" HRESULT __declspec(dllexport) DllCanUnloadNow() {
    return g_object_count.load() == 0 && g_server_locks.load() == 0 ? S_OK : S_FALSE;
}

extern "C" HRESULT __declspec(dllexport) DllGetClassObject(REFCLSID clsid, REFIID riid, void **object) {
    if (!object) return E_POINTER;
    *object = nullptr;
    if (clsid != CLSID_JIZHU_TSF) return CLASS_E_CLASSNOTAVAILABLE;
    auto *factory = new ClassFactory();
    HRESULT result = factory->QueryInterface(riid, object);
    factory->Release();
    return result;
}

extern "C" HRESULT __declspec(dllexport) DllRegisterServer() {
    HRESULT result = write_registry(false);
    if (SUCCEEDED(result)) result = register_profile(false);
    if (FAILED(result)) write_registry(true);
    return result;
}

extern "C" HRESULT __declspec(dllexport) DllUnregisterServer() {
    HRESULT result = register_profile(true);
    HRESULT registry_result = write_registry(true);
    return FAILED(result) ? result : registry_result;
}
