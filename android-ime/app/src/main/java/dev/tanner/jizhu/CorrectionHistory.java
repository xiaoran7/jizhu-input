package dev.tanner.jizhu;

import java.util.LinkedHashMap;
import java.util.Map;

/** Scores confirmed edits for one dictation. History arrives newest first. */
final class CorrectionHistory {
    private final String transcript;
    private final long now;
    private final Map<String, Double> scores = new LinkedHashMap<>();
    private boolean exact;

    CorrectionHistory(String transcript, long now) {
        this.transcript = transcript;
        this.now = now;
    }

    void add(String original, String corrected, long occurred) {
        if (original.isEmpty() || corrected.isEmpty() || transcript.equals(corrected) || occurred > now) return;
        boolean matches = original.equals(transcript);
        if (matches && !exact) {
            scores.clear();
            exact = true;
        }
        if (!matches && (exact || !similar(original))) return;
        double days = (now - occurred) / 86_400_000.0;
        scores.merge(corrected, Math.pow(0.5, days / 45), Double::sum);
    }

    String best() {
        return scores.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
    }

    private boolean similar(String other) {
        int length = transcript.length();
        if (length < 8 || length > 96 || other.length() < 8 || other.length() > 96) return false;
        int limit = Math.min(3, Math.min(length, other.length()) / 4);
        if (Math.abs(length - other.length()) > limit) return false;
        // Levenshtein distance with one row, bounded to short Chinese phrases.
        int[] row = new int[length + 1];
        for (int j = 0; j <= length; ++j) row[j] = j;
        for (int i = 1; i <= other.length(); ++i) {
            int diagonal = row[0];
            row[0] = i;
            for (int j = 1; j <= length; ++j) {
                int above = row[j];
                int substitute = diagonal + (other.charAt(i - 1) == transcript.charAt(j - 1) ? 0 : 1);
                row[j] = Math.min(substitute, Math.min(row[j - 1], above) + 1);
                diagonal = above;
            }
        }
        return row[length] <= limit;
    }
}
