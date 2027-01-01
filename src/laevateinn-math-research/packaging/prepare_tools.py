"""Stage pinned Git and pdfLaTeX distributions. Downloads are explicit, staging is offline."""
import argparse
import hashlib
import io
import os
from pathlib import Path
import re
import shutil
import subprocess
import tarfile
import tempfile
from urllib.request import urlopen
from zipfile import ZipFile

TINY = "https://github.com/rstudio/tinytex-releases/releases/download/v2027.01/"
GIT = "https://github.com/git-for-windows/git/releases/download/v2.56.1.windows.2/"
DEBIAN = "https://deb.debian.org/debian/pool/main/g/git/"
INPUTS = {
    "windows": [
        (GIT + "MinGit-2.56.1.2-64-bit.zip", "e9a9cad9be796c049d2bf709aadb728d85615011675b8e0c67548bda66f30d28"),
        (TINY + "TinyTeX-1-windows-v2027.01.exe", "8b6f18d62f9f88686631479b5b28a0b94ac13bdec94b8a0d3bf8bf4e72ec294f"),
    ],
    "linux": [
        (DEBIAN + "git_2.39.5-0+deb12u3_amd64.deb", "637a85ddd6247fab13bdd0592f2f39aff04ce4dbf0655d3ab553ac359a38ce6f"),
        (TINY + "TinyTeX-1-linux-x86_64-v2027.01.tar.xz", "67fefcbf38ecc90c1c0f50f56219bb9c9c6e83d334b40f71a8282f3879c1efa9"),
    ],
}
# Hash of sorted relative paths with file digests, independent of ZIP and tar metadata.
TREES = {"windows": "fe3ec4b60bbc875e5c087f9c19f9e4d3756df2f0e036982db009a646203645c2", "linux": "7449860e8fb7945b403b956a167ed1df2725364175f569528244b8e51ee01b28"}


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inputs(directory, platform, download=False):
    for url, expected in INPUTS[platform]:
        target = directory / url.rsplit("/", 1)[1]
        if download and not target.exists():
            directory.mkdir(exist_ok=True, parents=True)
            with tempfile.TemporaryDirectory(dir=directory) as temp:
                candidate = Path(temp) / target.name
                with urlopen(url, timeout=180) as source, candidate.open("xb") as output:
                    shutil.copyfileobj(source, output)
                if digest(candidate) != expected:
                    raise ValueError(f"Unexpected download: {target.name}")
                os.link(candidate, target)
        if not target.is_file() or target.is_symlink() or digest(target) != expected:
            raise ValueError(f"Supply the verified {target.name} in {directory}. See prepare_tools.py.")
        yield target


def deb_git(path, put):
    # Local paper operations use git's built-in commands with --template= and no remote helpers.
    with path.open("rb") as archive:
        if archive.read(8) != b"!<arch>\n":
            raise ValueError("Invalid Debian archive")
        while header := archive.read(60):
            size = int(header[48:58])
            payload = archive.read(size)
            archive.read(size % 2)
            if not header.startswith(b"data.tar."):
                continue
            with tarfile.open(fileobj=io.BytesIO(payload)) as data:
                for name, dest in [("usr/bin/git", "bin/git"), ("usr/share/doc/git/copyright", "COPYING")]:
                    member = data.getmember("./" + name)
                    if not member.isfile():
                        raise ValueError(name)
                    put("git/" + dest, data.extractfile(member).read())
            return
    raise ValueError("No Git payload")


def tex_path(name):
    # Keep the actual TeX Live layout, its formats, fonts, package records and licenses.
    # No machine-specific font caches, maintenance scripts, extra engines or package manager.
    if name in {"LICENSE.TL", "LICENSE.CTAN", "release-texlive.txt", "texmf.cnf",
                "tlpkg/texlive.tlpdb", "texmf-dist/ls-R", "texmf-var/ls-R",
                "texmf-var/web2c/pdftex/pdflatex.fmt", "texmf-var/fonts/map/pdftex/updmap/pdftex.map"}:
        return True
    if name.startswith(("texmf-dist/tex/", "texmf-dist/fonts/", "texmf-dist/web2c/")):
        return not name.endswith("/.tex")
    return bool(re.fullmatch(r"bin/windows/(?:pdf(?:la)?tex\.exe|pdftex\.dll|kpathsealibw64\.dll"
                             r"|(?:msvc|vcruntime|api-ms-|ucrtbase)[\w.-]*\.dll)", name))


def tinytex(archive, platform, put):
    if platform == "windows":
        # The Windows SFX is a 7z archive. Never execute an installer on the build host.
        program = shutil.which("7z") or shutil.which("7zz")
        if not program:
            raise ValueError("7-Zip is required to unpack Windows TinyTeX.")
        with tempfile.TemporaryDirectory() as scratch:
            subprocess.run([program, "x", "-bd", "-y", "-o" + scratch, str(archive)],
                           check=True, stdout=subprocess.DEVNULL)
            root = Path(scratch) / "TinyTeX"
            for file in root.rglob("*"):
                relative = file.relative_to(root).as_posix()
                if file.is_file() and tex_path(relative):
                    put("texlive/" + relative, file.read_bytes())
    else:
        with tarfile.open(archive, "r|xz") as source:
            for member in source:
                name = member.name.removeprefix(".TinyTeX/")
                if not member.isfile():
                    continue
                if name == "bin/x86_64-linux/pdftex":
                    # TeX Live chooses its format from argv[0]. Ship the same binary without a symlink.
                    put("texlive/bin/x86_64-linux/pdflatex", source.extractfile(member).read())
                elif tex_path(name):
                    put("texlive/" + name, source.extractfile(member).read())


def stage(directory, platform, runtime):
    git, tex = inputs(directory, platform)
    records = {}

    def put(name, data):
        if (not re.fullmatch(r"[\w.+/-]+", name, re.ASCII)
                or any(not part or part.startswith(".") or part.endswith(".") for part in name.split("/"))):
            raise ValueError(f"Unexpected tool path: {name}")
        path = runtime / name
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open("xb") as out:
            out.write(data)
        if platform == "linux" and name in ("git/bin/git", "texlive/bin/x86_64-linux/pdflatex"):
            path.chmod(0o755)
        records[name] = hashlib.sha256(data).hexdigest()

    if platform == "windows":
        with ZipFile(git) as source:
            for entry in source.infolist():
                if not entry.is_dir():
                    put("git/" + entry.filename, source.read(entry))
    else:
        deb_git(git, put)
    tinytex(tex, platform, put)
    tree = "".join(f"{name} {records[name]}\n" for name in sorted(records))
    actual = hashlib.sha256(tree.encode("ascii")).hexdigest()
    if actual != TREES[platform]:
        raise ValueError(f"Unexpected {platform} tool tree: {actual}")
    return len(records)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("platform", choices=INPUTS)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--download", action="store_true")
    parser.add_argument("--stage", type=Path, help="Verify extraction into a new runtime directory")
    args = parser.parse_args()
    for archive in inputs(args.directory, args.platform, args.download):
        print("Verified", archive)
    if args.stage:
        args.stage.mkdir(parents=True)
        print("Staged files", stage(args.directory, args.platform, args.stage))
