package home.ovladac.tv;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Moje hudba: Apple Music pro ovladač. Domů = doporučení, dál playlisty a knihovna; jeden stisk = jeden krok. */
public class LibraryActivity extends LibBase {
    private static final int COLS = 6, REQ_LOGIN = 7;

    private static final String[] TABS = {"Domů", "Playlisty", "Alba", "Interpreti", "Skladby"};
    private static final String[] PATHS = {"/v1/me/recommendations", "/v1/me/library/playlists",
            "/v1/me/library/albums", "/v1/me/library/artists", "/v1/me/library/songs"};
    private static final int[] PAGE = {30, 100, 100, 100, 100}, MAX = {400, 1000, 3000, 3000, 5000};

    private final TextView[] tabs = new TextView[TABS.length];
    private final int[] lastPos = new int[TABS.length];
    private LinearLayout top;
    private View bar;
    private GridView grid;
    private ListView list;
    private HomeRows home;
    private TextView info;
    private TextView login;
    private List<AmLib.Item> items = new ArrayList<>();
    private int tab = -1, gen;
    private final GridAdapter gridAd = new GridAdapter();
    private final SongAdapter songAd = new SongAdapter();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(build());
        for (int i = 2; i < TABS.length; i++) tabs[i].setVisibility(getPreferences(MODE_PRIVATE).getBoolean("plno" + i, false) ? View.VISIBLE : View.GONE);
        tabs[0].requestFocus();
        select(0);
    }

    private View build() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackground(screen());

        top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(px(40), px(22), px(40), px(10));
        col.addView(top, new LinearLayout.LayoutParams(-1, -2));
        for (int i = 0; i < TABS.length; i++) {
            final int n = i;
            TextView t = text(16, 0xB3FFFFFF, true);
            t.setText(TABS[i]);
            t.setFocusable(true);
            t.setClickable(true);
            t.setPadding(px(15), px(8), px(15), px(8));
            t.setOnFocusChangeListener((v, f) -> {
                paintTabs();
                if (f) { h.removeCallbacksAndMessages(TABS); h.postDelayed(() -> { if (v.isFocused()) select(n); }, TABS, 180); }
            });
            t.setOnClickListener(v -> { select(n); content().requestFocus(); });
            tabs[i] = t;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = px(6);
            top.addView(t, lp);
        }
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        TextView find = pill("Hledat", () -> Search.keyboard(this, this::search));
        top.addView(find);
        TextView mic = pill("Hlasem", () -> Search.voice(this));
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-2, -2);
        ml.leftMargin = px(8);
        top.addView(mic, ml);

        FrameLayout body = new FrameLayout(this);
        col.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        grid = new GridView(this);
        grid.setNumColumns(COLS);
        grid.setStretchMode(GridView.STRETCH_SPACING);
        grid.setColumnWidth(px(138));
        grid.setVerticalSpacing(px(8));
        prepare(grid);
        grid.setAdapter(gridAd);
        grid.setOnItemClickListener((p, v, pos, id) -> open(items.get(pos)));
        grid.setOnItemLongClickListener((p, v, pos, id) -> { hold(items.get(pos)); return true; });
        body.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        list = new ListView(this);
        list.setDivider(null);
        prepare(list);
        list.setAdapter(songAd);
        list.setOnItemClickListener((p, v, pos, id) -> playSong(items.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> { radio(items.get(pos)); return true; });
        body.addView(list, new FrameLayout.LayoutParams(-1, -1));

        home = new HomeRows(this, this::open, this::hold);
        home.setVisibility(View.GONE);
        body.addView(home, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout msg = new LinearLayout(this);
        msg.setOrientation(LinearLayout.VERTICAL);
        msg.setGravity(Gravity.CENTER);
        body.addView(msg, new FrameLayout.LayoutParams(-1, -1));
        info = text(17, 0xCCFFFFFF, false);
        info.setSingleLine(false);
        info.setGravity(Gravity.CENTER);
        msg.addView(info, new LinearLayout.LayoutParams(-2, -2));
        login = pill("Přihlásit se k Apple Music", () -> startActivityForResult(new Intent(this, LoginActivity.class), REQ_LOGIN));
        login.setVisibility(View.GONE);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-2, -2);
        ll.topMargin = px(18);
        msg.addView(login, ll);

        bar = bar();
        col.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        return col;
    }

    private void prepare(AbsListView v) {
        v.setSelector(new ColorDrawable(0));
        v.setClipToPadding(false);
        v.setVerticalScrollBarEnabled(false);
        v.setPadding(px(34), px(4), px(34), px(20));
        v.setVisibility(View.GONE);
    }

    private ViewGroup content() { return tab == 0 ? home : tab == 4 ? list : grid; }

    private void search(String q) {
        Search.addRecent(this, q);
        startActivity(BrowseActivity.search(this, q));
    }

    static String subtitle(AmLib.Item i) {
        if (!i.sub.isEmpty()) return i.sub;
        return i.kind.startsWith("playlist") ? "Playlist" : i.kind.startsWith("station") ? "Rádio" : i.kind.startsWith("album") ? "Album" : "";
    }

    private void paintTabs() {
        for (int i = 0; i < tabs.length; i++) {
            boolean f = tabs[i].isFocused(), on = i == tab;
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(px(20));
            g.setColor(f ? Color.WHITE : on ? 0x33FFFFFF : 0);
            tabs[i].setBackground(g);
            tabs[i].setTextColor(f ? 0xFF111111 : on ? Color.WHITE : 0xB3FFFFFF);
        }
    }

    private void select(int n) {
        if (n == tab) return;
        if (tab > 0) lastPos[tab] = Math.max(0, ((AbsListView) content()).getSelectedItemPosition());
        tab = n;
        paintTabs();
        load();
    }

    private void load() {
        final int g = ++gen, t = tab;
        show(new ArrayList<>());
        login.setVisibility(View.GONE);
        info.setText("Načítám…");
        AmLib.get(this).list(PATHS[t], PAGE[t], MAX[t], (l, complete, err) -> {
            if (g != gen || isDestroyed()) return;
            if (err != null) {
                if (!items.isEmpty()) {
                    Toast.makeText(this, AmLib.NOT_SIGNED.equals(err) ? "Přihlášení k Apple Music vypršelo – ukazuji uloženou knihovnu" : "Knihovnu se nepodařilo obnovit: " + err, Toast.LENGTH_LONG).show();
                    return;
                }
                boolean sign = AmLib.NOT_SIGNED.equals(err);
                info.setText(sign ? "Pro zobrazení tvojí knihovny se jednou přihlas k Apple Music.\nPřihlašuješ se přímo na stránce Applu, heslo tato aplikace neukládá." : "Nepodařilo se načíst (" + err + ")");
                login.setVisibility(sign ? View.VISIBLE : View.GONE);
                if (sign) login.post(login::requestFocus);
                return;
            }
            if (!AmLib.same(items, l)) show(new ArrayList<>(l));
            info.setText(l.isEmpty() ? (complete ? "Tady zatím nic není" : "Načítám…") : "");
            if (complete && t == 0) checkTabs();
        });
    }

    private boolean checked, landed;
    /** Alba, interpreti a skladby se v liště ukážou, jen když v knihovně nějaké jsou. */
    private void checkTabs() {
        if (checked) return;
        checked = true;
        for (int i = 2; i < TABS.length; i++) {
            final int n = i;
            AmLib.get(this).list(PATHS[i], PAGE[i], MAX[i], (l, complete, err) -> {
                if (err != null || !complete || isDestroyed()) return;
                getPreferences(MODE_PRIVATE).edit().putBoolean("plno" + n, !l.isEmpty()).apply();
                if (tab != n && !tabs[n].isFocused()) tabs[n].setVisibility(l.isEmpty() ? View.GONE : View.VISIBLE);
            });
        }
        AmLib.get(this).list(PATHS[1], PAGE[1], MAX[1], (l, complete, err) -> {});     // playlisty dopředu, ať naskočí hned
    }

    /** Nový obsah beze ztráty místa: vybraná položka se najde podle id. */
    private void show(List<AmLib.Item> l) {
        if (tab == 0) {
            items = l;
            grid.setVisibility(View.GONE);
            list.setVisibility(View.GONE);
            home.setVisibility(l.isEmpty() ? View.GONE : View.VISIBLE);
            if (l.isEmpty()) return;
            home.show(l);
            if (!landed) { landed = true; if (tabs[0].isFocused()) home.post(home::focus); }      // po otevření rovnou na obsah
            return;
        }
        home.setVisibility(View.GONE);
        AbsListView v = (AbsListView) content();
        int pos = v.getSelectedItemPosition();
        String id = pos >= 0 && pos < items.size() ? items.get(pos).id : null;
        boolean was = !items.isEmpty();
        items = l;
        grid.setVisibility(tab != 4 && !l.isEmpty() ? View.VISIBLE : View.GONE);
        list.setVisibility(tab == 4 && !l.isEmpty() ? View.VISIBLE : View.GONE);
        if (tab == 4) songAd.notifyDataSetChanged(); else gridAd.notifyDataSetChanged();
        if (l.isEmpty()) return;
        int to = was ? Math.min(Math.max(pos, 0), l.size() - 1) : Math.min(lastPos[tab], l.size() - 1);
        if (id != null) for (int i = 0; i < l.size(); i++) if (id.equals(l.get(i).id)) { to = i; break; }
        v.setSelection(to);
    }

    private void open(AmLib.Item i) {
        if (i.kind.startsWith("artist")) {
            if (i.url.isEmpty()) Toast.makeText(this, "Interpret není v katalogu Apple Music", Toast.LENGTH_SHORT).show();
            else startActivity(BrowseActivity.page(this, i.url, i.title));
            return;
        }
        if (i.kind.startsWith("song")) { playSong(i); return; }
        if (i.kind.startsWith("station")) {
            if (!i.url.isEmpty()) { Toast.makeText(this, "Pouštím: " + i.title, Toast.LENGTH_SHORT).show(); AmPlay.get(this).url(i.url); }
            return;
        }
        startActivity(TracksActivity.open(this, i));
    }

    /** Podržet OK na dlaždici = rovnou přehrát od začátku. */
    private void hold(AmLib.Item i) {
        if (i.kind.startsWith("playlist")) AmPlay.get(this).playlist(i, null, null);
        else if (!i.url.isEmpty() && !i.kind.startsWith("artist")) AmPlay.get(this).url(i.url);
        else return;
        Toast.makeText(this, "Pouštím: " + i.title, Toast.LENGTH_SHORT).show();
    }

    private void playSong(AmLib.Item t) {
        if (t.url.isEmpty()) { Toast.makeText(this, "Skladba není v katalogu Apple Music", Toast.LENGTH_SHORT).show(); return; }
        AmPlay.get(this).url(t.url);
    }

    @Override void playingChanged() { if (tab == 4) songAd.notifyDataSetChanged(); }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        super.onActivityResult(req, res, d);
        if (req == REQ_LOGIN && res == RESULT_OK) { checked = false; load(); }
        String q = Search.voiceResult(req, res, d);
        if (q != null) search(q);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        // Zpět z hloubky seznamu = nejdřív nahoru na záložky, až pak ven
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && content().hasFocus()) {
            if (e.getAction() == KeyEvent.ACTION_UP) tabs[tab].requestFocus();
            return true;
        }
        if (move(e.getKeyCode(), e.getAction() == KeyEvent.ACTION_DOWN)) return true;
        return super.dispatchKeyEvent(e);
    }

    /** Přechody lišta ↔ obsah ↔ Právě hraje napevno: systém by hledal i mezi dlaždicemi odscrollovanými pod lištou. */
    private boolean move(int k, boolean down) {
        View f = getCurrentFocus();
        if (f == null) return false;
        int at = top.indexOfChild(f);
        boolean up = k == KeyEvent.KEYCODE_DPAD_UP, dn = k == KeyEvent.KEYCODE_DPAD_DOWN;
        if (at >= 0) {
            if (up) return true;
            if (dn) { if (down) (login.isShown() ? login : items.isEmpty() ? bar : content()).requestFocus(); return true; }
            int d = k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
            if (d == 0) return false;
            if (down) for (int i = at + d; i >= 0 && i < top.getChildCount(); i += d) {
                View v = top.getChildAt(i);
                if (v.isFocusable() && v.getVisibility() == View.VISIBLE) { v.requestFocus(); break; }
            }
            return true;
        }
        if (f == bar) {
            if (up && down) (login.isShown() ? login : items.isEmpty() ? tabs[tab] : content()).requestFocus();
            return up || dn || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
        }
        if (f == login) {
            if (down && (up || dn)) (up ? tabs[tab] : bar).requestFocus();
            return up || dn;
        }
        boolean first, last;
        if (tab == 0) { first = home.first(); last = home.last(); }
        else {
            int p = ((AbsListView) content()).getSelectedItemPosition(), c = tab == 4 ? 1 : COLS, n = items.size();
            first = p < c;
            last = p / c == (n - 1) / c;
        }
        if (up && first) { if (down) tabs[tab].requestFocus(); return true; }
        if (dn && last) { if (down) bar.requestFocus(); return true; }
        return false;
    }

    private final class GridAdapter extends BaseAdapter {
        @Override public int getCount() { return tab == 4 || tab == 0 ? 0 : items.size(); }
        @Override public Object getItem(int p) { return items.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int p) { return items.get(p).kind.startsWith("artist") ? 1 : 0; }
        @Override public View getView(int p, View v, ViewGroup parent) {
            AmLib.Item i = items.get(p);
            Cell c = v instanceof Cell ? (Cell) v : tile(px(126), getItemViewType(p) == 1);
            c.title.setText(i.title);
            c.sub.setText(subtitle(i));
            bindArt(c.art, i.art(300));
            return c;
        }
    }

    private final class SongAdapter extends BaseAdapter {
        @Override public int getCount() { return tab == 4 ? items.size() : 0; }
        @Override public Object getItem(int p) { return items.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int p, View v, ViewGroup parent) {
            Cell c = v instanceof Cell ? (Cell) v : trackRow();
            bindTrack(c, items.get(p), p);
            return c;
        }
    }
}
