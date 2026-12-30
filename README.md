# Milewage Tracker

Milewage Tracker (`app.milewage.standalone`) is a free, open-source, standalone Android mileage tracker. All shifts, routes, vehicles, and odometer records live locally on your phone with zero accounts, zero paywalls, and zero Google Play Services dependencies.

<p align="center">
  <img src="docs/screenshots/home.png" width="260" alt="Home screen" />
  <img src="docs/screenshots/shift-detail-map.png" width="260" alt="Shift detail street map" />
  <img src="docs/screenshots/settings.png" width="260" alt="Settings screen" />
</p>

## Features

1. Instant shift recording: start and end shifts in one tap without mandatory odometer pop-ups.
2. Forgotten-drive recovery: uses the hardware significant-motion sensor of the phone to sleep at zero GPS drain while parked, catch drives you forgot to start, and pause automatically at 15 percent battery.
3. Business and Personal classification: switch whole shifts or multi-stop legs between Business and Personal in one tap.
4. De-Googled vector street maps: renders interactive street maps with MapLibre Native and OpenFreeMap tiles, and falls back to an offline route sketch when you have no signal.
5. On-device PDF and CSV reports: generate tax and reimbursement reports directly on your phone without watermarks or cloud uploads.
6. Portable `.milewage` backups: export and import your full history as a compressed `.milewage` bundle, with optional AES-256-GCM password encryption.

## Installation

Download the latest signed APK from [GitHub Releases](https://github.com/raiz-toff/milewage-tracker/releases):

1. Modern Android phones (64-bit ARM): install `milewage-tracker-<version>-arm64-v8a.apk`.
2. Older devices or x86_64 emulators: install `milewage-tracker-<version>-universal.apk`.
3. Automatic updates with Obtainium: add `https://github.com/raiz-toff/milewage-tracker` as an app source in Obtainium.

## Building from Source

Milewage Tracker targets Android 8.0 and newer (`minSdk 26`, `targetSdk 36`, `compileSdk 37`) and compiles with JDK 17.

```bash
./gradlew test lint :app:checkDebugPolicy :app:checkReleasePolicy assembleDebug
```

The build enforces two automated policy checks on every variant:

1. Manifest policy: fails the build if any library merges an unapproved Android permission.
2. De-Googled classpath policy: fails the build if `com.google.android.gms`, Firebase, ML Kit, or Google Play libraries appear on the runtime classpath.

To build signed release APKs, an Android App Bundle (`.aab`), and `SHA256SUMS.txt` into `dist/`, run:

```bash
./build-release.sh
```

## Project Layout

1. `:engine` contains the pure Kotlin GPS track processor, Haversine distance accumulator, teleport filter, and stop segmenter.
2. `:core` contains platform-neutral shift models, polyline codecs, rate calculators, backup schemas, and the background movement state machine.
3. `:data` contains the Room 3 SQLite database (`WAL` + `synchronous = FULL`), `.milewage` backup encryption, and the optional stateless road-snapping client.
4. `:tracking` contains the Android foreground GNSS service, boot receiver, and low-battery movement watcher.
5. `:app` contains the Jetpack Compose Material 3 interface, MapLibre street map view, and PDF/CSV exporters.
6. `infra/map-matcher` contains an optional zero-storage Node 24 + Valhalla Docker gateway for snapping polylines to OSM road geometry behind your own HTTPS tunnel.

## Privacy and License

Read [PRIVACY.md](PRIVACY.md) for the full data and background-location disclosure. Milewage Tracker is licensed under the [GNU Affero General Public License v3.0](LICENSE).
