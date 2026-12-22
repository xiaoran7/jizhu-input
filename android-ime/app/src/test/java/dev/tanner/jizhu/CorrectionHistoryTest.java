package dev.tanner.jizhu;

import org.junit.Test;
import static org.junit.Assert.*;

public class CorrectionHistoryTest {
    @Test public void repeatedAudioCanVaryAtTheEndButExactMatchWins() {
        String heard = "前天下午开会请记得爱上了";
        var history = new CorrectionHistory(heard, 1000);
        history.add("前天下午开会请记得带上神了", "今天下午开会，请记得带上资料。", 990);
        assertEquals("今天下午开会，请记得带上资料。", history.best());
        history.add(heard, "前天下午开会，请记得带上资料。", 900);
        assertEquals("前天下午开会，请记得带上资料。", history.best());
    }

    @Test public void recentEditBeatsTwoOldOnesAndFutureEventsAreIgnored() {
        long halfLife = 45L * 86_400_000;
        var history = new CorrectionHistory("记住", 3 * halfLife);
        history.add("记住", "机杼", 3 * halfLife);
        history.add("记住", "机主", halfLife);
        history.add("记住", "机主", halfLife - 1);
        history.add("记住", "寄住", 4 * halfLife);
        assertEquals("机杼", history.best());
    }

    @Test public void unrelatedAndShortPhrasesStaySeparate() {
        var shortPhrase = new CorrectionHistory("周一见", 100);
        shortPhrase.add("周二见", "星期二见", 5);
        assertNull(shortPhrase.best());
        var longPhrase = new CorrectionHistory("明天到机场接朋友", 100);
        longPhrase.add("今天下午记得带资料", "今天下午带资料", 5);
        assertNull(longPhrase.best());
    }
}
