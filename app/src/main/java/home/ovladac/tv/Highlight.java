package home.ovladac.tv;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/** Rámeček kolem vybraného prvku: průhledná vrstva přes celou obrazovku, nepřijímá dotyk ani tlačítka. */
final class Highlight {
    private final WindowManager wm;
    private final Rect target = new Rect();
    private final int[] origin = new int[2];
    private final View view;
    private boolean added;

    Highlight(AccessibilityService s) {
        wm = s.getSystemService(WindowManager.class);
        final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(6f);
        stroke.setColor(0xFFFFFFFF);
        final Paint outer = new Paint(Paint.ANTI_ALIAS_FLAG);
        outer.setStyle(Paint.Style.STROKE);
        outer.setStrokeWidth(4f);
        outer.setColor(0xFFFA2D48);          // červená Apple Music, ať je rámeček vidět i na bílém
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(0x22FFFFFF);
        final RectF r = new RectF();
        view = new View(s) {
            @Override protected void onDraw(Canvas c) {
                if (target.isEmpty()) return;
                getLocationOnScreen(origin);
                r.set(target);
                r.offset(-origin[0], -origin[1]);
                r.inset(-6f, -6f);
                c.drawRoundRect(r, 18f, 18f, fill);
                c.drawRoundRect(r, 18f, 18f, stroke);
                r.inset(-5f, -5f);
                c.drawRoundRect(r, 22f, 22f, outer);
            }
        };
        view.setVisibility(View.GONE);
    }

    void show(Rect bounds) {
        target.set(bounds);
        if (!added) {
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            wm.addView(view, lp);
            added = true;
        }
        view.setVisibility(View.VISIBLE);
        view.invalidate();
    }

    void hide() {
        if (added) view.setVisibility(View.GONE);
    }

    void remove() {
        if (added) wm.removeViewImmediate(view);
        added = false;
    }
}
