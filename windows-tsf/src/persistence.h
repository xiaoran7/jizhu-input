#pragma once

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

#ifdef _WIN32
#include <process.h>
#include <windows.h>
#else
#include <condition_variable>
#include <mutex>
#include <thread>
#endif

namespace jizhu {

// Process-scoped background persistence and history loader.
// Uses native Win32 threads and SRWLOCK/CONDITION_VARIABLE on Windows so the
// In-Proc COM DLL does not statically link MinGW winpthreads (-pthread).
// Keeps disk I/O off the host UI/STA thread, supports interruptible history
// loading, shares a versioned in-memory history snapshot across editors,
// caps queued writes, batches pending NDJSON appends, reports write failures,
// and performs bounded-wait teardown without detaching threads.
class PersistenceWorker {
public:
    using HistoryEntries = std::vector<std::pair<std::string, std::string>>;
    using StopFlag = std::atomic<bool>;
    using Loader = std::function<HistoryEntries(const StopFlag&)>;
    using Appender = std::function<bool(const std::string&)>;
    using ErrorCallback = std::function<void()>;

    static constexpr size_t default_max_queue = 256;
    static constexpr size_t default_max_history = 200;
    static constexpr std::chrono::milliseconds default_timeout{500};

    PersistenceWorker(Loader loader, Appender appender, size_t max_queue = default_max_queue,
                      ErrorCallback on_error = {}, size_t max_history = default_max_history)
        : state_(std::make_shared<State>(std::move(loader), std::move(appender),
                                         std::move(on_error), max_queue, max_history)) {
        reap_retired();
        registry().live.fetch_add(1, std::memory_order_acq_rel);
        try {
            start_thread();
        } catch (...) {
            registry().live.fetch_sub(1, std::memory_order_acq_rel);
            {
                UniqueLock lock(state_->mutex);
                state_->exited->store(true, std::memory_order_release);
                state_->history_ready.store(true, std::memory_order_release);
            }
            state_->history_cv.notify_all();
            state_->done_cv.notify_all();
            throw;
        }
    }

    PersistenceWorker(const PersistenceWorker&) = delete;
    PersistenceWorker& operator=(const PersistenceWorker&) = delete;

    ~PersistenceWorker() {
        stop(default_timeout);
    }

    bool enqueue(std::string line) {
        if (line.empty()) return false;
        reap_retired();
        UniqueLock lock(state_->mutex);
        if (state_->stopping || state_->exited->load(std::memory_order_acquire) ||
            state_->queue.size() >= state_->max_queue) {
            return false;
        }
        state_->queue.push_back(std::move(line));
        ++state_->next_seq;
        state_->cv.notify_one();
        return true;
    }

    // Updates the shared process-wide history snapshot so other editors
    // reusing this Runtime immediately see new selections without duplicates.
    // Returns the updated history version when history_ready() is true, or 0
    // while initial disk loading is still in progress.
    uint64_t remember_history(std::string spelling, std::string text) {
        if (spelling.empty() || text.empty()) return 0;
        UniqueLock lock(state_->mutex);
        if (state_->stopping || state_->exited->load(std::memory_order_acquire)) return 0;
        const bool ready = state_->history_ready.load(std::memory_order_acquire);
        auto& target = ready ? state_->loaded_history : state_->live_history;
        target.emplace_back(std::move(spelling), std::move(text));
        if (target.size() > state_->max_history) target.pop_front();
        if (!ready) return 0;
        return state_->history_version.fetch_add(1, std::memory_order_acq_rel) + 1;
    }

    bool copy_loaded_history(HistoryEntries& out, uint64_t& version_out) const {
        const uint64_t current = state_->history_version.load(std::memory_order_acquire);
        if (current == 0 || current == version_out) return false;
        UniqueLock lock(state_->mutex);
        const uint64_t locked_version = state_->history_version.load(std::memory_order_acquire);
        if (locked_version == 0 || locked_version == version_out ||
            state_->exited->load(std::memory_order_acquire)) {
            return false;
        }
        out.assign(state_->loaded_history.begin(), state_->loaded_history.end());
        version_out = locked_version;
        return true;
    }

    bool copy_loaded_history(HistoryEntries& out) const {
        uint64_t version = 0;
        return copy_loaded_history(out, version);
    }

