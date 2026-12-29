"""Prepare and verify the separate Linux x64 Codex bwrap relinking source kit."""
import argparse
import hashlib
import io
import os
from pathlib import Path
import sys
import tempfile
import tomllib
from zipfile import ZipFile

HERE = Path(__file__).absolute().parent
sys.path.insert(0, str(HERE))
from codex_sources import Input, check, codex, fetch, read_local, sha, write

BUNDLE_HASH = "0b5a464db6d385a23caaa228b42a555f4e49158a84324581cd8685d492f3c135"
COMMIT = "cc8ab2ea5654c15673ca3095fee461c88429a0c3"
BUBBLEWRAP = "1b80120ef26a28e065e67f89bfef873f13bdd317"
RAW = f"https://raw.githubusercontent.com/openai/codex/{COMMIT}/"
# The voice manifest pins the commit but does not cover bwrap. Verify each separately.
RUNTIME = {
    "codex-package.json": (246, "2be8dada0cb7fca98c0ff5db2c1d017c2c8623772a0b0b4d4a5f09ab2ed42a41"),
    "codex-resources/voice/manifest.json": (4768, "02f34fa5bd11aaa1f229fa2696758b62071a88fc2561755bc6c05f3f1fb803ea"),
    "codex-resources/bwrap": (492984, "91a245ea678a7ae642f383a22576c3c476d0d6d3e2321a553f3ed8d4d487ed74"),
    "bin/codex": (317412152, "046cfe6da4cb02263537141873d63f8a7b457062aabc4a47d99a08c37ccec51b"),
}
CODEX = {
    ".github/scripts/install-musl-build-tools.sh": (10213, "8a6b340c5d4c632bf9a9b41dbe6e1d53463b8370f7bbbd116ce23c72a01b97b4"),
    ".github/workflows/rust-release.yml": (77585, "c0f4503419f08c5c697b2d2295ba0616d3cf7b8ba4846272700fc39023d23eb4"),
    "scripts/codex_package/layout.py": (5697, "162ce9d801af3ec441dcfa8e65eb2b4f3675a4d6660a18e40a19810fc1ff124b"),
    "codex-rs/Cargo.toml": (23700, "6bcb973b2585803921e71dfc6440a547709d2c247bcd737e2d852af3399c8bbb"),
    "codex-rs/Cargo.lock": (430288, "169a68a2814a9c7a7c19991fc332e6d9aecb7bcaf1ebfe19eb201b1506940c62"),
    "codex-rs/rust-toolchain.toml": (78, "913d7e9d7adcd7abfeb0c4554c39a5a57c3cf84a694bc6a6aeae038a1f6ae33b"),
    "codex-rs/bwrap/Cargo.toml": (305, "5b524ac2c30f4029cae77721c026d3487a6628473b042d26f354ab6075ec4a7c"),
    "codex-rs/bwrap/src/main.rs": (1383, "1fdfa3549d633f7d260c9bccc896f59a7f32275b9130b72ee796622b639081aa"),
    "codex-rs/bwrap/build.rs": (3851, "3ca3f0c90e075d38215e74ff19049df1ff6fdd80a04711ee05f3acd39dfd7b70"),
    "codex-rs/vendor/bubblewrap/COPYING": (25383, "b7993225104d90ddd8024fd838faf300bea5e83d91203eab98e29512acebd69c"),
    "codex-rs/vendor/bubblewrap/bubblewrap.c": (117032, "9bc38fb46080b6854e0c414ccb5fbd369d9d7c0230fdfa877283d31aef0c5720"),
    "codex-rs/vendor/bubblewrap/utils.c": (21879, "c99f12bf7f74bb299e102852fb30ff76a6dfee0a2f6bfed5c840beb3249d4ddb"),
    "codex-rs/vendor/bubblewrap/bind-mount.c": (15808, "19a6ae020803e342667dd562efab027967b1c1f2965525ec7ee09521554f8f71"),
    "codex-rs/vendor/bubblewrap/network.c": (5429, "1cfe04fcc38d33d5197feb96fc503d3fd51d234fb9392699a00bf4780ed6e9f0"),
    "codex-rs/vendor/bubblewrap/utils.h": (6435, "67f31ade42f56671e770fa3064494c63dcd331f9cd272e01488d55524a99df04"),
    "codex-rs/vendor/bubblewrap/bind-mount.h": (1822, "1f82ced233f5538215920182f5ad02d15acf2ed8b2b53e6a711aa43633268ce1"),
    "codex-rs/vendor/bubblewrap/network.h": (819, "10a8c88c647de85f4c60574355f9d530c06d568afbeb096611f4c8e85b9a5598"),
}
NOTICES = {
    "Apache-2.0.txt": (10926, "d17f227e4df5da1600391338865ce0f3055211760a36688f816941d58232d8dc"),
    "Ratatui-LICENSE.txt": (1132, "50eb43e8d742c9c61a9391e42b2184fce54dbd1893a1bb1c85b8c9ee217ab1f5"),
    "NOTICE": (242, "9d71575ecfd9a843fc1677b0efb08053c6ba9fd686a0de1a6f5382fd3c220915"),
    "libcap-License.txt": (20318, "68467e731f4744bd6e0bb69e8df9c3a994e09cd6b203d0c41327ac6d079c581d"),
    "libcap-NOTICE.txt": (1343, "ff19ebc88320b54677644dfaa6d19f7991dee0232f6bd1ca996b0a0ac6091c4d"),
}
# The authenticated original Cargo.lock supplies the archive digests.
CRATES = {
    "cc": ("1.2.55", 93756),
    "find-msvc-tools": ("0.1.9", 31493),
    "libc": ("0.2.186", 821883),
    "pkg-config": ("0.3.32", 21370),
    "shlex": ("1.3.0", 18713),
}
LIBCAP = Input("archives/libcap-2.75.tar.xz",
               "https://github.com/openai/codex/releases/download/libcap-v2.75/libcap-2.75.tar.xz",
               197868, "de4e7e064c9ba451d5234dd46e897d7c71c96a9ebf9a0c445bc04f4742d83632")


