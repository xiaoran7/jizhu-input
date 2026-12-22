package dev.tanner.jizhu;

import java.util.ArrayList;
import java.util.List;

/** Tracks editor selection across self-initiated commits and backspaces. */
final class SelectionTracker {
    private static final int BACKSPACE = -1;

    private int cursor = -1;
    private boolean hasSelection;
    private final List<Integer> pending = new ArrayList<>();
    private final List<Integer> heads = new ArrayList<>();

    SelectionTracker() {
        heads.add(0);
    }

    void reset(int initialSelStart, int initialSelEnd) {
        if (initialSelStart < 0 || initialSelEnd < 0) {
            cursor = -1;
            hasSelection = false;
        } else {
            cursor = Math.min(initialSelStart, initialSelEnd);
            hasSelection = initialSelStart != initialSelEnd;
        }
        clearPending();
    }

    boolean hasSelection() {
        return hasSelection;
    }

    void onCommit(int length) {
        boolean replacing = hasSelection;
        hasSelection = false;
        if (length < 0 || (length == 0 && !replacing)) return;
        pending.add(length);
    }

    void onBackspace() {
        if (cursor >= 0 && maxPossibleCursor() == 0) return;
        pending.add(BACKSPACE);
    }

    boolean onUpdateSelection(int oldStart, int oldEnd, int start, int end) {
        if (start < 0 || end < 0) {
            cursor = -1;
            hasSelection = false;
            clearPending();
            return false;
        }
        if (start != end) {
            cursor = Math.min(start, end);
            hasSelection = true;
            clearPending();
            return false;
        }
        if (!hasSelection && !pending.isEmpty()) {
            int baseLo;
            int baseHi;
            if (cursor >= 0) {
                baseLo = cursor;
                baseHi = cursor;
            } else if (oldStart >= 0 && oldEnd >= 0) {
                baseLo = Math.min(oldStart, oldEnd);
                baseHi = baseLo;
            } else {
                baseLo = 0;
                baseHi = Integer.MAX_VALUE;
            }
            boolean[] matched = new boolean[pending.size() + 1];
            int minMatched = -1;
            for (int head : heads) {
                int lo = baseLo;
                int hi = baseHi;
                for (int i = head; i < pending.size(); i++) {
                    int op = pending.get(i);
                    if (op >= 0) {
                        lo += op;
                        if (hi != Integer.MAX_VALUE) hi += op;
                    } else {
                        lo = Math.max(0, lo - 2);
                        if (hi != Integer.MAX_VALUE) hi = Math.max(0, hi - 1);
                    }
                    if (start >= lo && start <= hi) {
                        matched[i + 1] = true;
                        if (minMatched < 0 || i + 1 < minMatched) minMatched = i + 1;
                    }
                }
            }
            if (minMatched >= 0) {
                pending.subList(0, minMatched).clear();
                heads.clear();
                for (int i = minMatched; i < matched.length; i++) {
                    if (matched[i]) heads.add(i - minMatched);
                }
                cursor = start;
                hasSelection = false;
                return true;
            }
        }
        cursor = start;
        hasSelection = false;
        clearPending();
        return false;
    }

    private int maxPossibleCursor() {
        int best = 0;
        for (int head : heads) {
            int hi = cursor;
            for (int i = head; i < pending.size(); i++) {
                int op = pending.get(i);
                hi = op >= 0 ? hi + op : Math.max(0, hi - 1);
            }
            if (hi > best) best = hi;
        }
        return best;
    }

    private void clearPending() {
        pending.clear();
        heads.clear();
        heads.add(0);
    }
}
