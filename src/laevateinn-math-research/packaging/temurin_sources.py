"""Prepare and check a shared Temurin source companion for Laevateinn's two x64 packages."""
import argparse
from contextlib import contextmanager
import hashlib
from io import BytesIO
import json
import os
from pathlib import Path
import sys
import tarfile
import tempfile
from urllib.request import build_opener
from zipfile import BadZipFile, ZipFile, ZipInfo

GAME = Path(__file__).absolute().parents[1]
sys.path.insert(0, str(GAME / "tools"))
import install_codex as local

ROOT = Path("Z:/cyan_potion") if os.name == "nt" and Path("Z:/").is_dir() else GAME / "target"
CACHE = ROOT / "runtimes/temurin-sources"
VERSION = "25.0.5.1+2"
SOURCE = "1513e3f76ff3526c24d7d8610b38872fd653ab1f"
BUILD = "8d9fd6fa96e5066571a13823b07c2934e5958d8b"
BASE = "https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2/"
SOURCES = "OpenJDK25U-jdk-sources_25.0.5.1_2.tar.gz"
SCRIPTS = f"temurin-build-{BUILD}.tar.gz"
WINDOWS = "OpenJDK25U-jdk_x64_windows_hotspot_25.0.5.1_2.zip"
LINUX = "OpenJDK25U-jre_x64_linux_hotspot_25.0.5.1_2.tar.gz"

# Published asset digests. The build repository is a separately pinned GitHub commit archive.
ASSETS = {
    SOURCES: (120729473, "3fb4af3a690f6c0f47462f3f813a8f09dc4a237f0c6ab462a764f15bc15313a7"),
    SOURCES + ".json": (32346, "466f86dcef7de176baafb7b9edd49a3f98bb200274dfb228f635b36b80f6ae1c"),
    SOURCES + ".sha256.txt": (107, "455597cc53328701d3d9cffed26eab512f4a02d9039f563d33dbf70d1adc3cb3"),
    WINDOWS + ".json": (31651, "4a1bd86c911e882f962e83ab90a16129d5667be574b0d0ad2a602f90b9f249b4"),
    WINDOWS + ".sha256.txt": (116, "8797351a643ed26dcf478fc2690c9cb61af64ace2c7b62cb101adae5bdc89c9d"),
    LINUX + ".json": (32342, "1420cae9841f54a1ce6e9c777ff9f5fffc5af4316273b89221302cc9ee171eec"),
    LINUX + ".sha256.txt": (117, "df7c68683cd03f6e1cb5f2de90d4c32e96a87f84303441dc8efa40a5f41c2bff"),
    SCRIPTS: (625949, "0c9489a96b3c58c463327af7b33c147f2855da79a032ccad7aca2b9f377e5eea"),
}
# The release markers are copied verbatim. Reject private additions as well as build mismatches.
RUNTIMES = {
    "windows": (1651, "a993648ddcc822491fc88f2253e6ebc29f37b3047fa0bfd7ee480afed8793c94"),
    "linux": (1615, "8d3dc3121ff813a7f3fcd53aa41b824313e7cb876b8615fea36f2fd83f6ef8ff"),
}


def url(name):
    if name == SCRIPTS:
        return f"https://codeload.github.com/adoptium/temurin-build/tar.gz/{BUILD}"
    return BASE + name


