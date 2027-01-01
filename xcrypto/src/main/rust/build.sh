#!/bin/sh
# build.sh OUT BUILD [NDK MIN_SDK]: builds libnexus_signing from source, for Gradle.
#
#   OUT      receives <abi>/libnexus_signing.so for every ABI, or without an NDK the library of
#            this computer for the JVM tests
#   BUILD    Cargo's build directory
#
# The compiler version is the one in rust-toolchain.toml, and Cargo.lock pins every crate with its
# checksum. It comes from rustup (https://rustup.rs), or from NEXUS_RUST_TOOLCHAIN, the directory of
# an installed toolchain, where rustup itself cannot be reached (the sandboxed release build).
set -eu
out=$1; build=$2; ndk=${3:-}; min_sdk=${4:-}
cd "$(dirname "$0")"
source=$(pwd -P)
channel=$(sed -n 's/^channel = "\(.*\)"$/\1/p' rust-toolchain.toml)
targets="aarch64-linux-android:arm64-v8a armv7-linux-androideabi:armeabi-v7a i686-linux-android:x86 x86_64-linux-android:x86_64"
[ -n "$ndk" ] || targets=""

toolchain=${NEXUS_RUST_TOOLCHAIN:-}
if [ -z "$toolchain" ]; then
    rustup=$(command -v rustup || true)
    for candidate in "${CARGO_HOME:-$HOME/.cargo}/bin/rustup" /opt/homebrew/bin/rustup /usr/local/bin/rustup; do
        [ -n "$rustup" ] || { [ ! -x "$candidate" ] || rustup=$candidate; }
    done
    [ -n "$rustup" ] || { echo "Building the signing library needs Rust. Install rustup from https://rustup.rs." >&2; exit 1; }
    "$rustup" run "$channel" rustc --version >/dev/null 2>&1 || "$rustup" toolchain install "$channel" --profile minimal >&2
    installed=$("$rustup" target list --installed --toolchain "$channel")
    for entry in $targets; do
        printf '%s\n' "$installed" | grep -qx "${entry%%:*}" || "$rustup" target add "${entry%%:*}" --toolchain "$channel" >&2
    done
    toolchain=$("$rustup" run "$channel" rustc --print sysroot)
fi
export RUSTC="$toolchain/bin/rustc"
case "$("$RUSTC" --version)" in
    "rustc $channel "*) ;;
    *) echo "The signing library needs Rust $channel, not $("$RUSTC" --version)." >&2; exit 1 ;;
esac

# No path of this computer ends up in the library.
flags="--remap-path-prefix=$source=nexus-signing --remap-path-prefix=${CARGO_HOME:-$HOME/.cargo}=cargo --remap-path-prefix=$build=build"
export CARGO_TARGET_DIR="$build"
mkdir -p "$out"

if [ -z "$ndk" ]; then
    RUSTFLAGS="$flags" "$toolchain/bin/cargo" build --locked --release --lib --features jni
    for library in "$build/release/libnexus_signing.dylib" "$build/release/libnexus_signing.so"; do
        [ ! -f "$library" ] || cp "$library" "$out/"
    done
    exit 0
fi

bin=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)
for entry in $targets; do
    target=${entry%%:*}; abi=${entry##*:}
    clang="$bin/$(echo "$target" | sed 's/^armv7-/armv7a-/')$min_sdk-clang"
    name=$(echo "$target" | tr - _); upper=$(echo "$name" | tr a-z A-Z)
    env "CC_$name=$clang" "AR_$name=$bin/llvm-ar" "CARGO_TARGET_${upper}_LINKER=$clang" \
        "CFLAGS_$name=-ffile-prefix-map=${CARGO_HOME:-$HOME/.cargo}=cargo -ffile-prefix-map=$build=build" \
        "CARGO_TARGET_${upper}_RUSTFLAGS=$flags -C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384 -C link-arg=-Wl,--build-id=none" \
        "$toolchain/bin/cargo" build --locked --release --lib --features jni --target "$target"
    mkdir -p "$out/$abi"
    cp "$build/$target/release/libnexus_signing.so" "$out/$abi/"
done
