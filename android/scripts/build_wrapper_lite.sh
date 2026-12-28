#!/usr/bin/env bash
# Build the optional Wrapper Lite engine and Go media bridge for both APK ABIs.
# Apple's proprietary libraries are not downloaded or bundled by this script.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK="${WRAPPER_NDK_HOME:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}/ndk/27.2.12479018}"
if [[ ! -d "$NDK/toolchains/llvm/prebuilt" ]]; then
    echo "Android NDK 27.2.12479018 not found at $NDK" >&2
    exit 1
fi
CMAKE="${WRAPPER_CMAKE:-cmake}"
if ! "$CMAKE" --version | head -n 1 | awk '{ split($3, v, "."); exit !(v[1] > 3 || (v[1] == 3 && v[2] >= 25)) }'; then
    echo "CMake 3.25 or newer is required for Wrapper Lite" >&2
    exit 1
fi
case "$(uname -s)" in
    Linux) HOST_TAG=linux-x86_64 ;;
    Darwin) HOST_TAG=darwin-x86_64 ;;
    *) echo "This build script targets Linux or macOS hosts" >&2; exit 1 ;;
esac
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
BUILD="$ROOT/mobile/build/wrapper-lite"
SOURCE="$BUILD/src"
JNI="$BUILD/jniLibs"
mkdir -p "$JNI/arm64-v8a" "$JNI/x86_64"

python3 "$ROOT/scripts/fetch_wrapper_lite.py"
python3 "$ROOT/scripts/fetch_bridge_upstream.py"

if [[ ! -f "$ROOT/bridge/go.sum" ]]; then
    echo "android/bridge/go.sum is missing" >&2
    exit 1
fi

build_bridge() {
    local abi="$1" goarch="$2" cc_prefix="$3" triple="$4"
    local out="$JNI/$abi/libamdl_bridge.so"
    (
        cd "$ROOT/bridge"
        GOOS=android GOARCH="$goarch" CGO_ENABLED=1 \
            CC="$TOOLCHAIN/bin/${cc_prefix}26-clang" \
            CXX="$TOOLCHAIN/bin/${cc_prefix}26-clang++" \
            go build -buildmode=c-shared -trimpath \
                -ldflags='-s -w -extldflags=-Wl,-soname,libamdl_bridge.so' -o "$out" .
    )
    local stl="$TOOLCHAIN/sysroot/usr/lib/$triple/libc++_shared.so"
    [[ -f "$stl" ]] || stl="$TOOLCHAIN/lib/$triple/libc++_shared.so"
    if [[ ! -f "$stl" ]]; then
        echo "libc++_shared.so not found for $abi in $NDK" >&2
        exit 1
    fi
    cp "$stl" "$JNI/$abi/libc++_shared.so"
}

build_bridge arm64-v8a arm64 aarch64-linux-android aarch64-linux-android
build_bridge x86_64 amd64 x86_64-linux-android x86_64-linux-android

build_lite() {
    local abi="$1"
    local build="$BUILD/cmake-$abi"
    rm -rf "$build"
    "$CMAKE" -S "$ROOT/mobile/src/main/cpp/wrapper_lite" -B "$build" \
        -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_shared \
        -DANDROID_ALLOW_UNDEFINED_SYMBOLS=TRUE \
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
        -DWRAPPER_SRC="$SOURCE" -DWRAPPER_PATCHES="$ROOT/patches/wrapper-lite" \
        -DAMDL_GO_BRIDGE="$JNI/$abi/libamdl_bridge.so"
    "$CMAKE" --build "$build" --parallel 2
    cp "$build/libamdl_lite.so" "$JNI/$abi/libamdl_lite.so"
}

build_lite arm64-v8a
build_lite x86_64

READELF="$TOOLCHAIN/bin/llvm-readelf"
for abi in arm64-v8a x86_64; do
    needed="$($READELF -d "$JNI/$abi/libamdl_lite.so")"
    for name in libamdl_bridge.so libandroidappmusic.so libstoreservicescore.so \
                libmediaplatform.so libCoreFoundation.so libcurl.so libc++_shared.so; do
        if ! grep -Fq "[$name]" <<<"$needed"; then
            echo "libamdl_lite.so ($abi) is missing DT_NEEDED $name" >&2
            exit 1
        fi
    done
done

if [[ -n "${WRAPPER_APPLE_LIBS_DIR:-}" ]]; then
    for abi in arm64-v8a x86_64; do
        source_libs="$WRAPPER_APPLE_LIBS_DIR/$abi"
        if [[ ! -d "$source_libs" && "$abi" == arm64-v8a && -f "$WRAPPER_APPLE_LIBS_DIR/libCoreFP.so" ]]; then
            source_libs="$WRAPPER_APPLE_LIBS_DIR"
        fi
        [[ -d "$source_libs" ]] || continue
        for library in "$source_libs"/*.so; do
            [[ -f "$library" ]] || continue
            name="$(basename "$library")"
            case "$name" in
                libamdl_lite.so|libamdl_bridge.so) continue ;;
            esac
            cp "$library" "$JNI/$abi/$name"
        done
    done
fi

find "$JNI" -maxdepth 2 -type f -name '*.so' -print | sort