def check_metadata(name, data):
    """Cross-check the three release records and upstream checksum sidecars after authentication."""
    if name == SCRIPTS:
        with tarfile.open(fileobj=BytesIO(data), mode="r:gz") as archive:
            if archive.pax_headers.get("comment") != BUILD:
                raise ValueError("Unexpected temurin-build commit.")
        return
    for asset, system, kind, digest in (
        (SOURCES, "linux", "sources", ASSETS[SOURCES][1]),
        (WINDOWS, "windows", "jdk", "849d380ab0a64d9098e7d3a2de28beb73841c3b255c8284f019ccd8748c5eb5b"),
        (LINUX, "linux", "jre", "2edef9e4f81ec5ee426d023336d4cfbd7b4644e99884e7a73a6a867b70b17acf"),
    ):
        if name == asset + ".sha256.txt":
            if data.decode("ascii").split() != [digest, asset]:
                raise ValueError(f"Unexpected official SHA-256 record: {name}")
        if name == asset + ".json":
            record = json.loads(data)
            expected = {
                "vendor": "Eclipse Adoptium", "arch": "x64", "os": system, "binary_type": kind,
                "sha256": digest, "scmRef": f"jdk-{VERSION}_adopt",
                "openjdk_source": f"https://github.com/adoptium/jdk25u/commit/{SOURCE}",
                "buildRef": f"https://github.com/adoptium/temurin-build/commit/{BUILD}",
            }
            if any(record.get(key) != value for key, value in expected.items()):
                raise ValueError(f"Unexpected Temurin metadata: {name}")


def checked_copy(name, pin, reader, writer=None):
    """Authenticate exactly the bytes staged, with no extraction and bounded memory for the JDK."""
    remaining, expected = pin
    digest = hashlib.sha256()
    metadata = bytearray()
    while chunk := reader.read(min(1 << 20, remaining + 1)):
        remaining -= len(chunk)
        if remaining < 0:
            raise ValueError(f"Unexpected length: {name}")
        digest.update(chunk)
        if name in ASSETS and name != SOURCES:
            metadata.extend(chunk)
        if writer is not None:
            writer.write(chunk)
    if remaining or digest.hexdigest() != expected:
        raise ValueError(f"SHA-256 or size mismatch: {name}")
    if metadata:
        check_metadata(name, metadata)


@contextmanager
def new_file(path):
    """Keep partial downloads and incomplete ZIPs invisible at the requested path."""
    parent = local.checked_path(path.parent)
    if os.path.lexists(path):
        raise FileExistsError(f"Refusing to overwrite {path.name}")
    with tempfile.TemporaryDirectory(dir=parent, prefix=".temurin-") as folder:
        staged = local.checked_path(Path(folder)) / "pending"
        yield staged
        local.checked_path(parent)
        local.publish(local.checked_path(staged, directory=False), path)


def fetch(cache):
    """The only network operation. A corrupt cache is never silently replaced."""
    for directory in (*reversed(cache.absolute().parents), cache.absolute()):
        if not os.path.lexists(directory):
            directory.mkdir(mode=0o700)
        local.checked_path(directory)
    with local.installation_lock(cache):
        for name, pin in ASSETS.items():
            path = cache / name
            if os.path.lexists(path):
                with local.checked_path(path, directory=False).open("rb") as reader:
                    checked_copy(name, pin, reader)
                continue
            with new_file(path) as staged:
                with build_opener(local.ReleaseRedirect()).open(url(name), timeout=90) as source, \
                        staged.open("xb") as target:
                    checked_copy(name, pin, source, target)


def files():
    return {**ASSETS, **{f"{os_name}-x64/runtime/java/release": pin for os_name, pin in RUNTIMES.items()}}


def records():
    info = (
        f"Eclipse Temurin {VERSION}, Windows x64 JDK and Linux x64 GNU libc JRE\n"
        f"OpenJDK source: https://github.com/adoptium/jdk25u/commit/{SOURCE}\n"
        f"Build scripts: https://github.com/adoptium/temurin-build/commit/{BUILD}\n"
        "The source tarball is shared. Its SHA-256 is published by Adoptium.\n"
        "The temurin-build tarball is pinned locally to GitHub's archive of the build commit.\n"
        "The two binary packages are identified by their upstream metadata and SHA-256 only.\n"
        "The runtime release files are copied from the matching Laevateinn packages.\n\n"
        + "\n".join(url(name) for name in sorted(ASSETS)) + "\n"
    ).encode("ascii")
    hashes = {name: digest for name, (_, digest) in files().items()}
    hashes["ORIGINS.txt"] = hashlib.sha256(info).hexdigest()
    sums = "".join(f"{digest}  {name}\n" for name, digest in sorted(hashes.items()))
    return {"ORIGINS.txt": info, "SHA256SUMS": sums.encode("ascii")}


