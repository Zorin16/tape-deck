# TapeDeck

**Press Run. It does the rest.**

TapeDeck is an Android app for people with a scattered old music library —
phone storage, SD card, messy filenames, missing covers, no lyrics — in
every language: Hindi, English, Arabic, Urdu, Spanish, and more.

It scans everything, and when you press **RUN** it arranges your library
automatically, one song at a time:

1. **Identify** the recording (iTunes regional catalogues, Deezer, MusicBrainz).
2. **Confidence gate** — below 90% confidence, TapeDeck writes *nothing*.
   No wrong lyrics, no wrong poster, ever.
3. **Cover art** — verified very-high-resolution artwork, target 3000×3000,
   real pixel size checked, never upscaled.
4. **Lyrics** — Apple Music-style word-synced TTML first, then line-synced
   LRC, then plain lyrics. Embedded into the file itself.
5. **Tags** — title, artist, album, year, track number, written properly.
6. **Result log** — at the end: what was fixed, and exactly which songs had
   no cover, no lyrics, or low confidence and were deliberately left alone.

Originals are backed up before any file is touched, and the whole run can
be undone from the Log screen.

### Run scopes (v1.1)

The same pipeline, four ways to aim it:

- **Whole library** — the big RUN button.
- **Single song** — ⋮ menu on any song → *Fix this song* (poster, lyrics,
  tags for just that track), then its individual result.
- **Selected songs** — *Select songs* (or long-press) → tick any songs →
  *RUN selected (N)*.
- **Whole folder** — *Folders* view groups phone + SD-card folders with
  song counts; *Run folder* processes every song in that folder, and
  tapping a folder lists its songs.

Every scope shows the same live checklist and ends in the same result log,
scoped to what was run.

The design is a cassette J-card: warm cream paper, charcoal ink, burnt-orange
record accent, muted teal. Handcrafted, not template.

## Build with GitHub Actions (no local Android Studio needed)

1. Push this repository to GitHub.
2. The **Build TapeDeck APK** workflow runs automatically on push to
   `main`/`master`, or start it manually from the **Actions** tab
   (*workflow_dispatch*).
3. When it finishes, download the **`TapeDeck-debug-apk`** artifact from the
   workflow run and install `app-debug.apk` on your phone
   (allow installs from your browser/files app when Android asks).

The workflow uses JDK 17 and Gradle 8.9, generates the Gradle wrapper in CI
(the wrapper jar is a binary and is not committed), then runs
`./gradlew assembleRelease` signed with the stable keystore committed at
`keystore/tapedeck-release.p12`, unlocked by repository secrets (falling
back to `assembleDebug` if those secrets are absent).

## OTA updates

Every build also publishes a **GitHub Release** tagged `v<versionName>`
with the APK attached as `TapeDeck-v<versionName>.apk` (re-running a build
refreshes the release and replaces the asset with `--clobber`).

In the app, TapeDeck checks for updates on launch (at most once a day) and
from **Library → Check for updates**. If a newer release exists it shows
the release notes, downloads the APK with progress, and hands it to the
Android installer (you confirm the install; Android may first ask you to
allow installs from TapeDeck).

**Stable signing.** Android only installs an update over an existing app
when both APKs are signed with the same key, and each GitHub Actions runner
would otherwise mint a fresh debug key. So CI builds the **release** APK
signed with one long-lived keystore: the password-protected PKCS12 file
itself is committed at `keystore/tapedeck-release.p12`, while its strong
random password and key alias live only in repository secrets
(`TAPEDECK_KEYSTORE_PASSWORD`, `TAPEDECK_KEY_ALIAS`) — **never commit the
password**. The workflow passes them to Gradle via `KEYSTORE_PATH` /
`KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` environment variables
(PKCS12 uses one password for store and key). Local builds without those
variables are unaffected (debug build, unsigned release). If the secrets
or the keystore file are missing, CI falls back to the debug APK.

> **First signed install:** the very first OTA-capable install must be this
> signed build. If an older debug-signed TapeDeck is already on the phone,
> Android may refuse to install over it — uninstall the old build once,
> install the signed APK, and every OTA update after that installs over it
> normally.

