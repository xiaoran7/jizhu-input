#pragma once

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
    bool accepts(WPARAM key) const;
    bool confirming(WPARAM key) const;
    void press(WPARAM key);
    const std::wstring& draft() const { return draft_; }
    void inserted();
    void failed();

private:
    enum class Phase { loading, recording, stopping, editing, saving, error };
    bool launch();
    bool workerAlive() const;
    bool startSession();
    void finishUtterance(bool notifyWorker);
    void closeWorker();
    bool send(const std::string& line);
    void poll();
    void display();
    void error(const wchar_t* text, bool closeWorkerPipes, bool retryable = true);
    static LRESULT CALLBACK onMessage(HWND, UINT, WPARAM, LPARAM, UINT_PTR, DWORD_PTR);

    Editor& editor_;
    ITfThreadMgr* manager_;
    ITfContext* context_ = nullptr;
    HWND field_ = nullptr;
    HANDLE worker_ = nullptr;
    HANDLE commands_ = nullptr;
    HANDLE replies_ = nullptr;
    Phase phase_ = Phase::loading;
    uint64_t nextSession_ = 1;
    uint64_t session_ = 0;
    bool reusedWorker_ = false;
    std::string buffer_;
    std::wstring draft_;
    std::size_t cursor_ = 0;
    bool retry_ = false;
    bool errorRetryable_ = false;
};

}  // namespace jizhu
