package home.ovladac.tv;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Osobní knihovna Apple Music. Na pozadí běží oficiální web music.apple.com (přihlášený na stránce Applu)
 * a data vydává jeho vlastní rozhraní MusicKit – aplikace přístupový klíč nečte, neukládá ani nikam neposílá.
 * Seznamy se ukládají na TV, takže se příště ukážou hned a na pozadí se jen obnoví. Vše na hlavním vlákně.
 */
final class AmLib {
    private static final String TAG = NavService.TAG;
    static final String HOME = "https://music.apple.com/cz/new";
    static final String NOT_SIGNED = "NOT_SIGNED";
    private static final long IDLE_MS = 90_000;          // pak se web z paměti TV uvolní

    static final class Item {
        String kind = "", id = "", cat = "", title = "", sub = "", album = "", art = "", url = "", traits = "";
        long dur;

        JSONObject json() throws Exception {
            return new JSONObject().put("k", kind).put("id", id).put("c", cat).put("t", title).put("s", sub)
                    .put("al", album).put("art", art).put("u", url).put("q", traits).put("d", dur);
        }

        static Item of(JSONObject o) {
            Item i = new Item();
            i.kind = s(o, "k"); i.id = s(o, "id"); i.cat = s(o, "c"); i.title = s(o, "t"); i.sub = s(o, "s");
            i.album = s(o, "al"); i.art = s(o, "art"); i.url = s(o, "u"); i.traits = s(o, "q"); i.dur = o.optLong("d");
            return i;
        }

        private static String s(JSONObject o, String k) { return o.isNull(k) ? "" : o.optString(k, ""); }

        /** Obal ve velikosti px; šablona {w}x{h} nebo hotový odkaz. */
        String art(int px) {
            if (art.isEmpty()) return null;
            return art.contains("{w}") ? art.replace("{w}", "" + px).replace("{h}", "" + px)
                    .replace("{c}", "bb").replace("{f}", "jpg") : Images.sized(art, px);
        }
    }

    interface Done { void items(List<Item> items, boolean complete, String err); }

    private interface Raw { void done(JSONObject r, String err); }

    private static AmLib self;
    static AmLib get(Context c) {
        if (self == null) self = new AmLib(c.getApplicationContext());
        return self;
    }

    private final Context ctx;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Map<Integer, Raw> calls = new HashMap<>();
    private final List<Runnable> waiting = new ArrayList<>();
    private final List<Raw> waitingErr = new ArrayList<>();
    private WebView web;
    private boolean ready;
    private int nextId = 1, polls, unsigned;

    private AmLib(Context c) { ctx = c; }

    // ---------------------------------------------------------------- web na pozadí

    static WebView newWeb(Context c) {
        WebView w = new WebView(c);
        setup(w);
        return w;
    }

