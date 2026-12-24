#pragma once

#include <jizhu_english.h>
#include <algorithm>
#include <array>
#include <charconv>
#include <deque>
#include <filesystem>
#include <fstream>
#include <unordered_map>
#include <string>
#include <string_view>
#include <vector>

namespace jizhu {

struct Suggestion {
    std::string text;
    std::string kind;
    std::string spelling;
    bool preferred = false;
};

inline bool oneEdit(std::string_view a, std::string_view b) {
    if (a.size() > b.size()) std::swap(a, b);
    if (b.size() > a.size() + 1 || a == b) return false;
    size_t i = 0;
    while (i < a.size() && a[i] == b[i]) ++i;
    if (a.size() != b.size()) return a.substr(i) == b.substr(i + 1);
    if (a.substr(i + 1) == b.substr(i + 1)) return true;
    return i + 1 < a.size() && a[i] == b[i + 1] && a[i + 1] == b[i] &&
           a.substr(i + 2) == b.substr(i + 2);
}

struct Prediction {
    Suggestion exact;
    Suggestion alternative;
};

class History {
public:
    static constexpr int capacity = 200;

    static bool valid(const std::string& spelling, const std::string& text) {
        return !spelling.empty() && spelling.size() <= 64 && !text.empty() && text.size() <= 256 &&
               spelling.find_first_not_of("abcdefghijklmnopqrstuvwxyz'") == std::string::npos &&
               text != spelling;
    }

    void remember(const std::string& spelling, const std::string& text) {
        if (!valid(spelling, text)) return;
        entries_.emplace_back(spelling, text);
        if (entries_.size() > capacity) entries_.pop_front();
    }

    void prepend(const std::vector<std::pair<std::string, std::string>>& earlier) {
        if (earlier.empty() || entries_.size() >= capacity) return;
        const size_t room = capacity - entries_.size();
        std::deque<std::pair<std::string, std::string>> merged;
        for (auto it = earlier.rbegin(); it != earlier.rend() && merged.size() < room; ++it) {
            if (valid(it->first, it->second)) merged.emplace_front(it->first, it->second);
        }
        for (auto& entry : entries_) merged.push_back(std::move(entry));
        entries_ = std::move(merged);
    }

    void replace(const std::vector<std::pair<std::string, std::string>>& entries) {
        entries_.clear();
        for (auto it = entries.rbegin(); it != entries.rend() && entries_.size() < capacity; ++it) {
            if (valid(it->first, it->second)) entries_.emplace_front(it->first, it->second);
        }
    }

