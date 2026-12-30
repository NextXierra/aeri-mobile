<div align="center">
  <img src="assets/icon/icon.png" alt="Aeri Mobile app icon" width="96">
  <h1>Aeri Mobile</h1>
  <p><strong>YouTube Music in a native Android app.</strong></p>
  <p>Built in Rust with egui, rodio, and android-activity. It draws the interface and decodes audio natively on Android 14+.</p>
  <p>Android port of <a href="https://github.com/grapedjuice/aeri">Aeri</a> by grapedjuice. Desktop builds for Windows, macOS, and Linux live in the upstream repository.</p>

  <p>
    <a href="https://github.com/NextXierra/aeri-mobile/releases"><img src="https://img.shields.io/github/v/release/NextXierra/aeri-mobile?include_prereleases&style=flat-square&color=ff4e45" alt="Latest release"></a>
    <a href="https://github.com/NextXierra/aeri-mobile/releases"><img src="https://img.shields.io/github/downloads/NextXierra/aeri-mobile/total?style=flat-square&color=ff4e45" alt="Downloads"></a>
    <img src="https://img.shields.io/badge/platform-Android%2014%2B%20(API%2034%2B)-333?style=flat-square" alt="Platform: Android 14+ (API 34+)">
    <a href="LICENSE"><img src="https://img.shields.io/github/license/NextXierra/aeri-mobile?style=flat-square&color=333" alt="License: GPL-3.0"></a>
    <a href="https://github.com/grapedjuice/aeri"><img src="https://img.shields.io/badge/upstream-grapedjuice%2Faeri-333?style=flat-square&logo=github" alt="Upstream Aeri"></a>
  </p>

  <p>
    <a href="https://github.com/NextXierra/aeri-mobile/releases">Download APK</a> ·
    <a href="#features">Features</a> ·
    <a href="#screenshots">Screenshots</a> ·
    <a href="#installation">Installation</a> ·
    <a href="#building-from-source">Build from source</a> ·
    <a href="https://github.com/NextXierra/aeri-mobile/issues">Issues</a> ·
    <a href="https://github.com/grapedjuice/aeri">Upstream Aeri</a>
  </p>
</div>

<p align="center">
  <img src="docs/readme/mobile/hero.webp" alt="Aeri Mobile on Android showing the Home feed, Now Playing artwork view, and synced Japanese lyrics with romaji and English translation" width="100%">
</p>

## Why Aeri Mobile

Instead of wrapping the YouTube Music website in a WebView, Aeri Mobile runs Aeri's native Rust engine (`egui`, `rodio`, and Symphonia) directly on Android. Only Google and Spotify sign-in screens open a temporary Android WebView.

| | Aeri Mobile |
| --- | --- |
| Core stack | Rust (`egui`, `rodio`, `android-activity`) |
| Signed APK size (`arm64-v8a`) | ~29 MB (LTO and stripped) |
| Minimum version | Android 14 (API 34) |
| WebView usage | Google and Spotify sign-in screens only |
| Background audio | Android `MediaPlaybackService` and `MediaSessionCompat` |
| Offline downloads | Tagged `.m4a`, `.opus`, or `.mp3` published to `Music/Aeri` |

## Table of contents

