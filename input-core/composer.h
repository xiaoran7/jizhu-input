#pragma once

#include <rime_api.h>
#include "prediction.h"
#include <cstdint>
#include <unordered_map>
#include <utility>
#include <vector>

namespace jizhu {

enum class Confirm { candidate, space, punctuation };

struct View {
    std::string input;
    std::string preedit;
    std::vector<std::string> candidates;
    std::string hint;
    size_t caret = std::string::npos;
    size_t highlighted = 0;
    bool previous = false;
    bool next = false;
};

// One librime runtime per host process. Each editor owns a separate session.
inline void finalize(RimeApi* api) {
    if (api && api->finalize) api->finalize();
}

inline bool initialize(RimeApi* api, const std::string& shared, const std::string& user,
                       bool deploy, bool skipSetup = false) {
    if (!api) return false;
    RimeTraits traits{};
    RIME_STRUCT_INIT(RimeTraits, traits);
    traits.shared_data_dir = shared.c_str();
    traits.user_data_dir = user.c_str();
    traits.app_name = "rime.jizhu";
    traits.distribution_name = "Jizhu";
    traits.distribution_code_name = "jizhu";
    traits.min_log_level = 2;
    traits.log_dir = "";
    if (!skipSetup && api->setup) api->setup(&traits);
    api->initialize(&traits);
    if (deploy) {
        if (!api->start_maintenance(True)) return false;
        api->join_maintenance_thread();
    }
    return true;
}

class Composer {
public:
    Composer(RimeApi* api, const Spellings& spellings)
        : api_(api), session_(api->create_session()), spellings_(spellings) {
        char schema[64]{};
        if (session_ && (!api_->get_current_schema(session_, schema, sizeof(schema))
                         || std::string(schema) != "jizhu")) {
            if (!api_->select_schema(session_, "jizhu")) {
                api_->destroy_session(session_);
                session_ = 0;
            }
        }
    }

    Composer(const Composer&) = delete;
    Composer& operator=(const Composer&) = delete;
    ~Composer() {
        if (probe_) api_->destroy_session(probe_);
        if (session_) api_->destroy_session(session_);
    }

    bool ready() const { return session_ != 0; }
    bool englishContext() const { return englishContext_; }
    bool noLearning() const { return noLearning_; }
    bool englishMode() const { return englishMode_; }

    bool setEnglishMode(bool enabled) {
        if (enabled == englishMode_) return true;
        if (!raw_.empty()) return false;
        englishMode_ = enabled;
        englishContext_ = false;
        probeCache_.clear();
        return true;
    }

    void setHabits(const std::vector<Suggestion>& habits) {
        habits_.clear();
        for (auto item : habits) {
            if (item.text.empty() || item.spelling.empty() ||
                (item.kind != "english" && item.kind != "pinyin")) continue;
            item.spelling = lowerEnglish(std::move(item.spelling));
            habits_.push_back(std::move(item));
        }
        if (!noLearning_ && !raw_.empty() && !segmentStart_) refresh();
    }

    const char* version() const { return api_->get_version(); }
    History history;
    const Suggestion& selection() const { return selection_; }

    bool setNoLearning(bool enabled) {
        if (!session_) return false;
        if (noLearning_ == enabled && (!enabled || !privateUnavailable_)) return true;
        clear();
        probeCache_.clear();
        if (probe_) {
            api_->destroy_session(probe_);
            probe_ = 0;
        }
        noLearning_ = enabled;
        privateUnavailable_ = false;
        if (!api_->select_schema(session_, activeSchema())) {
            if (enabled) privateUnavailable_ = true;
            else {
                api_->destroy_session(session_);
                session_ = 0;
            }
            return false;
        }
        return true;
    }

    size_t caret() const { return caret_; }

    void move(size_t position) {
        if (sessionBlocked()) return;
        caret_ = std::min(position, raw_.size());
        if (segmentStart_) {
            auto previous = segmentStart_;
            api_->set_caret_pos(session_, caret_);
            readPreedit();
            // Rime only looks up letters up to its caret. Keep the full page when
            // moving inside the same suffix, including any pages already fetched.
            if (segmentStart_ != previous) refresh();
            else api_->set_caret_pos(session_, raw_.size());
        }
    }

