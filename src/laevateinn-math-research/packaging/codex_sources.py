"""Prepare or verify a separate, offline Codex 0.180.0 native voice source ZIP."""
import argparse
from dataclasses import dataclass
import hashlib
from http.client import HTTPException
import io
import json
import os
from pathlib import Path
import shutil
import sys
import tarfile
import tempfile
from urllib.parse import urlsplit
from urllib.request import build_opener, HTTPRedirectHandler
from zipfile import BadZipFile, ZipFile, ZipInfo

HERE = Path(__file__).absolute().parent
sys.path.insert(0, str(HERE.parent / "tools"))
import install_codex as codex

COMMIT = "cc8ab2ea5654c15673ca3095fee461c88429a0c3"
VOICE = Path("codex-resources/voice")
SOURCE_HASH = "5613f37012effc3e28cdad52a7c88b9098aaaf7aae43f3cb7199f55ffbb15908"
BUNDLE_HASH = "60dfdc42ad867c1fc6e95c5ba0c655e7f54bd97749ec0df01f47aff2191b6887"
MANIFESTS = {
    "x86_64-pc-windows-msvc": "f54620f03443124ac003ba1d34e82b9db545d5f786cc41ec6f20bb303b11387e",
    "x86_64-unknown-linux-musl": "02f34fa5bd11aaa1f229fa2696758b62071a88fc2561755bc6c05f3f1fb803ea",
}
# sources.json pins the complete URL, version, archive name and SHA-256 before parsing.
SIZES = {
    "libffi": 1_581_626, "pcre2": 2_887_260, "zlib": 1_502_830, "opus": 10_472_813,
    "glib": 5_794_356, "proxy-libintl": 13_056, "gstreamer": 1_955_504,
    "gst-plugins-base": 2_553_864, "gst-plugins-good": 5_999_116,
}
RECIPES = {
    "README.md": (18949, "0e16912e895096602771e20068af67858b2568e932486a1af70b200097275179"),
    "prepare_sources.py": (4737, "16a35c3de24d572127646259639988c8bc2d12ee39030e5c6e11ea5650b99ade"),
    "build_native.py": (22397, "0e14ed6a6ce4a229020625ae349382b9bfe78f1af84e3396a76f9bf8769171f8"),
    "windows_build_inputs.py": (3636, "2b3042bd86860e3f39813b1a176058777ca9cf3708ceec0dc65e4bd32dc91729"),
    "opus-toolchain.cmake": (966, "d854fc870097d6cbb4674e6ab4eff1f2b7e102890ffd52371573a0e2641dd6b7"),
}
NOTICES = {
    "Apache-2.0.txt": "d17f227e4df5da1600391338865ce0f3055211760a36688f816941d58232d8dc",
    "NOTICE": "9d71575ecfd9a843fc1677b0efb08053c6ba9fd686a0de1a6f5382fd3c220915",
    "Ratatui-LICENSE.txt": "50eb43e8d742c9c61a9391e42b2184fce54dbd1893a1bb1c85b8c9ee217ab1f5",
}
SOURCE_PATH = "third_party/voice/sources.json"
RAW = f"https://raw.githubusercontent.com/openai/codex/{COMMIT}/third_party/voice/"


@dataclass(frozen=True)
class Input:
    path: str
    url: str
    size: int
    sha256: str


def sha(data):
    return hashlib.sha256(data).hexdigest()


def read_local(path, limit):
    with codex.checked_path(path, directory=False).open("rb") as stream:
        return stream.read(limit + 1)


def runtime_sources(runtime):
    """Trust the pinned release manifest, never a candidate's own checksum list alone."""
    runtime = codex.checked_path(runtime)
    raw = read_local(runtime / VOICE / "manifest.json", 65536)
    if sha(raw) not in MANIFESTS.values():
        raise ValueError("Unrecognized Codex voice manifest.")
    manifest = json.loads(raw)
    if (manifest["buildCommit"] != COMMIT or manifest["appVersion"] != "0.180.0"
            or MANIFESTS.get(manifest["appTarget"]) != sha(raw)):
        raise ValueError("Wrong Codex voice release.")
    for name, expected in manifest["sha256"].items():
        with codex.checked_path(runtime / name, directory=False).open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
                raise ValueError(f"Codex runtime SHA-256 mismatch: {name}")
    return read_local(runtime / VOICE / "sources.json", 65536)