> **Note:** `Zorin16/tape-deck` was made **public** on 2026-12-16 exactly
> so OTA can download Release APKs without login (a private repo returns
> 404 to unauthenticated checks). If the repo is ever made private again,
> in-app updates will report that plainly and do nothing. To ship an update
> phones will pick up, bump `versionCode`/`versionName` in
> `app/build.gradle.kts` before pushing.

## Build locally

Requirements: JDK 17, Android SDK 35.

```bash
gradle wrapper --gradle-version 8.9   # once, if ./gradlew is missing
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

## How it works

### Identification & confidence

Filename, existing tags, and duration are matched against:

| Source | Cost | Notes |
| --- | --- | --- |
| iTunes Search API | Free, no key | Regional storefronts IN/PK/AE/ES/US; Apple ID + artwork |
| Deezer public API | Free, no key | ISRC, duration, 1000px cover fallback |
| MusicBrainz | Free, open data | Release IDs for Cover Art Archive |

Scoring weighs title, artist, album, and duration difference, with a heavy
penalty for wrong-version recordings (live/remix/acoustic/…). **Auto-apply
only at ≥ 90%.** Below that the song is skipped and logged with the best
guess and its confidence.

### Lyrics waterfall

| Priority | Source | Format |
| --- | --- | --- |
| 1 | Unison (`unison.betterlyrics.org`) | TTML richsync (word/syllable), free, no key, credit required |
| 1 | lrc.red (by ISRC) | TTML word/line, free, credit required |
| 1 | BetterLyrics | Cached TTML, free/keyless for cache hits |
| 2 | Unison linesync / LRCLIB | Line-synced LRC, free, no key |
| 3 | Unison / LRCLIB | Plain lyrics |

TTML is converted to enhanced LRC (`<mm:ss.xx>word`) so Android players can
highlight word by word; the player screen does exactly that. Source and
submitter credit are written into the file comment and shown in the log.

### Cover art

1. Apple/iTunes artwork at **3000×3000** (`artworkUrl100` size swap).
2. Cover Art Archive **original** scan.
3. Deezer `cover_xl` (1000px) fallback.

Downloaded dimensions are verified; non-square images are rejected; nothing
is ever upscaled. If the best cover is under 1200px, the log flags it as
below the high-res target.

### Writing files safely

- Originals are copied to `Android/data/app.tapedeck/files/backups/<run>/`
  before editing; **Undo run** restores them byte-for-byte.
- Editing happens on a temp copy and is verified before replacing the
  library file through MediaStore (with the Android 11+ write-consent
  dialog shown once per run).
- v1 writes **MP3** (ID3v2.4: tags, USLT lyrics, APIC cover). Other formats
  are identified and logged as "format not writable yet" instead of being
  risked.

## Project layout

```
app/src/main/java/app/tapedeck/
  MainActivity.kt          permissions, write consent, navigation
  data/                    models + MediaStore scanner (phone + SD card)
  net/                     identification, lyrics, cover providers
  core/                    matcher/confidence, TTML+LRC, tag writer, run engine
  ui/                      theme (J-card), Library / Running / Log / Player
.github/workflows/build.yml
```

## Known limitations

- MP3 writing only; FLAC/M4A/Opus are identified and flagged, not written.
- Lyrics are embedded as enhanced/line LRC in USLT; the original TTML is
  used for matching/player logic but not yet stored as a sidecar file.
- BetterLyrics uncached songs may need an API key upstream; TapeDeck treats
  that as "no match" and falls through the waterfall.
- Free providers are rate-limited; very large libraries take a while
  (pause/stop are supported, and a run can be re-pressed to continue
  improving the library).
- No Play Store signing; CI signs the release APK with the stable
  password-protected keystore in `keystore/` (password + alias in
  repository secrets) so OTA updates install over previous signed builds
  (see *OTA updates*). The one-time switch from an old debug-signed
  install may need an uninstall first.
- OTA needs the GitHub repository/releases public (it is, since 2026-12-16).

## Credits

Lyrics data comes from the community and services above — Unison and its
submitters, lrc.red, BetterLyrics, and LRCLIB. Please keep their credits
intact. TapeDeck is a personal library organizer; it does not host or
distribute music or lyrics.
