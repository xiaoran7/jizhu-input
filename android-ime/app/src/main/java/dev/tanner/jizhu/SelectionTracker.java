package dev.tanner.jizhu;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Tracks editor selection across self-initiated commits, enters, and backspaces. */
final class SelectionTracker {
    static final int MAX_PENDING = 16;
    static final long PENDING_TTL_MS = 1500L;
    static final int KEY_BACKSPACE_MAX = 16;

    private record Op(int minDelta, int maxDelta, long timeMs) {}

    private final LongSupplier clockMs;
    private int cursor = -1;
    private boolean hasSelection;
    private final List<Op> pending = new ArrayList<>();
    private final List<Integer> heads = new ArrayList<>();

    SelectionTracker() {
        this(() -> System.nanoTime() / 1_000_000L);
    }

    SelectionTracker(LongSupplier clockMs) {
        this.clockMs = clockMs;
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

    boolean hasPending() {
        return !pending.isEmpty();
    }

    void onCommit(int length) {
        boolean replacing = hasSelection;
        hasSelection = false;
        if (length < 0 || (length == 0 && !replacing)) return;
        enqueue(length, length);
    }

    void onEnter() {
        hasSelection = false;
        enqueue(0, 1);
    }

    void onKeyBackspace() {
        long now = clockMs.getAsLong();
        prune(now);
        boolean replacing = hasSelection;
        hasSelection = false;
        if (replacing) {
            enqueueAt(0, 0, now);
            return;
        }
        if (cursor >= 0 && maxPossibleCursor() == 0) return;
        enqueueAt(-KEY_BACKSPACE_MAX, 0, now);
    }

    static int previousGraphemeStart(CharSequence text, int offset) {
        if (text == null || text.length() == 0 || offset <= 0) return 0;
        int clamped = Math.min(offset, text.length());
        BreakIterator iterator = BreakIterator.getCharacterInstance();
        iterator.setText(text.toString());
        int prev = iterator.preceding(clamped);
        return prev == BreakIterator.DONE ? 0 : prev;
    }

    static int nextGraphemeEnd(CharSequence text, int offset) {
        if (text == null || text.length() == 0) return 0;
        int length = text.length();
        if (offset >= length) return length;
        int clamped = Math.max(0, offset);
        BreakIterator iterator = BreakIterator.getCharacterInstance();
        iterator.setText(text.toString());
        int next = iterator.following(clamped);
        return next == BreakIterator.DONE ? length : next;
    }

    static boolean endsWithDigit(CharSequence text) {
        return text != null && text.length() > 0 && Character.isDigit(text.charAt(text.length() - 1));
    }

    static boolean hasDigitBeforeLastGrapheme(CharSequence text) {
        if (text == null || text.length() == 0) return false;
        int beforeLast = previousGraphemeStart(text, text.length());
        return beforeLast > 0 && Character.isDigit(text.charAt(beforeLast - 1));
    }

    static boolean hasDigitBeforeCursor(CharSequence text, int selectionStart, int selectionEnd) {
        if (text == null || text.length() == 0 || selectionStart <= 0 || selectionStart != selectionEnd) {
            return false;
        }
        int cursor = Math.min(selectionStart, text.length());
        return cursor > 0 && Character.isDigit(Character.codePointBefore(text, cursor));
    }

    /** Tracks decimal-period state across commits, enters, and idle soft backspaces. */
    static final class DecimalPeriodState {
        private boolean afterDigit;
        private boolean pendingBackspaceSync;

        boolean isAfterDigit() {
            return afterDigit;
        }

        void reset() {
            afterDigit = false;
            pendingBackspaceSync = false;
        }

        boolean onCommit(boolean chinese, CharSequence text, boolean syncSelectionUpdate) {
            pendingBackspaceSync = syncSelectionUpdate;
            return setAfterDigit(chinese && endsWithDigit(text));
        }

        boolean onPassthrough(boolean digit) {
            pendingBackspaceSync = false;
            return setAfterDigit(digit);
        }

        boolean onEnter() {
            pendingBackspaceSync = false;
            return setAfterDigit(false);
        }

        boolean syncCursor(boolean chinese, CharSequence text, int selectionStart, int selectionEnd) {
            pendingBackspaceSync = false;
            return setAfterDigit(chinese && hasDigitBeforeCursor(text, selectionStart, selectionEnd));
        }

        boolean syncBeforeCursor(boolean allowContextRead, boolean hasSelection,
                                 Supplier<CharSequence> textBeforeCursor) {
            pendingBackspaceSync = false;
            if (!allowContextRead || hasSelection) {
                return false;
            }
            CharSequence before = textBeforeCursor == null ? null : textBeforeCursor.get();
            return setAfterDigit(endsWithDigit(before));
        }

        boolean onIdleBackspace(boolean allowContextRead, Supplier<CharSequence> textBeforeCursor) {
            return onIdleBackspace(allowContextRead, textBeforeCursor, false);
        }

        boolean onIdleBackspace(boolean allowContextRead, Supplier<CharSequence> textBeforeCursor,
                                boolean replacingSelection) {
            if (!allowContextRead) {
                pendingBackspaceSync = false;
                return setAfterDigit(false);
            }
            pendingBackspaceSync = true;
            CharSequence before = textBeforeCursor == null ? null : textBeforeCursor.get();
            boolean nextAfterDigit = replacingSelection
                    ? endsWithDigit(before)
                    : hasDigitBeforeLastGrapheme(before);
            return setAfterDigit(nextAfterDigit);
        }

        boolean onOwnSelectionUpdate(boolean allowContextRead, Supplier<CharSequence> textBeforeCursor,
                                     boolean hasPendingSelectionOps) {
            if (!pendingBackspaceSync) {
                return false;
            }
            if (!allowContextRead) {
                pendingBackspaceSync = false;
                return false;
            }
            pendingBackspaceSync = hasPendingSelectionOps;
            CharSequence before = textBeforeCursor == null ? null : textBeforeCursor.get();
            if (before == null) {
                return false;
            }
            return setAfterDigit(endsWithDigit(before));
        }

        private boolean setAfterDigit(boolean value) {
            if (afterDigit == value) return false;
            afterDigit = value;
            return true;
        }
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
        prune(clockMs.getAsLong());
        if (!hasSelection && !pending.isEmpty()) {
            int base = cursor >= 0 ? cursor
                    : (oldStart >= 0 && oldEnd >= 0 ? Math.min(oldStart, oldEnd) : -1);
            if (base >= 0) {
                boolean[] matched = new boolean[pending.size() + 1];
                int minMatched = -1;
                for (int head : heads) {
                    int lo = base;
                    int hi = base;
                    for (int i = head; i < pending.size(); i++) {
                        Op op = pending.get(i);
                        lo = Math.max(0, lo + op.minDelta);
                        hi = Math.max(0, hi + op.maxDelta);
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
        }
        cursor = start;
        hasSelection = false;
        clearPending();
        return false;
    }

    private void enqueue(int minDelta, int maxDelta) {
        long now = clockMs.getAsLong();
        prune(now);
        enqueueAt(minDelta, maxDelta, now);
    }

    private void enqueueAt(int minDelta, int maxDelta, long now) {
        if (pending.size() >= MAX_PENDING) {
            evict(pending.size() - MAX_PENDING + 1);
        }
        pending.add(new Op(minDelta, maxDelta, now));
    }

    private void prune(long now) {
        int expired = 0;
        while (expired < pending.size() && now - pending.get(expired).timeMs > PENDING_TTL_MS) {
            expired++;
        }
        if (expired > 0) evict(expired);
    }

    private void evict(int count) {
        pending.subList(0, count).clear();
        if (pending.isEmpty()) {
            heads.clear();
            heads.add(0);
        } else {
            List<Integer> nextHeads = new ArrayList<>(heads.size());
            for (int head : heads) {
                int shifted = Math.max(0, head - count);
                if (nextHeads.isEmpty() || nextHeads.get(nextHeads.size() - 1) != shifted) {
                    nextHeads.add(shifted);
                }
            }
            heads.clear();
            heads.addAll(nextHeads);
        }
        cursor = -1;
    }

    private int maxPossibleCursor() {
        int best = 0;
        for (int head : heads) {
            int hi = cursor;
            for (int i = head; i < pending.size(); i++) {
                hi = Math.max(0, hi + pending.get(i).maxDelta);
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