def inputs(raw):
    if sha(raw) != SOURCE_HASH:
        raise ValueError("Codex sources.json SHA-256 mismatch.")
    data = json.loads(raw)
    libraries = [row for row in data["sources"] if row["role"] == "native-library"]
    if {row["name"] for row in libraries} != SIZES.keys():
        raise ValueError("Unexpected native library set.")
    result = []
    for row in libraries:
        url = urlsplit(row["url"])
        if url.scheme != "https" or url.netloc not in {
                "github.com", "downloads.xiph.org", "download.gnome.org", "gstreamer.freedesktop.org"}:
            raise ValueError("Unexpected native library URL.")
        result.append(Input("archives/" + row["archive"], row["url"], SIZES[row["name"]], row["sha256"]))
    for name, (size, digest) in RECIPES.items():
        result.append(Input("third_party/voice/" + name, RAW + name, size, digest))
    return result


class Redirects(HTTPRedirectHandler):
    """Only the release hosts used by the pinned GitHub and Xiph URLs."""
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        source, target = urlsplit(req.full_url), urlsplit(newurl)
        github = source.netloc == "github.com" and (
            (target.netloc == "release-assets.githubusercontent.com"
             and target.path.startswith("/github-production-release-asset/"))
            or (target.netloc == "github.com"
                and target.path == "/frida-forks/proxy-libintl/archive/refs/tags/0.5.tar.gz")
            or (target.netloc == "codeload.github.com"
                and target.path in {"/frida/proxy-libintl/tar.gz/refs/tags/0.5",
                                    "/frida-forks/proxy-libintl/tar.gz/refs/tags/0.5"}))
        xiph = (source.netloc == "downloads.xiph.org" and target.netloc == "ftp.osuosl.org"
                and target.path == "/pub/xiph/releases/opus/opus-1.6.1.tar.gz")
        if target.scheme != "https" or not (github or xiph):
            raise ValueError("Unexpected source download redirect.")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def fetch(item):
    try:
        with build_opener(Redirects()).open(item.url, timeout=90) as response:
            return response.read(item.size + 1)
    except (OSError, HTTPException) as failure:
        raise ValueError(f"Download failed for {item.path} ({type(failure).__name__}).") from None


def obtain(item, cache, download):
    if cache is not None:
        # An unpacked previous source ZIP or an existing directory of upstream archives.
        names = [item.path, Path(item.path).name, Path(urlsplit(item.url).path).name]
        for name in dict.fromkeys(names):
            try:
                return read_local(cache / name, item.size)
            except FileNotFoundError:
                pass
    if not download:
        raise ValueError(f"Missing offline source: {item.path}")
    return fetch(item)


def check(item, data):
    if len(data) != item.size or sha(data) != item.sha256:
        raise ValueError(f"Source size or SHA-256 mismatch: {item.path}")
    if item.path.startswith("archives/glib-"):
        # Only inspect already authenticated bytes. Never extract or run archive members.
        with tarfile.open(fileobj=io.BytesIO(data), mode="r:xz") as archive:
            needed = {"glib-2.88.3/subprojects/gvdb/gvdb/gvdb-" + name + ".c" for name in ("builder", "reader")}
            if needed.difference(m.name for m in archive if m.isfile() and m.size > 0):
                raise ValueError("GLib source does not contain GVDB.")


def metadata(raw, entries):
    data = json.loads(raw)
    gvdb = data["bundled_sources"][0]
    notes = f"""# Codex 0.180.0 native voice sources for Windows and Linux x64

The original library archives are in archives/ under the filenames expected by
third_party/voice/prepare_sources.py. Compression is unchanged. Each archive
retains its own copyright and license files. The source URLs, versions and
hashes are in {SOURCE_PATH}. GLib includes GVDB {gvdb['revision']}
under {gvdb['path']}. No separate GVDB download is needed.

OpenAI build recipes are from https://github.com/openai/codex/tree/{COMMIT}/third_party/voice
See Apache-2.0.txt and NOTICE for those files. The library sources have their own terms.

Scope and omissions
- Meson and Ninja are build tools. Their pinned URLs and hashes are listed in
  sources.json, but their archives and platform SDKs are not supplied here.
- This ZIP does not contain Codex binaries, the Rust hosts, a complete build
  environment, the Windows CRT, Linux bwrap or its relinking materials.
- Archive integrity does not establish reproducibility, redistribution rights
  for all files or availability alongside the binary release.
"""
    files = {"README.md": notes.encode("utf-8"), SOURCE_PATH: raw}
    for name, expected in NOTICES.items():
        content = read_local(HERE / "licenses/codex" / name, 65536)
        if sha(content) != expected:
            raise ValueError(f"Codex notice mismatch: {name}")
        files[name] = content
    hashes = {name: sha(content) for name, content in files.items()}
    hashes.update({entry.path: entry.sha256 for entry in entries})
    files["SHA256SUMS"] = "".join(f"{hashes[name]}  {name}\n" for name in sorted(hashes)).encode("ascii")
    return files


