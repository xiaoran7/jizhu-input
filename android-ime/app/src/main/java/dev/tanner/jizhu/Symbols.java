package dev.tanner.jizhu;

import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import java.util.function.Consumer;

final class Symbols {
    enum Category {
        COMMON("常用", "， 。 ？ ！ 、 ： ； …… ～ @ # % & + - = （） 《》 【】 “ ” ‘ ’ · ￥ / \\ …"),
        CHINESE("中文", "， 。 ？ ！ ： ； …… ～ 、 —— “ ” ‘ ’ （） 《》 〈〉 【】 「」 『』 " +
                "（ ） 《 》 【 】 · ￥ 「 」 『 』 〔 〕 〈 〉 〖 〗 ﹏ …"),
        ENGLISH("英文", ", . ? ! : ; ... ~ _ - \"\" ' / @ * + () <> {} [] " +
                "# $ % & ^ = | \\ < > [ ] { } ( ) \" \u0060 … ·"),
        WEB("网址", "www. .com .cn .net https:// http:// / : . - _ ? = & # % .org .io .edu .gov"),
        MATH("数学", "+ − × ÷ = ≠ ≈ ± < > ≤ ≥ % ‰ √ ∞ π ° ² ³ ∑ ∏ ∫ ∆ ∈ ∩ ∪ ∅"),
        MAIL("邮箱", "@ . _ - + .com .cn .net gmail.com qq.com 163.com 126.com outlook.com icloud.com .org .edu"),
        SPECIAL("特殊", "★ ☆ ◆ ◇ ♥ ♡ ● ○ ■ □ ▲ △ → ← ↑ ↓ © ® ™ ✓ ￥ € £ $ ¥ ¢ | ~"),
        EMOJI("表情", "😀 😄 😂 😊 😍 😘 😅 🤔 🙂 🙃 🥹 😭 😎 😴 🤝 👍 👏 🙏 ❤️ 🎉");

        final String title;
        final String[] keys;

        Category(String title, String keys) {
            this.title = title;
            this.keys = keys.split(" ");
        }
    }

    private static final int PAGE_SIZE = 20;
    private static final int ACTION = 0xffd5dae5;
    private static final int BLUE = 0xff286bff;
    private final Ui ui;
    final LinearLayout root;
    private final Button[] tabs = new Button[Category.values().length];
    private final Button[] keys = new Button[PAGE_SIZE];
    private final Button lock, previous, next;
    private final HorizontalScrollView scroll;
    private Category category;
    private boolean locked;
    private int page;

    Symbols(Ui ui, Consumer<String> insert, Runnable close) {
        this.ui = ui;
        root = ui.column();
        scroll = new HorizontalScrollView(ui.context);
        scroll.setHorizontalScrollBarEnabled(false);
        var headings = ui.row();
        scroll.addView(headings);
        for (Category item : Category.values()) {
            Button tab = ui.button(item.title, 0, 16, v -> show(item));
            tabs[item.ordinal()] = tab;
            headings.addView(tab, ui.dp(57), -1);
        }
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        var body = ui.row();
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 5));
        var grid = ui.column();
        body.addView(grid, new LinearLayout.LayoutParams(0, -1, 6));
        for (int row = 0; row < 5; row++) {
            var line = ui.row();
            grid.addView(line, new LinearLayout.LayoutParams(-1, 0, 1));
            for (int col = 0; col < 4; col++) {
                var key = ui.button("", 0xfaffffff, 21, v -> {
                    insert.accept(((Button) v).getText().toString());
                    if (!locked) close.run();
                });
                key.setAutoSizeTextTypeUniformWithConfiguration(10, 21, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
                key.setElevation(ui.dp(1));
                keys[row * 4 + col] = key;
                line.addView(key, cell(0, -1));
            }
        }
        var actions = ui.column();
        body.addView(actions, new LinearLayout.LayoutParams(0, -1, 1));
        lock = ui.button("", ACTION, 18, v -> {
            locked = !locked;
            render();
        });
        previous = ui.button("︿", ACTION, 19, v -> { page--; render(); });
        next = ui.button("﹀", ACTION, 19, v -> { page++; render(); });
        previous.setContentDescription("上一页符号");
        next.setContentDescription("下一页符号");
        var back = ui.button("返回", BLUE, 16, v -> close.run());
        back.setTextColor(0xffffffff);
        for (Button key : new Button[]{lock, previous, next, back}) actions.addView(key, cell(-1, 0));
    }

    private LinearLayout.LayoutParams cell(int width, int height) {
        var params = new LinearLayout.LayoutParams(width, height, 1);
        int gap = ui.dp(2);
        params.setMargins(gap, gap, gap, gap);
        return params;
    }

    void open(Category first) {
        locked = false;
        show(first);
    }

    private void show(Category item) {
        category = item;
        page = 0;
        for (Button tab : tabs) ui.setButtonColor(tab, tab == tabs[item.ordinal()] ? 0xffffffff : 0);
        scroll.post(() -> {
            var tab = tabs[item.ordinal()];
            scroll.scrollTo(tab.getLeft() - (scroll.getWidth() - tab.getWidth()) / 2, 0);
        });
        render();
    }

    private void render() {
        ui.keyIcon(lock, locked ? R.drawable.ic_locked : R.drawable.ic_unlocked, 0);
        lock.setContentDescription(locked ? "解除符号锁定" : "锁定符号面板");
        ui.setButtonColor(lock, locked ? BLUE : ACTION);
        for (int i = 0; i < PAGE_SIZE; i++) {
            int index = page * PAGE_SIZE + i;
            keys[i].setVisibility(index < category.keys.length ? View.VISIBLE : View.INVISIBLE);
            if (index < category.keys.length) keys[i].setText(category.keys[index]);
        }
        previous.setEnabled(page > 0);
        next.setEnabled((page + 1) * PAGE_SIZE < category.keys.length);
        previous.setAlpha(previous.isEnabled() ? 1f : 0.45f);
        next.setAlpha(next.isEnabled() ? 1f : 0.45f);
    }
}