def check_runtime(runtime):
    runtime = codex.checked_path(runtime)
    for name, (size, expected) in RUNTIME.items():
        file = codex.checked_path(runtime / name, directory=False)
        with file.open("rb") as stream:
            if file.stat().st_size != size or hashlib.file_digest(stream, "sha256").hexdigest() != expected:
                raise ValueError(f"Wrong Linux Codex build or changed file: {name}")
    return runtime


def rust_inputs(lock):
    packages = tomllib.loads(lock.decode())["package"]
    for name, (version, size) in CRATES.items():
        matches = [p for p in packages if p["name"] == name and p["version"] == version]
        if len(matches) != 1 or matches[0].get("source") != "registry+https://github.com/rust-lang/crates.io-index":
            raise ValueError(f"Expected one crates.io lock record for {name} {version}.")
        archive = f"{name}-{version}.crate"
        yield Input("archives/" + archive, f"https://static.crates.io/crates/{name}/{archive}",
                    size, matches[0]["checksum"])


def obtain(item, cache, download):
    if cache is not None:
        try:
            return read_local(cache / item.path, item.size)
        except FileNotFoundError:
            pass
    if not download:
        raise ValueError(f"Missing offline input: {item.path}")
    return fetch(item)


def workspace():
    # Retain bwrap's manifest and release settings, omit unrelated workspace members and features.
    manifest = """[workspace]
members = ["bwrap"]
resolver = "2"

[workspace.package]
version = "0.180.0"
edition = "2024"
license = "Apache-2.0"

[workspace.dependencies]
libc = "0.2.182"

[workspace.lints.rust]

[profile.release]
lto = "thin"
debug = "line-tables-only"
split-debuginfo = "off"
strip = false
codegen-units = 4

[patch.crates-io]
"""
    for name, (version, _) in CRATES.items():
        manifest += f'{name} = {{ path = "../crates/{name}-{version}" }}\n'
    return manifest.encode()


