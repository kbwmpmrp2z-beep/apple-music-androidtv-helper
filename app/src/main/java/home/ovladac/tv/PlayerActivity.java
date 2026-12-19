package home.ovladac.tv;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Hudba: TV obrazovka pro Apple Music. Hraje dál aplikace Apple Music (bezztrátově, Atmos, VPN beze změny);
 * tady je jen ovládání přes její MediaSession – okamžité, normální fokus šipkami, bez čtení obrazovky.
 * Knihovnu Apple Music cizím aplikacím nepůjčí (MediaBrowser odmítá) → výběr hudby hledáním (hlas / klávesnice).
 * Potřebuje přístup k oznámením: adb shell cmd notification allow_listener home.ovladac.tv/.MediaListener
 */
public class PlayerActivity extends Activity {
    static final String TAG = NavService.TAG;
    static final String PKG = "com.apple.android.music";
    static final int RED = 0xFFFA2D48;
    static final String ACTION_PLAY = "home.ovladac.tv.PLAY";
    private static final long SEEK_STEP = 10_000;

    private final Handler h = new Handler(Looper.getMainLooper());
    private Images images;
    private MediaSessionManager msm;
    private ComponentName listener;
    private MediaController mc;
    private Resources amRes;               // ikony vlastních akcí jsou v balíčku Apple Music
    private float unit;                    // 1 jednotka návrhu = výška obrazovky / 540

    private ImageView art;
    private TextView title, sub, status, posText, durText, queueLabel, recentLabel;
    private SeekView seek;
    private IconBtn playBtn;
    private LinearLayout customRow, queueRow, recentRow;
    private HorizontalScrollView queueScroll, recentScroll;
    private View root;

    private PlaybackState state;
    private long duration;
    private String artUrl;
    private String customSig = "";
    private List<MediaSession.QueueItem> queue = new ArrayList<>();
    private long activeQid = -1;
    private long seekTarget = -1;
    private boolean awaitingSeek;
    private String pendingUrl, pendingTitle;
    private TextView quality;                    // kvalita z logu Apple Music (ALAC 24 bit / 48 kHz …)
    private final AudioQuality aq = AudioQuality.get();
    private String trackKey;
    private long trackStart;     // přehrát odkaz, až bude relace Apple Music

