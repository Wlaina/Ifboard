#!/bin/bash
# 编译离线翻译引擎 libifbmt.so（arm64，Android 9 起），放进 app/src/main/jniLibs/（已被 .gitignore 忽略）。
# 源码取自官方仓库的固定提交：browsermt/bergamot-translator（MPL-2.0）和 PCRE2（BSD）。
# 需要 NDK 28、CMake 3.31（SDK Manager 里装）和 git；WORK 可指定编译目录。
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a/libifbmt.so"
[ -f "$OUT" ] && [ -z "$FORCE" ] && exit 0
SDK="${ANDROID_HOME:?请设置 ANDROID_HOME}"
NDK="${ANDROID_NDK_HOME:-$SDK/ndk/28.2.13676358}"
CM="${CMAKE_BIN:-$SDK/cmake/3.31.6/bin}"
WORK="${WORK:-$ROOT/build/offline-translate}"
JOBS="${JOBS:-4}"
BERGAMOT_COMMIT=9271618ebbdc5d21ac4dc4df9e72beb7ce644774
PCRE2_VERSION=10.39
PCRE2_SHA=0781bd2536ef5279b1943471fdcdbd9961a2845e1d2c9ad849b9bd98ba1a9bd4
mkdir -p "$WORK"; cd "$WORK"
if [ ! -d bergamot ]; then
  git clone https://github.com/browsermt/bergamot-translator.git bergamot
  git -C bergamot checkout "$BERGAMOT_COMMIT"
  git -C bergamot submodule update --init --recursive
fi
[ -f pcre2.tar.gz ] || curl -fL --retry 3 -o pcre2.tar.gz \
  "https://github.com/PCRE2Project/pcre2/releases/download/pcre2-$PCRE2_VERSION/pcre2-$PCRE2_VERSION.tar.gz"
echo "$PCRE2_SHA  pcre2.tar.gz" | sha256sum -c -
[ -d "pcre2-$PCRE2_VERSION" ] || tar xzf pcre2.tar.gz
COMMON=(-G Ninja -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a
  -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release -DCMAKE_POLICY_VERSION_MINIMUM=3.5)
export PATH="$CM:$PATH"
cmake -S "pcre2-$PCRE2_VERSION" -B pcre2-build "${COMMON[@]}" -DCMAKE_INSTALL_PREFIX="$PWD/pcre2-out" \
  -DBUILD_SHARED_LIBS=OFF -DPCRE2_BUILD_TESTS=OFF -DPCRE2_BUILD_PCRE2GREP=OFF -DPCRE2_SUPPORT_JIT=OFF
cmake --build pcre2-build -j "$JOBS" --target install
cmake -S "$HERE" -B build "${COMMON[@]}" -DBERGAMOT_DIR="$PWD/bergamot" -DCMAKE_HAVE_LIBC_PTHREAD=1 -DBUILD_ARCH=armv8-a \
  -DPCRE2_LIBRARIES="$PWD/pcre2-out/lib/libpcre2-8.a" -DPCRE2_INCLUDE_DIRS="$PWD/pcre2-out/include"
cmake --build build -j "$JOBS" --target ifbmt
mkdir -p "$(dirname "$OUT")"; cp build/libifbmt.so "$OUT"
