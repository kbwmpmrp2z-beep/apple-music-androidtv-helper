package home.ovladac.tv;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Prostorový zvuk (Dolby Atmos) v Apple Music. Zvenku ho nastavit nejde, má jen přepínač v Nastavení:
 * služba přístupnosti tam dojde (⋮ → Nastavení → Prostorový zvuk), přepne ho a vrátí se. Přes to leží kryt s nápisem.
 */
final class AtmosSwitch {
    private static final String TAG = NavService.TAG, PKG = PlayerActivity.PKG;
    private static final String[] ROW = {"Prostorový zvuk", "Dolby Atmos", "Spatial Audio"}, SET = {"Nastavení", "Settings"},
            ON = {"Zapnout", "Turn On"}, CANCEL = {"Zrušit", "Cancel"};
    private static final int STEP = 200, LIMIT = 15_000;

    interface Done { void done(Boolean on); }          // null = nepovedlo se

    private static AtmosSwitch running;
    static boolean busy() { return running != null; }

    /** Poslední známý stav; null = ještě se nezjišťoval. */
    static Boolean state(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("atmos", 0);
        return p.contains("on") ? p.getBoolean("on", false) : null;
    }

    private final AccessibilityService s;
    private final boolean want;
    private final Done done;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final long t0 = SystemClock.elapsedRealtime();
    private long clickedAt;
    private int clicks, backs;
    private TextView cover;

    private AtmosSwitch(AccessibilityService s, boolean want, Done done) { this.s = s; this.want = want; this.done = done; }

    static void set(AccessibilityService s, boolean want, Done done) {
        if (running != null) return;
        running = new AtmosSwitch(s, want, done);
        running.start();
    }

    private void start() {
        cover = new TextView(s);
        cover.setText(want ? "Zapínám Dolby Atmos…" : "Vypínám Dolby Atmos…");
        cover.setTextColor(Color.WHITE);
        cover.setTextSize(TypedValue.COMPLEX_UNIT_PX, s.getResources().getDisplayMetrics().heightPixels / 22f);
        cover.setGravity(Gravity.CENTER);
        cover.setBackgroundColor(0xFF0B0B0E);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.OPAQUE);
        try { s.getSystemService(WindowManager.class).addView(cover, lp); } catch (RuntimeException e) { cover = null; }
        Intent i = s.getPackageManager().getLaunchIntentForPackage(PKG);
        if (i == null) { end(null); return; }
        s.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        h.postDelayed(this::step, 500);
    }

    private void end(Boolean on) {
        if (on != null) s.getSharedPreferences("atmos", 0).edit().putBoolean("on", on).apply();
        Log.i(TAG, "Atmos: " + (on == null ? "nepovedlo se" : on ? "zapnuto" : "vypnuto") + " za " + (SystemClock.elapsedRealtime() - t0) + " ms");
        if (on != null) s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);      // ven z Nastavení, ať tam příště nezůstane
        h.postDelayed(() -> {
            s.startActivity(new Intent(s, NowActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NO_ANIMATION));
            h.postDelayed(() -> {
                if (cover != null) try { s.getSystemService(WindowManager.class).removeView(cover); } catch (RuntimeException ignored) {}
                running = null;
                done.done(on);
            }, 700);
        }, on != null ? 350 : 0);
    }

    private void step() {
        long now = SystemClock.elapsedRealtime();
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        for (AccessibilityWindowInfo w : s.getWindows()) {
            AccessibilityNodeInfo r = w.getRoot();
            if (r != null && PKG.contentEquals(String.valueOf(r.getPackageName()))) walk(r, all);
        }
        if (now - t0 > LIMIT) {
            for (AccessibilityNodeInfo n : all) if (n.getText() != null || n.getContentDescription() != null)
                Log.d(TAG, "Atmos strom: " + n.getClassName() + " „" + n.getText() + "“ / " + n.getContentDescription());
            end(null);
            return;
        }
        h.postDelayed(this::step, STEP);
        if (all.isEmpty() || now - clickedAt < 600) return;
        AccessibilityNodeInfo no = find(all, CANCEL), yes = find(all, ON);
        if (no != null && (yes != null || !want)) { click(want ? yes : no); return; }          // „Některé reproduktory tuto funkci nepodporují“
        AccessibilityNodeInfo row = find(all, ROW);
        if (row != null) {
            AccessibilityNodeInfo box = row, sw = null;
            for (int i = 0; i < 4 && box != null && sw == null; i++) { box = box.getParent(); sw = box == null ? null : checkable(box); }
            if (sw == null) return;
            if (sw.isChecked() == want) { h.removeCallbacksAndMessages(null); end(want); return; }
            if (clicks++ < 4) click(sw);
            return;
        }
        AccessibilityNodeInfo set = find(all, SET);
        if (set != null) {
            AccessibilityNodeInfo c = clickable(set);
            if (c != null) click(c);
            else for (AccessibilityNodeInfo n : all) if (n.isScrollable()) { clickedAt = now; n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD); break; }
            return;
        }
        int w = s.getResources().getDisplayMetrics().widthPixels, hh = s.getResources().getDisplayMetrics().heightPixels;
        for (AccessibilityNodeInfo n : all) {                          // ⋮ vpravo nahoře
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (n.isClickable() && n.isVisibleToUser() && r.top < hh * 0.12f && r.left > w * 0.88f && r.width() < w * 0.1f) { click(n); return; }
        }
        if (now - t0 > 3000 && backs++ < 3) { clickedAt = now; s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); }   // otevřený přehrávač apod.
    }

    private void click(AccessibilityNodeInfo n) {
        clickedAt = SystemClock.elapsedRealtime();
        AccessibilityNodeInfo c = n.isClickable() ? n : clickable(n);
        boolean ok = c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        Log.d(TAG, "Atmos: klik " + n.getClassName() + " „" + n.getText() + "“ / " + n.getContentDescription() + " " + ok);
    }

    private static AccessibilityNodeInfo clickable(AccessibilityNodeInfo n) {
        for (int i = 0; n != null && i < 5; i++, n = n.getParent()) if (n.isClickable()) return n;
        return null;
    }

    private static AccessibilityNodeInfo checkable(AccessibilityNodeInfo n) {
        if (n.isCheckable()) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i), r = c == null ? null : checkable(c);
            if (r != null) return r;
        }
        return null;
    }

    private static AccessibilityNodeInfo find(List<AccessibilityNodeInfo> all, String[] names) {
        for (AccessibilityNodeInfo n : all) for (String t : names) if (n.getText() != null && t.contentEquals(n.getText()) && n.isVisibleToUser()) return n;
        return null;
    }

    private static void walk(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out) {
        if (out.size() > 1500) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo c = n.getChild(i); if (c != null) walk(c, out); }
    }
}