def verify(path):
    """Check the standalone companion against the reviewed pins, without the cache or network."""
    expected = files()
    extra = records()
    path = local.checked_path(path, directory=False)
    # Stored ASCII names, no descriptors, comments, ZIP64 or extra fields. Reject prepended
    # or trailing bytes and bound the input before asking zipfile to load its directory.
    sizes = {name: pin[0] for name, pin in expected.items()}
    sizes.update({name: len(data) for name, data in extra.items()})
    if path.stat().st_size != 22 + sum(30 + 46 + 2 * len(name) + size for name, size in sizes.items()):
        raise ValueError("Unexpected source companion size.")
    with ZipFile(path) as archive:
        if archive.namelist() != [*sorted(expected), *extra] or archive.comment:
            raise ValueError("Unexpected source companion inventory.")
        for entry in archive.infolist():
            name = entry.filename
            size = sizes[name]
            if entry.file_size != size or entry.compress_size != size or entry.compress_type \
                    or entry.external_attr != 0o100644 << 16 or entry.extra or entry.comment:
                raise ValueError(f"Unexpected ZIP entry: {name}")
            with archive.open(entry) as reader:
                if name in expected:
                    checked_copy(name, expected[name], reader)
                elif reader.read() != extra[name]:
                    raise ValueError(f"Unexpected source companion record: {name}")


def bundle(cache, release_root, output):
    """Pick one complete staging layout. Include no other files from either input directory."""
    local.checked_path(release_root)
    layouts = [suffix for suffix in ("", "-x64")
               if all(os.path.lexists(release_root / (system + suffix)) for system in RUNTIMES)]
    if len(layouts) != 1:
        raise ValueError("Expected one Windows/Linux package pair in the release root.")
    paths = {name: cache / name for name in ASSETS}
    for system in RUNTIMES:
        paths[f"{system}-x64/runtime/java/release"] = release_root / (system + layouts[0]) / "runtime/java/release"

    with new_file(output) as staged:
        with ZipFile(staged, "x") as archive:
            for name, pin in sorted(files().items()):
                with local.checked_path(paths[name], directory=False).open("rb") as source, \
                        archive.open(entry(name), "w") as target:
                    checked_copy(name, pin, source, target)
            for name, data in records().items():
                archive.writestr(entry(name), data)
        verify(staged)


def entry(name):
    # ZipInfo defaults to 1980-01-01 and ZIP_STORED. Fix the platform and permissions too.
    item = ZipInfo(name)
    item.create_system = 3
    item.external_attr = 0o100644 << 16
    return item


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    prepare = commands.add_parser("fetch", help="Download only missing pinned inputs from Adoptium")
    prepare.add_argument("--cache", type=Path, default=CACHE)
    create = commands.add_parser("bundle", help="Build an offline ZIP from both packaged runtimes")
    create.add_argument("--cache", type=Path, default=CACHE)
    create.add_argument("--release-root", type=Path, required=True)
    create.add_argument("--output", type=Path, required=True)
    check = commands.add_parser("verify", help="Check an existing ZIP offline")
    check.add_argument("archive", type=Path)
    args = parser.parse_args()
    if args.command == "fetch":
        fetch(args.cache)
        print(f"Verified {len(ASSETS)} Temurin inputs in {args.cache}")
        return
    if args.command == "bundle":
        bundle(args.cache, args.release_root, args.output)
        path = args.output
    else:
        path = args.archive
        verify(path)
    with local.checked_path(path, directory=False).open("rb") as reader:
        print(hashlib.file_digest(reader, "sha256").hexdigest(), path.name)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, BadZipFile, tarfile.TarError) as exc:
        sys.exit(f"Temurin source preparation failed: {exc}")
