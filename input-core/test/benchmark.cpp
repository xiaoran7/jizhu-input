#include "composer.h"
#include <chrono>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <string>
#include <unordered_map>
#include <vector>

namespace {

struct FakeSession {
    std::string input;
    size_t caret = 0;
    std::string preedit;
    std::vector<std::string> candidates;
};

struct FakeRime {
    std::unordered_map<RimeSessionId, FakeSession> sessions;
    std::string defaultPreedit;
    RimeSessionId next_id = 1;
    static FakeRime* instance;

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
    static const char* get_version() { return "bench-1.0"; }
    static size_t get_caret_pos(RimeSessionId id) { return instance->sessions[id].caret; }
    static void set_caret_pos(RimeSessionId id, size_t pos) { instance->sessions[id].caret = pos; }
    static Bool process_key(RimeSessionId id, int code, int) {
        auto& s = instance->sessions[id];
        if (code == 0xff08) {
            if (s.caret > 0) {
                s.input.erase(s.caret - 1, 1);
                --s.caret;
            }
        } else {
            s.input.insert(s.caret, 1, static_cast<char>(code));
            ++s.caret;
        }
        s.preedit = instance->defaultPreedit.empty() ? s.input : instance->defaultPreedit;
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
    static Bool candidate_list_next(RimeCandidateListIterator*) { return False; }
    static void candidate_list_end(RimeCandidateListIterator*) {}
    static Bool set_input(RimeSessionId id, const char* text) {
        auto& s = instance->sessions[id];
        s.input = text ? text : "";
        s.caret = s.input.size();
        s.preedit = s.input;
        return True;
    }
    static const char* get_input(RimeSessionId id) { return instance->sessions[id].input.c_str(); }
    static Bool get_context(RimeSessionId id, RimeContext* ctx) {
        auto& s = instance->sessions[id];
        ctx->composition.sel_start = 0;
        ctx->composition.cursor_pos = static_cast<int>(s.caret);
        ctx->composition.preedit = const_cast<char*>(s.preedit.c_str());
        ctx->menu.num_candidates = 0;
        ctx->menu.candidates = nullptr;
        ctx->commit_text_preview = nullptr;
        return True;
    }
    static void free_context(RimeContext*) {}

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

template <typename Fn>
double measureUs(int iterations, Fn&& fn) {
    // Warmup
    for (int i = 0; i < iterations / 10; ++i) fn();
    auto start = std::chrono::steady_clock::now();
    for (int i = 0; i < iterations; ++i) fn();
    auto end = std::chrono::steady_clock::now();
    return std::chrono::duration<double, std::micro>(end - start).count() / iterations;
}

}  // namespace

int main() {
    volatile size_t sink = 0;

    // 64-char non-matching input with unparsed consonant preedit (worst case for scans & loops).
    const std::string input64 = "bcdfghjklmnpqrstvwxyzbcdfghjklmnpqrstvwxyzbcdfghjklmnpqrstvwxyzq";
    const std::string preedit64 = "b c d f g h j k l m n p q r s t v w x y z b c d f g h j k l m n";

    // Prepare deterministic Spellings dictionary.
    auto tmp = std::filesystem::temp_directory_path() / "jizhu_bench_dict";
    std::filesystem::create_directories(tmp);
    {
        std::ofstream f(tmp / "pinyin_simp.dict.yaml");
        for (int i = 0; i < 200; ++i) {
            f << "词" << i << "\tji zhu " << char('a' + (i % 26)) << char('a' + ((i / 26) % 26)) << "\t" << (100 + i) << "\n";
        }
    }
    {
        std::ofstream f(tmp / "jizhu.dict.yaml");
        f << "机杼\tji zhu\t999\n";
    }
    jizhu::Spellings spellings;
    spellings.load(tmp);

    // Prepare 200-entry History with repeated, prefix, and one-edit entries.
    jizhu::History history;
    for (int i = 0; i < 200; ++i) {
        if (i % 5 == 0) history.remember(input64.substr(0, 63), "历史匹配");
        else if (i % 5 == 1) history.remember(input64, "精确匹配");
        else history.remember("prefix" + std::to_string(i), "其他词");
    }

    // Prepare Composer at 63 chars so each keystroke + backspace exercises 64-char refresh.
    FakeRime fake;
    fake.defaultPreedit = preedit64;
    auto api = fake.api();
    jizhu::Composer composer(&api, spellings);
    for (int i = 0; i < 200; ++i) {
        if (i % 5 == 0) composer.history.remember(input64.substr(0, 63), "历史匹配");
        else if (i % 5 == 1) composer.history.remember(input64, "精确匹配");
        else composer.history.remember("prefix" + std::to_string(i), "其他词");
    }
    for (size_t i = 0; i < 63; ++i) composer.key(input64[i]);

    const double compoundUs = measureUs(2000, [&] {
        sink += jizhu::englishCompound(input64) ? 1 : 0;
    });
    const double correctionUs = measureUs(2000, [&] {
        auto s = spellings.correction(input64, preedit64);
        sink += s.spelling.size();
    });
    const double historyUs = measureUs(5000, [&] {
        auto p = history.predict(input64);
        sink += p.exact.text.size() + p.alternative.text.size();
    });
    const double refreshUs = measureUs(1000, [&] {
        composer.key(input64[63]);
        sink += composer.view().candidates.size();
        composer.key(0xff08);
    });

    std::filesystem::remove_all(tmp);

    std::cout << std::fixed << std::setprecision(2)
              << "englishCompound(64): " << compoundUs << " us/op\n"
              << "Spellings::correction(64): " << correctionUs << " us/op\n"
              << "History::predict(64, 200 entries): " << historyUs << " us/op\n"
              << "Composer::refresh(64, key+backspace): " << refreshUs << " us/op\n"
              << "sink=" << sink << "\n";
    return 0;
}
