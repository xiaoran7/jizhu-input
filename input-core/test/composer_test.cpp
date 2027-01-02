#include "composer.h"

#include <algorithm>
#include <cassert>
#include <cstring>
#include <iostream>
#include <string>
#include <unordered_map>
#include <vector>

namespace {

struct ProbeTranslation {
    std::string preedit;
    std::string text;
};

struct FakeRimeState {
    RimeSessionId mainSession = 1;
    RimeSessionId nextSession = 2;
    bool mainIssued = false;
    std::string schema = "jizhu";
    std::string input;
    std::string preedit;
    size_t caret = 0;
    size_t selStart = 0;
    std::vector<std::string> candidates;
    std::string pendingCommit;
    std::string partialPrefix;
    std::vector<std::string> nextCandidates;
    size_t partialTriggerIndex = std::string::npos;
    std::vector<int> iteratorStarts;
    size_t iteratorSteps = 0;
    std::vector<size_t> selectedNativeIndices;
    std::string probeInput;
    size_t probeCalls = 0;
    std::unordered_map<std::string, ProbeTranslation> probeTranslations;
    RimeCandidate probeCandidate{};
    size_t probeLookupCount = 0;
    std::unordered_map<std::string, size_t> probeLookupCounts;
    bool failProbeCreateSession = false;
    bool failProbeSelectSchema = false;
    bool failProbeSetInput = false;
    bool failProbeGetContext = false;
    bool failPrivateSchemaSelect = false;