    bool key(int code) {
        if (sessionBlocked()) return false;
        // At the end Backspace undoes the last selection. Inside a segment it edits a letter.
        if (code == 0xff08 && segmentStart_ && segmentCaret_ > segmentStart_ && caret_ > 0 && caret_ < raw_.size()) {
            --caret_;
            code = 0xffff;
        }
        const bool back = code == 0xff08;
        const bool del = code == 0xffff;
        if ((back && !caret_) || (del && caret_ == raw_.size())) return true;
        if (code == '\'' && (!caret_ || raw_[caret_ - 1] == '\'' || raw_[caret_] == '\'')) return true;
        const bool upper = code >= 'A' && code <= 'Z';
        if (englishMode_) {
            if (back) raw_.erase(--caret_, 1);
            else if (del) raw_.erase(caret_, 1);
            else if (upper || (code >= 'a' && code <= 'z') || code == '\'') raw_.insert(caret_++, 1, char(code));
            else return false;
            refresh();
            return true;
        }
        if (caret_ != api_->get_caret_pos(session_)) api_->set_caret_pos(session_, caret_);
        if (!api_->process_key(session_, upper ? code + 'a' - 'A' : code, 0)) return false;
        auto position = api_->get_caret_pos(session_);
        // Backspace may undo a segment without removing any letters.
        if (back || del) {
            if (del || position < caret_) raw_.erase(position, 1);
        } else raw_.insert(caret_, 1, char(code));
        caret_ = position;
        refresh();
        return true;
    }

    bool select(size_t index, Confirm mode = Confirm::candidate) {
        if (sessionBlocked()) return false;
        if (index >= pageSize || start_ + index >= choices_.size()) return false;
        auto choice = choices_[start_ + index];
        if (choice.native < 0 && !englishMode_ &&
            (choice.value.kind == "personal" || choice.value.kind == "pinyin") &&
            choice.value.spelling == lowerEnglish(raw_)) {
            choice.native = findNativeCandidate(choice.value.text);
        }
        if (choice.native >= 0) {
            if (!api_->select_candidate(session_, choice.native)) return false;
            // A punctuation key finishes even a partial choice with the remaining preview.
            if (mode == Confirm::punctuation) api_->commit_composition(session_);
            RimeCommit commit{};
            RIME_STRUCT_INIT(RimeCommit, commit);
            if (!api_->get_commit(session_, &commit)) {
                caret_ = api_->get_caret_pos(session_);
                refresh();
                return true;
            }
            choice.value.text = commit.text;
            api_->free_commit(&commit);
        }
        clear(choice.value.kind == "english");
        selection_ = choice.value;
        pending_ = selection_.text;
        if (mode == Confirm::space && selection_.kind == "english") pending_ += ' ';
        return true;
    }

    void page(bool backward) {
        if (backward && start_ >= pageSize) start_ -= pageSize;
        if (!backward && start_ + pageSize < choices_.size()) {
            start_ += pageSize;
            fill();
        }
    }

    void clear(bool englishContext = false) {
        englishContext_ = englishContext;
        if (session_ && !englishMode_) api_->clear_composition(session_);
        raw_.clear();
        caret_ = 0;
        pending_.clear();
        selection_ = {};
        probeCache_.clear();
        refresh();
    }

    std::string takeCommit() { return std::exchange(pending_, {}); }

