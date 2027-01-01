"""Build Steam depots and reconcile channel receipts against one release inventory."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import tarfile
import zipfile

HERE = Path(__file__).resolve().parent
FILES = {"windows": "Laevateinn-windows-x64.zip", "linux": "Laevateinn-linux-x64.tar.gz"}
EXTRA = ("launcher.c", "launcher.rc", "build.sh")


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inventory(downloads):
    sums = {}
    for line in (downloads / "ARCHIVES.sha256").read_text("ascii").splitlines():
        checksum, name = line.split("  ", 1)
        if not re.fullmatch(r"[a-zA-Z0-9_.+-]+", name) or name in sums or not re.fullmatch("[a-f0-9]{64}", checksum):
            raise ValueError("Bad release inventory")
        sums[name] = checksum
    for name in FILES.values():
        if sha(downloads / name) != sums[name]:
            raise ValueError("Changed release archive " + name)
    return {platform: sums[name] for platform, name in FILES.items()}


def add(z, path, source, executable=False):
    if (not re.fullmatch(r"[\w.+/-]+", path, re.ASCII) or path != str(PurePosixPath(path))
            or ".." in path.split("/") or path.startswith("/") or path in z.NameToInfo
            or PurePosixPath(path).name.lower() == "steam_appid.txt"):
        raise ValueError("Invalid depot member " + path)
    target = zipfile.ZipInfo(path)
    target.create_system = 3
    target.external_attr = (0o100755 if executable else 0o100644) << 16
    target.compress_type = zipfile.ZIP_DEFLATED
    with source, z.open(target, "w") as output:
        shutil.copyfileobj(source, output, 1024 * 1024)


def stage(downloads, directory, launcher, tag, commit):
    identity(tag, commit)
    hashes = inventory(downloads)
    directory.mkdir(parents=True, exist_ok=False)
    receipts = {}
    for platform, name in FILES.items():
        dest = directory / (platform + ".zip")
        with zipfile.ZipFile(dest, "x") as z:
            if platform == "windows":
                with zipfile.ZipFile(downloads / name) as release:
                    for item in release.infolist():
                        add(z, item.filename.removeprefix("windows/"), release.open(item))
                add(z, "Laevateinn.exe", launcher.open("rb"), True)
                for extra in EXTRA:
                    add(z, "steam-source/" + extra, (HERE / "steam" / extra).open("rb"), extra.endswith(".sh"))
                required = {"Laevateinn.exe", "app/launch.ps1", "resources/www/icon/laevateinn.ico"}
            else:
                with tarfile.open(downloads / name, mode="r|gz") as release:
                    for item in release:
                        if not item.isfile():
                            raise ValueError("Non-file in Linux archive")
                        add(z, item.name.removeprefix("linux/"), release.extractfile(item), item.mode & 0o111)
                required = {"Laevateinn.sh", "runtime/java/bin/java", "runtime/git/bin/git"}
                for path in required:
                    if not (z.getinfo(path).external_attr >> 16) & 0o111:
                        raise ValueError("Missing execute permission on " + path)
            if not required.union({"SHA256SUMS", "LICENSE", "app/laevateinn.jar"}).issubset(z.NameToInfo):
                raise ValueError("Incomplete " + platform + " depot")
        if dest.stat().st_size >= 2**31:
            raise ValueError("Use SteamPipe CLI for large depots")
        receipts[platform] = sha(dest)
        print(dest, receipts[platform], flush=True)
    manifest = {
        "tag": tag, "commit": commit, "archives": hashes, "steam_zips": receipts,
        "launcher": sha(launcher), "itch_downloads": {},
        "steam": {"app_id": None, "build_id": None, "client_verified": False, "public": False}
    }
    (directory / "stage.json").write_text(json.dumps(manifest, indent=2) + "\n", "ascii")


def identity(tag, commit):
    if not re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", tag) or not re.fullmatch("[0-9a-f]{40}", commit):
        raise ValueError("Expected vX.Y.Z and a full commit SHA")


def reconcile(receipt, tag, commit, archives, app_id):
    """Validate operator evidence. A signed-in client is still needed to inspect Steam."""
    identity(tag, commit)
    if not app_id or not re.fullmatch("[1-9][0-9]*", app_id):
        raise ValueError("Set STEAM_RELEASE_APP_ID to the production ID after allocation. QA IDs are ineligible.")
    if receipt.get("tag") != tag or receipt.get("commit") != commit:
        raise ValueError("Channel receipt refers to a different version")
    for key in ("archives", "itch_downloads"):
        if receipt.get(key) != archives:
            raise ValueError(f"{key} must match both GitHub game archives")
    zips = receipt.get("steam_zips")
    if not isinstance(zips, dict) or set(zips) != set(FILES):
        raise ValueError("Both Steam depot hashes are required")
    for checksum in [*zips.values(), receipt.get("launcher")]:
        if not isinstance(checksum, str) or not re.fullmatch("[0-9a-f]{64}", checksum):
            raise ValueError("Invalid Steam checksum")
    steam = receipt.get("steam")
    if not isinstance(steam, dict) or type(steam.get("app_id")) is not int or str(steam["app_id"]) != app_id:
        raise ValueError("Wrong production Steam app")
    if type(steam.get("build_id")) is not int or steam["build_id"] <= 0:
        raise ValueError("Missing Steam build ID")
    if type(steam.get("installed_files")) is not int or steam["installed_files"] <= 0:
        raise ValueError("Verify the installed Steam depot first")
    if steam.get("client_verified") is not True or steam.get("public") is not True:
        raise ValueError("Confirm client QA and public Steam availability")


def verify_client(library, app_id, build_id, downloads, launcher):
    """Compare an installed Steam build with the verified Windows release and wrapper."""
    if min(app_id, build_id) <= 0:
        raise ValueError("Invalid Steam app/build")
    apps = library / "steamapps"
    manifest = apps / f"appmanifest_{app_id}.acf"
    before = manifest.read_bytes()
    fields = dict(re.findall(r'^\s*"(appid|StateFlags|installdir|buildid)"\s+"([^"]*)"\s*$',
                             before.decode("utf-8-sig"), re.MULTILINE))
    if (fields.get("appid"), fields.get("StateFlags"), fields.get("buildid")) != (str(app_id), "4", str(build_id)):
        raise ValueError("Steam must finish installing the selected build and exit the game first")
    folder = fields.get("installdir", "")
    if not re.fullmatch(r"[\w .-]+", folder) or folder in (".", ".."):
        raise ValueError("Invalid Steam installation directory")
    base = (apps / "common" / folder).resolve(strict=True)

    def compare(name, digest):
        path = (base / name).resolve(strict=True)
        if not path.is_relative_to(base) or not path.is_file() or sha(path) != digest:
            raise ValueError("Steam installation mismatch: " + name)

    with zipfile.ZipFile(downloads / FILES["windows"]) as release:
        for item in release.infolist():
            path = item.filename.removeprefix("windows/")
            if not item.filename.startswith("windows/") or ".." in path.split("/"):
                raise ValueError("Unexpected archive path")
            with release.open(item) as original:
                compare(path, hashlib.file_digest(original, "sha256").hexdigest())
        count = len(release.infolist())
    compare("Laevateinn.exe", launcher)
    for name in EXTRA:
        compare("steam-source/" + name, sha(HERE / "steam" / name))
    if manifest.read_bytes() != before:
        raise ValueError("Steam changed the installation while verifying it")
    return count + 1 + len(EXTRA)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    prepare = commands.add_parser("stage", help="build two Steam ZIPs from verified GitHub archives")
    prepare.add_argument("directory", type=Path)
    prepare.add_argument("launcher", type=Path)
    record = commands.add_parser("record-itch", help="hash independent downloads in a separate folder")
    record.add_argument("receipt", type=Path)
    record.add_argument("itch", type=Path)
    client = commands.add_parser("verify-client", help="compare the Windows depot installed via Steam")
    client.add_argument("receipt", type=Path)
    client.add_argument("library", type=Path)
    client.add_argument("--app-id", type=int, required=True)
    client.add_argument("--build-id", type=int, required=True)
    verify = commands.add_parser("check", help="check the delivery receipt from a file or CHANNEL_RECEIPT")
    verify.add_argument("--receipt", type=Path)
    for cmd in (prepare, record, client, verify):
        cmd.add_argument("--downloads", type=Path, required=True)
        cmd.add_argument("--tag", required=True)
        cmd.add_argument("--commit", required=True)
    args = parser.parse_args()
    if args.action == "stage":
        stage(args.downloads, args.directory, args.launcher, args.tag, args.commit)
        return
    identity(args.tag, args.commit)
    archives = inventory(args.downloads)
    report = json.loads(args.receipt.read_text("utf8") if args.receipt else os.environ["CHANNEL_RECEIPT"])
    if args.action in ("verify-client", "record-itch"):
        if (report.get("tag"), report.get("commit"), report.get("archives")) != (args.tag, args.commit, archives):
            raise ValueError("Wrong stage receipt")
    if args.action == "verify-client":
        count = verify_client(args.library, args.app_id, args.build_id, args.downloads, report["launcher"])
        # File verification never marks a build as played or public.
        report["steam"] = dict(app_id=args.app_id, build_id=args.build_id, installed_files=count,
                               client_verified=False, public=False)
        args.receipt.write_text(json.dumps(report, indent=2) + "\n", "utf8")
        print(f"Steam build {args.build_id}: {count} files match, play and release remain unconfirmed")
        return
    if args.action == "record-itch":
        for name in FILES.values():
            if (args.itch / name).samefile(args.downloads / name):
                raise ValueError("Use independent itch.io downloads")
        actual = {platform: sha(args.itch / name) for platform, name in FILES.items()}
        if actual != archives:
            raise ValueError("itch.io downloads differ")
        report["itch_downloads"] = actual
        args.receipt.write_text(json.dumps(report, indent=2) + "\n", "utf8")
        return
    reconcile(report, args.tag, args.commit, archives, os.getenv("STEAM_RELEASE_APP_ID"))
    print(f"{args.tag} matched both downloads and the operator receipt for Steam build {report['steam']['build_id']}")


if __name__ == "__main__":
    main()
