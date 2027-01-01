#include "composer.h"

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#endif

#include <algorithm>
#include <cassert>
#include <chrono>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <map>
#include <random>
#include <string>
#include <string_view>
#include <tuple>
#include <vector>

namespace {

struct TempDir {
    std::filesystem::path path;

    TempDir() {
        auto base = std::filesystem::temp_directory_path();
        std::random_device rd;
        std::mt19937_64 gen(
            rd() ^ static_cast<uint64_t>(
                       std::chrono::steady_clock::now().time_since_epoch().count()));
        for (int attempt = 0; attempt < 64; ++attempt) {
            auto candidate = base / ("jizhu_prediction_test_" + std::to_string(gen()));
            std::error_code ec;
            if (std::filesystem::create_directory(candidate, ec) && !ec) {
                path = std::move(candidate);
                return;
            }
        }
        assert(false && "Failed to create unique temporary directory");
    }

    ~TempDir() {
        if (!path.empty()) {
            std::error_code ec;
            std::filesystem::remove_all(path, ec);
        }
    }

    TempDir(const TempDir&) = delete;
    TempDir& operator=(const TempDir&) = delete;
};

void testSortedTablesAndLookups() {
    assert(std::is_sorted(std::begin(jizhu::englishWords), std::end(jizhu::englishWords)));
    assert(std::is_sorted(std::begin(jizhu::contextWords), std::end(jizhu::contextWords)));
    assert(std::is_sorted(std::begin(jizhu::adaptiveWords), std::end(jizhu::adaptiveWords)));

    // Verify embeddedEnglishWords keeps only length >= 4, sorted by descending length with stable ties.
    size_t longCount = 0;
    for (auto w : jizhu::englishWords) {
        if (w.size() >= 4) ++longCount;
    }
    assert(std::size(jizhu::embeddedEnglishWords) == longCount);
    for (size_t i = 0; i < std::size(jizhu::embeddedEnglishWords); ++i) {
        auto w = jizhu::embeddedEnglishWords[i];
        assert(w.size() >= 4);
        assert(jizhu::english(w));
        if (i > 0) assert(jizhu::embeddedEnglishWords[i - 1].size() >= w.size());
    }
    auto embeddedIndex = [](std::string_view word) -> size_t {
        const auto* begin = std::begin(jizhu::embeddedEnglishWords);
        const auto* end = std::end(jizhu::embeddedEnglishWords);
        const auto* it = std::find(begin, end, word);
        assert(it != end);
        return static_cast<size_t>(it - begin);
    };
    assert(embeddedIndex("openai") < embeddedIndex("open"));
    assert(embeddedIndex("chatgpt") < embeddedIndex("chat"));
    assert(embeddedIndex("javascript") < embeddedIndex("java"));
    assert(embeddedIndex("testing") < embeddedIndex("test"));
    assert(embeddedIndex("coding") < embeddedIndex("code"));
    assert(embeddedIndex("hello") < embeddedIndex("world"));

    // Verify binary_search lookups via containsSorted.
    for (auto w : jizhu::englishWords) assert(jizhu::english(w));
    for (auto w : jizhu::contextWords) assert(jizhu::containsSorted(jizhu::contextWords, w));
    for (auto w : jizhu::adaptiveWords) assert(jizhu::containsSorted(jizhu::adaptiveWords, w));
    assert(!jizhu::english("zzzzz"));
    assert(!jizhu::english(""));
    assert(!jizhu::containsSorted(jizhu::contextWords, "hello"));
    assert(!jizhu::containsSorted(jizhu::adaptiveWords, "hello"));

    // Verify englishCompound, lowercaseAdaptiveWord, and strictEnglish.
    assert(jizhu::englishCompound("openai"));
    assert(jizhu::englishCompound("worldai"));
    assert(jizhu::englishCompound("aicode"));
    assert(jizhu::englishCompound("aimodel"));
    assert(jizhu::englishCompound("helloworld"));
    assert(!jizhu::englishCompound("aigongneng"));
    assert(!jizhu::englishCompound("woaiaizhushou"));
    assert(!jizhu::englishCompound("short"));
    assert(!jizhu::englishCompound("notawordxyz"));

    assert(jizhu::lowercaseAdaptiveWord("you", "you"));
    assert(jizhu::lowercaseAdaptiveWord("can", "can"));
    assert(!jizhu::lowercaseAdaptiveWord("you", "You"));
    assert(!jizhu::lowercaseAdaptiveWord("can", "Can"));
    assert(!jizhu::lowercaseAdaptiveWord("to", "to"));
    assert(!jizhu::strictEnglish("you", "you"));
    assert(!jizhu::strictEnglish("can", "can"));
    assert(jizhu::strictEnglish("you", "You"));
    assert(jizhu::strictEnglish("can", "Can"));
    assert(jizhu::strictEnglish("to", "to"));
    assert(jizhu::strictEnglish("to", "To"));
    assert(!jizhu::strictEnglish("yong", "yong"));

    assert(!jizhu::englishCompound("youapi", "youAPI"));
    assert(!jizhu::englishCompound("yougithub", "youGitHub"));
    assert(!jizhu::englishCompound("youopenai", "youOpenAI"));
    assert(!jizhu::englishCompound("canapi", "canAPI"));
    assert(!jizhu::englishCompound("apiyou", "APIyou"));
    assert(jizhu::englishCompound("youapi", "youapi"));
    assert(jizhu::englishCompound("youapi", "YouAPI"));
    assert(jizhu::englishCompound("thankyou", "ThankYou"));
    assert(jizhu::englishCompound("youare", "YouAre"));
    assert(jizhu::englishCompound("cannot", "CanNot"));
    assert(jizhu::englishCompound("cannot", "cannot"));
    assert(jizhu::englishCompound("foryou", "ForYou"));
    assert(jizhu::englishCompound("openai", "OpenAI"));

    // Verify fullSyllables and looksEnglish with hoisted full boolean.
    assert(jizhu::fullSyllables("ni hao"));
    assert(jizhu::fullSyllables("xi'an"));
    assert(jizhu::fullSyllables("fang'an"));
    assert(!jizhu::fullSyllables("wo t e s t de"));
    assert(jizhu::looksEnglish("something", false));
    assert(!jizhu::looksEnglish("something", true));
    assert(!jizhu::looksEnglish("abc", false));

    // Contractions and possessives recognized when full is false.
    assert(jizhu::looksEnglish("don't", false));
    assert(jizhu::looksEnglish("doesn't", false));
    assert(jizhu::looksEnglish("couldn't", false));
    assert(jizhu::looksEnglish("wouldn't", false));
    assert(jizhu::looksEnglish("shouldn't", false));
    assert(jizhu::looksEnglish("aren't", false));
    assert(jizhu::looksEnglish("mustn't", false));
    assert(jizhu::looksEnglish("you're", false));
    assert(jizhu::looksEnglish("could've", false));
    assert(jizhu::looksEnglish("might've", false));
    assert(jizhu::looksEnglish("he'll", false));
    assert(jizhu::looksEnglish("she'd", false));
    assert(jizhu::looksEnglish("today's", false));
    assert(jizhu::looksEnglish("friend's", false));
    assert(jizhu::looksEnglish("student's", false));
    assert(jizhu::looksEnglish("brother's", false));
    assert(jizhu::looksEnglish("dog's", false));
    // i'm is matched directly via englishWords rather than a wildcard 'm suffix.
    assert(jizhu::english("i'm"));
    assert(!jizhu::looksEnglish("i'm", false));

    // Full-syllable guard still rejects even valid contractions/possessives and Pinyin apostrophe words.
    assert(!jizhu::looksEnglish("don't", true));
    assert(!jizhu::looksEnglish("today's", true));
    assert(!jizhu::looksEnglish("xi'an", true));
    assert(!jizhu::looksEnglish("fang'an", true));

    // Pinyin apostrophe words, Pinyin abbreviations, partial Pinyin, and vowel-less initial strings remain non-English.
    assert(!jizhu::looksEnglish("xi'an", false));
    assert(!jizhu::looksEnglish("fang'an", false));
    assert(!jizhu::looksEnglish("fan'g", false));
    assert(!jizhu::looksEnglish("xi'a", false));
    assert(!jizhu::looksEnglish("chang'e", false));
    assert(!jizhu::looksEnglish("wo'm", false));
    assert(!jizhu::looksEnglish("ni'm", false));
    assert(!jizhu::looksEnglish("ta'm", false));
    assert(!jizhu::looksEnglish("wo'd", false));
    assert(!jizhu::looksEnglish("shi'd", false));
    assert(!jizhu::looksEnglish("bu'd", false));
    assert(!jizhu::looksEnglish("xi's", false));
    assert(!jizhu::looksEnglish("yi's", false));
    assert(!jizhu::looksEnglish("jin't", false));
    assert(!jizhu::looksEnglish("wen't", false));
    assert(!jizhu::looksEnglish("ban't", false));
    assert(!jizhu::looksEnglish("tian's", false));
    assert(!jizhu::looksEnglish("an'd", false));
    assert(!jizhu::looksEnglish("a's", false));
    assert(!jizhu::looksEnglish("i's", false));
    assert(!jizhu::looksEnglish("zh's", false));
    assert(!jizhu::looksEnglish("n't", false));
    assert(!jizhu::looksEnglish("sh'd", false));

    // Invalid apostrophe placements and unsupported suffixes return false.
    assert(!jizhu::looksEnglish("'", false));
    assert(!jizhu::looksEnglish("'s", false));
    assert(!jizhu::looksEnglish("'ve", false));
    assert(!jizhu::looksEnglish("don'", false));
    assert(!jizhu::looksEnglish("today'", false));
    assert(!jizhu::looksEnglish("a''s", false));
    assert(!jizhu::looksEnglish("don't's", false));
    assert(!jizhu::looksEnglish("we'd've", false));
    assert(!jizhu::looksEnglish("ba't", false));
    assert(!jizhu::looksEnglish("xi't", false));
    assert(!jizhu::looksEnglish("foo'bar", false));

    // Newly added common contractions are present in englishWords.
    for (auto contraction : {"doesn't", "aren't", "wasn't", "weren't", "hasn't", "hadn't",
                             "wouldn't", "couldn't", "shouldn't", "he's", "she's", "who's",
                             "where's", "here's", "we've", "they've", "he'll", "she'll",
                             "it'll", "they'll", "he'd", "she'd", "we'd", "they'd", "you'd"}) {
        assert(jizhu::english(contraction));
    }
}

void testHistoryPredict() {
    jizhu::History h;
    // Fill up to capacity with repeated, prefix, and one-edit entries.
    h.remember("jizhu", "机杼");
    h.remember("jizhu", "记住");
    h.remember("jizhu", "机杼");
    h.remember("jizhushuru", "机杼输入");
    h.remember("jizhi", "机智");
    for (int i = 0; i < 190; ++i) {
        h.remember("word" + std::string(1, char('a' + (i % 26))) +
                       std::string(1, char('a' + ((i / 26) % 26))),
                   "词");
    }

    auto pred = h.predict("jizhu");
    assert(pred.exact.text == "机杼");
    assert(pred.exact.kind == "personal");
    assert(pred.exact.spelling == "jizhu");
    assert(pred.exact.preferred == true);
    assert(pred.alternative.text == "机杼输入");
    assert(pred.alternative.kind == "completion");
    assert(pred.alternative.spelling == "jizhushuru");

    // One-edit correction when no exact or prefix exists.
    auto corr = h.predict("jizha");
    assert(corr.exact.text.empty());
    assert(corr.alternative.kind == "correction");
    assert(corr.alternative.text == "机杼");

    // Uppercase or non-lowercase inputs must return empty predictions (no false one-edit corrections).
    h.remember("nihao", "你好");
    h.remember("zhongguo", "中国");
    h.remember("xiexie", "谢谢");
    for (const char* rejected : {"Jizhu", "JIZHU", "JiZhu", "jizhU",
                                 "Nihao", "NIHAO", "Zhongguo", "Xiexie", "jizhu1"}) {
        auto emptyPred = h.predict(rejected);
        assert(emptyPred.exact.text.empty());
        assert(emptyPred.exact.kind.empty());
        assert(emptyPred.alternative.text.empty());
        assert(emptyPred.alternative.kind.empty());
    }

    // Tie-breaking prefers the most recent entry with equal count.
    jizhu::History tie;
    tie.remember("ceshi", "测试A");
    tie.remember("ceshi", "测试B");
    auto tiePred = tie.predict("ceshi");
    assert(tiePred.exact.text == "测试B");
    assert(tiePred.exact.preferred == false);
}

void testSpellingsCorrection() {
    TempDir tmp;
    {
        std::ofstream f(tmp.path / "pinyin_simp.dict.yaml");
        f << "图层\ttu ceng\t500\n";
        f << "机杼\tji zhu\t800\n";
        f << "方案\tfang an\t600\n";
        f << "方法\tfang fa\t400\n";
        f << "今天天气\tjin tian tian qi\t900\n";
        f << "张\tzhang\t1000\n";
        f << "中\tzhong\t1000\n";
        f << "好\thao\t1000\n";
        f << "占位\tafngaf\t1000\n";
        f << "成功\tcheng gong\t850\n";
        f << "应该\tying gai\t820\n";
        f << "刚刚\tgang gang\t750\n";
        f << "今年\tjin nian\t780\n";
    }
    {
        std::ofstream f(tmp.path / "jizhu.dict.yaml");
        f << "小红书\txiao hong shu\t700\n";
        f << "Osmat\tosmat\t1000\n";
        f << "张干\tzhanggan\t1000\n";
    }

    jizhu::Spellings spellings;
    assert(spellings.load(tmp.path));

    // Repeated letter English typo (both 2-arg and 3-arg overloads).
    auto eng = spellings.correction("helllo", "hel llo", false);
    assert(eng.kind == "english");
    assert(eng.text == "hello");
    assert(eng.spelling == "hello");
    auto eng2 = spellings.correction("helllo", "hel llo");
    assert(eng2.kind == "english" && eng2.text == "hello");

    // Adjacent transposition.
    auto trans = spellings.correction("tucneg", "tu c n e g", false);
    assert(trans.kind == "correction");
    assert(trans.spelling == "tuceng");
    assert(!trans.preferred);

    // Weight-zero single-syllable and single-token custom word transpositions.
    for (const auto& [typo, preedit, expected] :
         std::initializer_list<std::tuple<const char*, const char*, const char*>>{
             {"zhagn", "z h a g n", "zhang"},
             {"zhogn", "z h o g n", "zhong"},
             {"osamt", "o s a m t", "osmat"},
         }) {
        auto single = spellings.correction(typo, preedit, false);
        assert(single.kind == "correction");
        assert(single.spelling == expected);
        assert(!single.preferred);
    }

    // Weighted multi-syllable transposition outranks weight-zero matches regardless of swap order.
    auto zeroBeforeWeighted = spellings.correction("fangaf", "fang a f", false);
    assert(zeroBeforeWeighted.kind == "correction");
    assert(zeroBeforeWeighted.spelling == "fangfa");
    assert(!zeroBeforeWeighted.preferred);
    auto weightedBeforeZero = spellings.correction("afngfa", "a f n g fa", false);
    assert(weightedBeforeZero.kind == "correction");
    assert(weightedBeforeZero.spelling == "fangfa");
    assert(!weightedBeforeZero.preferred);

    // Single-syllable weight-zero deletion guard still skips abbreviations like hhao.
    auto abbrev = spellings.correction("hhao", "h hao", false);
    assert(abbrev.spelling.empty() && !abbrev.preferred);

    // Repeated letter pinyin correction.
    auto dup = spellings.correction("jizhhhu", "ji z h h h u", false);
    assert(dup.kind == "correction" && dup.spelling == "jizhhu" && dup.preferred);
    auto dup2 = spellings.correction("jizhhu", "ji z h h u", false);
    assert(dup2.kind == "correction");
    assert(dup2.spelling == "jizhu");
    assert(dup2.preferred);
    auto multi = spellings.correction("nihaoshiijie", "ni hao shii jie", true);
    assert(multi.kind == "correction" && multi.spelling == "nihaoshijie" && multi.preferred);

    // Boundary-consonant transpositions must outrank unverified repeated-letter deletions.
    for (const auto& [typo, preedit, expected] :
         std::initializer_list<std::tuple<const char*, const char*, const char*>>{
             {"chenggogn", "cheng g o g n", "chenggong"},
             {"yinggia", "ying g i a", "yinggai"},
             {"ganggagn", "gang g a g n", "ganggang"},
             {"jinnain", "jin n a i n", "jinnian"},
         }) {
        auto boundary = spellings.correction(typo, preedit, false);
        assert(boundary.kind == "correction");
        assert(boundary.spelling == expected);
        assert(!boundary.preferred);
    }

    // Weight-zero dictionary transposition outranks an unverified repeated-letter deletion.
    auto zeroTrans = spellings.correction("zhanggna", "zhang g n a", false);
    assert(zeroTrans.kind == "correction");
    assert(zeroTrans.spelling == "zhanggan");
    assert(!zeroTrans.preferred);

    // Unverified repeated-letter deletion must not shadow a verified non-repeated deletion.
    auto verifiedAfterUnverified = spellings.correction("gangganxg", "gang gan x g", false);
    assert(verifiedAfterUnverified.kind == "correction");
    assert(verifiedAfterUnverified.spelling == "ganggang");
    assert(!verifiedAfterUnverified.preferred);
    auto verifiedBeforeUnverified = spellings.correction("xganggang", "x gang gang", false);
    assert(verifiedBeforeUnverified.kind == "correction");
    assert(verifiedBeforeUnverified.spelling == "ganggang");
    assert(!verifiedBeforeUnverified.preferred);

    // Two unverified repeated-letter deletions with no dictionary match keep first-match order.
    auto twoUnverified = spellings.correction("jiizhhhu", "j i i z h h h u", false);
    assert(twoUnverified.kind == "correction");
    assert(twoUnverified.spelling == "jizhhhu");
    assert(twoUnverified.preferred);

    // Unlisted 7+ letter doubled-letter English words must not emit unverified preferred corrections.
    for (const auto& [word, preedit] : std::initializer_list<std::pair<const char*, const char*>>{
             {"install", "in s t a l l"},
             {"process", "p r o c e s s"},
             {"between", "be t w e e n"},
             {"different", "di f f e r e n t"},
             {"setting", "se t t i n g"},
         }) {
        auto skipped = spellings.correction(word, preedit, false);
        assert(skipped.spelling.empty() && !skipped.preferred);
    }

    // 64-character non-matching input returns empty suggestion.
    std::string longInput(64, 'a');
    for (size_t i = 0; i < longInput.size(); ++i) longInput[i] = char('b' + (i % 20));
    auto none = spellings.correction(longInput, longInput, false);
    assert(none.spelling.empty());
}

struct FakeSession {
    std::string schema = "jizhu";
    std::string input;
    std::string preedit;
    std::string commit;
    std::vector<std::string> candidates;
    size_t caret = 0;
};

struct FakeRime {
    static inline RimeSessionId nextId = 1;
    static inline std::map<RimeSessionId, FakeSession> sessions;
    static inline bool rejectPrivateSchema = false;
    static inline int processKeyOnLearning = 0;
    static inline int selectOnLearning = 0;
    static inline int selectOnPrivate = 0;
    static inline std::vector<std::string> probeSchemas;
    static inline RimeCandidate tempCandidate{};

