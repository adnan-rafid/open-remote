#!/usr/bin/env bash
# Builds open-remote.apk with the plain Android SDK (no Gradle).
# Needs: JDK 17 or later, Python 3, Android SDK build-tools 35.0.0 and platforms/android-35.
# TV files in ../my-tvs are checked and built into the app.
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-${LOCALAPPDATA:-$HOME}/Android/Sdk}"
[ -d "$SDK" ] || SDK="$HOME/Library/Android/sdk"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-35/android.jar"
[ -f "$JAR" ] || { echo "Android SDK platform 35 not found. Set ANDROID_HOME."; exit 1; }
PY=$(command -v python3 || command -v python)
OUT=build
rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/helper" "$OUT/assets/tvs"
d8() { java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --lib "$JAR" "$@"; }

if ls ../my-tvs/*.json >/dev/null 2>&1; then
  "$PY" ../tools/tv.py check ../my-tvs/*.json
  cp ../my-tvs/*.json "$OUT/assets/tvs/"
fi

# TV-side helper for adb devices (app list with icons, fast typing), run on the TV with app_process
javac -encoding UTF-8 --release 11 -classpath "$JAR" -d "$OUT/helper" helper/*.java
d8 --min-api 24 --output "$OUT/helper" $(find "$OUT/helper" -name '*.class')
cp "$OUT/helper/classes.dex" "$OUT/assets/tvapps.dex"

"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -A "$OUT/assets" \
  --min-sdk-version 26 --target-sdk-version 35 -o "$OUT/unsigned.apk" "$OUT/res.zip"
javac -encoding UTF-8 --release 11 -classpath "$JAR" -d "$OUT/classes" $(find src -name '*.java')
d8 --min-api 26 --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
"$PY" -I -c "import zipfile,sys; z=zipfile.ZipFile(sys.argv[1],'a'); z.write(sys.argv[2],'classes.dex'); z.close()" \
  "$OUT/unsigned.apk" "$OUT/dex/classes.dex"
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

# Your own signing key. Keep both files: without them you cannot update the app on your phone.
# Never publish them (.gitignore leaves them out).
if [ ! -f release.keystore ]; then
  "$PY" -c "import secrets; print(secrets.token_urlsafe(24))" > keystore.password
  keytool -genkeypair -keystore release.keystore -alias remote -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass:file keystore.password -keypass:file keystore.password -dname "CN=Open Remote"
fi
java -jar "$BT/lib/apksigner.jar" sign --ks release.keystore --ks-pass file:keystore.password --out open-remote.apk "$OUT/aligned.apk"
java -jar "$BT/lib/apksigner.jar" verify open-remote.apk
echo "Built $(pwd)/open-remote.apk"
