#include "../../windows-voice/batch_sync.h"

#include <cassert>
#include <cstdint>
#include <iostream>
#include <string>
#include <unordered_set>
#include <vector>

namespace {

enum class Outcome { delivered, retry, denied, rejected };

struct SimulatedLine {
    std::string raw;
    std::uint64_t nextOffset = 0;
    bool malformed = false;
    bool skipped = false;
    std::string id;
    std::size_t payloadBytes = 0;
};

struct SimulationResult {
    Outcome outcome = Outcome::delivered;
    std::uint64_t contiguousOffset = 0;
    std::size_t batchRequests = 0;
    std::size_t singleRequests = 0;
    std::size_t receiptFlushes = 0;
    std::vector<std::string> deliveredIds;
    bool batchSupported = true;
};

template <typename BatchFn, typename SingleFn>
SimulationResult runBatchDrain(const std::vector<SimulatedLine>& lines,
                               bool initialBatchSupported,
                               std::size_t maxItems,
                               std::size_t maxBytes,
                               BatchFn&& sendBatch,
                               SingleFn&& sendSingle) {
    SimulationResult sim;
    sim.batchSupported = initialBatchSupported;
    bool contiguous = true;
    std::unordered_set<std::string> delivered;
    jizhu::voice::BatchSizer sizer(maxItems, maxBytes);
    std::vector<SimulatedLine> batch;
    std::unordered_set<std::string> batchIds;
    std::vector<jizhu::voice::BufferedContiguousLine> buffered;

    auto advance = [&](std::uint64_t nextOffset) {
        if (!contiguous) return;
        sim.contiguousOffset = nextOffset;
    };

    auto clearBatch = [&]() {
        batch.clear();
        batchIds.clear();
        buffered.clear();
        sizer.reset();
    };

    auto sendIndividually = [&]() -> Outcome {
        auto sendOne = [&](const SimulatedLine& item, bool canAdvance, std::uint64_t nextOffset) -> Outcome {
            sim.singleRequests++;
            Outcome r = sendSingle(item.id);
            if (r == Outcome::denied || r == Outcome::retry) return r;
            if (r == Outcome::delivered) {
                sim.receiptFlushes++;
                sim.deliveredIds.push_back(item.id);
                delivered.insert(item.id);
                if (canAdvance) advance(nextOffset);
            } else {
                sim.outcome = Outcome::rejected;
                contiguous = false;
            }
            return Outcome::delivered;
        };

        if (contiguous) {
            for (const auto& entry : buffered) {
                if (!entry.isItem) {
                    advance(entry.nextOffset);
                    continue;
                }
                Outcome r = sendOne(batch[entry.itemIndex], true, entry.nextOffset);
                if (r == Outcome::denied || r == Outcome::retry) {
                    clearBatch();
                    return r;
                }
            }
        } else {
            for (const auto& item : batch) {
                Outcome r = sendOne(item, false, item.nextOffset);
                if (r == Outcome::denied || r == Outcome::retry) {
                    clearBatch();
                    return r;
                }
            }
        }
        clearBatch();
        return Outcome::delivered;
    };

    auto flushBatch = [&]() -> Outcome {
        if (batch.empty()) return Outcome::delivered;
        if (!sim.batchSupported) return sendIndividually();

        std::vector<std::string> ids;
        ids.reserve(batch.size());
        for (const auto& item : batch) ids.push_back(item.id);

        sim.batchRequests++;
        bool fallback404 = false;
        Outcome r = sendBatch(ids, fallback404);
        if (fallback404) {
            sim.batchSupported = false;
            return sendIndividually();
        }
        if (r == Outcome::denied || r == Outcome::retry) {
            return r;
        }
        if (r == Outcome::delivered) {
            sim.receiptFlushes++;
            for (const auto& id : ids) {
                sim.deliveredIds.push_back(id);
                delivered.insert(id);
            }
            if (contiguous) {
                for (const auto& entry : buffered) advance(entry.nextOffset);
            }
            clearBatch();
            return Outcome::delivered;
        }
        if (batch.size() > 1) return sendIndividually();
        sim.outcome = Outcome::rejected;
        contiguous = false;
        clearBatch();
        return Outcome::delivered;
    };

    for (const auto& line : lines) {
        if (line.malformed) {
            Outcome flushRes = flushBatch();
            if (flushRes == Outcome::denied || flushRes == Outcome::retry) {
                sim.outcome = flushRes;
                return sim;
            }
            sim.outcome = Outcome::rejected;
            contiguous = false;
            continue;
        }
        if (line.skipped || delivered.contains(line.id) || batchIds.contains(line.id)) {
            if (batch.empty()) {
                advance(line.nextOffset);
            } else if (contiguous) {
                buffered.push_back({line.raw, line.nextOffset, false, 0});
            }
            continue;
        }
        if (sizer.wouldExceed(line.payloadBytes)) {
            Outcome flushRes = flushBatch();
            if (flushRes == Outcome::denied || flushRes == Outcome::retry) {
                sim.outcome = flushRes;
                return sim;
            }
        }
        const std::size_t idx = batch.size();
        batch.push_back(line);
        batchIds.insert(line.id);
        sizer.add(line.payloadBytes);
        if (contiguous) {
            buffered.push_back({line.raw, line.nextOffset, true, idx});
        }
        if (!sim.batchSupported || sizer.full()) {
            Outcome flushRes = flushBatch();
            if (flushRes == Outcome::denied || flushRes == Outcome::retry) {
                sim.outcome = flushRes;
                return sim;
            }
        }
    }

    Outcome tailRes = flushBatch();
    if (tailRes == Outcome::denied || tailRes == Outcome::retry) {
        sim.outcome = tailRes;
        return sim;
    }
    return sim;
}

void test200EventsDrainIn4BatchesAnd4ReceiptFlushes() {
    std::vector<SimulatedLine> lines;
    std::uint64_t offset = 0;
    for (int i = 0; i < 200; ++i) {
        offset += 100;
        lines.push_back({"line", offset, false, false, "ev-" + std::to_string(i), 100});
    }
    auto sim = runBatchDrain(
        lines, true, jizhu::voice::kMaxBatchItems, jizhu::voice::kMaxBatchBytes,
        [](const std::vector<std::string>& ids, bool&) {
            assert(ids.size() == 50);
            return Outcome::delivered;
        },
        [](const std::string&) {
            assert(false && "single endpoint should not be called");
            return Outcome::delivered;
        });
    assert(sim.outcome == Outcome::delivered);
    assert(sim.batchRequests == 4);
    assert(sim.singleRequests == 0);
    assert(sim.receiptFlushes == 4);
    assert(sim.deliveredIds.size() == 200);
    assert(sim.contiguousOffset == offset);
}

void testByteSizeCapSplitsBatchAndAllowsSingleOversizedItem() {
    jizhu::voice::BatchSizer sizer(50, 500);
    assert(!sizer.wouldExceed(600));
    sizer.add(600);
    assert(sizer.count() == 1);
    assert(sizer.wouldExceed(10));
    sizer.reset();

    std::vector<SimulatedLine> lines = {
        {"a", 100, false, false, "ev-1", 200},
        {"b", 200, false, false, "ev-2", 200},
        {"c", 300, false, false, "ev-3", 200},
    };
    auto sim = runBatchDrain(
        lines, true, 50, 450,
        [](const std::vector<std::string>& ids, bool&) {
            assert(ids.size() <= 2);
            return Outcome::delivered;
        },
        [](const std::string&) { return Outcome::delivered; });
    assert(sim.outcome == Outcome::delivered);
    assert(sim.batchRequests == 2);
    assert(sim.receiptFlushes == 2);
    assert(sim.deliveredIds.size() == 3);
    assert(sim.contiguousOffset == 300);
}

void testHttp404FallbackDeliversAllEventsWithoutDuplicates() {
    std::vector<SimulatedLine> lines = {
        {"a", 50, false, false, "ev-1", 50},
        {"b", 100, false, false, "ev-2", 50},
        {"c", 150, false, false, "ev-3", 50},
    };
    auto sim = runBatchDrain(
        lines, true, 50, 512 * 1024,
        [](const std::vector<std::string>&, bool& fallback404) {
            fallback404 = true;
            return Outcome::rejected;
        },
        [](const std::string&) { return Outcome::delivered; });
    assert(sim.outcome == Outcome::delivered);
    assert(!sim.batchSupported);
    assert(sim.batchRequests == 1);
    assert(sim.singleRequests == 3);
    assert(sim.deliveredIds.size() == 3);
    assert(sim.contiguousOffset == 150);
}

void testMalformedAndRejectedLinesPinContiguousCheckpoint() {
    // Valid line (100), skipped line (150), malformed line (200), valid line after (300).
    std::vector<SimulatedLine> lines = {
        {"ok1", 100, false, false, "ev-1", 50},
        {"skip", 150, false, true, "skip-1", 50},
        {"bad", 200, true, false, "", 0},
        {"ok2", 300, false, false, "ev-2", 50},
    };
    auto sim = runBatchDrain(
        lines, true, 50, 512 * 1024,
        [](const std::vector<std::string>&, bool&) { return Outcome::delivered; },
        [](const std::string&) { return Outcome::delivered; });
    assert(sim.outcome == Outcome::rejected);
    assert(sim.contiguousOffset == 150);
    assert(sim.deliveredIds.size() == 2);
    assert(sim.deliveredIds[0] == "ev-1");
    assert(sim.deliveredIds[1] == "ev-2");

    // Multi-item batch where second item is rejected by server: isolates bad item,
    // pins checkpoint after first valid item (100), and still delivers third valid item.
    std::vector<SimulatedLine> conflictLines = {
        {"ok1", 100, false, false, "ev-1", 50},
        {"conflict", 200, false, false, "ev-bad", 50},
        {"ok3", 300, false, false, "ev-3", 50},
    };
    auto sim2 = runBatchDrain(
        conflictLines, true, 50, 512 * 1024,
        [](const std::vector<std::string>&, bool&) { return Outcome::rejected; },
        [](const std::string& id) { return id == "ev-bad" ? Outcome::rejected : Outcome::delivered; });
    assert(sim2.outcome == Outcome::rejected);
    assert(sim2.contiguousOffset == 100);
    assert(sim2.deliveredIds.size() == 2);
    assert(sim2.deliveredIds[0] == "ev-1");
    assert(sim2.deliveredIds[1] == "ev-3");
}

void testRetryDoesNotAdvanceCheckpointPastUnacknowledgedBatch() {
    std::vector<SimulatedLine> lines = {
        {"ok1", 100, false, false, "ev-1", 50},
        {"ok2", 200, false, false, "ev-2", 50},
    };
    auto sim = runBatchDrain(
        lines, true, 50, 512 * 1024,
        [](const std::vector<std::string>&, bool&) { return Outcome::retry; },
        [](const std::string&) { return Outcome::delivered; });
    assert(sim.outcome == Outcome::retry);
    assert(sim.contiguousOffset == 0);
    assert(sim.deliveredIds.empty());
    assert(sim.receiptFlushes == 0);
}

}  // namespace

int main() {
    test200EventsDrainIn4BatchesAnd4ReceiptFlushes();
    testByteSizeCapSplitsBatchAndAllowsSingleOversizedItem();
    testHttp404FallbackDeliversAllEventsWithoutDuplicates();
    testMalformedAndRejectedLinesPinContiguousCheckpoint();
    testRetryDoesNotAdvanceCheckpointPastUnacknowledgedBatch();
    std::cout << "batch_sync_test passed\n";
    return 0;
}
