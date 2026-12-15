package home.ovladac.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Veřejné stránky music.apple.com (hledání, interpret, album, playlist): server do nich vkládá JSON
 * `serialized-server-data` se sekcemi a položkami (název, obal, odkaz). Bez přihlášení a bez tokenu.
 * Není to oficiální API – když Apple změní strukturu stránky, vrátí se prázdný seznam.
 */
final class AmWeb {
    static final String STORE = "cz";

    static final class Item {
        String kind, title, sub, art, url;
        boolean playable() { return !"artist".equals(kind); }
    }

    static final class Section {
        String title, kind;
        final List<Item> items = new ArrayList<>();
    }

    /** Videa a kurátory TV obrazovka hudby nepouští. */
    private static final Set<String> SKIP = Set.of("musicVideo", "artistUploadedVideo", "uploadedVideo",
            "appleCurator", "curator", "editorialItem", "socialProfile", "recordLabel", "concert");

    static String searchUrl(String term) {
        try {
            return "https://music.apple.com/" + STORE + "/search?term=" + URLEncoder.encode(term, "UTF-8").replace("+", "%20") + "&l=cs";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Stanice: ra.<id skladby> = rádio ze skladby, ra.a-<id interpreta> = rádio interpreta. */
    static String stationUrl(String stationId) {
        return "https://music.apple.com/" + STORE + "/station/radio/" + stationId;
    }

    /** Id skladby z odkazu …/album/…/123?i=456 → 456; id interpreta z …/artist/…/789 → 789. */
    static String songId(String url) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[?&]i=(\\d+)").matcher(url);
        return m.find() ? m.group(1) : null;
    }

    static String artistId(String url) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("/artist/[^/]+/(\\d+)").matcher(url);
        return m.find() ? m.group(1) : null;
    }

    static String withCs(String url) {
        if (url.contains("l=cs")) return url;
        return url + (url.contains("?") ? "&" : "?") + "l=cs";
    }

    static List<Section> load(String url) throws Exception {
        String html = fetch(withCs(url));
        int a = html.indexOf("id=\"serialized-server-data\"");
        if (a < 0) throw new IllegalStateException("stránka bez dat");
        a = html.indexOf('>', a) + 1;
        int b = html.indexOf("</script>", a);
        JSONObject d = new JSONObject(html.substring(a, b));
        JSONObject root = d.getJSONArray("data").getJSONObject(0).getJSONObject("data");
        JSONArray secs = root.optJSONArray("sections");
        List<Section> out = new ArrayList<>();
        if (secs == null) return out;
        for (int i = 0; i < secs.length(); i++) {
            JSONObject sec = secs.optJSONObject(i);
            if (sec == null) continue;
            JSONArray items = sec.optJSONArray("items");
            if (items == null || items.length() == 0) continue;
            Section s = new Section();
            String id = str(sec, "id"), ik = str(sec, "itemKind");
            if (id == null) id = "";
            if (id.contains("Footer") || id.startsWith("spacer") || "spacer".equals(ik)
                    || (ik != null && (ik.contains("Footer") || ik.contains("calendarEvent")))) continue;
            JSONObject hdr = sec.optJSONObject("header");
            JSONObject hi = hdr == null ? null : hdr.optJSONObject("item");
            s.title = hi == null ? null : str(hi, "title");
            for (int j = 0; j < items.length(); j++) collect(items.optJSONObject(j), s.items);
            if (id.contains("ArtistDetailHeader")) {      // hlavička interpreta → jeho rádio
                for (Item it : s.items) {
                    String aid = artistId(it.url);
                    if (aid == null) continue;
                    it.kind = "radioStation";
                    it.url = stationUrl("ra.a-" + aid);
                    it.sub = "Rádio interpreta";
                }
                s.items.removeIf(it -> !"radioStation".equals(it.kind));
                s.title = "Rádio interpreta";
            }
            if (s.items.isEmpty()) continue;
            s.kind = s.items.get(0).kind;
            if (s.title == null) s.title = defaultTitle(id, s);
            out.add(s);
        }
        return out;
    }

