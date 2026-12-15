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
- **Scrolling.** By default the list scrolls page by page at the screen edge (node actions). **Optional: by one item
  with the touch helper.** Apple Music's lists only offer *page* scrolling
  (`ACTION_SCROLL_FORWARD/BACKWARD`, no `ACTION_SCROLL_IN_DIRECTION`), and accessibility gestures are cancelled on TVs
  without a `touchscreen`/`faketouch` feature (`dispatchGesture` → `isTouchOrFaketouchDevice`). So a small helper,
  `TouchServer`, runs as the ADB shell user (`app_process`) and injects real touch drags with
  `InputManagerGlobal.injectInputEvent`. The list moves only as far as needed to show the selected card in full
  (up/down, and left/right in card rows, which do not report themselves as scrollable).
  - The helper listens on `127.0.0.1:47321` (SELinux blocks app → shell Unix sockets) and accepts only the
    Ovladač app's uid (or shell), looked up in `/proc/net/tcp6`. Command: `drag x y dx dy ms`; the drag holds at the
    end so the list does not fling.
  - Start it over ADB (again after every TV reboot): `tools/touch-start.sh <tv-ip>`.
  - The service checks every 30 s whether the helper answers; without it, it uses node actions right away
    (`ACTION_SHOW_ON_SCREEN`, then page at the edge).
- With the side menu (☰) open, the frame stays inside the menu (`drawer_nav_view`); same for the full-screen player.
- When the full-screen player is open, navigation stays inside it (`player_fragments_host` / `player_root`,
  visible thanks to `flagIncludeNotImportantViews`).
- The accessibility tree is read on a background thread (Apple Music answers in 20 ms – 2 s).

| Key | Action (only while Apple Music is in front) |
|---|---|
| Yellow | open the Music screen |
| 5 / Menu | open / close Apple Music's *Now Playing* (lyrics) |
| Red / Green | previous / next track |
| 4 / ⏪ — 6 / ⏩ | seek −10 s / +10 s (player `SeekBar`, `ACTION_SET_PROGRESS`) |
| Blue | play / pause |
| ← → on the seek bar | seek −10 s / +10 s |

### Music screen (`PlayerActivity`)
A TV-style screen that controls Apple Music through its **MediaSession** (Apple Music keeps playing, so lossless /
Atmos / the VPN are unchanged). Instant response and normal D-pad focus — no accessibility-tree reading.

- artwork, title, seek bar (←/→ ±10 s, hold = faster), previous / play-pause / next, ±10 s;
- Apple Music's own custom actions with its icons (favourite, shuffle, repeat, autoplay, add to library, create station);
- *Up next*: the queue with artwork, OK jumps to a song (`skipToQueueItem`);
- search by voice (`RecognizerIntent`) or keyboard → `playFromSearch`; recent searches as one-click chips;
- colour keys: red / green = previous / next, blue = play/pause, yellow = back to Apple Music.

Open it with the **yellow** key inside Apple Music, or from the app list ("Music" / "Hudba").
Apple Music refuses `MediaBrowser` connections from other apps (`onGetRoot` returns null), so its library cannot be
browsed here — browse in the app itself, play and control here. The session needs notification-listener access
(the listener is empty and reads nothing):

```bash
adb shell cmd notification allow_listener home.ovladac.tv/.MediaListener
```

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

Build outside iCloud Drive / synced folders: they create duplicate files in `build/` ("… 2.xml", "… 3.dex").

Debugging: `adb shell setprop log.tag.OvladacTV VERBOSE` and `adb logcat -s OvladacTV`.
Keys injected with `adb shell input keyevent` do not reach accessibility services. Debug builds accept
`adb shell am broadcast -a home.ovladac.tv.DEBUG_KEY --es key DOWN|UP|LEFT|RIGHT|OK` (sender needs `DUMP`, i.e. ADB);
still confirm with a real remote.

## Limitations

- Built for Apple Music only (`NavService.APPS`); the navigation heuristics are tuned to its layout.
- One-item scrolling needs the touch helper, which must be started over ADB after each reboot; whether it survives
  switching ADB off depends on the TV (not verified here). Without it scrolling is page by page.
- Section headers are focusable, so moving down goes card → header → card.
- If Wi-Fi drops, Apple Music falls back to AAC until it is restarted with Wi-Fi back.

## Related

- [AMTV](https://github.com/megarohas/apple-music-android-tv) — TV interface over Apple's web player
  (AAC only; the web player has no lossless or Atmos).
- [MATVT](https://github.com/virresh/matvt) — mouse cursor for Android TV (uses accessibility gestures).

## License

MIT — see [LICENSE](LICENSE).
