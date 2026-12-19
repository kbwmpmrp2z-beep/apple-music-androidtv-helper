package home.ovladac.tv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Skladby playlistu nebo alba z knihovny. OK = hraje přesně vybraná skladba, podržet OK = rádio podle ní. */
public class TracksActivity extends LibBase {
    private AmLib.Item src;
    private boolean album;
    private List<AmLib.Item> items = new ArrayList<>();
    private ListView list;
    private TextView info, count, playAll;
    private final Ad ad = new Ad();

    static Intent open(Activity from, AmLib.Item i) {
        String j = "{}";
        try { j = i.json().toString(); } catch (Exception ignored) {}
        return new Intent(from, TracksActivity.class).putExtra("item", j);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try { src = AmLib.Item.of(new JSONObject(getIntent().getStringExtra("item"))); } catch (Exception e) { finish(); return; }
        album = src.kind.startsWith("album");
        setContentView(build());
        playAll.requestFocus();
        load();
    }

    private View build() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackground(screen());
        LinearLayout r = new LinearLayout(this);
        r.setPadding(px(40), px(26), px(34), 0);
        col.addView(r, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        r.addView(left, new LinearLayout.LayoutParams(px(230), -1));
        ImageView art = cover(8, false);
        left.addView(art, new LinearLayout.LayoutParams(px(230), px(230)));
        bindArt(art, src.art(600));
        TextView t = text(21, Color.WHITE, true);
        t.setSingleLine(false);
        t.setMaxLines(2);
        t.setText(src.title);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = px(14);
        left.addView(t, tl);
        count = text(13, 0xA6FFFFFF, false);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.topMargin = px(6);
        left.addView(count, cl);
        playAll = pill("Přehrát od začátku", () -> play(null));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-2, -2);
        pl.topMargin = px(14);
        left.addView(playAll, pl);

        FrameLayout body = new FrameLayout(this);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(0, -1, 1);
        bl.leftMargin = px(28);
        r.addView(body, bl);
        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(new ColorDrawable(0));
        list.setVerticalScrollBarEnabled(false);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, px(16));
        list.setAdapter(ad);
        list.setOnItemClickListener((p, v, pos, id) -> play(items.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> { radio(items.get(pos)); return true; });
        body.addView(list, new FrameLayout.LayoutParams(-1, -1));
        info = text(16, 0xB3FFFFFF, false);
        info.setText("Načítám…");
        info.setSingleLine(false);
        body.addView(info, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        col.addView(bar(), new LinearLayout.LayoutParams(-1, -2));
        return col;
    }

    private void load() {
        String path = (src.id.startsWith("p.") || src.id.startsWith("l.") ? "/v1/me/library/" : "/v1/catalog/" + AmWeb.STORE + "/") + (album ? "albums/" : "playlists/") + src.id + "/tracks";
        AmLib.get(this).list(path, 100, 3000, (l, complete, err) -> {
            if (isDestroyed()) return;
            if (err != null) {
                if (items.isEmpty()) info.setText("Nepodařilo se načíst (" + (AmLib.NOT_SIGNED.equals(err) ? "nepřihlášeno" : err) + ")");
                return;
            }
            boolean first = items.isEmpty();
            if (!AmLib.same(items, l)) {
                int pos = list.getSelectedItemPosition();
                items = new ArrayList<>(l);
                ad.notifyDataSetChanged();
                if (!first && pos >= 0) list.setSelection(Math.min(pos, items.size() - 1));
            }
            info.setText(items.isEmpty() ? (complete ? "Prázdné" : "Načítám…") : "");
            long d = 0;
            for (AmLib.Item i : items) d += i.dur;
            count.setText((src.sub.isEmpty() ? "" : src.sub + "\n") + items.size() + (items.size() == 1 ? " skladba" : items.size() > 1 && items.size() < 5 ? " skladby" : " skladeb") + (d > 0 ? "  ·  " + (d >= 3600_000 ? d / 3600_000 + " h " : "") + d / 60_000 % 60 + " min" : "") + (complete ? "" : " …"));
            count.setSingleLine(false);
            if (first && !items.isEmpty() && playAll.isFocused()) focusPlaying();
        });
    }

    /** Po otevření rovnou do seznamu: na hrající skladbu, jinak na první. */
    private void focusPlaying() {
        int to = 0;
        for (int i = 0; i < items.size(); i++) if (AmPlay.isPlaying(playing, items.get(i))) { to = i; break; }
        final int p = to;
        list.requestFocus();
        list.post(() -> list.setSelectionFromTop(p, p == 0 ? 0 : px(120)));
    }

    private void play(AmLib.Item t) {
        AmPlay pl = AmPlay.get(this);
        if (!album) { pl.playlist(src, items, t); return; }
        String u = t != null ? t.url : src.url;
        if (u.isEmpty() && t == null && !items.isEmpty()) u = items.get(0).url;
        if (u.isEmpty()) { Toast.makeText(this, "Není v katalogu Apple Music", Toast.LENGTH_SHORT).show(); return; }
        pl.url(u);
    }

    @Override void playingChanged() { ad.notifyDataSetChanged(); }

    private final class Ad extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int p) { return items.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int p, View v, ViewGroup parent) {
            Cell c = v instanceof Cell ? (Cell) v : trackRow();
            bindTrack(c, items.get(p), p);
            return c;
        }
    }
}
