#!/usr/bin/env bash
# Builds the APK with nothing but the Android SDK build-tools and a Kotlin compiler:
# aapt2 (resources) → javac (R) → kotlinc (app, compiled against android.jar) → d8 → zipalign → apksigner.
# It compiles the same sources, resources and manifest as the Gradle build. It exists for machines that can't
# reach Google Maven (where the Gradle plugin lives), and it is how the APK was built for emulator tests.
#
#   tools/build-apk.sh [debug|release]
#
#   ANDROID_HOME    Android SDK (needs platforms;android-36 and build-tools;36.0.0)
#   KOTLIN_HOME     kotlinc distribution (default /opt/tools/kotlinc)
#   KEYSTORE, KEYSTORE_PASS, KEY_ALIAS, KEY_PASS   release signing; debug keystore if unset
set -euo pipefail

TYPE="${1:-debug}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk-36}}"
KOTLIN_HOME="${KOTLIN_HOME:-/opt/tools/kotlinc}"
BT="$SDK/build-tools/${BUILD_TOOLS:-36.0.0}"
ANDROID_JAR="$SDK/platforms/android-${COMPILE_SDK:-36}/android.jar"
# shellcheck disable=SC1091
source "$ROOT/app/version.properties"
APP_ID="com.saketh.liftfuel"
OUT="$ROOT/build/apk/$TYPE"

[ -f "$ANDROID_JAR" ] || { echo "Missing $ANDROID_JAR" >&2; exit 1; }
[ -x "$BT/aapt2" ] || { echo "Missing build-tools at $BT" >&2; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "== resources"
"$BT/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$OUT/res/main.zip"
OVERLAY=()
if [ -d "$ROOT/app/src/$TYPE/res" ]; then
  "$BT/aapt2" compile --dir "$ROOT/app/src/$TYPE/res" -o "$OUT/res/$TYPE.zip"
  OVERLAY=(-R "$OUT/res/$TYPE.zip")
fi
# The source manifest has no package attribute (Gradle supplies the namespace); add it for aapt2.
sed "s|<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">|<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"$APP_ID\">|" \
  "$ROOT/app/src/main/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
DEBUG_FLAG=()
[ "$TYPE" = debug ] && DEBUG_FLAG=(--debug-mode)
"$BT/aapt2" link -o "$OUT/base.apk" -I "$ANDROID_JAR" --manifest "$OUT/AndroidManifest.xml" \
  --java "$OUT/gen" --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" --auto-add-overlay \
  "${DEBUG_FLAG[@]}" "$OUT/res/main.zip" "${OVERLAY[@]}"

echo "== compile"
javac --release 17 -nowarn -d "$OUT/classes" $(find "$OUT/gen" -name '*.java')
# -no-jdk + android.jar: the code may only use APIs that exist on Android, as with the Gradle build.
"$KOTLIN_HOME/bin/kotlinc" -no-jdk -jvm-target 17 -nowarn \
  -cp "$ANDROID_JAR:$OUT/classes" -d "$OUT/classes" "$ROOT/app/src/main/java" 2>&1 | grep -v '^warning:' || true
[ -f "$OUT/classes/com/saketh/liftfuel/MainActivity.class" ] || { echo "Kotlin compilation failed" >&2; exit 1; }

echo "== dex"
D8_MODE=(--debug)
[ "$TYPE" = release ] && D8_MODE=(--release)
"$BT/d8" "${D8_MODE[@]}" --min-api "$MIN_SDK" --lib "$ANDROID_JAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') "$KOTLIN_HOME/lib/kotlin-stdlib.jar"

echo "== package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q -X "$OUT/unsigned.apk" classes*.dex)
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

if [ "$TYPE" = release ] && [ -n "${KEYSTORE:-}" ]; then
  SIGN=(--ks "$KEYSTORE" --ks-pass "pass:${KEYSTORE_PASS:?}" --ks-key-alias "${KEY_ALIAS:?}" --key-pass "pass:${KEY_PASS:-$KEYSTORE_PASS}")
else
  DEBUG_KS="$HOME/.android/debug.keystore"
  if [ ! -f "$DEBUG_KS" ]; then
    mkdir -p "$(dirname "$DEBUG_KS")"
    keytool -genkeypair -keystore "$DEBUG_KS" -storepass android -keypass android -alias androiddebugkey \
      -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
  fi
  [ "$TYPE" = release ] && echo "note: KEYSTORE not set, signing release with the debug key"
  SIGN=(--ks "$DEBUG_KS" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android)
fi
FINAL="$ROOT/build/outputs/lift-fuel-companion-$TYPE.apk"
mkdir -p "$(dirname "$FINAL")"
"$BT/apksigner" sign "${SIGN[@]}" --out "$FINAL" "$OUT/aligned.apk"
"$BT/apksigner" verify "$FINAL"
echo "Built $FINAL ($(du -h "$FINAL" | cut -f1))"
