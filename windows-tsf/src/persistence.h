#pragma once

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <utility>
#include <vector>

namespace jizhu {

// Process-scoped background persistence and history loader.
// Keeps all disk I/O off the host UI/STA thread, caps queued writes to prevent
// unbounded memory growth, batches pending NDJSON appends, reports write
// failures instead of dropping them, and supports bounded-wait flushing and
// teardown without detaching threads in a COM DLL.
class PersistenceWorker {
public:
    using HistoryEntries = std::vector<std::pair<std::string, std::string>>;
    using Loader = std::function<HistoryEntries()>;
    using Appender = std::function<bool(const std::string&)>;
    using ErrorCallback = std::function<void()>;

    static constexpr size_t default_max_queue = 256;
    static constexpr std::chrono::milliseconds default_timeout{500};

    PersistenceWorker(Loader loader, Appender appender, size_t max_queue = default_max_queue,
                      ErrorCallback on_error = {})
        : state_(std::make_shared<State>(std::move(loader), std::move(appender),
                                         std::move(on_error), max_queue)) {
        reap_retired();
        registry().live.fetch_add(1, std::memory_order_acq_rel);
        try {
            worker_ = std::thread([state = state_] { run(state); });
        } catch (...) {
            registry().live.fetch_sub(1, std::memory_order_acq_rel);
            std::lock_guard lock(state_->mutex);
            state_->exited.store(true, std::memory_order_release);
            state_->history_ready.store(true, std::memory_order_release);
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
        std::lock_guard lock(state_->mutex);
        if (state_->stopping || state_->exited.load(std::memory_order_acquire) ||
            state_->queue.size() >= state_->max_queue) {
            return false;
        }
        state_->queue.push_back(std::move(line));
        ++state_->next_seq;
        state_->cv.notify_one();
        return true;
    }

    bool copy_loaded_history(HistoryEntries& out) const {
        if (!state_->history_ready.load(std::memory_order_acquire)) return false;
        std::lock_guard lock(state_->mutex);
        out = state_->loaded_history;
        return true;
    }

    bool history_ready() const {
        return state_->history_ready.load(std::memory_order_acquire);
    }

    size_t failed_writes() const {
        return state_->failed_writes.load(std::memory_order_acquire);
    }

    bool flush(std::chrono::milliseconds timeout = default_timeout) {
        std::unique_lock lock(state_->mutex);
        const uint64_t target = state_->next_seq;
        if (state_->done_seq >= target) return true;
        state_->cv.notify_one();
        return state_->done_cv.wait_for(lock, timeout, [&] {
            return state_->done_seq >= target || state_->exited.load(std::memory_order_acquire);
        }) && state_->done_seq >= target;
    }

    bool stop(std::chrono::milliseconds timeout = default_timeout) {
        if (!worker_.joinable()) {
            reap_retired();
            return state_->exited.load(std::memory_order_acquire);
        }
        bool exited = false;
        {
            std::unique_lock lock(state_->mutex);
            state_->stopping = true;
            state_->cv.notify_one();
            exited = state_->done_cv.wait_for(lock, timeout, [&] {
                return state_->exited.load(std::memory_order_acquire);
            });
        }
        if (exited) {
            worker_.join();
            registry().live.fetch_sub(1, std::memory_order_acq_rel);
        } else {
            // Do not detach a thread running inside a COM DLL. Keep ownership
            // in the retired list so active_workers() remains non-zero until
            // the thread exits and is joined via reap_retired().
            auto& reg = registry();
            std::lock_guard lock(reg.retired_mutex);
            reg.retired.push_back({state_, std::move(worker_)});
        }
        return exited;
    }

    static size_t active_workers() {
        reap_retired();
        return registry().live.load(std::memory_order_acquire);
    }

private:
    struct State {
        Loader loader;
        Appender appender;
        ErrorCallback on_error;
        size_t max_queue;
        mutable std::mutex mutex;
        std::condition_variable cv;
        std::condition_variable done_cv;
        std::deque<std::string> queue;
        HistoryEntries loaded_history;
        std::atomic<bool> history_ready{false};
        std::atomic<bool> exited{false};
        std::atomic<size_t> failed_writes{0};
        uint64_t next_seq = 0;
        uint64_t done_seq = 0;
        bool stopping = false;

        State(Loader l, Appender a, ErrorCallback err, size_t max_q)
            : loader(std::move(l)), appender(std::move(a)),
              on_error(std::move(err)), max_queue(max_q) {}
    };

    struct RetiredWorker {
        std::shared_ptr<State> state;
        std::thread thread;
    };

    struct WorkerRegistry {
        std::atomic<size_t> live{0};
        std::mutex retired_mutex;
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
            std::lock_guard lock(reg.retired_mutex);
            for (auto it = reg.retired.begin(); it != reg.retired.end();) {
                if (it->state->exited.load(std::memory_order_acquire)) {
                    finished.push_back(std::move(*it));
                    it = reg.retired.erase(it);
                } else {
                    ++it;
                }
            }
        }
        for (auto& item : finished) {
            if (item.thread.joinable()) item.thread.join();
            registry().live.fetch_sub(1, std::memory_order_acq_rel);
        }
    }

    static void run(std::shared_ptr<State> state) {
        struct ExitGuard {
            std::shared_ptr<State>& s;
            ~ExitGuard() {
                {
                    std::lock_guard lock(s->mutex);
                    s->exited.store(true, std::memory_order_release);
                    s->history_ready.store(true, std::memory_order_release);
                }
                s->done_cv.notify_all();
            }
        } guard{state};

        // Load prior history once BEFORE draining new writes so commits from
        // the current session are never read back as duplicates.
        HistoryEntries loaded;
        if (state->loader) {
            try {
                loaded = state->loader();
            } catch (...) {
            }
        }
        {
            std::lock_guard lock(state->mutex);
            state->loaded_history = std::move(loaded);
            state->history_ready.store(true, std::memory_order_release);
        }

        while (true) {
            std::string batch;
            uint64_t batch_end_seq = 0;
            {
                std::unique_lock lock(state->mutex);
                state->cv.wait(lock, [&] { return state->stopping || !state->queue.empty(); });
                if (state->queue.empty()) {
                    if (state->stopping) break;
                    continue;
                }
                size_t total_bytes = 0;
                for (const auto& item : state->queue) total_bytes += item.size();
                batch.reserve(total_bytes);
                while (!state->queue.empty()) {
                    batch += state->queue.front();
                    state->queue.pop_front();
                }
                batch_end_seq = state->next_seq;
            }

            if (state->appender && !batch.empty()) {
                bool ok = false;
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
                std::lock_guard lock(state->mutex);
                if (batch_end_seq > state->done_seq) state->done_seq = batch_end_seq;
            }
            state->done_cv.notify_all();
        }
    }

    std::shared_ptr<State> state_;
    std::thread worker_;
};

}  // namespace jizhu