    View view() const {
        View result;
        result.input = raw_;
        result.preedit = preedit_;
        if (caret_ < raw_.size()) {
            if (segmentStart_) result.caret = segmentCaret_;
            else {
                result.preedit = raw_;
                result.caret = caret_;
            }
        }
        result.previous = start_ > 0;
        result.next = start_ + pageSize < choices_.size();
        for (size_t i = start_; i < choices_.size() && i < start_ + pageSize; ++i) {
            const auto& item = choices_[i].value;
            result.candidates.push_back(item.text);
            if (englishMode_) {
                if (i != 1) continue;
                const bool prefix = item.spelling.compare(0, raw_.size(), lowerEnglish(raw_)) == 0;
                result.hint = prefix ? "2 补全 " + item.text : "2 纠错 " + item.text;
            } else if (item.kind == "completion" || item.kind == "correction" ||
                       (item.kind == "english" && item.spelling != raw_)) {
                result.hint = std::to_string(i - start_ + 1) +
                    (item.kind == "completion" ? " 补全 " : " 纠错 ") + item.spelling;
            }
        }
        return result;
    }

private:
    struct Choice {
        Suggestion value;
        int native;
    };
    static constexpr size_t pageSize = 9;
    static constexpr size_t nativeLookupLimit = 128;
    RimeApi* api_;
    RimeSessionId session_;
    std::string raw_, preedit_, pending_;
    const Spellings& spellings_;
    RimeSessionId probe_ = 0;
    std::unordered_map<std::string, std::string> probeCache_;
    size_t caret_ = 0;
    size_t segmentCaret_ = 0;
    size_t segmentStart_ = 0;
    bool englishContext_ = false;
    bool noLearning_ = false;
    bool privateUnavailable_ = false;
    bool englishMode_ = false;
    std::vector<Suggestion> habits_;
    Suggestion selection_;
    std::vector<Choice> choices_;
    std::vector<std::string> promoted_;
    size_t start_ = 0;
    int cursor_ = 0;

    const char* activeSchema() const { return noLearning_ ? "jizhu_private" : "jizhu"; }
    bool sessionBlocked() const { return !session_ || (noLearning_ && privateUnavailable_); }

