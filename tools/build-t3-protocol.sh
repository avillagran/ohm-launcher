#!/usr/bin/env bash
# Build the pinned lib-t3-rust static archive (libt3_protocol.a) for Android
# ABIs and place it in app/src/main/cpp/prebuilt/<abi>/. Idempotent: the git
# revision is pinned in app/src/main/cpp/t3-protocol.REV and reused until that
# file is deleted on purpose.
set -euo pipefail

REPO_URL="https://github.com/avillagran/lib-t3-rust"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
CACHE_DIR="${OHM_T3_CACHE:-$HOME/.cache/ohm-t3-protocol}"
SRC_DIR="$CACHE_DIR/lib-t3-rust"
REV_FILE="$PROJECT_ROOT/app/src/main/cpp/t3-protocol.REV"
PREBUILT_DIR="$PROJECT_ROOT/app/src/main/cpp/prebuilt"
HEADER_DEST="$PROJECT_ROOT/app/src/main/cpp/include"
ANDROID_HOME="${ANDROID_HOME:-$HOME/.android-sdk}"
NDK_VERSION="28.2.13676358"
NDK_DIR="$ANDROID_HOME/ndk/$NDK_VERSION"
API_LEVEL=24

if [ ! -d "$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin" ]; then
    echo "error: NDK $NDK_VERSION no encontrado en $NDK_DIR" >&2
    exit 1
fi
LLVM_BIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"

# --- Source checkout (cache clone, pinned rev) ------------------------------
if [ ! -d "$SRC_DIR/.git" ]; then
    mkdir -p "$CACHE_DIR"
    git clone "$REPO_URL" "$SRC_DIR"
fi
git -C "$SRC_DIR" fetch --tags origin

if [ -f "$REV_FILE" ]; then
    REV="$(tr -d '[:space:]' < "$REV_FILE")"
    echo "Usando rev pineado: $REV"
else
    # First run: pin the revision we actually validated against.
    if [ -n "${OHM_T3_PIN:-}" ]; then
        REV="$OHM_T3_PIN"
    elif [ -d /tmp/lib-t3-rust/.git ]; then
        REV="$(git -C /tmp/lib-t3-rust rev-parse HEAD)"
    else
        REV="$(git -C "$SRC_DIR" rev-parse origin/HEAD)"
    fi
    printf '%s\n' "$REV" > "$REV_FILE"
    echo "Rev pineado grabado en t3-protocol.REV: $REV"
fi
git -C "$SRC_DIR" checkout --quiet "$REV"

# Ship the C header next to the shim so the JNI code builds against the same
# contract as the pinned archive.
mkdir -p "$HEADER_DEST"
cp "$SRC_DIR/include/t3_protocol.h" "$HEADER_DEST/t3_protocol.h"

# --- Rust targets ------------------------------------------------------------
# Mandatory ABIs (phone + local tests/emulator).
rustup target add aarch64-linux-android x86_64-linux-android
# Best-effort: 32-bit ABIs. If the toolchain cannot provide them they are
# skipped; CMake then omits libt3jni for those ABIs and the Kotlin fallback
# transport keeps working there.
OPTIONAL_TARGETS=""
for t in armv7-linux-androideabi i686-linux-android; do
    if rustup target list --installed | grep -qx "$t" || rustup target add "$t"; then
        OPTIONAL_TARGETS="$OPTIONAL_TARGETS $t"
    else
        echo "aviso: target Rust $t no disponible; se omite su ABI" >&2
    fi
done

# rustc (linker/archiver) and the cc crate look up tools as `<triple>-clang`
# / `<triple>-ar` in PATH; the NDK only ships API-suffixed names. Expose both
# the PATH lookup names and the cc-rs env vars, which use the dashed,
# lowercase target triple (CC_aarch64-linux-android, not the upper form).
TOOLCHAIN_BIN="$CACHE_DIR/toolchain-bin"
mkdir -p "$TOOLCHAIN_BIN"

link_tool() {
    local name="$1" dest="$2"
    if [ -e "$TOOLCHAIN_BIN/$name" ] || [ -L "$TOOLCHAIN_BIN/$name" ]; then
        rm -f "$TOOLCHAIN_BIN/$name"
    fi
    ln -s "$dest" "$TOOLCHAIN_BIN/$name"
}

build_target() {
    local triple="$1" abi="$2" clang_triple="$3"
    echo "==> Compilando $triple (ABI $abi)"
    local cc_bin cxx_bin ar_bin
    cc_bin="$LLVM_BIN/${clang_triple}${API_LEVEL}-clang"
    cxx_bin="$LLVM_BIN/${clang_triple}${API_LEVEL}-clang++"
    ar_bin="$LLVM_BIN/llvm-ar"
    if [ ! -x "$cc_bin" ]; then
        echo "error: no existe $cc_bin" >&2
        exit 1
    fi
    link_tool "${triple}-clang" "$cc_bin"
    link_tool "${triple}-clang++" "$cxx_bin"
    link_tool "${triple}-ar" "$ar_bin"
    # Cargo reads the cc crate env vars per target; __ANDROID_API__ keeps any
    # bundled C dependency aligned with minSdk 24.
    env \
        PATH="$TOOLCHAIN_BIN:$PATH" \
        "CC_${triple}=$cc_bin" \
        "CXX_${triple}=$cxx_bin" \
        "AR_${triple}=$ar_bin" \
        "CFLAGS_${triple}=-D__ANDROID_API__=$API_LEVEL" \
        "CXXFLAGS_${triple}=-D__ANDROID_API__=$API_LEVEL" \
        CARGO_BUILD_JOBS="${CARGO_BUILD_JOBS:-1}" \
        cargo build --release --locked --target "$triple" --manifest-path "$SRC_DIR/Cargo.toml"
    mkdir -p "$PREBUILT_DIR/$abi"
    cp "$SRC_DIR/target/$triple/release/libt3_protocol.a" "$PREBUILT_DIR/$abi/libt3_protocol.a"
    ls -l "$PREBUILT_DIR/$abi/libt3_protocol.a"
}

build_target aarch64-linux-android arm64-v8a aarch64-linux-android
build_target x86_64-linux-android x86_64 x86_64-linux-android
for t in $OPTIONAL_TARGETS; do
    case "$t" in
        # NDK LLVM names the 32-bit ARM compiler armv7a-…; Rust names the
        # target armv7-….
        armv7-linux-androideabi) build_target "$t" armeabi-v7a armv7a-linux-androideabi ;;
        i686-linux-android) build_target "$t" x86 i686-linux-android ;;
    esac
done

echo "Listo. Rev: $REV"
