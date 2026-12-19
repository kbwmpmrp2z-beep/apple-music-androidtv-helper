package home.ovladac.tv;

import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Právě hraje v aplikaci Moje hudba: vlevo obal a ovládání, vpravo text písně v čase nebo fronta. */
public class NowActivity extends LibBase {
    private ImageView art;
    private TextView title, sub, posText, durText, info;
    private Bar seek;
    private IconBtn playBtn, panelBtn, atmosBtn;
    private static boolean asked;
    private LinearLayout ctrl, custom;
    private LyricsView lyrics;
    private ListView list;
    private View root;
    private Resources amRes;

    private PlaybackState state;
    private long duration, seekTo = -1, seekAt;
    private String artUrl, songKey, customSig = "";
    private boolean queuePanel;
    private List<MediaSession.QueueItem> queue = new ArrayList<>();
    private final Ad ad = new Ad();
    private TextView quality;                             // kvalita z logu Apple Music (ALAC 24 bit / 48 kHz …)
    private final AudioQuality aq = AudioQuality.get();
    private long trackStart;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try { amRes = getPackageManager().getResourcesForApplication(PlayerActivity.PKG); } catch (Exception ignored) {}
        queuePanel = getPreferences(MODE_PRIVATE).getBoolean("fronta", false);
        setContentView(build());
        playBtn.requestFocus();
    }

    @Override protected void onStart() {
        super.onStart();
        AmLib.get(this).keep(true);                       // web drží klíč k textům, po skladbě by se rozbíhal znovu
        aq.setListener(this::quality);
        if (!asked) { asked = true; aq.ensureRunning(System.currentTimeMillis() - 30 * 60_000); }
        h.postDelayed(this::quality, 2500);
        h.post(tick);
    }

    @Override protected void onStop() {
        super.onStop();
        AmLib.get(this).keep(false);
        h.removeCallbacks(tick);
        aq.setListener(null);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() { progress(); h.postDelayed(this, 500); }
    };

    // ---------------------------------------------------------------- vzhled

    private View build() {
        LinearLayout r = new LinearLayout(this);
        root = r;
        r.setPadding(px(44), px(30), px(30), 0);
        tint(0xFF3A1018);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setClipChildren(false);
        r.setClipChildren(false);
        r.setClipToPadding(false);
        r.addView(left, new LinearLayout.LayoutParams(px(292), -1));
        art = cover(10, false);
        left.addView(art, new LinearLayout.LayoutParams(px(212), px(212)));
        title = text(21, Color.WHITE, true);
        title.setSingleLine(false);
        title.setMaxLines(2);
        left.addView(title, lp(-1, -2, 14));
        sub = text(14, 0xC8FFFFFF, false);
        left.addView(sub, lp(-1, -2, 5));

        seek = new Bar(this);
        left.addView(seek, lp(-1, px(22), 8));
        FrameLayout times = new FrameLayout(this);
        posText = text(12, 0xB3FFFFFF, false);
        durText = text(12, 0xB3FFFFFF, false);
        times.addView(posText);
        times.addView(durText, new FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT));
        left.addView(times, lp(-1, -2, 0));
        quality = text(14, Color.WHITE, true);
        left.addView(quality, lp(-1, -2, 7));

        ctrl = new LinearLayout(this);
        ctrl.setGravity(Gravity.CENTER_VERTICAL);
        ctrl.setClipChildren(false);
        left.addView(ctrl, lp(-2, -2, 10));
        btn(ctrl, new IconBtn(this, new Icons(Icons.PREV), "Předchozí", px(38)), () -> { AmPlay.get(this).cancel(); if (mc() != null) mc().getTransportControls().skipToPrevious(); });
        playBtn = btn(ctrl, new IconBtn(this, new Icons(Icons.PLAY), "Přehrát / pauza", px(46)), this::toggle);
        btn(ctrl, new IconBtn(this, new Icons(Icons.NEXT), "Další", px(38)), () -> { AmPlay.get(this).cancel(); if (mc() != null) mc().getTransportControls().skipToNext(); });
        // čtení logu Android schvaluje dotazem jednou po startu TV (asked); po odmítnutí se zeptá tohle tlačítko
        btn(ctrl, new IconBtn(this, new Icons(Icons.QUALITY), "Kvalita zvuku", px(38)), () -> {
            if (aq.works()) hint(quality.getText());
            else { aq.ask(); h.postDelayed(this::quality, 2500); }
        });
        atmosBtn = btn(ctrl, new IconBtn(this, null, "Dolby Atmos", px(38)), this::atmos);
        atmosBtn.onFocus = () -> hint("Dolby Atmos: " + (Boolean.TRUE.equals(AtmosSwitch.state(this)) ? "zapnuto" : "vypnuto"));
        atmosIcon();
        panelBtn = btn(ctrl, new IconBtn(this, new Icons(Icons.LIST), "Fronta / text", px(38)), this::togglePanel);
        custom = new LinearLayout(this);
        custom.setClipChildren(false);
        left.addView(custom, lp(-2, -2, 10));

        FrameLayout right = new FrameLayout(this);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(0, -1, 1);
        rl.leftMargin = px(34);
        r.addView(right, rl);
        lyrics = new LyricsView(this, unit, this::position, this::seekAbs);
        right.addView(lyrics, new FrameLayout.LayoutParams(-1, -1));
        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(new ColorDrawable(0));
        list.setVerticalScrollBarEnabled(false);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, px(20));
        list.setAdapter(ad);
        list.setOnItemClickListener((p, v, pos, id) -> {
            AmPlay.get(this).cancel();
            if (mc() != null) mc().getTransportControls().skipToQueueItem(queue.get(pos).getQueueId());
        });
        right.addView(list, new FrameLayout.LayoutParams(-1, -1));
        info = text(17, 0x99FFFFFF, false);
        right.addView(info, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        panel();
        return r;
    }

    private LinearLayout.LayoutParams lp(int w, int h, float top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h);
        l.topMargin = px(top);
        return l;
    }

    private IconBtn btn(LinearLayout row, IconBtn b, Runnable r) {
        b.setOnClickListener(v -> r.run());
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(b.w, b.heightPx());
        l.rightMargin = px(10);
        row.addView(b, l);
        return b;
    }

    private void tint(int base) {
        float[] hsv = new float[3];
        Color.colorToHSV(base, hsv);
        hsv[2] = Math.min(hsv[2], 0.40f);
        hsv[1] = Math.min(hsv[1], 0.75f);
        int top = Color.HSVToColor(hsv);
        hsv[2] *= 0.4f;
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{top, Color.HSVToColor(hsv), 0xFF08080A}));
    }

    private void togglePanel() {
        queuePanel = !queuePanel;
        getPreferences(MODE_PRIVATE).edit().putBoolean("fronta", queuePanel).apply();
        panel();
        Toast.makeText(this, queuePanel ? "Další v pořadí" : "Text písně", Toast.LENGTH_SHORT).show();
    }

    private String lyricsMsg = "";
    private void panel() {
        panelBtn.setIcon(new Icons(queuePanel ? Icons.TEXT : Icons.LIST));
        lyrics.setVisibility(queuePanel ? View.GONE : View.VISIBLE);
        list.setVisibility(queuePanel ? View.VISIBLE : View.GONE);
        info.setText(queuePanel ? (queue.isEmpty() ? "Fronta je prázdná" : "") : lyrics.isEmpty() ? lyricsMsg : "");
    }

    // ---------------------------------------------------------------- data

    @Override void sessionChanged() {
        MediaController c = mc();
        state = c == null ? null : c.getPlaybackState();
        boolean on = state != null && (state.getState() == PlaybackState.STATE_PLAYING || state.getState() == PlaybackState.STATE_BUFFERING);
        playBtn.setIcon(new Icons(on ? Icons.PAUSE : Icons.PLAY));
        if (seekTo >= 0 && state != null && state.getLastPositionUpdateTime() > seekAt + 50) seekTo = -1;      // přehrávač už skočil
        customs(state == null ? null : state.getCustomActions());
        meta(c == null ? null : c.getMetadata());
        queue(c == null ? null : c.getQueue());
        progress();
        lyrics.invalidate();
    }

    private void meta(MediaMetadata m) {
        String t = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_TITLE);
        if (t == null) {
            title.setText("Nic nehraje");
            sub.setText("Vyber hudbu v Moje hudba");
            duration = 0;
            return;
        }
        String a = m.getString(MediaMetadata.METADATA_KEY_ARTIST), al = m.getString(MediaMetadata.METADATA_KEY_ALBUM);
        duration = m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        title.setText(t);
        sub.setText(TextUtils.isEmpty(al) || al.equals(t) ? a : a + "  ·  " + al);
        String u = AmPlay.art(t, a);
        if (u == null) u = m.getString(MediaMetadata.METADATA_KEY_ART_URI);
        if (u == null) u = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
        u = u != null && u.startsWith("http") ? Images.sized(u, 700) : null;
        if (!TextUtils.equals(u, artUrl)) {
            artUrl = u;
            final String want = u;
            if (u == null) art.setImageDrawable(null);
            else images.load(u, bm -> {
                if (bm == null || !want.equals(artUrl) || isDestroyed()) return;
                art.setImageBitmap(bm);
                tint(Bitmap.createScaledBitmap(bm, 1, 1, true).getPixel(0, 0));
            });
        }
        String key = t + "|" + a;
        if (key.equals(songKey)) return;
        // nová skladba za chodu začala teď, jinak se začátek dopočítá z pozice
        trackStart = songKey == null ? System.currentTimeMillis() - position() : System.currentTimeMillis();
        songKey = key;
        quality();
        lyrics.set(null);
        lyricsMsg = "Hledám text…";
        panel();
        String id = m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        if (id == null || !id.matches("\\d{5,}")) id = AmPlay.cat(t, a);
        AmLib.get(this).lyrics(id, t, a, (o, err) -> {
            if (!key.equals(songKey) || isDestroyed()) return;
            lyricsMsg = AmLib.NOT_SIGNED.equals(err) ? "Pro texty se přihlas v Moje hudba" : err != null ? "Text se nepodařilo načíst" : "K této skladbě text není";
            lyrics.set(o);
            panel();
        });
    }

    private void quality() {
        AudioQuality.Fmt f = songKey == null ? null : aq.forTrack(trackStart);
        if (!aq.works()) { quality.setText("Kvalita: povol OK na vlnky"); quality.setTextColor(0x99FFFFFF); return; }
        quality.setText(f == null || f.codec == null ? "" : (f.lossless() ? "Bezztrátově  ·  " : f.atmos() ? "" : "Ztrátově  ·  ") + f.label().replace("HI-RES ", "").replace("BEZZTRÁTOVÉ  ·  ", ""));
        quality.setTextColor(f != null && f.lossless() ? 0xFF7EE2A8 : f != null && f.atmos() ? 0xFF8FC7FF : 0xFFFFC46B);
    }

    private void atmosIcon() { atmosBtn.setIcon(new Icons(Boolean.TRUE.equals(AtmosSwitch.state(this)) ? Icons.ATMOS : Icons.ATMOS_OFF)); }

    private void atmos() {
        if (NavService.inst == null) { hint("Služba Ovladač TV neběží"); return; }
        boolean want = !Boolean.TRUE.equals(AtmosSwitch.state(this));
        AmPlay.get(this).cancel();
        AtmosSwitch.set(NavService.inst, want, on -> {
            if (isDestroyed()) return;
            atmosIcon();
            if (on != null) AmPlay.get(this).reload(() -> { trackStart = System.currentTimeMillis(); h.postDelayed(this::quality, 1500); });
            hint(on == null ? "Dolby Atmos se nepodařilo přepnout" : on ? "Dolby Atmos zapnuto" : "Dolby Atmos vypnuto");
        });
    }

    private void queue(List<MediaSession.QueueItem> q) {
        if (q == null) q = new ArrayList<>();
        boolean same = q.size() == queue.size();
        for (int i = 0; same && i < q.size(); i++) same = q.get(i).getQueueId() == queue.get(i).getQueueId()
                && TextUtils.equals(q.get(i).getDescription().getTitle(), queue.get(i).getDescription().getTitle());
        if (same) { ad.notifyDataSetChanged(); return; }
        long id = list.getSelectedItemPosition() >= 0 && list.getSelectedItemPosition() < queue.size() ? queue.get(list.getSelectedItemPosition()).getQueueId() : -1;
        queue = new ArrayList<>(q);
        ad.notifyDataSetChanged();
        for (int i = 0; i < queue.size(); i++) if (queue.get(i).getQueueId() == id) { list.setSelection(i); break; }
        panel();
    }

    /** Akce Apple Music (oblíbit, zamíchat, opakovat, hrát dál, do knihovny, rádio) – ikony i názvy podle stavu. */
    private void customs(List<PlaybackState.CustomAction> l) {
        if (l == null) l = new ArrayList<>();
        StringBuilder sig = new StringBuilder();
        for (PlaybackState.CustomAction a : l) sig.append(a.getAction()).append(a.getName()).append(a.getIcon()).append(';');
        if (sig.toString().equals(customSig)) return;
        customSig = sig.toString();
        int focused = custom.indexOfChild(custom.getFocusedChild());
        if (custom.getChildCount() != l.size()) {
            custom.removeAllViews();
            for (int i = 0; i < l.size(); i++) {
                IconBtn b = new IconBtn(this, null, "", px(36));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(b.w, b.heightPx());
                p.rightMargin = px(11);
                custom.addView(b, p);
            }
        }
        for (int i = 0; i < l.size(); i++) {
            PlaybackState.CustomAction a = l.get(i);
            Drawable d = null;
            try { if (amRes != null && a.getIcon() != 0) d = amRes.getDrawable(a.getIcon(), null); } catch (Exception ignored) {}
            IconBtn b = (IconBtn) custom.getChildAt(i);
            b.setIcon(d != null ? d.mutate() : new Icons(Icons.NOTE));
            b.setContentDescription(a.getName());
            b.onFocus = () -> hint(a.getName());
            b.setOnClickListener(v -> {
                if (mc() == null) return;
                Toast.makeText(this, a.getName(), Toast.LENGTH_SHORT).show();
                MediaMetadata m = mc().getMetadata();
                String id = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
                if (a.getAction().endsWith(".CREATE_STATION") && id != null && id.matches("\\d+")) AmPlay.get(this).url(AmWeb.stationUrl("ra." + id));
                else mc().getTransportControls().sendCustomAction(a, new Bundle());
            });
        }
        if (focused >= 0 && custom.getChildCount() > 0) custom.getChildAt(Math.min(focused, custom.getChildCount() - 1)).requestFocus();
    }

    private Toast hint;
    private void hint(CharSequence t) {
        if (hint != null) hint.cancel();
        hint = Toast.makeText(this, t, Toast.LENGTH_SHORT);
        hint.show();
    }

    // ---------------------------------------------------------------- pozice

    private long position() {
        if (seekTo >= 0) {
            long since = SystemClock.elapsedRealtime() - seekAt;
            if (since < 1500) return seekTo + Math.max(0, since);
            seekTo = -1;
        }
        if (state == null) return 0;
        long p = state.getPosition();
        if (state.getState() == PlaybackState.STATE_PLAYING)
            p += (long) ((SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
        return duration > 0 ? Math.min(p, duration) : p;
    }

    private void progress() {
        long p = position();
        seek.set(duration > 0 ? p / (float) duration : 0);
        posText.setText(p < 1000 ? "0:00" : time(p));
        durText.setText(time(duration));
    }

    private final Runnable doSeek = () -> {
        if (mc() != null && seekTo >= 0) { seekAt = SystemClock.elapsedRealtime(); mc().getTransportControls().seekTo(seekTo); }
    };

    private void seekAbs(long ms) {
        seekTo = ms;
        h.removeCallbacks(doSeek);
        doSeek.run();
    }

    private void seekBy(long d) {
        seekTo = Math.max(0, Math.min(Math.max(0, duration - 1500), position() + d));
        seekAt = SystemClock.elapsedRealtime() + 400;                 // skočí se až po dokončení posouvání
        progress();
        h.removeCallbacks(doSeek);
        h.postDelayed(doSeek, 400);
    }

    private void toggle() {
        AmPlay.get(this).cancel();
        if (mc() == null) { AmPlay.get(this).wake(); return; }
        if (state != null && state.getState() == PlaybackState.STATE_PLAYING) mc().getTransportControls().pause();
        else mc().getTransportControls().play();
    }

    // ---------------------------------------------------------------- ovládání napevno: řádky vlevo, panel vpravo

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (k == KeyEvent.KEYCODE_PROG_YELLOW) { if (down && e.getRepeatCount() == 0) finish(); return true; }   // ne na puštění: to patří stisku, který obrazovku otevřel
        boolean l = k == KeyEvent.KEYCODE_DPAD_LEFT, r = k == KeyEvent.KEYCODE_DPAD_RIGHT,
                u = k == KeyEvent.KEYCODE_DPAD_UP, d = k == KeyEvent.KEYCODE_DPAD_DOWN;
        View f = getCurrentFocus();
        if (f == null || !(l || r || u || d)) return super.dispatchKeyEvent(e);
        if (f == lyrics || f == list) {
            if (l) { if (down) panelBtn.requestFocus(); return true; }
            if (r || (f == list && u && list.getSelectedItemPosition() <= 0) || (f == list && d && list.getSelectedItemPosition() >= queue.size() - 1)) return true;
            return super.dispatchKeyEvent(e);
        }
        if (f == seek) {
            if (down && d) playBtn.requestFocus();
            if (down && (l || r)) { int n = e.getRepeatCount(); seekBy((r ? 1 : -1) * (n < 6 ? 10_000 : n < 16 ? 20_000 : 40_000)); }
            return true;
        }
        LinearLayout row = f.getParent() == custom ? custom : ctrl;
        if (!down) return true;
        int i = row.indexOfChild(f);
        if (l && i > 0) row.getChildAt(i - 1).requestFocus();
        else if (r && i < row.getChildCount() - 1) row.getChildAt(i + 1).requestFocus();
        else if (r) { if (queuePanel ? !queue.isEmpty() : !lyrics.isEmpty()) (queuePanel ? list : lyrics).requestFocus(); }
        else if (u) (row == custom ? ctrl.getChildAt(Math.min(i, ctrl.getChildCount() - 1)) : seek).requestFocus();
        else if (d && row == ctrl && custom.getChildCount() > 0) custom.getChildAt(Math.min(i, custom.getChildCount() - 1)).requestFocus();
        return true;
    }

    private final class Bar extends View {
        private float frac;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        Bar(Context c) { super(c); setFocusable(true); setOnClickListener(v -> toggle()); }

        void set(float f) { frac = Math.max(0, Math.min(1, f)); invalidate(); }

        @Override protected void onDraw(Canvas c) {
            boolean f = isFocused();
            float th = px(f ? 7 : 4), cy = getHeight() / 2f;
            r.set(0, cy - th / 2, getWidth(), cy + th / 2);
            p.setColor(0x40FFFFFF);
            c.drawRoundRect(r, th / 2, th / 2, p);
            r.right = getWidth() * frac;
            p.setColor(f ? PlayerActivity.RED : 0xE6FFFFFF);
            c.drawRoundRect(r, th / 2, th / 2, p);
            if (f) { p.setColor(Color.WHITE); c.drawCircle(Math.max(px(7), Math.min(getWidth() - px(7), r.right)), cy, px(8), p); }
        }
    }

    private final class Ad extends BaseAdapter {
        @Override public int getCount() { return queue.size(); }
        @Override public Object getItem(int p) { return queue.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int p, View v, ViewGroup parent) {
            Cell c = v instanceof Cell ? (Cell) v : trackRow();
            android.media.MediaDescription m = queue.get(p).getDescription();
            boolean on = state != null && queue.get(p).getQueueId() == state.getActiveQueueItemId();
            String t = String.valueOf(m.getTitle()), s = m.getSubtitle() == null ? "" : m.getSubtitle().toString();
            c.num.setText(on ? "▶" : String.valueOf(p + 1));
            c.num.setTextColor(on ? PlayerActivity.RED : 0x80FFFFFF);
            c.title.setText(t);
            c.title.setTextColor(on ? 0xFFFF6B7F : Color.WHITE);
            c.sub.setText(s);
            c.extra.setText("");
            c.dur.setText("");
            String u = AmPlay.art(t, s);
            if (u == null && m.getIconUri() != null) u = m.getIconUri().toString();
            bindArt(c.art, u != null && u.startsWith("http") ? Images.sized(u, 120) : null);
            return c;
        }
    }
}
