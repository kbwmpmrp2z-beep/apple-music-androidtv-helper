package home.ovladac.tv;

import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;

/** Klient pomocného procesu {@link TouchServer}: tah prstem, který službě přístupnosti TV zakazuje. Volat z vlákna na pozadí. */
final class Touch {
    private static final String TAG = "OvladacTV";
    /** Kolik px seznam „spolkne“, než pozná tah (touch slop) – změřeno 15. 12. 2026: tah 420 px → posun ~372 px. */
    static final int SLOP = 48;

    private Touch() {}

    /** Běží pomocník? (krátké „ping“ na 127.0.0.1, bez něj spojení hned odmítnuto) */
    static boolean available() {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", TouchServer.PORT), 200);
            s.setSoTimeout(500);
            s.getOutputStream().write("ping\n".getBytes());
            return "pong".equals(new BufferedReader(new InputStreamReader(s.getInputStream())).readLine());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Posune obsah o (dx, dy) px: kladné dx = obsah doleva (ukázat, co je vpravo), kladné dy = obsah nahoru.
     * Tah začíná v (x0, y0) — u vodorovného posunu na řádku vybrané karty. Vrací false, když pomocník neběží.
     */
    static boolean scrollBy(int x0, int y0, int dx, int dy) {
        int ddx = dx == 0 ? 0 : dx + (dx > 0 ? SLOP : -SLOP);
        int ddy = dy == 0 ? 0 : dy + (dy > 0 ? SLOP : -SLOP);
        int ms = Math.max(140, Math.min(300, Math.max(Math.abs(ddx), Math.abs(ddy)) / 2));
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", TouchServer.PORT), 500);
            s.setSoTimeout(3000);
            s.getOutputStream().write(("drag " + x0 + " " + y0 + " " + (-ddx) + " " + (-ddy) + " " + ms + "\n").getBytes());
            String r = new BufferedReader(new InputStreamReader(s.getInputStream())).readLine();
            return "ok".equals(r);
        } catch (Throwable t) {
            Log.d(TAG, "pomocník pro tah neběží: " + t.getMessage());
            return false;
        }
    }
}
