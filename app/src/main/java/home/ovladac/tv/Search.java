package home.ovladac.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/** Zadání hledání (klávesnice / hlas) a nedávná hledání – společné pro Hudbu a výsledky. */
final class Search {
    static final int REQ_VOICE = 41;
    private static final int MAX_RECENT = 12;
    /** Hlasové zadávání Google TV – napřímo, jinak se ukáže nabídka „Otevřít v“ (je tu i Google TTS). */
    private static final ComponentName KATNISS = new ComponentName("com.google.android.katniss",
            "com.google.android.apps.tvsearch.voice.voiceinput.VoiceInputActivity");

    static void keyboard(Activity a, Consumer<String> done) {
        EditText et = new EditText(a);
        et.setSingleLine(true);
        et.setHint("interpret, album, skladba, playlist…");
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        AlertDialog d = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Hledat v Apple Music")
                .setView(et)
                .setPositiveButton("Hledat", (x, y) -> submit(et, done))
                .setNegativeButton("Zrušit", null)
                .create();
        et.setOnEditorActionListener((v, action, ev) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                d.dismiss();
                submit(et, done);
                return true;
            }
            return false;
        });
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();
        et.requestFocus();
    }

    private static void submit(EditText et, Consumer<String> done) {
        String q = et.getText().toString().trim();
        if (!q.isEmpty()) done.accept(q);
    }

    static void voice(Activity a) {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Co hledat? Interpret, album, skladba…");
        Intent direct = new Intent(i).setComponent(KATNISS);
        try {
            if (a.getPackageManager().resolveActivity(direct, 0) != null) a.startActivityForResult(direct, REQ_VOICE);
            else a.startActivityForResult(i, REQ_VOICE);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(a, "Hlasové zadávání není k dispozici", Toast.LENGTH_SHORT).show();
        }
    }

    /** Výsledek z onActivityResult, nebo null. */
    static String voiceResult(int req, int res, Intent data) {
        if (req != REQ_VOICE || res != Activity.RESULT_OK || data == null) return null;
        ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        return r == null || r.isEmpty() ? null : r.get(0);
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("hudba", Context.MODE_PRIVATE); }

    static List<String> recent(Context c) {
        String s = prefs(c).getString("recent", "");
        List<String> l = new ArrayList<>();
        if (!s.isEmpty()) l.addAll(Arrays.asList(s.split("\n")));
        return l;
    }

    static void saveRecent(Context c, List<String> l) {
        prefs(c).edit().putString("recent", TextUtils.join("\n", l)).apply();
    }

    static void addRecent(Context c, String q) {
        List<String> l = recent(c);
        l.removeIf(x -> x.equalsIgnoreCase(q));
        l.add(0, q);
        while (l.size() > MAX_RECENT) l.remove(l.size() - 1);
        saveRecent(c, l);
    }
}
