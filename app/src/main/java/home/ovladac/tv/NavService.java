package home.ovladac.tv;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Pomoc pro aplikace psané jen pro telefony (Apple Music):
 * šipky ovladače přesouvají rámeček po klikatelných prvcích, OK = klepnutí, podržené OK = dlouhé klepnutí,
 * barevná tlačítka = zkratky přehrávače. Jiné aplikace služba nechává být (tlačítka propouští).
 * (Na šířku: nastavení Pro vývojáře → Nejmenší šířka ≥ 600 dp; aplikace hustotu měnit nesmí – skryté API.)
 *
 * Strom prvků se čte na pozadí (v aplikaci trvá i přes sekundu, protože čeká na její hlavní vlákno);
 * šipky pracují s naposledy přečteným seznamem, takže stisk na čtení nečeká.
 */
public class NavService extends AccessibilityService {
    static final String TAG = "OvladacTV";

    /** Telefonní aplikace, kterým služba pomáhá. */
    static final Set<String> APPS = Set.of("com.apple.android.music");
    /** Okna, která se jen ukážou přes aplikaci – kvůli nim se nic nepřepíná. */
    static final Set<String> IGNORE = Set.of("android", "com.android.systemui",
            "com.google.android.permissioncontroller");

    /** Bezpečná oblast (podíl výšky): nahoře plovoucí lišta záložek, dole mini přehrávač. */
    static final float SAFE_TOP = 0.11f, SAFE_BOTTOM = 0.86f;

    private static final int UP = 1, DOWN = 2, LEFT = 3, RIGHT = 4;

    /** Strom se z aplikace tahá po dávkách (až 50 uzlů na jedno volání), ne po jednom uzlu. */
    private static final int PREFETCH = Build.VERSION.SDK_INT >= 33
            ? AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_BREADTH_FIRST
              | AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE : 0;

    static final class Target {
        final AccessibilityNodeInfo node;
        final Rect r;
        final String sig;
        final Rect vScroll, hScroll;   // nejbližší posouvatelný předek; null = prvek je připnutý
        final AccessibilityNodeInfo vNode, hNode;
        List<AccessibilityNodeInfo> ancestors;   // cesta od kořene (pro „je uvnitř přehrávače“)

        Target(AccessibilityNodeInfo node, Rect r, String sig, Rect vScroll, Rect hScroll,
               AccessibilityNodeInfo vNode, AccessibilityNodeInfo hNode) {
            this.node = node; this.r = r; this.sig = sig; this.vScroll = vScroll; this.hScroll = hScroll;
            this.vNode = vNode; this.hNode = hNode;
        }
    }

    static final class Tree {
        final List<Target> targets = new ArrayList<>();
        Rect mainV;                   // největší svisle posouvatelná oblast
        AccessibilityNodeInfo mainVNode;
        AccessibilityNodeInfo seek;   // posuvník přehrávače (jen v Právě hraje)
        AccessibilityNodeInfo mini;   // mini přehrávač dole
        boolean player;               // je otevřený celoobrazovkový přehrávač (Právě hraje / text písně / fronta)
        AccessibilityNodeInfo playerBox;          // kontejner otevřeného přehrávače
        AccessibilityNodeInfo drawerBox;          // otevřené postranní menu (☰)
        int visited;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private Handler reader;
    private Highlight hl;
    private int screenW, screenH;

    private volatile String front = "";
    private boolean imeShown;
    /** Tlačítka má okno jiné aplikace (systémový dialog přes Apple Music, např. „Povolit ladění?“) → propouštět. */
    private volatile boolean foreignFocus;

    private Target sel;                   // vybraný prvek
    private final ArrayDeque<Integer> queue = new ArrayDeque<>();
    private boolean busy;                 // čeká se, až se obsah posune
    private boolean okLong;
    private volatile long lastKey;        // čas posledního stisku šipky / OK

    private Tree tree;                    // poslední přečtený strom; null = neplatný
    private boolean reading, rereadAfter;
    private int readGen;                  // zneplatnění během čtení výsledek zahodí
    private final List<Runnable> waiters = new ArrayList<>();

    // ---------------------------------------------------------------- životní cyklus

    static NavService inst;                // pro AtmosSwitch (stejný proces)

