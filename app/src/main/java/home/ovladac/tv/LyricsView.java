package home.ovladac.tv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.KeyEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/**
 * Text písně v čase: zpívaný řádek se drží v horní třetině a vybarvuje se po slovech.
 * S fokusem ↑ ↓ vybírá řádek, OK na něj v písni skočí; po chvíli klidu se výběr vrátí k hudbě.
 */
final class LyricsView extends View {
    private static final class Line {
        long b = -1, e = -1;
        boolean bg;                              // doprovodný zpěv
        String text = "";
        long[] wb, we;
        int[] ws;                                // začátky slov v textu
        StaticLayout lay;
        float top;
    }

    private final float unit;
    private final LongSupplier clock;            // pozice skladby v ms
    private final LongConsumer seek;
    private final List<Line> lines = new ArrayList<>();
    private final TextPaint big, small;
    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG), fade = new Paint();
    private boolean timed;
    private int sel = -1;
    private long selAt, frame;
    private float y, total;

    LyricsView(Context c, float unit, LongSupplier clock, LongConsumer seek) {
        super(c);
        this.unit = unit;
        this.clock = clock;
        this.seek = seek;
        big = paint(27);
        small = paint(19);
        box.setColor(0x26FFFFFF);
        fade.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        setFocusable(true);
        setLayerType(LAYER_TYPE_HARDWARE, null);   // plynulé zmizení textu nahoře a dole
    }

    private TextPaint paint(float size) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(size * unit);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        p.setColor(0xFFFFFFFF);
        return p;
    }

    boolean isTimed() { return timed; }

    /** {timed, lines:[{b,e,bg,w:[[b,e,text]…]}]}; null = bez textu. */
    void set(JSONObject o) {
        lines.clear();
        sel = -1;
        y = 0;
        timed = o != null && o.optBoolean("timed");
        JSONArray a = o == null ? null : o.optJSONArray("lines");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject l = a.optJSONObject(i);
            JSONArray w = l.optJSONArray("w");
            Line n = new Line();
            n.b = l.optLong("b", -1);
            n.e = l.optLong("e", -1);
            n.bg = l.optBoolean("bg");
            int k = w == null ? 0 : w.length();
            n.wb = new long[k];
            n.we = new long[k];
            n.ws = new int[k + 1];
            StringBuilder s = new StringBuilder();
            for (int j = 0; j < k; j++) {
                JSONArray x = w.optJSONArray(j);
                n.wb[j] = x.optLong(0);
                n.we[j] = x.optLong(1);
                n.ws[j] = s.length();
                s.append(x.optString(2));
            }
            n.ws[k] = s.length();
            n.text = s.toString();
            if (!n.text.trim().isEmpty()) lines.add(n);
        }
        layout();
        invalidate();
    }

    boolean isEmpty() { return lines.isEmpty(); }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        layout();
        fade.setShader(new LinearGradient(0, 0, 0, h, new int[]{0x00000000, 0xFF000000, 0xFF000000, 0x00000000},
                new float[]{0, 0.12f, 0.8f, 1}, Shader.TileMode.CLAMP));
    }

    private void layout() {
        int w = getWidth() - Math.round(24 * unit);
        if (w <= 0) return;
        float t = 0;
        for (Line l : lines) {
            TextPaint p = l.bg ? small : big;
            l.lay = StaticLayout.Builder.obtain(l.text, 0, l.text.length(), p, w).setLineSpacing(0, 1.08f).setIncludePad(false).build();
            l.top = t;
            t += l.lay.getHeight() + (l.bg ? 12 : 18) * unit;
        }
        total = t;
    }

    private int activeLine(long t) {
        int a = -1;
        for (int i = 0; i < lines.size(); i++) if (!lines.get(i).bg && lines.get(i).b >= 0 && lines.get(i).b <= t + 120) a = i;
        return a;
    }

    @Override protected void onDraw(Canvas c) {
        if (lines.isEmpty() || lines.get(0).lay == null) return;
        long now = SystemClock.uptimeMillis(), t = clock.getAsLong();
        if (sel >= 0 && timed && now - selAt > 5000) sel = -1;
        int act = timed ? activeLine(t) : -1;
        int at = sel >= 0 ? sel : Math.max(0, act);
        float want = timed || sel >= 0 ? lines.get(at).top - getHeight() * 0.3f : -getHeight() * 0.1f;
        want = Math.max(-getHeight() * 0.3f, want);
        float dt = frame == 0 ? 1 : Math.min(1, (now - frame) / 1000f * 7);
        frame = now;
        y += (want - y) * dt;
        boolean moving = Math.abs(want - y) > 0.5f;
        float x = 12 * unit;
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            float ty = l.top - y;
            if (ty + l.lay.getHeight() < 0 || ty > getHeight()) continue;
            c.save();
            c.translate(x, ty);
            if (isFocused() && i == sel)
                c.drawRoundRect(-10 * unit, -7 * unit, getWidth() - 14 * unit, l.lay.getHeight() + 7 * unit, 8 * unit, 8 * unit, box);
            boolean on = timed && l.b >= 0 && l.b <= t + 120 && (i == act || t < l.e);
            TextPaint p = l.lay.getPaint();
            p.setAlpha(!timed ? 0xE0 : on ? 0x66 : i == sel ? 0xCC : 0x52);
            l.lay.draw(c);
            if (on) sung(c, l, t, p);
            c.restore();
        }
        if (getHeight() > 0) c.drawRect(0, 0, getWidth(), getHeight(), fade);
        if (timed || moving || sel >= 0) postInvalidateDelayed(moving ? 16 : 33);
    }

    /** Zazpívaná část řádku bíle: celé řádky sazby, v posledním po slovo (i uvnitř slova plynule). */
    private void sung(Canvas c, Line l, long t, TextPaint p) {
        p.setAlpha(0xFF);
        int k = l.wb.length;
        if (k <= 1) { l.lay.draw(c); return; }
        int j = -1;
        for (int i = 0; i < k; i++) if (l.wb[i] <= t) j = i;
        if (j < 0) return;
        float in = l.we[j] <= l.wb[j] ? 1 : Math.min(1, (t - l.wb[j]) / (float) (l.we[j] - l.wb[j]));
        int s = l.ws[j], e = l.ws[j + 1];
        Layout y = l.lay;
        int row = y.getLineForOffset(s);
        int rowEnd = y.getLineEnd(row);
        float x0 = y.getPrimaryHorizontal(s), x1 = e >= rowEnd ? y.getLineRight(row) : y.getPrimaryHorizontal(e);
        if (row > 0) {
            c.save();
            c.clipRect(0, 0, getWidth(), y.getLineTop(row));
            y.draw(c);
            c.restore();
        }
        c.save();
        c.clipRect(0, y.getLineTop(row), x0 + (x1 - x0) * in, y.getLineBottom(row));
        y.draw(c);
        c.restore();
    }

    @Override protected void onFocusChanged(boolean f, int dir, Rect prev) {
        super.onFocusChanged(f, dir, prev);
        sel = f && !lines.isEmpty() ? Math.max(0, activeLine(clock.getAsLong())) : -1;
        selAt = SystemClock.uptimeMillis();
        invalidate();
    }

    private void step(int d) {
        if (lines.isEmpty()) return;
        int n = sel >= 0 ? sel : Math.max(0, activeLine(clock.getAsLong()));
        do n += d; while (n >= 0 && n < lines.size() && lines.get(n).bg);
        if (n >= 0 && n < lines.size()) sel = n;
        selAt = SystemClock.uptimeMillis();
        frame = 0 == frame ? 0 : SystemClock.uptimeMillis() - 16;
        invalidate();
    }

    @Override public boolean onKeyDown(int k, KeyEvent e) {
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_UP: step(-1); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: step(1); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                if (e.getRepeatCount() == 0 && timed && sel >= 0 && lines.get(sel).b >= 0) seek.accept(lines.get(sel).b);
                sel = -1;
                invalidate();
                return true;
        }
        return super.onKeyDown(k, e);
    }
}
