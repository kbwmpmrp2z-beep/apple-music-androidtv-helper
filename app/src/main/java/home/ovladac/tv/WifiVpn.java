package home.ovladac.tv;

import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.VpnService;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.net.InetAddress;

/**
 * „VPN“ jen pro Apple Music, která nic netuneluje: Apple Music pouští bezztrátový zvuk jen na Wi-Fi
 * (kód aplikace kontroluje NetworkCapabilities.TRANSPORT_WIFI) a Ethernet bere jako „nic“.
 *
 * Služba si vedle kabelu vyžádá připojenou Wi-Fi a založí VPN povolenou jen pro Apple Music, jejíž podkladová
 * síť je ta Wi-Fi → Android pak Apple Music hlásí síť typu VPN + WIFI. Všechny cesty z VPN jsou vyjmuté
 * (excludeRoute), takže do tunelu nic nejde a data Apple Music tečou normálně výchozí sítí (kabelem).
 */
public class WifiVpn extends VpnService {
    static final String APP = "com.apple.android.music";

    /** Mění se s každou změnou sítě pro Apple Music (ta pak první skladbu zase pustí v AAC, viz AmPlay). */
    static volatile int generation;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ConnectivityManager cm;
    private Network wifi;
    private ParcelFileDescriptor tun;

    private final ConnectivityManager.NetworkCallback wifiCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) {
            main.post(() -> { wifi = n; update("Wi-Fi připojená"); });
        }
        @Override public void onLost(Network n) {
            main.post(() -> { if (n.equals(wifi)) { wifi = null; update("Wi-Fi ztracená"); } });
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (cm == null) {
            cm = getSystemService(ConnectivityManager.class);
            // Požadavek drží Wi-Fi připojenou, i když je výchozí sítí kabel.
            cm.requestNetwork(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(), wifiCallback);
            establish();
        }
        return START_STICKY;
    }

    private void establish() {
        if (tun != null) return;
        try {
            Builder b = new Builder()
                    .setSession("Apple Music jako na Wi-Fi")
                    .addAllowedApplication(APP)
                    .addAddress("10.255.77.1", 32)
                    .addAddress("fd00:77::1", 128)
                    .setBlocking(false)
                    .setMetered(false);
            // Výchozí cesty (VPN tak „poskytuje internet“) a hned celé vyjmuté → do tunelu nejde nic.
            b.addRoute("0.0.0.0", 0);
            b.addRoute("::", 0);
            b.excludeRoute(new IpPrefix(InetAddress.getByName("0.0.0.0"), 1));
            b.excludeRoute(new IpPrefix(InetAddress.getByName("128.0.0.0"), 1));
            b.excludeRoute(new IpPrefix(InetAddress.getByName("::"), 1));
            b.excludeRoute(new IpPrefix(InetAddress.getByName("8000::"), 1));
            // DNS jako výchozí síť (dotazy jdou také mimo tunel).
            Network def = cm.getActiveNetwork();
            LinkProperties lp = def == null ? null : cm.getLinkProperties(def);
            if (lp != null) for (InetAddress d : lp.getDnsServers()) b.addDnsServer(d);
            if (wifi != null) b.setUnderlyingNetworks(new Network[] {wifi});
            tun = b.establish();
            Log.i(NavService.TAG, "VPN pro Apple Music: " + (tun != null ? "běží" : "NEPOVOLENA (appops ACTIVATE_VPN)"));
        } catch (Exception e) {
            Log.w(NavService.TAG, "VPN pro Apple Music nejde: " + e);
        }
    }

    private void update(String why) {
        if (tun == null) establish();
        // Bez Wi-Fi podkladová síť = výchozí (kabel) → Apple Music zase uvidí Ethernet a hraje AAC.
        setUnderlyingNetworks(wifi != null ? new Network[] {wifi} : null);
        generation++;
        Log.i(NavService.TAG, "VPN: " + why + ", podkladová síť " + (wifi != null ? wifi : "výchozí"));
    }

    @Override public void onRevoke() {
        stop();
        super.onRevoke();
    }

    @Override public void onDestroy() {
        stop();
        super.onDestroy();
    }

    private void stop() {
        if (cm != null) {
            try { cm.unregisterNetworkCallback(wifiCallback); } catch (RuntimeException ignored) {}
        }
        if (tun != null) {
            try { tun.close(); } catch (Exception ignored) {}
            tun = null;
        }
    }
}
