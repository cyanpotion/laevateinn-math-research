"""Check matching desktop releases and source archives without starting the game."""
import argparse
from pathlib import Path
import sys
import tarfile
from zipfile import BadZipFile, ZipFile

sys.path.insert(0, str(Path(__file__).absolute().parent))
import bwrap_sources
import game_sources
import codex_sources
import package
import temurin_sources

JAVA = f"Temurin-{temurin_sources.VERSION}-sources.zip"
VOICE = f"codex-{package.codex.VERSION}-voice-sources.zip"
BWRAP = f"codex-{package.codex.VERSION}-bwrap-sources.zip"
OPENAL = "licenses/lwjgl/openal/" + package.OPENAL_SOURCE


def digest(path):
    path = package.codex.checked_path(path, directory=False)
    if not path.stat().st_size:
        raise ValueError(f"Empty release file: {path.name}")
    return package.digest(path)


def verify(windows, linux, sources):
    """The platform inventory check runs separately. Never follow names supplied by an inventory."""
    if digest(windows / "app/laevateinn.jar") != digest(linux / "app/laevateinn.jar"):
        raise ValueError("Use the Windows and Linux releases of the same game build.")
    temurin_sources.verify(sources / JAVA)
    with ZipFile(sources / JAVA) as kit:
        for platform, release in (("windows", windows), ("linux", linux)):
            marker = package.codex.checked_path(release / "runtime/java/release", directory=False)
            if marker.read_bytes() != kit.read(f"{platform}-x64/runtime/java/release"):
                raise ValueError(f"Wrong {platform} Temurin source kit or runtime.")

    for platform, release in (("windows", windows), ("linux", linux)):
        runtime = release / "runtime/codex" / package.codex.VERSION
        target = package.codex.PACKAGES[platform + "-x64"].target
        if digest(runtime / codex_sources.VOICE / "manifest.json") != codex_sources.MANIFESTS[target]:
            raise ValueError(f"Wrong {platform} Codex voice runtime.")
        codex_sources.verify(sources / VOICE, runtime)
        if platform == "linux":
            bwrap_sources.verify(sources / BWRAP)
            bwrap_sources.check_runtime(runtime)
        if digest(release / OPENAL) != package.LWJGL["notices"]["lwjgl-openal"][OPENAL]["sha256"]:
            raise ValueError(f"Wrong {platform} OpenAL Soft source archive.")
    return {name: digest(sources / name) for name in (JAVA, VOICE, BWRAP)}


def release_sums(root, commit):
    """Print paths relative to the release root, even when invoked from elsewhere."""
    sums = {"SOURCE-MATERIALS.md": digest(root / "SOURCE-MATERIALS.md")}
    sums.update(verify(root / "windows", root / "linux", root))
    game = root / game_sources.NAME
    game_sources.verify(commit, root / "windows", root / "linux", game)
    sums[game_sources.NAME] = digest(game)
    for platform in ("linux", "windows"):
        name = platform + "/SHA256SUMS"
        sums[name] = digest(root / name)
    return sums


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--release-root", type=Path,
                        help="Directory containing windows/, linux/, SOURCE-MATERIALS.md and all four ZIPs")
    parser.add_argument("--commit", help="Full game Git commit for --release-root")
    parser.add_argument("--windows", type=Path)
    parser.add_argument("--linux", type=Path)
    parser.add_argument("--sources", type=Path)
    args = parser.parse_args()
    separate = (args.windows, args.linux, args.sources)
    if args.release_root:
        if not args.commit or any(separate):
            parser.error("--release-root requires --commit and cannot be used with split locations.")
    elif args.commit or not all(separate):
        parser.error("Use --release-root with --commit, or --windows, --linux and --sources for third-party kits.")
    try:
        sums = release_sums(args.release_root, args.commit) if args.release_root else verify(*separate)
        for name, checksum in sums.items():
            print(f"{checksum}  {name}")
    except (OSError, ValueError, BadZipFile, tarfile.TarError) as failure:
        sys.exit(f"Source kit check failed: {failure}")
