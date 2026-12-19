package home.ovladac.tv;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Spouštění hudby v Apple Music z knihovny, i od skladby uprostřed playlistu.
 * Odkaz na playlist hraje vždy od začátku a fronta ukazuje jen 25 skladeb dopředu → skáče se frontou,
 * dokud v ní vybraná skladba není (hledá se podle id a názvu, ne podle pořadí: nedostupné skladby fronta vynechá).
 */
final class AmPlay {
    private static final String TAG = NavService.TAG, PKG = PlayerActivity.PKG;
    private static final long STEP = 60;

    private static AmPlay self;
    static AmPlay get(Context c) {
        if (self == null) self = new AmPlay(c.getApplicationContext());
        return self;
    }

    /** Obaly skladeb z knihovny: Apple Music je u nich přes MediaSession neposílá. */
    private static final Map<String, String> arts = new HashMap<>();
    private static final Map<String, String> cats = new HashMap<>();
    /** Katalogové číslo skladby puštěné z knihovny (kvůli textu písně); null = neznámé. */
    static String cat(String title, String artist) { return cats.get(title + "|" + artist); }
    static String art(String title, String artist) { return arts.get(title + "|" + artist); }

    private final Context ctx;
    private final Handler h = new Handler(Looper.getMainLooper());
    private String loaded;                       // playlist, který jsme pustili naposledy
    private Job job;

    private final android.content.SharedPreferences covers;      // aby obaly a čísla přežily restart aplikace

    private AmPlay(Context c) {
        ctx = c;
        covers = c.getSharedPreferences("obaly", 0);
        for (Map.Entry<String, ?> e : covers.getAll().entrySet()) {
            String[] v = String.valueOf(e.getValue()).split("\n", 2);
            if (!v[0].isEmpty()) arts.putIfAbsent(e.getKey(), v[0]);
            if (v.length > 1 && !v[1].isEmpty()) cats.putIfAbsent(e.getKey(), v[1]);
        }
    }

    private static final class Job {
        String uri, alt;
        AmLib.Item want;                         // null = od začátku / co pustí odkaz
        boolean prime;                           // první přehrání po startu Apple Music (viz PRIME)
        long t0, seenAt, sentAt, playingAt, jumpAt, okAt;
        String oldSig, jumpSig;
        int jumps, tries;
        boolean sent, altTried, started, aimed;        // aimed = poslední skok mířil na vybranou skladbu
    }

    /**
     * PRIME: první skladbu po svém startu (a po změně sítě) pustí Apple Music jen v AAC, od druhého nasazení bezztrátově.
     * Proto se poprvé nechá skladba rozehrát a hned se nasadí znovu. Platí pro jednu MediaSession a jednu podobu VPN.
     */
    private MediaSession.Token primed;
    private int primedVpn = -1;

    MediaController controller() {
        try {
            MediaSessionManager m = ctx.getSystemService(MediaSessionManager.class);
            for (MediaController c : m.getActiveSessions(new ComponentName(ctx, MediaListener.class)))
                if (PKG.equals(c.getPackageName())) return c;
        } catch (SecurityException e) { Log.w(TAG, "Knihovna: chybí přístup k oznámením"); }
        return null;
    }

    boolean busy() { return job != null; }

    /** Odkaz, který Apple Music umí pustit sám (album, skladba v albu, rádio). */
    void url(String url) {
        Job j = new Job();
        j.uri = url;
        loaded = null;
        start(j);
    }

    /** Playlist od vybrané skladby; want == null = od začátku. */
    void playlist(AmLib.Item p, List<AmLib.Item> tracks, AmLib.Item want) {
        if (tracks != null) {
            android.content.SharedPreferences.Editor ed = covers.edit();
            if (covers.getAll().size() > 5000) ed.clear();
            for (AmLib.Item t : tracks) {
                String a = t.art(600), k = t.title + "|" + t.sub;
                if (a != null) arts.put(k, a);
                if (!t.cat.isEmpty()) cats.put(k, t.cat);
                ed.putString(k, (a == null ? "" : a) + "\n" + t.cat);
            }
            ed.apply();
        }
        Job j = new Job();
        boolean own = p.id.startsWith("p.");
        j.uri = own ? "https://music.apple.com/library/playlist/" + p.id : "https://music.apple.com/cz/playlist/" + p.id;
        if (own && p.cat.startsWith("pl.")) j.alt = "https://music.apple.com/cz/playlist/" + p.cat;
        j.want = want;
        MediaController c = controller();
        if (c != null && want != null && p.id.equals(loaded) && !needPrime(c)) {          // už hraje → skočit hned
            MediaSession.QueueItem q = find(c.getQueue(), want);
            if (q != null) {
                stop();
                Log.i(TAG, "Knihovna: skok ve frontě na " + want.title);
                c.getTransportControls().skipToQueueItem(q.getQueueId());
                c.getTransportControls().play();
                j.sent = j.started = true;                                // jen dohlédnout, že opravdu hraje
                j.t0 = j.sentAt = j.jumpAt = SystemClock.elapsedRealtime();
                job = j;
                h.postDelayed(tick, STEP);
                return;
            }
        }
        loaded = p.id;
        start(j);
    }

