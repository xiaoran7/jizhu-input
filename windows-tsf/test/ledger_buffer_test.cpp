#include "ledger_buffer.h"

#include <cassert>
#include <iostream>
#include <string>
#include <vector>

namespace {

void testLineThresholdBatching() {
    jizhu::LedgerBuffer buffer;
    int writes = 0;
    std::vector<std::string> batches;
    auto writer = [&](std::string_view data) {
        ++writes;
        batches.emplace_back(data);
        return true;
    };

    // 15 commits remain buffered in memory with zero writer calls.
    for (int i = 0; i < 15; ++i) {
        assert(buffer.append("{\"n\":" + std::to_string(i) + "}\n", writer));
        assert(writes == 0);
        assert(buffer.hasPending());
        assert(buffer.pendingLines() == static_cast<std::size_t>(i + 1));
    }

    // 16th commit flushes all 16 lines in a single write call.
    assert(buffer.append("{\"n\":15}\n", writer));
    assert(writes == 1);
    assert(!buffer.hasPending());
    assert(buffer.pendingLines() == 0);
    assert(buffer.pendingBytes() == 0);
    assert(batches.size() == 1);
    std::size_t lineCount = 0;
    for (char ch : batches[0]) {
        if (ch == '\n') ++lineCount;
    }
    assert(lineCount == 16);

    // Flushing an empty buffer is a no-op.
    assert(buffer.flush(writer));
    assert(writes == 1);
}

void testByteThresholdBatching() {
    jizhu::LedgerBuffer buffer(16, 128, 1024);
    int writes = 0;
    std::string flushed;
    auto writer = [&](std::string_view data) {
        ++writes;
        flushed.append(data);
        return true;
    };

    const std::string line(70, 'a');
    assert(buffer.append(line, writer));
    assert(writes == 0);
    assert(buffer.pendingBytes() == 70);

    // Second 70-byte line crosses the 128-byte threshold and flushes both lines.
    assert(buffer.append(line, writer));
    assert(writes == 1);
    assert(!buffer.hasPending());
    assert(flushed.size() == 140);
}

void testExplicitFlushAndHundredCommits() {
    jizhu::LedgerBuffer buffer;
    int writes = 0;
    std::size_t totalLines = 0;
    auto writer = [&](std::string_view data) {
        ++writes;
        for (char ch : data) {
            if (ch == '\n') ++totalLines;
        }
        return true;
    };

    for (int i = 0; i < 100; ++i) {
        assert(buffer.append("{\"event_type\":\"candidate_accepted\",\"i\":" + std::to_string(i) + "}\n", writer));
    }
    // 100 / 16 = 6 automatic flushes, 4 lines remaining in memory.
    assert(writes == 6);
    assert(totalLines == 96);
    assert(buffer.pendingLines() == 4);

    // Deactivate / idle timer / destructor flush writes remaining 4 lines in 1 call.
    assert(buffer.flush(writer));
    assert(writes == 7);
    assert(totalLines == 100);
    assert(!buffer.hasPending());
}

void testFailedFlushRetainsAndRetries() {
    jizhu::LedgerBuffer buffer(4, 1024, 4096);
    int writes = 0;
    bool shouldFail = true;
    std::string persisted;
    auto writer = [&](std::string_view data) {
        ++writes;
        if (shouldFail) return false;
        persisted.append(data);
        return true;
    };

    for (int i = 0; i < 3; ++i) {
        assert(buffer.append("line" + std::to_string(i) + "\n", writer));
    }
    assert(writes == 0);
    // 4th line triggers flush, which fails transiently: buffered lines are retained for retry.
    assert(!buffer.append("line3\n", writer));
    assert(writes == 1);
    assert(buffer.hasPending());
    assert(buffer.pendingLines() == 4);

    // Once the transient lock clears, the next flush persists all retained lines with zero loss.
    shouldFail = false;
    assert(buffer.flush(writer));
    assert(writes == 2);
    assert(!buffer.hasPending());
    assert(buffer.pendingLines() == 0);
    assert(buffer.pendingBytes() == 0);
    assert(persisted == "line0\nline1\nline2\nline3\n");
}

void testPersistentFailureEvictsOldestAtHardCap() {
    jizhu::LedgerBuffer buffer(16, 24, 24);
    int writes = 0;
    bool shouldFail = true;
    std::string persisted;
    auto writer = [&](std::string_view data) {
        ++writes;
        if (shouldFail) return false;
        persisted.append(data);
        return true;
    };

    // Each line is 6 bytes ("l0000\n"). First 3 lines stay below the 24-byte threshold.
    assert(buffer.append("l0001\n", writer));
    assert(buffer.append("l0002\n", writer));
    assert(buffer.append("l0003\n", writer));
    assert(writes == 0);
    // 4th line hits the 24-byte threshold, flush fails transiently, and all 4 lines are retained.
    assert(!buffer.append("l0004\n", writer));
    assert(writes == 1);
    assert(buffer.pendingLines() == 4);
    assert(buffer.pendingBytes() == 24);

    // 5th line exceeds hard_cap_bytes_: flush is attempted once, fails, and oldest line is evicted.
    assert(!buffer.append("l0005\n", writer));
    assert(writes == 2);
    assert(buffer.pendingLines() == 4);
    assert(buffer.pendingBytes() == 24);

    shouldFail = false;
    assert(buffer.flush(writer));
    assert(persisted == "l0002\nl0003\nl0004\nl0005\n");
}

void testHardCapEnforced() {
    jizhu::LedgerBuffer buffer(16, 128, 256);
    int writes = 0;
    std::string written;
    auto writer = [&](std::string_view data) {
        ++writes;
        written.append(data);
        return true;
    };

    assert(buffer.append("small\n", writer));
    assert(writes == 0);

    // A line exceeding hard_cap_bytes flushes prior buffered lines and is rejected.
    const std::string huge(300, 'x');
    assert(!buffer.append(huge, writer));
    assert(writes == 1);
    assert(written == "small\n");
    assert(!buffer.hasPending());
}

}  // namespace

int main() {
    testLineThresholdBatching();
    testByteThresholdBatching();
    testExplicitFlushAndHundredCommits();
    testFailedFlushRetainsAndRetries();
    testPersistentFailureEvictsOldestAtHardCap();
    testHardCapEnforced();
    std::cout << "LedgerBuffer batching, threshold, flush, retry, and cap tests passed\n";
    return 0;
}
