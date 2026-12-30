#!/bin/bash
# DictNote Android: rust cdylib -> javac -> d8 -> aapt2 -> zip -> zipalign -> apksigner
# Все пути для нативных утилит (javac/d8/aapt2/python) — в Windows-формате.
set -e
A=U:/AISess/tools/android
BT=$A/build-tools/35.0.0
PLAT=$A/platforms/android-35/android.jar
P=U:/AISess/tinyasr/dictnote-android
PY="C:/Users/OldDev/AppData/Local/Programs/Python/Python312/python.exe"
VER=1.7
VC=17
export PATH="$HOME/.cargo/bin:$PATH"

echo "== 1. rust (aarch64-linux-android)"
cd /u/AISess/tinyasr/dictnote-android/jni
cargo build --release --target aarch64-linux-android
SO=$P/jni/target/aarch64-linux-android/release/libdictnote_jni.so
ls -la "$SO"

echo "== 2. javac"
rm -rf $P/build/classes $P/build/dex
mkdir -p $P/build/classes $P/build/dex
cd $P/app/src
javac -nowarn --release 17 -cp "$PLAT" -d $P/build/classes $(find . -name '*.java')
cd $P

echo "== 3. d8 -> dex"
cd $P/build/classes
"$BT/d8.bat" --release --min-api 26 --lib "$PLAT" --output $P/build/dex $(find . -name '*.class') 2>&1 | tail -2
cd $P

echo "== 4. aapt2 compile+link"
rm -f $P/build/res.zip $P/build/base.apk
"$BT/aapt2.exe" compile --dir $P/app/res -o $P/build/res.zip
"$BT/aapt2.exe" link -o $P/build/base.apk -I "$PLAT" --manifest $P/app/AndroidManifest.xml \
    -R $P/build/res.zip -A $P/assets --auto-add-overlay \
    --min-sdk-version 26 --target-sdk-version 35 \
    --version-code $VC --version-name $VER

echo "== 5. assemble apk"
env -u PYTHONPATH -u PYTHONHOME "$PY" $P/mkapk.py $P/build/base.apk $P/build/dex/classes.dex "$SO" $P/build/unsigned.apk

echo "== 6. zipalign + sign"
rm -f $P/build/aligned.apk $P/DictNote-$VER-android.apk
"$BT/zipalign.exe" -f 4 $P/build/unsigned.apk $P/build/aligned.apk
export KS_PW=$(cat /u/AISess/tinyasr/dictnote-android/keystore.pass)
"$BT/apksigner.bat" sign --ks $P/dictnote.keystore --ks-key-alias dictnote \
    --ks-pass env:KS_PW --key-pass env:KS_PW \
    --out $P/DictNote-$VER-android.apk $P/build/aligned.apk
unset KS_PW
ls -la $P/DictNote-$VER-android.apk
echo "== DONE"
