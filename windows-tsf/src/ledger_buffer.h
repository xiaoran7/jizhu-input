#pragma once

#include <cstddef>
#include <string>
#include <string_view>

namespace jizhu {

class LedgerBuffer {
public:
    static constexpr std::size_t kDefaultMaxLines = 16;
    static constexpr std::size_t kDefaultMaxBytes = 8 * 1024;
    static constexpr std::size_t kDefaultHardCapBytes = 64 * 1024;

    explicit LedgerBuffer(std::size_t max_lines = kDefaultMaxLines,
                          std::size_t max_bytes = kDefaultMaxBytes,
                          std::size_t hard_cap_bytes = kDefaultHardCapBytes)
        : max_lines_(max_lines ? max_lines : 1),
          max_bytes_(max_bytes ? max_bytes : 1),
          hard_cap_bytes_(hard_cap_bytes < max_bytes_ ? max_bytes_ : hard_cap_bytes) {}

    template <typename Writer>
    bool append(std::string_view line, Writer&& writer) {
        if (line.empty()) return true;
        bool ok = true;
        bool flush_failed = false;
        if (line.size() > hard_cap_bytes_) {
            if (!buffer_.empty()) ok = flush(writer);
            return false;
        }
        if (!buffer_.empty() && buffer_.size() + line.size() > hard_cap_bytes_) {
            ok = flush(writer);
            if (!ok) {
                flush_failed = true;
                evictOldestToFit(line.size());
            }
        }
        buffer_.append(line.data(), line.size());
        ++pending_lines_;
        if (!flush_failed && (pending_lines_ >= max_lines_ || buffer_.size() >= max_bytes_)) {
            ok = flush(writer) && ok;
        }
        return ok;
    }

    template <typename Writer>
    bool flush(Writer&& writer) {
        if (buffer_.empty()) return true;
        const bool ok = writer(std::string_view(buffer_));
        if (ok) {
            buffer_.clear();
            pending_lines_ = 0;
        }
        return ok;
    }

    bool hasPending() const { return !buffer_.empty(); }
    std::size_t pendingLines() const { return pending_lines_; }
    std::size_t pendingBytes() const { return buffer_.size(); }

private:
    void evictOldestToFit(std::size_t incoming_bytes) {
        while (!buffer_.empty() && buffer_.size() + incoming_bytes > hard_cap_bytes_) {
            const auto nl = buffer_.find('\n');
            if (nl == std::string::npos || nl + 1 >= buffer_.size()) {
                buffer_.clear();
                pending_lines_ = 0;
                return;
            }
            buffer_.erase(0, nl + 1);
            if (pending_lines_ > 0) --pending_lines_;
        }
    }

    std::size_t max_lines_;
    std::size_t max_bytes_;
    std::size_t hard_cap_bytes_;
    std::string buffer_;
    std::size_t pending_lines_ = 0;
};

}  // namespace jizhu