    @SuppressLint("SetJavaScriptEnabled")
    static void setup(WebView w) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setUserAgentString("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15");
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);   // přihlašovací okno Applu je rámec z apple.com
    }

    private void ensureWeb() {
        h.removeCallbacks(idle);
        h.postDelayed(idle, IDLE_MS);
        if (web != null) return;
        Log.i(TAG, "Knihovna: otevírám web Apple Music");
        ready = false;
        polls = unsigned = 0;
        web = newWeb(ctx);
        web.getSettings().setBlockNetworkImage(true);
        web.addJavascriptInterface(new Bridge(), "TVLIB");
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                String host = r.getUrl().getHost();               // obaly a videa stránky jen zdržují
                if (host != null && host.endsWith("mzstatic.com") && !r.getUrl().getPath().endsWith(".js"))
                    return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                return null;
            }
        });
        web.layout(0, 0, 1280, 720);
        web.loadUrl(HOME);
        h.postDelayed(poll, 700);
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (web == null || ready) return;
            web.evaluateJavascript(AUTH_JS, v -> {
                if (web == null || ready) return;
                if ("\"yes\"".equals(v)) {
                    Log.i(TAG, "Knihovna: web připravený");
                    ready = true;
                    List<Runnable> w = new ArrayList<>(waiting);
                    waiting.clear();
                    waitingErr.clear();
                    for (Runnable r : w) r.run();
                    return;
                }
                if ("\"no\"".equals(v) && ++unsigned > 8) { giveUp(NOT_SIGNED); return; }
                if (++polls > 90) { giveUp("Apple Music na webu neodpovídá"); return; }
                h.postDelayed(poll, 500);
            });
        }
    };

    /** yes = přihlášeno, no = web běží bez přihlášení, wait = ještě se načítá. */
    static final String AUTH_JS = "(function(){try{var m=MusicKit.getInstance();return m?(m.isAuthorized?'yes':'no'):'wait'}catch(e){return 'wait'}})()";

    private void giveUp(String err) {
        Log.w(TAG, "Knihovna: " + err);
        List<Raw> w = new ArrayList<>(waitingErr);
        release();
        for (Raw r : w) r.done(null, err);
    }

    private boolean kept;
    /** Právě hraje potřebuje web po ruce kvůli textům dalších skladeb. */
    void keep(boolean on) { kept = on; h.removeCallbacks(idle); h.postDelayed(idle, IDLE_MS); }

    private final Runnable idle = new Runnable() {
        @Override public void run() {
            if (kept || !calls.isEmpty() || !waiting.isEmpty()) { h.postDelayed(this, 10_000); return; }
            release();
        }
    };

    static boolean known(Context c) { return new File(c.getFilesDir(), "knihovna").exists(); }

    /** Uvolní web z paměti (přihlášení zůstává v cookies). */
    void release() {
        h.removeCallbacks(idle);
        h.removeCallbacks(poll);
        waiting.clear();
        waitingErr.clear();
        calls.clear();
        ready = false;
        if (web != null) { web.destroy(); web = null; }
    }

    private final class Bridge {
        @JavascriptInterface public void done(int id, String json) {
            h.post(() -> {
                Raw r = calls.remove(id);
                if (r == null) return;
                try { r.done(new JSONObject(json), null); } catch (Exception e) { r.done(null, e.toString()); }
            });
        }
        @JavascriptInterface public void fail(int id, String msg) {
            h.post(() -> {
                Raw r = calls.remove(id);
                if (r != null) r.done(null, msg);
            });
        }
    }

    private void call(String path, JSONObject params, Raw cb) {
        js("(" + CALL_JS + ")", JSONObject.quote(path) + "," + params, cb);
    }

    private void js(String fn, String args, Raw cb) {
        ensureWeb();
        if (!ready) {
            waiting.add(() -> js(fn, args, cb));
            waitingErr.add(cb);
            return;
        }
        int id = nextId++;
        calls.put(id, cb);
        h.postDelayed(() -> { Raw r = calls.remove(id); if (r != null) r.done(null, "vypršel čas"); }, 25_000);
        web.evaluateJavascript(fn + "(" + id + "," + args + ")", null);
    }

    interface Text { void done(JSONObject lyrics, String err); }

    /** Text písně s časy slov; bez čísla se skladba najde v katalogu podle názvu a interpreta. null bez chyby = text není. */
    void lyrics(String id, String title, String artist, Text done) {
        File f = id == null ? null : new File(file("text." + id).getPath());
        if (f != null && f.exists()) {
            try { done.done(new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)), null); return; } catch (Exception ignored) {}
        }
        js("(" + LYR_JS + ")", JSONObject.quote(id == null ? "" : id) + "," + JSONObject.quote(title) + "," + JSONObject.quote(artist == null ? "" : artist), (r, err) -> {
            boolean has = r != null && r.optJSONArray("lines") != null && r.optJSONArray("lines").length() > 0;
            Log.i(TAG, "Text: " + (has ? r.optString("kind") + ", řádků " + r.optJSONArray("lines").length() : err == null ? "není" : err));
            if (has && f != null) try (FileOutputStream o = new FileOutputStream(f)) { o.write(r.toString().getBytes(StandardCharsets.UTF_8)); } catch (Exception ignored) {}
            done.done(has ? r : null, err);
        });
    }

    private static final String LYR_JS = "async function(id,cat,title,artist){try{const api=MusicKit.getInstance().api,S='/v1/catalog/cz/';"
            + "const low=s=>String(s||'').trim().toLowerCase();"
            + "if(!cat){const r=(await api.music(S+'search',{term:title+' '+artist,types:'songs',limit:5})).data;"
            + "const l=((r.results||{}).songs||{}).data||[];const m=l.find(x=>low(x.attributes.name)===low(title)&&low(x.attributes.artistName)===low(artist));cat=m?m.id:''}"
            + "let t='';for(const k of ['syllable-lyrics','lyrics']){if(!cat||t)break;try{const d=((await api.music(S+'songs/'+cat+'/'+k)).data.data||[])[0];t=(d&&d.attributes.ttml)||''}catch(e){}}"
            + "if(!t){TVLIB.done(id,'{}');return}"
            + "const x=new DOMParser().parseFromString(t,'text/xml'),kind=x.documentElement.getAttribute('itunes:timing')||'None';"
            + "const ms=s=>s==null?-1:Math.round(s.split(':').reduce((a,v)=>a*60+parseFloat(v),0)*1000);"
            + "const words=(e,bg)=>{const w=[];for(const n of e.childNodes){if(n.nodeType===3){const s=n.textContent.replace(/\\s+/g,' ');if(w.length)w[w.length-1][2]+=s;else if(s.trim())w.push([ms(e.getAttribute('begin')),ms(e.getAttribute('end')),s])}"
            + "else if(n.nodeType===1){const r=n.getAttribute('ttm:role');if(r==='x-bg')bg.push(n);else if(r)continue;else w.push([ms(n.getAttribute('begin')),ms(n.getAttribute('end')),n.textContent])}}return w};"
            + "const out=[];for(const p of x.getElementsByTagName('p')){const bg=[],w=words(p,bg);if(w.length)out.push({b:ms(p.getAttribute('begin')),e:ms(p.getAttribute('end')),w});"
            + "for(const g of bg){const v=words(g,[]);if(v.length)out.push({b:v[0][0],e:v[v.length-1][1],bg:true,w:v})}}"
            + "TVLIB.done(id,JSON.stringify({kind,timed:kind!=='None',lines:out}))}catch(e){TVLIB.fail(id,String((e&&(e.message||e.name))||e))}}";

    /** Z odpovědi Applu jen to, co obrazovka potřebuje. */
    private static final String CALL_JS = "async function(id,path,params){try{"
            + "const r=(await MusicKit.getInstance().api.music(path,params)).data;"
            + "const all=(r.data||[]).flatMap(d=>{if(d.type!=='personal-recommendation')return[[d,'']];"
            + "const n=((d.attributes||{}).title||{}).stringForDisplay||'';return(((d.relationships||{}).contents||{}).data||[]).map(x=>[x,n])});"
            + "const out=all.filter(x=>x[0]&&x[0].attributes).map(([d,row])=>{"
            + "const rel=d.relationships||{},c=((rel.catalog||{}).data||[])[0]||null,a=d.attributes||{},b=(c&&c.attributes)||{},p=a.playParams||{};"
            + "return{k:String(d.type||'').replace('library-',''),id:d.id,c:(c&&c.id)||p.catalogId||p.globalId||(String(d.type).startsWith('library-')?'':d.id),"
            + "t:a.name||b.name||'',s:a.artistName||b.artistName||a.curatorName||'',al:row||a.albumName||b.albumName||'',"
            + "art:((a.artwork||{}).url)||((b.artwork||{}).url)||'',u:String(b.url||a.url||'').replace(/[?&]l=cs$/,''),d:a.durationInMillis||b.durationInMillis||0,"
            + "q:(b.audioTraits||a.audioTraits||[]).join(' ')}});"
            + "TVLIB.done(id,JSON.stringify({items:out,n:(r.data||[]).length,next:!!r.next,total:(r.meta||{}).total||0}))"
            + "}catch(e){TVLIB.fail(id,String((e&&(e.message||e.name))||e))}}";

    // ---------------------------------------------------------------- seznamy

    /**
     * Seznam z knihovny po stránkách: nejdřív uložená kopie z TV, pak čerstvá data.
     * done se volá opakovaně; complete = poslední volání.
     */
    void list(String path, int page, int max, Done done) {
        List<Item> saved = read(path);
        if (saved != null) done.items(saved, false, null);
        // rozběh webu na chvíli zablokuje obrazovku → nejdřív nechat vykreslit uloženou kopii
        h.postDelayed(() -> page(path, page, max, 0, new ArrayList<>(), saved != null, done), web == null && saved != null ? 1200 : 0);
    }

    private void page(String path, int page, int max, int offset, List<Item> acc, boolean hasSaved, Done done) {
        JSONObject p = new JSONObject();
        try {
            p.put("limit", page).put("offset", offset).put("include", "catalog").put("l", "cs");
        } catch (Exception ignored) {}
        call(path, p, (r, err) -> {
            if (err != null && acc.isEmpty() && err.contains("404")) { r = new JSONObject(); err = null; }   // prázdný playlist
            if (err != null) {
                Log.w(TAG, "Knihovna: " + path + " +" + offset + ": " + err);
                done.items(null, true, err);
                return;
            }
            JSONArray a = r.optJSONArray("items");
            int n = a == null ? 0 : a.length(), raw = r.optInt("n", n);
            for (int i = 0; i < n; i++) acc.add(Item.of(a.optJSONObject(i)));
            boolean more = r.optBoolean("next") && raw > 0 && acc.size() < max;
            if (more) {
                if (!hasSaved) done.items(new ArrayList<>(acc), false, null);
                page(path, page, max, offset + raw, acc, hasSaved, done);
                return;
            }
            Log.i(TAG, "Knihovna: " + path + " – " + acc.size());
            write(path, acc);
            done.items(acc, true, null);
        });
    }

    private File file(String path) {
        File d = new File(ctx.getFilesDir(), "knihovna");
        d.mkdirs();
        return new File(d, path.replaceAll("[^A-Za-z0-9.-]", "_") + ".json");
    }

    private List<Item> read(String path) {
        try {
            File f = file(path);
            if (!f.exists()) return null;
            JSONArray a = new JSONArray(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            List<Item> l = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) l.add(Item.of(a.getJSONObject(i)));
            return l;
        } catch (Exception e) { return null; }
    }

    private void write(String path, List<Item> l) {
        try {
            JSONArray a = new JSONArray();
            for (Item i : l) a.put(i.json());
            File f = file(path), t = new File(f.getPath() + ".tmp");
            try (FileOutputStream o = new FileOutputStream(t)) { o.write(a.toString().getBytes(StandardCharsets.UTF_8)); }
            if (!t.renameTo(f)) Log.w(TAG, "Knihovna: uložení " + f.getName());
        } catch (Exception e) { Log.w(TAG, "Knihovna: uložení: " + e); }
    }

    static boolean same(List<Item> a, List<Item> b) {
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Item x = a.get(i), y = b.get(i);
            if (!x.id.equals(y.id) || !x.title.equals(y.title) || !x.art.equals(y.art)) return false;
        }
        return true;
    }
}