    private boolean needPrime(MediaController c) {
        return !c.getSessionToken().equals(primed) || primedVpn != WifiVpn.generation;
    }

    /**
     * Načíst hrající skladbu znovu od stejného místa (nová volba Dolby Atmos platí až od dalšího načtení).
     * Skok na právě hranou položku nic nedělá → na další skladbu a hned zpátky.
     */
    void reload(Runnable done) {
        stop();
        MediaController c = controller();
        PlaybackState ps = c == null ? null : c.getPlaybackState();
        if (ps == null || ps.getState() != PlaybackState.STATE_PLAYING || c.getMetadata() == null) { done.run(); return; }
        long at = pos(ps), t0 = SystemClock.elapsedRealtime();
        String was = c.getMetadata().getString(MediaMetadata.METADATA_KEY_TITLE);
        c.getTransportControls().skipToNext();
        h.postDelayed(new Runnable() {
            private boolean back;
            private long sent;
            @Override public void run() {
                long now = SystemClock.elapsedRealtime();
                MediaController m = controller();
                if (job != null || m == null || now - t0 > 12_000) { done.run(); return; }       // mezitím se pustilo něco jiného
                PlaybackState p = m.getPlaybackState();
                MediaMetadata d = m.getMetadata();
                boolean same = d != null && was != null && was.equals(d.getString(MediaMetadata.METADATA_KEY_TITLE));
                boolean plays = p != null && p.getState() == PlaybackState.STATE_PLAYING;
                if (!back && !same && plays) {
                    back = true;
                    sent = now;
                    m.getTransportControls().skipToPrevious();
                } else if (back && same && plays && now - sent > 300 && p.getLastPositionUpdateTime() > sent) {
                    m.getTransportControls().seekTo(at);
                    Log.i(TAG, "Knihovna: znovu načteno za " + (now - t0) + " ms, od " + at / 1000 + " s");
                    done.run();
                    return;
                }
                h.postDelayed(this, STEP);
            }
        }, STEP);
    }

    /** Člověk mezitím zmáčkl jiné ovládání → nepřebíjet ho. */
    void cancel() { stop(); }

    private void stop() { job = null; h.removeCallbacks(tick); }

    private void start(Job j) {
        stop();
        job = j;
        j.t0 = SystemClock.elapsedRealtime();
        if (controller() == null) {                                       // Apple Music neběží → spustit a vrátit se
            wake();
            h.postDelayed(() -> { if (job == j && controller() == null) show(); }, 6000);
        }
        h.post(tick);
    }

