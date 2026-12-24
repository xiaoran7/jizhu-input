#include "composer.h"

#include <algorithm>
#include <cassert>
#include <cstring>
#include <iostream>
#include <string>
#include <vector>

namespace {

// Minimal stateful fake librime backend modeling confirmed segments, caret
// repositioning, segment reopening, candidate paging, and Backspace/Delete.
struct FakeRime {
    struct Segment {
        size_t rawStart = 0;
        size_t rawEnd = 0;
        std::string text;
    };

    struct CandidateState {
        std::vector<std::string> items;
    };

    static FakeRime* active;

    std::string input;
    size_t caret = 0;
    std::vector<Segment> confirmed;
    std::string preeditStorage;
    std::vector<std::string> currentCandidates;
    std::vector<int> processedKeys;
    int candidateFetchCalls = 0;
    bool openSession = false;

    void reset() {
        input.clear();
        caret = 0;
        confirmed.clear();
        preeditStorage.clear();
        currentCandidates.clear();
        processedKeys.clear();
        candidateFetchCalls = 0;
        openSession = false;
    }

    size_t confirmedRawEnd() const {
        return confirmed.empty() ? 0 : confirmed.back().rawEnd;
    }

    void rebuildPreedit(size_t& selStartOut, size_t& cursorPosOut) {
        preeditStorage.clear();
        for (const auto& seg : confirmed) preeditStorage += seg.text;
        selStartOut = preeditStorage.size();
        const size_t suffixStart = confirmedRawEnd();
        const std::string suffix = input.substr(suffixStart);
        preeditStorage += suffix;
        if (caret <= suffixStart) cursorPosOut = selStartOut;
        else cursorPosOut = selStartOut + (caret - suffixStart);
    }

    void updateCandidatesForCurrentCaret() {
        currentCandidates.clear();
        const size_t suffixStart = confirmedRawEnd();
        const std::string visible = caret > suffixStart ? input.substr(suffixStart, caret - suffixStart) : "";
        if (visible.empty()) return;
        for (int i = 0; i < 12; ++i) {
            currentCandidates.push_back(visible + "_cand_" + std::to_string(i));
        }
    }

    static RimeSessionId createSession() {
        active->openSession = true;
        return 1;
    }

    static Bool destroySession(RimeSessionId) {
        active->openSession = false;
        return True;
    }

    static Bool getCurrentSchema(RimeSessionId, char* schemaId, size_t bufferSize) {
        const char* name = "jizhu";
        if (bufferSize < std::strlen(name) + 1) return False;
        std::strcpy(schemaId, name);
        return True;
    }

    static Bool selectSchema(RimeSessionId, const char*) { return True; }

    static const char* getVersion() { return "fake-rime"; }

    static const char* getInput(RimeSessionId) { return active->input.c_str(); }

    static Bool setInput(RimeSessionId, const char* value) {
        active->input = value ? value : "";
        active->caret = active->input.size();
        active->confirmed.clear();
        return True;
    }

    static size_t getCaretPos(RimeSessionId) { return active->caret; }

    static void setCaretPos(RimeSessionId, size_t pos) {
        active->caret = std::min(pos, active->input.size());
        // Moving the caret into a confirmed segment reopens that segment and any later ones.
        while (!active->confirmed.empty() && active->caret < active->confirmed.back().rawEnd) {
            active->confirmed.pop_back();
        }
    }

    static Bool processKey(RimeSessionId, int keycode, int) {
        active->processedKeys.push_back(keycode);
        if (keycode == 0xff08) {  // Backspace
            if (active->caret == 0) return False;
            // Backspace at a confirmed segment boundary undoes the confirmed segment
            // without deleting any raw letters.
            if (!active->confirmed.empty() && active->caret == active->confirmed.back().rawEnd) {
                active->confirmed.pop_back();
                return True;
            }
            active->input.erase(active->caret - 1, 1);
            --active->caret;
            return True;
        }
        if (keycode == 0xffff) {  // Delete
            if (active->caret >= active->input.size()) return False;
            active->input.erase(active->caret, 1);
            return True;
        }
        if (keycode >= 32 && keycode < 127) {
            active->input.insert(active->caret, 1, char(keycode));
            ++active->caret;
            return True;
        }
        return False;
    }

    static Bool selectCandidate(RimeSessionId, size_t) {
        // Confirm the next fixed-width chunk of raw input as a 3-byte UTF-8 Hanzi segment.
        const size_t start = active->confirmedRawEnd();
        const size_t remaining = active->input.size() - start;
        if (remaining == 0) return False;
        if (active->confirmed.empty() && remaining >= 2) {
            active->confirmed.push_back({start, start + 2, "你"});
            active->caret = active->input.size();
            return True;
        }
        if (active->confirmed.size() == 1 && remaining >= 3) {
            active->confirmed.push_back({start, start + 3, "好"});
            active->caret = active->input.size();
            return True;
        }
        return False;
    }

