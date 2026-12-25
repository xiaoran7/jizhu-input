package dev.tanner.jizhu;

import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.accessibility.AccessibilityEvent;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class HintedKeyViewTest {
    private static final long LONG_PRESS_TIMEOUT_MS = 400L;

    private static final class FakeHintedKeyView implements Ui.HintedKeyTarget {
        boolean enabled = true;
        boolean shown = true;
        boolean attached = true;
        int width = 100;
        int height = 100;
        boolean pressed;
        boolean soundEffectsEnabled = true;
        float hotspotX = Float.NaN;
        float hotspotY = Float.NaN;
        int performClickCalls;
        int performLongClickCalls;
        final List<Integer> haptics = new ArrayList<>();
        final List<Integer> sounds = new ArrayList<>();
        final List<Integer> accessibilityEvents = new ArrayList<>();
        Runnable scheduledCallback;
        long scheduledDelayMs = -1L;
        Runnable clickListener;
        Ui.HintedTouchHandler touchHandler;
        Runnable detachListener;

        @Override public boolean isEnabled() { return enabled; }
        @Override public boolean isShown() { return shown; }
        @Override public boolean isAttachedToWindow() { return attached; }
        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }
        @Override public void setPressed(boolean pressed) { this.pressed = pressed; }
        @Override public void drawableHotspotChanged(float x, float y) {
            this.hotspotX = x;
            this.hotspotY = y;
        }
        @Override public void performHapticFeedback(int feedbackConstant) {
            haptics.add(feedbackConstant);
        }
        @Override public void playSoundEffect(int soundConstant) {
            if (!soundEffectsEnabled) return;
            sounds.add(soundConstant);
        }
        @Override public boolean isSoundEffectsEnabled() { return soundEffectsEnabled; }
        @Override public void setSoundEffectsEnabled(boolean enabled) {
            this.soundEffectsEnabled = enabled;
        }
        @Override public boolean performClick() {
            performClickCalls++;
            boolean result = false;
            if (clickListener != null) {
                playSoundEffect(SoundEffectConstants.CLICK);
                clickListener.run();
                result = true;
            }
            accessibilityEvents.add(AccessibilityEvent.TYPE_VIEW_CLICKED);
            return result;
        }
        @Override public boolean performLongClick() {
            performLongClickCalls++;
            return true;
        }
        @Override public void postDelayed(Runnable action, long delayMillis) {
            this.scheduledCallback = action;
            this.scheduledDelayMs = delayMillis;
        }
        @Override public void removeCallbacks(Runnable action) {
            if (this.scheduledCallback == action) {
                this.scheduledCallback = null;
                this.scheduledDelayMs = -1L;
            }
        }
        @Override public void setOnClickListener(Runnable listener) {
            this.clickListener = listener;
        }
        @Override public void setTouchHandler(Ui.HintedTouchHandler handler) {
            this.touchHandler = handler;
        }
        @Override public void setOnDetachListener(Runnable onDetach) {
            this.detachListener = onDetach;
        }

        boolean touch(int action, float x, float y) {
            return touchHandler.onTouch(action, x, y);
        }

        void fireScheduledHold() {
            Runnable callback = scheduledCallback;
            scheduledCallback = null;
            if (callback != null) callback.run();
        }
    }

    @Test public void normalTouchTapDispatchesPerformClickAndAccessibilityOnceWithoutDuplicateFeedback() {
        Ui ui = new Ui(null);
        FakeHintedKeyView key = new FakeHintedKeyView();
        List<String> events = new ArrayList<>();

        ui.attachHintedKey(
                key,
                () -> events.add("tap"),
                () -> events.add("preview:show"),
                () -> events.add("preview:hide"),
                48,
                LONG_PRESS_TIMEOUT_MS,
                () -> events.add("beforeDown"));

        assertTrue(key.touch(MotionEvent.ACTION_DOWN, 20f, 30f));
        assertTrue(key.pressed);
        assertEquals(20f, key.hotspotX, 0.01f);
        assertEquals(30f, key.hotspotY, 0.01f);
        assertNotNull(key.scheduledCallback);
        assertEquals(LONG_PRESS_TIMEOUT_MS, key.scheduledDelayMs);
        assertEquals(0, key.performClickCalls);
        assertEquals(List.of(HapticFeedbackConstants.KEYBOARD_TAP), key.haptics);
        assertEquals(List.of(SoundEffectConstants.CLICK), key.sounds);

        assertTrue(key.touch(MotionEvent.ACTION_UP, 25f, 35f));
        assertFalse(key.pressed);
        assertNull(key.scheduledCallback);
        assertTrue(key.soundEffectsEnabled);
        assertEquals(1, key.performClickCalls);
        assertEquals(List.of(AccessibilityEvent.TYPE_VIEW_CLICKED), key.accessibilityEvents);
        assertEquals(List.of(HapticFeedbackConstants.KEYBOARD_TAP), key.haptics);
        assertEquals(List.of(SoundEffectConstants.CLICK), key.sounds);
        assertEquals(List.of("beforeDown", "preview:show", "preview:hide", "tap"), events);
    }

    @Test public void rolloverSettleDispatchesPerformClickAndAccessibilityOnceAndBlocksUpDuplicate() {
        Ui ui = new Ui(null);
        FakeHintedKeyView keyA = new FakeHintedKeyView();
        FakeHintedKeyView keyB = new FakeHintedKeyView();
        List<String> commits = new ArrayList<>();
        int[] beforeDownA = {0};
        int[] previewHideA = {0};

        ui.attachHintedKey(
                keyA,
                () -> commits.add("a"),
                null,
                () -> previewHideA[0]++,
                48,
                LONG_PRESS_TIMEOUT_MS,
                () -> {
                    beforeDownA[0]++;
                    ui.settleHintedKey();
                });
        ui.attachHintedKey(
                keyB,
                () -> commits.add("b"),
                null,
                null,
                48,
                LONG_PRESS_TIMEOUT_MS,
                ui::settleHintedKey);

        // Press A, then press B before lifting A.
        assertTrue(keyA.touch(MotionEvent.ACTION_DOWN, 50f, 50f));
        assertEquals(1, beforeDownA[0]);
        assertEquals(0, keyA.performClickCalls);

        assertTrue(keyB.touch(MotionEvent.ACTION_DOWN, 50f, 50f));
        assertEquals(List.of("a"), commits);
        assertEquals(1, beforeDownA[0]);
        assertEquals(1, previewHideA[0]);
        assertEquals(1, keyA.performClickCalls);
        assertEquals(List.of(AccessibilityEvent.TYPE_VIEW_CLICKED), keyA.accessibilityEvents);
        assertEquals(List.of(HapticFeedbackConstants.KEYBOARD_TAP), keyA.haptics);
        assertEquals(List.of(SoundEffectConstants.CLICK), keyA.sounds);
        assertTrue(keyA.soundEffectsEnabled);
        assertNull(keyA.scheduledCallback);

        // Lifting A afterwards must not re-fire performClick, tap, sound, haptic, or accessibility event.
        assertTrue(keyA.touch(MotionEvent.ACTION_UP, 50f, 50f));
        assertFalse(keyA.pressed);
        assertEquals(1, keyA.performClickCalls);
        assertEquals(1, keyA.accessibilityEvents.size());
        assertEquals(List.of("a"), commits);

        // Lifting B commits B once.
        assertTrue(keyB.touch(MotionEvent.ACTION_UP, 50f, 50f));
        assertEquals(List.of("a", "b"), commits);
        assertEquals(1, keyB.performClickCalls);
        assertEquals(List.of(AccessibilityEvent.TYPE_VIEW_CLICKED), keyB.accessibilityEvents);
        assertEquals(List.of(HapticFeedbackConstants.KEYBOARD_TAP), keyB.haptics);
        assertEquals(List.of(SoundEffectConstants.CLICK), keyB.sounds);
    }

    @Test public void driftCancelLongPressCancelAndDetachNeverSendTapClick() {
        Ui ui = new Ui(null);
        FakeHintedKeyView key = new FakeHintedKeyView();
        int[] tapCount = {0};

        ui.attachHintedKey(key, () -> tapCount[0]++, null, null, 48, LONG_PRESS_TIMEOUT_MS, null);

        // 1. Drift beyond slop cancels tap and hold; moving back inside does not re-arm.
        assertTrue(key.touch(MotionEvent.ACTION_DOWN, 50f, 50f));
        assertTrue(key.touch(MotionEvent.ACTION_MOVE, -49f, 50f));
        assertFalse(key.pressed);
        assertNull(key.scheduledCallback);
        assertTrue(key.touch(MotionEvent.ACTION_MOVE, 50f, 50f));
        assertTrue(key.touch(MotionEvent.ACTION_UP, 50f, 50f));
        assertEquals(0, tapCount[0]);
        assertEquals(0, key.performClickCalls);
        assertTrue(key.accessibilityEvents.isEmpty());

        // 2. Long-press fires performLongClick and LONG_PRESS haptic, never tap performClick.
        assertTrue(key.touch(MotionEvent.ACTION_DOWN, 50f, 50f));
        key.fireScheduledHold();
        assertFalse(key.pressed);
        assertEquals(1, key.performLongClickCalls);
        assertEquals(HapticFeedbackConstants.LONG_PRESS, (int) key.haptics.get(key.haptics.size() - 1));
        assertTrue(key.touch(MotionEvent.ACTION_UP, 50f, 50f));
        assertEquals(0, tapCount[0]);
        assertEquals(0, key.performClickCalls);
        assertTrue(key.accessibilityEvents.isEmpty());

        // 3. ACTION_CANCEL never fires tap performClick.
        assertTrue(key.touch(MotionEvent.ACTION_DOWN, 50f, 50f));
        assertTrue(key.touch(MotionEvent.ACTION_CANCEL, 50f, 50f));
        assertFalse(key.pressed);
        assertNull(key.scheduledCallback);
        assertEquals(0, tapCount[0]);
        assertEquals(0, key.performClickCalls);
        assertTrue(key.accessibilityEvents.isEmpty());

        // 4. Detach resets active touch and never fires tap performClick.
        assertTrue(key.touch(MotionEvent.ACTION_DOWN, 50f, 50f));
        key.detachListener.run();
        assertFalse(key.pressed);
        assertNull(key.scheduledCallback);
        assertEquals(0, tapCount[0]);
        assertEquals(0, key.performClickCalls);
        assertTrue(key.accessibilityEvents.isEmpty());
    }

    @Test public void talkBackPerformClickWorksWhenIdleAndPreservesSoundPreference() {
        Ui ui = new Ui(null);
        FakeHintedKeyView key = new FakeHintedKeyView();
        List<String> events = new ArrayList<>();

        ui.attachHintedKey(
                key,
                () -> events.add("tap"),
                null,
                null,
                48,
                LONG_PRESS_TIMEOUT_MS,
                () -> events.add("beforeDown"));

        // Explicit TalkBack performClick() while idle runs beforeDown, haptic, sound, tap, and accessibility.
        assertTrue(key.performClick());
        assertEquals(List.of("beforeDown", "tap"), events);
        assertEquals(List.of(HapticFeedbackConstants.KEYBOARD_TAP), key.haptics);
        assertEquals(List.of(SoundEffectConstants.CLICK), key.sounds);
        assertEquals(List.of(AccessibilityEvent.TYPE_VIEW_CLICKED), key.accessibilityEvents);

        // External performClick() while touch is active is ignored by the click listener.
        events.clear();
        key.haptics.clear();
        key.sounds.clear();
        key.accessibilityEvents.clear();
        assertTrue(key.touch(MotionEvent.ACTION_DOWN, 50f, 50f));
        key.performClick();
        assertEquals(List.of("beforeDown"), events);
        assertEquals(List.of(HapticFeedbackConstants.KEYBOARD_TAP), key.haptics);
        assertTrue(key.touch(MotionEvent.ACTION_CANCEL, 50f, 50f));

        // If soundEffectsEnabled was already false, touch commit keeps it false.
        key.soundEffectsEnabled = false;
        key.sounds.clear();
        assertTrue(key.touch(MotionEvent.ACTION_DOWN, 50f, 50f));
        assertTrue(key.touch(MotionEvent.ACTION_UP, 50f, 50f));
        assertFalse(key.soundEffectsEnabled);
        assertTrue(key.sounds.isEmpty());
    }

    @Test public void disabledViewAndDetachedHoldAreSafelyIgnored() {
        Ui ui = new Ui(null);
        FakeHintedKeyView key = new FakeHintedKeyView();
        int[] tapCount = {0};
        ui.attachHintedKey(key, () -> tapCount[0]++, null, null, 48, LONG_PRESS_TIMEOUT_MS, null);

        key.enabled = false;
        assertFalse(key.touch(MotionEvent.ACTION_DOWN, 50f, 50f));
        assertFalse(key.pressed);
        assertTrue(key.haptics.isEmpty());
        assertTrue(key.sounds.isEmpty());
        assertEquals(0, tapCount[0]);

        key.enabled = true;
        assertTrue(key.touch(MotionEvent.ACTION_DOWN, 50f, 50f));
        key.shown = false;
        key.fireScheduledHold();
        assertFalse(key.pressed);
        assertEquals(0, key.performLongClickCalls);
        assertEquals(0, key.performClickCalls);
    }
}