    void suggestEnglish() {
        preedit_ = raw_;
        if (raw_.empty()) return;
        choices_.push_back({{raw_, "english", raw_}, -1});
        if (raw_.size() > 64) return;
        const auto lower = lowerEnglish(raw_);
        bool exactKnown = false;
        auto missingApostrophe = [](std::string_view input, std::string_view word) {
            if (word.size() != input.size() + 1) return false;
            const auto pos = word.find('\'');
            return pos != word.npos &&
                   word.substr(0, pos) == input.substr(0, pos) &&
                   word.substr(pos + 1) == input.substr(pos);
        };
        auto offer = [&](std::string_view spelling, std::string_view word, bool correction,
                         bool apostropheOnly = false) {
            const bool prefix = spelling.substr(0, lower.size()) == lower;
            if (correction
                    ? prefix || (apostropheOnly ? !missingApostrophe(lower, spelling) : !oneEdit(lower, spelling))
                    : !prefix) return;
            if (!correction && spelling == lower) exactKnown = true;
            auto text = englishCase(raw_, std::string(word));
            for (const auto& choice : choices_) {
                if (choice.value.text == text) return;
            }
            choices_.push_back({{std::move(text), "english", std::string(spelling)}, -1});
        };
        auto offerPriority = [&](bool correction, bool apostropheOnly = false) {
            if (!noLearning_) {
                for (const auto& item : habits_) {
                    if (item.kind == "english") offer(item.spelling, item.text, correction, apostropheOnly);
                    if (choices_.size() == pageSize) return;
                }
            }
            for (auto word : englishCompletions) {
                offer(word, word, correction, apostropheOnly);
                if (choices_.size() == pageSize) return;
            }
        };
        const bool hasApostrophe = lower.find('\'') != lower.npos;
        const size_t firstIndex = hasApostrophe ? 0 : static_cast<size_t>(lower.front() - 'a');
        auto scanPrefix = [&](const std::uint16_t* index, const EnglishIndexSlice& slice) {
            if (slice.count == 0) return;
            const auto* begin = index + slice.offset;
            const auto* end = begin + slice.count;
            const auto* it = std::lower_bound(begin, end, lower,
                [](std::uint16_t id, std::string_view key) { return englishWord(id) < key; });
            std::vector<std::uint16_t> matches;
            for (; it != end; ++it) {
                const auto word = englishWord(*it);
                if (word.substr(0, lower.size()) != lower) break;
                matches.push_back(*it);
            }
            std::sort(matches.begin(), matches.end());
            for (const std::uint16_t id : matches) {
                const auto word = englishWord(id);
                offer(word, word, false);
                if (choices_.size() == pageSize) return;
            }
        };
        // Buckets are frequency-ordered; the bottom 10% contains rare corpus typos
        // such as "teh" (1 edit from priority word "the"), so only exact words in
        // the top 90% of the first-letter bucket suppress Step 3 priority corrections.
        auto inTailTop90 = [](std::string_view target) {
            if (target.empty() || target.front() < 'a' || target.front() > 'z') return false;
            const size_t bucket = static_cast<size_t>(target.front() - 'a');
            const auto& slice = englishTailPrefixSlices[bucket];
            if (slice.count == 0) return false;
            const auto* begin = englishTailPrefixIndex + slice.offset;
            const auto* end = begin + slice.count;
            const auto* it = std::lower_bound(begin, end, target,
                [](std::uint16_t id, std::string_view key) { return englishWord(id) < key; });
            return it != end && englishWord(*it) == target && *it < englishTailTop90Cutoff[bucket];
        };
        auto isKnownPossessive = [&]() {
            if (lower.size() < 4 || lower[lower.size() - 2] != '\'' || lower.back() != 's') return false;
            const std::string_view stem(lower.data(), lower.size() - 2);
            if (stem.find('\'') != stem.npos || stem.front() < 'a' || stem.front() > 'z') return false;
            if (!noLearning_) {
                for (const auto& item : habits_) {
                    if (item.kind == "english" && item.spelling == stem) return true;
                }
            }
            for (auto word : englishCompletions) {
                if (word == stem) return true;
            }
            const size_t bucket = static_cast<size_t>(stem.front() - 'a');
            const auto& slice = englishCommonPrefixSlices[bucket];
            if (slice.count > 0) {
                const auto* begin = englishCommonPrefixIndex + slice.offset;
                const auto* end = begin + slice.count;
                const auto* it = std::lower_bound(begin, end, stem,
                    [](std::uint16_t id, std::string_view key) { return englishWord(id) < key; });
                if (it != end && englishWord(*it) == stem) return true;
            }
            return inTailTop90(stem);
        };
        // 1. Exact prefix matches from personal habits and priority completions.
        offerPriority(false);
        if (choices_.size() == pageSize) return;
        // 1b. Missing-apostrophe contractions from personal habits and priority completions.
        if (!hasApostrophe && lower.size() >= 2) {
            offerPriority(true, true);
            if (choices_.size() == pageSize) return;
        }
        // 2. Exact prefix matches from the common-frequency tier of the first-letter bucket.
        if (!hasApostrophe) {
            scanPrefix(englishCommonPrefixIndex, englishCommonPrefixSlices[firstIndex]);
            if (choices_.size() == pageSize) return;
        }
        // 3. Single-edit typo corrections from personal habits and priority completions.
        if (!exactKnown && lower.size() >= 3) {
            // Top-90% tail words and known possessive stems suppress arbitrary 1-edit typos
            // (e.g. patch -> watch, friend's -> friends); missing-apostrophe contractions
            // were already offered in Step 1b.
            if ((!hasApostrophe && inTailTop90(lower)) ||
                (hasApostrophe && isKnownPossessive())) exactKnown = true;
            else {
                offerPriority(true, false);
                if (choices_.size() == pageSize) return;
            }
        }
        if (hasApostrophe) return;
        // 4. Exact prefix matches from the remaining tail slice of the first-letter bucket.
        scanPrefix(englishTailPrefixIndex, englishTailPrefixSlices[firstIndex]);
        if (exactKnown || lower.size() < 3 || choices_.size() == pageSize ||
            lower.size() > englishMaxWordLength + 1) return;
        // 5. Single-edit typo corrections from length-bounded first-letter and last-letter buckets.
        // A single edit of a word of at least three letters preserves its first or last letter
        // and changes length by at most one. Merge all active length slices from both buckets in
        // ascending word-ID (frequency) order to preserve exact corpus ranking.
        const size_t lo = std::max(englishMinWordLength, lower.size() - 1);
        const size_t hi = std::min(englishMaxWordLength, lower.size() + 1);
        if (lo > hi) return;
        struct Stream {
            const std::uint16_t* ptr;
            const std::uint16_t* end;
            bool changedInitial;
        };
        Stream streams[6]{};
        size_t active = 0;
        auto addBucket = [&](const std::uint16_t* index,
                             const EnglishIndexSlice (&slices)[englishLengthBucketCount],
                             bool changedInitial) {
            for (size_t len = lo; len <= hi; ++len) {
                const auto& slice = slices[len - englishMinWordLength];
                if (slice.count == 0) continue;
                const auto* begin = index + slice.offset;
                streams[active++] = {begin, begin + slice.count, changedInitial};
            }
        };
        addBucket(englishFirstByLengthIndex, englishFirstByLengthSlices[firstIndex], false);
        const size_t lastIndex = static_cast<size_t>(lower.back() - 'a');
        addBucket(englishLastByLengthIndex, englishLastByLengthSlices[lastIndex], true);
        while (choices_.size() < pageSize && active > 0) {
            size_t best = 0;
            for (size_t i = 1; i < active; ++i) {
                if (*streams[i].ptr < *streams[best].ptr) best = i;
            }
            const auto id = *streams[best].ptr++;
            const bool changedInitial = streams[best].changedInitial;
            if (streams[best].ptr == streams[best].end) {
                streams[best] = streams[--active];
            }
            const auto word = englishWord(id);
            if (!changedInitial || word.front() != lower.front()) offer(word, word, true);
        }
    }

