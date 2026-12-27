package dev.tanner.jizhu;

import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

final class CandidateStrip {
    private final Ui ui;
    private final boolean landscape;
    private final Runnable beforeAction;
    private final LinearLayout candidates;
    private final List<Button> candidatePool = new ArrayList<>();
    private int activeCandidates;
    private final HorizontalScrollView strip;
    private final LinearLayout candidateBar;
    private final Button previous;
    private final Button next;
    private final Button cancel;
    private final Button apostropheKey;
    private final LinearLayout preeditBar;
    private final HorizontalScrollView preeditScroll;
    private final TextView preedit;
    private final TextView preeditHint;
    private final Runnable scrollPreedit = this::scrollPreeditToCaret;

    CandidateStrip(Ui ui, LinearLayout root, boolean landscape, IntConsumer step, Runnable reset,
                   Runnable beforeAction, Runnable beforeApostrophe) {
        this.ui = ui;
        this.landscape = landscape;
        this.beforeAction = beforeAction;
        int preeditHeightDp = ImeLayout.preeditBarHeightDp(landscape);
        int candidateHeightDp = ImeLayout.candidateBarHeightDp(landscape);
        preeditBar = ui.row();
        preeditBar.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        preeditScroll = new HorizontalScrollView(ui.context);
        preeditScroll.setHorizontalScrollBarEnabled(false);
        preeditScroll.setFillViewport(true);
        preedit = ui.imeLabel("", 14, preeditHeightDp);
        preedit.setTextColor(ui.palette.muted);
        preedit.setSingleLine();
        preeditScroll.addView(preedit, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT));
        View.OnLayoutChangeListener relayout = (v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol)) scrollPreeditToCaret();
        };
        preedit.addOnLayoutChangeListener(relayout);
        preeditScroll.addOnLayoutChangeListener(relayout);
        preeditBar.addView(preeditScroll, new LinearLayout.LayoutParams(0, -1, 1));
        preeditHint = ui.imeLabel("", 12, preeditHeightDp);
        preeditHint.setTextColor(ui.palette.muted);
        preeditHint.setSingleLine();
        preeditHint.setEllipsize(TextUtils.TruncateAt.END);
        preeditHint.setMaxWidth(ui.dp(150));
        preeditHint.setPadding(ui.dp(8), 0, 0, 0);
        preeditHint.setVisibility(View.GONE);
        preeditBar.addView(preeditHint, -2, -1);
        root.addView(preeditBar, -1, ui.dp(preeditHeightDp));
        candidateBar = ui.row();
        apostropheKey = ui.imeAutoSizeButton("分词 ’", 0, 13, candidateHeightDp, v -> {
            if (beforeApostrophe != null) beforeApostrophe.run();
            step.accept('\'');
        });
        apostropheKey.setContentDescription("插入分词符");
        candidateBar.addView(apostropheKey, ui.dp(ImeLayout.APOSTROPHE_KEY_WIDTH_DP), -1);
        strip = new HorizontalScrollView(ui.context);
        strip.setHorizontalScrollBarEnabled(false);
        candidates = ui.row();
        strip.addView(candidates, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT));
        candidateBar.addView(strip, new LinearLayout.LayoutParams(0, -1, 1));
        previous = ui.imeAutoSizeButton("‹", 0, 24, candidateHeightDp, v -> {
            if (beforeAction != null) beforeAction.run();
            step.accept(Rime.PREVIOUS);
        });
        next = ui.imeAutoSizeButton("›", 0, 24, candidateHeightDp, v -> {
            if (beforeAction != null) beforeAction.run();
            step.accept(Rime.NEXT);
        });
        cancel = ui.imeAutoSizeButton("×", 0, 19, candidateHeightDp, v -> {
            if (beforeAction != null) beforeAction.run();
            reset.run();
        });
        previous.setContentDescription("上一页");
        next.setContentDescription("下一页");
        cancel.setContentDescription("取消组词");
        for (Button button : new Button[]{previous, next, cancel}) {
            candidateBar.addView(button, ui.dp(ImeLayout.CANDIDATE_ACTION_WIDTH_DP), -1);
        }
        root.addView(candidateBar, -1, ui.dp(candidateHeightDp));
    }

    void begin(Rime.State state, boolean visible, boolean chinese, boolean retry) {
        activeCandidates = 0;
        strip.scrollTo(0, 0);
        apostropheKey.setVisibility(chinese && state.active() && !retry ? View.VISIBLE : View.GONE);
        preeditBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        candidateBar.setVisibility(preeditBar.getVisibility());
        cancel.setVisibility(state.active() || retry ? View.VISIBLE : View.GONE);
        previous.setVisibility(!retry && (state.previous() || state.next()) ? View.VISIBLE : View.GONE);
        next.setVisibility(previous.getVisibility());
        previous.setEnabled(state.previous());
        next.setEnabled(state.next());
        previous.setAlpha(state.previous() ? 1f : 0.3f);
        next.setAlpha(state.next() ? 1f : 0.3f);
    }

    void finish() {
        for (int i = activeCandidates; i < candidatePool.size(); i++) {
            Button unused = candidatePool.get(i);
            if (unused.getVisibility() != View.GONE) {
                unused.setVisibility(View.GONE);
                unused.setOnClickListener(null);
                unused.setContentDescription(null);
            }
        }
    }

    void candidate(String text, int index, int color, boolean hardwareKeyboardActive, View.OnClickListener action) {
        CandidateLabel.Label label = CandidateLabel.candidate(text, index, hardwareKeyboardActive);
        choice(formatLabel(label, ui.palette.secondaryTextColorFor(color)), color, label.contentDescription(), action);
    }

    void rawInput(String text, int color, boolean hardwareKeyboardActive, View.OnClickListener action) {
        CandidateLabel.Label label = CandidateLabel.rawInput(text, hardwareKeyboardActive);
        choice(formatLabel(label, ui.palette.secondaryTextColorFor(color)), color, label.contentDescription(), action);
    }

    void choice(String text, int color, View.OnClickListener action) {
        choice(text, color, null, action);
    }

    private void choice(CharSequence text, int color, String contentDescription, View.OnClickListener action) {
        View.OnClickListener wrapped = action == null ? null : v -> {
            if (beforeAction != null) beforeAction.run();
            action.onClick(v);
        };
        Button button;
        if (activeCandidates < candidatePool.size()) {
            button = candidatePool.get(activeCandidates);
            button.setText(text);
            ui.setButtonColor(button, color);
            button.setContentDescription(contentDescription);
            button.setOnClickListener(wrapped);
            button.setEnabled(true);
            if (button.getVisibility() != View.VISIBLE) button.setVisibility(View.VISIBLE);
            button.setPressed(false);
            button.jumpDrawablesToCurrentState();
        } else {
            int candidateHeightDp = ImeLayout.candidateBarHeightDp(landscape);
            button = ui.imeButton(text, color, 18, candidateHeightDp, wrapped);
            button.setContentDescription(contentDescription);
            button.setPadding(ui.dp(13), 0, ui.dp(13), 0);
            var params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(candidateHeightDp));
            params.setMargins(ui.dp(2), 0, ui.dp(2), 0);
            candidates.addView(button, params);
            candidatePool.add(button);
        }
        activeCandidates++;
    }

    private static CharSequence formatLabel(CandidateLabel.Label label, int hintColor) {
        if (!label.hasHint()) return label.text();
        SpannableString styled = new SpannableString(label.text());
        styled.setSpan(new RelativeSizeSpan(CandidateLabel.HINT_RELATIVE_SIZE),
                label.hintStart(), label.hintEnd(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        styled.setSpan(new ForegroundColorSpan(hintColor),
                label.hintStart(), label.hintEnd(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return styled;
    }

    void setPreeditText(String text, String hint) {
        preedit.setText(text);
        if (hint == null || hint.isEmpty()) {
            preeditHint.setText("");
            preeditHint.setVisibility(View.GONE);
        } else {
            preeditHint.setText(hint);
            preeditHint.setVisibility(View.VISIBLE);
        }
        preeditScroll.removeCallbacks(scrollPreedit);
        preeditScroll.post(scrollPreedit);
    }

    private void scrollPreeditToCaret() {
        if (preedit == null || preeditScroll == null) return;
        int viewport = preeditScroll.getWidth();
        int content = preedit.getWidth();
        if (viewport <= 0 || content <= viewport) {
            preeditScroll.scrollTo(0, 0);
            return;
        }
        CharSequence raw = preedit.getText();
        String text = raw == null ? "" : raw.toString();
        int caretIndex = text.indexOf('│');
        int offset = caretIndex >= 0 ? caretIndex : text.length();
        float caretX;
        var layout = preedit.getLayout();
        if (layout != null && offset <= layout.getText().length()) {
            caretX = layout.getPrimaryHorizontal(offset) + preedit.getPaddingLeft();
        } else {
            caretX = preedit.getPaint().measureText(text, 0, Math.min(offset, text.length())) + preedit.getPaddingLeft();
        }
        int target = ImeLayout.caretScrollX(preeditScroll.getScrollX(), viewport, content, caretX, ui.dp(24));
        preeditScroll.scrollTo(target, 0);
    }

}
