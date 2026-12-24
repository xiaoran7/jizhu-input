#pragma once

#include <rime_api.h>
#include "prediction.h"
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
inline bool initialize(RimeApi* api, const std::string& shared, const std::string& user,
                       bool deploy) {
    RimeTraits traits{};
    RIME_STRUCT_INIT(RimeTraits, traits);
    traits.shared_data_dir = shared.c_str();
    traits.user_data_dir = user.c_str();
    traits.app_name = "rime.jizhu";
    traits.distribution_name = "Jizhu";
    traits.distribution_code_name = "jizhu";
    traits.min_log_level = 2;
    traits.log_dir = "";
    api->setup(&traits);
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
    const char* version() const { return api_->get_version(); }
    History history;
    const Suggestion& selection() const { return selection_; }

    bool setNoLearning(bool enabled) {
        if (!session_) return false;
        if (noLearning_ == enabled && (!enabled || !privateUnavailable_)) return true;
        api_->clear_composition(session_);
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
        if (caret_ != api_->get_caret_pos(session_)) api_->set_caret_pos(session_, caret_);
        const bool upper = code >= 'A' && code <= 'Z';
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
        if (session_) api_->clear_composition(session_);
        raw_.clear();
        caret_ = 0;
        pending_.clear();
        selection_ = {};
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
            if (item.kind == "completion" || item.kind == "correction" ||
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
    RimeApi* api_;
    RimeSessionId session_;
    std::string raw_, preedit_, pending_;
    const Spellings& spellings_;
    RimeSessionId probe_ = 0;
    size_t caret_ = 0;
    size_t segmentCaret_ = 0;
    size_t segmentStart_ = 0;
    bool englishContext_ = false;
    bool noLearning_ = false;
    bool privateUnavailable_ = false;
    Suggestion selection_;
    std::vector<Choice> choices_;
    std::vector<std::string> promoted_;
    size_t start_ = 0;
    int cursor_ = 0;

    const char* activeSchema() const { return noLearning_ ? "jizhu_private" : "jizhu"; }
    bool sessionBlocked() const { return !session_ || (noLearning_ && privateUnavailable_); }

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
        return text;
    }

    std::string mixed(std::string_view lower, bool fullPinyin) {
        auto join = [&](size_t start, size_t length) -> std::string {
            auto left = start ? translate(std::string(lower.substr(0, start))) : "";
            if (start && left.empty()) return {};
            auto end = start + length;
            auto right = end < lower.size() ? translate(std::string(lower.substr(end))) : "";
            if (end < lower.size() && right.empty()) return {};
            return left + raw_.substr(start, length) + right;
        };
        constexpr auto capitals = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        const auto start = raw_.find_first_of(capitals);
        if (start != std::string::npos) {
            auto end = std::min(raw_.find_first_not_of(capitals, start), raw_.size());
            auto length = end - start;
            if (length >= 2 && length < raw_.size()) {
                if (english(lower.substr(0, start)) || english(lower.substr(end))) return {};
                auto result = join(start, length);
                if (!result.empty()) return result;
            }
        }
        for (size_t n = lower.size() - 1; n >= 2; --n) {
            for (bool front : {true, false}) {
                size_t offset = front ? 0 : lower.size() - n;
                auto token = lower.substr(offset, n);
                if (!english(token)) continue;
                auto word = std::string_view(raw_).substr(offset, n);
                const bool plain = word == token || (front && word.substr(1) == token.substr(1));
                // Guard lowercase and TitleCase prefix matches against full-syllable pinyin,
                // short affixes, adaptiveWords, and consonant-doubled -ing suffixes.
                if (plain) {
                    if (fullPinyin || n < 3 || lower.size() - n < 3 ||
                        containsSorted(adaptiveWords, token)) continue;
                    if (front && lower.size() - n == 4 &&
                        std::string_view("aeiou").find(token.back()) == std::string_view::npos &&
                        lower[n] == token.back() && lower.substr(n + 1) == "ing") continue;
                }
                auto result = join(offset, n);
                if (!result.empty()) return result;
            }
        }
        if (lower.size() >= 8) {
            for (auto word : embeddedEnglishWords) {
                auto pos = lower.find(word, 2);
                if (pos == std::string::npos || pos + word.size() + 2 > lower.size()) continue;
                if (fullPinyin && std::string_view(raw_).substr(pos, word.size()) == word) continue;
                auto result = join(pos, word.size());
                if (!result.empty()) return result;
            }
        }
        return {};
    }

    void add(Suggestion item, bool first) {
        auto duplicate = std::find_if(choices_.begin(), choices_.end(),
            [&](const Choice& c) { return c.value.text == item.text; });
        if (duplicate != choices_.end()) {
            // A secondary suggestion must not turn the first native segment into a final commit.
            if (duplicate == choices_.begin() && !first) return;
            choices_.erase(duplicate);
        }
        auto position = choices_.begin();
        if (!first && !choices_.empty()) ++position;
        choices_.insert(position, Choice{item, -1});
        if (std::find(promoted_.begin(), promoted_.end(), item.text) == promoted_.end()) {
            promoted_.push_back(item.text);
        }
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
        const char* input = api_->get_input(session_);
        std::string lower = input ? input : "";
        if (raw_.size() != lower.size()) raw_ = lower;
        caret_ = std::min(caret_, raw_.size());
        if (caret_ < raw_.size()) {
            if (segmentStart_) readPreedit();
            api_->set_caret_pos(session_, raw_.size());
        }
        if (!segmentStart_ || caret_ == raw_.size()) readPreedit();
        if (raw_.empty()) return;
        fill();
        if (segmentStart_) return;

        const bool fullPinyin = fullSyllables(preedit_);
        bool shortWord = containsSorted(contextWords, lower);
        bool upper = lower != raw_;
        bool word = english(lower) || (shortWord && englishContext_) ||
                    ((upper || !fullPinyin) && englishCompound(lower));
        auto extra = word || upper ? Suggestion{} : spellings_.correction(lower, preedit_, fullPinyin);
        bool englishTypo = extra.kind == "english";
        auto combination = englishContext_ || word || englishTypo || lower.size() > 64
                               ? ""
                               : mixed(lower, fullPinyin);
        Prediction predicted;
        if (!englishTypo) {
            if (!noLearning_) predicted = history.predict(raw_);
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
            add({raw_, "english", raw_}, false);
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