    private ServiceConnection held;
    /** Spustí přehrávač Apple Music na pozadí (podrží jeho službu), bez probliknutí jejího okna. */
    void wake() {
        if (held != null || controller() != null) return;
        Log.i(TAG, "Knihovna: probouzím Apple Music na pozadí");
        held = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName n, IBinder b) { Log.i(TAG, "Knihovna: služba Apple Music běží, přehrávač " + (controller() != null)); }
            @Override public void onServiceDisconnected(ComponentName n) { sleep(); }
            @Override public void onNullBinding(ComponentName n) { Log.i(TAG, "Knihovna: služba Apple Music bez spojení"); }
        };
        try {
            if (!ctx.bindService(new Intent("android.media.browse.MediaBrowserService")
                    .setClassName(PKG, PKG + ".player.MediaPlaybackService"), held, Context.BIND_AUTO_CREATE)) sleep();
        } catch (RuntimeException e) { Log.w(TAG, "Knihovna: " + e); held = null; }
    }

    /** Pustí službu; hrající hudbu to nezastaví. */
    void sleep() {
        if (held != null) { try { ctx.unbindService(held); } catch (RuntimeException ignored) {} }
        held = null;
    }

    /** Záloha, když to na pozadí nejde: otevřít Apple Music a vrátit se. */
    private void show() {
        Log.i(TAG, "Knihovna: otevírám Apple Music");
        Intent i = ctx.getPackageManager().getLaunchIntentForPackage(PKG);
        if (i != null) ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        h.postDelayed(this::back, 2500);
    }

    private void back() {
        for (ActivityManager.AppTask t : ctx.getSystemService(ActivityManager.class).getAppTasks())
            if (t.getTaskInfo() != null && t.getTaskInfo().taskId == LibBase.task) { t.moveToFront(); return; }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            Job j = job;
            if (j == null) return;
            if (step(j)) stop();
            else h.postDelayed(this, STEP);
        }
    };

    /** true = hotovo (nebo konec s chybou). Skončí, až vybraná skladba opravdu hraje. */
    private boolean step(Job j) {
        long now = SystemClock.elapsedRealtime();
        MediaController c = controller();
        if (now - j.t0 > 45_000) return fail("Apple Music neodpovídá");
        if (c == null) return false;
        MediaController.TransportControls tc = c.getTransportControls();
        PlaybackState ps = c.getPlaybackState();
        MediaMetadata m = c.getMetadata();
        if (j.seenAt == 0) j.seenAt = now;
        if (!j.sent) {
            boolean fresh = now - j.t0 > 500;                             // Apple Music teprve startuje → obnoví starou frontu a zjistí síť (dřív dá jen AAC)
            if (fresh && !j.altTried && now - j.seenAt < 3000) return false;
            j.sent = true;
            j.sentAt = now;
            j.oldSig = sig(c);
            j.prime = needPrime(c);
            Log.i(TAG, "Knihovna: pouštím " + j.uri + (j.prime ? " (první po startu)" : ""));
            tc.playFromUri(Uri.parse(j.uri), new Bundle());
            return false;
        }
        boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
        String s = sig(c);
        if (!j.started) {
            boolean fresh = playing && now - j.sentAt > 1500 && ps.getLastPositionUpdateTime() > j.sentAt;
            if (s.equals(j.oldSig) && !fresh) {                           // odkaz ještě nenaskočil
                if (now - j.sentAt < 8000) return false;
                if (j.alt != null && !j.altTried) {
                    j.altTried = true;
                    j.uri = j.alt;
                    j.sent = false;
                    return false;
                }
                loaded = null;
                return fail("Apple Music to nepustila");
            }
            j.started = true;
        }
        if (j.prime) {                                                    // počkat, až první nasazení opravdu hraje
            if (!playing || pos(ps) < 300) { j.playingAt = 0; return false; }
            if (j.playingAt == 0) j.playingAt = now;
            if (now - j.playingAt < 500) return false;
            j.prime = false;
            primed = c.getSessionToken();
            primedVpn = WifiVpn.generation;
            if (j.want == null) {                                         // skok na právě hranou položku ji znovu nenačte → celý odkaz znovu
                Log.i(TAG, "Knihovna: podruhé, už bezztrátově (" + (now - j.t0) + " ms)");
                tc.playFromUri(Uri.parse(j.uri), new Bundle());
                return done(tc, j);
            }
            List<MediaSession.QueueItem> q = c.getQueue();
            MediaSession.QueueItem hit = find(q, j.want);
            if (hit != null && hit.getQueueId() == ps.getActiveQueueItemId()) {     // vybraná je zrovna ta první
                j.started = false;
                j.oldSig = s;
                j.sentAt = now;
                tc.playFromUri(Uri.parse(j.uri), new Bundle());
                return false;
            }
            if (hit != null) return jump(tc, j, hit, s, now);
        }
        if (j.want == null) return done(tc, j);
        if (isPlaying(m, j.want)) {                                       // chvíli počkat, jestli ji Apple Music nepřepíše
            if (j.okAt == 0) j.okAt = now;
            return now - j.okAt > 2500 && done(tc, j);
        }
        j.okAt = 0;
        if (j.jumpAt != 0 && now - j.jumpAt < (j.aimed ? 1500 : s.equals(j.jumpSig) ? 2500 : 250)) return false;
        List<MediaSession.QueueItem> q = c.getQueue();
        if (q == null || q.isEmpty()) return false;
        MediaSession.QueueItem hit = find(q, j.want);
        if (hit == null && (s.equals(j.jumpSig) || ++j.tries > 40)) {
            if (now - j.jumpAt < 2500) return false;                      // okno fronty se už neposouvá = dál Apple Music nenačetla
            Log.i(TAG, "Knihovna: fronta končí (" + q.size() + "), skladba v ní není");
            if (j.alt != null && !j.altTried) {
                j.altTried = true;
                j.uri = j.alt;
                j.sent = j.started = false;
                j.jumpAt = 0;
                j.jumpSig = null;
                return false;
            }
            return single(j);
        }
        return jump(tc, j, hit != null ? hit : q.get(q.size() - 1), s, now);
    }

    /** Skladba za hranicí, kterou Apple Music z playlistu načte → pustit aspoň přesně ji (dál pokračuje její album). */
    private boolean single(Job j) {
        loaded = null;
        if (j.want.url.isEmpty()) return fail("Skladba není v Apple Music dostupná: " + j.want.title);
        AmLib.Item w = j.want;
        h.post(() -> url(w.url));
        return true;
    }

    private boolean jump(MediaController.TransportControls tc, Job j, MediaSession.QueueItem to, String sig, long now) {
        j.jumps++;
        j.jumpAt = now;
        j.jumpSig = sig;
        j.aimed = j.want != null && eq(to.getDescription().getTitle(), j.want.title);
        Log.i(TAG, "Knihovna: skok " + j.jumps + " na " + to.getDescription().getTitle() + " [" + sig.split("/")[0] + "] (" + (now - j.t0) + " ms)");
        tc.skipToQueueItem(to.getQueueId());
        return false;
    }

    private static long pos(PlaybackState ps) {
        return ps.getPosition() + SystemClock.elapsedRealtime() - ps.getLastPositionUpdateTime();
    }

    private static MediaSession.QueueItem active(List<MediaSession.QueueItem> q, PlaybackState ps) {
        if (q != null) for (MediaSession.QueueItem i : q) if (i.getQueueId() == ps.getActiveQueueItemId()) return i;
        return null;
    }

    private boolean done(MediaController.TransportControls tc, Job j) {
        Log.i(TAG, "Knihovna: hraje za " + (SystemClock.elapsedRealtime() - j.t0) + " ms, skoků " + j.jumps);
        return true;
    }

    private boolean fail(String msg) {
        Log.w(TAG, "Knihovna: " + msg);
        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
        return true;
    }

    private static String sig(MediaController c) {
        List<MediaSession.QueueItem> q = c.getQueue();
        if (q == null || q.isEmpty()) return "";
        MediaSession.QueueItem a = q.get(0), b = q.get(q.size() - 1);
        return q.size() + "/" + a.getQueueId() + "/" + a.getDescription().getTitle() + "/" + b.getQueueId() + "/" + b.getDescription().getTitle();
    }

    private static MediaSession.QueueItem find(List<MediaSession.QueueItem> q, AmLib.Item w) {
        if (q == null) return null;
        for (MediaSession.QueueItem i : q) {
            String id = i.getDescription().getMediaId();
            if (id != null && !id.isEmpty() && (id.equals(w.cat) || id.equals(w.id))) return i;
        }
        for (MediaSession.QueueItem i : q)
            if (eq(i.getDescription().getTitle(), w.title) && eq(i.getDescription().getSubtitle(), w.sub)) return i;
        for (MediaSession.QueueItem i : q) if (eq(i.getDescription().getTitle(), w.title)) return i;
        return null;
    }

    private static boolean eq(CharSequence a, String b) { return a != null && a.toString().trim().equalsIgnoreCase(b.trim()); }

    /** Hraje právě tahle skladba? (červené označení v seznamu) */
    static boolean isPlaying(MediaMetadata m, AmLib.Item t) {
        if (m == null) return false;
        String id = m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        if (id != null && !id.isEmpty() && (id.equals(t.cat) || id.equals(t.id))) return true;
        return eq(m.getString(MediaMetadata.METADATA_KEY_TITLE), t.title) && eq(m.getString(MediaMetadata.METADATA_KEY_ARTIST), t.sub);
    }
}
