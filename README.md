# TV Remote Helper for Apple Music on Android TV

A small accessibility + VPN helper that makes the **official Apple Music Android app** usable on an Android TV /
Google TV with a normal remote — and makes it stream **lossless (ALAC) over Ethernet**. It also contains
**My Music**, a TV app with its own home page, playlists, search and synced lyrics; the sound still comes from the
official app.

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
| Yellow | open *Now Playing* of My Music |
| 5 / Menu | open / close Apple Music's *Now Playing* (lyrics) |
| Red / Green | previous / next track |
| 4 / ⏪ — 6 / ⏩ | seek −10 s / +10 s (player `SeekBar`, `ACTION_SET_PROGRESS`) |
| Blue | play / pause |
| ← → on the seek bar | seek −10 s / +10 s |

### My Music (`LibraryActivity`) — the TV app
A separate icon on the home screen, made for the D-pad. Apple Music keeps playing in the background and is controlled
through its **MediaSession**, so lossless, Atmos and the VPN are unchanged.

- **Home page** with Apple's recommendations, recently played, stations; your **playlists**, albums, artists and songs
  (empty tabs are hidden); search by voice or keyboard.
- **Exact start**: OK on a song in the middle of a playlist plays that song. Apple Music only accepts links that start
  from the beginning, so the app jumps through the queue and checks that the right song is really playing (`AmPlay`).
- **Now Playing** (`NowActivity`, yellow key): artwork, seek bar, Apple Music's own actions (favourite, shuffle,
  repeat, …), queue, and **lyrics** highlighted word by word where Apple has them. → moves into the lyrics,
  ↑ ↓ picks a line, OK jumps to it in the song.
- **Audio quality** that is really playing (ALAC bits / kHz, Dolby Atmos or AAC), read from the player's log
  (`AudioQuality`).
- **Dolby Atmos switch** (`AtmosSwitch`): Apple Music has no outside control for *Spatial Audio*, so the accessibility
  service flips the switch in Apple Music's settings and returns; the current song is reloaded at the same position.
- Colour keys everywhere: red / green = previous / next, blue = play / pause, yellow = Now Playing and back.

**Where the data comes from.** Apple Music refuses `MediaBrowser` connections from other apps, so lists and lyrics come
from Apple's own web player: a hidden WebView with `music.apple.com`, where **you sign in yourself once** on Apple's page.
The app does not read the password, tokens or cookies; it asks the page's MusicKit for the lists and caches them on the TV.
This is the web player's internal interface, not a documented API for other apps: it can stop working at any time, and
whether it suits Apple's terms is for you to judge. Search uses the public pages of music.apple.com.

**The first song after Apple Music starts** may come as AAC. The app waits 3 s after waking Apple Music and then loads the
first song twice; 5 of 5 cold starts on the test TV were ALAC. The first music therefore takes about 8–11 s, later 1–6 s.

Permissions, granted over ADB (the notification listener is empty and reads nothing; it only unlocks the media session):

```bash
adb shell cmd notification allow_listener home.ovladac.tv/.MediaListener
adb shell pm grant home.ovladac.tv android.permission.READ_LOGS      # optional, only for the audio quality line
```

With `READ_LOGS`, Android 14 also asks on the TV once after every start ("Allow access to all device logs?").
If you decline, everything works except the quality line.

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
- My Music is in Czech and uses the Czech storefront (`cz`, language `cs`); change it in the sources for other countries.
- The Atmos switch looks for Czech or English texts in Apple Music's settings.
- Playlists over 100 songs: the queue shows about 100 songs, so the jump may take longer; as a fallback only the chosen
  song is started.
- My Music was tested mostly with injected keys on one TV; behaviour after a TV reboot is not verified yet.
- If Wi-Fi drops, Apple Music falls back to AAC until it is restarted with Wi-Fi back.

## Related

- [AMTV](https://github.com/megarohas/apple-music-android-tv) — TV interface over Apple's web player
  (AAC only; the web player has no lossless or Atmos).
- [MATVT](https://github.com/virresh/matvt) — mouse cursor for Android TV (uses accessibility gestures).

## License

MIT — see [LICENSE](LICENSE).
