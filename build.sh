#!/bin/sh
# Build the LSPosed module APK with plain JDK + aapt + d8 (no Gradle).
# Needs: javac (JDK 17+), aapt, zipalign, apksigner, plus ANDROID_JAR and D8_JAR.
set -eu
cd "$(dirname "$0")"
ANDROID_JAR=${ANDROID_JAR:-/opt/android-sdk/android-36/android.jar}
D8_JAR=${D8_JAR:-/opt/android-sdk/android-16/lib/d8.jar}
AAPT_JAR=${AAPT_JAR:-/opt/android-sdk/android-11/android.jar}  # old aapt cannot parse newer framework resource tables
KEYSTORE=${KEYSTORE:-$HOME/.android/emojishortcodes.jks}
OUT=build
rm -rf "$OUT"; mkdir -p "$OUT/stubs" "$OUT/classes" "$OUT/dex"

# Compile-only: libxposed API 102 sources + annotation stubs (provided by LSPosed at runtime).
javac -nowarn --release 17 -cp "$ANDROID_JAR" -d "$OUT/stubs" $(find stubs libxposed-api -name '*.java')
javac -Xlint:-options --release 17 -cp "$ANDROID_JAR:$OUT/stubs" -d "$OUT/classes" $(find src -name '*.java')
java -cp "$D8_JAR" com.android.tools.r8.D8 --release --min-api 31 --lib "$ANDROID_JAR" \
    --classpath "$OUT/stubs" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

aapt package -f -M AndroidManifest.xml -S res -A assets -I "$AAPT_JAR" -F "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex)
(cd meta && zip -qr ../"$OUT"/unsigned.apk META-INF)   # java_init.list, module.prop, scope.list
zipalign -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

if [ ! -f "$KEYSTORE" ]; then
    mkdir -p "$(dirname "$KEYSTORE")"
    keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android -alias key \
        -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Gboard Emoji Shortcodes" >/dev/null 2>&1
fi
apksigner sign --ks "$KEYSTORE" --ks-pass pass:android --ks-key-alias key \
    --out "$OUT/gboard-emoji-shortcodes.apk" "$OUT/aligned.apk"
ls -l "$OUT/gboard-emoji-shortcodes.apk"