    /** Položka přímo, nebo vnořená: Top skladby (featuredContent + tracks), To nejlepší (squareLockup / horizontalLockup). */
    private static void collect(JSONObject o, List<Item> out) {
        if (o == null) return;
        Item direct = item(o);
        if (direct != null) { addUnique(out, direct); return; }
        JSONObject fc = o.optJSONObject("featuredContent");
        if (fc != null) { Item f = item(fc); if (f != null) addUnique(out, f); }
        JSONArray tracks = o.optJSONArray("tracks");
        if (tracks != null) for (int i = 0; i < tracks.length(); i++) { Item t = item(tracks.optJSONObject(i)); if (t != null) addUnique(out, t); }
        for (String k : new String[]{"squareLockup", "lockup", "horizontalLockup", "item"}) {
            Item w = item(o.optJSONObject(k));
            if (w != null) { addUnique(out, w); break; }
        }
    }

    private static void addUnique(List<Item> l, Item it) {
        for (Item x : l) if (x.url.equals(it.url)) return;
        l.add(it);
    }

    private static Item item(JSONObject o) {
        if (o == null) return null;
        JSONObject cd = o.optJSONObject("contentDescriptor");
        if (cd == null) return null;
        Item it = new Item();
        it.kind = str(cd, "kind");
        it.url = str(cd, "url");
        if (it.kind == null || it.url == null || SKIP.contains(it.kind)) return null;
        it.title = str(o, "title");
        if (it.title == null) it.title = firstTitle(o.optJSONArray("titleLinks"));
        if (it.title == null) it.title = str(o, "accessibilityLabel");
        if (it.title == null) return null;
        it.sub = str(o, "subtitle");
        if (it.sub == null) it.sub = joinTitles(o.optJSONArray("subtitleLinks"));
        JSONObject art = o.optJSONObject("artwork");
        JSONObject dict = art == null ? null : art.optJSONObject("dictionary");
        String tpl = dict == null ? null : str(dict, "url");
        if (tpl != null) {
            String crop = dict.has("defaultCropCode") ? str(dict, "defaultCropCode") : "bb";
            it.art = tpl.replace("{w}", "400").replace("{h}", "400").replace("{c}", crop == null ? "bb" : crop).replace("{f}", "jpg");
        }
        return it;
    }

    private static String defaultTitle(String id, Section s) {
        String[][] byId = {
                {"top-search", "Nejlepší výsledky"}, {"radio_episode", "Rádio – pořady"},
                {"detail-header", "album".equals(s.kind) ? "Celé album" : "Celý playlist"},
                {"track-list", "Skladby"}, {"more-by-artist", "Další od interpreta"}, {"appears-on", "Je v playlistech"},
                {"you-might-also-like", "Mohlo by se vám líbit"}, {"featured-artists", "Interpreti"},
                {"TopSongs", "Top skladby"}, {"Essentials", "To nejlepší"}, {"ArtistSingles", "Singly a EP"},
                {"LiveAlbums", "Živá alba"}, {"CompilationAlbums", "Kompilace"}, {"ArtistPlaylists", "Playlisty"},
                {"MoreToHear", "Rádio"}, {"SimilarArtists", "Podobní interpreti"}, {".Albums-", "Alba"},
                {"AppearsOn", "Hostuje na"}, {"LatestRelease", "Nejnovější"},
        };
        for (String[] m : byId) if (id.contains(m[0])) return m[1];
        switch (s.kind) {
            case "artist": return "Interpreti";
            case "album": return "Alba";
            case "song": return "Skladby";
            case "playlist": return "Playlisty";
            case "radioStation": case "station": return "Rádio – stanice";
            default: return "";
        }
    }

    private static String firstTitle(JSONArray a) {
        if (a == null || a.length() == 0) return null;
        JSONObject o = a.optJSONObject(0);
        return o == null ? null : str(o, "title");
    }

    private static String joinTitles(JSONArray a) {
        if (a == null || a.length() == 0) return null;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            String t = o == null ? null : str(o, "title");
            if (t == null) continue;
            if (b.length() > 0) b.append(", ");
            b.append(t);
        }
        return b.length() == 0 ? null : b.toString();
    }

    /** optString vrací pro JSON null text „null“ – tady null. */
    private static String str(JSONObject o, String k) {
        if (o == null || !o.has(k) || o.isNull(k)) return null;
        String s = o.optString(k, null);
        return s == null || s.isEmpty() ? null : s;
    }

    private static String fetch(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(12000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15");
        c.setRequestProperty("Accept-Language", "cs-CZ,cs;q=0.9,en;q=0.5");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(1 << 20);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString(StandardCharsets.UTF_8.name());
        } finally {
            c.disconnect();
        }
    }
}