    // ---------------------------------------------------------------- životní cyklus

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        unit = getResources().getDisplayMetrics().heightPixels / 540f;
        images = new Images();
        msm = getSystemService(MediaSessionManager.class);
        listener = new ComponentName(this, MediaListener.class);
        try { amRes = getPackageManager().getResourcesForApplication(PKG); } catch (Exception ignored) {}
        setContentView(build());
        renderRecent();
        playBtn.requestFocus();
        takeIntent(getIntent());
    }

    /** Výsledek hledání → přehrát odkaz music.apple.com (playFromUri). */
    private void takeIntent(Intent i) {
        if (i == null) return;
        String u = ACTION_PLAY.equals(i.getAction()) ? i.getStringExtra("url")
                : Intent.ACTION_VIEW.equals(i.getAction()) ? i.getDataString() : null;
        if (u == null) return;
        pendingUrl = u;
        pendingTitle = i.getStringExtra("title");
        runPending();
    }

    private void runPending() {
        if (pendingUrl == null) return;
        String u = pendingUrl;
        pendingUrl = null;
        AmPlay.get(this).url(u);                          // probudí Apple Music a ohlídá bezztrátový zvuk
        playBtn.requestFocus();
    }

    @Override protected void onStart() {
        super.onStart();
        try {
            msm.addOnActiveSessionsChangedListener(sessionsChanged, listener, h);
        } catch (SecurityException e) {
            Log.w(TAG, "Hudba: chybí přístup k oznámením");
        }
        pickSession();
        runPending();
        aq.setListener(this::showQuality);
        aq.ensureRunning(System.currentTimeMillis() - 30 * 60_000);
        h.post(tick);
    }

    @Override protected void onStop() {
        super.onStop();
        h.removeCallbacks(tick);
        aq.setListener(null);
        try { msm.removeOnActiveSessionsChangedListener(sessionsChanged); } catch (Exception ignored) {}
        setController(null, false);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        images.shutdown();
    }

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged = l -> pickSession();

    private void pickSession() {
        MediaController found = null;
        try {
            for (MediaController c : msm.getActiveSessions(listener)) {
                if (PKG.equals(c.getPackageName())) { found = c; break; }
            }
        } catch (SecurityException e) {
            setController(null, true);
            status.setText("Chybí přístup k oznámením – adb shell cmd notification allow_listener home.ovladac.tv/.MediaListener");
            return;
        }
        if (found != null && mc != null && found.getSessionToken().equals(mc.getSessionToken())) return;
        setController(found, true);
    }

    private void setController(MediaController c, boolean render) {
        if (mc != null) mc.unregisterCallback(cb);
        mc = c;
        if (!render) return;
        if (mc == null) {
            state = null;
            showMeta(null);
            showState(null);
            showQueue(null);
            return;
        }
        mc.registerCallback(cb, h);
        trackKey = null;                              // začátek skladby dopočítat z pozice (otevřeno uprostřed)
        showState(mc.getPlaybackState());
        showMeta(mc.getMetadata());
        showQueue(mc.getQueue());
    }

    private final MediaController.Callback cb = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState s) { showState(s); }
        @Override public void onMetadataChanged(MediaMetadata m) { showMeta(m); }
        @Override public void onQueueChanged(List<MediaSession.QueueItem> q) { showQueue(q); }
        @Override public void onSessionDestroyed() { setController(null, true); }
    };

    // ---------------------------------------------------------------- vzhled

    private int px(float v) { return Math.round(v * unit); }

    private TextView text(float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        t.setIncludeFontPadding(false);
        return t;
    }

    private static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setClipChildren(false);
        l.setClipToPadding(false);
        return l;
    }

    private View build() {
        FrameLayout frame = new FrameLayout(this);
        root = frame;
        setBackground(0xFF3A1018);
        frame.setClipChildren(false);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setPadding(px(40), px(26), px(40), px(14));
        frame.addView(col, new FrameLayout.LayoutParams(-1, -1));

        // --- horní část: obal + informace + přehrávání
        LinearLayout top = row(this);
        top.setGravity(Gravity.TOP);
        col.addView(top, new LinearLayout.LayoutParams(-1, px(200)));

        art = new ImageView(this);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackgroundColor(0x22FFFFFF);
        art.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), px(8)); }
        });
        art.setClipToOutline(true);
        art.setElevation(px(6));
        top.addView(art, new LinearLayout.LayoutParams(px(200), px(200)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setClipChildren(false);
        info.setClipToPadding(false);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, -1, 1);
        ilp.leftMargin = px(32);
        top.addView(info, ilp);

        LinearLayout headRow = row(this);
        TextView head = text(12, RED, true);
        head.setText("APPLE MUSIC");
        head.setLetterSpacing(0.12f);
        headRow.addView(head);
        quality = text(11, 0xE6FFFFFF, true);
        quality.setLetterSpacing(0.08f);
        quality.setSingleLine(true);
        quality.setPadding(px(8), px(2), px(8), px(2));
        GradientDrawable qbg = new GradientDrawable();
        qbg.setCornerRadius(px(4));
        qbg.setStroke(Math.max(1, px(1)), 0x80FFFFFF);
        quality.setBackground(qbg);
        quality.setVisibility(View.GONE);
        LinearLayout.LayoutParams qlp0 = new LinearLayout.LayoutParams(-2, -2);
        qlp0.leftMargin = px(12);
        headRow.addView(quality, qlp0);
        status = text(12, 0x99FFFFFF, true);
        status.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(-2, -2);
        stlp.leftMargin = px(12);
        headRow.addView(status, stlp);
        info.addView(headRow);

        title = text(26, Color.WHITE, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setLineSpacing(0, 1.05f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = px(8);
        info.addView(title, tlp);

        sub = text(16, 0xC8FFFFFF, false);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = px(6);
        info.addView(sub, slp);

        info.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));

        LinearLayout seekRow = row(this);
        posText = text(13, 0xB3FFFFFF, false);
        durText = text(13, 0xB3FFFFFF, false);
        posText.setText("0:00");
        durText.setText("0:00");
        seek = new SeekView(this);
        seekRow.addView(posText, new LinearLayout.LayoutParams(px(44), -2));
        LinearLayout.LayoutParams sk = new LinearLayout.LayoutParams(0, px(26), 1);
        sk.leftMargin = px(6);
        sk.rightMargin = px(10);
        seekRow.addView(seek, sk);
        seekRow.addView(durText);
        info.addView(seekRow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout ctrl = row(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.topMargin = px(8);
        info.addView(ctrl, clp);
        addBtn(ctrl, new IconBtn(this, new Icons(Icons.BACK10), "−10 s", px(42)), () -> seekBy(-SEEK_STEP), 0);
        addBtn(ctrl, new IconBtn(this, new Icons(Icons.PREV), "Předchozí", px(46)), this::prev, px(14));
        playBtn = new IconBtn(this, new Icons(Icons.PLAY), "Přehrát / pauza", px(56));
        addBtn(ctrl, playBtn, this::togglePlay, px(14));
        addBtn(ctrl, new IconBtn(this, new Icons(Icons.NEXT), "Další", px(46)), this::next, px(14));
        addBtn(ctrl, new IconBtn(this, new Icons(Icons.FWD10), "+10 s", px(42)), () -> seekBy(SEEK_STEP), px(14));

        // --- řada akcí: vlastní akce Apple Music + hledání + přechod do aplikace
        LinearLayout actions = row(this);
        actions.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.topMargin = px(14);
        col.addView(actions, alp);
        customRow = row(this);
        actions.addView(customRow);
        View sep = new View(this);
        sep.setBackgroundColor(0x33FFFFFF);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(px(1), px(30));
        sp.topMargin = px(5);
        sp.leftMargin = px(8);
        sp.rightMargin = px(8);
        actions.addView(sep, sp);
        addBtn(actions, labeled(new Icons(Icons.LIBRARY), "Knihovna"), () -> startActivity(new Intent(this, LibraryActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)), 0);
        addBtn(actions, labeled(new Icons(Icons.MIC), "Hledat hlasem"), () -> Search.voice(this), 0);
        addBtn(actions, labeled(new Icons(Icons.KEYBOARD), "Napsat hledání"), () -> Search.keyboard(this, this::openSearch), 0);
        addBtn(actions, labeled(new Icons(Icons.NOTE), "Apple Music"), this::openAppleMusic, 0);

        // --- fronta
        queueLabel = text(14, 0xB3FFFFFF, true);
        queueLabel.setText("Další v pořadí");
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(-2, -2);
        qlp.topMargin = px(8);
        col.addView(queueLabel, qlp);
        queueScroll = new HorizontalScrollView(this);
        queueScroll.setHorizontalScrollBarEnabled(false);
        queueScroll.setClipToPadding(false);
        queueScroll.setClipChildren(false);
        queueScroll.setPadding(px(4), px(6), px(40), px(4));
        queueScroll.setFocusable(false);
        queueRow = row(this);
        queueRow.setGravity(Gravity.TOP);
        queueScroll.addView(queueRow);
        col.addView(queueScroll, new LinearLayout.LayoutParams(-1, px(128)));

        // --- nedávná hledání
        recentLabel = text(14, 0xB3FFFFFF, true);
        recentLabel.setText("Hledat znovu   (podržet OK = smazat)");
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, -2);
        rlp.topMargin = px(6);
        col.addView(recentLabel, rlp);
        recentScroll = new HorizontalScrollView(this);
        recentScroll.setHorizontalScrollBarEnabled(false);
        recentScroll.setClipToPadding(false);
        recentScroll.setClipChildren(false);
        recentScroll.setPadding(px(4), px(6), px(40), px(4));
        recentScroll.setFocusable(false);
        recentRow = row(this);
        recentScroll.addView(recentRow);
        col.addView(recentScroll, new LinearLayout.LayoutParams(-1, -2));
        return frame;
    }

    private void addBtn(LinearLayout parent, IconBtn b, Runnable click, int leftMargin) {
        b.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(b.w, b.heightPx());
        lp.leftMargin = leftMargin;
        parent.addView(b, lp);
    }

    /** Tlačítko řady akcí: kruh 40 + popisek pod ním. */
    private IconBtn labeled(android.graphics.drawable.Drawable icon, String label) {
        return new IconBtn(this, icon, label, px(40), px(11), px(84));
    }

    private void setBackground(int base) {
        float[] hsv = new float[3];
        Color.colorToHSV(base, hsv);
        hsv[2] = Math.min(hsv[2], 0.42f);
        hsv[1] = Math.min(hsv[1], 0.75f);
        int top = Color.HSVToColor(hsv);
        hsv[2] *= 0.35f;
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{top, Color.HSVToColor(hsv), 0xFF060607}));
    }

    // ---------------------------------------------------------------- data z MediaSession

    private void showMeta(MediaMetadata m) {
        String key = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        if (key == null && m != null) key = m.getString(MediaMetadata.METADATA_KEY_TITLE);
        if (key != null && !key.equals(trackKey)) {
            // nová skladba: hraje-li Hudba už předtím, začala teď; jinak z pozice
            trackStart = trackKey == null ? System.currentTimeMillis() - position() : System.currentTimeMillis();
            trackKey = key;
            showQuality();
        }
        if (m == null) {
            title.setText(mc == null ? "Apple Music teď nehraje" : "");
            sub.setText(mc == null ? "▶ pokračovat v posledním přehrávání, nebo vyhledat hudbu" : "");
            duration = 0;
            artUrl = null;
            art.setImageBitmap(null);
            return;
        }
        title.setText(m.getString(MediaMetadata.METADATA_KEY_TITLE));
        String artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        String album = m.getString(MediaMetadata.METADATA_KEY_ALBUM);
        sub.setText(TextUtils.isEmpty(album) ? artist : artist + "  ·  " + album);
        duration = m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        durText.setText(time(duration));
        String url = m.getString(MediaMetadata.METADATA_KEY_ART_URI);
        if (url == null) url = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
        String own = AmPlay.art(m.getString(MediaMetadata.METADATA_KEY_TITLE), artist);      // z knihovny Apple Music obal neposílá
        if (own != null) url = own;
        url = Images.sized(url, 600);
        if (url != null && !url.startsWith("http")) url = null;
        if (url != null && url.equals(artUrl)) return;
        artUrl = url;
        Bitmap inline = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (inline != null) showArt(inline);
        final String want = url;
        if (url != null) images.load(url, bm -> { if (bm != null && want.equals(artUrl)) showArt(bm); });
    }

    private void showQuality() {
        AudioQuality.Fmt f = trackKey == null ? null : aq.forTrack(trackStart);
        if (f == null || f.codec == null) {
            quality.setVisibility(View.GONE);
            return;
        }
        quality.setText(f.label());
        quality.setVisibility(View.VISIBLE);
    }

    private void showArt(Bitmap bm) {
        art.setImageBitmap(bm);
        int avg = Bitmap.createScaledBitmap(bm, 1, 1, true).getPixel(0, 0);
        setBackground(avg);
    }

    private void showState(PlaybackState s) {
        state = s;
        if (awaitingSeek) { awaitingSeek = false; seekTarget = -1; }
        boolean playing = s != null && (s.getState() == PlaybackState.STATE_PLAYING
                || s.getState() == PlaybackState.STATE_BUFFERING || s.getState() == PlaybackState.STATE_CONNECTING);
        playBtn.setIcon(new Icons(playing ? Icons.PAUSE : Icons.PLAY));
        String st = "";
        if (s != null && s.getState() == PlaybackState.STATE_BUFFERING) st = "·  NAČÍTÁNÍ";
        else if (s != null && s.getState() == PlaybackState.STATE_ERROR && s.getErrorMessage() != null) st = "·  " + s.getErrorMessage();
        else if (s != null && s.getState() == PlaybackState.STATE_PAUSED) st = "·  POZASTAVENO";
        status.setText(st);
        showCustom(s == null ? null : s.getCustomActions());
        long q = s == null ? -1 : s.getActiveQueueItemId();
        if (q != activeQid) { activeQid = q; markActive(); }
        updatePos();
    }

    /** Vlastní akce Apple Music (oblíbené, zamíchat, opakovat, …) – názvy i ikony mění podle stavu. */
    private void showCustom(List<PlaybackState.CustomAction> list) {
        if (list == null) list = new ArrayList<>();
        StringBuilder sig = new StringBuilder();
        for (PlaybackState.CustomAction a : list) sig.append(a.getAction()).append('|').append(a.getName()).append('|').append(a.getIcon()).append(';');
        if (sig.toString().equals(customSig)) return;
        customSig = sig.toString();
        int focused = -1;
        for (int i = 0; i < customRow.getChildCount(); i++) if (customRow.getChildAt(i).hasFocus()) focused = i;
        if (customRow.getChildCount() == list.size()) {          // jen změna stavu → přepsat na místě, fokus zůstane
            for (int i = 0; i < list.size(); i++) bindCustom((IconBtn) customRow.getChildAt(i), list.get(i));
            return;
        }
        customRow.removeAllViews();
        for (int i = 0; i < list.size(); i++) {
            IconBtn b = labeled(null, "");
            bindCustom(b, list.get(i));
            customRow.addView(b, new LinearLayout.LayoutParams(b.w, b.heightPx()));
        }
        if (focused >= 0 && customRow.getChildCount() > 0) customRow.getChildAt(Math.min(focused, customRow.getChildCount() - 1)).requestFocus();
    }

    private void bindCustom(IconBtn b, PlaybackState.CustomAction a) {
        Drawable d = null;
        try { if (amRes != null && a.getIcon() != 0) d = amRes.getDrawable(a.getIcon(), null); } catch (Exception ignored) {}
        b.setIcon(d != null ? d.mutate() : new Icons(Icons.NOTE));
        b.setLabel(shortLabel(a));
        b.setOnClickListener(v -> {
            if (mc == null) return;
            if (a.getAction().endsWith(".CREATE_STATION") && createStation()) return;
            mc.getTransportControls().sendCustomAction(a, new Bundle());
            Toast.makeText(this, a.getName(), Toast.LENGTH_SHORT).show();
        });
    }

    /** Rádio ze skladby: akce CREATE_STATION Apple Music cizí aplikaci nic neudělá → stanice skladby odkazem
     *  music.apple.com/…/station/…/ra.<id skladby> (id = METADATA_KEY_MEDIA_ID, katalogové číslo). */
    private boolean createStation() {
        MediaMetadata m = mc.getMetadata();
        String id = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        if (id == null || !id.matches("\\d+")) return false;
        String t = m.getString(MediaMetadata.METADATA_KEY_TITLE);
        Toast.makeText(this, "Rádio podle skladby: " + t, Toast.LENGTH_SHORT).show();
        Log.i(TAG, "Hudba: rádio ze skladby " + id);
        AmPlay.get(this).url(AmWeb.stationUrl("ra." + id));
        return true;
    }

    /** Krátké popisky pod ikony (názvy Apple Music jsou dlouhé); celý název ukáže toast po stisku. */
    private static String shortLabel(PlaybackState.CustomAction a) {
        String id = a.getAction(), n = a.getName().toString(), low = n.toLowerCase();
        if (id.endsWith(".FAVORITE")) return low.contains("odebrat") || low.contains("zrušit") || low.contains("remove") ? "Oblíbená ✓" : "Oblíbit";
        if (id.endsWith("CONTINUOUS_PLAYBACK")) return "Hrát dál";
        if (id.endsWith(".ADD_TO_LIBRARY")) return low.contains("odebrat") || low.contains("remove") ? "V knihovně ✓" : "Do knihovny";
        if (id.endsWith(".CREATE_STATION")) return "Vytvořit rádio";
        if (id.endsWith(".SHUFFLE")) return n.length() <= 14 ? n : "Zamíchat";
        if (id.endsWith(".REPEAT")) return n.length() <= 14 ? n : "Opakovat";
        return n;
    }

    private void showQueue(List<MediaSession.QueueItem> q) {
        boolean hadFocus = queueRow.hasFocus();
        long focusedQid = -1;
        if (hadFocus) for (int i = 0; i < queueRow.getChildCount(); i++) {
            View c = queueRow.getChildAt(i);
            if (c.hasFocus()) focusedQid = (Long) c.getTag();
        }
        queue = q == null ? new ArrayList<>() : new ArrayList<>(q);
        queueRow.removeAllViews();
        boolean any = !queue.isEmpty();
        queueLabel.setVisibility(any ? View.VISIBLE : View.INVISIBLE);
        queueScroll.setVisibility(any ? View.VISIBLE : View.INVISIBLE);
        for (int i = 0; i < queue.size(); i++) queueRow.addView(card(queue.get(i), i));
        markActive();
        if (hadFocus) {
            for (int i = 0; i < queueRow.getChildCount(); i++) {
                if (((Long) queueRow.getChildAt(i).getTag()) == focusedQid) { queueRow.getChildAt(i).requestFocus(); return; }
            }
            playBtn.requestFocus();
        }
    }

    private View card(MediaSession.QueueItem item, int index) {
        int size = px(80);
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setFocusable(true);
        c.setClickable(true);
        c.setTag(item.getQueueId());
        c.setPadding(px(4), px(4), px(4), px(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(8));
        bg.setColor(0x00000000);
        c.setBackground(bg);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0x22FFFFFF);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), px(5)); }
        });
        iv.setClipToOutline(true);
        c.addView(iv, new LinearLayout.LayoutParams(size, size));
        TextView t = text(12, Color.WHITE, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setText(item.getDescription().getTitle());
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(size, -2);
        tl.topMargin = px(5);
        c.addView(t, tl);
        TextView a = text(11, 0xA6FFFFFF, false);
        a.setSingleLine(true);
        a.setEllipsize(TextUtils.TruncateAt.END);
        a.setText(item.getDescription().getSubtitle());
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(size, -2);
        al.topMargin = px(2);
        c.addView(a, al);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = px(8);
        c.setLayoutParams(lp);

        String own = AmPlay.art(String.valueOf(item.getDescription().getTitle()), String.valueOf(item.getDescription().getSubtitle()));
        final String url = Images.sized(own != null ? own : item.getDescription().getIconUri() == null ? null
                : item.getDescription().getIconUri().toString(), 200);
        Runnable loadArt = () -> {
            if (iv.getDrawable() != null || url == null) return;
            images.load(url, bm -> { if (bm != null) iv.setImageBitmap(bm); });
        };
        c.setTag(R_LOAD, loadArt);
        c.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? 0x33FFFFFF : 0x00000000);
            bg.setStroke(has ? px(2) : 0, Color.WHITE);
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(120).start();
            if (has) loadAround(index);
        });
        c.setOnClickListener(v -> {
            if (mc == null) return;
            if (item.getQueueId() == activeQid) togglePlay();
            else mc.getTransportControls().skipToQueueItem(item.getQueueId());
        });
        return c;
    }

    private static final int R_LOAD = R.id.load_art;

    /** Obaly fronty se stahují jen kolem toho, co je vidět. */
    private void loadAround(int index) {
        for (int i = Math.max(0, index - 2); i < Math.min(queueRow.getChildCount(), index + 12); i++) {
            Object r = queueRow.getChildAt(i).getTag(R_LOAD);
            if (r instanceof Runnable) ((Runnable) r).run();
        }
    }

    /** Hrající skladba: červený název, fronta odroluje tak, aby byla vlevo. */
    private void markActive() {
        int idx = -1;
        for (int i = 0; i < queueRow.getChildCount(); i++) {
            LinearLayout c = (LinearLayout) queueRow.getChildAt(i);
            boolean active = ((Long) c.getTag()) == activeQid;
            ((TextView) c.getChildAt(1)).setTextColor(active ? RED : Color.WHITE);
            if (active) idx = i;
        }
        final int start = Math.max(0, idx);
        loadAround(start);
        if (!queueRow.hasFocus() && queueRow.getChildCount() > 0) {
            queueScroll.post(() -> {
                if (start < queueRow.getChildCount()) queueScroll.smoothScrollTo(queueRow.getChildAt(start).getLeft(), 0);
            });
        }
    }

    // ---------------------------------------------------------------- pozice a posun

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updatePos();
            h.postDelayed(this, 500);
        }
    };

    private long position() {
        if (state == null) return 0;
        long p = state.getPosition();
        if (state.getState() == PlaybackState.STATE_PLAYING && state.getLastPositionUpdateTime() > 0) {
            p += (long) ((SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
        }
        return duration > 0 ? Math.min(p, duration) : p;
    }

    private void updatePos() {
        long p = seekTarget >= 0 ? seekTarget : position();
        posText.setText(time(p));
        seek.set(duration > 0 ? (float) p / duration : 0f);
    }

    private final Runnable doSeek = () -> {
        if (mc != null && seekTarget >= 0) {
            mc.getTransportControls().seekTo(seekTarget);
            awaitingSeek = true;
        } else seekTarget = -1;
    };

    /** Šipkami se cíl jen posouvá (rychle i při držení), skutečný skok až po krátké pauze. */
    private void seekBy(long delta) {
        if (mc == null || duration <= 0) return;
        long base = seekTarget >= 0 ? seekTarget : position();
        seekTarget = Math.max(0, Math.min(duration - 1500, base + delta));
        awaitingSeek = false;
        updatePos();
        h.removeCallbacks(doSeek);
        h.postDelayed(doSeek, 400);
    }

    private static String time(long ms) {
        long s = Math.max(0, ms / 1000);
        return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60;
    }

    // ---------------------------------------------------------------- příkazy

    private void togglePlay() {
        if (mc == null) {                                  // nic nehraje → pokračovat (systém probudí Apple Music)
            mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY);
            return;
        }
        int s = state == null ? PlaybackState.STATE_NONE : state.getState();
        if (s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING) mc.getTransportControls().pause();
        else mc.getTransportControls().play();
    }

    private void prev() { if (mc != null) mc.getTransportControls().skipToPrevious(); }
    private void next() { if (mc != null) mc.getTransportControls().skipToNext(); }

    private void mediaKey(int code) {
        AudioManager am = getSystemService(AudioManager.class);
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    private void openAppleMusic() {
        Intent i = getPackageManager().getLaunchIntentForPackage(PKG);
        if (i == null) { Toast.makeText(this, "Apple Music není nainstalovaná", Toast.LENGTH_SHORT).show(); return; }
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    /** Hledání → stránka s výsledky v kategoriích (nic se nepouští, dokud se nevybere). */
    private void openSearch(String query) {
        query = query == null ? "" : query.trim();
        if (query.isEmpty()) return;
        Search.addRecent(this, query);
        renderRecent();
        Log.i(TAG, "Hudba: hledat '" + query + "'");
        startActivity(BrowseActivity.search(this, query));
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        String q = Search.voiceResult(req, res, data);
        Log.i(TAG, "Hudba: hlas req=" + req + " res=" + res + " → " + q);
        if (q != null) openSearch(q);
    }

    // ---------------------------------------------------------------- nedávná hledání

    private void renderRecent() {
        List<String> l = Search.recent(this);
        recentRow.removeAllViews();
        boolean any = !l.isEmpty();
        recentLabel.setVisibility(any ? View.VISIBLE : View.INVISIBLE);
        recentScroll.setVisibility(any ? View.VISIBLE : View.INVISIBLE);
        for (String q : l) {
            TextView chip = text(15, Color.WHITE, false);
            chip.setText(q);
            chip.setSingleLine(true);
            chip.setFocusable(true);
            chip.setClickable(true);
            chip.setLongClickable(true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(px(16), 0, px(16), 0);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(px(18));
            bg.setColor(0x26FFFFFF);
            chip.setBackground(bg);
            chip.setOnFocusChangeListener((v, has) -> {
                bg.setColor(has ? Color.WHITE : 0x26FFFFFF);
                chip.setTextColor(has ? 0xFF111111 : Color.WHITE);
                v.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f).setDuration(120).start();
            });
            chip.setOnClickListener(v -> openSearch(q));
            chip.setOnLongClickListener(v -> {
                List<String> m = Search.recent(this);
                m.remove(q);
                int idx = recentRow.indexOfChild(v);
                Search.saveRecent(this, m);
                renderRecent();
                if (recentRow.getChildCount() > 0) recentRow.getChildAt(Math.min(idx, recentRow.getChildCount() - 1)).requestFocus();
                else playBtn.requestFocus();
                Toast.makeText(this, "Smazáno: " + q, Toast.LENGTH_SHORT).show();
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(36));
            lp.rightMargin = px(10);
            recentRow.addView(chip, lp);
        }
    }

    // ---------------------------------------------------------------- tlačítka ovladače

    @Override public boolean onKeyDown(int k, KeyEvent e) {
        switch (k) {
            case KeyEvent.KEYCODE_PROG_RED: if (e.getRepeatCount() == 0) prev(); return true;
            case KeyEvent.KEYCODE_PROG_GREEN: if (e.getRepeatCount() == 0) next(); return true;
            case KeyEvent.KEYCODE_PROG_BLUE: if (e.getRepeatCount() == 0) togglePlay(); return true;
            case KeyEvent.KEYCODE_PROG_YELLOW: if (e.getRepeatCount() == 0) openAppleMusic(); return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND: case KeyEvent.KEYCODE_4: seekBy(-SEEK_STEP); return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: case KeyEvent.KEYCODE_6: seekBy(SEEK_STEP); return true;
            case KeyEvent.KEYCODE_SEARCH: Search.voice(this); return true;
        }
        return super.onKeyDown(k, e);
    }

    /** Zpět = ukázat, co bylo pod přehrávačem (aplikace Moje hudba, nebo plocha). */
    @Override public void onBackPressed() { if (!isTaskRoot() || !moveTaskToBack(true)) super.onBackPressed(); }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        playBtn.requestFocus();
        takeIntent(i);
    }

    // ---------------------------------------------------------------- prvky

    /** Posuvník skladby: s fokusem silnější, ←/→ = −10 / +10 s (držení zrychluje). */
    final class SeekView extends View {
        private float frac;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        SeekView(Context c) {
            super(c);
            setFocusable(true);
        }

        void set(float f) { frac = Math.max(0, Math.min(1, f)); invalidate(); }

        @Override protected void onDraw(Canvas c) {
            boolean f = isFocused();
            float th = px(f ? 7 : 4), cy = getHeight() / 2f;
            r.set(0, cy - th / 2, getWidth(), cy + th / 2);
            p.setColor(0x40FFFFFF);
            c.drawRoundRect(r, th / 2, th / 2, p);
            r.right = getWidth() * frac;
            p.setColor(f ? RED : 0xE6FFFFFF);
            c.drawRoundRect(r, th / 2, th / 2, p);
            if (f) {
                p.setColor(Color.WHITE);
                c.drawCircle(Math.max(px(7), Math.min(getWidth() - px(7), r.right)), cy, px(9), p);
            }
        }

        @Override protected void onFocusChanged(boolean f, int dir, Rect prev) {
            super.onFocusChanged(f, dir, prev);
            invalidate();
        }

        @Override public boolean onKeyDown(int k, KeyEvent e) {
            if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                int rep = e.getRepeatCount();
                long step = rep < 6 ? SEEK_STEP : rep < 16 ? 20_000 : 40_000;
                seekBy(k == KeyEvent.KEYCODE_DPAD_RIGHT ? step : -step);
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
                if (e.getRepeatCount() == 0) togglePlay();
                return true;
            }
            return super.onKeyDown(k, e);
        }
    }
}
