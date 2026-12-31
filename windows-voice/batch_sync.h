#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace jizhu::voice {

inline constexpr std::size_t kMaxBatchItems = 50;
inline constexpr std::size_t kMaxBatchBytes = 512 * 1024;
inline constexpr std::size_t kBatchWrapperOverheadBytes = 32;

class BatchSizer {
public:
    explicit BatchSizer(std::size_t maxItems = kMaxBatchItems,
                        std::size_t maxBytes = kMaxBatchBytes)
        : maxItems_(maxItems > 0 ? maxItems : 1),
          maxBytes_(maxBytes > 0 ? maxBytes : 1) {}

    bool wouldExceed(std::size_t itemBytes) const {
        if (count_ >= maxItems_) return true;
        return count_ > 0 && bytes_ + itemBytes + 1 > maxBytes_;
    }

    void add(std::size_t itemBytes) {
        ++count_;
        bytes_ += itemBytes + 1;
    }

    void reset() {
        count_ = 0;
        bytes_ = kBatchWrapperOverheadBytes;
    }

    bool empty() const { return count_ == 0; }
    bool full() const { return count_ >= maxItems_; }
    std::size_t count() const { return count_; }
    std::size_t bytes() const { return bytes_; }

private:
    std::size_t maxItems_;
    std::size_t maxBytes_;
    std::size_t count_ = 0;
    std::size_t bytes_ = kBatchWrapperOverheadBytes;
};

struct BufferedContiguousLine {
    std::string line;
    std::uint64_t nextOffset = 0;
    bool isItem = false;
    std::size_t itemIndex = 0;
};

}  // namespace jizhu::voice
