#pragma once

#include <msctf.h>
#include <textstor.h>
#include <initguid.h>
#include <inputscope.h>
#include <cassert>
#include <string>

// Windows owns the context, range, input-scope property and edit sessions.
// This test store exposes a hidden EDIT and its selection.
struct EditorContext final : ITextStoreACP, ITfInputScope {
    HWND field = CreateWindowW(L"EDIT", L"", ES_AUTOHSCROLL, 0, 0, 200, 30, nullptr, nullptr, nullptr, nullptr);
    ITfDocumentMgr* document = nullptr;
    ITfContext* context = nullptr;
    ITextStoreACPSink* sink = nullptr;
    enum class ScopeResult { normal, missing, emptyValue, wrongType, failed, emptyList, mixed };
    ScopeResult scopeResult = ScopeResult::normal;
    InputScope scope = IS_DEFAULT;
    bool scope_requested = false;
    RECT caret{};
    RECT screen{};
    bool clipped = false;
    bool reject = false;
    bool deny_lock = false;
    ULONG references = 1;

    EditorContext(ITfThreadMgr* manager, TfClientId client) {
        TfEditCookie cookie{};
        assert(field && manager->CreateDocumentMgr(&document) == S_OK);
        assert(document->CreateContext(client, 0, static_cast<ITextStoreACP*>(this), &context, &cookie) == S_OK);
        assert(document->Push(context) == S_OK);
    }

    void close() {
        assert(document->Pop(TF_POPF_ALL) == S_OK);
        context->Release();
        document->Release();
        DestroyWindow(field);
        assert(references == 1 && !sink);
    }

    std::wstring contents() const {
        std::wstring value(GetWindowTextLengthW(field) + 1, L'\0');
        value.resize(GetWindowTextW(field, value.data(), static_cast<int>(value.size())));
        return value;
    }

    HRESULT QueryInterface(REFIID id, void** out) override {
        if (id == IID_IUnknown || id == IID_ITextStoreACP) *out = static_cast<ITextStoreACP*>(this);
        else if (id == IID_ITfInputScope) *out = static_cast<ITfInputScope*>(this);
        else return E_NOINTERFACE;
        AddRef();
        return S_OK;
    }
    ULONG AddRef() override { return ++references; }
    ULONG Release() override { return --references; }

    HRESULT GetInputScopes(InputScope** scopes, UINT* count) override {
        *scopes = nullptr;
        *count = 0;
        if (scopeResult == ScopeResult::failed) return E_FAIL;
        if (scopeResult == ScopeResult::emptyList) return S_OK;
        *count = scopeResult == ScopeResult::mixed ? 2 : 1;
        *scopes = static_cast<InputScope*>(CoTaskMemAlloc(*count * sizeof(InputScope)));
        if (!*scopes) return E_OUTOFMEMORY;
        (*scopes)[0] = scope;
        if (*count == 2) (*scopes)[1] = IS_PRIVATE;
        return S_OK;
    }
    HRESULT GetPhrase(BSTR**, UINT*) override { return E_NOTIMPL; }
    HRESULT GetRegularExpression(BSTR*) override { return E_NOTIMPL; }
    HRESULT GetSRGS(BSTR*) override { return E_NOTIMPL; }
    HRESULT GetXML(BSTR*) override { return E_NOTIMPL; }

