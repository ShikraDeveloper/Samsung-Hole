#!/usr/bin/env bash
# Builds Shikra Ring without Gradle: aapt2 + javac + d8 + apksigner.
# Needs ANDROID_HOME with platforms/android-$API and build-tools/$BT installed.
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
[ -d "$SDK" ] || { echo "Android SDK not found at $SDK (install Android Studio first)"; exit 1; }
# newest installed platform and build-tools, unless set
if [ -z "${API:-}" ] && [ -d "$SDK/platforms/android-35" ]; then API=35; fi
API="${API:-$(ls "$SDK/platforms" | sed 's/android-//' | grep -E '^[0-9]+$' | sort -n | tail -1)}"
BT="${BT:-$(ls "$SDK/build-tools" | sort -V | tail -1)}"
echo "SDK $SDK · platform $API · build-tools $BT"
# use the JDK that ships with Android Studio when there is no java on PATH
if ! command -v javac >/dev/null 2>&1 && [ -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin" ]; then
  export PATH="/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin:$PATH"
fi
JAR="$SDK/platforms/android-$API/android.jar"
TOOLS="$SDK/build-tools/$BT"
OUT=build

rm -rf "$OUT" && mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "› resources"
"$TOOLS/aapt2" compile --dir res -o "$OUT/res.zip"
sed 's|<manifest |<manifest package="com.shikra.ring" |' AndroidManifest.xml > "$OUT/AndroidManifest.xml"
"$TOOLS/aapt2" link -I "$JAR" --manifest "$OUT/AndroidManifest.xml" \
  --min-sdk-version 30 --target-sdk-version "$API" \
  --version-code 1 --version-name 1.0 \
  --java "$OUT/gen" -o "$OUT/base.apk" "$OUT/res.zip"

echo "› java"
javac -Xlint:-options -source 8 -target 8 -encoding UTF-8 \
  -bootclasspath "$JAR:$TOOLS/core-lambda-stubs.jar" -classpath "$JAR" -d "$OUT/classes" \
  $(find src "$OUT/gen" -name '*.java')

echo "› dex"
"$TOOLS/d8" --release --min-api 30 --lib "$JAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

echo "› package"
cp "$OUT/base.apk" "$OUT/unaligned.apk"
(cd "$OUT/dex" && zip -q -j ../unaligned.apk classes.dex)
"$TOOLS/zipalign" -f -p 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"

KS="${KEYSTORE:-shikra-ring.keystore}"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass shikraring -keypass shikraring \
    -alias shikra -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Shikra Ring, O=ShikraTravel, C=AE" >/dev/null 2>&1
fi
"$TOOLS/apksigner" sign --ks "$KS" --ks-pass pass:shikraring --key-pass pass:shikraring \
  --out "$OUT/ShikraRing.apk" "$OUT/aligned.apk"
"$TOOLS/apksigner" verify "$OUT/ShikraRing.apk"
ls -l "$OUT/ShikraRing.apk"
