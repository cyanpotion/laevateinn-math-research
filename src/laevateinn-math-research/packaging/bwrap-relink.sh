#!/usr/bin/env bash
# Run from an unpacked, verified source ZIP. Keep every output outside the originals.
set -euo pipefail
if [[ $# -lt 1 || $# -gt 2 || $1 != /* || $1 =~ [[:space:]] ]]; then
    echo "Usage: bash relink.sh /new/build/directory [modified-bubblewrap-directory]" >&2
    exit 2
fi
[[ $(uname -sm) == 'Linux x86_64' ]] || { echo 'Requires Linux x86_64' >&2; exit 1; }
root=$(cd -- "$(dirname -- "$0")" && pwd -P)
src="$root/original/codex-rs"
bubblewrap=$(cd -- "${2:-$src/vendor/bubblewrap}" && pwd -P)
(cd -- "$root" && sha256sum --check --strict SHA256SUMS)
mkdir -m 700 -- "$1"
cd -- "$1"
work=$(pwd -P)
target=x86_64-unknown-linux-musl
export TEMP="$work/tmp" TMP="$work/tmp" TMPDIR="$work/tmp"
export CARGO_HOME="$work/cargo" CARGO_TARGET_DIR="$work/target" CARGO_NET_OFFLINE=true
export RUSTUP_AUTO_INSTALL=0 RUSTUP_NO_UPDATE_CHECK=1
mkdir tmp cargo crates workspace
[[ $(rustc --version) == 'rustc 1.99.1 '* && $(cargo --version) == 'cargo 1.99.1 '* ]] ||
    { echo 'Select the locally installed Rust and Cargo 1.99.1 toolchain.' >&2; exit 1; }
cp -R -- "$src/bwrap" workspace/
cp -- "$root/workspace.toml" workspace/Cargo.toml
for crate in cc-1.2.55 find-msvc-tools-0.1.9 libc-0.2.186 pkg-config-0.3.32 shlex-1.3.0; do
    tar -xzf "$root/archives/$crate.crate" --no-same-owner -C crates
done
(cd workspace && cargo generate-lockfile --offline)

# Compile the static libcap dependency without installing it or probing the host libcap.
tar -xJf "$root/archives/libcap-2.75.tar.xz" --no-same-owner
cc=$(command -v x86_64-linux-musl-gcc || command -v musl-gcc)
make -C libcap-2.75/libcap libcap.a CC="$cc -march=x86-64 -mtune=generic" BUILD_CC=gcc AR=ar RANLIB=ranlib
mkdir -p prefix/lib/pkgconfig prefix/include/{linux,sys}
cp libcap-2.75/libcap/libcap.a prefix/lib/
cp libcap-2.75/libcap/include/uapi/linux/capability.h prefix/include/linux/
cp libcap-2.75/libcap/include/sys/capability.h prefix/include/sys/
cat > prefix/lib/pkgconfig/libcap.pc <<EOF
Name: libcap
Description: Local static Linux capabilities
Version: 2.75
Libs: -L$work/prefix/lib -lcap
Cflags: -I$work/prefix/include
EOF

export PKG_CONFIG_ALLOW_CROSS=1 PKG_CONFIG_PATH_x86_64_unknown_linux_musl="$work/prefix/lib/pkgconfig"
export PKG_CONFIG_LIBDIR_x86_64_unknown_linux_musl="$work/prefix/lib/pkgconfig"
export CC_x86_64_unknown_linux_musl="$cc" CARGO_TARGET_X86_64_UNKNOWN_LINUX_MUSL_LINKER="$cc"
# Search native kernel UAPI headers after musl and the local libcap headers.
export CFLAGS_x86_64_unknown_linux_musl="-pthread -idirafter/usr/include/x86_64-linux-gnu -idirafter/usr/include"
unset CODEX_SKIP_BWRAP_BUILD
export CODEX_BWRAP_SOURCE_DIR="$bubblewrap"
(cd workspace && cargo build --offline --locked --target "$target" --release --bin bwrap)
cp -- "target/$target/release/bwrap" ./bwrap
strip --strip-debug --strip-unneeded ./bwrap
sha256sum ./bwrap