    bool wait_for_history(std::chrono::milliseconds timeout) const {
        if (state_->history_ready.load(std::memory_order_acquire)) return true;
        UniqueLock lock(state_->mutex);
        return state_->history_cv.wait_for(lock, timeout, [&] {
            return state_->history_ready.load(std::memory_order_acquire) ||
                   state_->exited->load(std::memory_order_acquire);
        }) && state_->history_ready.load(std::memory_order_acquire);
    }

    bool history_ready() const {
        return state_->history_ready.load(std::memory_order_acquire);
    }

    size_t failed_writes() const {
        return state_->failed_writes.load(std::memory_order_acquire);
    }

    bool flush(std::chrono::milliseconds timeout = default_timeout) {
        reap_retired();
        UniqueLock lock(state_->mutex);
        const uint64_t target = state_->next_seq;
        if (state_->done_seq >= target) return true;
        state_->cv.notify_one();
        return state_->done_cv.wait_for(lock, timeout, [&] {
            return state_->done_seq >= target || state_->exited->load(std::memory_order_acquire);
        }) && state_->done_seq >= target;
    }

    bool stop(std::chrono::milliseconds timeout = default_timeout) {
        if (!has_thread()) {
            reap_retired();
            return state_->exited->load(std::memory_order_acquire);
        }
        bool exited = false;
        {
            UniqueLock lock(state_->mutex);
            state_->stopping = true;
            state_->stop_requested.store(true, std::memory_order_release);
            state_->cv.notify_one();
            exited = state_->done_cv.wait_for(lock, timeout, [&] {
                return state_->exited->load(std::memory_order_acquire);
            });
        }
        if (exited) {
            join_thread();
            registry().live.fetch_sub(1, std::memory_order_acq_rel);
        } else {
            // Do not detach a thread running inside a COM DLL. Keep only the
            // lightweight thread handle in the retired list (never retaining
            // State) so active_workers() remains non-zero until the OS thread
            // has exited and been joined/closed, while State memory is freed
            // immediately when run() returns.
            retire_thread();
        }
        return exited;
    }

    static size_t active_workers() {
        reap_retired();
        return registry().live.load(std::memory_order_acquire);
    }

private:
#ifdef _WIN32
    class Lock {
    public:
        void lock() { AcquireSRWLockExclusive(&srw_); }
        void unlock() { ReleaseSRWLockExclusive(&srw_); }
        SRWLOCK* native() { return &srw_; }
    private:
        SRWLOCK srw_ = SRWLOCK_INIT;
    };

    class UniqueLock {
    public:
        explicit UniqueLock(Lock& m) : m_(&m) { m_->lock(); }
        ~UniqueLock() { m_->unlock(); }
        UniqueLock(const UniqueLock&) = delete;
        UniqueLock& operator=(const UniqueLock&) = delete;
        Lock& mutex() { return *m_; }
    private:
        Lock* m_;
    };

    class CondVar {
    public:
        void notify_one() { WakeConditionVariable(&cv_); }
        void notify_all() { WakeAllConditionVariable(&cv_); }

        template <typename Pred>
        void wait(UniqueLock& lock, Pred pred) {
            while (!pred()) {
                SleepConditionVariableSRW(&cv_, lock.mutex().native(), INFINITE, 0);
            }
        }

        template <typename Pred>
        bool wait_for(UniqueLock& lock, std::chrono::milliseconds timeout, Pred pred) {
            if (pred()) return true;
            const auto deadline = std::chrono::steady_clock::now() + timeout;
            while (!pred()) {
                const auto now = std::chrono::steady_clock::now();
                if (now >= deadline) return false;
                const auto rem =
                    std::chrono::duration_cast<std::chrono::milliseconds>(deadline - now).count();
                const DWORD ms =
                    rem <= 0 ? 1 : (rem > 0x7fffffff ? 0x7fffffff : static_cast<DWORD>(rem));
                SleepConditionVariableSRW(&cv_, lock.mutex().native(), ms, 0);
            }
            return true;
        }
    private:
        CONDITION_VARIABLE cv_ = CONDITION_VARIABLE_INIT;
    };
#else
    using Lock = std::mutex;
    using UniqueLock = std::unique_lock<std::mutex>;
    using CondVar = std::condition_variable;
#endif