    static void reset() {
        nextId = 1;
        sessions.clear();
        rejectPrivateSchema = false;
        processKeyOnLearning = 0;
        selectOnLearning = 0;
        selectOnPrivate = 0;
        probeSchemas.clear();
    }

    static void updateCandidates(FakeSession& s) {
        s.candidates.clear();
        if (s.input == "jizhu") {
            s.preedit = "ji zhu";
            s.candidates.push_back(s.schema == "jizhu_private" ? "记住" : "集注");
        } else if (s.input == "jizhhu") {
            s.preedit = "ji z h h u";
            s.candidates.push_back("鸡");
        } else if (s.input == "jiekou") {
            s.preedit = "jie kou";
            s.candidates.push_back("接口");
        } else if (s.input == "wode") {
            s.preedit = "wo de";
            s.candidates.push_back("我的");
        } else if (s.input == "yong") {
            s.preedit = "yong";
            s.candidates.push_back("用");
        } else if (s.input == "ding") {
            s.preedit = "ding";
            s.candidates.push_back("定");
        } else if (s.input == "you") {
            s.preedit = "you";
            s.candidates.push_back("有");
        } else if (s.input == "can") {
            s.preedit = "can";
            s.candidates.push_back("参");
        } else {
            s.preedit = s.input;
        }
    }

