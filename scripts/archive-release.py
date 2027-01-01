"""Archive verified release trees, preserving executable bits even on a Windows host."""
from pathlib import Path
import re
import shutil
import sys
import tarfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "src/laevateinn-math-research/packaging"))
from verify_source_kits import JAVA, VOICE, BWRAP, digest, game_sources


def members(root, platform):
    base = root / platform
    for line in (base / "SHA256SUMS").read_text("ascii").splitlines():
        expected, name = line.split("  ", 1)
        if not re.fullmatch(r"[\w.+/-]+", name, re.ASCII) or ".." in name.split("/") or name.startswith("/"):
            raise ValueError("Invalid inventory path")
        path = base / name
        if digest(path) != expected:
            raise ValueError("Changed release input: " + name)
        yield path, platform + "/" + name
    yield base / "SHA256SUMS", platform + "/SHA256SUMS"


def archive(root, output):
    output.mkdir(parents=True, exist_ok=False)
    for name in (JAVA, VOICE, BWRAP, game_sources.NAME, "SOURCE-MATERIALS.md", "SHA256SUMS"):
        shutil.copyfile(root / name, output / name)
    with zipfile.ZipFile(output / "Laevateinn-windows-x64.zip", "x", zipfile.ZIP_DEFLATED, compresslevel=6) as win:
        for path, name in members(root, "windows"):
            win.write(path, name)
    with tarfile.open(output / "Laevateinn-linux-x64.tar.gz", "x:gz", compresslevel=6) as linux:
        for path, name in members(root, "linux"):
            item = linux.gettarinfo(str(path), name)
            if not item.isfile():
                raise ValueError("Plain files only")
            executable = (name in ("linux/Laevateinn.sh", "linux/runtime/git/bin/git",
                             "linux/runtime/texlive/bin/x86_64-linux/pdflatex") or name.startswith("linux/runtime/java/bin/")
                          or name.endswith(("/jspawnhelper", "/jexec", "/codex", "/codex-exec-server",
                                            "/codex-code-mode-host", "/codex-voice-host", "/rg", "/bwrap")))
            item.mode = 0o755 if executable else 0o644
            item.uname = item.gname = ""
            item.uid = item.gid = 0
            with path.open("rb") as stream:
                linux.addfile(item, stream)
    checksums = "".join(f"{digest(path)}  {path.name}\n" for path in sorted(output.iterdir(), key=lambda x: x.name))
    (output / "ARCHIVES.sha256").write_text(checksums, "ascii", newline="\n")


if __name__ == "__main__":
    archive(Path(sys.argv[1]), Path(sys.argv[2]))
