#include "persistence.h"
#include "prediction.h"

#include <atomic>
#include <cassert>
#include <chrono>
#include <iostream>
#include <memory>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#else
#include <condition_variable>
#include <mutex>
#include <thread>
#endif

namespace {
using namespace std::chrono_literals;

void sleep_ms(int ms) {
#ifdef _WIN32
    Sleep(static_cast<DWORD>(ms));
#else
    std::this_thread::sleep_for(std::chrono::milliseconds(ms));
#endif
}

struct TestGate {
#ifdef _WIN32
    SRWLOCK lock = SRWLOCK_INIT;
    CONDITION_VARIABLE cv = CONDITION_VARIABLE_INIT;

    void acquire() { AcquireSRWLockExclusive(&lock); }
    void release() { ReleaseSRWLockExclusive(&lock); }
    void notify_all() { WakeAllConditionVariable(&cv); }

    template <typename Pred>
    void wait(Pred pred) {
        acquire();
        while (!pred()) {
            SleepConditionVariableSRW(&cv, &lock, INFINITE, 0);
        }
        release();
    }

    template <typename Pred>
    bool wait_for(std::chrono::milliseconds timeout, Pred pred) {
        acquire();
        const auto deadline = std::chrono::steady_clock::now() + timeout;
        while (!pred()) {
            const auto now = std::chrono::steady_clock::now();
            if (now >= deadline) {
                release();
                return false;
            }
            const auto rem =
                std::chrono::duration_cast<std::chrono::milliseconds>(deadline - now).count();
            const DWORD ms = rem <= 0 ? 1 : static_cast<DWORD>(rem);
            SleepConditionVariableSRW(&cv, &lock, ms, 0);
        }
        release();
        return true;
    }
#else
    std::mutex mu;
    std::condition_variable cv;

    void acquire() { mu.lock(); }
    void release() { mu.unlock(); }
    void notify_all() { cv.notify_all(); }

    template <typename Pred>
    void wait(Pred pred) {
        std::unique_lock lock(mu);
        cv.wait(lock, pred);
    }

