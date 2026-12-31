#pragma once

#include "dictation_state.h"
#include "engine.h"
#include <msctf.h>
#include <cstdint>

namespace jizhu {

bool focusedContext(ITfThreadMgr* manager, ITfContext* context);

// All TSF and popup work stays on the apartment that owns the input context.
class Dictation {
public:
    explicit Dictation(Editor& editor, ITfThreadMgr* manager);
    ~Dictation();
    bool start(ITfContext* context);
    void cancel();
    bool active() const { return context_ != nullptr; }
    bool focused() const;
    bool showingSaveAlert() const;
    void dismissSaveAlert();
    bool accepts(WPARAM key) const;
    bool confirming(WPARAM key) const;
    void press(WPARAM key);
    const std::wstring& draft() const { return draft_; }
    void inserted();
    void failed();

private:
    using Phase = DictationPhase;
    bool launch();
    bool workerAlive() const;
    bool startSession();
    void clearForegroundState();
    bool ensurePolling();
    void stopPolling();
    void updatePolling();
    void queueSaveAlert(const wchar_t* text, bool closeWorkerPipes);
    void flushSaveAlert();
    void finishUtterance(bool notifyWorker);
    void closeWorker();
    bool send(const std::string& line);
    void poll();
    void display();
    void error(const wchar_t* text, bool closeWorkerPipes,
               voice::ErrorAction action = voice::ErrorAction::retry);
    static LRESULT CALLBACK onMessage(HWND, UINT, WPARAM, LPARAM, UINT_PTR, DWORD_PTR);

    Editor& editor_;
    ITfThreadMgr* manager_;
    ITfContext* context_ = nullptr;
    HWND field_ = nullptr;
    HWND pollWindow_ = nullptr;
    HANDLE worker_ = nullptr;
    HANDLE commands_ = nullptr;
    HANDLE replies_ = nullptr;
    Phase phase_ = Phase::loading;
    uint64_t nextSession_ = 1;
    uint64_t session_ = 0;
    uint64_t savingSession_ = 0;
    bool reusedWorker_ = false;
    std::string buffer_;
    std::wstring draft_;
    std::size_t cursor_ = 0;
    QuoteParity hostQuotes_{};
    bool committed_ = false;
    bool retry_ = false;
    voice::ErrorAction errorAction_ = voice::ErrorAction::dismiss;
    std::wstring pendingSaveAlert_;
    std::wstring shownSaveAlert_;
};

}  // namespace jizhu
