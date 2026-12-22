#include <algorithm>
#include <atomic>
#include <cassert>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <new>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

// Allocation counter to verify zero hot-loop allocations in History::predict
// and Spellings::correction.
namespace {
std::atomic<bool> g_track_allocs{false};
std::atomic<size_t> g_alloc_count{0};
}

#if defined(__GNUC__) || defined(__clang__)
#define TEST_NOINLINE __attribute__((noinline))
#else
#define TEST_NOINLINE
#endif

TEST_NOINLINE void* operator new(size_t size) {
    if (g_track_allocs.load(std::memory_order_relaxed)) {
        g_alloc_count.fetch_add(1, std::memory_order_relaxed);
    }
    if (void* ptr = std::malloc(size ? size : 1)) return ptr;
    throw std::bad_alloc();
}

TEST_NOINLINE void operator delete(void* ptr) noexcept { std::free(ptr); }
TEST_NOINLINE void operator delete(void* ptr, size_t) noexcept { std::free(ptr); }

#include "composer.h"

namespace {

struct FakeSession {
    std::string input;
    size_t caret = 0;
    std::string preedit;
    std::vector<std::string> candidates;
};

struct FakeRime {
    std::unordered_map<RimeSessionId, FakeSession> sessions;
    std::unordered_map<std::string, std::pair<std::string, std::string>> lexicon;
    RimeSessionId next_id = 1;

    static FakeRime* instance;

    void update(FakeSession& s) {
        auto it = lexicon.find(s.input);
        if (it != lexicon.end()) {
            s.preedit = it->second.first;
            if (!it->second.second.empty()) s.candidates = {it->second.second};
            else s.candidates.clear();
        } else {
            s.preedit = s.input;
            s.candidates.clear();
        }
    }

    static RimeSessionId create_session() {
        auto id = instance->next_id++;
        instance->sessions[id] = {};
        return id;
    }
    static void destroy_session(RimeSessionId id) { instance->sessions.erase(id); }
    static Bool get_current_schema(RimeSessionId, char* out, size_t len) {
        std::strncpy(out, "jizhu", len);
        return True;
    }
    static Bool select_schema(RimeSessionId, const char*) { return True; }
    static const char* get_version() { return "mock-1.0"; }
    static size_t get_caret_pos(RimeSessionId id) { return instance->sessions[id].caret; }
    static void set_caret_pos(RimeSessionId id, size_t pos) { instance->sessions[id].caret = pos; }
    static Bool process_key(RimeSessionId id, int code, int) {
        auto& s = instance->sessions[id];
        if (code == 0xff08) {
            if (s.caret > 0) {
                s.input.erase(s.caret - 1, 1);
                --s.caret;
            }
        } else if (code == 0xffff) {
            if (s.caret < s.input.size()) s.input.erase(s.caret, 1);
        } else {
            s.input.insert(s.caret, 1, static_cast<char>(code));
            ++s.caret;
        }
        instance->update(s);
        return True;
    }
    static Bool select_candidate(RimeSessionId, size_t) { return True; }
    static Bool commit_composition(RimeSessionId) { return True; }
    static Bool get_commit(RimeSessionId, RimeCommit*) { return False; }
    static void free_commit(RimeCommit*) {}
    static void clear_composition(RimeSessionId id) {
        auto& s = instance->sessions[id];
        s.input.clear();
        s.caret = 0;
        s.preedit.clear();
        s.candidates.clear();
    }
    static Bool candidate_list_from_index(RimeSessionId id, RimeCandidateListIterator* it, int idx) {
        it->ptr = &instance->sessions[id];
        it->index = idx - 1;
        return True;
    }
    static Bool candidate_list_next(RimeCandidateListIterator* it) {
        auto* s = static_cast<FakeSession*>(it->ptr);
        int next = it->index + 1;
        if (next < 0 || static_cast<size_t>(next) >= s->candidates.size()) return False;
        it->index = next;
        it->candidate.text = const_cast<char*>(s->candidates[next].c_str());
        return True;
    }
    static void candidate_list_end(RimeCandidateListIterator*) {}
    static Bool set_input(RimeSessionId id, const char* text) {
        auto& s = instance->sessions[id];
        s.input = text ? text : "";
        s.caret = s.input.size();
        instance->update(s);
        return True;
    }
    static const char* get_input(RimeSessionId id) { return instance->sessions[id].input.c_str(); }
    static Bool get_context(RimeSessionId id, RimeContext* ctx) {
        auto& s = instance->sessions[id];
        ctx->composition.sel_start = 0;
        ctx->composition.cursor_pos = static_cast<int>(s.caret);
        ctx->composition.preedit = const_cast<char*>(s.preedit.c_str());
        if (!s.candidates.empty()) {
            ctx->menu.num_candidates = 1;
            auto* cand = new RimeCandidate{};
            cand->text = const_cast<char*>(s.candidates[0].c_str());
            ctx->menu.candidates = cand;
            ctx->commit_text_preview = cand->text;
        } else {
            ctx->menu.num_candidates = 0;
            ctx->menu.candidates = nullptr;
            ctx->commit_text_preview = nullptr;
        }
        return True;
    }
    static void free_context(RimeContext* ctx) {
        delete ctx->menu.candidates;
        ctx->menu.candidates = nullptr;
    }

