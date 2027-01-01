#include "jizhu_tsf.h"
#include "text_store.h"
#include <cassert>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <string>

namespace fs = std::filesystem;

// Supply foreground routing locally without registering or changing the user's IME.
struct Host final : ITfThreadMgr, ITfKeystrokeMgr {
    ITfKeyEventSink* sink = nullptr;
    EditorContext* current = nullptr;
    bool preserved = false;
    ULONG references = 1;
    HRESULT QueryInterface(REFIID id, void** out) override {
        if (id == IID_ITfKeystrokeMgr) *out = static_cast<ITfKeystrokeMgr*>(this);
        else if (id == IID_ITfThreadMgr || id == IID_IUnknown) *out = static_cast<ITfThreadMgr*>(this);
        else return E_NOINTERFACE;
        AddRef();
        return S_OK;
    }
    ULONG AddRef() override { return ++references; }
    ULONG Release() override { return --references; }
    HRESULT AdviseKeyEventSink(TfClientId id, ITfKeyEventSink* target, BOOL foreground) override {
        assert(id == 42 && foreground && !sink);
        sink = target;
        sink->AddRef();
        return S_OK;
    }
    HRESULT UnadviseKeyEventSink(TfClientId id) override {
        assert(id == 42 && sink);
        sink->Release();
        sink = nullptr;
        return S_OK;
    }
    HRESULT Activate(TfClientId*) override { return E_NOTIMPL; }
    HRESULT Deactivate() override { return E_NOTIMPL; }
    HRESULT CreateDocumentMgr(ITfDocumentMgr**) override { return E_NOTIMPL; }
    HRESULT EnumDocumentMgrs(IEnumTfDocumentMgrs**) override { return E_NOTIMPL; }
    HRESULT GetFocus(ITfDocumentMgr** out) override {
        *out = current ? current->document : nullptr;
        if (*out) (*out)->AddRef();
        return *out ? S_OK : S_FALSE;
    }
    HRESULT SetFocus(ITfDocumentMgr*) override { return E_NOTIMPL; }
    HRESULT AssociateFocus(HWND, ITfDocumentMgr*, ITfDocumentMgr**) override { return E_NOTIMPL; }
    HRESULT IsThreadFocus(BOOL* focused) override { *focused = current != nullptr; return S_OK; }
    HRESULT GetFunctionProvider(REFCLSID, ITfFunctionProvider**) override { return E_NOTIMPL; }
    HRESULT EnumFunctionProviders(IEnumTfFunctionProviders**) override { return E_NOTIMPL; }
    HRESULT GetGlobalCompartment(ITfCompartmentMgr**) override { return E_NOTIMPL; }
    HRESULT GetForeground(CLSID*) override { return E_NOTIMPL; }
    HRESULT TestKeyDown(WPARAM, LPARAM, BOOL*) override { return E_NOTIMPL; }
    HRESULT TestKeyUp(WPARAM, LPARAM, BOOL*) override { return E_NOTIMPL; }
    HRESULT KeyDown(WPARAM, LPARAM, BOOL*) override { return E_NOTIMPL; }
    HRESULT KeyUp(WPARAM, LPARAM, BOOL*) override { return E_NOTIMPL; }
    HRESULT GetPreservedKey(ITfContext*, const TF_PRESERVEDKEY*, GUID*) override { return E_NOTIMPL; }
    HRESULT IsPreservedKey(REFGUID, const TF_PRESERVEDKEY*, BOOL*) override { return E_NOTIMPL; }
    HRESULT PreserveKey(TfClientId client, REFGUID id, const TF_PRESERVEDKEY* key, const WCHAR*, ULONG) override {
        assert(!preserved && client == 42 && id == GUID_JIZHU_DICTATION);
        assert(key->uVKey == 'J' && key->uModifiers == (TF_MOD_CONTROL | TF_MOD_ALT));
        preserved = true;
        return S_OK;
    }
    HRESULT UnpreserveKey(REFGUID id, const TF_PRESERVEDKEY*) override {
        assert(preserved && id == GUID_JIZHU_DICTATION);
        preserved = false;
        return S_OK;
    }
    HRESULT SetPreservedKeyDescription(REFGUID, const WCHAR*, ULONG) override { return E_NOTIMPL; }
    HRESULT GetPreservedKeyDescription(REFGUID, BSTR*) override { return E_NOTIMPL; }
    HRESULT SimulatePreservedKey(ITfContext*, REFGUID, BOOL*) override { return E_NOTIMPL; }
};

HWND popupWindow() {
    HWND found = nullptr;
    EnumThreadWindows(GetCurrentThreadId(), [](HWND window, LPARAM data) -> BOOL {
        if (!IsWindowVisible(window) || !(GetWindowLongW(window, GWL_EXSTYLE) & WS_EX_NOACTIVATE)) return TRUE;
        *reinterpret_cast<HWND*>(data) = window;
        return FALSE;
    }, reinterpret_cast<LPARAM>(&found));
    return found;
}

std::wstring popup() {
    wchar_t buffer[512]{};
    if (auto window = popupWindow()) GetWindowTextW(window, buffer, std::size(buffer));
    return buffer;
}

template <typename Check>
void waitFor(Check check) {
    const auto deadline = GetTickCount64() + 25000;
    while (!check()) {
        if (GetTickCount64() >= deadline) {
            std::wcerr << L"Timed out, popup: " << popup() << L'\n';
            std::abort();
        }
        MsgWaitForMultipleObjects(0, nullptr, FALSE, 30, QS_ALLINPUT);
        MSG msg;
        while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) DispatchMessageW(&msg);
    }
}