    static RimeSessionId createSession() {
        RimeSessionId id = nextId++;
        sessions[id] = FakeSession{};
        return id;
    }

    static Bool destroySession(RimeSessionId id) {
        return sessions.erase(id) ? True : False;
    }

    static Bool getCurrentSchema(RimeSessionId id, char* buf, size_t size) {
        auto it = sessions.find(id);
        if (it == sessions.end() || size == 0) return False;
        std::strncpy(buf, it->second.schema.c_str(), size - 1);
        buf[size - 1] = '\0';
        return True;
    }

    static Bool selectSchema(RimeSessionId id, const char* schema) {
        auto it = sessions.find(id);
        if (it == sessions.end() || !schema) return False;
        if (rejectPrivateSchema && std::string_view(schema) == "jizhu_private") return False;
        it->second.schema = schema;
        if (id > 1) probeSchemas.push_back(schema);
        return True;
    }

    static const char* getVersion() { return "fake-rime"; }

    static size_t getCaretPos(RimeSessionId id) {
        auto it = sessions.find(id);
        return it == sessions.end() ? 0 : it->second.caret;
    }

    static void setCaretPos(RimeSessionId id, size_t pos) {
        auto it = sessions.find(id);
        if (it != sessions.end()) it->second.caret = std::min(pos, it->second.input.size());
    }

