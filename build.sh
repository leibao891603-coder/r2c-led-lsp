#!/bin/bash
# Manual APK build: javac + d8 + aapt2 + zipalign + apksigner (no Gradle).
set -euo pipefail
cd "$(dirname "$0")"
TC="$PWD/toolchain"
export JAVA_HOME="$TC/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$TC/android-15"
AJAR="$TC/android-35/android.jar"
XAPI="$TC/libxposed-aar/classes.jar"
ROOT="$PWD"
OUT="$PWD/out"
rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex"

javac -encoding UTF-8 --release 11 -cp "$AJAR:$XAPI" -d "$OUT/classes" $(find src -name '*.java')
"$BT/d8" --lib "$AJAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -I "$AJAR" --manifest AndroidManifest.xml "$OUT/res.zip" \
  --min-sdk-version 29 --target-sdk-version 35 \
  -o "$OUT/unsigned.apk"

cd "$OUT"
cp dex/classes.dex .
zip -q unsigned.apk classes.dex
cd "$ROOT"
zip -q "$OUT/unsigned.apk" META-INF/xposed/java_init.list META-INF/xposed/module.prop META-INF/xposed/scope.list

if [ ! -f "$ROOT/r2cled.keystore" ]; then
  keytool -genkeypair -keystore "$ROOT/r2cled.keystore" -alias r2cled \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass r2cled123 -keypass r2cled123 \
    -dname "CN=R2C LED, O=LongQi, C=CN" >/dev/null 2>&1
fi
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$ROOT/r2cled.keystore" \
  --ks-pass pass:r2cled123 --key-pass pass:r2cled123 \
  --out "$ROOT/R2C-LED-LSP-v1.8.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify --verbose "$ROOT/R2C-LED-LSP-v1.8.apk" | head -n 5
unzip -l "$ROOT/R2C-LED-LSP-v1.8.apk"
ls -lh "$ROOT/R2C-LED-LSP-v1.8.apk"