    void resetComposition() {
        input.clear();
        caret = 0;
        selStart = 0;
        pendingCommit.clear();
        partialPrefix.clear();
    }
};

struct FakeIterator {
    FakeRimeState* state = nullptr;
    int nextIndex = 0;
};

FakeRimeState* g_state = nullptr;

RimeSessionId fakeCreateSession() {
    if (!g_state) return 0;
    if (!g_state->mainIssued) {
        g_state->mainIssued = true;
        return g_state->mainSession;
    }
    if (g_state->failProbeCreateSession) return 0;
    return g_state->nextSession++;
}

Bool fakeDestroySession(RimeSessionId) { return True; }

Bool fakeGetCurrentSchema(RimeSessionId, char* schemaId, size_t bufferSize) {
    const char* name = g_state ? g_state->schema.c_str() : "jizhu";
    if (!schemaId || bufferSize <= std::strlen(name)) return False;
    std::strcpy(schemaId, name);
    return True;
}

Bool fakeSelectSchema(RimeSessionId session, const char* schemaId) {
    if (!g_state || !schemaId) return False;
    if (session == g_state->mainSession) {
        if (g_state->failPrivateSchemaSelect && std::strcmp(schemaId, "jizhu_private") == 0) return False;
        g_state->schema = schemaId;
        return True;
    }
    if (g_state->failProbeSelectSchema) return False;
    return True;
}

const char* fakeGetVersion() { return "fake-rime-1.0"; }

size_t fakeGetCaretPos(RimeSessionId) { return g_state ? g_state->caret : 0; }

void fakeSetCaretPos(RimeSessionId, size_t pos) {
    if (!g_state) return;
    g_state->caret = std::min(pos, g_state->input.size());
}

Bool fakeProcessKey(RimeSessionId, int keycode, int) {
    if (!g_state) return False;
    if (keycode == 0xff08) {
        if (g_state->caret == 0) return False;
        g_state->input.erase(g_state->caret - 1, 1);
        --g_state->caret;
        return True;
    }
    if (keycode == 0xffff) {
        if (g_state->caret >= g_state->input.size()) return False;
        g_state->input.erase(g_state->caret, 1);
        return True;
    }
    if (keycode >= 32 && keycode < 127) {
        g_state->input.insert(g_state->caret, 1, static_cast<char>(keycode));
        ++g_state->caret;
        return True;
    }
    return False;
}

Bool fakeSelectCandidate(RimeSessionId, size_t index) {
    if (!g_state || index >= g_state->candidates.size()) return False;
    g_state->selectedNativeIndices.push_back(index);
    if (index == g_state->partialTriggerIndex) {
        g_state->partialPrefix = g_state->candidates[index];
        g_state->pendingCommit.clear();
        g_state->selStart = g_state->partialPrefix.size();
        g_state->preedit = g_state->partialPrefix + " s";
        g_state->candidates = g_state->nextCandidates;
        g_state->partialTriggerIndex = std::string::npos;
        return True;
    }
    g_state->pendingCommit = g_state->partialPrefix + g_state->candidates[index];
    g_state->partialPrefix.clear();
    g_state->selStart = 0;
    return True;
}

Bool fakeCommitComposition(RimeSessionId) { return True; }

Bool fakeGetCommit(RimeSessionId, RimeCommit* commit) {
    if (!g_state || !commit || g_state->pendingCommit.empty()) return False;
    commit->text = g_state->pendingCommit.data();
    return True;
}

Bool fakeFreeCommit(RimeCommit* commit) {
    if (commit) commit->text = nullptr;
    return True;
}

void fakeClearComposition(RimeSessionId) {
    if (g_state) g_state->resetComposition();
}

Bool fakeCandidateListFromIndex(RimeSessionId, RimeCandidateListIterator* it, int index) {
    if (!g_state || !it || index < 0) return False;
    g_state->iteratorStarts.push_back(index);
    it->ptr = new FakeIterator{g_state, index};
    it->index = -1;
    it->candidate.text = nullptr;
    it->candidate.comment = nullptr;
    return True;
}

Bool fakeCandidateListNext(RimeCandidateListIterator* it) {
    if (!it || !it->ptr) return False;
    auto* fake = static_cast<FakeIterator*>(it->ptr);
    if (fake->nextIndex < 0 || static_cast<size_t>(fake->nextIndex) >= fake->state->candidates.size()) {
        return False;
    }
    it->index = fake->nextIndex;
    it->candidate.text = fake->state->candidates[static_cast<size_t>(fake->nextIndex)].data();
    ++fake->nextIndex;
    ++fake->state->iteratorSteps;
    return True;
}

void fakeCandidateListEnd(RimeCandidateListIterator* it) {
    if (!it || !it->ptr) return;
    delete static_cast<FakeIterator*>(it->ptr);
    it->ptr = nullptr;
}

Bool fakeSetInput(RimeSessionId session, const char* input) {
    if (!g_state || !input || session == g_state->mainSession || g_state->failProbeSetInput) return False;
    g_state->probeInput = input;
    ++g_state->probeCalls;
    return True;
}

Bool fakeGetContext(RimeSessionId session, RimeContext* ctx) {
    if (!g_state || !ctx) return False;
    if (session != g_state->mainSession) {
        ++g_state->probeLookupCount;
        ++g_state->probeLookupCounts[g_state->probeInput];
        if (g_state->failProbeGetContext) return False;
        ctx->composition.sel_start = 0;
        ctx->composition.cursor_pos = 0;
        ctx->composition.length = 0;
        ctx->composition.preedit = nullptr;
        ctx->menu.num_candidates = 0;
        ctx->menu.candidates = nullptr;
        ctx->commit_text_preview = nullptr;
        auto it = g_state->probeTranslations.find(g_state->probeInput);
        if (it != g_state->probeTranslations.end()) {
            auto& entry = it->second;
            ctx->composition.cursor_pos = static_cast<int>(entry.preedit.size());
            ctx->composition.length = static_cast<int>(entry.preedit.size());
            ctx->composition.preedit = entry.preedit.data();
            g_state->probeCandidate = {};
            g_state->probeCandidate.text = entry.text.data();
            ctx->menu.num_candidates = 1;
            ctx->menu.candidates = &g_state->probeCandidate;
            ctx->commit_text_preview = entry.text.data();
        }
        return True;
    }
    ctx->composition.sel_start = static_cast<int>(g_state->selStart);
    ctx->composition.cursor_pos = static_cast<int>(g_state->preedit.size());
    ctx->composition.length = static_cast<int>(g_state->preedit.size());
    ctx->composition.preedit = g_state->preedit.data();
    ctx->menu.num_candidates = 0;
    ctx->commit_text_preview = nullptr;
    return True;
}

Bool fakeFreeContext(RimeContext*) { return True; }

const char* fakeGetInput(RimeSessionId) {
    return g_state ? g_state->input.c_str() : "";
}

RimeApi makeFakeApi() {
    RimeApi api{};
    api.create_session = fakeCreateSession;
    api.destroy_session = fakeDestroySession;
    api.get_current_schema = fakeGetCurrentSchema;
    api.select_schema = fakeSelectSchema;
    api.get_version = fakeGetVersion;
    api.get_caret_pos = fakeGetCaretPos;
    api.set_caret_pos = fakeSetCaretPos;
    api.process_key = fakeProcessKey;
    api.select_candidate = fakeSelectCandidate;
    api.commit_composition = fakeCommitComposition;
    api.get_commit = fakeGetCommit;
    api.free_commit = fakeFreeCommit;
    api.clear_composition = fakeClearComposition;
    api.candidate_list_from_index = fakeCandidateListFromIndex;
    api.candidate_list_next = fakeCandidateListNext;
    api.candidate_list_end = fakeCandidateListEnd;
    api.set_input = fakeSetInput;
    api.get_context = fakeGetContext;
    api.free_context = fakeFreeContext;
    api.get_input = fakeGetInput;
    return api;
}

std::vector<std::string> makeCandidates(size_t count) {
    std::vector<std::string> items;
    items.reserve(count);
    for (size_t i = 0; i < count; ++i) {
        items.push_back("c" + std::to_string(i));
    }
    return items;
}

void typeString(jizhu::Composer& composer, const std::string& text) {
    for (char ch : text) {
        assert(composer.key(static_cast<unsigned char>(ch)));
    }
}

void testPage2DeduplicationAndSelectIndexMapping() {
    FakeRimeState state;
    state.preedit = "ji zhu";
    state.candidates = makeCandidates(22);  // c0..c21
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    // Promote c10 (exact, preferred) and c12 (completion, secondary) on page 1.
    composer.history.remember("jizhu", "c10");
    composer.history.remember("jizhu", "c10");
    composer.history.remember("jizhushuru", "c12");

    typeString(composer, "jizhu");
    state.iteratorStarts.clear();

    auto page1 = composer.view();
    assert(!page1.previous);
    assert(page1.next);
    assert((page1.candidates == std::vector<std::string>{
        "c10", "c12", "c0", "c1", "c2", "c3", "c4", "c5", "c6"}));

    // Page forward to page 2: c10 (index 10) and c12 (index 12) must be skipped.
    composer.page(false);
    assert(state.iteratorStarts.size() == 1);
    assert(state.iteratorStarts[0] == 10);

    auto page2 = composer.view();
    assert(page2.previous);
    assert(page2.next);
    assert((page2.candidates == std::vector<std::string>{
        "c7", "c8", "c9", "c11", "c13", "c14", "c15", "c16", "c17"}));

    // Backward pagination and re-entering page 2 must preserve page contents and cursor_.
    composer.page(true);
    auto backToPage1 = composer.view();
    assert(!backToPage1.previous);
    assert(backToPage1.next);
    assert(backToPage1.candidates == page1.candidates);

    composer.page(false);
    auto page2Again = composer.view();
    assert(page2Again.candidates == page2.candidates);
    assert(state.iteratorStarts.size() == 2);
    assert(state.iteratorStarts[1] == 19);

    // Page forward to page 3: starts from native index 19 after lookahead c18.
    composer.page(false);
    auto page3 = composer.view();
    assert(page3.previous);
    assert(!page3.next);
    assert((page3.candidates == std::vector<std::string>{"c18", "c19", "c20", "c21"}));

    // Selecting "c19" (slot 1 on page 3) must map to absolute native index 19.
    assert(composer.select(1));
    assert(state.selectedNativeIndices.size() == 1);
    assert(state.selectedNativeIndices[0] == 19);
    assert(composer.takeCommit() == "c19");
}

void testDuplicateAtEndOfListSetsNextFalse() {
    FakeRimeState state;
    state.preedit = "ji zhu";
    state.candidates = makeCandidates(17);  // c0..c16
    state.candidates.push_back("末词");     // native index 17
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    composer.history.remember("jizhu", "末词");
    composer.history.remember("jizhu", "末词");

    typeString(composer, "jizhu");

    auto page1 = composer.view();
    assert(!page1.previous);
    assert(page1.next);
    assert((page1.candidates == std::vector<std::string>{
        "末词", "c0", "c1", "c2", "c3", "c4", "c5", "c6", "c7"}));

    // Page 2 fills c8..c16 (9 items), then inspects index 17 ("末词"), skips it,
    // and exhausts the iterator so view().next must be false.
    composer.page(false);
    auto page2 = composer.view();
    assert(page2.previous);
    assert(!page2.next);
    assert((page2.candidates == std::vector<std::string>{
        "c8", "c9", "c10", "c11", "c12", "c13", "c14", "c15", "c16"}));

    // Further forward paging is a no-op and must not produce an empty page.
    composer.page(false);
    assert(composer.view().candidates == page2.candidates);

    // Selecting "c16" (slot 8 on page 2) maps to absolute native index 16.
    assert(composer.select(8));
    assert(state.selectedNativeIndices.size() == 1);
    assert(state.selectedNativeIndices[0] == 16);
    assert(composer.takeCommit() == "c16");
}

void testEarlyReturnProtectingFirstNativeNotRecordedAsPromoted() {
    FakeRimeState state;
    state.preedit = "ji zhu";
    state.candidates = makeCandidates(11);  // c0..c10
    state.candidates.push_back("c0");       // native index 11 repeats c0
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    // Secondary completion suggestion ("c0") matches choices_[0] (native 0).
    // Composer::add must return early without promoting or recording "c0".
    composer.history.remember("jizhushuru", "c0");

    typeString(composer, "jizhu");

    auto page1 = composer.view();
    assert((page1.candidates == std::vector<std::string>{
        "c0", "c1", "c2", "c3", "c4", "c5", "c6", "c7", "c8"}));

    composer.page(false);
    auto page2 = composer.view();
    assert((page2.candidates == std::vector<std::string>{"c9", "c10", "c0"}));

    // Going back to page 1 and selecting slot 0 must still invoke native candidate 0.
    composer.page(true);
    assert(composer.select(0));
    assert(state.selectedNativeIndices.size() == 1);
    assert(state.selectedNativeIndices[0] == 0);
    assert(composer.takeCommit() == "c0");
}

void testRefreshClearsPromotedState() {
    FakeRimeState state;
    state.preedit = "ji zhu";
    state.candidates = makeCandidates(13);  // c0..c12
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    composer.history.remember("jizhu", "c10");
    composer.history.remember("jizhu", "c10");

    typeString(composer, "jizhu");
    composer.page(false);
    auto page2Jizhu = composer.view();
    assert(std::find(page2Jizhu.candidates.begin(), page2Jizhu.candidates.end(), "c10") ==
           page2Jizhu.candidates.end());

    // Clearing and typing a different spelling without history must not suppress "c10".
    composer.clear();
    state.preedit = "ni hao";
    typeString(composer, "nihao");
    composer.page(false);
    auto page2Nihao = composer.view();
    assert((page2Nihao.candidates == std::vector<std::string>{"c9", "c10", "c11", "c12"}));
}

void testPageOnePersonalPromotionPreservesNativeIndex() {
    FakeRimeState state;
    state.preedit = "ji zhu";
    state.candidates = {"记住", "机杼", "支柱", "寄主"};
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    // First selection: pick "机杼" natively at index 1 and record in History.
    typeString(composer, "jizhu");
    assert(composer.view().candidates[1] == "机杼");
    assert(composer.select(1));
    assert(composer.takeCommit() == "机杼");
    assert(composer.selection().kind == "pinyin");
    assert(state.selectedNativeIndices == std::vector<size_t>{1});
    composer.history.remember("jizhu", "机杼");

    // Second selection: "机杼" is promoted to slot 0 with kind "personal" and native index 1 preserved.
    typeString(composer, "jizhu");
    assert(composer.view().candidates[0] == "机杼");
    state.iteratorStarts.clear();
    state.iteratorSteps = 0;

    assert(composer.select(0));
    assert(composer.takeCommit() == "机杼");
    assert(composer.selection().kind == "personal");
    assert((state.selectedNativeIndices == std::vector<size_t>{1, 1}));
    // Native index was already preserved in add(), so select() must not scan the candidate list.
    assert(state.iteratorStarts.empty());
    assert(state.iteratorSteps == 0);
}

void testDeepPersonalAndDreamHabitResolveOnSelect() {
    FakeRimeState state;
    state.preedit = "ji zhu";
    state.candidates = makeCandidates(20);  // c0..c19
    state.candidates[10] = "机杼";
    state.candidates[15] = "罕词";
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    // Deep-page "personal" history promotion at native index 10.
    composer.history.remember("jizhu", "机杼");
    composer.history.remember("jizhu", "机杼");

    state.iteratorSteps = 0;
    typeString(composer, "jizhu");
    // Last keystroke refresh only fetches pageSize + 1 (10) candidates, not index 10.
    assert(composer.view().candidates[0] == "机杼");

    state.iteratorStarts.clear();
    state.iteratorSteps = 0;
    assert(composer.select(0));
    assert(composer.takeCommit() == "机杼");
    assert(composer.selection().kind == "personal");
    assert((state.selectedNativeIndices == std::vector<size_t>{10}));
    assert((state.iteratorStarts == std::vector<int>{0}));
    assert(state.iteratorSteps == 11);  // Scanned indices 0..10 and stopped immediately on match.

    // Deep-page Dream "pinyin" habit at native index 15.
    composer.setHabits({{"罕词", "pinyin", "jizhu"}});
    typeString(composer, "jizhu");
    assert(composer.view().candidates[0] == "罕词");

    state.iteratorStarts.clear();
    state.iteratorSteps = 0;
    assert(composer.select(0));
    assert(composer.takeCommit() == "罕词");
    assert(composer.selection().kind == "pinyin");
    assert((state.selectedNativeIndices == std::vector<size_t>{10, 15}));
    assert((state.iteratorStarts == std::vector<int>{0}));
    assert(state.iteratorSteps == 16);
}

void testPartialSegmentSelectionOfPromotedPersonalCandidate() {
    // Verify both page-one (index 2) and deep-page (index 12) promoted personal partial segments.
    for (size_t targetIndex : {size_t{2}, size_t{12}}) {
        FakeRimeState state;
        state.preedit = "ni hao s";
        state.candidates = makeCandidates(15);
        state.candidates[targetIndex] = "你好";
        state.partialTriggerIndex = targetIndex;
        state.nextCandidates = {"世界", "市", "时"};
        g_state = &state;

        RimeApi api = makeFakeApi();
        jizhu::Spellings spellings;
        jizhu::Composer composer(&api, spellings);
        assert(composer.ready());

        composer.history.remember("nihaos", "你好");
        composer.history.remember("nihaos", "你好");

        typeString(composer, "nihaos");
        assert(composer.view().candidates[0] == "你好");

        // Selecting slot 0 must invoke native partial-segment selection and keep composition open.
        assert(composer.select(0));
        assert(composer.takeCommit().empty());
        assert((state.selectedNativeIndices == std::vector<size_t>{targetIndex}));
        assert(!composer.view().input.empty());
        assert(composer.view().candidates[0] == "世界");

        // Completing the second segment commits the combined phrase.
        typeString(composer, "hijie");
        assert(composer.select(0));
        assert(composer.takeCommit() == "你好世界");
        assert((state.selectedNativeIndices == std::vector<size_t>{targetIndex, 0}));
    }
}

void testOutOfVocabularyAndBoundedLookupFallback() {
    FakeRimeState state;
    state.preedit = "ji zhu";
    state.candidates = makeCandidates(140);  // c0..c139
    state.candidates[130] = "超界词";
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    // 1. Out-of-vocabulary personal phrase not present in Rime's candidate list.
    composer.history.remember("jizhu", "机杼自定义");
    composer.history.remember("jizhu", "机杼自定义");

    typeString(composer, "jizhu");
    assert(composer.view().candidates[0] == "机杼自定义");
    state.iteratorStarts.clear();
    state.iteratorSteps = 0;

    assert(composer.select(0));
    assert(composer.takeCommit() == "机杼自定义");
    assert(composer.selection().kind == "personal");
    assert(state.selectedNativeIndices.empty());
    assert((state.iteratorStarts == std::vector<int>{0}));
    assert(state.iteratorSteps == 128);  // Bounded at nativeLookupLimit (128).
    assert(composer.view().input.empty());

    // 2. Phrase placed past the 128-candidate bound also falls back cleanly without stalling.
    composer.history.remember("jizhu", "超界词");
    composer.history.remember("jizhu", "超界词");
    composer.history.remember("jizhu", "超界词");

    typeString(composer, "jizhu");
    assert(composer.view().candidates[0] == "超界词");
    state.iteratorStarts.clear();
    state.iteratorSteps = 0;

    assert(composer.select(0));
    assert(composer.takeCommit() == "超界词");
    assert(composer.selection().kind == "personal");
    assert(state.selectedNativeIndices.empty());
    assert(state.iteratorSteps == 128);
}

void testNonNativePromotionKindsSkipNativeLookup() {
    FakeRimeState state;
    state.preedit = "ji zhu";
    state.candidates = makeCandidates(15);
    state.candidates[12] = "机杼输入法";
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    // Completion from a longer spelling must stay on the non-native path even if text exists in Rime.
    composer.history.remember("jizhushurufa", "机杼输入法");
    typeString(composer, "jizhu");
    auto page1 = composer.view().candidates;
    assert(page1[1] == "机杼输入法");

    state.iteratorStarts.clear();
    state.iteratorSteps = 0;
    assert(composer.select(1));
    assert(composer.takeCommit() == "机杼输入法");
    assert(composer.selection().kind == "completion");
    assert(state.selectedNativeIndices.empty());
    assert(state.iteratorStarts.empty());
    assert(state.iteratorSteps == 0);
}

void testNoLearningSkipsPersonalAndHabitPromotions() {
    FakeRimeState state;
    state.preedit = "ji zhu";
    state.candidates = {"记住", "机杼"};
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    composer.history.remember("jizhu", "机杼");
    composer.history.remember("jizhu", "机杼");
    composer.setHabits({{"机杼", "pinyin", "jizhu"}});

    assert(composer.setNoLearning(true));
    assert(state.schema == "jizhu_private");

    typeString(composer, "jizhu");
    assert((composer.view().candidates == std::vector<std::string>{"记住", "机杼"}));
    assert(composer.select(0));
    assert(composer.takeCommit() == "记住");
    assert(composer.selection().kind == "pinyin");
    assert((state.selectedNativeIndices == std::vector<size_t>{0}));
}

void testMixedCapitalizedPinyinAcronyms() {
    FakeRimeState state;
    state.preedit = "x";
    state.probeTranslations = {
        {"wode", {"wo de", "我的"}},
        {"wo", {"wo", "我"}},
        {"jiekou", {"jie kou", "接口"}},
        {"nihao", {"ni hao", "你好"}},
    };
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    struct Case {
        const char* input;
        const char* expected;
    };
    const Case cases[] = {
        {"WodePDF", "我的PDF"},
        {"WodeAI", "我的AI"},
        {"WoIOS", "我IOS"},
        {"WodeAPIjiekou", "我的API接口"},
        {"NiHaoSDK", "你好SDK"},
    };

    for (const auto& tc : cases) {
        composer.clear();
        typeString(composer, tc.input);
        auto view = composer.view();
        assert(view.preedit == tc.input);
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == tc.expected);
        assert(view.candidates[1] == tc.input);

        assert(composer.select(0));
        assert(composer.takeCommit() == tc.expected);
        assert(composer.selection().kind == "mixed");
    }
}

