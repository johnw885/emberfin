# Emberfin privacy policy

_Last updated: 29 December 2026_

Emberfin is an open-source app for Android TV and Google TV that plays media from a Jellyfin server
you run or have access to. This policy covers the Emberfin app on Google Play and the builds
published on GitHub (<https://github.com/johnw885/emberfin>).

## The short version

**Emberfin does not collect, sell or share any data.** The developer runs no servers for Emberfin
and receives nothing from the app: no analytics, no crash reports, no advertising ids, no tracking.

## What the app talks to

Emberfin connects only to the Jellyfin server address you type in. Everything it sends goes to that
server, which you or the server's owner control:

- your username and password, or a Quick Connect code, to sign in;
- requests for your libraries, artwork and media;
- playback progress, watched state, favourites and ratings, so the server can keep your resume
  points and lists (every Jellyfin client does this);
- a device name ("Emberfin") and a random device id, so the server can list and manage the session.

What that server does with this information is up to its owner, not Emberfin. Connections are
encrypted when your server address starts with `https://`. Plain `http://` is allowed because many
home servers only offer it on the local network.

## What is stored on your device

- Server addresses and, per profile, the access token the server issued at sign-in. Tokens are
  excluded from Android backups and device-to-device transfers.
- Your settings, an optional profile PIN and delete PIN (stored only as salted hashes), a kids-mode flag and
  whether deleting is allowed per profile, the audio and subtitle choice per series, and a cache of home-screen rows so the app
  opens quickly.
- The last five playback errors, for the Diagnostics screen: time, error type, HTTP status, the
  file's container and codecs, and what the app did about it. No titles, addresses or names. They are
  excluded from Android backups.

All of this stays on the device. Signing out removes the profile's token; uninstalling the app
removes everything.

## Diagnostics and bug reports

Settings → About → Diagnostics shows what helps with a bug report: the app version, the device and
Android version, what the display, decoders and audio output support, a few playback settings, the
Jellyfin version and whether it uses `http` or `https`, the kind of the last connection problem and
the last five playback errors. It leaves out server addresses, usernames, access tokens, titles, ids
and error messages.

Emberfin doesn't send this anywhere. It leaves the device only if you copy it, or scan the QR code:
that opens GitHub's bug form in your phone's browser with the report in the link, so GitHub receives
it when the page opens. It becomes public only when you submit the form, and you can edit it first.

## Permissions

Emberfin uses the internet and network-state permissions to reach your server, and a wake lock to
keep the screen on during playback. On Android 17 and newer it also asks for access to devices on
your local network (`ACCESS_LOCAL_NETWORK`, shown as "Nearby devices"). It uses that only to find
Jellyfin servers on your home network and to connect to the one you choose; it doesn't look for or
record anything else there. You can refuse it: servers on the internet still work. Voice search uses the system's speech recognizer; Emberfin
itself never records audio.

The `androidx.tvprovider` library also declares Android TV's `READ_EPG_DATA` and `WRITE_EPG_DATA`
permissions for the optional "Show in Google TV's Continue watching" (Watch Next) setting. That
setting is off by default; when enabled, Emberfin only reads and updates its own Watch Next entries
locally on the device and never sends Watch Next data anywhere else.

## Children

Emberfin isn't directed at children and collects no data from anyone. Kids mode only changes which
rows the app shows; the server's parental controls decide what a profile can watch.

## Changes and contact

Changes to this policy are published in this file, with the date above. Questions: open an issue at
<https://github.com/johnw885/emberfin/issues>.
