package home.ovladac.tv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Výsledky hledání a stránky interpretů / alb / playlistů z music.apple.com jako řady dlaždic.
 * OK = přehrát (Hudba → playFromUri), u interpreta otevřít jeho stránku; podržet OK na albu / playlistu = seznam skladeb.
 */
public class BrowseActivity extends Activity {
    static final String TAG = NavService.TAG;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private Images images;
    private float unit;
    private LinearLayout col;
    private TextView head, status;
    private String query, url, pageTitle;
    private int gen;

    static Intent search(Activity from, String q) {
        return new Intent(from, BrowseActivity.class).putExtra("query", q);
    }

    static Intent page(Activity from, String url, String title) {
        return new Intent(from, BrowseActivity.class).putExtra("url", url).putExtra("title", title);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        unit = getResources().getDisplayMetrics().heightPixels / 540f;
        images = new Images();
        setContentView(build());
        query = getIntent().getStringExtra("query");
        url = getIntent().getStringExtra("url");
        pageTitle = getIntent().getStringExtra("title");
        if (query != null) runSearch(query);
        else load(url, pageTitle);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
        images.shutdown();
    }

    private int px(float v) { return Math.round(v * unit); }

    private TextView text(float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        t.setIncludeFontPadding(false);
        return t;
    }