void testMixedUppercaseControlsRemainLiteral() {
    FakeRimeState state;
    state.preedit = "x";
    state.probeTranslations = {
        {"to", {"to", "妥"}},
        {"open", {"o pen", "偶喷"}},
        {"http", {"h t t p", "假"}},
        {"test", {"te si", "特"}},
        {"wode", {"wo de", "我的"}},
    };
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    // TitleCase English words, English CamelCase controls, all-uppercase acronyms,
    // and unknown TitleCase words without a multi-letter uppercase run stay literal.
    const char* controls[] = {
        "Apple",
        "Opened",
        "ToPDF",
        "ToAPI",
        "APITo",
        "OpenAI",
        "HttpURL",
        "PDFTest",
        "PDF",
        "Tanner",
    };

    for (const char* input : controls) {
        composer.clear();
        typeString(composer, input);
        auto view = composer.view();
        assert(view.preedit == input);
        assert(!view.candidates.empty());
        assert(view.candidates[0] == input);

        assert(composer.select(0));
        assert(composer.takeCommit() == input);
        assert(composer.selection().kind == "english");
    }
}

void testMixedCuratedBrandWords() {
    FakeRimeState state;
    state.preedit = "x";
    state.probeTranslations = {
        {"de", {"de", "的"}},
        {"jiekou", {"jie kou", "接口"}},
        {"shuo", {"shuo", "说"}},
        {"yong", {"yong", "用"}},
        {"wode", {"wo de", "我的"}},
        {"yongopen", {"yong o pen", "用偶喷"}},
        {"wodeopen", {"wo de o pen", "我的偶喷"}},
        {"aide", {"ai de", "爱的"}},
        {"gptde", {"g p t de", "假"}},
    };
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    struct Case {
        const char* input;
        const char* expected;
    };
    const Case cases[] = {
        {"OpenAIde", "OpenAI的"},
        {"OpenAIjiekou", "OpenAI接口"},
        {"ChatGPTde", "ChatGPT的"},
        {"ChatGPTshuo", "ChatGPT说"},
        {"yongOpenAI", "用OpenAI"},
        {"wodeOpenAI", "我的OpenAI"},
        {"yongOpenAIde", "用OpenAI的"},
        {"yongChatGPTde", "用ChatGPT的"},
    };

    for (const auto& tc : cases) {
        composer.clear();
        typeString(composer, tc.input);
        auto view = composer.view();
        assert(view.preedit == tc.input);
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == tc.expected);
        assert(view.candidates[1] == tc.input);

        assert(composer.select(0));
        assert(composer.takeCommit() == tc.expected);
        assert(composer.selection().kind == "mixed");
    }
}