def contents(cache, download):
    files = {}
    index = ["path\tbytes\tsha256\turl\n"]

    def include(item):
        data = obtain(item, cache, download)
        check(item, data)
        files[item.path] = data
        index.append(f"{item.path}\t{item.size}\t{item.sha256}\t{item.url}\n")

    for name, pin in CODEX.items():
        include(Input("original/" + name, RAW + name, *pin))
    include(LIBCAP)
    for item in rust_inputs(files["original/codex-rs/Cargo.lock"]):
        include(item)
    for name, (size, expected) in NOTICES.items():
        data = read_local(HERE / "licenses/codex" / name, size)
        if len(data) != size or sha(data) != expected:
            raise ValueError(f"Changed Codex notice: {name}")
        files["licenses/" + name] = data
    files["SOURCES.tsv"] = "".join(index).encode()
    files["RUNTIME.sha256"] = "".join(f"{pin[1]}  {name}\n" for name, pin in RUNTIME.items()).encode()
    files["workspace.toml"] = workspace()
    files["relink.sh"] = read_local(HERE / "bwrap-relink.sh", 16384).replace(b"\r\n", b"\n")
    files["README.md"] = f"""# Linux x64 bwrap for OpenAI Codex 0.180.0

Check the complete ZIP against the published SHA-256 before unpacking into a
new directory. RUNTIME.sha256 lists four original package fingerprints. From
the Codex runtime directory, use sha256sum -c /path/to/RUNTIME.sha256.

SOURCES.tsv records original inputs and their hashes. See the vendored COPYING,
the licenses directory and the terms within each archive. The four C sources,
three headers and COPYING match bubblewrap 0.11.2 at {BUBBLEWRAP}.
The Codex commit is {COMMIT}. The original
workflow, installer and layout are references only. Do not run those scripts.

Use a clean Linux x86_64 build host with Rust and Cargo 1.99.1, installed
x86_64-unknown-linux-musl standard library, musl-gcc, GNU make, GCC, binutils,
Linux UAPI headers, pkg-config, Bash, Perl, tar, xz and coreutils. No root or
network needed. Run bash relink.sh /absolute/new/build-directory
using a path without whitespace. To relink against modified bubblewrap,
copy original/codex-rs/vendor/bubblewrap elsewhere, edit the copy, then run
bash relink.sh /absolute/second/build-directory /path/to/modified/bubblewrap.
Only build trusted code. Each run needs a fresh output directory. The result
is a standalone bwrap in that directory. Neither run changes an installation.

workspace.toml and relink.sh are local build aids. They isolate the original
Rust wrapper, Cargo build script and C code, build libcap.a from source and
resolve five vendored crates offline. This is not the full upstream workspace
or toolchain. It omits original object files, CI images, Zig wrappers and
release-only link optimizations. No claim of byte-identical reproduction.
""".encode()
    files["SHA256SUMS"] = "".join(f"{sha(files[name])}  {name}\n" for name in sorted(files)).encode()
    return files


def archive(files):
    data = io.BytesIO()
    with ZipFile(data, "w") as bundle:
        for name, content in sorted(files.items()):
            write(bundle, name, content)
    return data.getvalue()


def verify(bundle):
    # Authenticate the whole deterministic ZIP, including paths, headers and trailing bytes.
    if sha(read_local(bundle, 4 * 1024 * 1024)) != BUNDLE_HASH:
        raise ValueError("Linux bwrap source ZIP SHA-256 mismatch.")


def build(runtime, output, cache=None, download=False):
    runtime = check_runtime(runtime)
    parent = codex.checked_path(output.parent)
    output = parent / output.name
    if cache is not None:
        cache = codex.checked_path(cache)
    if (output.suffix != ".zip" or ":" in output.name or os.path.lexists(output)
            or runtime in output.parents or cache in output.parents):
        raise ValueError("Choose a new .zip outside the runtime and source cache.")
    with tempfile.TemporaryDirectory(dir=parent, prefix=".bwrap-") as work:
        staged = Path(work) / "sources.zip"
        staged.write_bytes(archive(contents(cache, download)))
        verify(staged)
        codex.publish(staged, output)


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    commands = parser.add_subparsers(dest="command", required=True)
    make = commands.add_parser("build", allow_abbrev=False)
    make.add_argument("--runtime", type=Path, required=True)
    make.add_argument("--cache", type=Path, help="Directory with the original/ and archives/ input trees")
    make.add_argument("--download", action="store_true", help="Fetch only missing pinned public inputs")
    make.add_argument("--output", type=Path, required=True)
    inspect = commands.add_parser("verify", allow_abbrev=False)
    inspect.add_argument("bundle", type=Path)
    inspect.add_argument("--runtime", type=Path)
    args = parser.parse_args()
    if args.command == "build":
        build(args.runtime, args.output, args.cache, args.download)
        path = args.output
    else:
        verify(args.bundle)
        if args.runtime is not None:
            check_runtime(args.runtime)
        path = args.bundle
    print(BUNDLE_HASH, path.name)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as error:
        sys.exit(f"Linux bwrap source check failed: {error}")
