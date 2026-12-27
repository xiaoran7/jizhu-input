package dev.tanner.jizhu;

import android.content.res.Configuration;

import org.junit.Test;

import static org.junit.Assert.*;

public class CandidateLabelTest {
    @Test public void hardwareModePrefixesSelectableCandidatesOneThroughNine() {
        String[] words = {"你", "泥", "拟", "逆", "匿", "腻", "霓", "倪", "妮"};
        for (int i = 0; i < words.length; i++) {
            CandidateLabel.Label label = CandidateLabel.candidate(words[i], i, true);
            String expectedPrefix = (i + 1) + " ";
            assertEquals(expectedPrefix + words[i], label.text());
            assertTrue(label.hasHint());
            assertEquals(0, label.hintStart());
            assertEquals(expectedPrefix.length(), label.hintEnd());
            assertEquals(expectedPrefix, label.text().substring(label.hintStart(), label.hintEnd()));
            assertEquals(words[i] + "，按 " + (i + 1) + " 选择", label.contentDescription());
        }
    }

    @Test public void indexBoundariesOmitPrefixOutsideZeroToEight() {
        CandidateLabel.Label negative = CandidateLabel.candidate("候", -1, true);
        assertEquals("候", negative.text());
        assertFalse(negative.hasHint());
        assertEquals(0, negative.hintStart());
        assertEquals(0, negative.hintEnd());
        assertEquals("候", negative.contentDescription());

        CandidateLabel.Label ninth = CandidateLabel.candidate("九", 8, true);
        assertEquals("9 九", ninth.text());
        assertTrue(ninth.hasHint());
        assertEquals("9 ", ninth.text().substring(ninth.hintStart(), ninth.hintEnd()));
        assertEquals("九，按 9 选择", ninth.contentDescription());

        CandidateLabel.Label tenth = CandidateLabel.candidate("十", 9, true);
        assertEquals("十", tenth.text());
        assertFalse(tenth.hasHint());
        assertEquals(0, tenth.hintStart());
        assertEquals(0, tenth.hintEnd());
        assertEquals("十", tenth.contentDescription());

        CandidateLabel.Label eleventh = CandidateLabel.candidate("十一", 10, true);
        assertEquals("十一", eleventh.text());
        assertFalse(eleventh.hasHint());
        assertEquals("十一", eleventh.contentDescription());
    }

    @Test public void touchModeLeavesCandidateAndRawInputPlain() {
        boolean hwInactive = HardwareKeyRouter.isHardwareKeyboardActive(Configuration.HARDKEYBOARDHIDDEN_YES);
        assertFalse(hwInactive);

        CandidateLabel.Label first = CandidateLabel.candidate("机杼", 0, hwInactive);
        assertEquals("机杼", first.text());
        assertFalse(first.hasHint());
        assertEquals(0, first.hintStart());
        assertEquals(0, first.hintEnd());
        assertEquals("机杼", first.contentDescription());

        CandidateLabel.Label fourth = CandidateLabel.candidate("输入", 3, hwInactive);
        assertEquals("输入", fourth.text());
        assertFalse(fourth.hasHint());
        assertEquals("输入", fourth.contentDescription());

        CandidateLabel.Label raw = CandidateLabel.rawInput("jizhu", hwInactive);
        assertEquals("jizhu", raw.text());
        assertFalse(raw.hasHint());
        assertEquals(0, raw.hintStart());
        assertEquals(0, raw.hintEnd());
        assertEquals("原文 jizhu", raw.contentDescription());
    }

    @Test public void hardwareModeFormatsRawInputWithEnterCueAndNoDigitPrefix() {
        boolean hwActive = HardwareKeyRouter.isHardwareKeyboardActive(Configuration.HARDKEYBOARDHIDDEN_NO);
        assertTrue(hwActive);

        CandidateLabel.Label raw = CandidateLabel.rawInput("openai", hwActive);
        assertEquals("openai ↵", raw.text());
        assertFalse(Character.isDigit(raw.text().charAt(0)));
        assertTrue(raw.hasHint());
        assertEquals("openai".length(), raw.hintStart());
        assertEquals(raw.text().length(), raw.hintEnd());
        assertEquals(" ↵", raw.text().substring(raw.hintStart(), raw.hintEnd()));
        assertEquals("openai，按回车提交原文", raw.contentDescription());
    }

    @Test public void emptyAndNullTextNeverProduceDanglingPrefixOrCue() {
        for (boolean hw : new boolean[]{false, true}) {
            CandidateLabel.Label emptyCandidate = CandidateLabel.candidate("", 0, hw);
            assertEquals("", emptyCandidate.text());
            assertFalse(emptyCandidate.hasHint());
            assertEquals("", emptyCandidate.contentDescription());

            CandidateLabel.Label nullCandidate = CandidateLabel.candidate(null, 0, hw);
            assertEquals("", nullCandidate.text());
            assertFalse(nullCandidate.hasHint());
            assertEquals("", nullCandidate.contentDescription());

            CandidateLabel.Label emptyRaw = CandidateLabel.rawInput("", hw);
            assertEquals("", emptyRaw.text());
            assertFalse(emptyRaw.hasHint());
            assertEquals("", emptyRaw.contentDescription());

            CandidateLabel.Label nullRaw = CandidateLabel.rawInput(null, hw);
            assertEquals("", nullRaw.text());
            assertFalse(nullRaw.hasHint());
            assertEquals("", nullRaw.contentDescription());
        }
    }

    @Test public void supplementaryUnicodeTextKeepsExactUtf16HintBounds() {
        String text = "\uD83D\uDE00test";
        CandidateLabel.Label candidate = CandidateLabel.candidate(text, 2, true);
        assertEquals("3 " + text, candidate.text());
        assertEquals("3 ", candidate.text().substring(candidate.hintStart(), candidate.hintEnd()));

        CandidateLabel.Label raw = CandidateLabel.rawInput(text, true);
        assertEquals(text + " ↵", raw.text());
        assertEquals(" ↵", raw.text().substring(raw.hintStart(), raw.hintEnd()));
    }
}
