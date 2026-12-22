#include "persistence.h"
#include "prediction.h"

#include <atomic>
#include <cassert>
#include <chrono>
#include <condition_variable>
#include <iostream>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

using namespace std::chrono_literals;

namespace {

void test_non_blocking_enqueue_and_batching() {
    std::mutex mu;
    std::condition_variable cv;
    bool block_writes = true;
    bool write_started = false;
    std::vector<std::string> batches;

    jizhu::PersistenceWorker worker(
        [] { return jizhu::PersistenceWorker::HistoryEntries{}; },
        [&](const std::string& batch) {
            std::unique_lock lock(mu);
            write_started = true;
            cv.notify_all();
            cv.wait(lock, [&] { return !block_writes; });
            batches.push_back(batch);
            return true;
        });

    auto t0 = std::chrono::steady_clock::now();
    assert(worker.enqueue("{\"id\":1}\n"));
    {
        std::unique_lock lock(mu);
        assert(cv.wait_for(lock, 1000ms, [&] { return write_started; }));
    }
    // Enqueue several more lines while the first write is blocked on disk.
    assert(worker.enqueue("{\"id\":2}\n"));
    assert(worker.enqueue("{\"id\":3}\n"));
    assert(worker.enqueue("{\"id\":4}\n"));
    auto elapsed = std::chrono::steady_clock::now() - t0;
    // Enqueue must return immediately without waiting for blocked disk I/O.
    assert(elapsed < 500ms);

    // Flush with short timeout should return false while disk is blocked.
    assert(!worker.flush(20ms));

    // Unblock disk I/O and flush.
    {
        std::lock_guard lock(mu);
        block_writes = false;
    }
    cv.notify_all();
    assert(worker.flush(1000ms));
    assert(worker.stop(1000ms));
    assert(jizhu::PersistenceWorker::active_workers() == 0);

    // Batch 0 had id:1; batch 1 should have batched id:2, id:3, id:4 together.
    assert(batches.size() == 2);
    assert(batches[0] == "{\"id\":1}\n");
    assert(batches[1] == "{\"id\":2}\n{\"id\":3}\n{\"id\":4}\n");
}

void test_bounded_queue_cap() {
    std::mutex mu;
    std::condition_variable cv;
    bool release_loader = false;

    jizhu::PersistenceWorker worker(
        [&] {
            std::unique_lock lock(mu);
            cv.wait(lock, [&] { return release_loader; });
            return jizhu::PersistenceWorker::HistoryEntries{};
        },
        [](const std::string&) { return true; },
        /*max_queue=*/4);

    // Worker is still in loader, so queue holds up to 4 items.
    assert(worker.enqueue("a\n"));
    assert(worker.enqueue("b\n"));
    assert(worker.enqueue("c\n"));
    assert(worker.enqueue("d\n"));
    assert(!worker.enqueue("e\n"));  // Bounded cap rejects overflow.

    {
        std::lock_guard lock(mu);
        release_loader = true;
    }
    cv.notify_all();
    assert(worker.flush(1000ms));
    // Once drained, queue accepts new items again.
    assert(worker.enqueue("f\n"));
    assert(worker.stop(1000ms));
    assert(jizhu::PersistenceWorker::active_workers() == 0);
}

void test_disk_failure_preserves_in_memory_history() {
    std::atomic<int> write_attempts{0};
    jizhu::PersistenceWorker worker(
        [] { return jizhu::PersistenceWorker::HistoryEntries{}; },
        [&](const std::string&) {
            ++write_attempts;
            return false;  // Simulate persistent disk write failure.
        });

    jizhu::History history;
    // Simulates Editor::inserted(): remember() runs BEFORE enqueue().
    history.remember("jizhu", "记住");
    assert(worker.enqueue("{\"candidate\":\"记住\"}\n"));
    history.remember("jizhu", "记住");
    assert(worker.enqueue("{\"candidate\":\"记住\"}\n"));

    // In-memory personalization is immediately available even before/despite disk failure.
    auto prediction = history.predict("jizhu");
    assert(prediction.exact.text == "记住");
    assert(prediction.exact.preferred);

    assert(worker.flush(1000ms));
    assert(write_attempts.load() >= 1);
    assert(worker.stop(1000ms));
}

void test_background_load_and_merge_ordering() {
    std::mutex mu;
    std::condition_variable cv;
    bool allow_load = false;
    std::atomic<bool> load_ran_before_write{true};
    std::atomic<bool> load_finished{false};

    jizhu::PersistenceWorker worker(
        [&] {
            std::unique_lock lock(mu);
            cv.wait(lock, [&] { return allow_load; });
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

    // Before load finishes, copy_loaded_history returns false without blocking.
    jizhu::PersistenceWorker::HistoryEntries restored;
    assert(!worker.copy_loaded_history(restored));

    // User commits a newer entry in the current session before load completes.
    jizhu::History history;
    history.remember("jizhu", "记住");
    assert(worker.enqueue("{\"candidate\":\"记住\"}\n"));

    // Allow background load to complete.
    {
        std::lock_guard lock(mu);
        allow_load = true;
    }
    cv.notify_all();

    auto deadline = std::chrono::steady_clock::now() + 1000ms;
    while (!worker.copy_loaded_history(restored)) {
        assert(std::chrono::steady_clock::now() < deadline);
        std::this_thread::sleep_for(2ms);
    }

    // Merge restored entries ahead of newer session commits.
    history.prepend(restored);

    // Restored entry "nihao" -> "你好" (x2) is now available and preferred.
    auto nihao = history.predict("nihao");
    assert(nihao.exact.text == "你好" && nihao.exact.preferred);

    // Tie between older restored ("jizhu" -> "机杼", x1) and newer session ("jizhu" -> "记住", x1):
    // newer session commit MUST win because restored entries were prepended ahead of it!
    auto jizhu_pred = history.predict("jizhu");
    assert(jizhu_pred.exact.text == "记住");

    assert(worker.flush(1000ms));
    assert(load_ran_before_write.load());
    assert(worker.stop(1000ms));
}

void test_prepend_respects_capacity_and_preserves_newer_commits() {
    jizhu::History history;
    // 5 newer commits in the current session.
    for (int i = 0; i < 5; ++i) history.remember("xin", "新词");

    // 250 older restored entries from disk (exceeds capacity 200).
    std::vector<std::pair<std::string, std::string>> older;
    older.emplace_back("oldest", "最老词");
    for (int i = 0; i < 249; ++i) older.emplace_back("jiu", "旧词");

    history.prepend(older);

    // The very oldest entry must have been evicted to fit capacity=200.
    assert(history.predict("oldest").exact.text.empty());
    // Recent older entries and all newer session commits must be preserved.
    assert(history.predict("jiu").exact.text == "旧词");
    assert(history.predict("xin").exact.text == "新词");
    assert(history.predict("xin").exact.preferred);
}

void test_bounded_teardown_when_disk_hangs() {
    std::mutex mu;
    std::condition_variable cv;
    bool unblock = false;
    bool entered = false;

    {
        jizhu::PersistenceWorker worker(
            [] { return jizhu::PersistenceWorker::HistoryEntries{}; },
            [&](const std::string&) {
                std::unique_lock lock(mu);
                entered = true;
                cv.notify_all();
                cv.wait(lock, [&] { return unblock; });
                return true;
            });

        assert(worker.enqueue("{\"hang\":true}\n"));
        {
            std::unique_lock lock(mu);
            assert(cv.wait_for(lock, 1000ms, [&] { return entered; }));
        }

        auto t0 = std::chrono::steady_clock::now();
        bool stopped_cleanly = worker.stop(30ms);
        auto elapsed = std::chrono::steady_clock::now() - t0;
        assert(!stopped_cleanly);
        assert(elapsed < 500ms);
        // Detached worker is still active so DllCanUnloadNow would return S_FALSE.
        assert(jizhu::PersistenceWorker::active_workers() >= 1);
    }

    // Release the hung worker and verify active_workers returns to 0 cleanly without UAF.
    {
        std::lock_guard lock(mu);
        unblock = true;
    }
    cv.notify_all();
    auto deadline = std::chrono::steady_clock::now() + 1000ms;
    while (jizhu::PersistenceWorker::active_workers() != 0) {
        assert(std::chrono::steady_clock::now() < deadline);
        std::this_thread::sleep_for(2ms);
    }
}

}  // namespace

int main() {
    test_non_blocking_enqueue_and_batching();
    test_bounded_queue_cap();
    test_disk_failure_preserves_in_memory_history();
    test_background_load_and_merge_ordering();
    test_prepend_respects_capacity_and_preserves_newer_commits();
    test_bounded_teardown_when_disk_hangs();
    std::cout << "All PersistenceWorker and History merge tests passed!\n";
    return 0;
}