void testMixedAdaptiveWordsAndEnglishControls() {
    FakeRimeState state;
    state.preedit = "x";
    state.probeTranslations = {
        {"you", {"you", "有"}},
        {"can", {"can", "参"}},
        {"yong", {"yong", "用"}},
        {"he", {"he", "和"}},
        {"to", {"to", "妥"}},
        {"open", {"o pen", "偶喷"}},
        {"for", {"fo r", "假"}},
        {"thank", {"t han k", "假"}},
        {"are", {"a re", "假"}},
        {"not", {"no t", "假"}},
        {"test", {"te si", "特"}},
    };
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    struct Case {
        const char* input;
        const char* expected;
    };
    const Case adaptiveCases[] = {
        {"youPR", "有PR"},
        {"youAPI", "有API"},
        {"youBUG", "有BUG"},
        {"youAI", "有AI"},
        {"youGitHub", "有GitHub"},
        {"PRyou", "PR有"},
        {"AIyou", "AI有"},
        {"canPR", "参PR"},
        {"canAPI", "参API"},
        // Additional control syllables continue to compose.
        {"yongPR", "用PR"},
        {"heAPI", "和API"},
        {"heGitHub", "和GitHub"},
        {"PRyong", "PR用"},
    };

    for (const auto& tc : adaptiveCases) {
        composer.clear();
        typeString(composer, tc.input);
        auto view = composer.view();
        assert(view.preedit == tc.input);
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == tc.expected);
        assert(view.candidates[1] == tc.input);

        assert(composer.select(0));
        assert(composer.takeCommit() == tc.expected);
        assert(composer.selection().kind == "mixed");

        // Slot 2 preserves literal English fallback.
        typeString(composer, tc.input);
        assert(composer.select(1));
        assert(composer.takeCommit() == tc.input);
        assert(composer.selection().kind == "english");
    }

    // Pure English words, lowercase compounds, and CamelCase English compounds stay literal
    // English in slot 1 without triggering any Rime probe_ lookups.
    const char* zeroProbeControls[] = {
        "ThankYou",
        "YouAre",
        "CanNot",
        "ForYou",
        "OpenAI",
        "you",
        "can",
        "cannot",
        "youapi",
        "YouAPI",
    };
    for (const char* input : zeroProbeControls) {
        composer.clear();
        state.probeCalls = 0;
        typeString(composer, input);
        auto view = composer.view();
        assert(view.preedit == input);
        assert(!view.candidates.empty());
        assert(view.candidates[0] == input);
        assert(state.probeCalls == 0);

        assert(composer.select(0));
        assert(composer.takeCommit() == input);
        assert(composer.selection().kind == "english");
    }

    // Uppercase controls and sentence-initial capitalized adaptiveWords stay literal English.
    const char* literalControls[] = {
        "ToPDF",
        "ToAPI",
        "APITo",
        "PDFTest",
        "YouPR",
    };
    for (const char* input : literalControls) {
        composer.clear();
        typeString(composer, input);
        auto view = composer.view();
        assert(view.preedit == input);
        assert(!view.candidates.empty());
        assert(view.candidates[0] == input);

        assert(composer.select(0));
        assert(composer.takeCommit() == input);
        assert(composer.selection().kind == "english");
    }

    // When Rime probe_ cannot translate the adaptive syllable, mixed() returns empty and
    // slot 1 falls back to literal English.
    state.probeTranslations.erase("you");
    for (const char* input : {"youPR", "youAPI", "youGitHub", "PRyou"}) {
        composer.clear();
        typeString(composer, input);
        auto view = composer.view();
        assert(view.preedit == input);
        assert(!view.candidates.empty());
        assert(view.candidates[0] == input);

        assert(composer.select(0));
        assert(composer.takeCommit() == input);
        assert(composer.selection().kind == "english");
    }
}

