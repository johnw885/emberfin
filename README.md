# Emberfin

[![CI](https://github.com/johnw885/emberfin/actions/workflows/ci.yml/badge.svg)](https://github.com/johnw885/emberfin/actions/workflows/ci.yml)

A big-screen, streaming-service-style client for [Jellyfin](https://jellyfin.org) on Android TV and
Google TV, built with Kotlin, Compose for TV and Media3 ExoPlayer.

It plays movies, TV shows and home videos. Live TV, DVR and music aren't supported yet.

Emberfin is an independent project. It is not affiliated with or endorsed by the Jellyfin project.

**Status:** MVP. Tested daily on a Google TV Streamer (4K) against Jellyfin 12.4. Not on Google Play yet;
build it yourself and sideload it.

## Features

- **Sign in** with Quick Connect or username and password; several profiles per TV ("Who's watching?").
- **Home**: a billboard with slow backdrop motion, Continue Watching, Next Up, Recently Added per
  library, genre rows and My List. Rows show from a local cache first, then refresh. Each profile can
  hide rows and change their order (Settings → Home & browsing → Home rows).
- **Spoiler-free mode** (per profile, off by default): the picture and synopsis of an episode stay
  hidden until it's started or watched.
- **Shows and Movies** tabs with genre rows and an "All" grid (sort, unwatched and genre filters),
  plus a Home Videos grid.
- **Details** pages with seasons and episodes, More Like This, cast and filmographies, and **Shuffle**
  for series, collections and playlists.
- **Delete titles** (per profile, off by default): remove a movie, show, season, episode or home video from
  the server, after a confirmation and an optional delete PIN. Never on kids profiles.
- **Search** with an A–Z on-screen keyboard or your remote's microphone, with recently added titles as
  suggestions.
- **Player** built for the living room:
  - direct play first, with a device profile built from the TV's real decoders, HDR types and audio
    outputs; direct stream or transcode only when needed, and an automatic fallback chain;
  - Dolby Vision (profiles 5 and 8; profile 7 plays its HDR10 base layer), HDR10, HDR10+ and HLG;
  - 3-layer audio playback (Dolby Digital Plus / Atmos, Dolby Digital, DTS, DTS-HD, and Dolby
    TrueHD):
    - **Layer 1 (Device & Receiver Passthrough):** queries live Android `AudioCapabilities` and
      passes supported bitstreams straight to your TV or AVR;
    - **Layer 2 (On-TV LGPL FFmpeg Decoding):** decodes DTS, DTS-HD, TrueHD, MLP, FLAC, ALAC and
      more directly on the TV to PCM (`libffmpegJNI.so`) when your sink can't take the bitstream;
    - **Layer 3 (Server Transcode):** only falls back to server audio transcoding when needed
      (for example in *Optical / ARC (AC-3 5.1)* mode or when on-TV decoding is turned off).
    Four Audio Output modes (*Automatic*, *Optical / ARC*, *Decode on TV*, *Manual passthrough*)
    let you match any TV, soundbar or receiver, and the audio menu labels each track *Direct*,
    *Decode on TV* or *Server transcode*;
  - version and quality choice while you watch, chapters, and picture size (Fit, Fill or Zoom);
  - trickplay thumbnails while scrubbing, Skip Intro/Recap buttons and a next-episode countdown from
    Jellyfin's media segments;
  - an Episodes panel inside the player, "More like this" over a movie's credits and after the end,
    and "Are you still watching?" after three episodes or two hours without a key press;
  - each series remembers the audio and subtitle choice you made in any of its episodes;
  - subtitles (SRT, ASS/SSA, PGS, VobSub, WebVTT) in an adjustable caption style, or styled ASS
    subtitles burned in by the server with their original look;
  - audio delay and subtitle timing, to put sound and subtitles back in sync;
  - frame-rate matching (off, seamless only, or always; "always" waits for the TV to finish
    switching before playback starts);
  - resume points and playback progress reported to the server, and remote play/pause through a
    media session (HDMI-CEC works too).
- **Play on the TV from your phone**: while Emberfin is open, other Jellyfin apps (the phone app's cast
  button, Jellyfin web's "Play on") can start playback on the TV and control play/pause, seeking,
  next/previous and audio/subtitle tracks, and send messages to the screen. Rows refresh by themselves
  when watched state changes elsewhere.
- **Settings**: streaming quality cap, audio output mode and passthrough codecs, on-TV FFmpeg audio
  decoding, Atmos preference, frame-rate matching, what to do at intros, recaps, previews,
  commercials and credits, autoplay, subtitle size and background, Home rows,
  spoiler-free mode, deleting and its PIN, profiles and sign-out,
  changing a server's address without signing in again, diagnostics and open-source licences.
- **Diagnostics** (Settings → About): device, audio, video and recent-error details for a bug report,
  with a QR code that opens the bug form filled in on your phone. It contains no addresses, names or
  titles, and the app sends nothing itself.
- Copes with a server that goes away (a retry banner while cached rows stay usable) and with a sign-in
  the server revoked (back to the sign-in screen).
- No analytics, no Google Play Services, no tracking: the app only talks to your own server.

## Requirements

- Android TV / Google TV device running Android 9 (API 28) or newer.
- Jellyfin server **12.0 or newer**.

## Building

You need JDK 17 and the Android SDK (compileSdk 37).

```
./gradlew assembleDebug        # debug build
./gradlew assembleRelease      # release build (debug-signed unless the EMBERFIN_KEYSTORE* variables are set)
./gradlew testDebugUnitTest    # unit tests
```

Build output goes to `%USERPROFILE%\EmberfinBuild` on Windows (or `~/EmberfinBuild`); override it with
`-PbuildRoot=...`. Release builds currently need `--no-configuration-cache`.

To install on a TV, turn on Developer options and network debugging on the TV, then:

```
adb connect <tv-ip>:5555
adb install -r app-release.apk
```

For debug builds you can prefill your server address by adding a line to the git-ignored
`local.properties`:

```
DEV_SERVER_URL=http://your-server:8096
```

Release builds never contain a server address.

## Project layout

| Module | What's in it |
|---|---|
| `:app` | Activity, navigation, screens (profiles, home, browse, details, search, settings, player) |
| `:core:data` | Jellyfin SDK wiring, sign-in and profiles, library queries, image URLs, Room cache |
| `:core:ui` | Theme, type scale, focus treatment, tiles, BlurHash placeholders |
| `:playback` | Device profile, audio-track policy, stream negotiation and fallback, progress reporting, media segments, trickplay, ExoPlayer controller |

## Screenshots

![Home](fastlane/metadata/android/en-US/images/tvScreenshots/1_home.jpg)

| | |
|---|---|
| ![Details](fastlane/metadata/android/en-US/images/tvScreenshots/2_details.jpg) | ![Player](fastlane/metadata/android/en-US/images/tvScreenshots/3_player.jpg) |
| ![Audio and subtitles](fastlane/metadata/android/en-US/images/tvScreenshots/4_audio_subtitles.jpg) | ![Search](fastlane/metadata/android/en-US/images/tvScreenshots/5_search.jpg) |

Screenshots show Blender Foundation open movies (*Sintel*, *Big Buck Bunny*, *Elephants Dream*,
*Tears of Steel*; © Blender Foundation, [CC BY](https://creativecommons.org/licenses/by/3.0/),
[studio.blender.org](https://studio.blender.org/films/)) on a Jellyfin test server.

## Contributing, security and privacy

See [CONTRIBUTING.md](CONTRIBUTING.md) and the [code of conduct](CODE_OF_CONDUCT.md). Report security
problems privately as described in [SECURITY.md](SECURITY.md). Emberfin collects no data; see the
[privacy policy](PRIVACY.md).

Signed release APKs are attached to [GitHub Releases](https://github.com/johnw885/emberfin/releases)
(built by CI from a `v*` tag).

## License

Apache-2.0 for Emberfin's own code; the bundled FFmpeg audio decoder
(`playback/ffmpeg-decoder`, `libffmpegJNI.so`) is licensed under the LGPL-2.1-or-later. See
[LICENSE](LICENSE) and [NOTICE](NOTICE). Third-party licences are listed in the app under
Settings → About → Open-source licences.
