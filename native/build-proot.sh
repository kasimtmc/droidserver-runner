#!/usr/bin/env bash
# PRoot'u (Termux sürümü + DroidServer ağ eklentisi) ve talloc'u Android NDK ile kaynaktan derler.
# Kullanım: build-proot.sh <çıktı jniLibs klasörü>
# Çıktı: <klasör>/arm64-v8a/libproot.so, libproot-loader.so, libproot-loader32.so
# Kaynaklar sabit sürüm ve sha256 ile indirilir; önbellek: native/.cache (git dışı).
set -euo pipefail

PROOT_COMMIT=313522956f1b189a231ae26e06b345c323eb8f44
PROOT_SHA256=06910966d9435c7ca8b4e12d17f7064adedb8128f693249a3e5cf83d7f28f130
TALLOC_VERSION=2.4.3
TALLOC_SHA256=dc46c40b9f46bb34dd97fe41f548b0e8b247b77a918576733c528e83abd854dd
NDK_VERSION=29.0.14206865
API=24

OUT="$(realpath -m "${1:?çıktı klasörü gerekli}")"
HERE="$(cd "$(dirname "$0")" && pwd)"
CACHE="$HERE/.cache"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
NDK="${ANDROID_NDK_HOME:-$SDK/ndk/$NDK_VERSION}"
[ -d "$NDK/toolchains" ] || NDK="$SDK/ndk/$NDK_VERSION"
TC="$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)"
[ -x "$TC/clang" ] || { echo "NDK $NDK_VERSION bulunamadı: $NDK" >&2; exit 1; }

fetch() { # url sha256 hedef
	if [ ! -f "$3" ] || ! echo "$2  $3" | sha256sum -c --status; then
		curl -fsSL -o "$3.part" "$1"
		echo "$2  $3.part" | sha256sum -c --status || { echo "sha256 uyuşmuyor: $1" >&2; rm -f "$3.part"; exit 1; }
		mv "$3.part" "$3"
	fi
}

mkdir -p "$CACHE"
fetch "https://github.com/termux/proot/archive/$PROOT_COMMIT.tar.gz" "$PROOT_SHA256" "$CACHE/proot.tar.gz"
fetch "https://download.samba.org/pub/talloc/talloc-$TALLOC_VERSION.tar.gz" "$TALLOC_SHA256" "$CACHE/talloc.tar.gz"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
tar xzf "$CACHE/proot.tar.gz" -C "$WORK"
tar xzf "$CACHE/talloc.tar.gz" -C "$WORK"
SRC="$WORK/proot-$PROOT_COMMIT"
(cd "$SRC" && patch -s -p1 < "$HERE/ds-net.patch")

build_abi() { # abi clang-triple
	local abi="$1" cc="$TC/$2$API-clang" lib="$WORK/talloc-$1"
	mkdir -p "$lib/include/stub"
	cp "$HERE/talloc-replace.h" "$lib/include/stub/replace.h"
	"$cc" -O2 -fPIC -I"$lib/include/stub" -I"$WORK/talloc-$TALLOC_VERSION" \
		-DTALLOC_BUILD_VERSION_MAJOR="${TALLOC_VERSION%%.*}" \
		-DTALLOC_BUILD_VERSION_MINOR="$(echo "$TALLOC_VERSION" | cut -d. -f2)" \
		-DTALLOC_BUILD_VERSION_RELEASE="${TALLOC_VERSION##*.}" \
		-c "$WORK/talloc-$TALLOC_VERSION/talloc.c" -o "$lib/talloc.o"
	mkdir -p "$lib/lib"
	"$TC/llvm-ar" rcs "$lib/lib/libtalloc.a" "$lib/talloc.o"
	cp "$WORK/talloc-$TALLOC_VERSION/talloc.h" "$lib/include/"

	(cd "$SRC/src" && make -s clean >/dev/null 2>&1 || true
	 env CC="$cc" STRIP="$TC/llvm-strip" OBJCOPY="$TC/llvm-objcopy" OBJDUMP="$TC/llvm-objdump" \
		CFLAGS="-w -I$lib/include" LDFLAGS="-L$lib/lib $lib/talloc.o" PROOT_UNBUNDLE_LOADER=. \
		make -s -j"$(nproc)" proot >/dev/null 2>&1 || make -j1 proot)

	mkdir -p "$OUT/$abi"
	"$TC/llvm-strip" -o "$OUT/$abi/libproot.so" "$SRC/src/proot"
	"$TC/llvm-strip" -o "$OUT/$abi/libproot-loader.so" "$SRC/src/loader/loader"
	if [ -f "$SRC/src/loader/loader-m32" ]; then
		"$TC/llvm-strip" -o "$OUT/$abi/libproot-loader32.so" "$SRC/src/loader/loader-m32"
	fi
}

build_abi arm64-v8a aarch64-linux-android
echo "proot: $(ls "$OUT"/*/ | tr '\n' ' ')"