    // Lazily resolve deep promoted candidates on select without expanding keystroke refresh.
    int findNativeCandidate(std::string_view text) const {
        if (text.empty()) return -1;
        RimeCandidateListIterator it{};
        if (!api_->candidate_list_from_index(session_, &it, 0)) return -1;
        int matched = -1;
        for (size_t scanned = 0; scanned < nativeLookupLimit && api_->candidate_list_next(&it); ++scanned) {
            if (it.candidate.text && text == it.candidate.text) {
                matched = it.index;
                break;
            }
        }
        api_->candidate_list_end(&it);
        return matched;
    }

    // Keep the absolute Rime index even when a local suggestion shifts the page boundary.
    void fill() {
        RimeCandidateListIterator it{};
        if (!api_->candidate_list_from_index(session_, &it, cursor_)) return;
        while (choices_.size() <= start_ + pageSize && api_->candidate_list_next(&it)) {
            cursor_ = it.index + 1;
            if (!it.candidate.text) continue;
            if (std::find(promoted_.begin(), promoted_.end(), it.candidate.text) != promoted_.end()) continue;
            choices_.push_back({{it.candidate.text, "pinyin", raw_}, it.index});
        }
        api_->candidate_list_end(&it);
    }

    // Use a second session for lookups so probing never confirms or edits the live composition.
    std::string translate(const std::string& code) {
        if (sessionBlocked()) return {};
        if (auto cached = probeCache_.find(code); cached != probeCache_.end()) return cached->second;
        if (!probe_) {
            probe_ = api_->create_session();
            if (probe_ && !api_->select_schema(probe_, activeSchema())) {
                api_->destroy_session(probe_);
                probe_ = 0;
            }
        }
        if (!probe_ || !api_->set_input(probe_, code.c_str())) return {};
        RimeContext ctx{};
        RIME_STRUCT_INIT(RimeContext, ctx);
        if (!api_->get_context(probe_, &ctx)) return {};
        std::string text;
        if (ctx.menu.num_candidates && ctx.composition.preedit && fullSyllables(ctx.composition.preedit) &&
            ctx.commit_text_preview && std::string_view(ctx.commit_text_preview) == ctx.menu.candidates[0].text)
            text = ctx.menu.candidates[0].text;
        api_->free_context(&ctx);
        probeCache_.emplace(code, text);
        return text;
    }

