#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LIBREDWG_VERSION="${LIBREDWG_VERSION:-0.13.3}"
API_LEVEL="${API_LEVEL:-26}"
WORK_DIR="$ROOT_DIR/third_party"
TARBALL="$WORK_DIR/libredwg-${LIBREDWG_VERSION}.tar.xz"
SRC_DIR="$WORK_DIR/libredwg-${LIBREDWG_VERSION}"
BUILD_DIR="$WORK_DIR/build-arm64"
OUT_DIR="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a"

# Locate Android NDK
NDK_DIR=""
for candidate in "${ANDROID_NDK_LATEST_HOME:-}" "${ANDROID_NDK_HOME:-}" "${ANDROID_NDK_ROOT:-}"; do
    if [[ -n "$candidate" && -d "$candidate/toolchains/llvm/prebuilt/linux-x86_64" ]]; then
        NDK_DIR="$candidate"
        break
    fi
done

if [[ -z "$NDK_DIR" && -n "${ANDROID_HOME:-}" && -d "$ANDROID_HOME/ndk" ]]; then
    NDK_DIR="$(ls -d "$ANDROID_HOME/ndk/"* 2>/dev/null | sort -V | tail -n 1 || true)"
fi

if [[ -z "$NDK_DIR" || ! -d "$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64" ]]; then
    echo "ERROR: Android NDK bulunamadi. ANDROID_NDK_LATEST_HOME veya ANDROID_HOME/ndk ayarli olmali." >&2
    exit 1
fi

echo "==> Using Android NDK: $NDK_DIR"
TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64"

mkdir -p "$WORK_DIR" "$OUT_DIR"

if [[ ! -f "$TARBALL" ]]; then
    echo "==> Downloading LibreDWG ${LIBREDWG_VERSION}..."
    curl -fL --retry 3 \
        "https://ftp.gnu.org/gnu/libredwg/libredwg-${LIBREDWG_VERSION}.tar.xz" \
        -o "$TARBALL" || \
    curl -fL --retry 3 \
        "https://github.com/LibreDWG/libredwg/releases/download/${LIBREDWG_VERSION}/libredwg-${LIBREDWG_VERSION}.tar.xz" \
        -o "$TARBALL"
fi

if [[ ! -d "$SRC_DIR" ]]; then
    echo "==> Extracting LibreDWG ${LIBREDWG_VERSION}..."
    tar -xf "$TARBALL" -C "$WORK_DIR"
fi

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR"
cd "$BUILD_DIR"

export CC="$TOOLCHAIN/bin/aarch64-linux-android${API_LEVEL}-clang"
export CXX="$TOOLCHAIN/bin/aarch64-linux-android${API_LEVEL}-clang++"
export AR="$TOOLCHAIN/bin/llvm-ar"
export RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
export STRIP="$TOOLCHAIN/bin/llvm-strip"
export LD="$TOOLCHAIN/bin/ld.lld"
export CFLAGS="-fPIC -O2 -D__ANDROID_API__=${API_LEVEL}"
export CXXFLAGS="-fPIC -O2 -D__ANDROID_API__=${API_LEVEL}"

echo "==> Configuring LibreDWG for arm64-v8a (API ${API_LEVEL})..."
"$SRC_DIR/configure" \
    --host=aarch64-linux-android \
    --build=x86_64-pc-linux-gnu \
    --enable-static \
    --disable-shared \
    --disable-bindings \
    --disable-docs \
    --disable-pcre \
    --enable-release \
    ac_cv_header_pcre2_h=no \
    ac_cv_func_malloc_0_nonnull=yes \
    ac_cv_func_realloc_0_nonnull=yes

echo "==> Compiling libredwg.a..."
make -C src -j"$(nproc)" libredwg.la

STATIC_LIB="$BUILD_DIR/src/.libs/libredwg.a"
if [[ ! -f "$STATIC_LIB" ]]; then
    echo "ERROR: libredwg.a uretilemedi!" >&2
    exit 1
fi

echo "==> Compiling JNI bridge libdwgbridge.so..."
"$CC" -shared -fPIC -O2 \
    -I"$SRC_DIR/include" \
    -I"$SRC_DIR/src" \
    -I"$BUILD_DIR/src" \
    "$ROOT_DIR/native/dwg_bridge.c" \
    "$STATIC_LIB" \
    -llog -lm \
    -o "$OUT_DIR/libdwgbridge.so"

"$STRIP" --strip-unneeded "$OUT_DIR/libdwgbridge.so"

ls -lh "$OUT_DIR/libdwgbridge.so"
echo "==> Done! libdwgbridge.so ready for packaging."