    static Bool processKey(RimeSessionId id, int code, int) {
        auto it = sessions.find(id);
        if (it == sessions.end()) return False;
        if (it->second.schema == "jizhu") ++processKeyOnLearning;
        if (code >= 'a' && code <= 'z') {
            it->second.input.insert(it->second.caret, 1, char(code));
            ++it->second.caret;
            updateCandidates(it->second);
            return True;
        }
        return False;
    }

    static Bool selectCandidate(RimeSessionId id, size_t index) {
        auto it = sessions.find(id);
        if (it == sessions.end() || index >= it->second.candidates.size()) return False;
        if (it->second.schema == "jizhu") ++selectOnLearning;
        else if (it->second.schema == "jizhu_private") ++selectOnPrivate;
        it->second.commit = it->second.candidates[index];
        it->second.input.clear();
        it->second.preedit.clear();
        it->second.candidates.clear();
        it->second.caret = 0;
        return True;
    }

    static Bool commitComposition(RimeSessionId) { return True; }

    static Bool getCommit(RimeSessionId id, RimeCommit* commit) {
        auto it = sessions.find(id);
        if (it == sessions.end() || it->second.commit.empty()) return False;
        commit->text = const_cast<char*>(it->second.commit.c_str());
        return True;
    }

    static Bool freeCommit(RimeCommit*) { return True; }

    static void clearComposition(RimeSessionId id) {
        auto it = sessions.find(id);
        if (it == sessions.end()) return;
        it->second.input.clear();
        it->second.preedit.clear();
        it->second.candidates.clear();
        it->second.commit.clear();
        it->second.caret = 0;
    }

    static Bool candidateListFromIndex(RimeSessionId id, RimeCandidateListIterator* it, int index) {
        auto found = sessions.find(id);
        if (found == sessions.end()) return False;
        it->ptr = &found->second;
        it->index = index - 1;
        return True;
    }

    static Bool candidateListNext(RimeCandidateListIterator* it) {
        auto* s = static_cast<FakeSession*>(it->ptr);
        int next = it->index + 1;
        if (!s || next < 0 || static_cast<size_t>(next) >= s->candidates.size()) return False;
        it->index = next;
        it->candidate.text = const_cast<char*>(s->candidates[static_cast<size_t>(next)].c_str());
        return True;
    }

    static void candidateListEnd(RimeCandidateListIterator*) {}

    static Bool setInput(RimeSessionId id, const char* input) {
        auto it = sessions.find(id);
        if (it == sessions.end() || !input) return False;
        it->second.input = input;
        it->second.caret = it->second.input.size();
        updateCandidates(it->second);
        return True;
    }

    static const char* getInput(RimeSessionId id) {
        auto it = sessions.find(id);
        return it == sessions.end() ? "" : it->second.input.c_str();
    }

    static Bool getContext(RimeSessionId id, RimeContext* ctx) {
        auto it = sessions.find(id);
        if (it == sessions.end()) return False;
        ctx->composition.preedit = const_cast<char*>(it->second.preedit.c_str());
        ctx->composition.sel_start = 0;
        ctx->composition.cursor_pos = static_cast<int>(it->second.preedit.size());
        if (!it->second.candidates.empty()) {
            tempCandidate.text = const_cast<char*>(it->second.candidates[0].c_str());
            ctx->menu.num_candidates = 1;
            ctx->menu.candidates = &tempCandidate;
            ctx->commit_text_preview = tempCandidate.text;
        } else {
            ctx->menu.num_candidates = 0;
            ctx->menu.candidates = nullptr;
            ctx->commit_text_preview = nullptr;
        }
        return True;
    }

    static Bool freeContext(RimeContext*) { return True; }

    static RimeApi makeApi() {
        RimeApi api{};
        api.create_session = &createSession;
        api.destroy_session = &destroySession;
        api.get_current_schema = &getCurrentSchema;
        api.select_schema = &selectSchema;
        api.get_version = &getVersion;
        api.get_caret_pos = &getCaretPos;
        api.set_caret_pos = &setCaretPos;
        api.process_key = &processKey;
        api.select_candidate = &selectCandidate;
        api.commit_composition = &commitComposition;
        api.get_commit = &getCommit;
        api.free_commit = &freeCommit;
        api.clear_composition = &clearComposition;
        api.candidate_list_from_index = &candidateListFromIndex;
        api.candidate_list_next = &candidateListNext;
        api.candidate_list_end = &candidateListEnd;
        api.set_input = &setInput;
        api.get_input = &getInput;
        api.get_context = &getContext;
        api.free_context = &freeContext;
        return api;
    }
};

void testComposerNoLearning() {
    TempDir tmp;
    {
        std::ofstream f(tmp.path / "pinyin_simp.dict.yaml");
        f << "机杼\tji zhu\t800\n";
    }
    {
        std::ofstream f(tmp.path / "jizhu.dict.yaml");
        f << "记住\tji zhu\t700\n";
    }
    jizhu::Spellings spellings;
    assert(spellings.load(tmp.path));

    FakeRime::reset();
    RimeApi api = FakeRime::makeApi();
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());
    assert(!composer.noLearning());

