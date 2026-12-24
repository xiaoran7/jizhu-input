#include "prediction.h"

#include <algorithm>
#include <cassert>
#include <chrono>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <random>
#include <string>
#include <string_view>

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

    // Verify embeddedEnglishWords keeps only length >= 4 and preserves original precedence.
    size_t longCount = 0;
    for (auto w : jizhu::englishWords) {
        if (w.size() >= 4) ++longCount;
    }
    assert(std::size(jizhu::embeddedEnglishWords) == longCount);
    for (auto w : jizhu::embeddedEnglishWords) {
        assert(w.size() >= 4);
        assert(jizhu::english(w));
    }
    assert(jizhu::embeddedEnglishWords[0] == "hello");
    assert(jizhu::embeddedEnglishWords[1] == "world");

    // Verify binary_search lookups via containsSorted.
    for (auto w : jizhu::englishWords) assert(jizhu::english(w));
    for (auto w : jizhu::contextWords) assert(jizhu::containsSorted(jizhu::contextWords, w));
    for (auto w : jizhu::adaptiveWords) assert(jizhu::containsSorted(jizhu::adaptiveWords, w));
    assert(!jizhu::english("zzzzz"));
    assert(!jizhu::english(""));
    assert(!jizhu::containsSorted(jizhu::contextWords, "hello"));
    assert(!jizhu::containsSorted(jizhu::adaptiveWords, "hello"));

    // Verify englishCompound.
    assert(jizhu::englishCompound("openai"));
    assert(jizhu::englishCompound("worldai"));
    assert(jizhu::englishCompound("aicode"));
    assert(jizhu::englishCompound("aimodel"));
    assert(jizhu::englishCompound("helloworld"));
    assert(!jizhu::englishCompound("aigongneng"));
    assert(!jizhu::englishCompound("woaiaizhushou"));
    assert(!jizhu::englishCompound("short"));
    assert(!jizhu::englishCompound("notawordxyz"));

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
        f << "今天天气\tjin tian tian qi\t900\n";
    }
    {
        std::ofstream f(tmp.path / "jizhu.dict.yaml");
        f << "小红书\txiao hong shu\t700\n";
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

    // Repeated letter pinyin correction.
    auto dup = spellings.correction("jizhhhu", "ji z h h h u", false);
    assert(dup.kind == "correction" && dup.spelling == "jizhhu" && dup.preferred);
    auto dup2 = spellings.correction("jizhhu", "ji z h h u", false);
    assert(dup2.kind == "correction");
    assert(dup2.spelling == "jizhu");
    assert(dup2.preferred);
    auto multi = spellings.correction("nihaoshiijie", "ni hao shii jie", true);
    assert(multi.kind == "correction" && multi.spelling == "nihaoshijie" && multi.preferred);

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

}  // namespace

int main() {
    testSortedTablesAndLookups();
    testHistoryPredict();
    testSpellingsCorrection();
    std::cout << "All input-core prediction tests passed!\n";
    return 0;
}