def verify(bundle, runtime=None):
    bundle = codex.checked_path(bundle, directory=False)
    if bundle.stat().st_size > sum(SIZES.values()) + 1024 * 1024:
        raise ValueError("Oversized source ZIP.")
    # Authenticate even ZIP headers, unused bytes and the inventory itself before parsing.
    with bundle.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != BUNDLE_HASH:
            raise ValueError("Codex voice source ZIP SHA-256 mismatch.")
        stream.seek(0)
        with ZipFile(stream) as archive:
            check_members(archive, runtime)


def check_members(archive, runtime):
    raw = archive.read(SOURCE_PATH)
    entries = inputs(raw)
    if runtime is not None and raw != runtime_sources(runtime):
        raise ValueError("ZIP does not match this Codex runtime.")
    files = metadata(raw, entries)
    expected = [item.path for item in entries] + list(files)
    if archive.namelist() != expected:
        raise ValueError("Unexpected source ZIP inventory.")
    for item in entries:
        check(item, archive.read(item.path))
    for name, content in files.items():
        if archive.read(name) != content:
            raise ValueError(f"Source ZIP metadata mismatch: {name}")


def write(archive, name, data):
    info = ZipInfo(name)
    info.create_system = 3
    info.external_attr = 0o100644 << 16
    archive.writestr(info, data)


def build(runtime, bundle, cache=None, download=False):
    runtime = codex.checked_path(runtime)
    parent = codex.checked_path(bundle.parent)
    bundle = parent / bundle.name
    if (bundle.suffix != ".zip" or runtime in bundle.parents or os.path.lexists(bundle)
            or ":" in bundle.name):
        raise ValueError("Choose a new .zip outside the runtime.")
    if cache is not None:
        cache = codex.checked_path(cache)
    raw = runtime_sources(runtime)
    entries = inputs(raw)
    files = metadata(raw, entries)
    if shutil.disk_usage(parent).free < sum(item.size for item in entries) + 1024 * 1024:
        raise ValueError("Not enough free space for the source ZIP.")
    with tempfile.TemporaryDirectory(dir=parent, prefix=".codex-voice-") as work:
        staged = Path(work) / "sources.zip"
        with ZipFile(staged, "x") as archive:
            for item in entries:
                content = obtain(item, cache, download)
                check(item, content)
                write(archive, item.path, content)
            for name, content in files.items():
                write(archive, name, content)
        verify(staged)
        codex.publish(staged, bundle)


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    commands = parser.add_subparsers(dest="command", required=True)
    make = commands.add_parser("build", allow_abbrev=False)
    make.add_argument("--runtime", type=Path, required=True)
    make.add_argument("--cache", type=Path, help="Read-only source archive and recipe directory")
    make.add_argument("--download", action="store_true", help="Fetch missing public inputs from upstream")
    make.add_argument("--output", type=Path, required=True)
    inspect = commands.add_parser("verify", allow_abbrev=False)
    inspect.add_argument("--runtime", type=Path, help="Also verify the pinned bundled voice runtime")
    inspect.add_argument("bundle", type=Path)
    args = parser.parse_args()
    if args.command == "build":
        build(args.runtime, args.output, args.cache, args.download)
        path = args.output
    else:
        verify(args.bundle, args.runtime)
        path = args.bundle
    print(BUNDLE_HASH, path.name)
    print("Verified native voice archive inputs and build recipes only. See README.md for omissions.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, BadZipFile, tarfile.TarError) as error:
        sys.exit(f"Codex voice source check failed: {error}")