    composer.history.remember("jizhu", "机杼");
    composer.history.remember("jizhu", "机杼");
    composer.history.remember("jizhushuru", "机杼输入");

    // Normal mode uses history.predict() and learning schema.
    for (char c : std::string_view("jizhu")) assert(composer.key(c));
    auto normalView = composer.view();
    assert(normalView.candidates.size() >= 2);
    assert(normalView.candidates[0] == "机杼");
    assert(normalView.candidates[1] == "机杼输入");

    // No-learning mode switches to jizhu_private, skips history.predict(), and never selects on jizhu.
    assert(composer.setNoLearning(true));
    assert(composer.noLearning());
    composer.clear(false);
    FakeRime::selectOnLearning = 0;
    FakeRime::selectOnPrivate = 0;
    for (char c : std::string_view("jizhu")) assert(composer.key(c));
    auto privateView = composer.view();
    assert(privateView.candidates.size() == 1);
    assert(privateView.candidates[0] == "记住");
    assert(composer.select(0));
    assert(composer.takeCommit() == "记住");
    assert(FakeRime::selectOnLearning == 0);
    assert(FakeRime::selectOnPrivate == 1);

    // Typo correction in no-learning mode skips history.predict() and probes on jizhu_private.
    composer.clear(false);
    for (char c : std::string_view("jizhhu")) assert(composer.key(c));
    auto typoView = composer.view();
    assert(!typoView.candidates.empty());
    assert(typoView.candidates[0] == "记住");
    assert(!FakeRime::probeSchemas.empty());
    assert(FakeRime::probeSchemas.back() == "jizhu_private");

    // Returning to normal mode restores jizhu schema and personal history.
    assert(composer.setNoLearning(false));
    assert(!composer.noLearning());
    composer.clear(false);
    for (char c : std::string_view("jizhu")) assert(composer.key(c));
    assert(composer.view().candidates[0] == "机杼");

    // Fail-closed: if jizhu_private cannot be selected, no-learning blocks Rime input/selection.
    composer.clear(false);
    FakeRime::rejectPrivateSchema = true;
    FakeRime::processKeyOnLearning = 0;
    FakeRime::selectOnLearning = 0;
    assert(!composer.setNoLearning(true));
    assert(!composer.key('j'));
    assert(!composer.select(0));
    assert(FakeRime::processKeyOnLearning == 0);
    assert(FakeRime::selectOnLearning == 0);

    // Leaving failed private mode restores normal jizhu session.
    FakeRime::rejectPrivateSchema = false;
    assert(composer.setNoLearning(false));
    composer.clear(false);
    for (char c : std::string_view("jizhu")) assert(composer.key(c));
    assert(composer.view().candidates[0] == "机杼");
}

void testEnglishCaseAndMode() {
    // Direct unit tests for englishCase(): require >= 2 uppercase ASCII letters and 0 lowercase letters for caps.
    assert(jizhu::englishCase("I'", "i'm") == "I'm");
    assert(jizhu::englishCase("I'", "i'll") == "I'll");
    assert(jizhu::englishCase("I'", "i've") == "I've");
    assert(jizhu::englishCase("I'", "i'd") == "I'd");
    assert(jizhu::englishCase("I'M", "i'm") == "I'M");
    assert(jizhu::englishCase("I'L", "i'll") == "I'LL");
    assert(jizhu::englishCase("HE'", "he's") == "HE'S");
    assert(jizhu::englishCase("DON'T", "don't") == "DON'T");
    assert(jizhu::englishCase("DON'", "don't") == "DON'T");
    assert(jizhu::englishCase("WROLD", "world") == "WORLD");
    assert(jizhu::englishCase("OK", "okay") == "OKAY");
    assert(jizhu::englishCase("OK", "ok") == "OK");
    assert(jizhu::englishCase("O'", "o'clock") == "O'clock");
    assert(jizhu::englishCase("''", "i'm") == "i'm");
    assert(jizhu::englishCase("''", "word") == "word");
    assert(jizhu::englishCase("Hel", "hello") == "Hello");
    assert(jizhu::englishCase("he", "HelpDesk") == "HelpDesk");
    assert(jizhu::englishCase("I", "i'm") == "I'm");

    // Cross-platform Composer English mode regression tests via FakeRime.
    jizhu::Spellings spellings;
    FakeRime::reset();
    RimeApi api = FakeRime::makeApi();
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());
    assert(composer.setEnglishMode(true));

    auto type = [&](std::string_view letters) {
        composer.clear();
        for (char letter : letters) assert(composer.key(letter));
        return composer.view();
    };

    // Single uppercase + apostrophe ("I'") suggests mixed-case contractions, not all-caps.
    auto view = type("I'");
    assert(view.candidates == (std::vector<std::string>{"I'", "I'm", "I'll", "I've", "I'd"}));
    assert(view.hint == "2 补全 I'm");
    assert(composer.select(1) && composer.takeCommit() == "I'm");
    assert(composer.selection().spelling == "i'm");

    // Two or more uppercase letters with apostrophe or typo still trigger all-caps mode.
    view = type("I'L");
    assert(view.candidates.size() >= 2 && view.candidates[0] == "I'L" && view.candidates[1] == "I'LL");
    assert(composer.select(1) && composer.takeCommit() == "I'LL");

    view = type("I'M");
    assert(!view.candidates.empty() && view.candidates[0] == "I'M");

    view = type("DON'");
    assert(view.candidates.size() >= 2 && view.candidates[0] == "DON'" && view.candidates[1] == "DON'T");
    assert(composer.select(1) && composer.takeCommit() == "DON'T");

    view = type("DON'T");
    assert(!view.candidates.empty() && view.candidates[0] == "DON'T");

    view = type("WROLD");
    assert(view.candidates.size() >= 2 && view.candidates[1] == "WORLD");
    assert(view.hint == "2 纠错 WORLD");

    view = type("OK");
    assert(view.candidates.size() >= 2 && view.candidates[0] == "OK" && view.candidates[1] == "OKAY");

    // Title-case and single uppercase + apostrophe ("O'") preserve mixed case.
    view = type("Hel");
    assert(view.candidates.size() >= 3 && view.candidates[0] == "Hel" && view.candidates[1] == "Hello" &&
           view.candidates[2] == "Help");

    composer.setHabits({{"o'clock", "english", "o'clock"}, {"HelpDesk", "english", "helpdesk"}});
    view = type("O'");
    assert(view.candidates.size() >= 2 && view.candidates[0] == "O'" && view.candidates[1] == "O'clock");

    view = type("he");
    assert(view.candidates.size() >= 2 && view.candidates[0] == "he" && view.candidates[1] == "HelpDesk");
}