    RimeApi api() {
        instance = this;
        RimeApi a{};
        a.create_session = create_session;
        a.destroy_session = destroy_session;
        a.get_current_schema = get_current_schema;
        a.select_schema = select_schema;
        a.get_version = get_version;
        a.get_caret_pos = get_caret_pos;
        a.set_caret_pos = set_caret_pos;
        a.process_key = process_key;
        a.select_candidate = select_candidate;
        a.commit_composition = commit_composition;
        a.get_commit = get_commit;
        a.free_commit = free_commit;
        a.clear_composition = clear_composition;
        a.candidate_list_from_index = candidate_list_from_index;
        a.candidate_list_next = candidate_list_next;
        a.candidate_list_end = candidate_list_end;
        a.set_input = set_input;
        a.get_input = get_input;
        a.get_context = get_context;
        a.free_context = free_context;
        return a;
    }
};

FakeRime* FakeRime::instance = nullptr;

void testSortedTablesAndLookups() {
    assert(std::is_sorted(std::begin(jizhu::englishWords), std::end(jizhu::englishWords)));
    assert(std::is_sorted(std::begin(jizhu::contextWords), std::end(jizhu::contextWords)));
    assert(std::is_sorted(std::begin(jizhu::adaptiveWords), std::end(jizhu::adaptiveWords)));

    // Verify embeddedEnglishWords keeps only length >= 4 and preserves original precedence
    // (e.g. "hello" precedes "world", "test" precedes "testing").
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

    // Verify binary_search lookups.
    for (auto w : jizhu::englishWords) assert(jizhu::english(w));
    for (auto w : jizhu::contextWords) assert(jizhu::contains(jizhu::contextWords, w));
    for (auto w : jizhu::adaptiveWords) assert(jizhu::contains(jizhu::adaptiveWords, w));
    assert(!jizhu::english("zzzzz"));
    assert(!jizhu::english(""));
    assert(!jizhu::contains(jizhu::contextWords, "hello"));
    assert(!jizhu::contains(jizhu::adaptiveWords, "hello"));

    // Verify englishCompound.
    assert(jizhu::englishCompound("openai"));
    assert(jizhu::englishCompound("worldai"));
    assert(jizhu::englishCompound("helloworld"));
    assert(!jizhu::englishCompound("short"));
    assert(!jizhu::englishCompound("notawordxyz"));

    // Verify looksEnglish with hoisted full boolean.
    assert(jizhu::looksEnglish("something", false));
    assert(!jizhu::looksEnglish("something", true));
    assert(!jizhu::looksEnglish("abc", false));
    assert(!jizhu::looksEnglish("don't", false));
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
        h.remember("word" + std::string(1, char('a' + (i % 26))) + std::string(1, char('a' + ((i / 26) % 26))), "词");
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

    // Verify zero heap allocations when no matches write long strings.
    // Even with matches on short SSO strings, there must be zero std::map node allocations.
    const std::string query = "jizhu";
    g_alloc_count.store(0, std::memory_order_relaxed);
    g_track_allocs.store(true, std::memory_order_relaxed);
    auto p2 = h.predict(query);
    g_track_allocs.store(false, std::memory_order_relaxed);
    assert(p2.exact.text == "机杼");
    // Only SSO strings (<= 15 bytes in libstdc++) -> 0 heap allocations!
    assert(g_alloc_count.load(std::memory_order_relaxed) == 0);
}

void testSpellingsCorrection() {
    auto tmp = std::filesystem::temp_directory_path() / "jizhu_test_dict";
    std::filesystem::create_directories(tmp);
    {
        std::ofstream f(tmp / "pinyin_simp.dict.yaml");
        f << "图层\ttu ceng\t500\n";
        f << "机杼\tji zhu\t800\n";
        f << "方案\tfang an\t600\n";
        f << "今天天气\tjin tian tian qi\t900\n";
    }
    {
        std::ofstream f(tmp / "jizhu.dict.yaml");
        f << "小红书\txiao hong shu\t700\n";
    }

    jizhu::Spellings spellings;
    assert(spellings.load(tmp));

    // Repeated letter English typo.
    auto eng = spellings.correction("helllo", "hel llo", false);
    assert(eng.kind == "english");
    assert(eng.text == "hello");
    assert(eng.spelling == "hello");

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

    // Verify 64-char non-matching input allocates at most once (the single reserved buffer).
    std::string longInput(64, 'a');
    for (size_t i = 0; i < longInput.size(); ++i) longInput[i] = char('b' + (i % 20));
    std::string longPreedit = longInput;
    g_alloc_count.store(0, std::memory_order_relaxed);
    g_track_allocs.store(true, std::memory_order_relaxed);
    auto none = spellings.correction(longInput, longPreedit, false);
    g_track_allocs.store(false, std::memory_order_relaxed);
    assert(none.spelling.empty());
    // At most 1 allocation for code.reserve(64); 0 per-iteration allocations!
    assert(g_alloc_count.load(std::memory_order_relaxed) <= 1);

    std::filesystem::remove_all(tmp);
}

void testComposerMixedAndRefresh() {
    FakeRime fake;
    fake.lexicon["wo"] = {"wo", "我"};
    fake.lexicon["de"] = {"de", "的"};
    fake.lexicon["yong"] = {"yong", "用"};
    fake.lexicon["ba"] = {"ba", "吧"};
    fake.lexicon["wotestde"] = {"wo t e s t de", ""};
    auto api = fake.api();

    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    // Embedded English word "test" inside "wotestde" (length 8, !fullSyllables("wotestde")).
    // Note: "test" appears before "testing" in embeddedEnglishWords.
    for (char c : std::string("wotestde")) composer.key(c);
    auto view = composer.view();
    assert(!view.candidates.empty());
    assert(view.candidates[0] == "我test的");

    // Clear and test "you" adaptive word.
    composer.clear(false);
    for (char c : std::string("hello")) composer.key(c);
    view = composer.view();
    assert(!view.candidates.empty());
    assert(view.candidates[0] == "hello");
}

}  // namespace

int main() {
    testSortedTablesAndLookups();
    testHistoryPredict();
    testSpellingsCorrection();
    testComposerMixedAndRefresh();
    std::cout << "All input-core C++ regression tests passed!\n";
    return 0;
}