- [Why Aeri Mobile](#why-aeri-mobile)
- [Features](#features)
- [Screenshots](#screenshots)
- [Theme marketplace](#theme-marketplace)
- [Installation](#installation)
- [Usage](#usage)
- [Building from source](#building-from-source)
- [Notes](#notes)
- [Contributing](#contributing)
- [License](#license)
- [Acknowledgements](#acknowledgements)
- [Star History](#star-history)

## Features

**Listening**
- **Your music feed:** Listen again, Song mixes, Quick picks, and mood chips, with a refresh button at the top.
- **Explore and search:** new releases, regional charts with a country picker, and search across songs, albums, artists, and playlists. Paste a link from YouTube Music, YouTube, or another service such as Spotify to open or play it.
- **Your library and Recap:** liked songs, saved albums and playlists, uploads, listening history, and cached tracks. Recap summarizes what you played and generates shareable cards. Edit your own playlists with custom cover images, and turn on podcasts to browse shows and episodes.
- **Playback:** queue, song radio, shuffle and Smart shuffle (mixing in similar songs), repeat, autoplay, gapless playback, crossfade, A-B repeat, sleep timer, skip silence at the end of a track, and an option to keep the screen on while music plays. Next tracks prefetch for faster skips.
- **Sound:** volume normalization, a 10-band equalizer with presets, playback speed with optional pitch lock, and transpose.
- **Play on:** phone speakers, headphones, or AirPlay and Chromecast speakers on your local Wi-Fi network.
- **Sound quality:** Opus at about 256 kbps with YouTube Premium and about 130 kbps without it. You can add custom audio sources in **Settings › Playback › Sources**; Aeri Mobile ships with none.
- **Songs over music videos:** plays the album recording instead of intros and skits by default, with a toggle to switch to the video inside Now playing. SponsorBlock skips non-music segments in music videos.
- **Recognize song (experimental):** tap the headphones button in the search bar to identify music through your microphone. Found songs go to **Library › Recognized**.
- **Explicit filter:** marks explicit tracks with an E badge. Turn on Hide explicit songs to filter them out of lists, search, the queue, and autoplay, with an optional toggle for YouTube Restricted Mode.
- **Downloads:** save songs as tagged `.m4a` (AAC) or `.opus` files with cover art and embedded timed LRC lyrics, or convert them to `.mp3`. Aeri publishes files to `Music/Aeri` through `MediaStore`, and they play offline from **Library › Downloads**. Playlists kept downloaded automatically grab newly added tracks too.
- **Comments:** enable Show comments for a Comments tab in Now playing with replies and animated GIFs. When signed in, you can post comments, reply, and like.

**Lyrics and looks**
- **Karaoke lyrics:** word-by-word synced lyrics drawn like the Better Lyrics extension, pulled from Better Lyrics sources with automatic fallback, romanization, translations, and per-song timing offsets.
- **Animated background:** album art drifts and pulses behind Now playing. Switch between lyrics and artwork, or turn on the bottom visualizer.
- **Themes and colors:** includes Aeri and Classic themes plus community themes from **Settings › Themes** in light or dark mode. Pick a custom accent color, use bundled or Android system fonts, and adjust UI zoom.

**Together and across services**
- **Listen together:** start a jam and share the code or link so up to 16 people hear the same song in sync. The host controls whether guests can add tracks or control playback.
- **Transfer from Spotify:** copy playlists and Liked Songs to YouTube Music in the background. Unclear matches wait for your review before creating a private playlist, and interrupted transfers resume where they stopped.
- **Last.fm and ListenBrainz:** scrobbling to Last.fm, ListenBrainz, or a custom ListenBrainz-compatible server.

**Android**
- **Portrait navigation:** opaque black bottom bar with Home, Explore, Library, Listen together, and Recap tabs, a floating mini player above the bar, full-bleed Settings pages, and edge-to-edge safe-area and gesture-bar insets.
- **Touch and back navigation:** touch scrolling, swipe gestures, native soft-keyboard (IME) input, and Android Back handling across dialogs, Now playing, and page history.
- **Background playback and system controls:** foreground `MediaPlaybackService` and `MediaSessionCompat` with lock-screen and notification controls (artwork, seek, like, shuffle), Control Center and HyperIsland pills, Bluetooth and headset media buttons, audio focus with ducking, pause on headphone unplug, and clean shutdown when swiped from Recents.
- **Deep links:** opens `aeri://`, `ytm-rs://`, `https://aerimusic.app/jam`, `https://music.youtube.com`, and `https://youtu.be` links directly in the app.
- **Encrypted credential storage:** Google and Spotify sign-in sessions are encrypted with AES-256-GCM using a key in `AndroidKeyStore`.
- **Languages and network:** 23 interface languages, country-aware shelves and charts, HTTP/HTTPS/SOCKS5 proxy settings, and a Backup stream option for signed-in users on VPNs.

## Screenshots

<table align="center">
  <tr>
    <td align="center"><img src="docs/readme/mobile/home.jpg" alt="Home screen showing mood chips, Song mixes, Listen again, floating mini player, and bottom navigation bar" width="240"><br><b>Home</b></td>
    <td align="center"><img src="docs/readme/mobile/now-playing.jpg" alt="Now playing screen with album artwork, blurred backdrop, seek bar, and playback controls" width="240"><br><b>Now playing</b></td>
    <td align="center"><img src="docs/readme/mobile/lyrics.jpg" alt="Synced karaoke lyrics view showing Japanese text, romaji, and English translation" width="240"><br><b>Synced lyrics</b></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/readme/mobile/explore.jpg" alt="Explore page showing New releases for you, Indonesia country selector, and regional Charts" width="240"><br><b>Explore</b></td>
    <td align="center"><img src="docs/readme/mobile/playlist.jpg" alt="Playlist screen with four-cover artwork mosaic, Play, Shuffle, Radio, Select, Download, Sort, and Find in this list" width="240"><br><b>Playlists</b></td>
    <td align="center"><img src="docs/readme/mobile/listen-together.jpg" alt="Listen together screen with Start a jam and Join a jam sections" width="240"><br><b>Listen together</b></td>
  </tr>
</table>

## Theme marketplace

Community themes live on [themes.aerimusic.app](https://themes.aerimusic.app), where you can preview themes and share your own.

- **Browse and try:** search the gallery, sort by most downloaded, top rated, or newest, and preview each theme in four views before installing.
- **Install:** tap **Install in Aeri** on a theme page to open it in the app via `aeri://` link, paste the theme URL, or pick a file under **Settings › Themes › Import theme file**. Top community themes also appear directly inside **Settings › Themes**.
- **Remove:** open **Settings › Themes**, find the theme under **Installed**, and remove it from its menu.
- **Make your own:** sign in with GitHub on the website to edit a theme or remix an existing one. Moderators review uploads before they go public.

## Installation

Download Android APKs from [NextXierra/aeri-mobile Releases](https://github.com/NextXierra/aeri-mobile/releases). For desktop builds (Windows, macOS, and Linux), visit upstream [grapedjuice/aeri releases](https://github.com/grapedjuice/aeri/releases/latest).

Aeri Mobile collects no telemetry; see [PRIVACY.md](PRIVACY.md) for every service it connects to and why.

<details open>
<summary><b>Android (Android 14+ / API 34+)</b></summary>

Pick the signed release APK that matches your device:

| File | Approx. size | Devices |
| --- | --- | --- |
| `Aeri-<version>-arm64-v8a-release.apk` | ~29 MB | Most modern 64-bit Android phones and tablets (**recommended**) |
| `Aeri-<version>-armeabi-v7a-release.apk` | ~28 MB | 32-bit ARM Android devices |
| `Aeri-<version>-x86_64-release.apk` | ~31 MB | Android emulators, Chromebooks, and x86_64 tablets |
| `Aeri-<version>-universal-release.apk` | ~71 MB | All supported ABIs in one APK |

- Allow installing apps from your browser or file manager if Android prompts you.
- Allow notifications when prompted so lock-screen and notification media controls appear.
- Future signed releases install directly over this build without losing your data. If you previously installed a debug APK, uninstall it once first because it uses a different signing key.

</details>

## Usage

| To… | Do this |
| --- | --- |
| **Sign in** | Open **Settings › Account › Sign in with Google**. Unlocks your feed, library, likes, and history. Browsing and search work without signing in. |
| **Listen together** | Tap **Listen together** in the bottom bar, start a jam, and share the code or link. Songs guests add play next and show who added them. |
| **Transfer from Spotify** | Open **Settings › Connections › Transfer from Spotify**, then sign in to pick a playlist or Liked Songs, or paste a public playlist link without signing in. |
| **Upload music** | Open **Library › Uploads › Upload music** and choose MP3, M4A, FLAC, OGG, or WMA files with the Android file picker. |
| **Download songs** | Open a song's menu and tap **Download**. Files go to `Music/Aeri` and show up in **Library › Downloads**. Format and lyric embedding options are in **Settings › Downloads**. |
| **Recognize a song** | Tap the headphones button in the search bar and allow microphone permission. Found tracks appear in **Library › Recognized**. |
| **Scrobble to Last.fm** | Open **Settings › Connections**, tap **Connect** next to Last.fm, and approve the app in your browser. |
| **Send listens to ListenBrainz** | Copy your user token from [listenbrainz.org/settings](https://listenbrainz.org/settings/), paste it under ListenBrainz in **Settings › Connections**, and tap **Connect**. For a custom server, enter its API address under **Server**. |
| **Change the theme** | Open **Settings › Themes** and tap a theme card. Switch light or dark mode and pick an accent color there. |
| **Install a community theme** | Tap **Install in Aeri** on [themes.aerimusic.app](https://themes.aerimusic.app), choose a top theme in **Settings › Themes**, or import a file. |
| **Shape the sound** | Use **Settings › Equalizer** for the 10-band equalizer, **Settings › Sound** for volume normalization and speaker casting, and **Settings › Playback** for crossfade, gapless playback, and speed. |
| **Tune the lyrics** | Open **Settings › Lyrics** to change source order, translation language, and timing offsets. |

## Building from source

Install the [Rust toolchain](https://rustup.rs/), JDK 17+, Android SDK (platform 37), Android NDK `28.2.13676358`, and [`cargo-ndk`](https://github.com/bbqsrc/cargo-ndk).

```sh
git clone -b mobile https://github.com/NextXierra/aeri-mobile.git
cd aeri-mobile
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk
```

<details open>
<summary><b>Android APK</b></summary>

Set `ANDROID_HOME` and `ANDROID_NDK_HOME`, then run Gradle:

```sh
# Single-ABI debug build
./android/gradlew -p android assembleDebug -Pabis=arm64-v8a

# Signed release builds (arm64-v8a, armeabi-v7a, x86_64, and universal)
# Configure android/keystore.properties (storeFile, storePassword, keyAlias, keyPassword)
# or set AERI_KEYSTORE_PATH, AERI_KEYSTORE_PASSWORD, AERI_KEY_ALIAS, AERI_KEY_PASSWORD
./android/gradlew -p android assembleRelease
```

Gradle writes release APKs to `android/app/build/outputs/apk/release/`.

</details>

To enable Last.fm scrobbling, set `YTM_LASTFM_API_KEY` and `YTM_LASTFM_API_SECRET` at build time using a key from [last.fm/api](https://www.last.fm/api/account/create). Without them, Last.fm stays off.

### Listen together relay

The relay in `server/` is a separate Cloudflare Worker written in Rust ([workers-rs](https://github.com/cloudflare/workers-rs)). The app uses the hosted relay by default, so you do not need to run this to build. To test locally, run `npx wrangler dev --local` in `server/` and point the app at `YTM_JAM_SERVER=ws://127.0.0.1:8787`.

## Notes

- Rendering and audio playback are native. Google and Spotify sign-in open a temporary Android WebView, and sessions are encrypted with AES-256-GCM using a key in `AndroidKeyStore`.
- Lyrics come from the providers Better Lyrics uses (Better Lyrics, Unison, LRCLib, and others), so availability varies by song. Japanese romanization runs offline on your phone with Lindera and downloads the IPADIC dictionary (~10 MB) the first time it is needed.
- The first song after launch can take about 5 seconds to start while YouTube's player initializes. Later tracks start right away.
- Three upstream desktop features do not run on Android: Sing vocal separation (no Android ONNX Runtime worker), Discord Rich Presence (requires desktop IPC), and `yt-dlp`/Node.js fallback for non-Premium age-restricted videos.
- Listen together sends playback state only. No audio passes through the relay; each listener streams directly from YouTube Music.
- Themes are native translations of CSS themes, so minor visual details can differ. Fonts that cannot be redistributed (such as SF Pro) are replaced with open alternatives.
- Aeri Mobile is an unofficial client. Changes to YouTube Music or third-party services can affect playback, sign-in, or lyrics.

## Contributing

Found an Android bug or want to suggest a mobile change? [Open an issue on aeri-mobile](https://github.com/NextXierra/aeri-mobile/issues). For upstream desktop Aeri issues, discussions, or chat, visit [grapedjuice/aeri](https://github.com/grapedjuice/aeri), [Discussions](https://github.com/grapedjuice/aeri/discussions), or [Discord](https://discord.gg/wj9ycNgHV6). See [CONTRIBUTING.md](CONTRIBUTING.md) before opening a pull request and [TRANSLATING.md](TRANSLATING.md) to help with translations.

> [!CAUTION]
> **The lyrics proxy is for official Aeri releases only**
>
> The lyrics proxy at `lyrics.aerimusic.app` is a private service paid for by upstream Aeri's author.
>
> **Do not use it in forks, other apps, scripts, or personal projects without direct permission and your own API key.**
>
> The code is open source, so you can run your own copy with your own accounts. The license covers the code, not that server.

## License

Aeri Mobile is licensed under [GPL-3.0](LICENSE), continuing upstream [Aeri](https://github.com/grapedjuice/aeri).

## Acknowledgements

- [Aeri](https://github.com/grapedjuice/aeri) by grapedjuice, the upstream desktop app this Android port is built on.
- [egui](https://github.com/emilk/egui), [eframe](https://github.com/emilk/egui/tree/master/crates/eframe), and [android-activity](https://github.com/rust-mobile/android-activity) for the native Android interface, plus [rodio](https://github.com/RustAudio/rodio) and Symphonia for audio decoding and playback.
- YouTube Music's own web API (the same one `music.youtube.com` uses) for browsing, search, and library sync.
- yt-dlp's [EJS](https://github.com/yt-dlp/ejs) solver running in QuickJS for decoding signed-in stream URLs.
- [workers-rs](https://github.com/cloudflare/workers-rs) on Cloudflare Durable Objects for the Listen together relay.
- Kawarp from [Better Lyrics](https://github.com/better-lyrics) for the animated background and the Better Lyrics theme store creators for adapted theme presets.
- [SongRec](https://github.com/marin-m/SongRec) (GPL-3.0) for audio fingerprinting in Recognize song.
- [Lindera](https://github.com/lindera/lindera), IPADIC, and [UniDic](https://clrd.ninjal.ac.jp/unidic/) (BSD) for Japanese romanization.
- Fonts: Inter, DM Sans, Google Sans Flex, Figtree, and Instrument Sans (SIL OFL 1.1). Icons: Lucide.

## Star History

<a href="https://www.star-history.com/?repos=NextXierra%2Faeri-mobile&type=date&legend=bottom-right">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=NextXierra/aeri-mobile&type=date&theme=dark&legend=bottom-right" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=NextXierra/aeri-mobile&type=date&legend=bottom-right" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=NextXierra/aeri-mobile&type=date&legend=bottom-right" />
 </picture>
</a>

## Contributors

Thanks to everyone contributing code, fixes, and feedback to Aeri Mobile.

<a href="https://github.com/NextXierra/aeri-mobile/graphs/contributors">
  <img src="https://contrib.rocks/image?repo=NextXierra/aeri-mobile&columns=20&max=60" alt="Contributors" />
</a>

See everyone on the [contributors page](https://github.com/NextXierra/aeri-mobile/graphs/contributors).
