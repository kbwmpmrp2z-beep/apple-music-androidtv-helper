package home.ovladac.tv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

/** Kulaté tlačítko s ikonou a volitelně s popiskem pod ním; s fokusem bílé a větší. */
final class IconBtn extends View {
    final int circle, labelH, w;
    String label;
    Runnable onFocus;
    private Drawable icon;
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    /** labelPx = velikost písma popisku (0 = bez popisku), width = šířka buňky s popiskem. */
    IconBtn(Context c, Drawable icon, String label, int circle, int labelPx, int width) {
        super(c);
        this.icon = icon;
        this.label = label;
        this.circle = circle;
        this.labelH = labelPx > 0 ? Math.round(labelPx * 1.7f) : 0;
        this.w = labelPx > 0 ? Math.max(circle, width) : circle;
        tp.setTextSize(labelPx > 0 ? labelPx : 1);
        tp.setTextAlign(Paint.Align.CENTER);
        setFocusable(true);
        setClickable(true);
        setPivotY(circle / 2f);
    }

    IconBtn(Context c, Drawable icon, String label, int circle) { this(c, icon, label, circle, 0, 0); }

    int heightPx() { return circle + labelH; }

    void setIcon(Drawable d) { icon = d; invalidate(); }

    void setLabel(String l) { label = l; invalidate(); }

    @Override protected void onDraw(Canvas c) {
        boolean f = isFocused();
        float cx = getWidth() / 2f, r = circle / 2f;
        bg.setColor(f ? Color.WHITE : 0x26FFFFFF);
        c.drawCircle(cx, r, r, bg);
        if (icon != null) {
            int pad = Math.round(circle * 0.26f);
            int left = Math.round(cx - r) + pad;
            icon.setBounds(left, pad, left + circle - 2 * pad, circle - pad);
            int col = f ? 0xFF111111 : Color.WHITE;
            if (icon instanceof Icons) ((Icons) icon).setColor(col);
            else icon.setTint(col);
            icon.draw(c);
        }
        if (labelH > 0 && label != null) {
            tp.setColor(f ? Color.WHITE : 0xB3FFFFFF);
            tp.setTypeface(f ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            CharSequence t = TextUtils.ellipsize(label, tp, getWidth(), TextUtils.TruncateAt.END);
            c.drawText(t, 0, t.length(), cx, circle + labelH * 0.78f, tp);
        }
    }

    @Override protected void onFocusChanged(boolean f, int dir, Rect prev) {
        super.onFocusChanged(f, dir, prev);
        setPivotX(getWidth() / 2f);
        animate().scaleX(f ? 1.12f : 1f).scaleY(f ? 1.12f : 1f).setDuration(120).start();
        invalidate();
        if (f && onFocus != null) onFocus.run();
    }
}
