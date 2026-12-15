package home.ovladac.tv;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Pomocný proces s právy „shell“: posouvá obsah tahem prstu, který službě přístupnosti tahle TV zakazuje
 * (nemá touchscreen/faketouch → dispatchGesture se vždy zruší). Spouští se z Macu přes ADB:
 *   adb shell "CLASSPATH=$(pm path home.ovladac.tv | cut -d: -f2) setsid app_process / home.ovladac.tv.TouchServer >/dev/null 2>&1 &"
 * Naslouchá na 127.0.0.1:{@link #PORT} (unixovou zásuvku shellu aplikace SELinux nepustí); přijme jen spojení
 * od aplikace Ovladač TV nebo shellu — uid klienta se zjistí z /proc/net/tcp(6).
 * Příkaz: "drag x y dx dy ms" → tah z (x,y) o (dx,dy) px, na konci podrží, aby seznam setrvačností neujel.
 */
public final class TouchServer {
    static final int PORT = 47321;
    private static Object im;
    private static Method inject;

    public static void main(String[] args) throws Exception {
        Class<?> c;
        try { c = Class.forName("android.hardware.input.InputManagerGlobal"); }       // Android 14
        catch (ClassNotFoundException e) { c = Class.forName("android.hardware.input.InputManager"); }
        im = c.getMethod("getInstance").invoke(null);
        inject = c.getMethod("injectInputEvent", InputEvent.class, int.class);
        int allowed = -1;
        try {
            allowed = (int) Class.forName("android.os.Process").getMethod("getUidForName", String.class)
                    .invoke(null, "home.ovladac.tv");
        } catch (Throwable ignored) {}
        if (allowed < 0) allowed = uidOf("home.ovladac.tv");
        ServerSocket server = new ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1"));
        System.out.println("TouchServer běží, povolené uid " + allowed);
        while (true) {
            Socket s = server.accept();
            try {
                int peer = uidOfPort(s.getPort());
                if (peer != allowed && peer != 2000) { s.close(); continue; }   // 2000 = shell (smí vkládat dotyky i tak)
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));
                OutputStream out = s.getOutputStream();
                String line;
                while ((line = in.readLine()) != null) {
                    String[] p = line.trim().split(" ");
                    String r = "?";
                    if (p.length == 6 && p[0].equals("drag")) {
                        drag(Float.parseFloat(p[1]), Float.parseFloat(p[2]), Float.parseFloat(p[3]), Float.parseFloat(p[4]),
                                Integer.parseInt(p[5]));
                        r = "ok";
                    } else if (p[0].equals("ping")) r = "pong";
                    out.write((r + "\n").getBytes()); out.flush();
                }
            } catch (Throwable t) {
                System.out.println("chyba: " + t);
            } finally { try { s.close(); } catch (Throwable ignored) {} }
        }
    }

    /** uid procesu, kterému patří místní TCP port (klientská strana spojení). */
    private static int uidOfPort(int port) {
        String local = String.format(":%04X", port), remote = String.format(":%04X", PORT);
        for (String f : new String[]{"/proc/net/tcp6", "/proc/net/tcp"}) {
            try {
                for (String l : Files.readAllLines(Paths.get(f))) {
                    String[] c = l.trim().split("\\s+");          // sl local remote st ... uid(7)
                    if (c.length > 7 && c[1].endsWith(local) && c[2].endsWith(remote)) return Integer.parseInt(c[7]);
                }
            } catch (Throwable ignored) {}
        }
        return -3;
    }

    private static int uidOf(String pkg) {
        try {
            Process pr = Runtime.getRuntime().exec(new String[]{"cmd", "package", "list", "packages", "-U", pkg});
            BufferedReader r = new BufferedReader(new InputStreamReader(pr.getInputStream()));
            String l;
            while ((l = r.readLine()) != null) {
                if (l.startsWith("package:" + pkg + " ")) return Integer.parseInt(l.substring(l.indexOf("uid:") + 4).split(",")[0].trim());   // „uid:10144,1010144“ (víc uživatelů)
            }
        } catch (Throwable ignored) {}
        return -2;
    }

    private static void drag(float x, float y, float dx, float dy, int ms) throws Exception {
        long down = SystemClock.uptimeMillis();
        send(down, down, MotionEvent.ACTION_DOWN, x, y);
        int steps = Math.max(8, ms / 16);
        for (int i = 1; i <= steps; i++) {
            float f = (float) i / steps;
            f = f * f * (3 - 2 * f);                                   // plynulý rozjezd i dojezd
            long t = down + (long) ms * i / steps;
            sleepUntil(t);
            send(down, t, MotionEvent.ACTION_MOVE, x + dx * f, y + dy * f);
        }
        for (int i = 1; i <= 6; i++) {                                 // podržet na místě → nulová rychlost, žádný dojezd
            long t = down + ms + 16L * i;
            sleepUntil(t);
            send(down, t, MotionEvent.ACTION_MOVE, x + dx, y + dy);
        }
        long t = SystemClock.uptimeMillis();
        send(down, t, MotionEvent.ACTION_UP, x + dx, y + dy);
    }

    private static void sleepUntil(long t) {
        long d = t - SystemClock.uptimeMillis();
        if (d > 0) SystemClock.sleep(d);
    }

    private static void send(long down, long t, int action, float x, float y) throws Exception {
        MotionEvent e = MotionEvent.obtain(down, t, action, x, y, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        inject.invoke(im, e, 2);                                       // 2 = počkat na dokončení
        e.recycle();
    }
}