void testComposerEnglishRanking() {
    jizhu::Spellings spellings;
    FakeRime::reset();
    RimeApi api = FakeRime::makeApi();
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());
    assert(composer.setEnglishMode(true));

    auto type = [&](std::string_view letters) {
        composer.clear();
        for (char c : letters) assert(composer.key(c));
        return composer.view();
    };

    // Common-tier exact prefix completions rank ahead of 1-edit typo corrections in slot 2.
    for (auto [input, expected] : std::initializer_list<std::pair<const char*, const char*>>{
             {"stat", "state"},
             {"mar", "market"},
             {"form", "former"},
             {"cand", "candidate"},
             {"Stat", "State"},
             {"CAND", "CANDIDATE"},
             {"Breakf", "Breakfast"}}) {
        auto v = type(input);
        assert(v.candidates.size() >= 2);
        assert(v.candidates[0] == input);
        assert(v.candidates[1] == expected);
        assert(v.hint == std::string("2 补全 ") + expected);
    }

    // Rare-prefix typos keep priority 1-edit corrections in slot 2 ahead of tail-tier prefix words.
    for (auto [input, expected] : std::initializer_list<std::pair<const char*, const char*>>{
             {"teh", "the"},
             {"WROLD", "WORLD"},
             {"helo", "hello"},
             {"restuarant", "restaurant"},
             {"delivry", "delivery"},
             {"xreakfast", "breakfast"},
             {"APPOINTMNET", "APPOINTMENT"}}) {
        auto v = type(input);
        assert(v.candidates.size() >= 2);
        assert(v.candidates[0] == input);
        assert(v.candidates[1] == expected);
        assert(v.hint == std::string("2 纠错 ") + expected);
    }

    // Tail-tier exact prefix matches still appear after priority typo corrections.
    {
        auto v = type("teh");
        assert(std::find(v.candidates.begin(), v.candidates.end(), "tehran") != v.candidates.end());
        auto tailOnly = type("tehr");
        assert(tailOnly.candidates.size() >= 2);
        assert(tailOnly.candidates[1] == "tehran");
        assert(tailOnly.hint == "2 补全 tehran");
    }

    // Apostrophe inputs preserve priority completions and corrections without out-of-bounds scans.
    {
        auto v = type("don'");
        assert(v.candidates.size() >= 2);
        assert(v.candidates[1] == "don't");
        assert(v.hint == "2 补全 don't");
        auto typo = type("don'x");
        assert(typo.candidates.size() >= 2);
        assert(typo.candidates[1] == "don't");
        assert(typo.hint == "2 纠错 don't");
    }

    // Exact candidate list equivalence across common prefixes, tail prefixes, bottom-10% typos,
    // changed-initial typos, apostrophe inputs, and inputs longer than englishMaxWordLength.
    {
        auto v = type("stat");
        assert(v.candidates == (std::vector<std::string>{
            "stat", "state", "states", "station", "statement", "status", "stated", "statistics", "stations"}));
        assert(v.hint == "2 补全 state");
    }
    {
        auto v = type("tehr");
        assert(v.candidates == (std::vector<std::string>{"tehr", "tehran", "tear", "ter", "teh", "ther"}));
        assert(v.hint == "2 补全 tehran");
    }
    {
        auto v = type("teh");
        assert(v.candidates == (std::vector<std::string>{"teh", "the", "tehran"}));
        assert(v.hint == "2 纠错 the");
    }
    {
        auto v = type("xreakfast");
        assert(v.candidates == (std::vector<std::string>{"xreakfast", "breakfast"}));
        assert(v.hint == "2 纠错 breakfast");
    }
    {
        auto v = type("statistcs");
        assert(v.candidates == (std::vector<std::string>{"statistcs", "statistics"}));
        assert(v.hint == "2 纠错 statistics");
    }
    {
        auto v = type("don'");
        assert(v.candidates == (std::vector<std::string>{"don'", "don't", "done"}));
        assert(v.hint == "2 补全 don't");
        auto typo = type("don'x");
        assert(typo.candidates == (std::vector<std::string>{"don'x", "don't"}));
        assert(typo.hint == "2 纠错 don't");
    }
    {
        // Inputs at englishMaxWordLength + 1 still find 1-edit corrections; longer inputs clamp safely.
        auto maxPlusOne = type("telecommunicationsx");
        assert(maxPlusOne.candidates == (std::vector<std::string>{"telecommunicationsx", "telecommunications"}));
        assert(maxPlusOne.hint == "2 纠错 telecommunications");

        auto maxPlusTwo = type("internationalization");
        assert(maxPlusTwo.candidates == (std::vector<std::string>{"internationalization"}));
        assert(maxPlusTwo.hint.empty());

        auto veryLong = type("abcdefghijklmnopqrstuvwxyz");
        assert(veryLong.candidates == (std::vector<std::string>{"abcdefghijklmnopqrstuvwxyz"}));
        assert(veryLong.hint.empty());
    }

    // Personal English habits stay ahead of dictionary candidates and respect setNoLearning(true).
    composer.setHabits({{"StatHub", "english", "stathub"}});
    {
        auto v = type("stat");
        assert(v.candidates.size() >= 3);
        assert(v.candidates[1] == "StatHub");
        assert(v.candidates[2] == "state");
        assert(v.hint == "2 补全 StatHub");
    }
    assert(composer.setNoLearning(true));
    {
        auto v = type("stat");
        assert(v.candidates.size() >= 2);
        assert(v.candidates[1] == "state");
        assert(v.hint == "2 补全 state");
        assert(std::find(v.candidates.begin(), v.candidates.end(), "StatHub") == v.candidates.end());
    }
    assert(composer.setNoLearning(false));
    composer.setHabits({});
}