    static Bool commitComposition(RimeSessionId) { return False; }
    static Bool getCommit(RimeSessionId, RimeCommit*) { return False; }
    static Bool freeCommit(RimeCommit*) { return True; }

    static void clearComposition(RimeSessionId) {
        active->input.clear();
        active->caret = 0;
        active->confirmed.clear();
        active->currentCandidates.clear();
    }

    static Bool getContext(RimeSessionId, RimeContext* ctx) {
        size_t selStart = 0;
        size_t cursorPos = 0;
        active->rebuildPreedit(selStart, cursorPos);
        ctx->composition.length = static_cast<int>(active->preeditStorage.size());
        ctx->composition.sel_start = static_cast<int>(selStart);
        ctx->composition.sel_end = static_cast<int>(active->preeditStorage.size());
        ctx->composition.cursor_pos = static_cast<int>(cursorPos);
        ctx->composition.preedit = active->preeditStorage.data();
        ctx->menu.num_candidates = 0;
        ctx->commit_text_preview = nullptr;
        return True;
    }

    static Bool freeContext(RimeContext*) { return True; }

    static Bool candidateListFromIndex(RimeSessionId, RimeCandidateListIterator* it, int index) {
        ++active->candidateFetchCalls;
        active->updateCandidatesForCurrentCaret();
        auto* state = new CandidateState{active->currentCandidates};
        it->ptr = state;
        it->index = index - 1;
        it->candidate = {};
        return True;
    }

    static Bool candidateListNext(RimeCandidateListIterator* it) {
        auto* state = static_cast<CandidateState*>(it->ptr);
        const int nextIndex = it->index + 1;
        if (!state || nextIndex < 0 || static_cast<size_t>(nextIndex) >= state->items.size()) {
            return False;
        }
        it->index = nextIndex;
        it->candidate.text = state->items[static_cast<size_t>(nextIndex)].data();
        return True;
    }

    static void candidateListEnd(RimeCandidateListIterator* it) {
        delete static_cast<CandidateState*>(it->ptr);
        it->ptr = nullptr;
    }

