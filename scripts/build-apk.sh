#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$ROOT_DIR/android"
RUST_DIR="$ANDROID_DIR/rust-core"
BUILD_DIR="$ANDROID_DIR/build"
OUT_APK="$ANDROID_DIR/smart-scanner.apk"

# Locate JDK
if [[ -z "${JAVA_HOME:-}" ]]; then
    for cand in "$HOME/java"/17* "$HOME/.local/jdks"/jdk-21* /usr/lib/jvm/java-21-openjdk-amd64 /usr/lib/jvm/java-17-openjdk-amd64; do
        if [[ -x "$cand/bin/javac" ]]; then
            export JAVA_HOME="$cand"
            break
        fi
    done
fi
if [[ -z "${JAVA_HOME:-}" || ! -x "$JAVA_HOME/bin/javac" ]]; then
    echo "ERROR: javac not found. Set JAVA_HOME to a JDK 17/21 installation." >&2
    exit 1
fi
export PATH="$JAVA_HOME/bin:$PATH"

# Locate Android SDK
if [[ -z "${ANDROID_HOME:-}" ]]; then
    for cand in "$HOME/Android/Sdk" "$HOME/.android/sdk" "/opt/android-sdk"; do
        if [[ -d "$cand/build-tools" && -d "$cand/platforms" ]]; then
            export ANDROID_HOME="$cand"
            break
        fi
    done
fi
if [[ -z "${ANDROID_HOME:-}" ]]; then
    echo "ERROR: ANDROID_HOME not found." >&2
    exit 1
fi

BUILD_TOOLS="$(ls -1 "$ANDROID_HOME/build-tools" | sort -V | tail -n 1)"
PLATFORM="$(ls -1 "$ANDROID_HOME/platforms" | grep '^android-' | sort -V | tail -n 1)"
NDK_DIR="$(ls -1d "$ANDROID_HOME/ndk"/* 2>/dev/null | sort -V | tail -n 1 || true)"

if [[ -z "$BUILD_TOOLS" || -z "$PLATFORM" || -z "$NDK_DIR" ]]; then
    echo "ERROR: Need build-tools, platforms, and ndk installed inside $ANDROID_HOME" >&2
    exit 1
fi

BT_BIN="$ANDROID_HOME/build-tools/$BUILD_TOOLS"
ANDROID_JAR="$ANDROID_HOME/platforms/$PLATFORM/android.jar"
TOOLCHAIN_BIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"
API_LEVEL=24

echo "==> Using JAVA_HOME:    $JAVA_HOME"
echo "==> Using ANDROID_HOME: $ANDROID_HOME"
echo "==> Using build-tools:  $BUILD_TOOLS"
echo "==> Using platform:     $PLATFORM"
echo "==> Using NDK:          $NDK_DIR"

# 1. Build Rust NDK shared library (arm64-v8a)
echo "==> Building Rust NDK library (aarch64-linux-android)..."
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN_BIN/aarch64-linux-android${API_LEVEL}-clang"
export CC_aarch64_linux_android="$TOOLCHAIN_BIN/aarch64-linux-android${API_LEVEL}-clang"
export AR_aarch64_linux_android="$TOOLCHAIN_BIN/llvm-ar"

(cd "$RUST_DIR" && cargo build --release --target aarch64-linux-android)

SO_SRC="$RUST_DIR/target/aarch64-linux-android/release/libsmart_scanner_core.so"
if [[ ! -f "$SO_SRC" ]]; then
    echo "ERROR: Missing compiled library $SO_SRC" >&2
    exit 1
fi

# 2. Prepare clean build workspace
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$BUILD_DIR/apk/lib/arm64-v8a"
cp "$SO_SRC" "$BUILD_DIR/apk/lib/arm64-v8a/libsmart_scanner_core.so"

# 3. Compile Android resources with aapt2
echo "==> Compiling resources with aapt2..."
"$BT_BIN/aapt2" compile --dir "$ANDROID_DIR/res" -o "$BUILD_DIR/resources.zip"

"$BT_BIN/aapt2" link \
    -o "$BUILD_DIR/unsigned.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$ANDROID_DIR/AndroidManifest.xml" \
    --java "$BUILD_DIR/gen" \
    "$BUILD_DIR/resources.zip"

# 4. Compile Java sources
echo "==> Compiling Java sources..."
mapfile -t JAVA_FILES < <(find "$ANDROID_DIR/src" "$BUILD_DIR/gen" -name "*.java")
javac --release 11 \
    -classpath "$ANDROID_JAR" \
    -d "$BUILD_DIR/classes" \
    "${JAVA_FILES[@]}"

# 5. Convert bytecode to DEX with d8
echo "==> Running d8..."
mapfile -t CLASS_FILES < <(find "$BUILD_DIR/classes" -name "*.class")
"$BT_BIN/d8" \
    --lib "$ANDROID_JAR" \
    --min-api "$API_LEVEL" \
    --output "$BUILD_DIR/dex" \
    "${CLASS_FILES[@]}"

# 6. Package classes.dex and libsmart_scanner_core.so into APK
echo "==> Packaging APK..."
cp "$BUILD_DIR/dex/classes.dex" "$BUILD_DIR/apk/classes.dex"
(cd "$BUILD_DIR/apk" && zip -q -r "$BUILD_DIR/unsigned.apk" classes.dex lib/)

# 7. Align and sign APK
"$BT_BIN/zipalign" -f -p 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

KEYSTORE="$HOME/.android/debug.keystore"
if [[ ! -f "$KEYSTORE" ]]; then
    mkdir -p "$HOME/.android"
    keytool -genkeypair -v -keystore "$KEYSTORE" -storepass android \
        -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 \
        -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
fi

echo "==> Signing APK..."
"$BT_BIN/apksigner" sign \
    --ks "$KEYSTORE" \
    --ks-pass pass:android \
    --key-pass pass:android \
    --ks-key-alias androiddebugkey \
    --out "$OUT_APK" \
    "$BUILD_DIR/aligned.apk"

echo "==> Built APK: $OUT_APK ($(du -h "$OUT_APK" | cut -f1))"
