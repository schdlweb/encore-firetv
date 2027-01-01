# Encore for Fire TV

An Android TV / Fire TV version of Encore (a macOS player for Stremio addons), rewritten in
Kotlin with Jetpack Compose for TV and Media3 ExoPlayer.

## Build & install

```sh
./build.sh                    # → build/Encore-FireTV.apk
./install.sh <fire-tv-ip>     # install/update over Wi-Fi
./install.sh <fire-tv-ip> "https://…/manifest.json"   # …and hand it your manifest URL
```

The regular app asks you to confirm the addon host when setup arrives over ADB. New profiles can opt into sharing the previous profile’s addon if that profile has no PIN.

On the Fire TV first: **Settings → My Fire TV → About**, click the device name 7 times to unlock
Developer Options. Then in **Developer Options** turn on **ADB Debugging** and **Install unknown apps**.
Its IP address is under **About → Network**.

## The toolchain

It isn't in Git. Without it, the scripts use your own JDK 21 (`JAVA_HOME`) and Android SDK (`ANDROID_HOME`). The signing
key isn't in Git either: without `app/encore-local.keystore`, builds are signed with your computer's debug key.

Everything the build needs (JDK 21, Android SDK + adb, Gradle and its library cache, ~3 GB) lives in
`.toolchain.nosync/` (the `.nosync` suffix keeps iCloud Drive from uploading it). `./uninstall-toolchain.sh` deletes it.
The one thing outside this folder is adb's key in `~/.android`; delete that folder too if you want no trace.

## What's here

- Profiles at launch, each optionally password-protected (salted PBKDF2 hash), each with its own addon,
  settings, watch progress and My List.
- Home: the focused title's backdrop and summary, Continue Watching, every catalog as a row (reorder/hide in Settings).
- Continue Watching moves on to the next episode when you finish one (or when a new one airs), remembered between launches.
- Anime seasons the addon's IMDb listing lacks are filled in from its MyAnimeList entries (ARM), with AniList air times.
- Streams that didn't work are outlined in red with the reason for 30 minutes; when Play fails, the others are listed right there.
- The next episode is found and checked in the last 5 minutes; a Coming up screen shows while it loads, and an
  "all caught up" screen says when the next one airs.
- Detail: seasons/episodes with progress, mark watched, cast, Play/Resume. Hold OK on an episode for: choose a
  stream, mark watched/unwatched, mark watched up to here.
- Play resumes on last time's stream while the addon's list is still loading. Two streams are checked at a
  time, and one that's ready waits at most a second for a better one.
- An anime's background comes from the addon's anime entry rather than Metahub, whose art isn't vetted.
- Preferred audio and subtitle languages are picked by name in Settings.
- Metahub artwork, which changes at the same address, is refreshed behind the saved copy after a week.
- Search: IMDb (movies, shows) + AniList (anime), like the Mac app.
- Play: the Mac app's stream ranking, wrong-episode detection (ARM + AniList) and debrid link checking,
  ported as-is (`app/src/main/java/app/encore/tv/addon/`). Ported tests: `./gradlew testDebugUnitTest`.
- Player: ExoPlayer with hardware 4K/HDR/Dolby Vision, FFmpeg fallback for DTS/TrueHD audio, audio and
  subtitle tracks (remembered per title), addon subtitles, next episode.
  - The controls show the title's logo, or its name when there's no logo, it can't be loaded or it's too dark to read.
  - ASS/SSA subtitles are drawn by libass (`io.github.peerless2012:ass-media`) with full styling and the MKV's
    embedded fonts.
  - Original-language audio (Wikidata, like the Mac app), then your own language list.
  - Skip intro/recap/credits: the file's own MKV chapters first (read with two small range requests), then
    IntroDB and AniSkip.
  - A stream that cuts out mid-episode reconnects at the same spot, then tries other sources, and waits up to
    5 minutes for a lost connection (the Mac app's CutoffRecovery).
- Sync (Settings → Sync), per profile: Simkl (code at simkl.com/pin) and AIOStreams' Jellyfin profiles
  (shared with Odin etc.). Tokens are encrypted with an Android Keystore key.

Not ported: trailers, seek-bar thumbnails, downloads, person and related pages.

Tests: `./gradlew testDebugUnitTest`. The MKV chapter test also needs a file served with byte ranges:
`ENCORE_TEST_MKV_URL=http://127.0.0.1:8765/test.mkv ./gradlew testDebugUnitTest`.

Remote: ◀ ▶ seek (hold to speed up) · OK play/pause · ▼ or Menu: audio, subtitles, streams · Back hides controls / exits.

## Licence

GPL-3.0 (see `LICENSE`). Code and fonts from other projects, and their licences: `THIRD_PARTY.md`.