    std::string mixed(std::string_view lower, bool fullPinyin) {
        auto isUpper = [](char c) { return c >= 'A' && c <= 'Z'; };
        auto join = [&](size_t start, size_t length) -> std::string {
            auto left = start ? translate(std::string(lower.substr(0, start))) : "";
            if (start && left.empty()) return {};
            auto end = start + length;
            auto right = end < lower.size() ? translate(std::string(lower.substr(end))) : "";
            if (end < lower.size() && right.empty()) return {};
            return left + raw_.substr(start, length) + right;
        };
        for (size_t n = lower.size() - 1; n >= 2; --n) {
            for (bool front : {true, false}) {
                const size_t offset = front ? 0 : lower.size() - n;
                const auto token = lower.substr(offset, n);
                const auto word = std::string_view(raw_).substr(offset, n);
                const bool plain = word == token || (front && word.substr(1) == token.substr(1));
                // Guard lowercase and TitleCase prefix matches against full-syllable pinyin,
                // short affixes, consonant-doubled -ing suffixes, and adaptiveWords.
                if (plain) {
                    if (fullPinyin || n < 3 || lower.size() - n < 3) continue;
                    if (front && lower.size() - n == 4 &&
                        std::string_view("aeiou").find(token.back()) == std::string_view::npos &&
                        lower[n] == token.back() && lower.substr(n + 1) == "ing") continue;
                }
                if (front ? (isUpper(word.back()) && isUpper(raw_[n]))
                          : (isUpper(word.front()) && isUpper(raw_[offset - 1]))) continue;
                if (!english(token)) continue;
                if (plain && containsSorted(adaptiveWords, token)) continue;
                const auto other = front ? lower.substr(n) : lower.substr(0, offset);
                const auto otherRaw = front ? std::string_view(raw_).substr(n)
                                            : std::string_view(raw_).substr(0, offset);
                if (plain ? english(other) : strictEnglish(other, otherRaw)) continue;
                auto result = join(offset, n);
                if (!result.empty()) return result;
            }
        }
        if (lower.size() >= 8 && !(fullPinyin && raw_ == lower)) {
            const size_t maxWordLen = lower.size() - 4;
            std::uint32_t firstCharMask = 0;
            for (size_t i = 2; i + 2 < lower.size(); ++i) {
                const char c = lower[i];
                if (c >= 'a' && c <= 'z') firstCharMask |= std::uint32_t{1} << (c - 'a');
            }
            for (auto word : embeddedEnglishWords) {
                if (word.empty() || word.size() > maxWordLen) continue;
                const char first = word.front();
                if (first >= 'a' && first <= 'z' &&
                    (firstCharMask & (std::uint32_t{1} << (first - 'a'))) == 0) continue;
                const auto pos = lower.find(word, 2);
                if (pos == std::string::npos || pos + word.size() + 2 > lower.size()) continue;
                if (fullPinyin && std::string_view(raw_).substr(pos, word.size()) == word) continue;
                auto result = join(pos, word.size());
                if (!result.empty()) return result;
            }
        }
        constexpr auto capitals = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        for (size_t pos = raw_.find_first_of(capitals); pos != std::string::npos;
             pos = raw_.find_first_of(capitals, pos)) {
            const auto end = std::min(raw_.find_first_not_of(capitals, pos), raw_.size());
            const auto length = end - pos;
            if (length >= 2 && length < raw_.size()) {
                if (strictEnglish(lower.substr(0, pos), std::string_view(raw_).substr(0, pos)) ||
                    strictEnglish(lower.substr(end), std::string_view(raw_).substr(end))) return {};
                auto result = join(pos, length);
                if (!result.empty()) return result;
            }
            pos = end;
        }
        return {};
    }

    void add(Suggestion item, bool first) {
        int native = -1;
        auto duplicate = std::find_if(choices_.begin(), choices_.end(),
            [&](const Choice& c) { return c.value.text == item.text; });
        if (duplicate != choices_.end()) {
            // A secondary suggestion must not turn the first native segment into a final commit.
            if (duplicate == choices_.begin() && !first) return;
            // Reordering a Rime candidate must still allow a partial selection and user dictionary learning.
            if (item.kind == "pinyin" || item.kind == "personal") native = duplicate->native;
            choices_.erase(duplicate);
        }
        auto position = choices_.begin();
        if (!first && !choices_.empty()) ++position;
        if (std::find(promoted_.begin(), promoted_.end(), item.text) == promoted_.end()) {
            promoted_.push_back(item.text);
        }
        choices_.insert(position, Choice{std::move(item), native});
    }

    void readPreedit() {
        preedit_.clear();
        segmentStart_ = 0;
        if (raw_.empty()) return;
        RimeContext ctx{};
        RIME_STRUCT_INIT(RimeContext, ctx);
        if (api_->get_context(session_, &ctx)) {
            segmentStart_ = ctx.composition.sel_start;
            segmentCaret_ = ctx.composition.cursor_pos;
            if (ctx.composition.preedit) preedit_ = ctx.composition.preedit;
            api_->free_context(&ctx);
        }
    }

