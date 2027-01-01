#!/bin/sh
# libtinyjni.so from a checkout of github.com/dkaraush/tinyasr at commit
# c2e03f26442ab2e4b9e14c3919a85eede2f86d84 plus scripts/tinyasr-patches, built with
#   cargo build --release --features c-api --target aarch64-linux-android
#   RUSTFLAGS="-C target-feature=+neon" cargo build --release --features c-api --target armv7-linux-androideabi
# Usage: scripts/build-tinyasr.sh <tinyasr checkout> <cargo target directory> <ndk directory>
set -e
cd "$(dirname "$0")/.."
BIN="$3/toolchains/llvm/prebuilt/darwin-x86_64/bin"
build() { # <abi> <clang prefix> <rust target>
    OUT="app/src/main/jniLibs/$1/libtinyjni.so"
    mkdir -p "$(dirname "$OUT")"
    "$BIN/$2-linux-android$4-clang" -O2 -Wall -Wextra -fPIC -shared -fvisibility=hidden \
        -fstack-protector-strong -I "$TASR/include" app/src/main/cpp/tinyasr_jni.c "$LIBS/$3/release/libtinyasr.a" -o "$OUT" \
        -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,-z,relro -Wl,-z,now -Wl,--no-undefined -ldl -lm
    "$BIN/llvm-strip" --strip-unneeded "$OUT"
}
TASR="$1" LIBS="$2"
build arm64-v8a aarch64 aarch64-linux-android 24
build armeabi-v7a armv7a armv7-linux-androideabi eabi24