void testComposerEnglishExactMatch() {
    jizhu::Spellings spellings;
    FakeRime::reset();
    RimeApi api = FakeRime::makeApi();
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());
    assert(composer.setEnglishMode(true));

    auto typeWord = [&](std::string_view letters) {
        composer.clear(false);
        for (char c : letters) assert(composer.key(c));
        return composer.view();
    };

    // Valid English words (from englishCompletions, commonFirst, tailFirst, contractions,
    // and mixed/upper case) must never emit typo corrections ("2 纠错") or non-prefix 1-edit neighbors.
    for (std::string_view word : {"hello", "sorry", "from", "money", "don't", "it's", "getting",
                                  "HELLO", "Hello", "patch", "laser", "valve", "sends", "receives",
                                  "appreciated", "staring", "boot", "shoe", "Patch", "LASER"}) {
        auto view = typeWord(word);
        assert(!view.candidates.empty());
        assert(view.candidates[0] == word);
        assert(view.hint.find("2 纠错") == std::string::npos);
        const auto lower = jizhu::lowerEnglish(std::string(word));
        for (size_t i = 1; i < view.candidates.size(); ++i) {
            const auto candLower = jizhu::lowerEnglish(view.candidates[i]);
            assert(candLower.compare(0, lower.size(), lower) == 0);
        }
    }

    // Valid words with longer dictionary completions still surface prefix completions
    // for both commonFirst and tailFirst words.
    {
        auto view = typeWord("form");
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == "form");
        assert(view.candidates[1] == "former");
        assert(view.hint == "2 补全 former");
    }
    {
        auto view = typeWord("patch");
        assert(view.candidates == (std::vector<std::string>{"patch", "patches", "patched"}));
        assert(view.hint == "2 补全 patches");
    }
    {
        auto view = typeWord("telecommunications");
        assert(view.candidates == (std::vector<std::string>{"telecommunications"}));
        assert(view.hint.empty());
    }

    // Genuine typos and missing-apostrophe contractions (even when the apostrophe-less
    // spelling appears in englishCompletions, commonFirst, or tailFirst top 90%) still
    // surface priority corrections while keeping the raw input in slot 1.
    for (const auto& [typo, expected, expectedHint] :
         std::initializer_list<std::tuple<const char*, const char*, const char*>>{
             {"helo", "hello", "2 纠错 hello"},
             {"WROLD", "WORLD", "2 纠错 WORLD"},
             {"teh", "the", "2 纠错 the"},
             {"don'x", "don't", "2 纠错 don't"},
             {"isnt", "isn't", "2 纠错 isn't"},
             {"didnt", "didn't", "2 纠错 didn't"},
             {"havent", "haven't", "2 纠错 haven't"},
             {"wouldnt", "wouldn't", "2 纠错 wouldn't"},
             {"doesnt", "doesn't", "2 纠错 doesn't"},
             {"youre", "you're", "2 纠错 you're"},
             {"Isnt", "Isn't", "2 纠错 Isn't"},
             {"WOULDNT", "WOULDN'T", "2 纠错 WOULDN'T"},
             {"dont", "don't", "2 纠错 don't"},
             {"thats", "that's", "2 纠错 that's"},
             {"lets", "let's", "2 纠错 let's"},
             {"cant", "can't", "2 纠错 can't"},
             {"ill", "i'll", "2 纠错 i'll"},
             {"shell", "she'll", "2 纠错 she'll"},
             {"shed", "she'd", "2 纠错 she'd"},
             {"its", "it's", "2 纠错 it's"},
             {"well", "we'll", "2 纠错 we'll"},
             {"Dont", "Don't", "2 纠错 Don't"},
             {"DONT", "DON'T", "2 纠错 DON'T"},
             {"Cant", "Can't", "2 纠错 Can't"},
             {"Thats", "That's", "2 纠错 That's"},
             {"Lets", "Let's", "2 纠错 Let's"},
         }) {
        auto view = typeWord(typo);
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == typo);
        assert(view.candidates[1] == expected);
        assert(view.hint == expectedHint);
    }

    // Valid words that also have Step 1 priority prefix completions keep raw input in slot 1,
    // priority completions next, and still surface their missing-apostrophe contractions.
    for (const auto& [word, prefixCompletion, contraction] :
         std::initializer_list<std::tuple<const char*, const char*, const char*>>{
             {"hell", "hello", "he'll"},
             {"were", "weren't", "we're"},
         }) {
        auto view = typeWord(word);
        assert(view.candidates.size() >= 3);
        assert(view.candidates[0] == word);
        assert(view.candidates[1] == prefixCompletion);
        assert(view.candidates[2] == contraction);
        assert(view.hint == std::string("2 补全 ") + prefixCompletion);
    }

    // Personal habits: mixed-case exact match surfaces override and suppresses typo corrections,
    // apostrophe habits surface on missing-apostrophe input, and all habits respect noLearning.
    composer.setHabits({{"iPhone", "english", "iphone"},
                        {"hellx", "english", "hellx"},
                        {"O'Reilly", "english", "o'reilly"}});
    {
        auto view = typeWord("iphone");
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == "iphone");
        assert(view.candidates[1] == "iPhone");
        assert(view.hint == "2 补全 iPhone");
    }
    {
        auto view = typeWord("hellx");
        assert(view.candidates.size() == 1);
        assert(view.candidates[0] == "hellx");
        assert(view.hint.empty());
    }
    {
        auto view = typeWord("oreilly");
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == "oreilly");
        assert(view.candidates[1] == "O'Reilly");
        assert(view.hint == "2 纠错 O'Reilly");
    }

    assert(composer.setNoLearning(true));
    {
        auto view = typeWord("iphone");
        assert(std::find(view.candidates.begin(), view.candidates.end(), "iPhone") ==
               view.candidates.end());
    }
    {
        auto view = typeWord("hellx");
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == "hellx");
        assert(view.candidates[1] == "hello");
        assert(view.hint == "2 纠错 hello");
    }
    {
        auto view = typeWord("oreilly");
        assert(std::find(view.candidates.begin(), view.candidates.end(), "O'Reilly") ==
               view.candidates.end());
    }
    assert(composer.setNoLearning(false));
    composer.setHabits({});
}

void testComposerMixedCaseInEnglishContext() {
    jizhu::Spellings spellings;
    FakeRime::reset();
    RimeApi api = FakeRime::makeApi();
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());
    assert(!composer.englishMode());

    auto type = [&](std::string_view letters) {
        for (char c : letters) assert(composer.key(c));
        return composer.view();
    };
    auto activateEnglishContext = [&]() {
        composer.clear(false);
        auto view = type("OpenAI");
        assert(!view.candidates.empty() && view.candidates[0] == "OpenAI");
        assert(composer.select(0, jizhu::Confirm::space));
        assert(composer.takeCommit() == "OpenAI ");
        assert(composer.selection().kind == "english");
        assert(composer.englishContext());
    };

    // Explicitly mixed-case Chinese-English inputs still compose when englishContext_ is active,
    // with the literal input preserved in slot 2.
    for (auto [input, expected] : std::initializer_list<std::pair<const char*, const char*>>{
             {"APIjiekou", "API接口"},
             {"wodePDF", "我的PDF"},
             {"yongGitHub", "用GitHub"},
             {"youAPI", "有API"},
             {"youPR", "有PR"},
             {"youGitHub", "有GitHub"},
             {"canAPI", "参API"}}) {
        activateEnglishContext();
        auto view = type(input);
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == expected);
        assert(view.candidates[1] == input);

        // Selecting slot 2 (literal English fallback) keeps englishContext_ active.
        assert(composer.select(1));
        assert(composer.takeCommit() == input);
        assert(composer.selection().kind == "english");
        assert(composer.englishContext());

        // Selecting slot 1 (mixed candidate) resets englishContext_ to false.
        view = type(input);
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == expected);
        assert(view.candidates[1] == input);
        assert(composer.select(0));
        assert(composer.takeCommit() == expected);
        assert(composer.selection().kind == "mixed");
        assert(!composer.englishContext());
    }

    // Pure English continuations (short words, lowercase, TitleCase, ALL-CAPS) still bypass
    // Composer::mixed and stay literal English in slot 1.
    for (const char* input : {"is", "api", "hello", "wodepdf", "funding", "Funding", "FUNDING", "API",
                              "ThankYou", "YouAre", "CanNot", "ForYou", "ToPDF", "ToAPI", "APITo",
                              "PDFTest", "you", "can", "cannot"}) {
        activateEnglishContext();
        auto view = type(input);
        assert(!view.candidates.empty());
        assert(view.candidates[0] == input);
        assert(composer.select(0));
        assert(composer.takeCommit() == input);
        assert(composer.selection().kind == "english");
        assert(composer.englishContext());
    }
}