    HRESULT AdviseSink(REFIID, IUnknown* target, DWORD) override {
        return target->QueryInterface(IID_ITextStoreACPSink, reinterpret_cast<void**>(&sink));
    }
    HRESULT UnadviseSink(IUnknown*) override {
        sink->Release();
        sink = nullptr;
        return S_OK;
    }
    HRESULT RequestLock(DWORD flags, HRESULT* result) override {
        *result = deny_lock ? TS_E_SYNCHRONOUS : sink->OnLockGranted(flags);
        return S_OK;
    }
    HRESULT GetStatus(TS_STATUS* status) override {
        *status = {};
        return S_OK;
    }
    HRESULT GetSelection(ULONG, ULONG, TS_SELECTION_ACP* selection, ULONG* count) override {
        DWORD start = 0, end = 0;
        SendMessage(field, EM_GETSEL, reinterpret_cast<WPARAM>(&start), reinterpret_cast<LPARAM>(&end));
        *selection = {LONG(start), LONG(end), {TS_AE_END, FALSE}};
        *count = 1;
        return S_OK;
    }
    HRESULT SetSelection(ULONG, const TS_SELECTION_ACP*) override { return S_OK; }
    HRESULT QueryInsert(LONG start, LONG end, ULONG, LONG* first, LONG* last) override {
        *first = start;
        *last = end;
        return S_OK;
    }
    HRESULT InsertTextAtSelection(DWORD flags, const WCHAR* text, ULONG length, LONG* start, LONG* end,
                                  TS_TEXTCHANGE* change) override {
        if (reject) return E_FAIL;
        LONG position = GetWindowTextLengthW(field);
        if (start) *start = position;
        if (end) *end = position + length;
        if (!(flags & TS_IAS_QUERYONLY)) {
            SendMessageW(field, EM_REPLACESEL, TRUE, reinterpret_cast<LPARAM>(std::wstring(text, length).c_str()));
            if (change) *change = {position, position, GetWindowTextLengthW(field)};
        }
        return S_OK;
    }
    HRESULT GetText(LONG, LONG, WCHAR*, ULONG, ULONG*, TS_RUNINFO*, ULONG, ULONG*, LONG*) override { return E_NOTIMPL; }
    HRESULT SetText(DWORD, LONG, LONG, const WCHAR*, ULONG, TS_TEXTCHANGE*) override { return E_NOTIMPL; }
    HRESULT GetFormattedText(LONG, LONG, IDataObject**) override { return E_NOTIMPL; }
    HRESULT GetEmbedded(LONG, REFGUID, REFIID, IUnknown**) override { return E_NOTIMPL; }
    HRESULT QueryInsertEmbedded(const GUID*, const FORMATETC*, BOOL*) override { return E_NOTIMPL; }
    HRESULT InsertEmbedded(DWORD, LONG, LONG, IDataObject*, TS_TEXTCHANGE*) override { return E_NOTIMPL; }
    HRESULT InsertEmbeddedAtSelection(DWORD, IDataObject*, LONG*, LONG*, TS_TEXTCHANGE*) override { return E_NOTIMPL; }

    HRESULT RequestSupportedAttrs(DWORD flags, ULONG count, const TS_ATTRID* attrs) override {
        return RequestAttrsAtPosition(0, count, attrs, flags);
    }
    HRESULT RequestAttrsAtPosition(LONG, ULONG count, const TS_ATTRID* attrs, DWORD) override {
        scope_requested = false;
        for (ULONG i = 0; i < count; i++) {
            if (attrs[i] == GUID_PROP_INPUTSCOPE) scope_requested = true;
        }
        return S_OK;
    }
    HRESULT RetrieveRequestedAttrs(ULONG capacity, TS_ATTRVAL* values, ULONG* count) override {
        *count = 0;
        if (scope_requested && capacity && scopeResult != ScopeResult::missing) {
            values[0] = {};
            values[0].idAttr = GUID_PROP_INPUTSCOPE;
            if (scopeResult == ScopeResult::wrongType) {
                values[0].varValue.vt = VT_I4;
            } else if (scopeResult != ScopeResult::emptyValue) {
                values[0].varValue.vt = VT_UNKNOWN;
                values[0].varValue.punkVal = static_cast<ITfInputScope*>(this);
                AddRef();
            }
            *count = 1;
            scope_requested = false;
        }
        return S_OK;
    }
    HRESULT RequestAttrsTransitioningAtPosition(LONG, ULONG, const TS_ATTRID*, DWORD) override { return E_NOTIMPL; }
    HRESULT FindNextAttrTransition(LONG, LONG, ULONG, const TS_ATTRID*, DWORD, LONG*, BOOL*, LONG*) override {
        return E_NOTIMPL;
    }
    HRESULT GetEndACP(LONG* out) override { *out = GetWindowTextLengthW(field); return S_OK; }
    HRESULT GetActiveView(TsViewCookie* view) override { *view = 1; return S_OK; }
    HRESULT GetACPFromPoint(TsViewCookie, const POINT*, DWORD, LONG*) override { return E_NOTIMPL; }
    HRESULT GetTextExt(TsViewCookie, LONG, LONG, RECT* bounds, BOOL* clipped) override {
        if (caret.right < caret.left || caret.bottom <= caret.top) return E_NOTIMPL;
        *bounds = caret;
        *clipped = this->clipped ? TRUE : FALSE;
        return S_OK;
    }
    HRESULT GetScreenExt(TsViewCookie, RECT* bounds) override {
        if (screen.right <= screen.left || screen.bottom <= screen.top) return E_NOTIMPL;
        *bounds = screen;
        return S_OK;
    }
    HRESULT GetWnd(TsViewCookie, HWND* out) override { *out = field; return S_OK; }
};