    void refresh() {
        start_ = 0;
        cursor_ = 0;
        choices_.clear();
        promoted_.clear();
        if (sessionBlocked()) {
            preedit_.clear();
            segmentStart_ = 0;
            return;
        }
        if (englishMode_) return suggestEnglish();
        const char* input = api_->get_input(session_);
        std::string lower = input ? input : "";
        if (raw_.size() != lower.size()) raw_ = lower;
        caret_ = std::min(caret_, raw_.size());
        if (caret_ < raw_.size()) {
            if (segmentStart_) readPreedit();
            api_->set_caret_pos(session_, raw_.size());
        }
        if (!segmentStart_ || caret_ == raw_.size()) readPreedit();
        if (raw_.empty()) {
            probeCache_.clear();
            return;
        }
        fill();
        if (segmentStart_) return;

        rankChinese(lower);
        // A longer learned completion must not displace the literal fallback for mixed input.
        if (!choices_.empty() && choices_.front().value.kind == "mixed") {
            add({raw_, "english", raw_}, false);
            return;
        }
        if (noLearning_ || habits_.empty()) return;
        // Explicit mixed input and English continuations keep their first choice.
        const bool prefer = raw_ == lower &&
            !(englishContext_ && !choices_.empty() && choices_.front().value.kind == "english");
        for (auto it = habits_.rbegin(); it != habits_.rend(); ++it) {
            if (it->kind == "pinyin" && it->spelling == lower) add(*it, prefer);
        }
    }

    void rankChinese(const std::string& lower) {
        const bool fullPinyin = fullSyllables(preedit_);
        bool shortWord = containsSorted(contextWords, lower);
        bool upper = lower != raw_;
        bool hasLower = false;
        bool hasInnerUpper = false;
        for (size_t i = 0; i < raw_.size(); ++i) {
            if (raw_[i] >= 'a' && raw_[i] <= 'z') hasLower = true;
            else if (i > 0 && raw_[i] >= 'A' && raw_[i] <= 'Z') hasInnerUpper = true;
        }
        const bool explicitMixedCase = hasLower && hasInnerUpper;
        bool word = english(lower) || (shortWord && englishContext_) ||
                    ((upper || !fullPinyin) &&
                     englishCompound(lower, explicitMixedCase ? std::string_view(raw_) : std::string_view{}));
        auto extra = word || upper ? Suggestion{} : spellings_.correction(lower, preedit_, fullPinyin);
        bool englishTypo = extra.kind == "english";
        auto combination = (englishContext_ && !explicitMixedCase) || word || englishTypo || lower.size() > 64
                               ? ""
                               : mixed(lower, fullPinyin);
        Prediction predicted;
        if (!englishTypo) {
            if (!noLearning_ && !upper) predicted = history.predict(raw_);
            if (predicted.exact.text.empty() && !extra.spelling.empty() &&
                (extra.preferred || predicted.alternative.text.empty())) {
                auto learned = noLearning_ ? Suggestion{} : history.predict(extra.spelling).exact;
                extra.text = learned.text.empty() ? translate(extra.spelling) : learned.text;
                if (extra.text.empty()) extra.preferred = false;
            }
        }
        auto& [exact, alternative] = predicted;
        bool literal = false;
        if (!combination.empty()) {
            preedit_ = raw_;
            add({combination, "mixed", raw_}, true);
        } else {
            const bool englishFallback =
                englishContext_ && !fullPinyin && lower.find_first_of("aeiou") != std::string::npos;
            const bool englishLike =
                !word && !upper && !englishTypo && (englishFallback || looksEnglish(lower, fullPinyin));
            literal = word || upper || englishTypo ||
                      (!extra.preferred && (choices_.empty() || englishLike));
            if (literal) {
                add({raw_, "english", raw_}, true);
                preedit_ = raw_;
            } else if (shortWord || englishLike) {
                add({raw_, "english", raw_}, false);
            }
            if (englishTypo) {
                add(extra, false);
                return;
            }
        }
        if (!exact.text.empty()) {
            if (!combination.empty()) {
                if (exact.text != combination) add(exact, exact.preferred && !upper);
            } else {
                bool preferChinese = !englishContext_ && exact.preferred && !upper && fullPinyin;
                add(exact, !literal || preferChinese);
            }
            if (!literal && alternative.kind == "completion") add(alternative, false);
        } else if (!extra.text.empty()) {
            add(extra, extra.preferred && !literal && combination.empty());
        } else if (!alternative.text.empty()) {
            add(alternative, false);
        }
    }
};

}  // namespace jizhu