    private View build() {
        ScrollView sv = new ScrollView(this);
        sv.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF2A0E14, 0xFF101014, 0xFF060607}));
        sv.setVerticalScrollBarEnabled(false);
        sv.setClipChildren(false);
        sv.setFillViewport(true);
        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setPadding(px(40), px(24), px(40), px(30));
        sv.addView(col);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setClipChildren(false);
        col.addView(top, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        top.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        TextView app = text(12, PlayerActivity.RED, true);
        app.setText("APPLE MUSIC");
        app.setLetterSpacing(0.12f);
        titles.addView(app);
        head = text(26, Color.WHITE, true);
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, -2);
        hl.topMargin = px(6);
        titles.addView(head, hl);
        TextView help = text(12, 0x99FFFFFF, false);
        help.setText("OK = přehrát   ·   podržet OK: skladba / interpret = rádio, album / playlist = skladby");
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, -2);
        pl.topMargin = px(6);
        titles.addView(help, pl);

        IconBtn mic = new IconBtn(this, new Icons(Icons.MIC), "Hledat hlasem", px(40), px(11), px(84));
        mic.setOnClickListener(v -> Search.voice(this));
        top.addView(mic, new LinearLayout.LayoutParams(mic.w, mic.heightPx()));
        IconBtn kb = new IconBtn(this, new Icons(Icons.KEYBOARD), "Napsat hledání", px(40), px(11), px(84));
        kb.setOnClickListener(v -> Search.keyboard(this, this::newSearch));
        LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(kb.w, kb.heightPx());
        kl.leftMargin = px(8);
        top.addView(kb, kl);

        status = text(15, 0xB3FFFFFF, false);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
        sl.topMargin = px(10);
        col.addView(status, sl);
        return sv;
    }

    private void newSearch(String q) {
        Search.addRecent(this, q);
        runSearch(q);
    }

    private void runSearch(String q) {
        query = q;
        load(AmWeb.searchUrl(q), "Hledání „" + q + "“");
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        String q = Search.voiceResult(req, res, data);
        if (q != null) newSearch(q);
    }

    private void load(String u, String title) {
        url = u;
        head.setText(title == null ? "" : title);
        status.setText("Načítám…");
        status.setVisibility(View.VISIBLE);
        while (col.getChildCount() > 2) col.removeViewAt(2);
        final int g = ++gen;
        final long t0 = System.currentTimeMillis();
        io.execute(() -> {
            List<AmWeb.Section> secs = null;
            String err = null;
            try {
                secs = AmWeb.load(u);
            } catch (Exception e) {
                err = e.getClass().getSimpleName() + ": " + e.getMessage();
                Log.w(TAG, "Hudba: stránka " + u + ": " + e);
            }
            final List<AmWeb.Section> s = secs;
            final String er = err;
            h.post(() -> {
                if (g != gen || isDestroyed()) return;
                Log.i(TAG, "Hudba: stránka " + u + " – " + (s == null ? "chyba" : s.size() + " sekcí")
                        + " za " + (System.currentTimeMillis() - t0) + " ms");
                show(s, er);
            });
        });
    }

    private void show(List<AmWeb.Section> secs, String err) {
        if (secs == null) { status.setText("Nepodařilo se načíst (" + err + ")"); return; }
        if (secs.isEmpty()) { status.setText("Nic nenalezeno"); return; }
        status.setVisibility(View.GONE);
        View first = null;
        for (AmWeb.Section s : secs) {
            View f = row(s);
            if (first == null) first = f;
        }
        if (first != null) first.requestFocus();
    }

    /** Řada: nadpis + vodorovně posouvané dlaždice. Vrací první dlaždici. */
    private View row(AmWeb.Section s) {
        if (!TextUtils.isEmpty(s.title)) {
            TextView t = text(16, 0xE6FFFFFF, true);
            t.setText(s.title);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
            tl.topMargin = px(18);
            col.addView(t, tl);
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setClipChildren(false);
        hs.setPadding(px(4), px(8), px(40), px(4));
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setClipChildren(false);
        hs.addView(r);
        col.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        boolean songs = "song".equals(s.kind) && s.items.size() > 4;
        for (int i = 0; i < s.items.size(); i++) r.addView(tile(s.items.get(i), r, i, songs ? 96 : 124));
        loadArt(r, 0);
        return r.getChildCount() > 0 ? r.getChildAt(0) : null;
    }

    private View tile(AmWeb.Item it, LinearLayout row, int index, int sizeDp) {
        int size = px(sizeDp);
        boolean artist = "artist".equals(it.kind);
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setFocusable(true);
        c.setClickable(true);
        c.setLongClickable(true);
        c.setPadding(px(4), px(4), px(4), px(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(8));
        bg.setColor(0);
        c.setBackground(bg);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0x22FFFFFF);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                if (artist) o.setOval(0, 0, v.getWidth(), v.getHeight());
                else o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), px(6));
            }
        });
        iv.setClipToOutline(true);
        c.addView(iv, new LinearLayout.LayoutParams(size, size));
        TextView t = text(12, Color.WHITE, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setText(it.title);
        if (artist) t.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(size, -2);
        tl.topMargin = px(6);
        c.addView(t, tl);
        TextView a = text(11, 0xA6FFFFFF, false);
        a.setSingleLine(true);
        a.setEllipsize(TextUtils.TruncateAt.END);
        a.setText(it.sub != null ? it.sub : kindName(it.kind));
        if (artist) a.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(size, -2);
        al.topMargin = px(2);
        c.addView(a, al);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = px(10);
        c.setLayoutParams(lp);
        c.setTag(R.id.load_art, (Runnable) () -> {
            if (iv.getDrawable() == null && it.art != null) images.load(it.art, bm -> { if (bm != null) iv.setImageBitmap(bm); });
        });
        c.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? 0x33FFFFFF : 0);
            bg.setStroke(has ? px(2) : 0, Color.WHITE);
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(120).start();
            if (has) loadArt(row, index);
        });
        c.setOnClickListener(v -> open(it, false));
        c.setOnLongClickListener(v -> { open(it, true); return true; });
        return c;
    }

    private void loadArt(LinearLayout row, int index) {
        for (int i = Math.max(0, index - 2); i < Math.min(row.getChildCount(), index + 10); i++) {
            Object r = row.getChildAt(i).getTag(R.id.load_art);
            if (r instanceof Runnable) ((Runnable) r).run();
        }
    }

    private static String kindName(String k) {
        switch (k) {
            case "artist": return "Interpret";
            case "album": return "Album";
            case "song": return "Skladba";
            case "playlist": return "Playlist";
            case "radioStation": case "station": return "Rádio";
            default: return "";
        }
    }

    /** OK: přehrát (interpret → jeho stránka). Podržet OK: skladba / interpret = rádio, album / playlist = seznam skladeb. */
    private void open(AmWeb.Item it, boolean longPress) {
        if (longPress && "song".equals(it.kind) && AmWeb.songId(it.url) != null) {
            play(AmWeb.stationUrl("ra." + AmWeb.songId(it.url)), "Rádio podle skladby: " + it.title);
            return;
        }
        if (longPress && "artist".equals(it.kind) && AmWeb.artistId(it.url) != null) {
            play(AmWeb.stationUrl("ra.a-" + AmWeb.artistId(it.url)), "Rádio interpreta: " + it.title);
            return;
        }
        boolean browse = "artist".equals(it.kind)
                || (longPress && ("album".equals(it.kind) || "playlist".equals(it.kind)));
        if (browse) {
            startActivity(page(this, it.url, it.title));
            return;
        }
        play(it.url, "Pouštím: " + it.title);
    }

    private void play(String url, String toast) {
        Log.i(TAG, "Hudba: přehrát " + url);
        Toast.makeText(this, toast, Toast.LENGTH_SHORT).show();
        if (getTaskId() == LibBase.task) {                // otevřeno z Moje hudba → zůstat v ní
            AmPlay.get(this).url(url);
            startActivity(new Intent(this, NowActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
            return;
        }
        startActivity(new Intent(this, PlayerActivity.class).setAction(PlayerActivity.ACTION_PLAY)
                .putExtra("url", url).putExtra("title", toast));
    }

    /** Barevná tlačítka stejně jako ve zbytku Moje hudba. */
    @Override public boolean onKeyDown(int k, android.view.KeyEvent e) {
        boolean red = k == android.view.KeyEvent.KEYCODE_PROG_RED, green = k == android.view.KeyEvent.KEYCODE_PROG_GREEN,
                blue = k == android.view.KeyEvent.KEYCODE_PROG_BLUE, yellow = k == android.view.KeyEvent.KEYCODE_PROG_YELLOW;
        if (!(red || green || blue || yellow)) return super.onKeyDown(k, e);
        if (e.getRepeatCount() > 0) return true;
        if (yellow) {
            startActivity(new Intent(this, NowActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
            return true;
        }
        android.media.session.MediaController c = AmPlay.get(this).controller();
        if (c == null) return true;
        AmPlay.get(this).cancel();
        android.media.session.PlaybackState ps = c.getPlaybackState();
        if (red) c.getTransportControls().skipToPrevious();
        else if (green) c.getTransportControls().skipToNext();
        else if (ps != null && ps.getState() == android.media.session.PlaybackState.STATE_PLAYING) c.getTransportControls().pause();
        else c.getTransportControls().play();
        return true;
    }
}