    @Override protected void onServiceConnected() {
        inst = this;
        HandlerThread r = new HandlerThread("ovladac-strom");
        r.start();
        reader = new Handler(r.getLooper());
        Rect b = getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds();
        screenW = b.width();
        screenH = b.height();
        hl = new Highlight(this);
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            // Ladění: adb shell am broadcast -a home.ovladac.tv.DEBUG_KEY --es key DOWN|UP|LEFT|RIGHT|OK
            // (stisky z `input keyevent` služba přístupnosti nedostane). Jen debug build, odesílatel musí mít DUMP.
            registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c, Intent i) {
                    String key = i.getStringExtra("key");
                    int code = "UP".equals(key) ? KeyEvent.KEYCODE_DPAD_UP : "DOWN".equals(key) ? KeyEvent.KEYCODE_DPAD_DOWN
                            : "LEFT".equals(key) ? KeyEvent.KEYCODE_DPAD_LEFT : "RIGHT".equals(key) ? KeyEvent.KEYCODE_DPAD_RIGHT
                            : "OK".equals(key) ? KeyEvent.KEYCODE_DPAD_CENTER : 0;
                    if (code == 0) return;
                    onKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
                    onKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
                }
            }, new android.content.IntentFilter("home.ovladac.tv.DEBUG_KEY"), android.Manifest.permission.DUMP, null,
                    android.content.Context.RECEIVER_EXPORTED);
        }
        reader.post(touchProbe);
        Log.i(TAG, "služba běží, obrazovka " + screenW + "x" + screenH);
        updateFront();
        // VPN jen pro Apple Music (bezztrátový zvuk i přes kabel) – běží spolu se službou.
        try {
            if (android.net.VpnService.prepare(this) == null) startService(new Intent(this, WifiVpn.class));
            else Log.w(TAG, "VPN pro Apple Music není povolená (appops ACTIVATE_VPN)");
        } catch (RuntimeException e) {
            Log.w(TAG, "VPN pro Apple Music nejde spustit: " + e);
        }
    }

    @Override public boolean onUnbind(Intent intent) {
        if (hl != null) hl.remove();
        return super.onUnbind(intent);
    }

    @Override public void onInterrupt() {}

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        main.removeCallbacks(frontCheck);
        main.postDelayed(frontCheck, 150);
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && e.getPackageName() != null && front.contentEquals(e.getPackageName())) {
            invalidate();                           // nová obrazovka nebo nabídka v aplikaci
            main.removeCallbacks(revalidate);
            main.postDelayed(revalidate, 500);
        }
    }

    private final Runnable frontCheck = this::updateFront;

    private void updateFront() {
        String pkg = null;
        int layer = Integer.MIN_VALUE;
        boolean ime = false, foreign = false;
        for (AccessibilityWindowInfo w : getWindows()) {
            int type = w.getType();
            if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) { ime = true; continue; }
            if (w.isFocused() && type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                AccessibilityNodeInfo fr = Build.VERSION.SDK_INT >= 33 ? w.getRoot(0) : w.getRoot();
                CharSequence fp = fr == null ? null : fr.getPackageName();
                foreign = fp != null && !APPS.contains(fp.toString());
            }
            if (type != AccessibilityWindowInfo.TYPE_APPLICATION || w.getLayer() < layer) continue;
            AccessibilityNodeInfo r = Build.VERSION.SDK_INT >= 33 ? w.getRoot(0) : w.getRoot();
            if (r == null || r.getPackageName() == null) continue;
            String p = r.getPackageName().toString();
            if (IGNORE.contains(p)) continue;
            pkg = p;
            layer = w.getLayer();
        }
        if (foreign != foreignFocus) {
            foreignFocus = foreign;
            Log.i(TAG, foreign ? "vpředu cizí okno – tlačítka propouštím" : "cizí okno pryč");
            if (foreign) hl.hide();
        }
        if (ime != imeShown) {
            imeShown = ime;
            if (ime) hl.hide();
        }
        if (pkg == null) return;
        if (!pkg.equals(front)) {
            Log.i(TAG, "vpředu: " + pkg);
            front = pkg;
            sel = null;
            queue.clear();
            invalidate();
            hl.hide();
            if (APPS.contains(pkg)) refresh(400);   // ať je seznam připravený na první stisk
        }
    }

    // ---------------------------------------------------------------- tlačítka

    @Override protected boolean onKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.v(TAG, "tlačítko " + KeyEvent.keyCodeToString(k) + " " + e.getAction()
                    + " vpředu=" + front + " klávesnice=" + imeShown);
        }
        if (AtmosSwitch.busy()) return k != KeyEvent.KEYCODE_HOME && k != KeyEvent.KEYCODE_VOLUME_UP && k != KeyEvent.KEYCODE_VOLUME_DOWN;
        if (!APPS.contains(front) || imeShown || foreignFocus) return false;
        final int dir = k == KeyEvent.KEYCODE_DPAD_UP ? UP : k == KeyEvent.KEYCODE_DPAD_DOWN ? DOWN
                : k == KeyEvent.KEYCODE_DPAD_LEFT ? LEFT : k == KeyEvent.KEYCODE_DPAD_RIGHT ? RIGHT : 0;
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
                || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (k == KeyEvent.KEYCODE_BACK) {
            if (!down) main.post(() -> {
                hl.hide();
                invalidate();
                main.removeCallbacks(revalidate);
                main.postDelayed(revalidate, 600);
            });
            return false;                           // Zpět obslouží aplikace
        }
        int shortcut = shortcutOf(k);
        if (shortcut != 0) {                        // zkratky: Právě hraje, skok vpřed / vzad, pauza
            if (down && (e.getRepeatCount() == 0 || (shortcut == SEEK_BACK || shortcut == SEEK_FWD)
                    && SystemClock.uptimeMillis() - lastShortcut > 400)) {
                lastShortcut = SystemClock.uptimeMillis();
                main.post(() -> runShortcut(shortcut));
            }
            return true;
        }
        if (dir == 0 && !ok) return false;          // média, hlasitost, Domů… jdou dál
        lastKey = SystemClock.uptimeMillis();
        final boolean repeat = e.getRepeatCount() > 0;
        if (dir != 0) {
            if (down) main.post(() -> enqueue(dir, repeat));
        } else if (down && e.getRepeatCount() == 1) {
            okLong = true;
            main.post(() -> withTree(() -> activate(true)));
        } else if (!down) {
            boolean wasLong = okLong;
            okLong = false;
            if (!wasLong) main.post(() -> withTree(() -> activate(false)));
        }
        return true;
    }

    // ---------------------------------------------------------------- zkratky

    private static final int NOW_PLAYING = 1, SEEK_BACK = 2, SEEK_FWD = 3, PLAY_PAUSE = 4, PREV = 5, NEXT = 6, MUSIC = 7;
    private static final int SEEK_SECONDS = 10;
    private long lastShortcut;

    /** žlutá = Právě hraje v Moje hudba (NowActivity), 5 / ☰ = Právě hraje Apple Music (otevřít / zavřít, kvůli textu písně),
     *  červená / zelená = předchozí / další skladba, 4 / ⏪ = −10 s, 6 / ⏩ = +10 s, modrá = pauza. */
    private static int shortcutOf(int k) {
        switch (k) {
            case KeyEvent.KEYCODE_PROG_YELLOW:
                return MUSIC;
            case KeyEvent.KEYCODE_5: case KeyEvent.KEYCODE_NUMPAD_5: case KeyEvent.KEYCODE_MENU:
                return NOW_PLAYING;
            case KeyEvent.KEYCODE_4: case KeyEvent.KEYCODE_NUMPAD_4: case KeyEvent.KEYCODE_MEDIA_REWIND:
                return SEEK_BACK;
            case KeyEvent.KEYCODE_6: case KeyEvent.KEYCODE_NUMPAD_6: case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                return SEEK_FWD;
            case KeyEvent.KEYCODE_PROG_RED:
                return PREV;
            case KeyEvent.KEYCODE_PROG_GREEN:
                return NEXT;
            case KeyEvent.KEYCODE_PROG_BLUE:
                return PLAY_PAUSE;
            default:
                return 0;
        }
    }

    private void runShortcut(int what) {
        Log.d(TAG, "zkratka " + what);
        if (what == MUSIC) {                            // obal, ovládání a text písně nad MediaSession Apple Music
            hl.hide();
            startActivity(new Intent(this, NowActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            return;
        }
        if (what == PLAY_PAUSE || what == PREV || what == NEXT) {   // tlačítka médií → přehrávání Apple Music
            int code = what == PREV ? KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    : what == NEXT ? KeyEvent.KEYCODE_MEDIA_NEXT : KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            android.media.AudioManager am = getSystemService(android.media.AudioManager.class);
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
            return;
        }
        invalidate();                                   // musí se vědět, jestli je Právě hraje otevřené
        withTree(() -> {
            boolean open = tree.player || tree.seek != null;
            if (what == NOW_PLAYING) {
                if (open) Log.d(TAG, "Právě hraje: zavřít " + performGlobalAction(GLOBAL_ACTION_BACK));
                else openNowPlaying();
                hl.hide();
                main.removeCallbacks(revalidate);
                main.postDelayed(revalidate, 900);
                return;
            }
            int sec = what == SEEK_FWD ? SEEK_SECONDS : -SEEK_SECONDS;
            if (tree.seek != null) { seek(tree.seek, sec); return; }
            // Posuvník je jen v Právě hraje s ovládáním: z textu písně přepnout ťuknutím na hlavičku,
            // jinak přehrávač otevřít z mini přehrávače; pak posunout.
            boolean shown = open ? clickHeader() : openNowPlaying();
            if (shown) {
                main.postDelayed(() -> { invalidate(); withTree(() -> { if (tree.seek != null) seek(tree.seek, sec); }); }, 1100);
            }
        });
    }

    /** Text písně → zpět na obal a ovládání (ťuknutí na hlavičku se skladbou). */
    private boolean clickHeader() {
        for (Target x : tree.targets) {
            String id = x.node.getViewIdResourceName();
            if (id != null && id.endsWith(":id/current_player_item")) {
                boolean ok = x.node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                Log.d(TAG, "text písně → ovládání: " + ok);
                return ok;
            }
        }
        return false;
    }

    private boolean openNowPlaying() {
        boolean ok = tree.mini != null && tree.mini.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        Log.d(TAG, "Právě hraje: " + (ok ? "otevřeno" : "mini přehrávač nenalezen"));
        return ok;
    }

    /** Posuvník přehrávače o sec sekund (jednotky odhadnuté z rozsahu: ms, s, nebo procenta). */
    private void seek(AccessibilityNodeInfo s, int sec) {
        if (s == null) return;
        s.refresh();
        AccessibilityNodeInfo.RangeInfo r = s.getRangeInfo();
        if (r == null) { Log.w(TAG, "posuvník bez rozsahu"); return; }
        float max = r.getMax(), min = r.getMin(), cur = r.getCurrent();
        float step = max > 30000 ? sec * 1000f : max > 60 ? sec : (max - min) * 0.03f * Math.signum(sec);
        float to = Math.max(min, Math.min(max, cur + step));
        boolean ok = false;
        if (s.getActionList().contains(AccessibilityAction.ACTION_SET_PROGRESS)) {
            android.os.Bundle a = new android.os.Bundle();
            a.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, to);
            ok = s.performAction(AccessibilityAction.ACTION_SET_PROGRESS.getId(), a);
        }
        if (!ok) ok = s.performAction(sec > 0 ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        Log.d(TAG, "posuvník typ " + r.getType() + " " + min + ".." + max + " teď " + cur + " → " + to + ": " + ok);
        invalidate();
    }

    private void enqueue(int dir, boolean repeat) {
        if (repeat && (busy || !queue.isEmpty())) return;   // držená šipka: nadbytečné stisky zahodit
        if (queue.size() >= 4) return;
        queue.add(dir);
        pump();
    }

    private void pump() {
        while (!busy && !queue.isEmpty()) {
            if (tree == null) { startRead(); return; }   // po přečtení se pump zavolá znovu
            step(queue.poll());
        }
    }

    // ---------------------------------------------------------------- navigace

    private void step(int dir) {
        long t0 = SystemClock.uptimeMillis();
        List<Target> c = tree.targets;
        Target cur = refind(c);
        if (cur == null) {                           // první stisk jen ukáže výběr
            Target t = initial(c);
            if (t == null) { hl.hide(); return; }
            select(t);
            ensureVisible(t, 0);
            return;
        }
        boolean horiz = dir == LEFT || dir == RIGHT;
        if (horiz && tree.seek != null && tree.seek.equals(cur.node)) {   // na posuvníku ←/→ = skok v písni
            seek(tree.seek, dir == RIGHT ? SEEK_SECONDS : -SEEK_SECONDS);
            return;
        }
        Target next = pick(cur, dir, c, horiz);      // ←/→ nejdřív jen ve vlastní řadě
        if (!horiz && next != null && cur.vScroll != null && next.vScroll == null) {
            // Z obsahu na připnutý prvek (mini přehrávač dole, lišta nahoře) až na konci seznamu.
            if (edgeScroll(cur, dir)) return;
        }
        if (horiz && cur.vScroll != null && cur.r.width() < screenW * 0.6f && touchOk) {
            // Řady karet se často nehlásí jako posouvatelné → posun do strany tahem v řadě karty.
            int full = fullWidth(cur), margin = 60;
            if (next == null) {
                int pitch = full + full / 10;
                if (touchScroll(cur, dir == RIGHT ? pitch : -pitch, 0, dir)) return;
            } else if (next.r.width() < full - 4) {          // další karta useknutá okrajem obrazovky
                int dx = dir == RIGHT ? next.r.left + full - (screenW - margin) : -(margin - (next.r.right - full));
                select(next);
                if (touchScroll(next, dx, 0, 0)) return;
            }
        }
        if (next == null) {
            if (edgeScroll(cur, dir)) return;        // na kraji: posunout obsah, krok se zopakuje
            if (horiz) next = pick(cur, dir, c, false);
        }
        Log.d(TAG, "krok " + dir + ": " + c.size() + " prvků, " + (SystemClock.uptimeMillis() - t0) + " ms");
        if (next == null) return;
        select(next);
        ensureVisible(next, 0);
        if (!busy) refresh(1200);                    // potichu dočíst změny, které udělala sama aplikace
    }

    private void select(Target t) {
        sel = t;
        hl.show(t.r);
    }

    private Target pick(Target cur, int dir, List<Target> c, boolean beamOnly) {
        Rect a = cur.r;
        int ax = a.centerX(), ay = a.centerY();
        Target best = null;
        long bestScore = Long.MAX_VALUE;
        for (Target t : c) {
            if (t == cur || t.r.equals(a)) continue;
            int tx = t.r.centerX(), ty = t.r.centerY();
            int major, minor;
            boolean beam;
            switch (dir) {
                case RIGHT: major = tx - ax; minor = Math.abs(ty - ay);
                    beam = t.r.top < a.bottom && t.r.bottom > a.top; break;
                case LEFT: major = ax - tx; minor = Math.abs(ty - ay);
                    beam = t.r.top < a.bottom && t.r.bottom > a.top; break;
                case DOWN: major = ty - ay; minor = Math.abs(tx - ax);
                    beam = t.r.left < a.right && t.r.right > a.left; break;
                default: major = ay - ty; minor = Math.abs(tx - ax);
                    beam = t.r.left < a.right && t.r.right > a.left; break;
            }
            if (major < 10) continue;                // středy, ne hrany (překrývající se buňky)
            if (beamOnly && !beam) continue;
            long score = 13L * major * major + (long) minor * minor;
            if (!beam) score += 4L * minor * minor;
            if (score < bestScore) { bestScore = score; best = t; }
        }
        return best;
    }

    private Target initial(List<Target> c) {
        Rect safe = safeRect();
        Target best = null;
        for (Target t : c) {
            if (!safe.contains(t.r.centerX(), t.r.centerY())) continue;
            if (best == null || t.r.top < best.r.top - 10
                    || (Math.abs(t.r.top - best.r.top) <= 10 && t.r.left < best.r.left)) best = t;
        }
        return best != null ? best : (c.isEmpty() ? null : c.get(0));
    }

    private Target refind(List<Target> c) {
        return sel == null ? null : refindAt(c, sel.node, sel.sig, sel.r);
    }

    /** Stejný prvek aplikace (stejné id uzlu), jinak nejbližší na očekávaném místě. */
    private static Target refindAt(List<Target> c, AccessibilityNodeInfo node, String sig, Rect at) {
        if (node != null) {
            for (Target t : c) if (node.equals(t.node)) return t;
        }
        Target best = null;
        long bd = Long.MAX_VALUE;
        for (Target t : c) {
            long dx = t.r.centerX() - at.centerX(), dy = t.r.centerY() - at.centerY();
            long d = dx * dx + dy * dy + (t.sig.equals(sig) ? 0 : 200L * 200L);   // stejný prvek má přednost
            if (d < bd) { bd = d; best = t; }
        }
        return best != null && bd < 250L * 250L ? best : null;
    }

    private Rect safeRect() {
        return new Rect(0, (int) (screenH * SAFE_TOP), screenW, (int) (screenH * SAFE_BOTTOM));
    }

    // ---------------------------------------------------------------- posouvání
    // Gesta služby přístupnosti tahle TV ruší (i obyčejné klepnutí) → posouvá se akcemi prvků,
    // které seznamy Apple Music (RecyclerView) umí: ukázat prvek, stránka vpřed / zpět.

    private static final int SHOW_ON_SCREEN = AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId();

    /** Kde je prvek schovaný: 0 = je celý vidět, jinak směr, kterým je potřeba posunout. */
    private int hiddenSide(Target t) {
        Rect safe = safeRect();
        if (t.hScroll != null && tree != null) {
            // Useknutý = užší než nejširší soused ve stejné řadě; prvek, který jen začíná u kraje, je v pořádku.
            int typical = 0;
            for (Target x : tree.targets) {
                if (x.hScroll == null || !x.hScroll.equals(t.hScroll)
                        || Math.abs(x.r.height() - t.r.height()) > t.r.height() / 10) continue;
                typical = Math.max(typical, x.r.width());
            }
            if (t.r.width() < typical * 0.92f) {
                if (t.r.right >= Math.min(t.hScroll.right, screenW) - 2) return RIGHT;
                if (t.r.left <= Math.max(t.hScroll.left, 0) + 2) return LEFT;
            }
        }
        if (t.vScroll != null) {
            if (t.r.bottom > safe.bottom) return DOWN;      // pod mini přehrávačem nebo za spodním okrajem
            if (t.r.top < safe.top) return UP;              // pod plovoucí lištou nahoře
        }
        return 0;
    }

    /** Vybraný prvek je useknutý nebo schovaný → seznam ho ukáže (napoprvé on, napodruhé soused za ním). */
    private void ensureVisible(Target t, int attempt) {
        int side = hiddenSide(t);
        if (side == 0) return;
        if ((side == DOWN || side == UP) && attempt == 0) {
            // Přesný tah prstem (pomocník TouchServer): posunout jen o tolik, aby byla karta celá vidět.
            Rect safe = safeRect();
            Rect full = fullRect(t);                 // useknutá karta hlásí jen viditelnou část
            int dy = side == DOWN ? full.bottom - safe.bottom + 24 : -(safe.top - full.top + 24);
            if (touchScroll(t, 0, dy, 0)) return;
        }
        AccessibilityNodeInfo show = t.node;
        if (attempt > 0) {
            // Seznam bere místo pod mini přehrávačem jako viditelné → ukázat prvek, který je za vybraným.
            Target beyond = null;
            for (Target x : tree.targets) {
                if (x == t) continue;
                boolean further = side == DOWN ? x.r.top > t.r.top + 10 : side == UP ? x.r.bottom < t.r.bottom - 10
                        : side == RIGHT ? x.r.left > t.r.left + 10 : x.r.right < t.r.right - 10;
                if (!further) continue;
                if (beyond == null || dist(x.r, t.r) < dist(beyond.r, t.r)) beyond = x;
            }
            if (beyond == null) return;
            show = beyond.node;
        }
        boolean ok = show.performAction(SHOW_ON_SCREEN);
        Log.d(TAG, "odkrýt " + t.r.toShortString() + " strana " + side + " pokus " + attempt + ": " + ok);
        if (!ok) return;
        busy = true;
        final AccessibilityNodeInfo node = t.node;
        final String sig = t.sig;
        final Rect was = new Rect(t.r);
        invalidate();
        main.postDelayed(() -> withTree(() -> {
            busy = false;
            Target again = refindAt(tree.targets, node, sig, was);
            if (again != null) {
                select(again);
                if (attempt < 1 && hiddenSide(again) != 0) ensureVisible(again, attempt + 1);
            }
            if (!busy) pump();
        }), 350);
    }

    /** Celý obdélník prvku i s částí za okrajem obrazovky (výška podle nejvyšší karty stejné šířky). */
    private Rect fullRect(Target t) {
        int h = t.r.height();
        if (tree != null && t.r.width() < screenW * 0.6f) {
            // Karty stejné šířky kdekoli na obrazovce (oříznutá může být celá řada); ne celošířkové nadpisy.
            for (Target x : tree.targets) {
                if (x.vScroll != null && Math.abs(x.r.width() - t.r.width()) <= 8) h = Math.max(h, x.r.height());
            }
        }
        Rect r = new Rect(t.r);
        if (h > r.height()) {
            if (r.top <= 0) r.top = r.bottom - h;          // useknutá nahoře
            else r.bottom = r.top + h;                     // useknutá dole
        }
        return r;
    }

    /** Plná šířka karty (nejširší karta stejné výšky; useknutá na kraji hlásí jen viditelnou část). */
    private int fullWidth(Target t) {
        int w = t.r.width();
        if (tree != null) for (Target x : tree.targets) {
            if (x.vScroll != null && x.r.width() < screenW * 0.6f && Math.abs(x.r.height() - t.r.height()) <= 8)
                w = Math.max(w, x.r.width());
        }
        return w;
    }

    /** Pomocník pro tah běží? Po prvním neúspěchu se zkusí znovu až za minutu (jinak původní posun akcemi). */
    // Jen když pomocník opravdu odpověděl (zjišťuje se na pozadí každých 30 s) – bez něj hned původní posun po stránkách.
    private volatile boolean touchOk;
    private final Runnable touchProbe = new Runnable() {
        @Override public void run() {
            touchOk = Touch.available();
            reader.postDelayed(this, 30000);
        }
    };

    /** Posune obsah tahem o dy px a pak vybere tentýž prvek (při malém posunu se prvky nerecyklují). */
    private boolean touchScroll(Target t, int dx, int dy, int advance) {
        if (!touchOk) return false;
        busy = true;
        final AccessibilityNodeInfo node = t.node;
        final String sig = t.sig;
        final Rect was = new Rect(t.r);
        // Svisle tah uprostřed obrazovky, vodorovně na řádku karty (jinak by se posunula jiná řada).
        // (svisle uprostřed vlastního seznamu – v postranním menu by tah uprostřed obrazovky menu zavřel)
        final int x0 = dx == 0 ? (t.vScroll != null ? t.vScroll.centerX() : screenW / 2)
                : (dx > 0 ? (int) (screenW * 0.75f) : (int) (screenW * 0.25f));
        final int y0 = dx == 0 ? (dy > 0 ? (int) (screenH * 0.80f) : (int) (screenH * 0.20f))
                : Math.max(0, Math.min(screenH - 1, t.r.centerY()));
        final long t0 = SystemClock.uptimeMillis();
        if (advance == 0) {                              // rámeček hned na očekávané místo, upřesní se po přečtení
            Rect guess = fullRect(t);
            guess.offset(-dx, -dy);
            hl.show(guess);
        }
        reader.post(() -> {
            boolean ok = Touch.scrollBy(x0, y0, dx, dy);
            main.post(() -> {
                touchOk = ok;
                if (!ok) {
                    busy = false;
                    if (advance != 0) edgeScroll(t, advance);   // původní cesta (akce seznamu)
                    else ensureVisible(t, 0);
                    if (!busy) pump();
                    return;
                }
                invalidate();
                main.postDelayed(() -> withTree(() -> {
                    busy = false;
                    Rect exp = new Rect(was);
                    exp.offset(-dx, -dy);
                    Target again = refindAt(tree.targets, node, sig, exp);
                    Log.d(TAG, "tah o " + dx + "," + dy + " px: " + was.toShortString() + " → "
                            + (again == null ? "nenalezeno" : again.r.toShortString()) + ", "
                            + (SystemClock.uptimeMillis() - t0) + " ms");
                    if (again != null) {
                        boolean side = advance == LEFT || advance == RIGHT;
                        boolean moved = Math.abs(again.r.left - exp.left - dx) > 8 || Math.abs(again.r.top - exp.top - dy) > 8
                                || !again.r.equals(was);
                        // Do strany se nic nepohnulo (mřížka, ne posuvná řada) → jako dřív na nejbližší prvek ve směru.
                        Target next = advance == 0 ? again : pick(again, advance, tree.targets, side && moved);
                        if (next == null) next = again;
                        select(next);
                        if (next != again) ensureVisible(next, 0);
                    }
                    if (!busy) pump();
                }), 80);
            });
        });
        return true;
    }

    private static long dist(Rect a, Rect b) {
        long dx = a.centerX() - b.centerX(), dy = a.centerY() - b.centerY();
        return dx * dx + dy * dy;
    }

    /** Ve směru už není další prvek: seznam o stránku dál a vybrat první prvek ve směru. */
    private boolean edgeScroll(Target cur, int dir) {
        boolean horiz = dir == LEFT || dir == RIGHT;
        if (!horiz && cur.vScroll != null && touchOk) {
            // Další řada je celá mimo obrazovku → posunout o jednu řadu (výška karty + mezera), ne o stránku.
            int row = cur.r.height() + screenH / 10;
            if (touchScroll(cur, 0, dir == DOWN ? row : -row, dir)) return true;
        }
        AccessibilityNodeInfo box = horiz ? cur.hNode : (cur.vNode != null ? cur.vNode : tree.mainVNode);
        if (box == null) return false;
        boolean ok = box.performAction(dir == DOWN || dir == RIGHT
                ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        Log.d(TAG, "kraj " + dir + " u " + cur.r.toShortString() + ": stránka " + ok);
        if (!ok) return false;                         // konec seznamu
        busy = true;
        final Rect from = new Rect(cur.r);
        final Rect row = cur.hScroll;
        final AccessibilityNodeInfo node = cur.node;
        invalidate();
        // Po posunu o stránku seznam znovu použije stejné prvky pro jiný obsah → nehledat starý prvek,
        // ale vybrat první nově ukázaný: svisle první řadu (co nejblíž původnímu sloupci), vodorovně první kartu.
        main.postDelayed(() -> withTree(() -> {
            busy = false;
            List<Target> c = tree.targets;
            Target next = null;
            if (horiz) {
                next = firstInRow(c, row, dir);
            } else {
                // Na začátku / konci seznamu se posune jen kousek: pak je to pořád tatáž karta → pokračovat od ní
                // (nahoře tak výběr přejde na záložky, ne zpátky dolů). Po posunu o celou stránku první nová řada.
                Target now = null;
                for (Target x : c) if (node.equals(x.node)) { now = x; break; }
                int moved = now == null ? 0 : now.r.centerY() - from.centerY();
                boolean small = now != null && Math.abs(moved) < screenH / 2
                        && (dir == UP ? moved > 10 : moved < -10);
                if (small) {
                    next = pick(now, dir, c, false);
                    if (next == null) next = now;
                } else {
                    next = firstRow(c, dir, from.centerX());
                }
            }
            if (next == null) next = initial(c);
            if (next != null) { select(next); ensureVisible(next, 0); }
            if (!busy) pump();
        }), 450);
        return true;
    }

    /** DOWN: nejvyšší řada obsahu v bezpečné oblasti, UP: nejnižší; v řadě prvek nejblíž sloupci x. */
    private Target firstRow(List<Target> c, int dir, int x) {
        Rect safe = safeRect();
        Target best = null;
        for (Target t : c) {
            if (t.vScroll == null || !safe.contains(t.r.centerX(), t.r.centerY())) continue;
            if (best == null) { best = t; continue; }
            int edge = dir == DOWN ? t.r.top : t.r.bottom, bestEdge = dir == DOWN ? best.r.top : best.r.bottom;
            boolean sameRow = Math.abs(edge - bestEdge) <= 20;
            boolean better = sameRow ? Math.abs(t.r.centerX() - x) < Math.abs(best.r.centerX() - x)
                    : (dir == DOWN ? edge < bestEdge : edge > bestEdge);
            if (better) best = t;
        }
        return best;
    }

    /** RIGHT: první celá karta zleva v téže řadě, LEFT: poslední celá karta zprava. */
    private Target firstInRow(List<Target> c, Rect row, int dir) {
        if (row == null) return null;
        Target best = null;
        for (Target t : c) {
            if (t.hScroll == null || !t.hScroll.equals(row) || hiddenSide(t) != 0) continue;
            if (best == null || (dir == RIGHT ? t.r.left < best.r.left : t.r.right > best.r.right)) best = t;
        }
        return best;
    }

    // ---------------------------------------------------------------- OK

    private void activate(boolean longPress) {
        if (busy) return;
        List<Target> c = tree.targets;
        Target cur = refind(c);
        if (cur == null) {
            Target t = initial(c);
            if (t != null) { select(t); ensureVisible(t, 0); }
            return;
        }
        boolean done = cur.node.performAction(longPress
                ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK);
        Log.d(TAG, (longPress ? "dlouhé " : "") + "OK na " + cur.sig + (done ? "" : " – aplikace akci odmítla"));
        invalidate();
        hl.hide();
        main.removeCallbacks(revalidate);
        main.postDelayed(revalidate, 700);
    }

    /** Po klepnutí / Zpět / nové obrazovce: rámeček zpět na stejný prvek, nebo na první prvek nové stránky. */
    private final Runnable revalidate = () -> {
        if (busy || !APPS.contains(front) || imeShown) return;
        invalidate();
        withTree(() -> {
            if (busy || imeShown) return;
            List<Target> c = tree.targets;
            Target t = refind(c);
            if (t == null || (sel != null && !t.sig.equals(sel.sig))) t = initial(c);
            if (t != null) select(t);
            else { sel = null; hl.hide(); }
        });
    };

    // ---------------------------------------------------------------- strom prvků (čte se na pozadí)

    private void invalidate() {
        tree = null;
        readGen++;
    }

    private void withTree(Runnable r) {
        if (tree != null) { r.run(); return; }
        waiters.add(r);
        startRead();
    }

    private final Runnable refreshNow = this::startRead;

    private void refresh(long delay) {
        main.removeCallbacks(refreshNow);
        main.postDelayed(refreshNow, delay);
    }

    private void startRead() {
        if (!APPS.contains(front)) { waiters.clear(); return; }
        if (reading) { rereadAfter = true; return; }
        reading = true;
        final int gen = readGen;
        final String pkg = front;
        reader.post(() -> {
            final Tree t = readTree(pkg);
            main.post(() -> {
                reading = false;
                boolean fresh = gen == readGen && pkg.equals(front);
                if (fresh) tree = t;
                if (!fresh || rereadAfter) { rereadAfter = false; startRead(); return; }
                List<Runnable> w = new ArrayList<>(waiters);
                waiters.clear();
                for (Runnable r : w) r.run();
                if (w.isEmpty() && sel != null && !busy && !imeShown) {
                    Target x = refind(tree.targets);   // rámeček na přesnou polohu z čerstvého čtení
                    if (x == null) { sel = null; hl.hide(); }   // jiná stránka: starý rámeček pryč
                    else if (!x.r.equals(sel.r)) select(x);
                }
                // Krátce po posledním stisku hlídat, jestli aplikace sama nezměnila stránku (pak už nečíst – šetří aplikaci).
                if (sel != null && SystemClock.uptimeMillis() - lastKey < 15000) refresh(2500);
                pump();
            });
        });
    }

    private AccessibilityNodeInfo appRoot(String pkg) {
        AccessibilityNodeInfo best = null;
        int layer = Integer.MIN_VALUE;
        for (AccessibilityWindowInfo w : getWindows()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || w.getLayer() < layer) continue;
            AccessibilityNodeInfo r = PREFETCH != 0 ? w.getRoot(PREFETCH) : w.getRoot();
            if (r == null || r.getPackageName() == null || !pkg.contentEquals(r.getPackageName())) continue;
            best = r;
            layer = w.getLayer();
        }
        return best;
    }

    private Tree readTree(String pkg) {
        long t0 = SystemClock.uptimeMillis();
        Tree t = new Tree();
        AccessibilityNodeInfo root = appRoot(pkg);
        if (root != null) walk(t, root, null, null, null, null, new ArrayList<>(), 0);
        // Přehrávač leží přes hlavní stránku ve stejném okně (karty pod ním zůstávají ve stromu) →
        // když je otevřený, navigovat jen pod společným předkem jeho prvků.
        if (t.playerBox != null) {
            t.player = true;
            AccessibilityNodeInfo box = t.playerBox;
            t.targets.removeIf(x -> !x.ancestors.contains(box) && !box.equals(x.node));
        } else if (t.drawerBox != null) {
            // Otevřené postranní menu leží přes stránku (karty pod ním jsou dál ve stromu) → jen jeho položky.
            AccessibilityNodeInfo box = t.drawerBox;
            t.targets.removeIf(x -> !x.ancestors.contains(box) && !box.equals(x.node));
            if (t.targets.isEmpty()) Log.w(TAG, "postranní menu bez položek?");
        }
        if (Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.v(TAG, "prvky: " + t.targets.size() + " z " + t.visited + " uzlů za "
                    + (SystemClock.uptimeMillis() - t0) + " ms");
            for (Target x : t.targets) Log.v(TAG, "  " + x.r.toShortString() + (x.vScroll != null ? " V" : "")
                    + (x.hScroll != null ? " H" : "") + " " + x.sig);
        }
        return t;
    }

    private void walk(Tree t, AccessibilityNodeInfo n, Rect vs, Rect hs,
                      AccessibilityNodeInfo vn, AccessibilityNodeInfo hn, List<AccessibilityNodeInfo> path, int depth) {
        if (n == null || depth > 80 || !n.isVisibleToUser()) return;
        t.visited++;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (!r.intersect(0, 0, screenW, screenH)) return;
        if (n.isScrollable()) {
            if (Log.isLoggable(TAG, Log.VERBOSE)) {
                Log.v(TAG, "  posouvatelné " + (horizontal(n, r) ? "H " : "V ") + r.toShortString() + " " + n.getClassName());
            }
            if (horizontal(n, r)) { hs = new Rect(r); hn = n; }
            else {
                vs = new Rect(r);
                vn = n;
                if (t.mainV == null || (long) r.width() * r.height() > (long) t.mainV.width() * t.mainV.height()) {
                    t.mainV = vs;
                    t.mainVNode = n;
                }
            }
        }
        String id = n.getViewIdResourceName();
        if (id != null && id.endsWith(":id/mini_player_content")) t.mini = n;
        // Celoobrazovkový přehrávač = viditelný velký kontejner player_fragments_host / player_root
        // (ve stromu jen díky flagIncludeNotImportantViews).
        if (t.playerBox == null && id != null && (id.endsWith(":id/player_fragments_host") || id.endsWith(":id/player_root"))
                && r.height() > screenH / 2) {
            t.playerBox = n;
        }
        // Postranní menu (☰) = NavigationView drawer_nav_view; zavřené je mimo obrazovku / neviditelné.
        if (t.drawerBox == null && id != null && id.endsWith(":id/drawer_nav_view") && n.isVisibleToUser()
                && r.width() > 200 && r.left < 50) {
            t.drawerBox = n;
        }
        boolean seekBar = n.getRangeInfo() != null;
        if (seekBar && t.seek == null) {
            t.seek = n;
            if (Log.isLoggable(TAG, Log.VERBOSE)) Log.v(TAG, "  posuvník " + r.toShortString() + " " + n.getClassName() + " " + n.getActionList());
        }
        boolean clickable = n.isClickable() || n.getActionList().contains(AccessibilityAction.ACTION_CLICK);
        if (seekBar && n.isEnabled() && r.width() >= 40) {
            Target x = new Target(n, r, sig(n), vs, hs, vn, hn);      // posuvník jde vybrat, ←/→ pak posouvá
            x.ancestors = new ArrayList<>(path);
            t.targets.add(x);
        } else if (clickable && n.isEnabled() && r.width() >= 20 && r.height() >= 20
                && (long) r.width() * r.height() < 0.45 * screenW * screenH) {
            Target x = new Target(n, r, sig(n), vs, hs, vn, hn);
            x.ancestors = new ArrayList<>(path);
            t.targets.add(x);
        }
        path.add(n);
        for (int i = 0; i < n.getChildCount(); i++) {
            walk(t, PREFETCH != 0 ? n.getChild(i, PREFETCH) : n.getChild(i), vs, hs, vn, hn, path, depth + 1);
        }
        path.remove(path.size() - 1);
    }

    private static boolean horizontal(AccessibilityNodeInfo n, Rect r) {
        List<AccessibilityAction> a = n.getActionList();
        if (a.contains(AccessibilityAction.ACTION_SCROLL_RIGHT) || a.contains(AccessibilityAction.ACTION_SCROLL_LEFT)) return true;
        if (a.contains(AccessibilityAction.ACTION_SCROLL_DOWN) || a.contains(AccessibilityAction.ACTION_SCROLL_UP)) return false;
        AccessibilityNodeInfo.CollectionInfo ci = n.getCollectionInfo();
        if (ci != null && ci.getRowCount() == 1 && ci.getColumnCount() > 1) return true;
        if (ci != null && ci.getColumnCount() == 1 && ci.getRowCount() > 1) return false;
        return r.width() > 2 * r.height();
    }

    private static String sig(AccessibilityNodeInfo n) {
        return n.getClassName() + "|" + n.getViewIdResourceName() + "|" + n.getText() + "|" + n.getContentDescription();
    }
}
