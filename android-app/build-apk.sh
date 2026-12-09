#!/bin/bash
set -euo pipefail

# Unset Termux vars so Android SDK / Java tools run cleanly inside Debian chroot
unset PREFIX TERMUX_VERSION TERMUX__PREFIX TERMUX_APP_PID TERMUX_IS_DEBUGGABLE_BUILD \
      TERMUX_MAIN_PACKAGE_FORMAT TERMUX__HOME TERMUX_APP__SE_INFO TERMUX__ROOTFS_DIR \
      TERMUX_APK_RELEASE TERMUX_APP__SE_FILE_CONTEXT TERMUX_APP__LEGACY_DATA_DIR \
      TERMUX__SE_PROCESS_CONTEXT TERMUX_APP__DATA_DIR

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT_DIR"

ANDROID_JAR="${ANDROID_JAR:-/opt/android-sdk/android.jar}"
D8_JAR="${D8_JAR:-/opt/android-sdk/d8.jar}"
ANNOTATION_JAR="$ROOT_DIR/libs/annotation-1.5.0.jar"
XZ_JAR="$ROOT_DIR/libs/xz-1.9.jar"

for f in "$ANDROID_JAR" "$D8_JAR" "$ANNOTATION_JAR" "$XZ_JAR" \
         "$ROOT_DIR/AndroidManifest.xml" \
         "$ROOT_DIR/assets/fonts/MesloLGS_NF_Regular.ttf"; do
  if [ ! -f "$f" ]; then
    echo "ERROR: Missing required dependency: $f" >&2
    exit 1
  fi
done

FOUND_ABIS=""
for abi in arm64-v8a armeabi-v7a; do
  if [ -f "$ROOT_DIR/jniLibs/$abi/libdebianterm_core.so" ]; then
    FOUND_ABIS="${FOUND_ABIS:+$FOUND_ABIS, }$abi"
  fi
done
if [ -z "$FOUND_ABIS" ]; then
  echo "[!] Notice: No native libdebianterm_core.so present under jniLibs/."
  echo "[!] Building hybrid APK with automatic Java-fallback mode; populate jniLibs/<abi>/libdebianterm_core.so via CI for full Rust runtime."
else
  echo "[+] Bundling Android native libdebianterm_core.so for: $FOUND_ABIS"
fi

echo "[1/7] Cleaning build directory..."
rm -rf build
mkdir -p build/gen build/classes build/dex

echo "[2/7] Compiling resources with aapt2..."
aapt2 compile --dir res -o build/res.zip
ASSETS_ARG=""
if [ -d assets ]; then
  ASSETS_ARG="-A assets"
fi
aapt2 link \
  -I "$ANDROID_JAR" \
  $ASSETS_ARG \
  --manifest AndroidManifest.xml \
  --extra-packages com.termux.view \
  --java build/gen \
  -o build/unaligned.apk \
  build/res.zip

echo "[3/7] Compiling Java sources (-source 1.8 -target 1.8)..."
find src build/gen -name '*.java' | sort > build/sources.list
javac \
  -encoding UTF-8 \
  -source 1.8 \
  -target 1.8 \
  -Xlint:-options \
  -cp "$ANDROID_JAR:$ANNOTATION_JAR:$XZ_JAR" \
  -d build/classes \
  @build/sources.list

echo "[4/7] Building DEX with d8..."
CLASS_FILES="$(find build/classes -name '*.class' | sort)"
java -cp "$D8_JAR" com.android.tools.r8.D8 \
  --min-api 24 \
  --release \
  --lib "$ANDROID_JAR" \
  --output build/dex \
  $CLASS_FILES \
  "$XZ_JAR"

echo "[5/7] Packaging DEX and jniLibs into APK..."
python3 - << 'PYEOF'
import os, zipfile

src_apk = "build/unaligned.apk"
tmp_apk = "build/unaligned.tmp.apk"
inject = {
    "classes.dex": ("build/dex/classes.dex", zipfile.ZIP_DEFLATED),
}
for abi in ("arm64-v8a", "armeabi-v7a"):
    abi_dir = os.path.join("jniLibs", abi)
    if os.path.isdir(abi_dir):
        for fname in sorted(os.listdir(abi_dir)):
            if fname.endswith(".so"):
                inject[f"lib/{abi}/{fname}"] = (os.path.join(abi_dir, fname), zipfile.ZIP_STORED)
for i in range(2, 10):
    dex_p = f"build/dex/classes{i}.dex"
    if os.path.exists(dex_p):
        inject[f"classes{i}.dex"] = (dex_p, zipfile.ZIP_DEFLATED)

with zipfile.ZipFile(src_apk, "r") as zin, zipfile.ZipFile(tmp_apk, "w") as zout:
    for item in zin.infolist():
        if item.filename in inject:
            continue
        data = zin.read(item.filename)
        zout.writestr(item, data)
    for arcname, (fpath, comp) in inject.items():
        zout.write(fpath, arcname=arcname, compress_type=comp)

os.replace(tmp_apk, src_apk)
PYEOF

echo "[6/7] Aligning APK with zipalign..."
zipalign -f -p 4 build/unaligned.apk build/aligned.apk

if [ -z "${KEYSTORE:-}" ]; then
  if [ -f /root/.config/debianterm/debianterm.keystore ]; then
    KEYSTORE=/root/.config/debianterm/debianterm.keystore
  elif [ -f /root/debian-termux/debianterm.keystore ]; then
    KEYSTORE=/root/debian-termux/debianterm.keystore
  else
    KEYSTORE="$ROOT_DIR/build/debug.keystore"
  fi
fi
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -alias debianterm \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -storepass debianterm \
    -keypass debianterm \
    -dname "CN=DebianTermHybrid,O=Homelab,C=ES" >/dev/null 2>&1
fi

echo "[7/7] Signing and verifying APK (keystore: $KEYSTORE)..."
apksigner sign \
  --ks "$KEYSTORE" \
  --ks-key-alias debianterm \
  --ks-pass pass:debianterm \
  --key-pass pass:debianterm \
  --out build/DebianTerm-rust-hybrid.apk \
  build/aligned.apk

apksigner verify --verbose build/DebianTerm-rust-hybrid.apk
VERSION_NAME="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -n 1)"
if [ "${SKIP_DOWNLOAD_COPY:-0}" != "1" ] && [ -d /sdcard/Download ] && [ -w /sdcard/Download ] && [ -n "$VERSION_NAME" ]; then
  cp build/DebianTerm-rust-hybrid.apk "/sdcard/Download/DebianTerm-v${VERSION_NAME}-rust-hybrid.apk"
  echo "Copiado a /sdcard/Download/DebianTerm-v${VERSION_NAME}-rust-hybrid.apk"
fi
ls -lh build/DebianTerm-rust-hybrid.apk