#ifdef _WIN32
// The Windows test build places librime and the shared dictionaries next to this executable.
void testComposer(const std::filesystem::path& folder) {
    TempDir profile;
    const auto shared = folder / "rime";
    auto library = LoadLibraryW((folder / "rime.dll").c_str());
    assert(library);
    auto getApi = reinterpret_cast<decltype(&rime_get_api)>(
        reinterpret_cast<void*>(GetProcAddress(library, "rime_get_api")));
    assert(getApi);
    auto api = getApi();
    jizhu::Spellings spellings;
    assert(spellings.load(shared));
    assert(jizhu::initialize(api, shared.string(), profile.path.string(), true));
    {
        jizhu::Composer composer(api, spellings);
        assert(composer.ready() && !composer.englishMode());
        auto type = [&](std::string_view letters) {
            for (char letter : letters) assert(composer.key(letter));
            return composer.view().candidates;
        };
        assert(composer.setEnglishMode(true));
        auto words = type("Hel");
        assert(words[0] == "Hel" && words[1] == "Hello" && words[2] == "Help");
        assert(!composer.setEnglishMode(false));
        assert(composer.select(0, jizhu::Confirm::space));
        assert(composer.takeCommit() == "Hel " && composer.selection().kind == "english");
        assert(type("WROLD").at(1) == "WORLD");
        assert(composer.view().hint == "2 纠错 WORLD");
        assert(composer.select(1) && composer.takeCommit() == "WORLD");
        assert(composer.selection().spelling == "world");
        words = type("I'");
        assert(words == (std::vector<std::string>{"I'", "I'm", "I'll", "I've", "I'd"}));
        assert(composer.view().hint == "2 补全 I'm");
        assert(composer.select(1) && composer.takeCommit() == "I'm");
        assert(composer.selection().spelling == "i'm");
        assert(type("helo").at(1) == "hello");
        assert(composer.select(0, jizhu::Confirm::space) && composer.takeCommit() == "helo ");
        for (auto [input, expected] : std::initializer_list<std::pair<const char*, const char*>>{
                 {"Breakf", "Breakfast"}, {"restuarant", "restaurant"}, {"delivry", "delivery"},
                 {"xreakfast", "breakfast"}, {"APPOINTMNET", "APPOINTMENT"}, {"teh", "the"}}) {
            assert(type(input).at(1) == expected);
            assert(composer.select(1) && composer.takeCommit() == expected);
        }
        composer.clear();
        assert(composer.englishMode());
        type("don'x");
        composer.move(4);
        assert(composer.key(0xffff) && composer.key('t'));
        assert(composer.view().preedit == "don't");
        composer.move(3);
        assert(composer.key(0xff08) && composer.key('N'));
        assert(composer.view().input == "doN't" && composer.caret() == 3);
        composer.clear();
        assert(type(std::string(65, 'X')).size() == 1);
        assert(composer.select(0, jizhu::Confirm::space));
        assert(composer.takeCommit() == std::string(65, 'X') + " ");

        composer.setHabits({{"HelpDesk", "english", "helpdesk"}, {"赫", "pinyin", "he"}});
        words = type("he");
        assert(words[0] == "he" && words[1] == "HelpDesk" && words[2] == "hello");
        assert(composer.setNoLearning(true));
        words = type("he");
        assert(std::find(words.begin(), words.end(), "HelpDesk") == words.end());
        composer.clear();
        assert(composer.setEnglishMode(false));
        assert(type("he").at(0) == "和");
        assert(composer.setNoLearning(false));
        assert(composer.setEnglishMode(true));
        assert(type("he").at(1) == "HelpDesk");
        composer.setHabits({{"help", "english", "help"}, {"赫", "pinyin", "he"}});
        words = composer.view().candidates;
        assert(words[1] == "help" && std::count(words.begin(), words.end(), "help") == 1);
        assert(std::find(words.begin(), words.end(), "HelpDesk") == words.end());
        assert(composer.select(1, jizhu::Confirm::punctuation) && composer.takeCommit() == "help");
        assert(composer.setEnglishMode(false));
        assert(type("he").at(0) == "赫");
        composer.setHabits({});
        assert(composer.view().candidates.at(0) == "和");
        composer.setHabits({{"赫", "pinyin", "he"}});
        assert(composer.select(0) && composer.takeCommit() == "赫");
        assert(composer.selection().kind == "pinyin");
        composer.setHabits({{"你好", "pinyin", "nihaos"}, {"示例", "pinyin", "nihaoshijie"}});
        assert(type("nihaohello").at(0) == "你好hello");
        composer.clear();
        words = type("nihaos");
        assert(words.at(0) == "你好" && std::count(words.begin(), words.end(), "你好") == 1);
        assert(composer.select(0));
        assert(composer.takeCommit().empty());
        assert(type("hijie").at(0) == "世界");
        assert(composer.select(0) && composer.takeCommit() == "你好世界");
    }
    api->finalize();
    FreeLibrary(library);
}
#endif

}  // namespace

int main(int, [[maybe_unused]] char** argv) {
    testSortedTablesAndLookups();
    testHistoryPredict();
    testSpellingsCorrection();
    testComposerNoLearning();
    testEnglishCaseAndMode();
    testComposerEnglishRanking();
    testComposerEnglishExactMatch();
    testComposerMixedCaseInEnglishContext();
#ifdef _WIN32
    testComposer(std::filesystem::absolute(argv[0]).parent_path());
#endif
    std::cout << "All input-core prediction tests passed!\n";
    return 0;
}
