package home.ovladac.tv;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Jednoduché ikony kreslené cestou v mřížce 24 × 24 (bez knihoven a bez emoji). */
final class Icons extends Drawable {
    static final int PREV = 1, NEXT = 2, PLAY = 3, PAUSE = 4, MIC = 5, KEYBOARD = 6, NOTE = 7, BACK10 = 8, FWD10 = 9, LIBRARY = 10, LIST = 11, TEXT = 12, QUALITY = 13, ATMOS = 14, ATMOS_OFF = 15;

    private final int kind;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);

    Icons(int kind) {
        this.kind = kind;
        fill.setStyle(Paint.Style.FILL);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        setColor(0xFFFFFFFF);
    }

    void setColor(int c) { fill.setColor(c); line.setColor(c); invalidateSelf(); }

    @Override public void draw(Canvas c) {
        Rect b = getBounds();
        float s = Math.min(b.width(), b.height()) / 24f;
        c.save();
        c.translate(b.left + (b.width() - 24 * s) / 2, b.top + (b.height() - 24 * s) / 2);
        c.scale(s, s);
        line.setStrokeWidth(2f);
        Path p = new Path();
        switch (kind) {
            case PREV:
                c.drawRect(5, 6, 7.5f, 18, fill);
                p.moveTo(19, 6); p.lineTo(19, 18); p.lineTo(8.5f, 12); p.close(); c.drawPath(p, fill); break;
            case NEXT:
                c.drawRect(16.5f, 6, 19, 18, fill);
                p.moveTo(5, 6); p.lineTo(5, 18); p.lineTo(15.5f, 12); p.close(); c.drawPath(p, fill); break;
            case PLAY:
                p.moveTo(7.5f, 4.5f); p.lineTo(7.5f, 19.5f); p.lineTo(19.5f, 12); p.close(); c.drawPath(p, fill); break;
            case PAUSE:
                c.drawRoundRect(new RectF(6.5f, 5, 10, 19), 1, 1, fill);
                c.drawRoundRect(new RectF(14, 5, 17.5f, 19), 1, 1, fill); break;
            case MIC:
                c.drawRoundRect(new RectF(9, 3, 15, 14), 3, 3, fill);
                c.drawArc(new RectF(5.5f, 5.5f, 18.5f, 17), 0, 180, false, line);
                c.drawLine(12, 17, 12, 21, line);
                c.drawLine(8.5f, 21, 15.5f, 21, line); break;
            case KEYBOARD:
                c.drawRoundRect(new RectF(2.5f, 6, 21.5f, 18), 2, 2, line);
                for (int i = 0; i < 5; i++) c.drawRect(5.2f + i * 3, 8.8f, 6.8f + i * 3, 10.4f, fill);
                for (int i = 0; i < 4; i++) c.drawRect(6.7f + i * 3, 11.6f, 8.3f + i * 3, 13.2f, fill);
                c.drawRect(7.5f, 14.6f, 16.5f, 16, fill); break;
            case NOTE:
                c.drawCircle(7.5f, 17.5f, 3, fill);
                c.drawCircle(17, 15.5f, 3, fill);
                c.drawRect(9.2f, 5.5f, 10.5f, 17.5f, fill);
                c.drawRect(18.7f, 3.5f, 20, 15.5f, fill);
                p.moveTo(9.2f, 5.5f); p.lineTo(20, 3); p.lineTo(20, 6); p.lineTo(9.2f, 8.5f); p.close(); c.drawPath(p, fill); break;
            case ATMOS: case ATMOS_OFF:                       // posluchač a zvuk kolem něj
                c.drawCircle(12, 12, 3f, fill);
                c.drawArc(new RectF(6, 6, 18, 18), 135, 90, false, line);
                c.drawArc(new RectF(6, 6, 18, 18), -45, 90, false, line);
                c.drawArc(new RectF(2, 2, 22, 22), 140, 80, false, line);
                c.drawArc(new RectF(2, 2, 22, 22), -40, 80, false, line);
                if (kind == ATMOS_OFF) c.drawLine(4, 20.5f, 20, 3.5f, line);
                break;
            case QUALITY:
                float[] v = {4, 9, 16, 11, 6};
                for (int i = 0; i < v.length; i++) c.drawLine(4 + i * 4, 12 - v[i] / 2, 4 + i * 4, 12 + v[i] / 2, line);
                break;
            case LIST:
                for (int i = 0; i < 4; i++) { c.drawCircle(4.5f, 5.5f + i * 4.4f, 1.3f, fill); c.drawRect(8, 4.6f + i * 4.4f, 20.5f, 6.4f + i * 4.4f, fill); }
                break;
            case TEXT:
                c.drawRoundRect(new RectF(3, 4, 21, 17), 3, 3, line);
                p.moveTo(8, 17); p.lineTo(8, 21.5f); p.lineTo(13, 17); p.close(); c.drawPath(p, fill);
                c.drawLine(7, 8.5f, 17, 8.5f, line); c.drawLine(7, 12.5f, 14, 12.5f, line); break;
            case LIBRARY:
                c.drawRect(4, 4, 6.5f, 20, fill);
                c.drawRect(9, 4, 11.5f, 20, fill);
                p.moveTo(13.5f, 5); p.lineTo(16, 4.2f); p.lineTo(20.5f, 19.2f); p.lineTo(18, 20); p.close(); c.drawPath(p, fill); break;
            case BACK10: case FWD10: {
                boolean fwd = kind == FWD10;
                c.save();
                if (fwd) c.scale(-1, 1, 12, 12);
                c.drawArc(new RectF(4, 4, 20, 20), 200, 290, false, line);
                p.moveTo(3, 4.5f); p.lineTo(4.2f, 10.2f); p.lineTo(9.3f, 7.6f); p.close(); c.drawPath(p, fill);
                c.restore();
                Paint t = new Paint(fill);
                t.setTextSize(7.5f);
                t.setFakeBoldText(true);
                t.setTextAlign(Paint.Align.CENTER);
                c.drawText("10", 12, 14.7f, t);
                break;
            }
        }
        c.restore();
    }

    @Override public void setAlpha(int a) { fill.setAlpha(a); line.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter cf) { fill.setColorFilter(cf); line.setColorFilter(cf); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