void testMixedContextWordsAndEnglishControls() {
    FakeRimeState state;
    state.preedit = "x";
    state.probeTranslations = {
        {"pinyin", {"pin yin", "拼音"}},
        {"name", {"na me", "那么"}},
        {"she", {"she", "设"}},
        {"like", {"li ke", "立刻"}},
        {"file", {"fi le", "假"}},
    };
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    struct Case {
        const char* input;
        const char* expected;
    };
    const Case contextCases[] = {
        {"pinyinAI", "拼音AI"},
        {"pinyinAPI", "拼音API"},
        {"pinyinGitHub", "拼音GitHub"},
        {"AIpinyin", "AI拼音"},
        {"nameAI", "那么AI"},
        {"nameAPI", "那么API"},
        {"nameOpenAI", "那么OpenAI"},
        {"nameGitHub", "那么GitHub"},
        {"APIname", "API那么"},
        {"sheAPI", "设API"},
        {"sheGitHub", "设GitHub"},
        {"sheOpenAI", "设OpenAI"},
        {"APIshe", "API设"},
        {"likeAI", "立刻AI"},
        {"likeAPI", "立刻API"},
    };

    for (const auto& tc : contextCases) {
        composer.clear();
        typeString(composer, tc.input);
        auto view = composer.view();
        assert(view.preedit == tc.input);
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == tc.expected);
        assert(view.candidates[1] == tc.input);

        assert(composer.select(0));
        assert(composer.takeCommit() == tc.expected);
        assert(composer.selection().kind == "mixed");

        // Slot 2 preserves literal ASCII fallback.
        typeString(composer, tc.input);
        assert(composer.select(1));
        assert(composer.takeCommit() == tc.input);
        assert(composer.selection().kind == "english");
    }

    // TitleCase, camelCase, and all-lowercase English controls remain literal with zero Rime probes.
    for (const char* input : {"PinyinAI", "nameapi", "pinyinai"}) {
        composer.clear();
        state.probeCalls = 0;
        typeString(composer, input);
        auto view = composer.view();
        assert(view.preedit == input);
        assert(!view.candidates.empty());
        assert(view.candidates[0] == input);
        assert(state.probeCalls == 0);

        assert(composer.select(0));
        assert(composer.takeCommit() == input);
        assert(composer.selection().kind == "english");
    }

    // FileName and fileName may probe "nam" on the 7-char intermediate prefix "FileNam"/"fileNam"
    // when fullSyllables is false, but the completed compound triggers zero Rime probes.
    for (const char* input : {"FileName", "fileName"}) {
        composer.clear();
        std::string s(input);
        typeString(composer, s.substr(0, s.size() - 1));
        state.probeCalls = 0;
        assert(composer.key(s.back()));
        auto view = composer.view();
        assert(view.preedit == input);
        assert(!view.candidates.empty());
        assert(view.candidates[0] == input);
        assert(state.probeCalls == 0);

        assert(composer.select(0));
        assert(composer.takeCommit() == input);
        assert(composer.selection().kind == "english");
    }

    // NameAPI remains literal English in slot 1; typing it sequentially may probe on the
    // intermediate prefix "NameAP", while reaching "NameAPI" without that prefix triggers zero probes.
    {
        composer.clear();
        typeString(composer, "NameAPI");
        auto view = composer.view();
        assert(view.preedit == "NameAPI");
        assert(!view.candidates.empty());
        assert(view.candidates[0] == "NameAPI");
        assert(composer.select(0));
        assert(composer.takeCommit() == "NameAPI");
        assert(composer.selection().kind == "english");

        composer.clear();
        state.probeCalls = 0;
        typeString(composer, "NameAI");
        composer.move(5);
        assert(composer.key('P'));
        view = composer.view();
        assert(view.preedit == "NameAPI");
        assert(!view.candidates.empty());
        assert(view.candidates[0] == "NameAPI");
        assert(state.probeCalls == 0);
        assert(composer.select(0));
        assert(composer.takeCommit() == "NameAPI");
        assert(composer.selection().kind == "english");
    }

    // Missing Rime translations fall back safely to literal English in slot 1.
    state.probeTranslations.erase("pinyin");
    state.probeTranslations.erase("name");
    state.probeTranslations.erase("she");
    state.probeTranslations.erase("like");
    for (const char* input : {"pinyinAI", "AIpinyin", "nameAPI", "APIname", "sheGitHub", "likeAPI"}) {
        composer.clear();
        typeString(composer, input);
        auto view = composer.view();
        assert(view.preedit == input);
        assert(!view.candidates.empty());
        assert(view.candidates[0] == input);

        assert(composer.select(0));
        assert(composer.takeCommit() == input);
        assert(composer.selection().kind == "english");
    }
}

void testCapitalizedPinyinSkipsHistoryCorrectionAndPreservesNativeSelect() {
    struct Case {
        std::string lower;
        std::string capitalized;
        std::string preedit;
        std::string primary;
        std::string secondary;
    };
    const std::vector<Case> cases = {
        {"nihao", "Nihao", "ni hao", "你好", "拟好"},
        {"zhongguo", "Zhongguo", "zhong guo", "中国", "忠国"},
        {"xiexie", "Xiexie", "xie xie", "谢谢", "写写"},
    };

    for (const auto& tc : cases) {
        FakeRimeState state;
        state.preedit = tc.preedit;
        state.candidates = {tc.primary, tc.secondary};
        g_state = &state;

        RimeApi api = makeFakeApi();
        jizhu::Spellings spellings;
        jizhu::Composer composer(&api, spellings);
        assert(composer.ready());

        // Seed lowercase history as if the user previously committed the word.
        composer.history.remember(tc.lower, tc.primary);
        composer.history.remember(tc.lower, tc.primary);

        typeString(composer, tc.capitalized);
        auto view = composer.view();
        assert(view.input == tc.capitalized);
        assert(view.hint.empty());
        assert((view.candidates == std::vector<std::string>{tc.capitalized, tc.primary, tc.secondary}));

        assert(composer.select(1));
        assert(composer.takeCommit() == tc.primary);
        assert(composer.selection().kind == "pinyin");
        assert((state.selectedNativeIndices == std::vector<size_t>{0}));
    }

    // All-caps, multi-capital, and short capitalized inputs also keep literal slot 0 and native selection.
    for (const char* variantStr : {"NIHAO", "NiHao", "Ni"}) {
        const std::string variant(variantStr);
        FakeRimeState state;
        state.preedit = variant == "Ni" ? "ni" : "ni hao";
        state.candidates = variant == "Ni" ? std::vector<std::string>{"你", "泥"}
                                           : std::vector<std::string>{"你好", "拟好"};
        g_state = &state;

        RimeApi api = makeFakeApi();
        jizhu::Spellings spellings;
        jizhu::Composer composer(&api, spellings);
        assert(composer.ready());

        composer.history.remember("nihao", "你好");
        composer.history.remember("ni", "你");

        typeString(composer, variant);
        auto view = composer.view();
        assert(view.input == variant);
        assert(view.hint.empty());
        assert(view.candidates[0] == variant);
        assert(view.candidates[1] == state.candidates[0]);

        assert(composer.select(1));
        assert(composer.takeCommit() == state.candidates[0]);
        assert(composer.selection().kind == "pinyin");
        assert((state.selectedNativeIndices == std::vector<size_t>{0}));
    }
}

struct LifecycleFakeState {
    int setupCalls = 0;
    int initializeCalls = 0;
    int finalizeCalls = 0;
    int maintenanceCalls = 0;
    int joinCalls = 0;
    bool maintenanceOk = true;
    bool schemaAvailable = false;
    int destroyedSessions = 0;
    RimeSessionId nextSession = 10;
};

LifecycleFakeState* g_lifecycle = nullptr;

void fakeLifecycleSetup(RimeTraits*) {
    if (g_lifecycle) ++g_lifecycle->setupCalls;
}
void fakeLifecycleInitialize(RimeTraits*) {
    if (g_lifecycle) ++g_lifecycle->initializeCalls;
}
void fakeLifecycleFinalize() {
    if (g_lifecycle) ++g_lifecycle->finalizeCalls;
}
Bool fakeLifecycleStartMaintenance(Bool) {
    if (!g_lifecycle) return False;
    ++g_lifecycle->maintenanceCalls;
    return g_lifecycle->maintenanceOk ? True : False;
}
void fakeLifecycleJoinMaintenance() {
    if (g_lifecycle) ++g_lifecycle->joinCalls;
}
RimeSessionId fakeLifecycleCreateSession() {
    return g_lifecycle ? g_lifecycle->nextSession++ : 0;
}
Bool fakeLifecycleDestroySession(RimeSessionId) {
    if (g_lifecycle) ++g_lifecycle->destroyedSessions;
    return True;
}
Bool fakeLifecycleGetCurrentSchema(RimeSessionId, char* schemaId, size_t bufferSize) {
    if (!g_lifecycle || !g_lifecycle->schemaAvailable || !schemaId || bufferSize < 6) return False;
    std::strcpy(schemaId, "jizhu");
    return True;
}
Bool fakeLifecycleSelectSchema(RimeSessionId, const char* schemaId) {
    return g_lifecycle && g_lifecycle->schemaAvailable && schemaId && std::string(schemaId) == "jizhu"
           ? True : False;
}