    struct State {
        Loader loader;
        Appender appender;
        ErrorCallback on_error;
        size_t max_queue;
        size_t max_history;
        mutable Lock mutex;
        CondVar cv;
        CondVar done_cv;
        mutable CondVar history_cv;
        std::deque<std::string> queue;
        std::deque<std::pair<std::string, std::string>> loaded_history;
        std::deque<std::pair<std::string, std::string>> live_history;
        std::atomic<bool> stop_requested{false};
        std::atomic<bool> history_ready{false};
        std::atomic<uint64_t> history_version{0};
        std::shared_ptr<std::atomic<bool>> exited{std::make_shared<std::atomic<bool>>(false)};
        std::atomic<size_t> failed_writes{0};
        uint64_t next_seq = 0;
        uint64_t done_seq = 0;
        uint64_t attempted_seq = 0;
        bool stopping = false;
        bool retry_attempted_on_stop = false;

        State(Loader l, Appender a, ErrorCallback err, size_t max_q, size_t max_h)
            : loader(std::move(l)), appender(std::move(a)),
              on_error(std::move(err)), max_queue(max_q), max_history(max_h) {}
    };

#ifdef _WIN32
    struct RetiredWorker {
        HANDLE thread = nullptr;
    };

    struct ThreadStart {
        std::shared_ptr<State> state;
    };

    static unsigned __stdcall thread_entry(void* arg) {
        std::unique_ptr<ThreadStart> start(static_cast<ThreadStart*>(arg));
        run(std::move(start->state));
        return 0;
    }

    void start_thread() {
        auto* start = new ThreadStart{state_};
        const uintptr_t handle = _beginthreadex(nullptr, 0, &thread_entry, start, 0, nullptr);
        if (handle == 0) {
            delete start;
            throw std::runtime_error("failed to start persistence worker thread");
        }
        worker_ = reinterpret_cast<HANDLE>(handle);
    }

    bool has_thread() const { return worker_ != nullptr; }

    void join_thread() {
        if (worker_) {
            WaitForSingleObject(worker_, INFINITE);
            CloseHandle(worker_);
            worker_ = nullptr;
        }
    }

    void retire_thread() {
        auto& reg = registry();
        UniqueLock lock(reg.retired_mutex);
        reg.retired.push_back({worker_});
        worker_ = nullptr;
    }
#else
    struct RetiredWorker {
        std::shared_ptr<std::atomic<bool>> exited;
        std::thread thread;
    };

    void start_thread() {
        worker_ = std::thread([state = state_] { run(state); });
    }

    bool has_thread() const { return worker_.joinable(); }

    void join_thread() {
        if (worker_.joinable()) worker_.join();
    }

    void retire_thread() {
        auto& reg = registry();
        UniqueLock lock(reg.retired_mutex);
        reg.retired.push_back({state_->exited, std::move(worker_)});
    }
#endif

    struct WorkerRegistry {
        std::atomic<size_t> live{0};
        Lock retired_mutex;
        std::vector<RetiredWorker> retired;
    };

    static WorkerRegistry& registry() {
        // Intentionally leaked so process teardown never invokes std::terminate()
        // if a stalled OS I/O thread is still retired during ExitProcess().
        static auto* instance = new WorkerRegistry();
        return *instance;
    }

    static void reap_retired() {
        std::vector<RetiredWorker> finished;
        {
            auto& reg = registry();
            UniqueLock lock(reg.retired_mutex);
            for (auto it = reg.retired.begin(); it != reg.retired.end();) {
#ifdef _WIN32
                const bool done = it->thread == nullptr ||
                                  WaitForSingleObject(it->thread, 0) == WAIT_OBJECT_0;
#else
                const bool done = it->exited->load(std::memory_order_acquire);
#endif
                if (done) {
                    finished.push_back(std::move(*it));
                    it = reg.retired.erase(it);
                } else {
                    ++it;
                }
            }
        }
        for (auto& item : finished) {
#ifdef _WIN32
            if (item.thread) CloseHandle(item.thread);
#else
            if (item.thread.joinable()) item.thread.join();
#endif
            registry().live.fetch_sub(1, std::memory_order_acq_rel);
        }
    }