    Prediction predict(const std::string& input) const {
        if (input.size() < 2 || input.size() > 64) return {};
        struct EntryCount {
            std::string_view code;
            std::string_view text;
            int count;
        };
        std::array<EntryCount, capacity> counts;
        size_t uniqueCount = 0;
        int exactCount = 0;
        int alternativeScore = 0;
        Prediction result;
        for (const auto& entry : entries_) {
            const auto& [code, text] = entry;
            if (input.size() == code.size() + 1 && input.compare(0, code.size(), code) == 0 &&
                input.back() != code.back()) continue;
            bool exact = code == input;
            bool prefix = !exact && code.compare(0, input.size(), input) == 0;
            if (!exact && !prefix && (input.size() < 4 || !oneEdit(input, code))) continue;
            // Keep a longer completion visible even when the short word is familiar.
            int count = 0;
            for (size_t i = 0; i < uniqueCount; ++i) {
                if (counts[i].code == code && counts[i].text == text) {
                    count = ++counts[i].count;
                    break;
                }
            }
            if (!count) {
                count = 1;
                if (uniqueCount < static_cast<size_t>(capacity)) {
                    counts[uniqueCount++] = {code, text, 1};
                }
            }
            if (exact) {
                if (count < exactCount) continue;
                exactCount = count;
                result.exact = {text, "personal", code, count >= 2};
                continue;
            }
            int score = count + (prefix ? capacity : 0);
            if (score >= alternativeScore) {
                alternativeScore = score;
                result.alternative = {text, prefix ? "completion" : "correction", code};
            }
        }
        return result;
    }
private:
    std::deque<std::pair<std::string, std::string>> entries_;
};

inline bool fullSyllables(std::string_view preedit) {
    while (!preedit.empty()) {
        auto end = preedit.find_first_of(" '");
        if (preedit.substr(0, end).find_first_of("aeiouv") == std::string_view::npos) return false;
        if (end == std::string_view::npos) break;
        preedit.remove_prefix(end + 1);
    }
    return true;
}

// Requires `words` to be sorted in ascending lexicographical order.
template <size_t N>
inline bool containsSorted(const std::string_view (&words)[N], std::string_view word) {
    return std::binary_search(std::begin(words), std::end(words), word);
}

inline bool english(std::string_view word) {
    return containsSorted(englishWords, word);
}

inline bool looksEnglish(std::string_view word, bool full) {
    if (full) return false;
    const auto apo = word.find('\'');
    if (apo != std::string_view::npos) {
        if (apo == 0 || apo + 1 == word.size() ||
            word.find('\'', apo + 1) != std::string_view::npos) return false;
        const auto stem = word.substr(0, apo);
        const auto suffix = word.substr(apo + 1);
        const bool validSuffix = suffix == "s" || suffix == "re" || suffix == "ve" ||
                                 suffix == "ll" || suffix == "d" ||
                                 (suffix == "t" && stem.size() >= 2 && stem.back() == 'n');
        if (!validSuffix) return false;
        if (english(word)) return true;
        return (stem.size() >= 2 && english(stem)) || looksEnglish(stem, false);
    }
    if (word.size() < 4 || word.find_first_of("aeiou") == std::string_view::npos) return false;
    for (auto pattern : englishPatterns) {
        if (word.find(pattern) != std::string_view::npos) return true;
    }
    return false;
}

inline bool englishCompound(std::string_view input) {
    if (input.size() < 6 || input.size() > 64) return false;
    auto known = [](std::string_view word) {
        return english(word) || containsSorted(contextWords, word);
    };
    for (auto suffix : compoundSuffixes) {
        if (input.size() <= suffix.size()) continue;
        const auto prefix = input.size() - suffix.size();
        if (input.substr(prefix) == suffix && known(input.substr(0, prefix))) return true;
        if (input.substr(0, suffix.size()) == suffix && known(input.substr(suffix.size()))) return true;
    }
    for (size_t i = 3; i + 3 <= input.size(); ++i) {
        if (known(input.substr(0, i)) && known(input.substr(i))) return true;
    }
    return false;
}

// Keep the frequency of the strongest phrase at each spelling. Rime still
// supplies the actual candidate, including the user's own dictionary.
class Spellings {
public:
    bool load(const std::filesystem::path& folder) {
        for (auto file : {"pinyin_simp.dict.yaml", "jizhu.dict.yaml"}) {
            std::ifstream stream(folder / file);
            if (!stream) return false;
            std::string line;
            while (std::getline(stream, line)) {
                auto begin = line.find('\t');
                if (begin == std::string::npos) continue;
                auto end = line.find('\t', begin + 1);
                if (end == std::string::npos) continue;
                auto code = line.substr(begin + 1, end - begin - 1);
                int frequency = 0;
                if (code.find(' ') != std::string::npos) {
                    code.erase(std::remove(code.begin(), code.end(), ' '), code.end());
                    std::from_chars(line.data() + end + 1, line.data() + line.size(), frequency);
                }
                auto& weight = weights_[code];
                weight = std::max(weight, frequency);
            }
        }
        return !weights_.empty();
    }

    Suggestion correction(const std::string& input, const std::string& preedit) const {
        return correction(input, preedit, fullSyllables(preedit));
    }

    Suggestion correction(const std::string& input, const std::string& preedit, bool full) const {
        if (input.size() < 4 || input.size() > 64 || weights_.count(input) ||
            input.find_first_not_of("abcdefghijklmnopqrstuvwxyz") != std::string::npos) return {};
        Suggestion best;
        int weight = 0;
        std::string code;
        code.reserve(input.size());
        // Leave a new trailing initial available for the next segment.
        for (size_t i = 0; i + 1 < input.size(); ++i) {
            if (i && input[i - 1] == input[i]) continue;
            bool repeated = input[i] == input[i + 1];
            code.assign(input, 0, i);
            code.append(input, i + 1, std::string::npos);
            if (repeated && english(code)) return {code, "english", code};
            auto it = weights_.find(code);
            int frequency = it == weights_.end() ? 0 : it->second;
            // A doubled consonant at a syllable boundary can be intentional (fang gan).
            const char pair[2] = {input[i], input[i]};
            bool strong = repeated && (!full ||
                preedit.find(pair, 0, 2) != std::string::npos ||
                (i + 2 == input.size() && preedit.size() > 2 && preedit[preedit.size() - 2] == ' '));
            if (!frequency && !(strong && code.size() >= 6 && !looksEnglish(input, full))) continue;
            if ((strong && !best.preferred) || (strong == best.preferred && frequency > weight)) {
                best = {"", "correction", code, strong};
                weight = frequency;
            }
        }
        // Adjacent keys typed out of order can look like several initials.
        // Keep regular candidates first and leave a new final initial alone.
        if (!best.preferred && !full) {
            code.assign(input, 0, input.size() - 1);
            if (!weights_.count(code)) {
                code = input;
                for (size_t i = 1; i < code.size(); ++i) {
                    std::swap(code[i - 1], code[i]);
                    auto it = weights_.find(code);
                    if (it != weights_.end() && it->second > weight) {
                        best = {"", "correction", code};
                        weight = it->second;
                    }
                    std::swap(code[i - 1], code[i]);
                }
            }
        }
        return best;
    }

private:
    std::unordered_map<std::string, int> weights_;
};

}  // namespace jizhu
