package home.ovladac.tv;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Kvalita právě hrané skladby z logu přehrávače Apple Music (tag SVAudioRendererNative).
 * Apple Music ji nikde jinde nezveřejní; při každém spuštění dekodéru zapíše:
 *   Initialize ALAC | Initialize AAC
 *   audioFormat Format:… SampleRate:44100 NumberOfChannels:2 BitsPerChannel:16 …
 *   inputFormat: FormatID:1634492771 SampleRate:48000 … ChannelsPerFrame:2 … FormatFlags: 3 …
 * U ALAC FormatFlags = hloubka zdroje (1 = 16, 2 = 20, 3 = 24, 4 = 32 bit).
 * Potřebuje READ_LOGS (adb shell pm grant home.ovladac.tv android.permission.READ_LOGS). Android 14 se navíc
 * při připojení čtečky zeptá „Povolit přístup ke všem protokolům?“ (jen když je aplikace vpředu) → čtečka běží
 * jedna na celý proces a nekončí s obrazovkou, takže se ptá jen jednou po startu TV / aplikace.
 */
final class AudioQuality {
    private static final String TAG = "OvladacTV";
    private static final String SRC = "SVAudioRendererNative";

    static final class Fmt {
        long wall;          // čas spuštění dekodéru (ms, System.currentTimeMillis)
        String codec;       // ALAC | AAC
        int rate, bits, ch;

        boolean lossless() { return "ALAC".equals(codec); }

        String label() {
            StringBuilder b = new StringBuilder();
            if (lossless()) b.append(rate > 48000 ? "HI-RES BEZZTRÁTOVÉ" : "BEZZTRÁTOVÉ").append("  ·  ");
            b.append(codec);
            if (lossless() && bits > 0) b.append(' ').append(bits).append(" bit");
            if (rate > 0) b.append(lossless() && bits > 0 ? " / " : " ").append(khz(rate));
            if (ch > 2) b.append("  ·  ").append(ch).append(" kan.");
            return b.toString();
        }
    }

    private static final Pattern LINE = Pattern.compile("^\\s*(\\d+)\\.(\\d{3})\\d*\\s+\\d+\\s+\\d+\\s+[VDIWEF]\\s+" + SRC + "\\s*:\\s?(.*)$");
    private static final Pattern INIT = Pattern.compile("^Initialize (\\w+)");
    private static final Pattern AUDIO = Pattern.compile("^audioFormat .*SampleRate:(\\d+) NumberOfChannels:(\\d+) BitsPerChannel:(\\d+)");
    private static final Pattern INPUT = Pattern.compile("^inputFormat: .*SampleRate:(\\d+) .*ChannelsPerFrame:(\\d+) .*FormatFlags: (\\d+)");

    private static AudioQuality inst;

    static synchronized AudioQuality get() {
        if (inst == null) inst = new AudioQuality();
        return inst;
    }

    private final List<Fmt> events = new ArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Runnable listener;
    private final Runnable onChange = () -> { Runnable l = listener; if (l != null) l.run(); };
    private Process proc;
    private Thread reader;

    private AudioQuality() {}

    /** Kdo chce vědět o nové kvalitě (hlavní vlákno); null = nikdo. */
    void setListener(Runnable l) { listener = l; }

    /** Spustit čtečku, neběží-li (log od času sinceWall dál). Nezastavuje se – viz výše. */
    synchronized void ensureRunning(long sinceWall) {
        if (proc != null && reader != null && reader.isAlive()) return;
        String since = String.format(Locale.ROOT, "%d.000", Math.max(0, sinceWall / 1000));
        try {
            proc = new ProcessBuilder("logcat", "-v", "epoch", "-T", since, "-s", SRC + ":D")
                    .redirectErrorStream(true).start();
        } catch (Exception e) {
            Log.w(TAG, "Hudba: kvalita – logcat nejde spustit: " + e);
            return;
        }
        final Process p = proc;
        reader = new Thread(() -> read(p), "hudba-kvalita");
        reader.setDaemon(true);
        reader.start();
    }

    private void read(Process p) {
        int n = 0, mine = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            Fmt cur = null;
            for (String line; (line = r.readLine()) != null; ) {
                n++;
                Matcher m = LINE.matcher(line);
                if (!m.find()) continue;
                if (mine++ == 0) Log.i(TAG, "Hudba: kvalita – log přehrávače čtu");
                long wall = Long.parseLong(m.group(1)) * 1000 + Long.parseLong(m.group(2));
                String msg = m.group(3).trim();
                Matcher x;
                if ((x = INIT.matcher(msg)).find()) {
                    cur = new Fmt();
                    cur.wall = wall;
                    cur.codec = x.group(1).toUpperCase(Locale.ROOT);
                    synchronized (events) {
                        events.add(cur);
                        if (events.size() > 50) events.remove(0);
                    }
                } else if (cur != null && (x = AUDIO.matcher(msg)).find()) {
                    cur.rate = Integer.parseInt(x.group(1));
                    cur.ch = Integer.parseInt(x.group(2));
                    cur.bits = Math.max(cur.bits, Integer.parseInt(x.group(3)));
                } else if (cur != null && (x = INPUT.matcher(msg)).find()) {
                    if (cur.rate == 0) cur.rate = Integer.parseInt(x.group(1));
                    if (cur.ch == 0) cur.ch = Integer.parseInt(x.group(2));
                    if (cur.lossless()) {
                        int f = Integer.parseInt(x.group(3));
                        int b = f == 1 ? 16 : f == 2 ? 20 : f == 3 ? 24 : f == 4 ? 32 : 0;
                        if (b > 0) cur.bits = b;
                    }
                } else continue;
                main.removeCallbacks(onChange);
                main.postDelayed(onChange, 150);
            }
        } catch (Exception e) {
            Log.w(TAG, "Hudba: kvalita – čtení logu: " + e);
        }
        Log.i(TAG, "Hudba: kvalita – logcat skončil (" + n + " řádků, " + mine + " z přehrávače)");
        synchronized (this) { if (proc == p) proc = null; }
    }

    /** Formát skladby, která začala hrát v čase trackStart: poslední dekodér spuštěný nejpozději 8 s po začátku
     *  (Apple Music u plynulého přechodu spouští dekodér další skladby předem → ten se nepočítá). */
    Fmt forTrack(long trackStart) {
        synchronized (events) {
            for (int i = events.size() - 1; i >= 0; i--) {
                Fmt f = events.get(i);
                if (f.wall <= trackStart + 8000 && f.wall >= trackStart - 5 * 60_000) return f;
            }
        }
        return null;
    }

    private static String khz(int hz) {
        if (hz % 1000 == 0) return hz / 1000 + " kHz";
        return String.format(new Locale("cs"), "%.1f kHz", hz / 1000f);
    }
}