int wmain(int argc, wchar_t** argv) {
    assert((argc == 2 || argc == 3) && fs::is_regular_file(argv[1]));
    assert(SetEnvironmentVariableW(L"JIZHU_VOICE_WAV", fs::absolute(argv[1]).c_str()));
    if (argc == 3) {
        assert(std::wstring(argv[2]).starts_with(L"http://127.0.0.1:"));
        assert(SetEnvironmentVariableW(L"JIZHU_VOICE_SERVER", argv[2]));
    } else {
        SetEnvironmentVariableW(L"JIZHU_VOICE_SERVER", nullptr);
        SetEnvironmentVariableW(L"JIZHU_API_TOKEN", nullptr);
    }
    SetEnvironmentVariableW(L"JIZHU_VOICE_MODEL", nullptr);
    for (auto name : {L"JIZHU_INPUT_SYNC", L"JIZHU_ENGLISH_SYNC", L"JIZHU_DREAM", L"JIZHU_INPUT_SERVER"})
        SetEnvironmentVariableW(name, nullptr);
    assert(SUCCEEDED(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED)));
    const auto sandbox = fs::current_path() / ("test-profile-" + std::to_string(GetCurrentProcessId()));
    assert(fs::create_directory(sandbox));
    assert(SetEnvironmentVariableW(L"LOCALAPPDATA", sandbox.c_str()));
    auto library = LoadLibraryW((fs::current_path() / "jizhu-tsf.dll").c_str());
    assert(library);
    auto factory = reinterpret_cast<HRESULT (*)(REFCLSID, REFIID, void**)>(
        reinterpret_cast<void*>(GetProcAddress(library, "DllGetClassObject")));
    auto unload = reinterpret_cast<HRESULT (*)()>(
        reinterpret_cast<void*>(GetProcAddress(library, "DllCanUnloadNow")));
    assert(factory && unload && GetProcAddress(library, "DllRegisterServer") && GetProcAddress(library, "DllUnregisterServer"));
    IClassFactory* creator = nullptr;
    assert(factory(CLSID_JIZHU_TSF, IID_IClassFactory, reinterpret_cast<void**>(&creator)) == S_OK);
    ITfTextInputProcessor* ime = nullptr;
    assert(creator->CreateInstance(nullptr, IID_ITfTextInputProcessor, reinterpret_cast<void**>(&ime)) == S_OK);
    creator->Release();
    Host manager;
    assert(ime->Activate(&manager, 42) == S_OK);
    auto keys = manager.sink;
    assert(keys);
    ITfThreadMgrEx* native = nullptr;
    assert(CoCreateInstance(CLSID_TF_ThreadMgr, nullptr, CLSCTX_INPROC_SERVER, IID_ITfThreadMgrEx,
                            reinterpret_cast<void**>(&native)) == S_OK);
    TfClientId owner = 0;
    assert(native->ActivateEx(&owner, TF_TMAE_NOACTIVATETIP | TF_TMAE_NOACTIVATEKEYBOARDLAYOUT) == S_OK);
    EditorContext first(native, owner), second(native, owner);
    auto press = [&](WPARAM key, bool expect = true) {
        BOOL eaten = FALSE;
        assert(keys->OnTestKeyDown(first.context, key, 0, &eaten) == S_OK);
        if (bool(eaten) != expect) std::cerr << "Unexpected key " << key << " eaten=" << eaten << '\n';
        assert(bool(eaten) == expect);
        if (expect) {
            assert(keys->OnKeyDown(first.context, key, 0, &eaten) == S_OK && eaten);
        }
    };
    auto type = [&](const std::string& pinyin) { for (char key : pinyin) press(key); };
    press(VK_SPACE, false);
    press(VK_BACK, false);
    press(VK_F1, false);
    first.deny_lock = true;
    press('X', false);
    first.deny_lock = false;
    const auto field = GetFocus();
    manager.current = &first;
    RECT area{};
    assert(SystemParametersInfo(SPI_GETWORKAREA, 0, &area, 0));
    first.caret = {area.right - 20, area.bottom - 32, area.right - 19, area.bottom - 12};
    type("TUCNEG");
    assert(popup().find(L"2 纠错 tuceng") != std::wstring::npos && popup().find(L"2 图层") != std::wstring::npos);
    press(VK_ESCAPE);
    type("NIIHAO");
    auto panel = popupWindow();
    RECT rect{};
    assert(panel && GetWindowRect(panel, &rect));
    assert(GetWindowLong(panel, GWL_EXSTYLE) & WS_EX_TOPMOST);
    assert(GetWindow(panel, GW_OWNER) == nullptr);
    assert(rect.right <= area.right && rect.left >= area.left && rect.bottom <= first.caret.bottom);
    assert(popup().find(L"1 纠错 nihao") != std::wstring::npos && popup().find(L"1 你好") != std::wstring::npos);
    press(VK_ESCAPE);
    first.clipped = true;
    // Without GetScreenExt the clipped caret is constrained to the host monitor.
    // The isolated host can run while another display owns the foreground window.
    MONITORINFO hostMonitor{};
    hostMonitor.cbSize = sizeof(hostMonitor);
    auto hostWindow = field ? field : GetForegroundWindow();
    assert(GetMonitorInfoW(MonitorFromWindow(hostWindow, MONITOR_DEFAULTTOPRIMARY), &hostMonitor));
    const RECT hostArea = hostMonitor.rcWork;
    first.caret = {hostArea.left - 40, hostArea.top + 80, hostArea.left - 39, hostArea.top + 100};
    type("NIHAO");
    assert(GetWindowRect(panel, &rect) && rect.left == hostArea.left &&
           rect.top >= hostArea.top && rect.bottom <= hostArea.bottom);
    press(VK_ESCAPE);
    first.screen = {area.left + 120, area.top + 140, area.left + 420, area.top + 180};
    first.caret = {area.left - 200, area.top + 150, area.left - 199, area.top + 170};
    type("NIHAO");
    assert(GetWindowRect(panel, &rect) && rect.left >= area.left && rect.left <= first.screen.left &&
           rect.top >= first.screen.top && rect.bottom <= area.bottom);
    press(VK_ESCAPE);
    first.clipped = false;
    first.caret = {};
    type("NIHAO");
    assert(GetWindowRect(panel, &rect) && rect.left >= area.left && rect.left <= first.screen.left &&
           rect.top >= first.screen.top && rect.bottom <= area.bottom);
    press(VK_ESCAPE);
    first.screen = {};
    first.caret = {area.left + 60, area.top + 60, area.left + 61, area.top + 80};
    type("NIHAOSHIIJIE");
    assert(GetWindowRect(panel, &rect) && rect.top >= first.caret.top && rect.left < first.caret.left);
    assert(popup().find(L"1 你好世界") != std::wstring::npos);
    OffsetRect(&first.caret, 40, 30);
    RECT moved{};
    waitFor([&] { return GetWindowRect(panel, &moved) && moved.top == rect.top + 30; });
    assert(moved.left == rect.left + 40 && GetFocus() == field);
    first.scope = IS_PASSWORD;
    waitFor([] { return popup().empty(); });
    first.scope = IS_DEFAULT;
    type("ZHONGGUOO");
    assert(popup().find(L"1 中国    2 中国哦") != std::wstring::npos);
    press(VK_BACK);
    assert(popup().find(L"1 中国 ") != std::wstring::npos && popup().find(L"纠错") == std::wstring::npos);
    press(VK_ESCAPE);
    type("JINTTIAN");
    assert(popup().find(L"1 今天 ") != std::wstring::npos);
    manager.current = &second;
    waitFor([] { return popup().empty(); });
    manager.current = &first;
    first.caret = {};
    type("WDWDAD");
    const auto window = popupWindow();
    assert(window && GetFocus() == field);
    const auto firstPage = popup();
    assert(firstPage.find(L"w d w da d") != std::wstring::npos);
    assert(firstPage.find(L"1 我的伟大的") != std::wstring::npos && firstPage.find(L"9 ") != std::wstring::npos);
    assert(firstPage.find(L"‹") == std::wstring::npos && firstPage.ends_with(L"›"));
    press(VK_NEXT);
    assert(popup().find(L"‹") != std::wstring::npos && GetFocus() == field);
    press(VK_PRIOR);
    assert(popup() == firstPage);
    press(VK_ESCAPE);
    assert(!IsWindowVisible(window) && GetWindowTextLengthW(window) == 0);
    type("NIHAOSHIJIE");
    press('2');
    assert(first.contents().empty());
    press(VK_LEFT);
    press(VK_LEFT);
    assert(popup().find(L"1 世界 ") != std::wstring::npos);
    press(VK_BACK);
    assert(popup().find(L"你好shiie") != std::wstring::npos);
    press('J');
    assert(popup().find(L"1 世界 ") != std::wstring::npos);
    press(VK_NEXT);
    press(VK_DOWN);
    auto segmentPage = popup();
    assert(segmentPage.find(L"‹") != std::wstring::npos && segmentPage.find(L"选中 2") != std::wstring::npos);
    press(VK_END);
    assert(popup() == segmentPage);
    press(VK_PRIOR);
    press(VK_SPACE);
    assert(first.contents() == L"你好世界");
    type("JI");
    BOOL eaten = FALSE;
    assert(keys->OnTestKeyDown(second.context, VK_SPACE, 0, &eaten) == S_OK && !eaten);
    press(VK_SPACE, false);
    type("JIZHI");
    press(VK_BACK);
    press('U');
    press(VK_NEXT);
    press(VK_PRIOR);
    first.reject = true;
    press('1');
    assert(first.contents() == L"你好世界" && popup().find(L"空格重试") != std::wstring::npos);
    first.reject = false;
    press(VK_SPACE);
    assert(first.contents() == L"你好世界机杼");
    type("JINTIANXIAWUKAIHUI");
    press(VK_SPACE);
    assert(first.contents() == L"你好世界机杼今天下午开会");
    type("ABC");
    press(VK_RETURN);
    assert(first.contents().ends_with(L"abc"));
    type("OSMAT");
    press(VK_ESCAPE);
    press(VK_SPACE, false);
    const auto ledger = sandbox / "Jizhu/Input/voice-events.ndjson";
    const auto baseline = first.contents();
    manager.current = &first;
    assert(manager.preserved);
    auto shortcut = [&](bool expected = true) {
        BOOL handled = FALSE;
        assert(keys->OnPreservedKey(first.context, GUID_JIZHU_DICTATION, &handled) == S_OK && bool(handled) == expected);
    };
    assert(keys->OnPreservedKey(first.context, GUID_JIZHU_PROFILE, &eaten) == S_OK && !eaten);
    first.deny_lock = true;
    shortcut(false);
    first.deny_lock = false;
    for (auto scope : {IS_PASSWORD, IS_PRIVATE, IS_NUMERIC_PASSWORD, IS_NUMERIC_PIN, IS_ALPHANUMERIC_PIN,
                       IS_ALPHANUMERIC_PIN_SET, IS_LOGINNAME, IS_EMAIL_USERNAME, IS_EMAIL_SMTPEMAILADDRESS,
                       IS_EMAILNAME_OR_ADDRESS, IS_URL, IS_PHRASELIST, static_cast<InputScope>(99)}) {
        first.scope = scope;
        shortcut(false);
        press('A', false);
    }
    first.scope = IS_DEFAULT;
    using ScopeResult = EditorContext::ScopeResult;
    for (auto result : {ScopeResult::missing, ScopeResult::emptyValue, ScopeResult::wrongType,
                        ScopeResult::failed, ScopeResult::emptyList, ScopeResult::mixed}) {
        first.scopeResult = result;
        shortcut(false);
        press('A', false);
    }
    first.scopeResult = ScopeResult::normal;
    first.scope = IS_TEXT;
    type("JI");
    first.deny_lock = true;
    shortcut(false);
    first.deny_lock = false;
    assert(!popup().empty());
    shortcut(false);
    assert(!popup().empty());
    first.scopeResult = ScopeResult::missing;
    shortcut(false);
    assert(popup().empty());
    first.scopeResult = ScopeResult::normal;
    type("JI");
    assert(keys->OnTestKeyDown(first.context, VK_SPACE, 0, &eaten) == S_OK && eaten);
    first.scopeResult = ScopeResult::missing;
    assert(keys->OnKeyDown(first.context, VK_SPACE, 0, &eaten) == S_OK && !eaten);
    first.scopeResult = ScopeResult::normal;
    press(VK_SPACE, false);
    assert(popup().empty());
    shortcut();
    first.scopeResult = ScopeResult::emptyList;
    press(VK_RETURN, false);
    first.scopeResult = ScopeResult::normal;
    assert(popup().empty() && first.contents() == baseline && !fs::exists(ledger));
    first.scope = IS_DEFAULT;
    shortcut();
    for (WPARAM key : {VK_F5, VK_CAPITAL, VK_NUMLOCK, VK_SCROLL, VK_VOLUME_MUTE, VK_MEDIA_PLAY_PAUSE,
                       VK_BROWSER_BACK, VK_LCONTROL, VK_RCONTROL, VK_LMENU, VK_RMENU}) {
        press(key, false);
        assert(popup().find(L"正在加载语音模型") != std::wstring::npos);
    }
    press(VK_RETURN);
    assert(popup().find(L"正在加载语音模型") != std::wstring::npos);
    waitFor([] { return popup().find(L"说完了") != std::wstring::npos; });
    first.deny_lock = true;
    assert(keys->OnTestKeyDown(first.context, VK_RETURN, 0, &eaten) == S_OK && eaten);
    assert(keys->OnKeyDown(first.context, VK_RETURN, 0, &eaten) == S_OK && eaten);
    assert(popup().find(L"说完了") != std::wstring::npos);
    first.deny_lock = false;
    press(VK_ESCAPE);
    assert(popup().empty());
    shortcut();
    press('A');
    assert(popup().find(L"正在") == std::wstring::npos && popup().find(L"a") != std::wstring::npos);
    press(VK_ESCAPE);
    assert(popup().empty());
    shortcut();
    press(VK_ESCAPE);
    assert(popup().empty());
    shortcut();
    manager.current = &second;
    waitFor([] { return popup().empty(); });
    manager.current = &first;
    assert(first.contents() == baseline && second.contents().empty() && !fs::exists(ledger));

    BYTE state[256]{};
    assert(GetKeyboardState(state));
    auto shift = [&](bool pressed) {
        state[VK_SHIFT] = pressed ? 128 : 0;
        assert(SetKeyboardState(state));
    };
    auto caps = [&](bool on) {
        state[VK_CAPITAL] = on ? 1 : 0;
        assert(SetKeyboardState(state));
    };
    auto ctrl = [&](bool pressed) {
        state[VK_CONTROL] = pressed ? 128 : 0;
        assert(SetKeyboardState(state));
    };
    auto alt = [&](bool pressed) {
        state[VK_MENU] = pressed ? 128 : 0;
        assert(SetKeyboardState(state));
    };
    auto releaseShift = [&](WPARAM key, bool expected) {
        shift(false);
        auto before = first.contents();
        assert(keys->OnTestKeyUp(first.context, key, 0, &eaten) == S_OK && bool(eaten) == expected);
        assert(first.contents() == before);
        if (expected) assert(keys->OnKeyUp(first.context, key, 0, &eaten) == S_OK && eaten);
    };
    shortcut();
    ctrl(true);
    press(VK_F5, false);
    ctrl(false);
    assert(popup().empty());
    shortcut();
    alt(true);
    press(VK_F4, false);
    alt(false);
    assert(popup().empty());

    // Disallowed input scope during active dictation cancels cleanly on focusTimer tick.
    shortcut();
    assert(popup().find(L"正在加载语音模型") != std::wstring::npos || popup().find(L"说完了") != std::wstring::npos);
    first.scope = IS_PASSWORD;
    waitFor([] { return popup().empty(); });
    first.scope = IS_DEFAULT;

    auto dictate = [&] {
        shortcut();
        waitFor([] {
            const auto label = popup();
            return label.find(L"说完了") != std::wstring::npos && label.find(L"正在听") == std::wstring::npos;
        });
        assert(first.contents() == baseline);
        press(VK_RETURN);
        waitFor([] { return popup().find(L"改稿") != std::wstring::npos; });
    };
    dictate();
    assert(keys->OnTestKeyDown(first.context, VK_RETURN, 0, &eaten) == S_OK && eaten);
    first.scopeResult = ScopeResult::wrongType;
    assert(keys->OnKeyDown(first.context, VK_RETURN, 0, &eaten) == S_OK && !eaten);
    assert(first.contents() == baseline && popup().empty() && !fs::exists(ledger));
    first.scopeResult = ScopeResult::normal;
    dictate();
    assert(keys->OnKeyDown(first.context, VK_RETURN, 1L << 30, &eaten) == S_OK && eaten);
    auto preview = popup();
    const auto original = preview.substr(2, preview.find(L"\r\n") - 2);
    assert(!original.empty() && original.find(L"│") == std::wstring::npos && !fs::exists(ledger));
    type("NI");
    press(VK_ESCAPE);
    assert(popup().find(L"改稿") != std::wstring::npos && popup().find(original) != std::wstring::npos);
    for (WPARAM key : {VK_UP, VK_DOWN, VK_TAB, VK_PRIOR, VK_NEXT}) press(key);
    assert(popup().find(L"改稿") != std::wstring::npos && popup().find(original) != std::wstring::npos &&
           first.contents() == baseline);
    for (WPARAM key : {VK_F5, VK_CAPITAL, VK_NUMLOCK, VK_SCROLL, VK_VOLUME_UP, VK_LCONTROL, VK_RMENU}) {
        press(key, false);
        assert(popup().find(L"改稿") != std::wstring::npos && popup().find(original) != std::wstring::npos);
    }
    press(VK_HOME);
    for (WPARAM key : {VK_OEM_3, VK_OEM_4, VK_OEM_5, VK_OEM_6}) press(key);
    shift(true);
    for (WPARAM key : {VK_OEM_3, VK_OEM_4, VK_OEM_5, VK_OEM_6}) press(key);
    shift(false);
    assert(popup().find(L"`【、】~{|}" + original) != std::wstring::npos && first.contents() == baseline);
    for (int i = 0; i < 8; ++i) press(VK_BACK);
    caps(true);
    press('A');
    shift(true);
    press('B');
    shift(false);
    assert(popup().find(L"Ab" + original) != std::wstring::npos && popup().find(L"改稿") != std::wstring::npos &&
           first.contents() == baseline);
    assert(keys->OnTestKeyDown(first.context, VK_RETURN, 0, &eaten) == S_OK && eaten);
    assert(keys->OnTestKeyDown(first.context, VK_ESCAPE, 0, &eaten) == S_OK && eaten);
    press(VK_LEFT);
    press(VK_DELETE);
    press(VK_BACK);
    assert(popup().find(L"Ab") == std::wstring::npos && popup().find(original) != std::wstring::npos);
    // Caps Lock in dictation editing emits halfwidth ASCII punctuation and keeps numpad shift-invariant.
    type("API");
    shift(true);
    press(VK_OEM_MINUS);
    shift(false);
    type("KEY HTTP");
    shift(true);
    press(VK_OEM_1);
    shift(false);
    press(VK_OEM_2);
    press(VK_OEM_2);
    type(" FOO");
    shift(true);
    press('9');
    shift(false);
    type("BAR");
    shift(true);
    press('0');
    shift(false);
    type(" FOO");
    press(VK_OEM_PERIOD);
    type("BAR");
    press(VK_OEM_COMMA);
    press(VK_OEM_1);
    shift(true);
    for (WPARAM key : {VK_OEM_COMMA, VK_OEM_PERIOD, VK_OEM_2, VK_OEM_7}) press(key);
    shift(false);
    press(VK_OEM_7);
    shift(true);
    for (WPARAM key : {VK_NUMPAD1, VK_SUBTRACT, VK_DIVIDE, VK_DECIMAL}) press(key);
    shift(false);
    assert(popup().find(L"API_KEY HTTP:// FOO(BAR) FOO.BAR,;<>?\"'1-/." + original) != std::wstring::npos &&
           first.contents() == baseline);
    for (int i = 0; i < 43; ++i) press(VK_BACK);
    // Turning Caps Lock off preserves digit-period detection and Chinese quote parity.
    press('3');
    caps(false);
    press(VK_OEM_PERIOD);
    press('1');
    press('4');
    assert(popup().find(L"3.14" + original) != std::wstring::npos && first.contents() == baseline);
    for (int i = 0; i < 4; ++i) press(VK_BACK);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    caps(true);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    press('A');
    shift(true);
    press(VK_OEM_7);
    shift(false);
    caps(false);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    assert(popup().find(L"“\"A\"”" + original) != std::wstring::npos && first.contents() == baseline);
    for (int i = 0; i < 5; ++i) press(VK_BACK);
    // Toggling Caps Lock on during active composition still routes punctuation through Editor::press.
    type("NI");
    caps(true);
    press(VK_OEM_COMMA);
    caps(false);
    assert(popup().find(L"你，" + original) != std::wstring::npos && first.contents() == baseline);
    for (int i = 0; i < 2; ++i) press(VK_BACK);
    shift(true);
    for (WPARAM key : {'2', '3', '5', '7', '8'}) press(key);
    shift(false);
    press(VK_OEM_MINUS);
    press(VK_OEM_2);
    press(VK_OEM_PLUS);
    for (WPARAM key : {VK_DECIMAL, VK_ADD, VK_SUBTRACT, VK_MULTIPLY, VK_DIVIDE}) press(key);
    assert(popup().find(L"@#%&*-/=.+-*/" + original) != std::wstring::npos && first.contents() == baseline);
    for (int i = 0; i < 13; ++i) press(VK_BACK);
    press('3');
    press(VK_OEM_PERIOD);
    press('1');
    press('4');
    assert(popup().find(L"3.14" + original) != std::wstring::npos && first.contents() == baseline);
    for (int i = 0; i < 4; ++i) press(VK_BACK);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    type("NI");
    press(VK_ESCAPE);
    assert(IsWindowVisible(window) && popup().find(L"“" + original) != std::wstring::npos);
    type("NI");
    shift(true);
    press(VK_SHIFT);
    releaseShift(VK_SHIFT, true);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    assert(popup().find(L"“ni”") != std::wstring::npos && first.contents() == baseline);
    for (int i = 0; i < 4; ++i) press(VK_BACK);
    press(VK_END);
    press(VK_SPACE);
    assert(popup().find(original + L" ") != std::wstring::npos);
    press(VK_BACK);
    press(VK_HOME);
    type("JIZHU");
    press(VK_SPACE);
    press(VK_OEM_COMMA);
    press(VK_END);
    press(VK_OEM_PERIOD);
    assert(popup().find(L"机杼，" + original + L"。") != std::wstring::npos);
    press(VK_BACK);
    const auto edited = L"机杼，" + original;
    assert(popup().find(edited) != std::wstring::npos && first.contents() == baseline);
    // Active dictation popup follows host caret moves, inline pinyin edits, and clipped scroll bounds on focusTimer ticks.
    first.caret = {area.left + 80, area.top + 80, area.left + 81, area.top + 100};
    RECT dictationRect{};
    waitFor([&] {
        return GetWindowRect(window, &dictationRect) && dictationRect.top >= first.caret.top &&
               dictationRect.left < first.caret.left;
    });
    assert(popup().find(edited) != std::wstring::npos && popup().find(L"改稿") != std::wstring::npos &&
           GetFocus() == field);
    OffsetRect(&first.caret, 40, 30);
    RECT dictationMoved{};
    waitFor([&] { return GetWindowRect(window, &dictationMoved) && dictationMoved.top == dictationRect.top + 30; });
    assert(dictationMoved.left == dictationRect.left + 40 && popup().find(edited) != std::wstring::npos &&
           popup().find(L"改稿") != std::wstring::npos && GetFocus() == field);
    type("NI");
    assert(popup().find(L"ni") != std::wstring::npos && popup().find(edited) != std::wstring::npos);
    OffsetRect(&first.caret, 20, 15);
    RECT inlineMoved{};
    waitFor([&] { return GetWindowRect(window, &inlineMoved) && inlineMoved.top == dictationMoved.top + 15; });
    assert(inlineMoved.left == dictationMoved.left + 20 && popup().find(L"ni") != std::wstring::npos &&
           popup().find(edited) != std::wstring::npos);
    press(VK_ESCAPE);
    assert(popup().find(L"ni") == std::wstring::npos && popup().find(edited) != std::wstring::npos &&
           popup().find(L"改稿") != std::wstring::npos);
    first.screen = {area.left + 120, area.top + 140, area.left + 420, area.top + 180};
    first.caret = {area.left - 200, area.top + 150, area.left - 199, area.top + 170};
    first.clipped = true;
    RECT dictationClamped{};
    waitFor([&] {
        return GetWindowRect(window, &dictationClamped) && dictationClamped.left >= area.left &&
               dictationClamped.left <= first.screen.left && dictationClamped.top >= first.screen.top &&
               dictationClamped.bottom <= area.bottom;
    });
    assert(popup().find(edited) != std::wstring::npos && popup().find(L"改稿") != std::wstring::npos);
    first.clipped = false;
    first.screen = {};
    first.caret = {};
    first.deny_lock = true;
    // Transient TF_E_SYNCHRONOUS during OnPreservedKey or non-commit editing keys keeps active dictation and draft intact.
    shortcut(false);
    assert(popup().find(edited) != std::wstring::npos && popup().find(L"改稿") != std::wstring::npos);
    for (WPARAM key : {WPARAM{VK_BACK}, WPARAM{VK_LEFT}, WPARAM{'A'}}) {
        assert(keys->OnTestKeyDown(first.context, key, 0, &eaten) == S_OK && eaten);
        assert(keys->OnKeyDown(first.context, key, 0, &eaten) == S_OK && eaten);
        assert(popup().find(edited) != std::wstring::npos && popup().find(L"改稿") != std::wstring::npos &&
               popup().find(L"重试") == std::wstring::npos);
    }
    // Transient TF_E_SYNCHRONOUS during OnTestKeyDown for commit Enter keeps eaten == TRUE without premature retry hint.
    assert(keys->OnTestKeyDown(first.context, VK_RETURN, 0, &eaten) == S_OK && eaten);
    assert(popup().find(edited) != std::wstring::npos && popup().find(L"重试") == std::wstring::npos);
    // Transient TF_E_SYNCHRONOUS during OnKeyDown for commit Enter preserves draft and shows retry hint.
    assert(keys->OnKeyDown(first.context, VK_RETURN, 0, &eaten) == S_OK && eaten);
    assert(first.contents() == baseline && !fs::exists(ledger) &&
           popup().find(edited) != std::wstring::npos && popup().find(L"重试") != std::wstring::npos);
    first.deny_lock = false;
    first.reject = true;
    press(VK_RETURN);
    assert(first.contents() == baseline && !fs::exists(ledger) && popup().find(L"重试") != std::wstring::npos);
    first.reject = false;
    press(VK_RETURN);
    assert(first.contents() == baseline + edited && second.contents().empty());
    type("NI");
    press(VK_ESCAPE);
    waitFor([&] { return fs::exists(ledger) && fs::file_size(ledger) > 0; });
    std::ifstream voices(ledger);
    std::string bundle;
    assert(std::getline(voices, bundle));
    assert(bundle.find("\"corrected_text\":\"机杼，") != std::string::npos);
    assert(bundle.find("\"app_id\":\"composer_test.exe\"") != std::string::npos);
    assert(bundle.find("session_completed") != std::string::npos && !std::getline(voices, bundle));
    voices.close();
    waitFor([&] {
        std::ifstream f(sandbox / "Jizhu/Input/input-events.ndjson");
        std::string line;
        int lines = 0;
        while (std::getline(f, line)) ++lines;
        return lines >= 3;
    });
    std::ifstream events(sandbox / "Jizhu/Input/input-events.ndjson");
    std::string row;
    int count = 0;
    while (std::getline(events, row)) {
        assert(row.find("\"candidate_accepted\"") != std::string::npos && row.find("\"model_id\":\"librime\"") != std::string::npos);
        if (count == 1) assert(row.find("\"candidate\":\"机杼\"") != std::string::npos);
        count++;
    }
    events.close();
    assert(count == 3);

    auto click = [&](int x, int y, bool dragOut = false, UINT down = WM_LBUTTONDOWN) {
        auto window = popupWindow();
        RECT bounds{};
        GetClientRect(window, &bounds);
        float scale = GetDpiForWindow(window) / 96.f;
        int left = (x < 0 ? bounds.right : 0) + int(x * scale);
        int top = (y < 0 ? bounds.bottom : 0) + int(y * scale);
        assert(SendMessage(window, WM_MOUSEACTIVATE, 0, 0) == MA_NOACTIVATE);
        LPARAM point = MAKELPARAM(left, top);
        auto before = popup();
        SendMessage(window, down, MK_LBUTTON, point);
        assert(popup() == before);
        SendMessage(window, WM_LBUTTONUP, 0, dragOut ? MAKELPARAM(-2, -2) : point);
        assert(GetFocus() == field && GetCapture() != window);
    };
    auto checkCursor = [&](int x, int y, LPCWSTR expected) {
        auto window = popupWindow();
        RECT bounds{};
        GetClientRect(window, &bounds);
        float scale = GetDpiForWindow(window) / 96.f;
        POINT point{(x < 0 ? bounds.right : 0) + int(x * scale), int(y * scale)};
        assert(ClientToScreen(window, &point));
        POINT saved{};
        bool restore = GetCursorPos(&saved) != FALSE;
        bool moved = SetCursorPos(point.x, point.y) != FALSE;
        POINT actual{};
        bool hasActual = GetCursorPos(&actual) != FALSE;
        if (moved && (!hasActual || actual.x != point.x || actual.y != point.y)) {
            SetCursorPos(point.x, point.y);
            hasActual = GetCursorPos(&actual) != FALSE;
        }
        assert(SendMessage(window, WM_SETCURSOR, reinterpret_cast<WPARAM>(window),
                           MAKELPARAM(HTCLIENT, WM_MOUSEMOVE)) == TRUE);
        HCURSOR current = GetCursor();
        HCURSOR wanted = LoadCursorW(nullptr, expected);
        if (moved && current != wanted) {
            std::cerr << "Cursor mismatch at (" << x << "," << y << ") screen=(" << point.x << "," << point.y
                      << ") actual="
                      << (hasActual ? "(" + std::to_string(actual.x) + "," + std::to_string(actual.y) + ")" : "none")
                      << " bounds=(" << bounds.right << "," << bounds.bottom << ") scale=" << scale
                      << " current=" << current << " expected=" << wanted << '\n';
        }
        if (moved) assert(current == wanted);
        if (restore) SetCursorPos(saved.x, saved.y);
    };
    assert(!(GetWindowLong(window, GWL_EXSTYLE) & WS_EX_TRANSPARENT));
    type("WDWDAD");
    checkCursor(-33, 30, IDC_HAND);
    checkCursor(-57, 30, IDC_ARROW);
    checkCursor(35, 65, IDC_HAND);
    checkCursor(2, 2, IDC_ARROW);
    click(-33, 30, true);
    assert(popup().find(L"‹") == std::wstring::npos);
    click(-33, 30);
    assert(popup().find(L"1 我对") != std::wstring::npos);
    click(-57, 30, false, WM_LBUTTONDBLCLK);
    assert(popup().find(L"‹") == std::wstring::npos && popup().find(L"1 我的伟大的") != std::wstring::npos);
    click(-33, 30, false, WM_LBUTTONDBLCLK);
    assert(popup().find(L"1 我对") != std::wstring::npos);
    click(35, 65, false, WM_LBUTTONDBLCLK);
    assert(popup().find(L"我对w") != std::wstring::npos);
    press(VK_BACK);
    assert(popup().find(L"1 我的伟大的") != std::wstring::npos);
    press(VK_NEXT);
    press('1');
    press(VK_SPACE);
    assert(first.contents().ends_with(L"我对伟大的"));
    type("ER");
    press(VK_NEXT);
    for (int i = 0; i < 20 && popup().ends_with(L"›"); ++i) press(VK_NEXT);
    assert(!popup().ends_with(L"›"));
    auto last = popup();
    press(VK_NEXT);
    assert(last == popup());
    auto pos = last.find(L"    1 ") + 6;
    auto expected = last.substr(pos, last.find(L"    ", pos) - pos);
    click(35, 65);
    assert(!expected.empty() && first.contents().ends_with(expected));
    type("ER");
    first.scope = IS_PASSWORD;
    click(35, 65);
    assert(popup().empty() && first.contents().ends_with(expected));
    first.scope = IS_TEXT;
    type("HELLO");
    press(VK_SPACE);
    type("WORLD");
    press('1');
    assert(first.contents().ends_with(L"hello world"));
    type("TEST");
    press(VK_OEM_PERIOD);
    assert(first.contents().ends_with(L"test."));
    type("YOU");
    press('2');
    assert(first.contents().ends_with(L"有"));
    type("NIHAOHELLO");
    press(VK_SPACE);
    type("HELLOZHONGGUO");
    press('1');
    assert(first.contents().ends_with(L"你好hellohello中国"));
    shift(true);
    press('H');
    shift(false);
    type("ELLO");
    press(VK_RETURN);
    assert(first.contents().ends_with(L"Hello"));
    type("HE");
    assert(popup().find(L"1 he ") != std::wstring::npos);
    press(VK_ESCAPE);
    type("JIZHI");
    assert(popup().find(L"1 机制") != std::wstring::npos);
    assert(popup().find(L"2 纠错 jizhu") != std::wstring::npos);
    press('2');
    assert(first.contents().ends_with(L"Hello机杼"));
    type("JIZHI");
    press(VK_ESCAPE);
    assert(first.contents().ends_with(L"Hello机杼"));
    type("JIZHUSHURUFA");
    press(VK_SPACE);
    type("JIZHUSH");
    auto completion = popup().find(L" 补全 jizhushurufa");
    assert(completion != std::wstring::npos);
    press(popup()[completion - 1]);
    assert(first.contents().ends_with(L"机杼输入法机杼输入法"));
    auto choose = [&](const std::wstring& word) {
        auto label = popup();
        auto pos = label.find(L" " + word + L"    ");
        assert(pos != std::wstring::npos && pos && label[pos - 1] >= '1' && label[pos - 1] <= '9');
        press(label[pos - 1]);
    };
    type("JIZHU");
    choose(L"记住");
    assert(first.contents().ends_with(L"记住"));
    type("JIZHU");
    choose(L"记住");
    assert(first.contents().ends_with(L"记住记住"));
    type("JIZHU");
    assert(popup().find(L"1 记住") != std::wstring::npos);
    press(VK_ESCAPE);
    ime->Deactivate();
    assert(ime->Activate(&manager, 42) == S_OK);
    keys = manager.sink;
    type("JIZU");
    assert(popup().find(L"纠错 jizhu") != std::wstring::npos);
    assert(popup().find(L"2 记住") != std::wstring::npos);
    press('2');
    assert(first.contents().ends_with(L"记住记住记住"));
    type("JIZHUU");
    assert(popup().find(L"1 记住") != std::wstring::npos);
    press(VK_SPACE);
    assert(first.contents().ends_with(L"记住记住记住记住"));
    type("TUUCENG");
    first.reject = true;
    press(VK_OEM_COMMA);
    assert(popup().find(L"图层，") != std::wstring::npos);
    first.reject = false;
    press(VK_SPACE);
    press(VK_OEM_PERIOD);
    assert(first.contents().ends_with(L"图层，。"));
    type("TUCENG");
    press(VK_DOWN);
    press(VK_LEFT);
    press(VK_RIGHT);
    press(VK_PRIOR);
    press(VK_F1, false);
    assert(popup().find(L"选中 2") != std::wstring::npos);
    shift(true);
    press(VK_SPACE);
    shift(false);
    assert(first.contents().ends_with(L"涂层"));
    type("NIHXAO");
    press(VK_LEFT);
    press(VK_LEFT);
    press(VK_BACK);
    assert(popup().find(L"1 你好 ") != std::wstring::npos);
    press(VK_END);
    press(VK_SPACE);
    type("NIHAOS");
    assert(popup().find(L"纠错 nihao") == std::wstring::npos);
    choose(L"你好");
    assert(popup().find(L"你好s") != std::wstring::npos);
    type("HIJIE");
    press(VK_SPACE);
    assert(first.contents().ends_with(L"你好世界"));
    type("XTUCENG");
    press(VK_HOME);
    press(VK_BACK);
    press(VK_DELETE);
    press(VK_END);
    press(VK_DELETE);
    press(VK_RETURN);
    assert(first.contents().ends_with(L"你好世界tuceng"));
    type("HAO");
    press(VK_HOME);
    press('N');
    press('I');
    press(VK_RIGHT);
    press(VK_SPACE);
    assert(first.contents().ends_with(L"你好"));
    type("ER");
    auto scroll = [&](int delta) { SendMessage(popupWindow(), WM_MOUSEWHEEL, MAKEWPARAM(0, delta), 0); };
    scroll(-WHEEL_DELTA / 8);
    assert(popup().find(L"‹") == std::wstring::npos);
    scroll(-7 * WHEEL_DELTA / 8);
    assert(popup().find(L"‹") != std::wstring::npos);
    press(VK_OEM_MINUS);
    assert(popup().find(L"‹") == std::wstring::npos);
    press(VK_OEM_PLUS);
    press(VK_UP);
    assert(popup().find(L"选中 9") != std::wstring::npos);
    press(VK_DOWN);
    auto secondPage = popup();
    auto start = secondPage.find(L"    1 ") + 6;
    auto tenth = secondPage.substr(start, secondPage.find(L"    ", start) - start);
    press(VK_NUMPAD1);
    assert(first.contents().ends_with(tenth) && popup().empty());
    type("TUCNEG");
    assert(popup().find(L"纠错 tuceng") != std::wstring::npos);
    press(VK_ESCAPE);
    type("HELLOO");
    press('2');
    assert(first.contents().ends_with(L"hello"));
    type("XI");
    press(VK_OEM_7);
    press(VK_OEM_7);
    type("AN");
    press(VK_SPACE);
    assert(first.contents().ends_with(L"西安"));
    type("NIHAO");
    shift(true);
    press(VK_OEM_2);
    shift(false);
    assert(first.contents().ends_with(L"你好？"));
    type("HELLO");
    press(VK_OEM_2);
    type("DON");
    press(VK_OEM_7);
    press('T');
    press(VK_SPACE);
    type("CODE");
    shift(true);
    press('2');
    press('A');
    press('I');
    shift(false);
    press('0');
    assert(first.contents().ends_with(L"hello/don't code@AI0"));
    type("THIS IS A TEST ");
    assert(first.contents().ends_with(L"this is a test "));
    type("HE");
    assert(popup().find(L"1 he ") != std::wstring::npos);
    press(VK_ESCAPE);
    type("HE");
    assert(popup().find(L"1 和 ") != std::wstring::npos);
    press(VK_ESCAPE);

    type("WOAI");
    shift(true);
    type("AI");
    shift(false);
    type("ZHUSHOU");
    assert(popup().find(L"woaiAIzhushou") != std::wstring::npos);
    press(VK_SPACE);
    type("NIHAOHELLOSHIJIE");
    press(VK_SPACE);
    assert(first.contents().ends_with(L"我爱AI助手你好hello世界"));
    type("NIHAO");
    shift(true);
    click(35, 65);
    shift(false);
    assert(first.contents().ends_with(L"你好"));
    type("ZHONGGUOREN");
    assert(popup().find(L"2 中国 ") != std::wstring::npos);
    press(VK_DOWN);
    first.reject = true;
    press(VK_OEM_PERIOD);
    scroll(-WHEEL_DELTA);
    assert(popup().find(L"中国人。") != std::wstring::npos);
    first.reject = false;
    type("NIHAO");
    press(VK_OEM_4);
    press(VK_OEM_6);
    assert(first.contents().ends_with(L"中国人。你好【】"));
    auto beforeMove = first.contents();
    type("SHIJIE");
    SendMessage(first.field, EM_SETSEL, 0, 0);
    click(35, 65);
    assert(popup().empty() && first.contents() == beforeMove);
    SendMessage(first.field, EM_SETSEL, beforeMove.size(), beforeMove.size());
    type("SHIJIE");
    SendMessage(first.field, EM_SETSEL, 0, 0);
    type("NIHAO");
    assert(popup().find(L"1 你好 ") != std::wstring::npos && first.contents() == beforeMove);
    press(VK_SPACE);
    assert(popup().empty() && first.contents() == L"你好" + beforeMove);
    SendMessage(first.field, EM_SETSEL, first.contents().size(), first.contents().size());
    type("SHIJIE");
    SendMessage(first.field, EM_SETSEL, 0, 0);
    press(VK_OEM_COMMA);
    assert(popup().empty() && first.contents() == L"，你好" + beforeMove);
    const auto afterMove = first.contents();
    for (WPARAM key : std::initializer_list<WPARAM>{VK_SPACE, VK_BACK, VK_RETURN, '1'}) {
        SendMessage(first.field, EM_SETSEL, afterMove.size(), afterMove.size());
        type("SHIJIE");
        SendMessage(first.field, EM_SETSEL, 0, 0);
        press(key, false);
        assert(popup().empty() && first.contents() == afterMove);
    }
    SendMessage(first.field, EM_SETSEL, afterMove.size(), afterMove.size());
    type("SHIJIE");
    first.reject = true;
    press(VK_SPACE);
    assert(popup().find(L"空格重试") != std::wstring::npos);
    first.reject = false;
    SendMessage(first.field, EM_SETSEL, 0, 0);
    type("NIHAO");
    assert(popup().find(L"1 你好 ") != std::wstring::npos && first.contents() == afterMove);
    press(VK_SPACE);
    assert(popup().empty() && first.contents() == L"你好" + afterMove);
    const auto afterPendingMove = first.contents();
    SendMessage(first.field, EM_SETSEL, afterPendingMove.size(), afterPendingMove.size());
    type("SHIJIE");
    first.reject = true;
    press(VK_SPACE);
    assert(popup().find(L"空格重试") != std::wstring::npos);
    first.reject = false;
    SendMessage(first.field, EM_SETSEL, 0, 0);
    press(VK_SPACE, false);
    assert(popup().empty() && first.contents() == afterPendingMove);
    SendMessage(first.field, EM_SETSEL, afterPendingMove.size(), afterPendingMove.size());
    waitFor([&] {
        std::ifstream f(sandbox / "Jizhu/Input/input-events.ndjson");
        std::string line;
        while (std::getline(f, line)) {
            if (line.find(R"("candidate":"中国人")") != std::string::npos) return true;
        }
        return false;
    });
    std::ifstream selections(sandbox / "Jizhu/Input/input-events.ndjson");
    int fixes = 0;
    int corrections = 0;
    int sentences = 0;
    while (std::getline(selections, row)) {
        if (row.find(R"("kind":"english")") != std::string::npos) {
            assert(row.find(R"("language":"en-US")") != std::string::npos);
            assert(row.find(R"("input":"helloo")") != std::string::npos);
            assert(row.find(R"("candidate":"hello")") != std::string::npos);
            assert(row.find(R"("spelling":"hello")") != std::string::npos);
            assert(row.find("sync_server") == std::string::npos);
            ++corrections;
        }
        if (row.find(R"("candidate":"中国人")") != std::string::npos) ++sentences;
        if (row.find(R"("input":"tuuceng")") == std::string::npos) continue;
        assert(row.find(R"("candidate":"图层")") != std::string::npos);
        assert(row.find(R"("spelling":"tuceng")") != std::string::npos);
        assert(row.find(R"("ranker_version":4)") != std::string::npos);
        ++fixes;
    }
    selections.close();
    assert(fixes == 1 && sentences == 1 && corrections == 1);

    type("HELLOWORLD ");
    shift(true);
    press('H');
    shift(false);
    type("ELLO");
    shift(true);
    press('C');
    shift(false);
    type("HINA ");
    assert(first.contents().ends_with(L"helloworld HelloChina "));
    type("XIAOHONGSHU ");
    assert(first.contents().ends_with(L"小红书"));
    type("SHIJIE");
    auto busy = [&] {
        auto before = popup();
        first.deny_lock = true;
        SendMessage(popupWindow(), WM_TIMER, 2, 0);
        press(VK_SPACE, false);
        first.deny_lock = false;
        assert(!before.empty() && popup() == before);
    };
    busy();
    first.reject = true;
    press(VK_SPACE);
    busy();
    press(VK_OEM_COMMA);
    assert(popup().find(L"世界，") != std::wstring::npos);
    first.reject = false;
    press(VK_OEM_COMMA);
    assert(first.contents().ends_with(L"小红书世界，"));
    waitFor([&] {
        std::ifstream f(sandbox / "Jizhu/Input/input-events.ndjson");
        std::string line;
        while (std::getline(f, line)) {
            if (line.find(R"("input":"shijie")") != std::string::npos) return true;
        }
        return false;
    });
    std::ifstream retries(sandbox / "Jizhu/Input/input-events.ndjson");
    int successes = 0;
    while (std::getline(retries, row)) {
        if (row.find(R"("input":"shijie")") == std::string::npos) continue;
        assert(row.find(R"("candidate":"世界")") != std::string::npos);
        ++successes;
    }
    retries.close();
    assert(successes == 1);
    type("NIHAI NIHAI NIHAI ");
    type("NIHAO");
    assert(popup().find(L"1 你好    2 你好世界") != std::wstring::npos);
    assert(popup().find(L"2 补全 nihaoshijie") != std::wstring::npos);
    press('2');
    assert(first.contents().ends_with(L"你好世界"));
    type("YOU");
    press('2');
    assert(first.contents().ends_with(L"你好世界有"));
    ime->Deactivate();
    assert(ime->Activate(&manager, 42) == S_OK);
    keys = manager.sink;
    type("YOU");
    assert(popup().find(L"1 有    2 you") != std::wstring::npos);
    press(VK_SPACE);
    type("THANK YOU ");
    assert(first.contents().ends_with(L"有有thank you "));
    type("HELLOAI ");
    assert(first.contents().ends_with(L"helloai "));
    type("NIHAO");
    first.reject = true;
    press(VK_SPACE);
    first.reject = false;
    first.scope = IS_PASSWORD;
    press(VK_OEM_COMMA, false);
    assert(popup().empty() && first.contents().ends_with(L"helloai "));
    first.scope = IS_TEXT;

    const auto typing = sandbox / "Jizhu/Input/input-events.ndjson";
    auto bytes = fs::file_size(typing);
    auto beforeShift = first.contents();
    first.scope = IS_PASSWORD;
    press(VK_SHIFT, false);
    releaseShift(VK_SHIFT, false);
    first.scope = IS_TEXT;
    press(VK_OEM_COMMA);
    type("WDESHIJIE");
    shift(true);
    press(VK_SHIFT);
    assert(first.contents() == beforeShift + L"，" && !popup().empty());
    assert(keys->OnTestKeyDown(first.context, VK_SHIFT, 1L << 30, &eaten) == S_OK && eaten);
    assert(keys->OnTestKeyUp(first.context, VK_SHIFT, 0, &eaten) == S_OK && eaten);
    assert(keys->OnKeyDown(first.context, VK_SHIFT, 1L << 30, &eaten) == S_OK && eaten);
    releaseShift(VK_SHIFT, false);
    assert(first.contents() == beforeShift + L"，" && !popup().empty());
    shift(true);
    press(VK_SHIFT);
    assert(first.contents() == beforeShift + L"，" && !popup().empty());
    releaseShift(VK_SHIFT, true);
    releaseShift(VK_SHIFT, false);
    press(VK_OEM_PERIOD);
    assert(first.contents() == beforeShift + L"，wdeshijie。" && popup().empty());

    type("OPEN");
    shift(true);
    press(VK_LSHIFT);
    type("AI");
    releaseShift(VK_LSHIFT, false);
    assert(!popup().empty());
    shift(true);
    press(VK_RSHIFT);
    first.reject = true;
    releaseShift(VK_RSHIFT, true);
    assert(popup().find(L"openAI") != std::wstring::npos);
    first.reject = false;
    press(VK_SPACE);
    assert(first.contents().ends_with(L"wdeshijie。openAI"));
    type("NIHAOSHIJIE");
    press('2');
    press(VK_SHIFT);
    releaseShift(VK_SHIFT, true);
    assert(first.contents().ends_with(L"openAInihaoshijie"));
    type("NIHAO");
    press(VK_SHIFT);
    first.scope = IS_PASSWORD;
    releaseShift(VK_SHIFT, false);
    assert(popup().empty());
    first.scope = IS_TEXT;
    type("NIHAO");
    press(VK_SHIFT);
    assert(keys->OnSetFocus(FALSE) == S_OK);
    releaseShift(VK_SHIFT, false);
    assert(popup().empty() && first.contents().ends_with(L"openAInihaoshijie"));
    type("WDESHIJIE");
    press(VK_SHIFT);
    assert(keys->OnTestKeyUp(first.context, VK_SHIFT, 0, &eaten) == S_OK && eaten);
    // A host can change the TSF document before notifying the sink of lost focus.
    manager.current = &second;
    assert(keys->OnKeyUp(first.context, VK_SHIFT, 0, &eaten) == S_OK && !eaten);
    manager.current = &first;
    assert(popup().empty() && first.contents().ends_with(L"openAInihaoshijie") && second.contents().empty());
    type("OPEN");
    shift(true);
    press(VK_LSHIFT);
    assert(keys->OnTestKeyDown(first.context, VK_LSHIFT, 1L << 30, &eaten) == S_OK && eaten);
    assert(keys->OnKeyDown(first.context, VK_LSHIFT, 1L << 30, &eaten) == S_OK && eaten);
    type("AI");
    releaseShift(VK_LSHIFT, false);
    assert(popup().find(L"openAI") != std::wstring::npos && first.contents().ends_with(L"openAInihaoshijie"));
    press(VK_ESCAPE);
    assert(popup().empty() && first.contents().ends_with(L"openAInihaoshijie"));
    assert(fs::file_size(typing) == bytes);

    press(VK_OEM_7);
    press(VK_OEM_7);
    press(VK_OEM_1);
    shift(true);
    const WPARAM shifted[] = {VK_OEM_1, '9', '0', VK_OEM_COMMA, VK_OEM_PERIOD, '6', VK_OEM_MINUS};
    for (WPARAM key : shifted) press(key);
    first.reject = true;
    press(VK_OEM_7);
    first.reject = false;
    press(VK_OEM_7);
    shift(false);
    type("NIHAO");
    shift(true);
    press(VK_SHIFT);
    press('1');
    releaseShift(VK_SHIFT, false);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    assert(first.contents().ends_with(L"‘’；：（）《》……——“你好！”"));
    shift(true);
    press(VK_OEM_7);
    shift(false);
    type("TEST");
    shift(true);
    press(VK_SHIFT);
    press(VK_OEM_7);
    releaseShift(VK_SHIFT, false);
    assert(first.contents().ends_with(L"“test”"));
    press('3', false);
    press(VK_OEM_PERIOD, false);
    press(VK_NUMPAD1, false);
    press(VK_DECIMAL, false);
    type("HELLO");
    press('1');
    press(VK_OEM_COMMA);
    assert(first.contents().ends_with(L"“test”hello，"));
    for (WPARAM key : {'2', '3', '5', '7', '8'}) {
        press('5', false);
        shift(true);
        press(key, false);
        shift(false);
        press(VK_OEM_PERIOD);
    }
    assert(first.contents().ends_with(L"hello，。。。。。"));
    shift(true);
    press(VK_OEM_7);
    shift(false);
    press(VK_OEM_MINUS, false);
    shift(true);
    press('5', false);
    shift(false);
    ctrl(true);
    press(VK_CONTROL, false);
    press('V', false);
    ctrl(false);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    assert(first.contents().ends_with(L"hello，。。。。。“”"));
    press(VK_OEM_7);
    press(VK_OEM_MINUS, false);
    shift(true);
    press('5', false);
    shift(false);
    ctrl(true);
    press(VK_CONTROL, false);
    press('V', false);
    ctrl(false);
    press(VK_OEM_7);
    assert(first.contents().ends_with(L"“”‘’"));
    shift(true);
    press(VK_OEM_7);
    shift(false);
    press(VK_BACK, false);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    press(VK_DELETE, false);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    press(VK_OEM_7);
    press(VK_BACK, false);
    press(VK_OEM_7);
    press(VK_DELETE, false);
    press(VK_OEM_7);
    assert(first.contents().ends_with(L"‘’“““‘‘‘"));
    shift(true);
    press(VK_OEM_7);
    shift(false);
    ctrl(true);
    press(VK_CONTROL, false);
    press('A', false);
    ctrl(false);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    press(VK_RETURN, false);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    press(VK_CAPITAL, false);
    caps(true);
    shift(true);
    press(VK_OEM_7, false);
    shift(false);
    press(VK_CAPITAL, false);
    caps(false);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    first.scope = IS_PASSWORD;
    press('5', false);
    first.scope = IS_TEXT;
    shift(true);
    press(VK_OEM_7);
    shift(false);
    manager.current = &second;
    ctrl(true);
    press(VK_CONTROL, false);
    press('V', false);
    ctrl(false);
    manager.current = &first;
    shift(true);
    press(VK_OEM_7);
    shift(false);
    press(VK_CAPITAL, false);
    caps(true);
    press('A', false);
    press(VK_CAPITAL, false);
    caps(false);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    assert(first.contents().ends_with(L"‘‘‘““““““”"));
    type("NIHAOSHIJIE");
    press('2');
    assert(popup().find(L"1 世界 ") != std::wstring::npos);
    for (int i = 0; i < 6; ++i) press(VK_LEFT);
    press(VK_BACK);
    assert(popup().find(L"1 你好世界 ") != std::wstring::npos);
    press(VK_RETURN);
    assert(first.contents().ends_with(L"nihaoshijie"));
    type("NI");
    press(VK_ESCAPE);
    const std::pair<const char*, std::wstring> colliding[] = {
        {"LIKE", L"like"}, {"PINYIN", L"pinyin"}, {"NAME", L"name"}
    };
    for (const auto& [keys, word] : colliding) {
        type(keys);
        auto label = popup();
        assert(label.find(L"1 " + word + L" ") == std::wstring::npos);
        assert(label.find(L"2 " + word) != std::wstring::npos);
        press(VK_ESCAPE);
    }
    const std::pair<const char*, std::wstring> restored[] = {
        {"API", L"api"}, {"DEMO", L"demo"}, {"OPEN", L"open"}, {"NICE", L"nice"},
        {"CHINA", L"china"}, {"TIME", L"time"}
    };
    for (const auto& [keys, word] : restored) {
        type(keys);
        assert(popup().find(L"1 " + word) != std::wstring::npos);
        press(VK_ESCAPE);
    }
    shift(true);
    press('L');
    shift(false);
    type("IKE");
    assert(popup().find(L"1 Like") != std::wstring::npos);
    press(VK_ESCAPE);
    shift(true);
    press('N');
    shift(false);
    type("AME");
    assert(popup().find(L"1 Name") != std::wstring::npos);
    press(VK_ESCAPE);
    type("THIS IS ");
    for (const auto& [keys, word] : colliding) {
        type(keys);
        assert(popup().find(L"1 " + word) != std::wstring::npos);
        press(VK_SPACE);
    }
    type("NI");
    press(VK_ESCAPE);
    const std::pair<const char*, std::wstring> explicitMixed[] = {
        {"CAN", L"Can"}, {"GO", L"Go"}, {"HI", L"Hi"}, {"CHINA", L"China"}, {"TIME", L"Time"}
    };
    for (const auto& [suffix, expected] : explicitMixed) {
        type("WO");
        shift(true);
        press(suffix[0]);
        shift(false);
        type(suffix + 1);
        assert(popup().find(L"1 我" + expected) != std::wstring::npos);
        press(VK_ESCAPE);
    }
    for (const char* phrase : {"DAYE", "ANDAN", "HEREN", "WOLIKE"}) {
        type(phrase);
        auto label = popup();
        auto firstPos = label.find(L"    1 ");
        assert(firstPos != std::wstring::npos);
        firstPos += 6;
        auto endPos = label.find(L"    ", firstPos);
        auto top = label.substr(firstPos, endPos == std::wstring::npos ? std::wstring::npos : endPos - firstPos);
        assert(!top.empty());
        for (wchar_t ch : top) assert(!((ch >= L'a' && ch <= L'z') || (ch >= L'A' && ch <= L'Z')));
        press(VK_ESCAPE);
    }
    const std::pair<const char*, std::wstring> doubledEnglish[] = {
        {"INSTALL", L"install"}, {"PROCESS", L"process"}, {"BETWEEN", L"between"},
        {"DIFFERENT", L"different"}, {"SETTING", L"setting"}
    };
    for (const auto& [keys, word] : doubledEnglish) {
        type(keys);
        assert(popup().find(L"1 " + word) != std::wstring::npos);
        press(VK_SPACE);
        assert(first.contents().ends_with(word + L" "));
    }
    type("NI");
    press(VK_ESCAPE);
    auto typeCase = [&](const std::string& text) {
        for (char ch : text) {
            if (ch >= 'A' && ch <= 'Z') {
                shift(true);
                press(ch);
                shift(false);
            } else if (ch >= 'a' && ch <= 'z') {
                press(ch - 'a' + 'A');
            } else {
                press(ch);
            }
        }
    };
    // Active English context skips mixed() and keeps unlisted English words literal with trailing space.
    type("HELLO ");
    for (const std::pair<const char*, std::wstring>& item : std::initializer_list<std::pair<const char*, std::wstring>>{
             {"research", L"research"}, {"worker", L"worker"}, {"codebase", L"codebase"},
             {"AIModel", L"AIModel"}, {"Database", L"Database"}}) {
        typeCase(item.first);
        assert(popup().find(L"1 " + item.second) != std::wstring::npos);
        press(VK_SPACE);
        assert(first.contents().ends_with(item.second + L" "));
    }
    // Consonant-only initials and pure pinyin still yield Chinese in English context.
    type("WD");
    {
        auto label = popup();
        auto firstPos = label.find(L"    1 ");
        assert(firstPos != std::wstring::npos);
        firstPos += 6;
        auto endPos = label.find(L"    ", firstPos);
        auto top = label.substr(firstPos, endPos == std::wstring::npos ? std::wstring::npos : endPos - firstPos);
        assert(!top.empty());
        for (wchar_t ch : top) assert(!((ch >= L'a' && ch <= L'z') || (ch >= L'A' && ch <= L'Z')));
    }
    press(VK_ESCAPE);
    type("HELLO ");
    type("NIHAO");
    assert(popup().find(L"1 你好") != std::wstring::npos);
    press(VK_ESCAPE);
    // Chinese context guards against short affixes, TitleCase prefixes, doubled -ing, and AI prefixes.
    type("RESEARCH");
    assert(popup().find(L"search") == std::wstring::npos);
    press(VK_ESCAPE);
    type("WORKER");
    assert(popup().find(L"work") == std::wstring::npos);
    press(VK_ESCAPE);
    for (const std::pair<const char*, std::wstring>& item : std::initializer_list<std::pair<const char*, std::wstring>>{
             {"chatting", L"chatting"}, {"letting", L"letting"},
             {"Chatting", L"Chatting"}, {"Letting", L"Letting"}, {"Database", L"Database"},
             {"Timeline", L"Timeline"}, {"AICode", L"AICode"}, {"AIModel", L"AIModel"},
             {"aicode", L"aicode"}, {"aimodel", L"aimodel"}}) {
        typeCase(item.first);
        assert(popup().find(L"1 " + item.second) != std::wstring::npos);
        press(VK_ESCAPE);
    }
    // Unlisted lowercase compounds that still hit mixed() expose literal raw_ as candidate 2.
    type("CODEBASE");
    assert(popup().find(L"2 codebase") != std::wstring::npos);
    press(VK_ESCAPE);
    // Intentional mixed inputs still produce hybrid candidate 1 and keep raw_ as candidate 2.
    struct MixedCase {
        const char* input;
        const wchar_t* hybrid;
        const wchar_t* raw;
    };
    const MixedCase mixedCases[] = {
        {"nihaohello", L"你好hello", L"nihaohello"},
        {"hellozhongguo", L"hello中国", L"hellozhongguo"},
        {"woaiAIzhushou", L"我爱AI助手", L"woaiAIzhushou"},
        {"woCan", L"我Can", L"woCan"},
        {"wodechat", L"我的chat", L"wodechat"},
        {"yongreact", L"用react", L"yongreact"},
        {"AIgongneng", L"AI功能", L"AIgongneng"}
    };
    for (const auto& item : mixedCases) {
        typeCase(item.input);
        auto label = popup();
        assert(label.find(std::wstring(L"1 ") + item.hybrid) != std::wstring::npos);
        assert(label.find(std::wstring(L"2 ") + item.raw) != std::wstring::npos);
        press(VK_ESCAPE);
    }
    // Real TSF protocol: when OnTestKeyDown returns eaten=FALSE, OnKeyDown is never called.
    // Shortcuts and Tab during composition must dismiss the popup on OnTestKeyDown;
    // Caps Lock passes keys through when idle or after a selection move resets composition.
    type("NIHAO");
    assert(!popup().empty());
    state[VK_CONTROL] = 128;
    assert(SetKeyboardState(state));
    press('C', false);
    state[VK_CONTROL] = 0;
    assert(SetKeyboardState(state));
    assert(popup().empty());
    type("NIHAO");
    assert(!popup().empty());
    press(VK_TAB, false);
    assert(popup().empty());
    const BYTE saved_capital = state[VK_CAPITAL];
    state[VK_CAPITAL] = 1;
    assert(SetKeyboardState(state));
    press('A', false);
    state[VK_CAPITAL] = saved_capital;
    assert(SetKeyboardState(state));
    assert(popup().empty());
    const auto movedEnd = first.contents().size();
    assert(movedEnd > 0);
    SendMessage(first.field, EM_SETSEL, movedEnd, movedEnd);
    type("NIHAO");
    assert(!popup().empty());
    press(VK_CAPITAL, false);
    state[VK_CAPITAL] = 1;
    assert(SetKeyboardState(state));
    SendMessage(first.field, EM_SETSEL, 0, 0);
    press('A', false);
    state[VK_CAPITAL] = saved_capital;
    assert(SetKeyboardState(state));
    assert(popup().empty());
    SendMessage(first.field, EM_SETSEL, movedEnd, movedEnd);
    // Idle Ctrl+A must reset open quote state on OnTestKeyDown without showing the popup.
    shift(true);
    press(VK_OEM_7);
    shift(false);
    state[VK_CONTROL] = 128;
    assert(SetKeyboardState(state));
    press('A', false);
    state[VK_CONTROL] = 0;
    assert(SetKeyboardState(state));
    shift(true);
    press(VK_OEM_7);
    shift(false);
    assert(first.contents().ends_with(L"““"));
    for (WPARAM nav : {VK_LEFT, VK_RIGHT, VK_UP, VK_DOWN}) press(nav, false);
    assert(popup().empty());
    // Non-typing system, volume, media, lock, browser, and launch keys pass through without resetting Editor.
    const WPARAM passthrough_keys[] = {
        VK_VOLUME_MUTE, VK_VOLUME_DOWN, VK_VOLUME_UP,
        VK_MEDIA_NEXT_TRACK, VK_MEDIA_PREV_TRACK, VK_MEDIA_STOP, VK_MEDIA_PLAY_PAUSE,
        VK_CAPITAL, VK_NUMLOCK, VK_SCROLL, VK_SNAPSHOT, VK_PAUSE, VK_PRINT, VK_SLEEP,
        VK_BROWSER_BACK, VK_BROWSER_HOME, VK_LAUNCH_MAIL, VK_LAUNCH_APP2
    };
    // The earlier selection promoted 涂层, so 图层 is now the second candidate.
    type("TUCENG");
    assert(popup().find(L"2 图层") != std::wstring::npos);
    press(VK_DOWN);
    for (WPARAM key : passthrough_keys) {
        press(key, false);
        if (key == VK_CAPITAL) {
            state[VK_CAPITAL] = 1;
            assert(SetKeyboardState(state));
        }
        assert(popup().find(L"选中 2") != std::wstring::npos);
    }
    press(VK_SPACE);
    state[VK_CAPITAL] = saved_capital;
    assert(SetKeyboardState(state));
    assert(first.contents().ends_with(L"图层"));
    shift(true);
    press(VK_OEM_7);
    shift(false);
    for (WPARAM key : passthrough_keys) press(key, false);
    shift(true);
    press(VK_OEM_7);
    shift(false);
    assert(first.contents().ends_with(L"图层“”"));
    press(VK_OEM_7);
    for (WPARAM key : passthrough_keys) press(key, false);
    press(VK_OEM_7);
    assert(first.contents().ends_with(L"图层“”‘’"));
    press('3', false);
    for (WPARAM key : passthrough_keys) press(key, false);
    press(VK_OEM_PERIOD, false);
    // Caps Lock passes through without discarding pending failed-commit retry text.
    const auto beforeRetry = first.contents();
    type("NIHAO");
    first.reject = true;
    press(VK_SPACE);
    assert(popup().find(L"空格重试") != std::wstring::npos);
    press(VK_CAPITAL, false);
    state[VK_CAPITAL] = 1;
    assert(SetKeyboardState(state));
    assert(popup().find(L"空格重试") != std::wstring::npos);
    first.reject = false;
    press(VK_SPACE);
    state[VK_CAPITAL] = saved_capital;
    assert(SetKeyboardState(state));
    assert(first.contents() == beforeRetry + L"你好");
    // Popup candidate clicks remain functional while Caps Lock is active during composition.
    const auto beforeCapsClick = first.contents();
    type("NIHAO");
    assert(popup().find(L"1 你好") != std::wstring::npos);
    press(VK_CAPITAL, false);
    state[VK_CAPITAL] = 1;
    assert(SetKeyboardState(state));
    click(35, 65);
    state[VK_CAPITAL] = saved_capital;
    assert(SetKeyboardState(state));
    assert(popup().empty() && first.contents() == beforeCapsClick + L"你好");
    // English context must not leak across focus loss or idle shortcut reset.
    type("HELLO ");
    assert(first.contents().ends_with(L"hello "));
    assert(keys->OnSetFocus(FALSE) == S_OK);
    type("HE");
    assert(popup().find(L"1 和 ") != std::wstring::npos);
    press(VK_ESCAPE);
    type("HELLO ");
    assert(first.contents().ends_with(L"hello "));
    state[VK_CONTROL] = 128;
    assert(SetKeyboardState(state));
    press('A', false);
    state[VK_CONTROL] = 0;
    assert(SetKeyboardState(state));
    type("HE");
    assert(popup().find(L"1 和 ") != std::wstring::npos);
    press(VK_ESCAPE);
    // Buffered ledger writes flush at the 16-commit threshold and on Deactivate();
    // external appends to the ledger are synced incrementally on the next composition.
    ime->Deactivate();
    assert(ime->Activate(&manager, 42) == S_OK);
    keys = manager.sink;
    assert(fs::remove(typing));
    for (int i = 0; i < 15; ++i) {
        type("NIHAO");
        press(VK_SPACE);
    }
    assert(!fs::exists(typing));
    type("NIHAO");
    press(VK_SPACE);
    assert(fs::exists(typing));
    {
        std::ifstream batch(typing);
        int lines = 0;
        while (std::getline(batch, row)) ++lines;
        assert(lines == 16);
    }
    const auto afterBatch = fs::file_size(typing);
    type("JIZHU");
    choose(L"记住");
    assert(fs::file_size(typing) == afterBatch);
    ime->Deactivate();
    assert(fs::file_size(typing) > afterBatch);
    assert(ime->Activate(&manager, 42) == S_OK);
    keys = manager.sink;
    type("JIZU");
    assert(popup().find(L"纠错 jizhu") != std::wstring::npos && popup().find(L"2 记住") != std::wstring::npos);
    press(VK_ESCAPE);
    {
        std::ofstream external(typing, std::ios::app | std::ios::binary);
        assert(external.is_open());
        external << "{\"event_type\":\"candidate_accepted\",\"payload\":{\"input\":\"ceshi\",\"spelling\":\"ceshi\",\"candidate\":\"测试词\"}}\n";
    }
    type("CESHI");
    assert(popup().find(L"测试词") != std::wstring::npos);
    press(VK_ESCAPE);
    auto toggle = [&](bool english) {
        const WPARAM key = english ? VK_LSHIFT : VK_RSHIFT;
        shift(true);
        press(key);
        releaseShift(key, true);
        assert(popup().find(english ? L"English" : L"中文拼音") != std::wstring::npos);
    };
    ctrl(true);
    press(VK_SHIFT, false);
    ctrl(false);
    press(VK_SHIFT);
    manager.current = &second;
    releaseShift(VK_SHIFT, false);
    manager.current = &first;
    // Shift+Click selection change in the same field must not toggle language.
    const auto end = first.contents().size();
    assert(end > 0);
    SendMessage(first.field, EM_SETSEL, end, end);
    shift(true);
    press(VK_LSHIFT);
    SendMessage(first.field, EM_SETSEL, 0, end);
    releaseShift(VK_LSHIFT, false);
    assert(popup().empty());
    SendMessage(first.field, EM_SETSEL, end, end);
    // Active mouse buttons cancel Shift tap on press and release.
    state[VK_LBUTTON] = 128;
    assert(SetKeyboardState(state));
    shift(true);
    press(VK_LSHIFT, false);
    releaseShift(VK_LSHIFT, false);
    state[VK_LBUTTON] = 0;
    assert(SetKeyboardState(state));
    assert(popup().empty());
    shift(true);
    press(VK_LSHIFT);
    state[VK_LBUTTON] = 128;
    assert(SetKeyboardState(state));
    releaseShift(VK_LSHIFT, false);
    state[VK_LBUTTON] = 0;
    assert(SetKeyboardState(state));
    assert(popup().empty());
    // A complete mouse click or wheel event while Shift is held (without changing selection or focus)
    // must cancel Shift tap via the thread-local WH_GETMESSAGE hook even when buttons are released before Shift up.
    auto pumpMouse = [&](int expected) {
        MSG msg{};
        int seen = 0;
        while (PeekMessageW(&msg, first.field, WM_MOUSEFIRST, WM_MOUSELAST, PM_REMOVE)) ++seen;
        assert(seen == expected);
    };
    shift(true);
    press(VK_LSHIFT);
    assert(PostMessageW(first.field, WM_LBUTTONDOWN, MK_LBUTTON | MK_SHIFT, 0));
    assert(PostMessageW(first.field, WM_LBUTTONUP, MK_SHIFT, 0));
    pumpMouse(2);
    releaseShift(VK_LSHIFT, false);
    assert(popup().empty());
    shift(true);
    press(VK_LSHIFT);
    assert(PostMessageW(first.field, WM_MOUSEWHEEL, MAKEWPARAM(MK_SHIFT, WHEEL_DELTA), 0));
    pumpMouse(1);
    releaseShift(VK_LSHIFT, false);
    assert(popup().empty());
    // Mouse movement without button press or wheel while Shift is held must not cancel Shift tap.
    shift(true);
    press(VK_LSHIFT);
    assert(PostMessageW(first.field, WM_MOUSEMOVE, MK_SHIFT, MAKELPARAM(4, 4)));
    pumpMouse(1);
    releaseShift(VK_LSHIFT, true);
    assert(popup().find(L"English") != std::wstring::npos);
    toggle(false);
    waitFor([] { return popup().empty(); });
    // Pressing Caps Lock while Shift is held still cancels a pending Shift tap.
    shift(true);
    press(VK_LSHIFT);
    press(VK_CAPITAL, false);
    releaseShift(VK_LSHIFT, false);
    assert(popup().empty());
    // Host lock (TF_E_SYNCHRONOUS) avoids arming or firing Shift tap on stale selection.
    first.deny_lock = true;
    shift(true);
    press(VK_LSHIFT, false);
    first.deny_lock = false;
    releaseShift(VK_LSHIFT, false);
    assert(popup().empty());
    shift(true);
    press(VK_LSHIFT);
    first.deny_lock = true;
    releaseShift(VK_LSHIFT, false);
    first.deny_lock = false;
    assert(popup().empty());
    toggle(true);
    waitFor([] { return popup().empty(); });
    bytes = fs::file_size(typing);
    type("NIHAO");
    assert(popup().find(L"1 nihao") != std::wstring::npos && popup().find(L"你好") == std::wstring::npos);
    press(VK_SPACE);
    shift(true);
    press(VK_SHIFT);
    press('H');
    releaseShift(VK_SHIFT, false);
    type("ELLO");
    assert(popup().find(L"2 纠错") == std::wstring::npos);
    press(VK_OEM_COMMA);
    press(VK_CAPITAL, false);
    caps(true);
    type("AI");
    shift(true);
    press('S');
    shift(false);
    press(VK_CAPITAL, false);
    caps(false);
    press(VK_OEM_PERIOD);
    type("DON");
    press(VK_OEM_7);
    type("T");
    assert(popup().find(L"2 纠错") == std::wstring::npos);
    press(VK_OEM_MINUS);
    press(VK_OEM_PLUS, false);
    shift(true);
    press('1', false);
    press(VK_OEM_7, false);
    shift(false);
    press(VK_OEM_4, false);
    press(VK_OEM_6, false);
    type("PINYIN");
    press(VK_SHIFT);
    releaseShift(VK_SHIFT, true);
    assert(keys->OnSetFocus(FALSE) == S_OK);
    type("HE");
    press(VK_SPACE);
    assert(first.contents().ends_with(L"nihao Hello,AIs.don't-pinyinhe "));
    assert(fs::file_size(typing) == bytes);
    press(VK_CAPITAL, false);
    caps(true);
    type("HELLO");
    assert(popup().find(L"2 纠错") == std::wstring::npos);
    press(VK_ESCAPE);
    type("DON");
    press(VK_OEM_7);
    type("T");
    assert(popup().find(L"2 纠错") == std::wstring::npos);
    press(VK_ESCAPE);
    press(VK_CAPITAL, false);
    caps(false);
    toggle(false);
    press(VK_OEM_COMMA);
    assert(first.contents().ends_with(L"he ，"));
    // Mid-word Caps Lock toggle in English mode preserves active composition and updates letter case.
    toggle(true);
    type("MY");
    press(VK_CAPITAL, false);
    caps(true);
    type("API");
    press(VK_CAPITAL, false);
    caps(false);
    type("KEY");
    assert(popup().find(L"1 myAPIkey") != std::wstring::npos);
    press(VK_SPACE);
    assert(first.contents().ends_with(L"myAPIkey "));
    toggle(false);
    waitFor([] { return popup().empty(); });
    // Popup pointer actions (candidate click, paging arrows, mouse wheel) bypass held Ctrl/Alt/Win
    // in normal Chinese/English composition and dictation editing without clearing quote parity or draft.
    auto withModifier = [&](WPARAM modifier, auto&& fn) {
        const BYTE saved = state[modifier];
        state[modifier] = 128;
        assert(SetKeyboardState(state));
        fn();
        state[modifier] = saved;
        assert(SetKeyboardState(state));
    };
    for (WPARAM modifier : std::initializer_list<WPARAM>{VK_CONTROL, VK_MENU, VK_LWIN, VK_RWIN}) {
        shift(true);
        press(VK_OEM_7);
        shift(false);
        const auto afterOpenQuote = first.contents();
        assert(afterOpenQuote.ends_with(L"“"));
        type("ER");
        const auto firstPage = popup();
        assert(firstPage.find(L"‹") == std::wstring::npos && firstPage.ends_with(L"›"));
        const auto pos = firstPage.find(L"    1 ");
        assert(pos != std::wstring::npos);
        const auto start = pos + 6;
        const auto expected = firstPage.substr(start, firstPage.find(L"    ", start) - start);
        assert(!expected.empty());
        withModifier(modifier, [&] {
            click(-33, 30);
            const auto secondPage = popup();
            assert(secondPage != firstPage && secondPage.find(L"‹") != std::wstring::npos);
            click(-57, 30);
            assert(popup() == firstPage);
            scroll(-WHEEL_DELTA);
            assert(popup() == secondPage);
            scroll(WHEEL_DELTA);
            assert(popup() == firstPage);
            click(35, 65);
        });
        assert(popup().empty() && first.contents() == afterOpenQuote + expected);
        shift(true);
        press(VK_OEM_7);
        shift(false);
        assert(first.contents() == afterOpenQuote + expected + L"”");
    }
    // English mode candidate click also works while Ctrl/Alt/Win is held.
    toggle(true);
    waitFor([] { return popup().empty(); });
    for (WPARAM modifier : std::initializer_list<WPARAM>{VK_CONTROL, VK_MENU, VK_LWIN}) {
        const auto beforeEngClick = first.contents();
        type("HELLO");
        withModifier(modifier, [&] { click(35, 65); });
        assert(popup().empty() && first.contents() == beforeEngClick + L"hello");
    }
    toggle(false);
    waitFor([] { return popup().empty(); });
    // Pending Shift-tap is cleared when a popup pointer action runs.
    const auto beforeShiftClick = first.contents();
    type("NIHAO");
    shift(true);
    press(VK_LSHIFT);
    click(35, 65);
    releaseShift(VK_LSHIFT, false);
    assert(popup().empty() && first.contents() == beforeShiftClick + L"你好");
    // Dictation editing keeps the draft active on popup clicks, paging arrows, and wheel under Ctrl/Alt/Win.
    const auto beforeDictation = first.contents();
    shortcut();
    waitFor([] {
        const auto label = popup();
        return label.find(L"说完了") != std::wstring::npos && label.find(L"正在听") == std::wstring::npos;
    });
    assert(first.contents() == beforeDictation);
    press(VK_RETURN);
    waitFor([] { return popup().find(L"改稿") != std::wstring::npos; });
    const auto dictationPreview = popup();
    const auto dictationDraft = dictationPreview.substr(2, dictationPreview.find(L"\r\n") - 2);
    assert(!dictationDraft.empty());
    type("ER");
    for (WPARAM modifier : std::initializer_list<WPARAM>{VK_CONTROL, VK_MENU, VK_LWIN}) {
        withModifier(modifier, [&] {
            scroll(-WHEEL_DELTA);
            assert(popup().find(L"改稿") != std::wstring::npos &&
                   popup().find(dictationDraft) != std::wstring::npos &&
                   popup().find(L"‹") != std::wstring::npos);
            scroll(WHEEL_DELTA);
            assert(popup().find(L"改稿") != std::wstring::npos &&
                   popup().find(dictationDraft) != std::wstring::npos &&
                   popup().find(L"‹") == std::wstring::npos);
            click(-33, -73);
            assert(popup().find(L"改稿") != std::wstring::npos &&
                   popup().find(dictationDraft) != std::wstring::npos &&
                   popup().find(L"‹") != std::wstring::npos);
            click(-57, -73);
            assert(popup().find(L"改稿") != std::wstring::npos &&
                   popup().find(dictationDraft) != std::wstring::npos &&
                   popup().find(L"‹") == std::wstring::npos);
        });
    }
    press(VK_ESCAPE);
    assert(popup().find(L"改稿") != std::wstring::npos && popup().find(dictationDraft) != std::wstring::npos);
    type("NIHAO");
    withModifier(VK_CONTROL, [&] { click(35, -36); });
    assert(popup().find(L"改稿") != std::wstring::npos &&
           popup().find(dictationDraft + L"你好") != std::wstring::npos);
    press(VK_ESCAPE);
    assert(popup().empty() && first.contents() == beforeDictation);
    if (argc == 3) {
        auto reactivate = [&] {
            ime->Deactivate();
            assert(ime->Activate(&manager, 42) == S_OK);
            keys = manager.sink;
        };
        auto received = [&](int expected) {
            waitFor([&] {
                std::ifstream receipts(ledger.parent_path() / "input-uploaded.ids");
                int count = 0;
                std::string id;
                while (std::getline(receipts, id)) ++count;
                return count == expected;
            });
        };
        assert(SetEnvironmentVariableW(L"JIZHU_INPUT_SERVER", argv[2]));
        assert(SetEnvironmentVariableW(L"JIZHU_INPUT_SYNC", L"1"));
        assert(SetEnvironmentVariableW(L"JIZHU_DREAM", L"1"));
        reactivate();
        waitFor([&] {
            type("JIZHU");
            if (popup().find(L"1 机杼云") != std::wstring::npos) return true;
            press(VK_ESCAPE);
            return false;
        });
        press(VK_SPACE);
        toggle(true);
        type("JIZ");
        assert(popup().find(L"2 jizhutest") != std::wstring::npos);
        press('2');
        assert(first.contents().ends_with(L"机杼云jizhutest"));
        received(1);
        assert(SetEnvironmentVariableW(L"JIZHU_INPUT_SYNC", L"0"));
        assert(SetEnvironmentVariableW(L"JIZHU_DREAM", L"0"));
        assert(SetEnvironmentVariableW(L"JIZHU_ENGLISH_SYNC", L"1"));
        reactivate();
        toggle(true);
        type("JIZ");
        assert(popup().find(L"jizhutest") == std::wstring::npos);
        press(VK_ESCAPE);
        type("HELL");
        assert(popup().find(L"2 hello") != std::wstring::npos);
        first.reject = true;
        bytes = fs::file_size(typing);
        press('2');
        assert(fs::file_size(typing) == bytes);
        first.reject = false;
        press(VK_SPACE);
        type("HELLO ");
        assert(first.contents().ends_with(L"hellohello "));
        received(2);
        toggle(false);
    }
    shortcut();
    ime->Deactivate();
    assert(!manager.preserved && popup().empty());
    ime->Release();
    first.close();
    second.close();
    native->Deactivate();
    native->Release();
    assert(!manager.sink && manager.references == 1);
    assert(unload() == S_OK);
    FreeLibrary(library);
    CoUninitialize();
    if (argc == 3) {
        const auto receipts = ledger.parent_path() / "voice-uploaded.ids";
        waitFor([&] { return fs::exists(receipts) && fs::file_size(receipts) > 0; });
    }
    fs::remove_all(sandbox);
    std::cout << "TSF DLL, native edit sessions, privacy, Rime, streaming, correction, retry, focus and cancel passed\n";
    return 0;
}