    static RimeApi makeApi() {
        RimeApi api{};
        api.create_session = createSession;
        api.destroy_session = destroySession;
        api.get_current_schema = getCurrentSchema;
        api.select_schema = selectSchema;
        api.get_version = getVersion;
        api.get_input = getInput;
        api.set_input = setInput;
        api.get_caret_pos = getCaretPos;
        api.set_caret_pos = setCaretPos;
        api.process_key = processKey;
        api.select_candidate = selectCandidate;
        api.commit_composition = commitComposition;
        api.get_commit = getCommit;
        api.free_commit = freeCommit;
        api.clear_composition = clearComposition;
        api.get_context = getContext;
        api.free_context = freeContext;
        api.candidate_list_from_index = candidateListFromIndex;
        api.candidate_list_next = candidateListNext;
        api.candidate_list_end = candidateListEnd;
        return api;
    }
};

FakeRime* FakeRime::active = nullptr;

// Helper: type "nihaoshijie" and confirm two segments ("你" for "ni", "好" for "hao"),
// leaving "shijie" unconfirmed (segmentStart_ == 6, raw_.size() == 11).
void setupTwoConfirmedSegments(jizhu::Composer& composer) {
    for (char c : std::string("nihaoshijie")) {
        assert(composer.key(c));
    }
    assert(composer.select(0));  // Confirms "ni" -> "你" (3 UTF-8 bytes)
    assert(composer.select(0));  // Confirms "hao" -> "好" (3 UTF-8 bytes)
    auto v = composer.view();
    assert(v.input == "nihaoshijie");
    assert(v.preedit == "你好shijie");
    assert(v.caret == std::string::npos);
    assert(composer.caret() == 11);
}

void testReopenSecondSegmentBoundaryAndBackspaceUndo() {
    FakeRime fake;
    FakeRime::active = &fake;
    RimeApi api = FakeRime::makeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    setupTwoConfirmedSegments(composer);
    fake.processedKeys.clear();

    // Move left to raw offset 2 (boundary right after "你", reopening "好").
    composer.move(2);

    auto v = composer.view();
    assert(v.preedit == "你haoshijie");
    // "你" is 3 UTF-8 bytes; caret must be at offset 3 (not at preedit.size() == 12).
    assert(v.caret == 3);
    assert(composer.caret() == 2);
    // Rime caret must have been reset to raw_.size() so full suffix candidates were fetched.
    assert(fake.caret == 11);
    assert(!v.candidates.empty());
    assert(v.candidates[0] == "haoshijie_cand_0");

    // Backspace at segment boundary (segmentCaret_ == segmentStart_ == 3) must send
    // Backspace (0xff08) to undo "你" without deleting any letter from raw_.
    assert(composer.key(0xff08));
    assert(fake.processedKeys.size() == 1);
    assert(fake.processedKeys[0] == 0xff08);
    assert(composer.view().input == "nihaoshijie");
    assert(composer.caret() == 2);
    assert(fake.confirmed.empty());
}

void testReopenSecondSegmentInteriorAndBackspaceDelete() {
    FakeRime fake;
    FakeRime::active = &fake;
    RimeApi api = FakeRime::makeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    setupTwoConfirmedSegments(composer);
    fake.processedKeys.clear();

    // Move left to raw offset 4 (inside reopened "hao": "你ha|oshijie").
    composer.move(4);

    auto v = composer.view();
    assert(v.preedit == "你haoshijie");
    // "你" (3 bytes) + "ha" (2 bytes) == 5.
    assert(v.caret == 5);
    assert(composer.caret() == 4);
    assert(fake.caret == 11);
    assert(!v.candidates.empty());
    assert(v.candidates[0] == "haoshijie_cand_0");

    // Backspace inside the reopened segment (segmentCaret_ 5 > segmentStart_ 3) must
    // decrement caret_ and send Delete (0xffff) to remove 'a' at raw index 3.
    assert(composer.key(0xff08));
    assert(fake.processedKeys.size() == 1);
    assert(fake.processedKeys[0] == 0xffff);
    assert(composer.view().input == "nihoshijie");
    assert(composer.caret() == 3);
    // Earlier confirmed segment "你" remains intact.
    assert(fake.confirmed.size() == 1);
    assert(composer.view().preedit == "你hoshijie");
    assert(composer.view().caret == 4);
}

void testMoveWithinSameSuffixPreservesPagesWithoutRefresh() {
    FakeRime fake;
    FakeRime::active = &fake;
    RimeApi api = FakeRime::makeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    setupTwoConfirmedSegments(composer);
    // Advance to page 2 before moving within the unconfirmed suffix.
    auto page1 = composer.view();
    assert(page1.next);
    composer.page(false);
    auto page2 = composer.view();
    assert(page2.previous);
    assert(!page2.candidates.empty());
    const std::string page2First = page2.candidates[0];

    const int fetchesBeforeMove = fake.candidateFetchCalls;
    // Move to raw offset 7 (inside unconfirmed "shijie": "你好sh|ijie").
    composer.move(7);

    auto afterMove = composer.view();
    // No refresh should have occurred; candidate fetch count and page 2 stay preserved.
    assert(fake.candidateFetchCalls == fetchesBeforeMove);
    assert(afterMove.previous);
    assert(!afterMove.candidates.empty());
    assert(afterMove.candidates[0] == page2First);
    // "你好" (6 bytes) + "sh" (2 bytes) == 8.
    assert(afterMove.caret == 8);
    assert(composer.caret() == 7);
    // Rime caret must be restored to raw_.size().
    assert(fake.caret == 11);

    // Moving to or past raw_.size() clamps caret_ and hides the inline caret.
    composer.move(99);
    assert(composer.caret() == 11);
    assert(composer.view().caret == std::string::npos);
    assert(fake.caret == 11);
    assert(fake.candidateFetchCalls == fetchesBeforeMove);
}

void testReopenFirstConfirmedSegment() {
    FakeRime fake;
    FakeRime::active = &fake;
    RimeApi api = FakeRime::makeApi();
    jizhu::Spellings spellings;
    jizhu::Composer composer(&api, spellings);
    assert(composer.ready());

    setupTwoConfirmedSegments(composer);

    // Move left into the first confirmed segment ("ni") so segmentStart_ becomes 0.
    composer.move(1);

    auto v = composer.view();
    assert(fake.confirmed.empty());
    assert(fake.caret == 11);
    assert(composer.caret() == 1);
    // With segmentStart_ == 0 and caret_ < raw_.size(), view() shows raw_ and caret_.
    assert(v.preedit == "nihaoshijie");
    assert(v.caret == 1);
    assert(!v.candidates.empty());
    assert(v.candidates[0] == "nihaoshijie_cand_0");
}

}  // namespace

int main() {
    testReopenSecondSegmentBoundaryAndBackspaceUndo();
    testReopenSecondSegmentInteriorAndBackspaceDelete();
    testMoveWithinSameSuffixPreservesPagesWithoutRefresh();
    testReopenFirstConfirmedSegment();
    std::cout << "All input-core composer move tests passed!\n";
    return 0;
}