    template <typename Pred>
    bool wait_for(std::chrono::milliseconds timeout, Pred pred) {
        std::unique_lock lock(mu);
        return cv.wait_for(lock, timeout, pred);
    }
#endif
};

void test_non_blocking_enqueue_and_batching() {
    TestGate gate;
    bool block_writes = true;
    bool first_write_started = false;
    std::vector<std::string> batches;

    jizhu::PersistenceWorker worker(
        [](const jizhu::PersistenceWorker::StopFlag&) {
            return jizhu::PersistenceWorker::HistoryEntries{};
        },
        [&](const std::string& batch) {
            gate.acquire();
            if (!first_write_started) {
                first_write_started = true;
                gate.release();
                gate.notify_all();
                gate.wait([&] { return !block_writes; });
                gate.acquire();
            }
            batches.push_back(batch);
            gate.release();
            return true;
        });

    assert(jizhu::PersistenceWorker::active_workers() >= 1);

    auto t0 = std::chrono::steady_clock::now();
    assert(worker.enqueue("{\"id\":1}\n"));
    assert(gate.wait_for(1000ms, [&] { return first_write_started; }));

    // Regression check: enqueue must return immediately even while the appender is stalled.
    assert(worker.enqueue("{\"id\":2}\n"));
    assert(worker.enqueue("{\"id\":3}\n"));
    assert(worker.enqueue("{\"id\":4}\n"));
    auto elapsed = std::chrono::steady_clock::now() - t0;
    assert(elapsed < 500ms);

    // Flush with short timeout should return false while disk is blocked.
    assert(!worker.flush(20ms));

    // Unblock disk I/O and flush.
    gate.acquire();
    block_writes = false;
    gate.release();
    gate.notify_all();
    assert(worker.flush(1000ms));
    assert(worker.stop(1000ms));
    assert(jizhu::PersistenceWorker::active_workers() == 0);

    // Batch 0 had id:1; batch 1 must have drained id:2, id:3, id:4 in a single batch.
    assert(batches.size() == 2);
    assert(batches[0] == "{\"id\":1}\n");
    assert(batches[1] == "{\"id\":2}\n{\"id\":3}\n{\"id\":4}\n");
}

void test_bounded_queue_saturation() {
    TestGate gate;
    bool release_loader = false;

    jizhu::PersistenceWorker worker(
        [&](const jizhu::PersistenceWorker::StopFlag&) {
            gate.wait([&] { return release_loader; });
            return jizhu::PersistenceWorker::HistoryEntries{};
        },
        [](const std::string&) { return true; });

    // Worker is still in loader, so queue accepts up to default_max_queue (256) items.
    for (size_t i = 0; i < jizhu::PersistenceWorker::default_max_queue; ++i) {
        assert(worker.enqueue("{\"seq\":" + std::to_string(i) + "}\n"));
    }
    // Queue saturation must reject overflow immediately without blocking.
    assert(!worker.enqueue("{\"overflow\":true}\n"));

    gate.acquire();
    release_loader = true;
    gate.release();
    gate.notify_all();
    assert(worker.flush(1000ms));
    // Once drained, queue accepts new items again.
    assert(worker.enqueue("{\"after_drain\":true}\n"));
    assert(worker.stop(1000ms));
    assert(jizhu::PersistenceWorker::active_workers() == 0);
}

void test_write_failure_reported_and_preserves_in_memory_history() {
    std::atomic<int> write_attempts{0};
    std::atomic<int> error_callbacks{0};
    jizhu::PersistenceWorker worker(
        [](const jizhu::PersistenceWorker::StopFlag&) {
            return jizhu::PersistenceWorker::HistoryEntries{};
        },
        [&](const std::string&) -> bool {
            int attempt = ++write_attempts;
            if (attempt == 1) return false;
            throw std::runtime_error("simulated disk failure");
        },
        jizhu::PersistenceWorker::default_max_queue,
        [&] { ++error_callbacks; });

    jizhu::History history;
    // Simulates Editor::inserted(): remember() runs BEFORE enqueue().
    history.remember("jizhu", "记住");
    assert(worker.enqueue("{\"candidate\":\"记住\"}\n"));
    assert(worker.flush(1000ms));

    history.remember("jizhu", "记住");
    assert(worker.enqueue("{\"candidate\":\"记住\"}\n"));
    assert(worker.flush(1000ms));

    // In-memory personalization is immediately available despite disk failures.
    auto prediction = history.predict("jizhu");
    assert(prediction.exact.text == "记住");
    assert(prediction.exact.preferred);

    // Write failures must be reported, never silently dropped.
    assert(write_attempts.load() == 2);
    assert(worker.failed_writes() == 2);
    assert(error_callbacks.load() == 2);
    assert(worker.stop(1000ms));
    assert(jizhu::PersistenceWorker::active_workers() == 0);
}

void test_background_load_and_shared_versioned_history() {
    TestGate gate;
    bool allow_load = false;
    std::atomic<bool> load_ran_before_write{true};
    std::atomic<bool> load_finished{false};

    jizhu::PersistenceWorker worker(
        [&](const jizhu::PersistenceWorker::StopFlag&) {
            gate.wait([&] { return allow_load; });
            jizhu::PersistenceWorker::HistoryEntries entries;
            // Historical entries from disk (older).
            entries.emplace_back("jizhu", "机杼");
            entries.emplace_back("nihao", "你好");
            entries.emplace_back("nihao", "你好");
            load_finished.store(true, std::memory_order_release);
            return entries;
        },
        [&](const std::string&) {
            if (!load_finished.load(std::memory_order_acquire)) {
                load_ran_before_write.store(false, std::memory_order_release);
            }
            return true;
        });

    // Before load finishes, copy_loaded_history returns false without blocking,
    // and wait_for_history respects its bounded timeout.
    jizhu::PersistenceWorker::HistoryEntries restored;
    uint64_t editor1_version = 0;
    assert(!worker.copy_loaded_history(restored, editor1_version));
    assert(!worker.wait_for_history(15ms));

    // Editor 1 commits a newer entry in the current session before load completes.
    jizhu::History editor1;
    editor1.remember("jizhu", "记住");
    assert(worker.remember_history("jizhu", "记住") == 0);
    assert(worker.enqueue("{\"candidate\":\"记住\"}\n"));

    // Allow background load to complete.
    gate.acquire();
    allow_load = true;
    gate.release();
    gate.notify_all();

    assert(worker.wait_for_history(1000ms));
    assert(worker.copy_loaded_history(restored, editor1_version));
    assert(editor1_version == 1);
    editor1.replace(restored);

    // Calling copy_loaded_history again with up-to-date version is a lock-free no-op.
    assert(!worker.copy_loaded_history(restored, editor1_version));

    // Restored entry "nihao" -> "你好" (x2) is now available and preferred.
    auto nihao = editor1.predict("nihao");
    assert(nihao.exact.text == "你好" && nihao.exact.preferred);

    // Tie between older restored ("jizhu" -> "机杼", x1) and newer session ("jizhu" -> "记住", x1):
    // newer session commit must win AND must NOT be duplicated into preferred=true!
    auto jizhu_pred = editor1.predict("jizhu");
    assert(jizhu_pred.exact.text == "记住");
    assert(!jizhu_pred.exact.preferred);

    // Editor 1 commits "jizhu" -> "记住" a second time after load finished.
    editor1.remember("jizhu", "记住");
    uint64_t next_version = worker.remember_history("jizhu", "记住");
    assert(next_version == editor1_version + 1);
    editor1_version = next_version;

    // A second Editor sharing the same Runtime/worker immediately receives Editor 1's new commits!
    jizhu::History editor2;
    uint64_t editor2_version = 0;
    assert(worker.copy_loaded_history(restored, editor2_version));
    assert(editor2_version == editor1_version);
    editor2.replace(restored);
    auto editor2_pred = editor2.predict("jizhu");
    assert(editor2_pred.exact.text == "记住");
    assert(editor2_pred.exact.preferred);

    assert(worker.flush(1000ms));
    assert(load_ran_before_write.load());
    assert(worker.stop(1000ms));
    assert(jizhu::PersistenceWorker::active_workers() == 0);
}

void test_interruptible_loader_on_stop() {
    TestGate gate;
    bool loader_started = false;
    std::atomic<bool> loader_aborted{false};

    jizhu::PersistenceWorker worker(
        [&](const jizhu::PersistenceWorker::StopFlag& stop_requested) {
            gate.acquire();
            loader_started = true;
            gate.release();
            gate.notify_all();
            jizhu::PersistenceWorker::HistoryEntries entries;
            // Simulate a long 256 KiB parse loop checking stop_requested.
            for (int i = 0; i < 10000; ++i) {
                if (stop_requested.load(std::memory_order_acquire)) {
                    loader_aborted.store(true, std::memory_order_release);
                    return jizhu::PersistenceWorker::HistoryEntries{};
                }
                sleep_ms(1);
            }
            return entries;
        },
        [](const std::string&) { return true; });

    assert(gate.wait_for(1000ms, [&] { return loader_started; }));
    auto t0 = std::chrono::steady_clock::now();
    assert(worker.stop(500ms));
    auto elapsed = std::chrono::steady_clock::now() - t0;
    assert(loader_aborted.load());
    assert(elapsed < 250ms);
    assert(jizhu::PersistenceWorker::active_workers() == 0);
}

void test_prepend_and_replace_respect_capacity_and_validation() {
    jizhu::History history;
    // 5 newer commits in the current session.
    for (int i = 0; i < 5; ++i) history.remember("xin", "新词");

    // 250 older restored entries from disk (exceeds capacity 200) plus invalid entries.
    std::vector<std::pair<std::string, std::string>> older;
    older.emplace_back("oldest", "最老词");
    older.emplace_back("INVALID", "大写无效");
    older.emplace_back("same", "same");
    for (int i = 0; i < 249; ++i) older.emplace_back("jiu", "旧词");

    history.prepend(older);

    // The very oldest entry must have been evicted to fit capacity=200.
    assert(history.predict("oldest").exact.text.empty());
    assert(history.predict("same").exact.text.empty());
    // Recent older entries and all newer session commits must be preserved.
    assert(history.predict("jiu").exact.text == "旧词");
    assert(history.predict("xin").exact.text == "新词");
    assert(history.predict("xin").exact.preferred);

    // replace() also respects capacity=200 and validation.
    jizhu::History replaced;
    replaced.remember("stale", "旧残留");
    older.emplace_back("xin", "新词");
    older.emplace_back("xin", "新词");
    replaced.replace(older);
    assert(replaced.predict("stale").exact.text.empty());
    assert(replaced.predict("oldest").exact.text.empty());
    assert(replaced.predict("xin").exact.text == "新词");
    assert(replaced.predict("xin").exact.preferred);
}

void test_bounded_teardown_and_immediate_retired_state_release() {
    TestGate gate;
    bool unblock = false;
    bool entered = false;
    std::atomic<bool> state_released{false};

    struct ReleaseSentinel {
        std::atomic<bool>* flag;
        ~ReleaseSentinel() { flag->store(true, std::memory_order_release); }
    };
    auto sentinel = std::make_shared<ReleaseSentinel>(ReleaseSentinel{&state_released});

    {
        jizhu::PersistenceWorker worker(
            [](const jizhu::PersistenceWorker::StopFlag&) {
                return jizhu::PersistenceWorker::HistoryEntries{};
            },
            [&, sentinel](const std::string&) {
                gate.acquire();
                entered = true;
                gate.release();
                gate.notify_all();
                gate.wait([&] { return unblock; });
                return true;
            });
        sentinel.reset();

        assert(worker.enqueue("{\"hang\":true}\n"));
        assert(gate.wait_for(1000ms, [&] { return entered; }));

        auto t0 = std::chrono::steady_clock::now();
        bool stopped_cleanly = worker.stop(30ms);
        auto elapsed = std::chrono::steady_clock::now() - t0;
        assert(!stopped_cleanly);
        assert(elapsed < 500ms);
        // Regression check: active_workers() must remain >= 1 while the retired
        // thread is still running so DllCanUnloadNow() returns S_FALSE.
        assert(jizhu::PersistenceWorker::active_workers() >= 1);
    }

    // Release the hung worker and verify its State/closures are destroyed IMMEDIATELY
    // upon thread exit (even BEFORE active_workers() / reap_retired() is called!).
    gate.acquire();
    unblock = true;
    gate.release();
    gate.notify_all();

    auto deadline = std::chrono::steady_clock::now() + 1000ms;
    while (!state_released.load(std::memory_order_acquire)) {
        assert(std::chrono::steady_clock::now() < deadline);
        sleep_ms(2);
    }

    // Now reap the retired thread handle via active_workers().
    deadline = std::chrono::steady_clock::now() + 1000ms;
    while (jizhu::PersistenceWorker::active_workers() != 0) {
        assert(std::chrono::steady_clock::now() < deadline);
        sleep_ms(2);
    }
}

void test_single_stop_drains_pending_batch_without_prior_flush() {
    TestGate gate;
    bool loader_started = false;
    std::vector<std::string> batches;

    jizhu::PersistenceWorker worker(
        [&](const jizhu::PersistenceWorker::StopFlag& stop_requested) {
            gate.acquire();
            loader_started = true;
            gate.release();
            gate.notify_all();
            while (!stop_requested.load(std::memory_order_acquire)) {
                sleep_ms(1);
            }
            return jizhu::PersistenceWorker::HistoryEntries{};
        },
        [&](const std::string& batch) {
            batches.push_back(batch);
            return true;
        });

    assert(gate.wait_for(1000ms, [&] { return loader_started; }));
    assert(worker.enqueue("{\"id\":10}\n"));
    assert(worker.enqueue("{\"id\":11}\n"));

    // Calling stop() directly (without a preceding flush()) must abort the
    // loader, drain all pending queued writes in a single final batch, join
    // cleanly within one bounded timeout, and leave active_workers() == 0.
    assert(worker.stop(500ms));
    assert(jizhu::PersistenceWorker::active_workers() == 0);
    assert(batches.size() == 1);
    assert(batches[0] == "{\"id\":10}\n{\"id\":11}\n");
}

void test_reactivation_reloads_cross_process_history() {
    // Shared ledger backing simulating input-events.ndjson across two processes.
    jizhu::PersistenceWorker::HistoryEntries disk_ledger{
        {"nihao", "你好"},
    };
    auto loader = [&](const jizhu::PersistenceWorker::StopFlag&) {
        return disk_ledger;
    };

    // Process B first activation: loads initial ledger, commits a word, then
    // Deactivate() releases Runtime -> single bounded stop() flushes to disk.
    {
        jizhu::PersistenceWorker worker(
            loader,
            [&](const std::string& batch) {
                if (batch.find("记住") != std::string::npos) {
                    disk_ledger.emplace_back("jizhu", "记住");
                }
                return true;
            });
        assert(worker.wait_for_history(1000ms));
        assert(worker.enqueue("{\"candidate\":\"记住\"}\n"));
        assert(worker.stop(500ms));
        assert(jizhu::PersistenceWorker::active_workers() == 0);
    }

    // While Process B is deactivated, Process A confirms a new word twice.
    disk_ledger.emplace_back("jizhu", "机杼");
    disk_ledger.emplace_back("jizhu", "机杼");

    // Process B re-activates: fresh Runtime / PersistenceWorker reloads disk_ledger
    // and immediately sees Process A's new commits.
    {
        jizhu::PersistenceWorker worker(loader, [](const std::string&) { return true; });
        assert(worker.wait_for_history(1000ms));
        jizhu::PersistenceWorker::HistoryEntries restored;
        uint64_t version = 0;
        assert(worker.copy_loaded_history(restored, version));
        assert(version == 1);

        jizhu::History editor;
        editor.replace(restored);
        auto pred = editor.predict("jizhu");
        assert(pred.exact.text == "机杼");
        assert(pred.exact.preferred);
        assert(worker.stop(500ms));
        assert(jizhu::PersistenceWorker::active_workers() == 0);
    }
}

void test_transient_write_failure_retains_and_retries() {
    TestGate gate;
    std::atomic<int> attempts{0};
    std::atomic<int> error_callbacks{0};
    std::vector<std::string> written_batches;

    {
        jizhu::PersistenceWorker worker(
            [](const jizhu::PersistenceWorker::StopFlag&) {
                return jizhu::PersistenceWorker::HistoryEntries{};
            },
            [&](const std::string& batch) {
                int attempt = ++attempts;
                if (attempt == 1 || attempt == 3) return false;
                gate.acquire();
                written_batches.push_back(batch);
                gate.release();
                return true;
            },
            jizhu::PersistenceWorker::default_max_queue,
            [&] { ++error_callbacks; });

        // Attempt 1 fails transiently; line must be retained without busy-spinning.
        assert(worker.enqueue("{\"id\":1}\n"));
        assert(worker.flush(1000ms));
        assert(worker.failed_writes() == 1);
        assert(error_callbacks.load() == 1);
        sleep_ms(20);
        assert(attempts.load() == 1);

        // Next commit triggers retry: retained line 1 + new line 2 persisted in order.
        assert(worker.enqueue("{\"id\":2}\n"));
        assert(worker.flush(1000ms));
        assert(attempts.load() == 2);
        assert(worker.failed_writes() == 1);

        // Attempt 3 fails transiently; stop() performs one final retry and succeeds.
        assert(worker.enqueue("{\"id\":3}\n"));
        assert(worker.flush(1000ms));
        assert(attempts.load() == 3);
        assert(worker.failed_writes() == 2);

        assert(worker.stop(1000ms));
        assert(attempts.load() == 4);
        assert(jizhu::PersistenceWorker::active_workers() == 0);
    }

    assert(written_batches.size() == 2);
    assert(written_batches[0] == "{\"id\":1}\n{\"id\":2}\n");
    assert(written_batches[1] == "{\"id\":3}\n");

    // Verify retained failed items respect max_queue when newer items arrive concurrently.
    TestGate cap_gate;
    bool allow_fail = false;
    bool first_attempt_entered = false;
    std::atomic<int> cap_attempts{0};
    std::vector<std::string> cap_batches;
    {
        jizhu::PersistenceWorker worker(
            [](const jizhu::PersistenceWorker::StopFlag&) {
                return jizhu::PersistenceWorker::HistoryEntries{};
            },
            [&](const std::string& batch) {
                int attempt = ++cap_attempts;
                if (attempt == 1) {
                    cap_gate.acquire();
                    first_attempt_entered = true;
                    cap_gate.release();
                    cap_gate.notify_all();
                    cap_gate.wait([&] { return allow_fail; });
                    return false;
                }
                cap_batches.push_back(batch);
                return true;
            },
            2);

        assert(worker.enqueue("{\"k\":1}\n"));
        assert(cap_gate.wait_for(1000ms, [&] { return first_attempt_entered; }));
        // Queue is empty while attempt 1 is in flight; enqueue 2 newer items (filling max_queue=2).
        assert(worker.enqueue("{\"k\":2}\n"));
        assert(worker.enqueue("{\"k\":3}\n"));
        // Allow attempt 1 ({"k":1}) to fail; room is 0 so oldest failed item is dropped
        // while newer items 2 and 3 remain intact and are written on the next cycle.
        cap_gate.acquire();
        allow_fail = true;
        cap_gate.release();
        cap_gate.notify_all();

        assert(worker.flush(1000ms));
        assert(worker.stop(1000ms));
        assert(jizhu::PersistenceWorker::active_workers() == 0);
    }
    assert(cap_batches.size() == 1);
    assert(cap_batches[0] == "{\"k\":2}\n{\"k\":3}\n");
}

}  // namespace

int main() {
    test_non_blocking_enqueue_and_batching();
    test_bounded_queue_saturation();
    test_write_failure_reported_and_preserves_in_memory_history();
    test_background_load_and_shared_versioned_history();
    test_interruptible_loader_on_stop();
    test_prepend_and_replace_respect_capacity_and_validation();
    test_bounded_teardown_and_immediate_retired_state_release();
    test_single_stop_drains_pending_batch_without_prior_flush();
    test_reactivation_reloads_cross_process_history();
    test_transient_write_failure_retains_and_retries();
    std::cout << "All PersistenceWorker and History merge tests passed!\n";
    return 0;
}
