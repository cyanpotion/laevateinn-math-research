"""Verify the exact set of downloadable assets of an unpublished desktop release."""
import hashlib
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys
import tarfile
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PACKAGING = ROOT / "src/laevateinn-math-research/packaging"
sys.path.insert(0, str(PACKAGING))
import verify_source_kits as kits

WINDOWS = "Laevateinn-windows-x64.zip"
LINUX = "Laevateinn-linux-x64.tar.gz"
ASSETS = {WINDOWS, LINUX, "SOURCE-MATERIALS.md", "SHA256SUMS",
          kits.JAVA, kits.VOICE, kits.BWRAP, kits.game_sources.NAME}


def verify_files(folder):
    expected = ASSETS.copy()
    if {path.name for path in folder.iterdir()} != expected | {"ARCHIVES.sha256"}:
        raise ValueError("Unexpected set of downloads")
    for line in (folder / "ARCHIVES.sha256").read_text("ascii").splitlines():
        digest, name = line.split("  ", 1)
        if name not in expected or kits.digest(folder / name) != digest:
            raise ValueError("Invalid or duplicate download: " + name)
        expected.remove(name)
    if expected:
        raise ValueError("Missing checksums")


def extract(archive, root, platform):
    # Only plain files inside the expected platform directory, no links or device nodes.
    with (zipfile.ZipFile(archive) if platform == "windows" else tarfile.open(archive, "r|gz")) as source:
        for item in (source.infolist() if platform == "windows" else source):
            name = item.filename if platform == "windows" else item.name
            if (not re.fullmatch(platform + r"/[\w.+/-]+", name, re.ASCII)
                    or any(part in ("", ".", "..") for part in name.split("/"))):
                raise ValueError("Unexpected archive path")
            target = root / PurePosixPath(name)
            target.parent.mkdir(parents=True, exist_ok=True)
            if platform == "linux":
                if not item.isfile():
                    raise ValueError("Invalid file type")
                if (name in ("linux/Laevateinn.sh", "linux/runtime/git/bin/git",
                             "linux/runtime/texlive/bin/x86_64-linux/pdflatex") or name.startswith("linux/runtime/java/bin/")
                        or name.endswith(("/jspawnhelper", "/codex", "/rg"))) and not item.mode & 0o111:
                    raise ValueError("Missing execute permission on " + name)
            with (source.open(item) if platform == "windows" else source.extractfile(item)) as stream:
                with target.open("xb") as writer:
                    while block := stream.read(1024 * 1024):
                        writer.write(block)


def verify(folder, commit):
    verify_files(folder)
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        for platform, name in (("linux", LINUX), ("windows", WINDOWS)):
            extract(folder / name, root, platform)
            subprocess.run(["node", PACKAGING / "verify-inventory.mjs", platform, root / platform], check=True)
            for guide in ("README.txt", "README.en.txt", "EULA.md", "EULA.en.md"):
                text = (root / platform / guide).read_text("utf8")
                if "AGPL-3.0-only" not in text or "Laevateinn" not in text and "Lævateinn" not in text and "莱雯婷" not in text:
                    raise ValueError(f"Invalid {platform} guide {guide}")
            version = subprocess.check_output(["git", "show", f"{commit}:pom.xml"], cwd=ROOT)
            from xml.etree import ElementTree
            game_version = ElementTree.fromstring(version).findtext("{*}version")
            for doc, prefix in (("README.txt", "版本"), ("README.en.txt", "Version")):
                if f"{prefix} {game_version}  ·  {platform} x64" not in (root / platform / doc).read_text("utf8").splitlines():
                    raise ValueError(f"Wrong game version in {platform}/{doc}")
            java = root / platform / "runtime/java"
            for tool in ("java", "javac", "jar"):
                kits.digest(java / "bin" / (tool + (".exe" if platform == "windows" else "")))
            if hashlib.sha256((java / "release").read_bytes()).hexdigest() != kits.temurin_sources.RUNTIMES[platform][1]:
                raise ValueError("Unexpected JDK build")
        # The source companion is reproduced from Git, never by running code in the downloads.
        import shutil
        for name in ASSETS - {WINDOWS, LINUX}:
            shutil.copyfile(folder / name, root / name)
        expected = kits.release_sums(root, commit)
        if (root / "SHA256SUMS").read_text("ascii").splitlines() != [f"{v}  {k}" for k, v in expected.items()]:
            raise ValueError("Source or platform digest mismatch")
    print("All downloads match the game and engine commits.")


if __name__ == "__main__":
    verify(Path(sys.argv[1]).resolve(), sys.argv[2])
