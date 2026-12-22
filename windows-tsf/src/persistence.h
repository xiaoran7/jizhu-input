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
// unbounded memory growth, batches pending NDJSON appends, and supports
// bounded-wait flushing and teardown without risking Windows loader-lock deadlocks.
class PersistenceWorker {
public:
    using HistoryEntries = std::vector<std::pair<std::string, std::string>>;
    using Loader = std::function<HistoryEntries()>;
    using Appender = std::function<bool(const std::string&)>;

    static constexpr size_t default_max_queue = 256;
    static constexpr std::chrono::milliseconds default_timeout{500};

    PersistenceWorker(Loader loader, Appender appender, size_t max_queue = default_max_queue)
        : state_(std::make_shared<State>(std::move(loader), std::move(appender), max_queue)) {
        active_workers_counter().fetch_add(1, std::memory_order_acq_rel);
        try {
            worker_ = std::thread([state = state_] { run(state); });
        } catch (...) {
            active_workers_counter().fetch_sub(1, std::memory_order_acq_rel);
            std::lock_guard lock(state_->mutex);
            state_->exited = true;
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
        if (state_->stopping || state_->exited || state_->queue.size() >= state_->max_queue) return false;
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

    bool flush(std::chrono::milliseconds timeout = default_timeout) {
        std::unique_lock lock(state_->mutex);
        const uint64_t target = state_->next_seq;
        if (state_->done_seq >= target) return true;
        state_->cv.notify_one();
        return state_->done_cv.wait_for(lock, timeout, [&] {
            return state_->done_seq >= target || state_->exited;
        }) && state_->done_seq >= target;
    }

    bool stop(std::chrono::milliseconds timeout = default_timeout) {
        bool exited = false;
        {
            std::unique_lock lock(state_->mutex);
            state_->stopping = true;
            state_->cv.notify_one();
            exited = state_->done_cv.wait_for(lock, timeout, [&] { return state_->exited; });
        }
        if (worker_.joinable()) {
            if (exited) worker_.join();
            else worker_.detach();
        }
        return exited;
    }

    static size_t active_workers() {
        return active_workers_counter().load(std::memory_order_acquire);
    }

private:
    struct State {
        Loader loader;
        Appender appender;
        size_t max_queue;
        mutable std::mutex mutex;
        std::condition_variable cv;
        std::condition_variable done_cv;
        std::deque<std::string> queue;
        HistoryEntries loaded_history;
        std::atomic<bool> history_ready{false};
        uint64_t next_seq = 0;
        uint64_t done_seq = 0;
        bool stopping = false;
        bool exited = false;

        State(Loader l, Appender a, size_t max_q)
            : loader(std::move(l)), appender(std::move(a)), max_queue(max_q) {}
    };

    static std::atomic<size_t>& active_workers_counter() {
        static std::atomic<size_t> count{0};
        return count;
    }

    static void run(std::shared_ptr<State> state) {
        struct ExitGuard {
            std::shared_ptr<State>& s;
            ~ExitGuard() {
                {
                    std::lock_guard lock(s->mutex);
                    s->exited = true;
                    s->history_ready.store(true, std::memory_order_release);
                }
                s->done_cv.notify_all();
                active_workers_counter().fetch_sub(1, std::memory_order_acq_rel);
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
                try {
                    state->appender(batch);
                } catch (...) {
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