void testInitializeFinalizeAndComposerRecovery() {
    LifecycleFakeState life;
    g_lifecycle = &life;

    RimeApi api{};
    api.setup = fakeLifecycleSetup;
    api.initialize = fakeLifecycleInitialize;
    api.finalize = fakeLifecycleFinalize;
    api.start_maintenance = fakeLifecycleStartMaintenance;
    api.join_maintenance_thread = fakeLifecycleJoinMaintenance;
    api.create_session = fakeLifecycleCreateSession;
    api.destroy_session = fakeLifecycleDestroySession;
    api.get_current_schema = fakeLifecycleGetCurrentSchema;
    api.select_schema = fakeLifecycleSelectSchema;
    api.get_version = fakeGetVersion;

    assert(!jizhu::initialize(nullptr, "shared", "user", true));
    jizhu::finalize(nullptr);

    // First initialize runs setup + initialize + maintenance.
    assert(jizhu::initialize(&api, "shared", "user", true, false));
    assert(life.setupCalls == 1);
    assert(life.initializeCalls == 1);
    assert(life.maintenanceCalls == 1);
    assert(life.joinCalls == 1);

    // Composer with unavailable schema reports !ready() and cleans up session.
    jizhu::Spellings spellings;
    {
        jizhu::Composer unready(&api, spellings);
        assert(!unready.ready());
        assert(life.destroyedSessions == 1);
    }

    // Redeploy finalizes librime and re-initializes with skipSetup=true.
    jizhu::finalize(&api);
    assert(life.finalizeCalls == 1);
    life.schemaAvailable = true;
    assert(jizhu::initialize(&api, "shared", "user", true, true));
    assert(life.setupCalls == 1);
    assert(life.initializeCalls == 2);
    assert(life.maintenanceCalls == 2);
    assert(life.joinCalls == 2);

    // Recreated Composer is now ready.
    {
        jizhu::Composer recovered(&api, spellings);
        assert(recovered.ready());
        assert(std::string(recovered.version()) == "fake-rime-1.0");
    }
    assert(life.destroyedSessions == 2);

    // Failed maintenance returns false without joining.
    life.maintenanceOk = false;
    assert(!jizhu::initialize(&api, "shared", "user", true, true));
    assert(life.joinCalls == 2);

    g_lifecycle = nullptr;
}

void testProbeCacheHitsOnUnchangedPrefixesAndEmptyResults() {
    FakeRimeState state;
    state.preedit = "x";
    state.probeTranslations = {
        {"woxiangyong", {"wo xiang yong", "我想用"}},
        {"de", {"de", "的"}},
    };
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    typeString(composer, "woxiangyonggit");
    assert(composer.view().candidates[0] == "我想用git");
    assert(state.probeLookupCounts["woxiangyong"] == 1);

    // Extending the English suffix must reuse the cached left-prefix translation.
    typeString(composer, "hub");
    assert(composer.view().candidates[0] == "我想用github");
    assert(state.probeLookupCounts["woxiangyong"] == 1);

    // Appending a 2-char untranslated suffix embeds "github", reusing cached "woxiangyong" and caching empty "dx".
    typeString(composer, "dx");
    assert(state.probeLookupCounts["woxiangyong"] == 1);
    assert(state.probeLookupCounts["dx"] == 1);  // Empty result probed once and cached.

    // Backspacing 'x' and typing 'x' again must hit cache for empty "dx" without re-probing.
    assert(composer.key(0xff08));
    typeString(composer, "x");
    assert(state.probeLookupCounts["woxiangyong"] == 1);
    assert(state.probeLookupCounts["dx"] == 1);

    // Replacing 'x' with 'e' probes "de" once and produces the mixed candidate.
    assert(composer.key(0xff08));
    typeString(composer, "e");
    assert(composer.view().candidates[0] == "我想用github的");
    assert(state.probeLookupCounts["woxiangyong"] == 1);
    assert(state.probeLookupCounts["de"] == 1);

    // Backspacing 'e' and retyping 'e' must hit cache for "de" as well.
    assert(composer.key(0xff08));
    typeString(composer, "e");
    assert(composer.view().candidates[0] == "我想用github的");
    assert(state.probeLookupCounts["woxiangyong"] == 1);
    assert(state.probeLookupCounts["de"] == 1);
}

void testProbeCacheInvalidationLifecycle() {
    FakeRimeState state;
    state.preedit = "x";
    state.probeTranslations = {
        {"wode", {"wo de", "我的"}},
    };
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    // 1. Commit via select() clears the probe cache for the next composition.
    typeString(composer, "wodeAPI");
    assert(composer.view().candidates[0] == "我的API");
    assert(state.probeLookupCounts["wode"] == 1);
    assert(composer.select(0));
    assert(composer.takeCommit() == "我的API");

    state.probeTranslations["wode"] = {"wo de", "我得"};
    typeString(composer, "wodeAPI");
    assert(composer.view().candidates[0] == "我得API");
    assert(state.probeLookupCounts["wode"] == 2);

    // 2. Explicit clear() invalidates cached entries.
    state.probeTranslations["wode"] = {"wo de", "我的"};
    composer.clear();
    typeString(composer, "wodeAPI");
    assert(composer.view().candidates[0] == "我的API");
    assert(state.probeLookupCounts["wode"] == 3);

    // 3. Backspacing raw_ to empty invalidates cached entries via refresh().
    state.probeTranslations["wode"] = {"wo de", "退格"};
    for (size_t i = 0; i < 7; ++i) {
        assert(composer.key(0xff08));
    }
    assert(composer.view().input.empty());
    typeString(composer, "wodeAPI");
    assert(composer.view().candidates[0] == "退格API");
    assert(state.probeLookupCounts["wode"] == 4);

    // 4. setNoLearning() clears cache and destroys the probe session across schema switches.
    state.probeTranslations["wode"] = {"wo de", "无痕"};
    assert(composer.setNoLearning(true));
    typeString(composer, "wodeAPI");
    assert(composer.view().candidates[0] == "无痕API");
    assert(state.probeLookupCounts["wode"] == 5);

    state.probeTranslations["wode"] = {"wo de", "常规"};
    assert(composer.setNoLearning(false));
    typeString(composer, "wodeAPI");
    assert(composer.view().candidates[0] == "常规API");
    assert(state.probeLookupCounts["wode"] == 6);

    // 5. setEnglishMode() clears cache when toggling modes.
    composer.clear();
    assert(composer.setEnglishMode(true));
    assert(composer.setEnglishMode(false));
    state.probeTranslations["wode"] = {"wo de", "切语"};
    typeString(composer, "wodeAPI");
    assert(composer.view().candidates[0] == "切语API");
    assert(state.probeLookupCounts["wode"] == 7);
}

void testProbeErrorsAndBlockedSessionNotCached() {
    auto verifyTransientFailure = [](auto setFail) {
        FakeRimeState state;
        state.preedit = "x";
        state.probeTranslations = {
            {"wode", {"wo de", "我的"}},
        };
        setFail(state, true);
        g_state = &state;

        RimeApi api = makeFakeApi();
        jizhu::Spellings spellings;
        jizhu::Composer composer(&api, spellings);
        assert(composer.ready());

        typeString(composer, "wodeAPI");
        assert(composer.view().candidates[0] == "wodeAPI");

        // Recovering from the transient probe failure must re-probe and succeed within the same composition.
        setFail(state, false);
        assert(composer.key(0xff08));
        assert(composer.key('I'));
        assert(composer.view().candidates[0] == "我的API");
    };

    verifyTransientFailure([](FakeRimeState& s, bool fail) { s.failProbeCreateSession = fail; });
    verifyTransientFailure([](FakeRimeState& s, bool fail) { s.failProbeSelectSchema = fail; });
    verifyTransientFailure([](FakeRimeState& s, bool fail) { s.failProbeSetInput = fail; });
    verifyTransientFailure([](FakeRimeState& s, bool fail) { s.failProbeGetContext = fail; });

    // Blocked session (failed jizhu_private schema switch) must neither probe nor poison cache.
    FakeRimeState state;
    state.preedit = "x";
    state.probeTranslations = {{"wode", {"wo de", "我的"}}};
    state.failPrivateSchemaSelect = true;
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    assert(!composer.setNoLearning(true));
    assert(!composer.key('w'));
    assert(state.probeLookupCount == 0);

    // Recovering to normal schema restores probing cleanly.
    assert(composer.setNoLearning(false));
    typeString(composer, "wodeAPI");
    assert(composer.view().candidates[0] == "我的API");
    assert(state.probeLookupCounts["wode"] == 1);
}

