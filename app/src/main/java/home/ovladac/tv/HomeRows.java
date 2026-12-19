package home.ovladac.tv;

import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Domovská stránka: řady dlaždic. Pohyb řídí sama, ne systémové hledání fokusu: vlevo / vpravo = sousední dlaždice,
 * nahoru / dolů = sousední řada na místě, kde v ní člověk byl naposledy.
 */
final class HomeRows extends ScrollView {
    private static final int SIZE = 126;

    private static final class Row {
        String title;
        List<AmLib.Item> items;
        TextView head;
        HorizontalScrollView scroll;
        LinearLayout line;
        int pos;
    }

    private final LibBase a;
    private final LinearLayout col;
    private final Consumer<AmLib.Item> open, hold;
    private List<Row> rows = new ArrayList<>();
    private int cur;

    HomeRows(LibBase a, Consumer<AmLib.Item> open, Consumer<AmLib.Item> hold) {
        super(a);
        this.a = a;
        this.open = open;
        this.hold = hold;
        setVerticalScrollBarEnabled(false);
        setClipToPadding(false);
        setPadding(0, 0, 0, a.px(60));
        setFocusable(false);
        setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        addView(col);
    }

    boolean isEmpty() { return rows.isEmpty(); }

    /** Položky nesou název své řady v poli album. Místo v řadách zůstává i po obnovení. */
    void show(List<AmLib.Item> all) {
        Map<String, List<AmLib.Item>> m = new LinkedHashMap<>();
        for (AmLib.Item i : all) m.computeIfAbsent(i.album, k -> new ArrayList<>()).add(i);
        boolean had = hasFocus();
        List<Row> old = rows;
        int oldCur = cur;
        rows = new ArrayList<>();
        col.removeAllViews();
        for (Map.Entry<String, List<AmLib.Item>> e : m.entrySet()) {
            Row r = new Row();
            r.title = e.getKey();
            r.items = e.getValue();
            for (Row o : old) if (o.title.equals(r.title)) r.pos = Math.min(o.pos, r.items.size() - 1);
            rows.add(r);
        }
        cur = Math.max(0, Math.min(oldCur, rows.size() - 1));
        gen++;
        more(gen, 0, Math.max(2, cur + 2));
        for (int i = cur; i < Math.min(rows.size(), cur + 3); i++) art(rows.get(i));
        if (had) post(this::focus);
    }

    private int gen;
    /** Viditelné řady hned, další po jedné mezi snímky, ať se aplikace otevře rychle. */
    private void more(int g, int from, int now) {
        if (g != gen) return;
        int i = from;
        for (; i < rows.size() && i <= now; i++) build(rows.get(i));
        final int next = i;
        if (i < rows.size()) postDelayed(() -> more(g, next, next), 60);
    }

    private void build(Row r) {
        r.head = a.text(17, 0xF2FFFFFF, true);
        r.head.setText(r.title);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-2, -2);
        hl.leftMargin = a.px(40);
        hl.topMargin = a.px(10);
        hl.bottomMargin = a.px(4);
        col.addView(r.head, hl);
        r.scroll = new HorizontalScrollView(a);
        r.scroll.setHorizontalScrollBarEnabled(false);
        r.scroll.setClipToPadding(false);
        r.scroll.setPadding(a.px(34), 0, a.px(34), 0);
        r.scroll.setFocusable(false);
        r.line = new LinearLayout(a);
        r.scroll.addView(r.line);
        for (int i = 0; i < r.items.size(); i++) {
            AmLib.Item it = r.items.get(i);
            LibBase.Cell c = a.tile(a.px(SIZE), it.kind.startsWith("artist"));
            c.title.setText(it.title);
            c.sub.setText(LibraryActivity.subtitle(it));
            c.setFocusable(true);
            c.setClickable(true);
            c.setLongClickable(true);
            final int n = i;
            c.setOnFocusChangeListener((v, f) -> {
                c.setSelected(f);
                if (f) focused(r, n);
            });
            c.setOnClickListener(v -> open.accept(it));
            c.setOnLongClickListener(v -> { hold.accept(it); return true; });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = a.px(6);
            r.line.addView(c, lp);
        }
        col.addView(r.scroll, new LinearLayout.LayoutParams(-1, -2));
    }

    private void focused(Row r, int n) {
        r.pos = n;
        cur = rows.indexOf(r);
        for (int i = Math.max(0, cur - 1); i < Math.min(rows.size(), cur + 3); i++) art(rows.get(i));
        smoothScrollTo(0, cur == 0 ? 0 : r.head.getTop() - a.px(10));
        View c = r.line.getChildAt(n);
        int step = c.getWidth() + a.px(6);
        r.scroll.smoothScrollTo(Math.max(0, c.getLeft() - 2 * step), 0);         // před vybranou dlaždicí zůstávají dvě vidět
    }

    /** Obaly jen pro to, co je vidět nebo hned vedle. */
    private void art(Row r) {
        if (r.line == null) return;
        for (int i = Math.max(0, r.pos - 4); i < Math.min(r.items.size(), r.pos + 9); i++)
            a.bindArt(((LibBase.Cell) r.line.getChildAt(i)).art, r.items.get(i).art(300));
    }

    boolean focus() {
        if (rows.isEmpty() || rows.get(cur).line == null) return false;
        Row r = rows.get(cur);
        return r.line.getChildAt(r.pos).requestFocus();
    }

    boolean first() { return cur == 0; }
    boolean last() { return cur == rows.size() - 1; }

    void top() { cur = 0; if (!rows.isEmpty()) rows.get(0).pos = 0; scrollTo(0, 0); }

    @Override public boolean requestFocus(int dir, android.graphics.Rect prev) { return focus(); }

    // posun řídí focused(), systémové dorovnávání by s ním bojovalo
    @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect r) { return 0; }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (!rows.isEmpty() && hasFocus()) {
            int dx = 0, dy = 0;
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_LEFT: dx = -1; break;
                case KeyEvent.KEYCODE_DPAD_RIGHT: dx = 1; break;
                case KeyEvent.KEYCODE_DPAD_UP: dy = -1; break;
                case KeyEvent.KEYCODE_DPAD_DOWN: dy = 1; break;
            }
            if (dy < 0 && cur == 0) return super.dispatchKeyEvent(e);                  // z první řady na záložky
            if (dx != 0 || dy != 0) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    Row r = rows.get(cur);
                    if (dx != 0) {
                        int n = r.pos + dx;
                        if (n >= 0 && n < r.items.size()) r.line.getChildAt(n).requestFocus();
                    } else if (cur + dy < rows.size() && rows.get(cur + dy).line != null) {
                        Row t = rows.get(cur + dy);
                        t.line.getChildAt(t.pos).requestFocus();
                    }
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }
}