    static void run(std::shared_ptr<State> state) {
        struct ExitGuard {
            std::shared_ptr<State>& s;
            ~ExitGuard() {
                Loader old_loader;
                Appender old_appender;
                ErrorCallback old_error;
                {
                    UniqueLock lock(s->mutex);
                    s->queue.clear();
                    s->queue.shrink_to_fit();
                    s->loaded_history.clear();
                    s->loaded_history.shrink_to_fit();
                    s->live_history.clear();
                    s->live_history.shrink_to_fit();
                    old_loader = std::move(s->loader);
                    old_appender = std::move(s->appender);
                    old_error = std::move(s->on_error);
                    s->exited->store(true, std::memory_order_release);
                    s->history_ready.store(true, std::memory_order_release);
                }
                s->history_cv.notify_all();
                s->done_cv.notify_all();
            }
        } guard{state};

        // Load prior history once BEFORE draining new writes so commits from
        // the current session are never read back as duplicates.
        HistoryEntries loaded;
        if (state->loader && !state->stop_requested.load(std::memory_order_acquire)) {
            try {
                loaded = state->loader(state->stop_requested);
            } catch (...) {
            }
        }
        {
            UniqueLock lock(state->mutex);
            if (!state->stopping) {
                std::deque<std::pair<std::string, std::string>> merged;
                const size_t total = loaded.size() + state->live_history.size();
                const size_t skip = total > state->max_history ? total - state->max_history : 0;
                if (skip < loaded.size()) {
                    for (size_t i = skip; i < loaded.size(); ++i) {
                        merged.push_back(std::move(loaded[i]));
                    }
                    for (auto& entry : state->live_history) {
                        merged.push_back(std::move(entry));
                    }
                } else {
                    const size_t live_skip = skip - loaded.size();
                    for (size_t i = live_skip; i < state->live_history.size(); ++i) {
                        merged.push_back(std::move(state->live_history[i]));
                    }
                }
                state->loaded_history = std::move(merged);
                state->live_history.clear();
                state->live_history.shrink_to_fit();
                state->history_ready.store(true, std::memory_order_release);
                state->history_version.fetch_add(1, std::memory_order_acq_rel);
            }
        }
        state->history_cv.notify_all();

        while (true) {
            std::vector<std::string> batch_items;
            std::string batch;
            uint64_t batch_end_seq = 0;
            {
                UniqueLock lock(state->mutex);
                state->cv.wait(lock, [&] {
                    const bool has_work = !state->queue.empty() &&
                        (state->next_seq > state->attempted_seq ||
                         (state->stopping && !state->retry_attempted_on_stop));
                    return has_work || state->stopping;
                });
                const bool has_work = !state->queue.empty() &&
                    (state->next_seq > state->attempted_seq ||
                     (state->stopping && !state->retry_attempted_on_stop));
                if (!has_work) {
                    if (state->stopping) break;
                    continue;
                }
                if (state->stopping) state->retry_attempted_on_stop = true;
                size_t total_bytes = 0;
                batch_items.reserve(state->queue.size());
                while (!state->queue.empty()) {
                    total_bytes += state->queue.front().size();
                    batch_items.push_back(std::move(state->queue.front()));
                    state->queue.pop_front();
                }
                batch.reserve(total_bytes);
                for (const auto& item : batch_items) batch += item;
                batch_end_seq = state->next_seq;
            }

            bool ok = true;
            if (state->appender && !batch.empty()) {
                ok = false;
                try {
                    ok = state->appender(batch);
                } catch (...) {
                    ok = false;
                }
                if (!ok) {
                    state->failed_writes.fetch_add(1, std::memory_order_acq_rel);
                    if (state->on_error) {
                        try {
                            state->on_error();
                        } catch (...) {
                        }
                    }
                }
            }

            {
                UniqueLock lock(state->mutex);
                if (!ok) {
                    if (!state->stopping) {
                        // Retain failed lines at the front of the queue (capped
                        // to max_queue, preserving newest entries in order) so
                        // the next commit or final stop() retries them without
                        // busy-spinning.
                        const size_t room = state->queue.size() < state->max_queue
                                                ? state->max_queue - state->queue.size()
                                                : 0;
                        const size_t keep = std::min(batch_items.size(), room);
                        const size_t start = batch_items.size() - keep;
                        for (size_t i = batch_items.size(); i > start; --i) {
                            state->queue.push_front(std::move(batch_items[i - 1]));
                        }
                    } else {
                        state->retry_attempted_on_stop = true;
                    }
                }
                if (batch_end_seq > state->attempted_seq) state->attempted_seq = batch_end_seq;
                if (batch_end_seq > state->done_seq) state->done_seq = batch_end_seq;
            }
            state->done_cv.notify_all();
        }
    }

    std::shared_ptr<State> state_;
#ifdef _WIN32
    HANDLE worker_ = nullptr;
#else
    std::thread worker_;
#endif
};

}  // namespace jizhu
