<p align="center"><img src="app/src/main/res/drawable/logo.png" width="112" alt="Native YTM"></p>
<h1 align="center">Native YTM for Android</h1>

[Native YTM](..) on a phone: the same engine, compiled for
Android, under an interface made for touch in the same look.

## How it is made

| Part | Where | What |
| --- | --- | --- |
| Engine | `core/` | The desktop app's Rust with its window taken off: the catalogue, the queue, the player (decoding, gapless, smart crossfade, equaliser, the switch to Premium), lyrics, downloads, music on the phone, Last.fm, stats, Listen together |
| Bridge | `core/src/bridge.rs`, `core/src/jni.rs` | Tells the interface how things stand, in named slices of JSON as each changes; takes the desktop's own `Action`s back |
| Lyrics | `core/src/lyric_view.rs` | A song's lyrics made ready to draw: breaks, fades, translations, voices, readings |
| Interface | `app/src/main/java/com/nativeytm/ui/` | Jetpack Compose. `Look.kt` the themes, `Kit.kt` the shared pieces, `Shell.kt` where everything goes |
| The phone | `.../phone/`, `.../player/` | What the engine asks of Android: the audio track, the playback service and its notification, the keystore for the sign-in, the web view for Better Lyrics' check, the island |
| yt-dlp | `app/src/main/jniLibs/`, `app/src/main/assets/yt-dlp` | For Premium's 256 kb/s: yt-dlp, run by a Python and a QuickJS that come with the app (`tools/pack_python.py` packs them) |

## Build

Rust with the `aarch64-linux-android` and `x86_64-linux-android` targets, JDK
21, and the Android SDK with its platform 37.2 and NDK 30.0.16248370 (its
place in `local.properties`, as `sdk.dir=...`):

```bash
./gradlew assembleRelease
```

The packages are in `app/build/outputs/apk/release/`: `arm64-v8a` for phones,
`x86_64` for emulators. They are signed with `keystore/release.jks`, which is
not in the repository: **keep a copy of that folder**, as Android updates the
app only with one signed by the same key. Without it, the build signs with the
debug key.

## Try it on a PC

The whole app runs without a phone, against the real YouTube Music, and saves
what it shows as pictures in `app/build/shots`:

```bash
cd core && cargo build --release --lib && cargo test --lib && cd ..
echo 'home;play;full;{"ShowSidePanel":"Lyrics"}' > steps.txt
./gradlew testDebugUnitTest -PskipEngine -Dytm.script=steps.txt
```

## Credits

Those of [Native YTM](../README.md#credits), and: Python and QuickJS for
Android as built by [Termux](https://termux.dev) and
[youtubedl-android](https://github.com/JunkFood02/youtubedl-android),
[Coil](https://coil-kt.github.io/coil/) and
[OkHttp](https://square.github.io/okhttp/) (Apache-2.0).

MIT licensed. Not affiliated with Google or YouTube.