void testMixedGuardsAndEmbeddedPrefilterParity() {
    // 1. Pure-Chinese fullPinyin inputs with raw_ == lower short-circuit prefix/suffix and embedded scans.
    {
        FakeRimeState state;
        state.preedit = "wo de o pen ai de";  // Every syllable has a vowel => fullPinyin == true.
        state.candidates = {"我的欧喷爱的", "备选"};
        state.probeTranslations = {
            {"wode", {"wo de", "我的"}},
            {"de", {"de", "的"}},
        };
        g_state = &state;

        RimeApi api = makeFakeApi();
        jizhu::Spellings spellings;
        jizhu::Composer composer(&api, spellings);
        assert(composer.ready());

        typeString(composer, "wodeopenaide");
        assert(composer.view().candidates[0] == "我的欧喷爱的");
        assert(state.probeLookupCount == 0);

        // Same fullPinyin preedit but with uppercase letters ("wodeOpenAIde") must NOT short-circuit embedded scan.
        composer.clear();
        typeString(composer, "wodeOpenAIde");
        assert(composer.view().candidates[0] == "我的OpenAI的");
        assert(state.probeLookupCounts["wode"] == 1);
        assert(state.probeLookupCounts["de"] == 1);
    }

    // 2. Prefix/suffix cheap guards: short affixes, adaptiveWords, and consonant-doubled -ing.
    {
        FakeRimeState state;
        state.preedit = "x";
        state.probeTranslations = {
            {"nihao", {"ni hao", "你好"}},
            {"ting", {"ting", "听"}},
            {"de", {"de", "的"}},
        };
        g_state = &state;

        RimeApi api = makeFakeApi();
        jizhu::Spellings spellings;
        jizhu::Composer composer(&api, spellings);
        assert(composer.ready());

        // Short plain prefix (n == 2 < 3) is guarded; uppercase non-plain "OKnihao" still matches.
        typeString(composer, "oknihao");
        assert(composer.view().candidates[0] == "oknihao");
        assert(state.probeLookupCount == 0);

        composer.clear();
        typeString(composer, "OKnihao");
        assert(composer.view().candidates[0] == "OK你好");

        // Short plain suffix (lower.size() - n == 2 < 3) is guarded; mixed-case "GitHubde" still matches.
        composer.clear();
        state.probeLookupCount = 0;
        state.probeLookupCounts.clear();
        typeString(composer, "githubde");
        assert(composer.view().candidates[0] == "githubde");
        assert(state.probeLookupCounts["de"] == 0);

        composer.clear();
        typeString(composer, "GitHubde");
        assert(composer.view().candidates[0] == "GitHub的");

        // adaptiveWords ("you", "can") are guarded when plain, allowed when uppercase.
        composer.clear();
        state.probeLookupCount = 0;
        typeString(composer, "younihao");
        assert(composer.view().candidates[0] == "younihao");
        assert(state.probeLookupCount == 0);

        composer.clear();
        typeString(composer, "YOUnihao");
        assert(composer.view().candidates[0] == "YOU你好");

        // Consonant-doubled -ing ("chat" + "ting") is guarded when plain, zero probes on "ting".
        composer.clear();
        state.probeLookupCount = 0;
        state.probeLookupCounts.clear();
        typeString(composer, "chatting");
        assert(composer.view().candidates[0] == "chatting");
        assert(state.probeLookupCounts["ting"] == 0);
    }
}

void testEnglishTypoFrequencyMergeAndHint() {
    FakeRimeState state;
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());
    assert(composer.setEnglishMode(true));

    auto typeWord = [&](const std::string& word) {
        composer.clear();
        typeString(composer, word);
        auto view = composer.view();
        assert(!view.candidates.empty());
        assert(view.candidates[0] == word);
        // Candidates on page 1 must never contain duplicates.
        for (size_t i = 0; i < view.candidates.size(); ++i) {
            for (size_t j = i + 1; j < view.candidates.size(); ++j) {
                assert(view.candidates[i] != view.candidates[j]);
            }
        }
        return view;
    };
    auto rankOf = [](const std::vector<std::string>& candidates, const std::string& target) -> size_t {
        auto it = std::find(candidates.begin(), candidates.end(), target);
        assert(it != candidates.end());
        return static_cast<size_t>(it - candidates.begin());
    };

    // High-frequency changed-initial corrections must outrank rarer same-initial words
    // and surface as the "2 纠错" hint.
    {
        auto view = typeWord("knto");
        assert(view.candidates.size() >= 2);
        assert(view.candidates[1] == "into");
        assert(view.hint == "2 纠错 into");
        assert(rankOf(view.candidates, "into") < rankOf(view.candidates, "knot"));
    }
    {
        auto view = typeWord("kff");
        assert(view.candidates.size() >= 2);
        assert(view.candidates[1] == "off");
        assert(view.hint == "2 纠错 off");
        assert(rankOf(view.candidates, "off") < rankOf(view.candidates, "kfc"));
    }
    {
        auto view = typeWord("kittle");
        assert(view.candidates.size() >= 2);
        assert(view.candidates[1] == "little");
        assert(view.hint == "2 纠错 little");
        assert(rankOf(view.candidates, "little") < rankOf(view.candidates, "kettle"));
    }
    {
        auto view = typeWord("cown");
        assert(view.candidates.size() >= 2);
        assert(view.candidates[1] == "down");
        assert(view.hint == "2 纠错 down");
        assert(rankOf(view.candidates, "down") < rankOf(view.candidates, "crown"));
    }
    {
        // Capitalization is preserved when surfacing the higher-frequency correction.
        auto view = typeWord("Knto");
        assert(view.candidates.size() >= 2);
        assert(view.candidates[1] == "Into");
        assert(view.hint == "2 纠错 Into");
    }

    // Same-initial / same-final tie cases (including lower.front() == lower.back()) must not
    // duplicate candidates while still interleaving changed-initial corrections by frequency.
    {
        auto view = typeWord("telt");
        assert(view.candidates.size() >= 2);
        assert(view.candidates[1] == "text");
        assert(view.hint == "2 纠错 text");
        assert(rankOf(view.candidates, "test") < rankOf(view.candidates, "felt"));
        assert(rankOf(view.candidates, "felt") < rankOf(view.candidates, "tent"));
    }
    {
        auto view = typeWord("dodo");
        assert(view.candidates.size() >= 2);
        assert(view.candidates[1] == "doo");
        assert(view.hint == "2 纠错 doo");
    }

    // Existing length-bound guards remain intact.
    {
        auto maxPlusOne = typeWord("telecommunicationsx");
        assert(maxPlusOne.candidates == (std::vector<std::string>{"telecommunicationsx", "telecommunications"}));
        assert(maxPlusOne.hint == "2 纠错 telecommunications");

        auto tooLong = typeWord("internationalization");
        assert(tooLong.candidates == (std::vector<std::string>{"internationalization"}));
        assert(tooLong.hint.empty());
    }
}

