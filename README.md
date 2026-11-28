# TV Remote Helper for Apple Music on Android TV

A small accessibility + VPN helper that makes the **official Apple Music Android app** usable on an Android TV /
Google TV with a normal remote — and makes it stream **lossless (ALAC) over Ethernet**.

Tested on a Xiaomi MiTV-MOEU0 (Google TV, Android 14) with Apple Music 7.0.3, eARC to a Yamaha AV receiver.
Nothing else is tested. Code comments and log messages are in Czech.

> Not affiliated with Apple. It does **not** modify the Apple Music app, its signature or its DRM, and it contains
> no Apple code. You need your own Apple Music subscription and the official app.

## Why

Apple Music for Android is a phone app. On a TV:

1. **Lossless only on Wi-Fi.** The app decides streaming quality from `NetworkCapabilities.TRANSPORT_WIFI`
   (or cellular). Ethernet counts as neither, so a wired TV gets AAC 256 kbps even with *Lossless* switched on.
2. **No remote navigation.** The UI is built for touch; arrow keys only move between the bottom tabs.
3. **Portrait.** The app locks itself to portrait when the smallest screen width is below 600 dp
   (1080p TVs at 320 dpi = 540 dp).

## What it does

### Lossless over Ethernet (`WifiVpn`)
A per-app VPN that only covers Apple Music and tunnels nothing:

- the helper keeps Wi-Fi connected next to Ethernet (`ConnectivityManager.requestNetwork`, `TRANSPORT_WIFI`);
- it creates a VPN allowed only for `com.apple.android.music`, with the Wi-Fi network as its *underlying network*,
  so Android reports Apple Music's network as `WIFI|VPN`;
- it adds the default routes `0.0.0.0/0` and `::/0` and excludes both halves of each (`excludeRoute`, API 33),
  so nothing enters the tunnel and Apple Music's traffic still goes out over the default network (Ethernet).

Result on the test TV: `SVAudioRendererNative: Initialize ALAC` (24-bit), all data over Ethernet, 0 bytes over Wi-Fi.
Apple Music reads the network type when it starts, so restart it once after the VPN comes up.
With *Spatial Audio* on, Dolby Atmos tracks are passed through as E-AC-3 JOC over HDMI eARC.

### Remote navigation (`NavService`, accessibility service)
- **Arrow keys** move a white/red focus frame over clickable elements of Apple Music (cards, songs, `⋮`,
  mini player, tabs). **OK** = click, **hold OK** = long click. Back, media and volume keys go to the app.
- On this TV **accessibility gestures are cancelled** (even a single tap), so scrolling uses node actions only:
  `ACTION_SHOW_ON_SCREEN` to reveal the selected element, `ACTION_SCROLL_FORWARD/BACKWARD` to page at the edge.
- When the full-screen player is open, navigation stays inside it (`player_fragments_host` / `player_root`,
  visible thanks to `flagIncludeNotImportantViews`).
- The accessibility tree is read on a background thread (Apple Music answers in 20 ms – 2 s).

| Key | Action (only while Apple Music is in front) |
|---|---|
| Yellow / 5 / Menu | open / close *Now Playing* |
| Red / Green | previous / next track |
| 4 / ⏪ — 6 / ⏩ | seek −10 s / +10 s (player `SeekBar`, `ACTION_SET_PROGRESS`) |
| Blue | play / pause |
| ← → on the seek bar | seek −10 s / +10 s |

## Install

Requires Android 13+ (`excludeRoute`), ADB, JDK 17 and the Android SDK (platform 34).

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell appops set home.ovladac.tv ACTIVATE_VPN allow      # VPN without the consent dialog
```

Enable the accessibility service by **appending** it to the existing list (do not overwrite other services),
a few seconds after installing, then read the list back:

```bash
adb shell settings get secure enabled_accessibility_services
adb shell settings put secure enabled_accessibility_services "<existing list>:home.ovladac.tv/.NavService"
adb shell settings get secure enabled_accessibility_services
```

Landscape / tablet layout: *Settings → System → Developer options → Smallest width* to 600 dp or more
(or `adb shell wm density 280` on a 1080p TV). This applies to the whole TV; an app cannot switch it per app
on Android 14 (hidden API).

Apple Music itself: install the official APK (Google Play does not offer it to TVs) and verify Apple's signature
with `apksigner verify --print-certs` — the signer must be `CN=Apple Inc`.

Debugging: `adb shell setprop log.tag.OvladacTV VERBOSE` and `adb logcat -s OvladacTV`.
Keys injected with `adb shell input keyevent` do not reach accessibility services — test with a real remote.

## Limitations

- Built for Apple Music only (`NavService.APPS`); the navigation heuristics are tuned to its layout.
- On TVs that accept accessibility gestures, a cursor-style tool may work better.
- The first/last row can stay partly under the floating tab bar / mini player (the list treats it as visible).
- If Wi-Fi drops, Apple Music falls back to AAC until it is restarted with Wi-Fi back.

## Related

- [AMTV](https://github.com/megarohas/apple-music-android-tv) — TV interface over Apple's web player
  (AAC only; the web player has no lossless or Atmos).
- [MATVT](https://github.com/virresh/matvt) — mouse cursor for Android TV (uses accessibility gestures).

## License

MIT — see [LICENSE](LICENSE).
