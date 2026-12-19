package home.ovladac.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Společný základ obrazovek knihovny: rozměry, texty, lišta Právě hraje, barevná tlačítka. */
abstract class LibBase extends Activity {
    static final Images images = new Images();          // společná mezipaměť obalů, drží se po celou dobu běhu

    final Handler h = new Handler(Looper.getMainLooper());
    static int task = -1;                               // úloha aplikace, do které se vracíme po probuzení Apple Music
    float unit;
    private MediaController mc;
    MediaMetadata playing;
    private ImageView barArt;
    private TextView barTitle, barSub;
    private String barUrl;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        unit = getResources().getDisplayMetrics().heightPixels / 540f;
    }

    int px(float v) { return Math.round(v * unit); }

    TextView text(float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    ImageView cover(float radius, boolean oval) {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        android.graphics.drawable.LayerDrawable none = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF3B3B44, 0xFF232329}), getDrawable(R.drawable.note).mutate()});
        none.setLayerGravity(1, Gravity.CENTER);
        none.setLayerSize(1, px(radius > 4 || oval ? 44 : 18), px(radius > 4 || oval ? 44 : 18));
        none.getDrawable(1).setAlpha(60);
        iv.setBackground(none);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                if (oval) o.setOval(0, 0, v.getWidth(), v.getHeight());
                else o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), px(radius));
            }
        });
        iv.setClipToOutline(true);
        return iv;
    }

    /** Obal do recyklované buňky: starý obrázek nesmí zůstat ani doběhnout do cizí buňky. */
    void bindArt(ImageView iv, String url) {
        if (url != null && url.equals(iv.getTag())) return;
        iv.setTag(url);
        iv.setImageDrawable(null);
        if (url != null) images.load(url, bm -> { if (bm != null && url.equals(iv.getTag())) iv.setImageBitmap(bm); });
    }

    static GradientDrawable screen() {
        return new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF2A0E14, 0xFF101014, 0xFF060607});
    }

    /** Tlačítko s textem; s fokusem bílé. */
    TextView pill(String label, Runnable click) {
        TextView t = text(15, Color.WHITE, true);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setFocusable(true);
        t.setClickable(true);
        t.setPadding(px(18), px(9), px(18), px(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(20));
        bg.setColor(0x26FFFFFF);
        t.setBackground(bg);
        t.setOnFocusChangeListener((v, f) -> { bg.setColor(f ? Color.WHITE : 0x26FFFFFF); t.setTextColor(f ? 0xFF111111 : Color.WHITE); });
        if (click != null) t.setOnClickListener(v -> click.run());
        return t;
    }

    // ---------------------------------------------------------------- lišta Právě hraje

    View bar() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(40), px(6), px(40), px(6));
        r.setBackgroundColor(0xE6141417);
        r.setFocusable(true);
        r.setClickable(true);
        r.setOnFocusChangeListener((v, f) -> r.setBackgroundColor(f ? 0xFF3A3A42 : 0xE6141417));
        r.setOnClickListener(v -> player());
        barArt = cover(4, false);
        r.addView(barArt, new LinearLayout.LayoutParams(px(36), px(36)));
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1);
        cl.leftMargin = px(12);
        r.addView(c, cl);
        barTitle = text(14, Color.WHITE, true);
        barSub = text(12, 0xA6FFFFFF, false);
        c.addView(barTitle);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = px(3);
        c.addView(barSub, sl);
        dot(r, 0xFFE53935, "předchozí");
        dot(r, 0xFF43A047, "další");
        dot(r, 0xFF1E88E5, "pauza");
        dot(r, 0xFFFDD835, "Právě hraje");
        return r;
    }

    private void dot(LinearLayout r, int color, String label) {
        View d = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        d.setBackground(g);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(px(9), px(9));
        dl.leftMargin = px(18);
        r.addView(d, dl);
        TextView t = text(12, 0xB3FFFFFF, false);
        t.setText(label);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = px(6);
        r.addView(t, tl);
    }

    private final MediaController.Callback cb = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { showBar(); }
        @Override public void onPlaybackStateChanged(PlaybackState s) { showBar(); }
        @Override public void onQueueChanged(java.util.List<android.media.session.MediaSession.QueueItem> q) { sessionChanged(); }
        @Override public void onSessionDestroyed() { attach(null); }
    };

    private void attach(MediaController c) {
        if (mc != null && c != null && mc.getSessionToken().equals(c.getSessionToken())) return;
        if (mc != null) mc.unregisterCallback(cb);
        mc = c;
        if (mc != null) mc.registerCallback(cb, h);
        showBar();
    }

    private final Runnable look = new Runnable() {
        @Override public void run() {
            attach(AmPlay.get(LibBase.this).controller());
            h.postDelayed(this, 2000);
        }
    };

    private void showBar() {
        MediaMetadata m = mc == null ? null : mc.getMetadata();
        String was = key(playing), now = key(m);
        playing = m;
        if (barTitle != null) {
            PlaybackState s = mc == null ? null : mc.getPlaybackState();
            boolean paused = s != null && s.getState() == PlaybackState.STATE_PAUSED;
            String t = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_TITLE);
            String a = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_ARTIST);
            barTitle.setText(t == null ? "Nic nehraje" : t);
            barSub.setText(t == null ? "" : paused ? a + "  ·  pozastaveno" : a);
            String u = t == null ? null : AmPlay.art(t, a);
            if (u == null && m != null) u = m.getString(MediaMetadata.METADATA_KEY_ART_URI);
            if (u == null && m != null) u = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
            u = u != null && u.startsWith("http") ? Images.sized(u, 200) : null;
            if (!TextUtils.equals(u, barUrl) || u == null) { barUrl = u; bindArt(barArt, u); }
        }
        if (!was.equals(now)) playingChanged();
        sessionChanged();
    }

    private static String key(MediaMetadata m) {
        return m == null ? "" : m.getString(MediaMetadata.METADATA_KEY_TITLE) + "|" + m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
    }

    void playingChanged() {}
    void sessionChanged() {}
    MediaController mc() { return mc; }

    private void player() { startActivity(new Intent(this, NowActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)); }

    @Override protected void onStart() { super.onStart(); task = getTaskId(); AmPlay.get(this).wake(); h.post(look); }

    @Override protected void onStop() {
        super.onStop();
        h.removeCallbacks(look);
        attach(null);
    }

    @Override public boolean onKeyDown(int k, KeyEvent e) {
        boolean first = e.getRepeatCount() == 0;
        MediaController.TransportControls t = mc == null ? null : mc.getTransportControls();
        switch (k) {
            case KeyEvent.KEYCODE_PROG_RED: if (first && t != null) { AmPlay.get(this).cancel(); t.skipToPrevious(); } return true;
            case KeyEvent.KEYCODE_PROG_GREEN: if (first && t != null) { AmPlay.get(this).cancel(); t.skipToNext(); } return true;
            case KeyEvent.KEYCODE_PROG_BLUE:
                if (first && t != null) {
                    AmPlay.get(this).cancel();
                    PlaybackState s = mc.getPlaybackState();
                    if (s != null && s.getState() == PlaybackState.STATE_PLAYING) t.pause(); else t.play();
                }
                return true;
            case KeyEvent.KEYCODE_PROG_YELLOW:
                if (first) player();
                return true;
        }
        return super.onKeyDown(k, e);
    }

    // ---------------------------------------------------------------- buňky

    /** Buňka seznamu: rámeček kreslí podle výběru seznamu (jeden stisk = jedna buňka). */
    final class Cell extends LinearLayout {
        ImageView art;
        TextView num, title, sub, extra, dur;
        private final GradientDrawable bg = new GradientDrawable();

        Cell(Context c) {
            super(c);
            bg.setCornerRadius(px(8));
            bg.setColor(0);
            setBackground(bg);
        }

        @Override public void setSelected(boolean s) {
            super.setSelected(s);
            bg.setColor(s ? 0x33FFFFFF : 0);
            bg.setStroke(s ? px(2) : 0, Color.WHITE);
        }
    }

    Cell tile(int size, boolean oval) {
        Cell c = new Cell(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(px(6), px(6), px(6), px(6));
        c.art = cover(6, oval);
        c.addView(c.art, new LinearLayout.LayoutParams(size, size));
        c.title = text(13, Color.WHITE, true);
        c.sub = text(11, 0xA6FFFFFF, false);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(size, -2);
        tl.topMargin = px(6);
        c.addView(c.title, tl);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(size, -2);
        sl.topMargin = px(3);
        c.addView(c.sub, sl);
        if (oval) { c.title.setGravity(Gravity.CENTER); c.sub.setGravity(Gravity.CENTER); }
        return c;
    }

    Cell trackRow() {
        Cell c = new Cell(this);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(px(10), px(5), px(14), px(5));
        c.num = text(13, 0x80FFFFFF, false);
        c.num.setGravity(Gravity.RIGHT);
        c.addView(c.num, new LinearLayout.LayoutParams(px(28), -2));
        c.art = cover(4, false);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(px(36), px(36));
        al.leftMargin = px(12);
        c.addView(c.art, al);
        LinearLayout m = new LinearLayout(this);
        m.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(0, -2, 1);
        ml.leftMargin = px(12);
        c.addView(m, ml);
        c.title = text(15, Color.WHITE, true);
        c.sub = text(12, 0xA6FFFFFF, false);
        m.addView(c.title);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = px(3);
        m.addView(c.sub, sl);
        c.extra = text(10, 0x99FFFFFF, true);
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(-2, -2);
        el.leftMargin = px(10);
        c.addView(c.extra, el);
        c.dur = text(13, 0x99FFFFFF, false);
        c.dur.setGravity(Gravity.RIGHT);
        c.addView(c.dur, new LinearLayout.LayoutParams(px(52), -2));
        return c;
    }

    void bindTrack(Cell c, AmLib.Item t, int pos) {
        boolean on = AmPlay.isPlaying(playing, t);
        c.num.setText(on ? "▶" : String.valueOf(pos + 1));
        c.num.setTextColor(on ? PlayerActivity.RED : 0x80FFFFFF);
        c.title.setText(t.title);
        c.title.setTextColor(on ? 0xFFFF6B7F : Color.WHITE);
        c.sub.setText(t.sub);
        c.extra.setText(badge(t.traits));
        c.dur.setText(time(t.dur));
        bindArt(c.art, t.art(120));
    }

    /** Nejlepší kvalita, kterou skladba v katalogu má (ne to, co právě hraje). */
    static String badge(String q) {
        String s = q.contains("hi-res-lossless") ? "HI-RES" : q.contains("lossless") ? "LOSSLESS" : "";
        return q.contains("atmos") ? (s.isEmpty() ? "ATMOS" : s + " · ATMOS") : s;
    }

    static String time(long ms) {
        if (ms <= 0) return "";
        long s = ms / 1000;
        return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60;
    }

    void radio(AmLib.Item t) {
        if (t.cat.isEmpty() || !Character.isDigit(t.cat.charAt(0))) return;
        android.widget.Toast.makeText(this, "Rádio podle skladby: " + t.title, android.widget.Toast.LENGTH_SHORT).show();
        AmPlay.get(this).url(AmWeb.stationUrl("ra." + t.cat));
    }
}