void testEnglishPossessiveSuppressesFalsePriorityCorrections() {
    FakeRimeState state;
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());
    assert(composer.setEnglishMode(true));

    // Valid possessives of known dictionary words should not emit false Step 3 typo hints.
    for (const char* possessive : {"friend's", "window's", "setting's", "git's", "chat's", "Friend's"}) {
        composer.clear();
        typeString(composer, possessive);
        auto view = composer.view();
        assert(view.input == possessive);
        assert(view.hint.empty());
        assert((view.candidates == std::vector<std::string>{possessive}));
    }

    // Active personal English habit stems suppress Step 3 corrections unless no-learning is active.
    composer.setHabits({{"thar", "english", "thar"}});
    composer.clear();
    typeString(composer, "thar's");
    {
        auto view = composer.view();
        assert(view.hint.empty());
        assert((view.candidates == std::vector<std::string>{"thar's"}));
    }
    assert(composer.setNoLearning(true));
    composer.clear();
    typeString(composer, "thar's");
    {
        auto view = composer.view();
        assert(view.hint == "2 纠错 that's");
        assert(view.candidates.size() >= 2 && view.candidates[1] == "that's");
    }
    assert(composer.setNoLearning(false));
    composer.setHabits({});

    // Real apostrophe typos and missing-apostrophe contractions still get corrections.
    struct CorrectionCase {
        const char* input;
        const char* expected;
    };
    const CorrectionCase correctionCases[] = {
        {"thst's", "that's"},
        {"don'r", "don't"},
        {"dont", "don't"},
    };
    for (const auto& tc : correctionCases) {
        composer.clear();
        typeString(composer, tc.input);
        auto view = composer.view();
        assert(view.input == tc.input);
        assert(view.hint == std::string("2 纠错 ") + tc.expected);
        assert(view.candidates.size() >= 2 && view.candidates[1] == tc.expected);
    }

    // 1-letter stem typos like i's must not be treated as valid possessives.
    composer.clear();
    typeString(composer, "i's");
    {
        auto view = composer.view();
        assert(view.input == "i's");
        assert(view.hint == "2 纠错 i'm");
        assert(std::find(view.candidates.begin(), view.candidates.end(), "it's") != view.candidates.end());
    }

    // Malformed apostrophe inputs must be handled safely without out-of-bounds indexing.
    composer.clear();
    typeString(composer, "a's");
    composer.move(1);
    assert(composer.key(0xff08));  // Delete 'a' to leave leading "'s".
    {
        auto view = composer.view();
        assert(view.input == "'s");
        assert(view.hint.empty());
        assert((view.candidates == std::vector<std::string>{"'s"}));
    }

    composer.clear();
    typeString(composer, "a'b's");
    {
        auto view = composer.view();
        assert(view.input == "a'b's");
        assert(!view.candidates.empty() && view.candidates[0] == "a'b's");
    }
}

void testEnglishTwoLetterContractions() {
    FakeRimeState state;
    g_state = &state;

    RimeApi api = makeFakeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());
    assert(composer.setEnglishMode(true));

    auto type = [&](const std::string& text) {
        composer.clear();
        typeString(composer, text);
        return composer.view();
    };

    // "im" variants keep Step 1 priority prefix completions ("important", "import") ahead of Step 1b ("i'm").
    struct ImCase {
        const char* input;
        const char* prefix1;
        const char* prefix2;
        const char* contraction;
    };
    const ImCase imCases[] = {
        {"im", "important", "import", "i'm"},
        {"Im", "Important", "Import", "I'm"},
        {"IM", "IMPORTANT", "IMPORT", "I'M"},
    };
    for (const auto& tc : imCases) {
        auto view = type(tc.input);
        assert(view.candidates.size() >= 4);
        assert(view.candidates[0] == tc.input);
        assert(view.candidates[1] == tc.prefix1);
        assert(view.candidates[2] == tc.prefix2);
        assert(view.candidates[3] == tc.contraction);
        assert(view.hint == std::string("2 补全 ") + tc.prefix1);

        assert(composer.select(3));
        assert(composer.takeCommit() == tc.contraction);
        assert(composer.selection().kind == "english");
        assert(composer.selection().spelling == "i'm");
    }

    // "id" variants have no Step 1 priority prefix completions, so Step 1b surfaces "i'd" at slot 1.
    struct IdCase {
        const char* input;
        const char* contraction;
    };
    const IdCase idCases[] = {
        {"id", "i'd"},
        {"Id", "I'd"},
        {"ID", "I'D"},
    };
    for (const auto& tc : idCases) {
        auto view = type(tc.input);
        assert(view.candidates.size() >= 2);
        assert(view.candidates[0] == tc.input);
        assert(view.candidates[1] == tc.contraction);
        assert(view.hint == std::string("2 纠错 ") + tc.contraction);

        assert(composer.select(1));
        assert(composer.takeCommit() == tc.contraction);
        assert(composer.selection().kind == "english");
        assert(composer.selection().spelling == "i'd");
    }

    // Personal apostrophe habits participate in Step 1b and are skipped in noLearning mode,
    // while built-in "i'm" and "i'd" contractions remain available.
    composer.setHabits({{"a'b", "english", "a'b"}});
    {
        auto view = type("ab");
        assert(std::find(view.candidates.begin(), view.candidates.end(), "a'b") !=
               view.candidates.end());
    }
    assert(composer.setNoLearning(true));
    {
        auto view = type("ab");
        assert(std::find(view.candidates.begin(), view.candidates.end(), "a'b") ==
               view.candidates.end());

        auto imView = type("Im");
        assert(imView.candidates.size() >= 4);
        assert(imView.candidates[3] == "I'm");

        auto idView = type("Id");
        assert(idView.candidates.size() >= 2);
        assert(idView.candidates[1] == "I'd");
    }
    assert(composer.setNoLearning(false));
    composer.setHabits({});

    // Controls: 1-letter input ("i"), other 2-letter inputs ("in", "is", "it"),
    // and 3-letter contraction controls ("ill", "ive") preserve existing behavior.
    {
        auto view = type("i");
        assert(!view.candidates.empty());
        assert(view.candidates[0] == "i");
        assert(view.hint.find("2 纠错") == std::string::npos);
        for (size_t i = 1; i < view.candidates.size(); ++i) {
            assert(jizhu::lowerEnglish(view.candidates[i]).compare(0, 1, "i") == 0);
        }
    }
    for (const char* twoLetter : {"in", "is", "it"}) {
        auto view = type(twoLetter);
        assert(!view.candidates.empty());
        assert(view.candidates[0] == twoLetter);
        assert(view.hint.find("2 纠错") == std::string::npos);
        const std::string lower(twoLetter);
        for (size_t i = 1; i < view.candidates.size(); ++i) {
            assert(jizhu::lowerEnglish(view.candidates[i]).compare(0, lower.size(), lower) == 0);
        }
    }
    {
        auto illView = type("ill");
        assert(illView.candidates.size() >= 2);
        assert(illView.candidates[0] == "ill");
        assert(illView.candidates[1] == "i'll");
        assert(illView.hint == "2 纠错 i'll");

        auto iveView = type("ive");
        assert(iveView.candidates.size() >= 2);
        assert(iveView.candidates[0] == "ive");
        assert(iveView.candidates[1] == "i've");
        assert(iveView.hint == "2 纠错 i've");
    }
}

}  // namespace

int main() {
    testPage2DeduplicationAndSelectIndexMapping();
    testDuplicateAtEndOfListSetsNextFalse();
    testEarlyReturnProtectingFirstNativeNotRecordedAsPromoted();
    testRefreshClearsPromotedState();
    testPageOnePersonalPromotionPreservesNativeIndex();
    testDeepPersonalAndDreamHabitResolveOnSelect();
    testPartialSegmentSelectionOfPromotedPersonalCandidate();
    testOutOfVocabularyAndBoundedLookupFallback();
    testNonNativePromotionKindsSkipNativeLookup();
    testNoLearningSkipsPersonalAndHabitPromotions();
    testMixedCapitalizedPinyinAcronyms();
    testMixedUppercaseControlsRemainLiteral();
    testMixedCuratedBrandWords();
    testMixedAdaptiveWordsAndEnglishControls();
    testMixedContextWordsAndEnglishControls();
    testCapitalizedPinyinSkipsHistoryCorrectionAndPreservesNativeSelect();
    testInitializeFinalizeAndComposerRecovery();
    testProbeCacheHitsOnUnchangedPrefixesAndEmptyResults();
    testProbeCacheInvalidationLifecycle();
    testProbeErrorsAndBlockedSessionNotCached();
    testMixedGuardsAndEmbeddedPrefilterParity();
    testEnglishTypoFrequencyMergeAndHint();
    testEnglishPossessiveSuppressesFalsePriorityCorrections();
    testEnglishTwoLetterContractions();
    std::cout << "All input-core composer tests passed!\n";
    return 0;
}
