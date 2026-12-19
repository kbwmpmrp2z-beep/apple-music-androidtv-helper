package home.ovladac.tv;

import android.graphics.Color;
import android.os.Bundle;
import android.os.Message;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Přihlášení k Apple Music na oficiální stránce Applu (music.apple.com). Aplikace nečte, co se do stránky píše,
 * jen se ptá webu, jestli už je přihlášeno; přihlášení drží cookies webu na TV.
 */
public class LoginActivity extends LibBase {
    private FrameLayout frame;
    private WebView web, popup;
    private boolean opened;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        AmLib.get(this).release();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(Color.BLACK);
        frame = new FrameLayout(this);
        col.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView help = text(13, 0xCCFFFFFF, false);
        help.setPadding(px(24), px(8), px(24), px(8));
        help.setText("Stránka Applu  ·  OK na tlačítku Sign In  ·  ↑↓ = další pole, OK = potvrdit, Zpět = zavřít  ·  po přihlášení se knihovna otevře sama");
        col.addView(help);
        setContentView(col);

        web = AmLib.newWeb(this);
        web.getSettings().setSupportMultipleWindows(true);
        web.getSettings().setJavaScriptCanOpenWindowsAutomatically(true);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onCreateWindow(WebView v, boolean dialog, boolean gesture, Message m) {
                popup = AmLib.newWeb(LoginActivity.this);
                popup.setWebViewClient(new WebViewClient());
                popup.setWebChromeClient(new WebChromeClient() {
                    @Override public void onCloseWindow(WebView w) { closePopup(); }
                });
                frame.addView(popup, new FrameLayout.LayoutParams(-1, -1));
                popup.requestFocus();
                ((WebView.WebViewTransport) m.obj).setWebView(popup);
                m.sendToTarget();
                return true;
            }
        });
        frame.addView(web, new FrameLayout.LayoutParams(-1, -1));
        web.requestFocus();
        web.loadUrl(AmLib.HOME);
        h.postDelayed(poll, 1500);
    }

    private void closePopup() {
        if (popup == null) return;
        frame.removeView(popup);
        popup.destroy();
        popup = null;
        web.requestFocus();
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (web == null) return;
            web.evaluateJavascript(AmLib.AUTH_JS, v -> {
                if (web == null) return;
                if ("\"yes\"".equals(v)) {
                    Log.i(NavService.TAG, "Knihovna: přihlášeno");
                    CookieManager.getInstance().flush();
                    Toast.makeText(LoginActivity.this, "Přihlášeno, načítám knihovnu", Toast.LENGTH_SHORT).show();
                    setResult(RESULT_OK);
                    finish();
                    return;
                }
                // vybrat tlačítko Sign In, stisknout ho musí člověk (klik ze skriptu stránku rozhodí)
                if ("\"no\"".equals(v) && !opened) web.evaluateJavascript(
                        "(function(){var b=document.querySelector('[data-testid=sign-in-button]');if(!b)return 0;b.focus();return document.activeElement===b?1:0})()",
                        r -> opened = opened || "1".equals(r));
                h.postDelayed(poll, 1000);
            });
        }
    };

    /** Šipky ve stránce nic nedělají → nahoru / dolů = předchozí / další pole (Tab). */
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_CENTER) {
            boolean up = k == KeyEvent.KEYCODE_DPAD_UP;
            return super.dispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(),
                    k == KeyEvent.KEYCODE_DPAD_CENTER ? KeyEvent.KEYCODE_ENTER : KeyEvent.KEYCODE_TAB, e.getRepeatCount(),
                    up ? KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON : 0));
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public boolean onKeyDown(int k, KeyEvent e) {
        if (k == KeyEvent.KEYCODE_BACK && popup != null) { closePopup(); return true; }
        return super.onKeyDown(k, e);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        h.removeCallbacksAndMessages(null);
        closePopup();
        if (web != null) { frame.removeView(web); web.destroy(); web = null; }
    }
}
