#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

export JAVA_HOME="${JAVA_HOME:-$HOME/.local/jdk-17}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$HOME/.local/bin:$ANDROID_HOME/platform-tools:$PATH"

# Prefer the dedicated Milewage Tracker keystore (never shared with self-hosted app.milewage.phone)
KEYSTORE_ENV=""
if [[ -f "$HOME/.milewage/milewage-tracker.env" ]]; then
  KEYSTORE_ENV="$HOME/.milewage/milewage-tracker.env"
elif [[ -f "/mnt/c/Users/Rajkumar Neupane/.milewage/milewage-tracker.env" ]]; then
  KEYSTORE_ENV="/mnt/c/Users/Rajkumar Neupane/.milewage/milewage-tracker.env"
fi

if [[ -n "$KEYSTORE_ENV" ]]; then
  echo "Loading Milewage Tracker signing config from $KEYSTORE_ENV"
  eval "$(sed -E "s|(MILEWAGE_KEYSTORE_PATH=['\"]?)/c/|\1/mnt/c/|g" "$KEYSTORE_ENV")"
  export MILEWAGE_KEYSTORE_PATH MILEWAGE_KEYSTORE_PASSWORD MILEWAGE_KEY_ALIAS MILEWAGE_KEY_PASSWORD
fi

VERSION="$(tr -d '[:space:]' < "$ROOT/VERSION")"
rm -rf "$ROOT/dist"
mkdir -p "$ROOT/dist"

echo "1/3 Running stateless map-matcher gateway tests..."
node "$ROOT/infra/map-matcher/test.mjs"

echo "2/3 Running unit tests, lint, manifest/de-Googled policy gates, and Play Store AAB build..."
./gradlew test lint :app:checkDebugPolicy :app:checkReleasePolicy bundleRelease --no-daemon
cp "$ROOT/app/build/outputs/bundle/release/app-release.aab" "$ROOT/dist/milewage-tracker-${VERSION}.aab"

echo "3/3 Building slim per-ABI and universal release APKs..."
./gradlew assembleRelease -Pmilewage.splits=true --no-daemon

APK_DIR="$ROOT/app/build/outputs/apk/release"
cp "$APK_DIR/app-arm64-v8a-release.apk" "$ROOT/dist/milewage-tracker-${VERSION}-arm64-v8a.apk"
cp "$APK_DIR/app-universal-release.apk" "$ROOT/dist/milewage-tracker-${VERSION}-universal.apk"

APKSIGNER="$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -n 1)"
if [[ -n "$APKSIGNER" ]]; then
  echo "Verifying APK signatures..."
  "$APKSIGNER" verify --print-certs "$ROOT/dist/milewage-tracker-${VERSION}-arm64-v8a.apk"
  "$APKSIGNER" verify "$ROOT/dist/milewage-tracker-${VERSION}-universal.apk"
fi

(
  cd "$ROOT/dist"
  sha256sum milewage-tracker-${VERSION}* > SHA256SUMS.txt
)

ls -lh "$ROOT/dist/"
cat "$ROOT/dist/SHA256SUMS.txt"
