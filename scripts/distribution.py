"""Push Butler builds, stage Steam depots and verify downloads against a single release inventory."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import http.client
import http.cookiejar
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
from urllib import parse, request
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


ITCH_PROJECT = "xenoamess/laevateinn-math-research"
CHANNELS = {"windows": "windows-x64", "linux": "linux-x64"}
# These Butler upload IDs stay constant across updates to the two book channels.
NOTES_FULL = 22440658
NOTES_PREVIEW = 22440769
ITCH_LAUNCHERS = {"windows": "Laevateinn.cmd", "linux": "Laevateinn.sh"}


def itch_manifest(platform):
    # Only expose the game, even when the Windows shortcut helper is installed.
    return f'[[actions]]\nname = "play"\npath = "{ITCH_LAUNCHERS[platform]}"\n'.encode("ascii")


def itch_zip(downloads, platform, dest):
    """Give Butler game files at the root. Keep Linux modes even on a Windows build host."""
    with zipfile.ZipFile(dest, "x") as z:
        copy_platform(downloads / FILES[platform], platform, z)
        add(z, ".itch.toml", io.BytesIO(itch_manifest(platform)))


def copy_platform(source, platform, z):
    prefix = platform + "/"

    def member(path, stream, executable=False):
        if not path.startswith(prefix):
            raise ValueError("Wrong archive root")
        add(z, path[len(prefix):], stream, executable)

    if platform == "windows":
        with zipfile.ZipFile(source) as release:
            for item in release.infolist():
                member(item.filename, release.open(item))
    else:
        with tarfile.open(source, mode="r|gz") as release:
            for item in release:
                if not item.isfile():
                    raise ValueError("Non-file in Linux archive")
                member(item.name, release.extractfile(item), item.mode & 0o111)


def push_itch(downloads, tag, butler, platforms, hidden=False, dry_run=False):
    """Push only the immutable desktop payload, never Steam's extra launcher or local saves."""
    for platform in platforms:
        with tempfile.TemporaryDirectory(prefix="itch-stage-") as work:
            archive = Path(work) / (CHANNELS[platform] + ".zip")
            itch_zip(downloads, platform, archive)
            verify_itch_zip(archive, platform, *platform_inventory(downloads, platform))
            with zipfile.ZipFile(archive) as package:
                if f"版本 {tag[1:]}  ·  {platform} x64" not in package.read("README.txt").decode("utf8").splitlines():
                    raise ValueError("Package version does not match the requested tag")
            args = [butler, "push", str(archive), ITCH_PROJECT + ":" + CHANNELS[platform],
                    "--userversion", tag[1:], "--context-timeout=180"]
            if hidden:
                args.append("--hidden")
            if dry_run:
                args.append("--dry-run")
            subprocess.run(args, check=True)


def platform_inventory(downloads, platform):
    source = downloads / FILES[platform]
    name = platform + "/SHA256SUMS"
    if platform == "windows":
        with zipfile.ZipFile(source) as z:
            return z.read(name), set()
    manifest, executables = None, set()
    with tarfile.open(source, "r|gz") as z:
        for item in z:
            if item.name == name and item.isfile():
                manifest = z.extractfile(item).read()
            if item.isfile() and item.mode & 0o111:
                executables.add(item.name.removeprefix(platform + "/"))
    if not manifest:
        raise ValueError("No Linux release inventory")
    return manifest, executables


def verify_itch_zip(path, platform, manifest, executables):
    """Check the original release inventory plus the single itch-specific launch action."""
    expected = {}
    for line in manifest.decode("ascii").splitlines():
        digest, name = line.split("  ", 1)
        if not re.fullmatch("[a-f0-9]{64}", digest) or name in expected or name == "SHA256SUMS":
            raise ValueError("Invalid platform inventory")
        expected[name] = digest
    if ITCH_LAUNCHERS[platform] not in expected or ".itch.toml" in expected:
        raise ValueError("Invalid launch files in desktop release")
    expected[".itch.toml"] = hashlib.sha256(itch_manifest(platform)).hexdigest()
    expected["SHA256SUMS"] = hashlib.sha256(manifest).hexdigest()
    with zipfile.ZipFile(path) as archive:
        for item in archive.infolist():
            if item.is_dir():
                continue
            mode = item.external_attr >> 16
            name = item.filename
            if name not in expected or (mode & 0o170000) not in (0, 0o100000):
                raise ValueError("Unexpected, duplicate or linked file: " + name)
            if name in executables and not mode & 0o111:
                raise ValueError("Missing executable bit: " + name)
            with archive.open(item) as stream:
                if hashlib.file_digest(stream, "sha256").hexdigest() != expected.pop(name):
                    raise ValueError("Modified itch.io file: " + name)
    if expected:
        raise ValueError("Missing itch.io file: " + next(iter(expected)))


def current_builds(butler, version):
    """Query the actual processed builds, including the upload IDs needed for hosted downloads."""
    builds = {}
    for platform, channel in CHANNELS.items():
        result = subprocess.run([butler, "status", ITCH_PROJECT + ":" + channel, "--json",
                                 "--context-timeout=60"], check=True, capture_output=True, encoding="utf8")
        events = [json.loads(line) for line in result.stdout.splitlines() if line.strip()]
        values = [e["value"] for e in events if e.get("type") == "result"]
        if len(values) != 1 or values[0].get("target") != ITCH_PROJECT:
            raise ValueError("Unexpected Butler status response")
        rows = [c for c in values[0]["channels"] if c.get("name") == channel]
        if len(rows) != 1:
            raise ValueError("Missing or ambiguous Butler channel: " + channel)
        head = rows[0].get("head") or {}
        if head.get("state") != "completed" or head.get("userVersion") != version:
            raise ValueError("Not yet available at requested version: " + channel)
        build, upload = head.get("id"), rows[0].get("uploadId")
        if not all(type(i) is int and i > 0 for i in (build, upload)):
            raise ValueError("Expected positive Butler build and upload IDs")
        builds[platform] = {"channel": channel, "build": build, "upload": upload, "version": version}
        print(f"{channel} {version} build {build} upload {upload}")
    return builds


def itch_url(upload):
    """Follow a guest's free download path. Never post a purchase or send publisher credentials."""
    if type(upload) is not int or upload <= 0 or upload == NOTES_FULL:
        raise ValueError("Expected a free itch.io upload")
    creator, slug = ITCH_PROJECT.split("/")
    origin = f"https://{creator}.itch.io"
    project = f"{origin}/{slug}"
    session = request.build_opener(PublicRedirect(), request.HTTPCookieProcessor(http.cookiejar.CookieJar()))

    def read_page(url):
        with session.open(url, timeout=30) as response:
            return response.read().decode("utf8")

    def submit(path, referer, page):
        token = re.search(r'<meta name="csrf_token" value="([^"]+)"', page)
        if not token:
            raise ValueError("Missing itch.io form token")
        form = request.Request(project + path, parse.urlencode({"csrf_token": token[1]}).encode(),
                               {"X-Requested-With": "XMLHttpRequest", "Origin": origin, "Referer": referer})
        with session.open(form, timeout=60) as response:
            return json.load(response)["url"]

    # With donations enabled the storefront lists files, but only the guest download
    # page has download buttons. Older no-payment pages expose the buttons directly.
    referer = project
    page = read_page(project)
    if f'href="{project}/purchase"' in page:
        checkout = project + "/purchase"
        page = read_page(checkout)
        if 'class="direct_download_btn"' not in page:
            raise ValueError("No free itch.io checkout option")
        referer = submit("/download_url", checkout, page)
        if not re.fullmatch(re.escape(project) + r"/download/(?!\.\.?$)(?:[A-Za-z0-9._~+-]|%[0-9A-Fa-f]{2})+", referer):
            raise ValueError("Unexpected itch.io download page")
        page = read_page(referer)
        if f'data-upload_id="{NOTES_PREVIEW}"' not in page:
            raise ValueError("Book preview missing from free downloads")
    if f'data-upload_id="{NOTES_FULL}"' in page:
        raise ValueError("Paid book exposed on free download page")
    if f'data-upload_id="{upload}"' not in page:
        raise ValueError(f"Upload {upload} unavailable on the public page")
    return public_https(submit(f"/file/{upload}", referer, page))


def public_https(url):
    parts = parse.urlsplit(url)
    if parts.scheme != "https" or not parts.hostname or parts.username is not None:
        raise ValueError("Expected anonymous HTTPS")
    return url


class PublicRedirect(request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return super().redirect_request(req, fp, code, msg, headers, public_https(newurl))


def anonymous_download(name, get_url, *, output=None, expected_size=None):
    """Hash GitHub bytes in flight, or spool an itch.io ZIP for random-access verification."""
    # Keep form cookies out of the CDN request. Refresh signed URLs on retry, never log them.
    client = request.build_opener(PublicRedirect())
    offset, total, etag = 0, expected_size, None
    digest = hashlib.sha256()
    for attempt in range(4):
        try:
            req = request.Request(public_https(get_url()), headers={"Accept-Encoding": "identity"})
            resume = total is not None and 0 < offset < total and re.fullmatch(r'"[^"\r\n]*"', etag)
            if resume:
                req.add_header("Range", f"bytes={offset}-")
                req.add_header("If-Range", etag)
            with client.open(req, timeout=120) as response:
                headers = response.headers
                size = int(headers["Content-Length"]) if "Content-Length" in headers else None
                if headers.get("Content-Encoding", "identity") != "identity":
                    raise ValueError("Unexpected content encoding")
                if response.status == 200 and "Content-Range" not in headers:
                    # The server may ignore Range or send a new representation. Discard the prefix.
                    offset, etag = 0, headers.get("ETag", "")
                    total = size if expected_size is None else expected_size
                    digest = hashlib.sha256()
                elif (response.status != 206 or not resume or headers.get("ETag") != etag
                      or headers.get("Content-Range") != f"bytes {offset}-{total - 1}/{total}"):
                    raise ValueError("Unexpected download range")
                if size is not None and size != total - offset:
                    raise ValueError("Unexpected content length")
                if output is not None:
                    output.seek(offset)
                    output.truncate()
                while block := response.read(1024 * 1024):
                    if total is not None and offset + len(block) > total:
                        raise ValueError("Oversized download")
                    if output is None:
                        digest.update(block)
                    else:
                        output.write(block)
                    offset += len(block)
                if total is not None and offset != total:
                    raise OSError("Truncated download")
                return digest.hexdigest() if output is None else None
        except (KeyError, TypeError, ValueError):
            raise ValueError(f"Public download unavailable or invalid for {name}") from None
        except (OSError, http.client.HTTPException) as exc:
            if attempt == 3:
                raise RuntimeError(f"Public download failed for {name}: {type(exc).__name__}") from None
            time.sleep(2 ** attempt)


def fetch_public(folder, row):
    dest = folder / (row["channel"] + ".zip")
    if dest.exists():
        raise FileExistsError(dest)
    with tempfile.TemporaryDirectory(dir=folder) as work:
        partial = Path(work) / dest.name
        with partial.open("xb") as out:
            anonymous_download(dest.name, lambda: itch_url(row["upload"]), output=out)
        partial.rename(dest)


def check_platforms(check):
    with ThreadPoolExecutor(max_workers=len(FILES)) as pool:
        return dict(zip(FILES, pool.map(check, FILES), strict=True))


def record_butler(downloads, folder, butler, report, fetch=False):
    builds = current_builds(butler, report["tag"][1:])
    if fetch:
        folder.mkdir(parents=True, exist_ok=False)

    def check(platform):
        row = builds[platform]
        if fetch:
            fetch_public(folder, row)
        received = folder / (row["channel"] + ".zip")
        if received.samefile(downloads / FILES[platform]):
            raise ValueError("Use independent itch.io downloads")
        manifest, executables = platform_inventory(downloads, platform)
        verify_itch_zip(received, platform, manifest, executables)
        row["manifest"] = hashlib.sha256(manifest).hexdigest()
        return sha(received)

    hashes = check_platforms(check)
    if fetch:
        actual = current_builds(butler, report["tag"][1:])
        if any(builds[p]["build"] != row["build"] or builds[p]["upload"] != row["upload"]
               for p, row in actual.items()):
            raise ValueError("Butler builds changed during download")
    report.update(itch_downloads=hashes, butler=builds)


def stage(downloads, directory, launcher, tag, commit):
    identity(tag, commit)
    hashes = inventory(downloads)
    directory.mkdir(parents=True, exist_ok=False)
    receipts = {}
    for platform, name in FILES.items():
        dest = directory / (platform + ".zip")
        with zipfile.ZipFile(dest, "x") as z:
            copy_platform(downloads / name, platform, z)
            if platform == "windows":
                add(z, "Laevateinn.exe", launcher.open("rb"), True)
                for extra in EXTRA:
                    add(z, "steam-source/" + extra, (HERE / "steam" / extra).open("rb"), extra.endswith(".sh"))
                required = {"Laevateinn.exe", "app/launch.ps1", "resources/www/icon/laevateinn.ico"}
            else:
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


def release_app(value):
    # Only an absent repository setting selects staging. Invalid and QA IDs never enable publication.
    if value in ("", None):
        return None
    if not isinstance(value, str) or not re.fullmatch("[1-9][0-9]*", value) or value == "4502590":
        raise ValueError("Invalid production STEAM_RELEASE_APP_ID. QA IDs are ineligible.")
    return value


def reconcile(receipt, tag, commit, archives, app_id, downloads=None):
    """Validate operator evidence. A signed-in client is still needed to inspect Steam."""
    identity(tag, commit)
    app_id = release_app(app_id)
    if receipt.get("tag") != tag or receipt.get("commit") != commit:
        raise ValueError("Channel receipt refers to a different version")
    if receipt.get("archives") != archives:
        raise ValueError("Wrong GitHub game archives")
    if "butler" in receipt:
        channels = receipt["butler"]
        hashes = receipt.get("itch_downloads")
        if (not isinstance(channels, dict) or set(channels) != set(FILES)
                or not isinstance(hashes, dict) or set(hashes) != set(FILES) or not downloads):
            raise ValueError("Both Butler channels and downloads are required")
        for platform, target in CHANNELS.items():
            row = channels[platform]
            if (not isinstance(row, dict) or row.get("channel") != target or row.get("version") != tag[1:]
                    or any(type(row.get(k)) is not int or row[k] <= 0 for k in ("build", "upload"))
                    or not isinstance(hashes[platform], str) or not re.fullmatch("[a-f0-9]{64}", hashes[platform])
                    or row.get("manifest") != hashlib.sha256(platform_inventory(downloads, platform)[0]).hexdigest()):
                raise ValueError("Wrong Butler build or inventory for " + platform)
    elif receipt.get("itch_downloads") != archives:
        raise ValueError("Manual itch.io uploads must match the GitHub game archives")
    zips = receipt.get("steam_zips")
    if not isinstance(zips, dict) or set(zips) != set(FILES):
        raise ValueError("Both Steam depot hashes are required")
    for checksum in [*zips.values(), receipt.get("launcher")]:
        if not isinstance(checksum, str) or not re.fullmatch("[0-9a-f]{64}", checksum):
            raise ValueError("Invalid Steam checksum")
    steam = receipt.get("steam")
    if not app_id:
        if (tuple(map(int, tag[1:].split("."))) < (0, 2, 0) or "butler" not in receipt
                or receipt.get("steam_delivery") != "staged"
                or not isinstance(steam, dict) or set(steam) != {"app_id", "build_id", "client_verified", "public"}
                or steam["app_id"] is not None or steam["build_id"] is not None
                or steam["client_verified"] is not False or steam["public"] is not False):
            raise ValueError("Steam staging needs a Butler receipt, both depots and no Steam publication claims")
        return
    if receipt.get("steam_delivery", "public") != "public":
        raise ValueError("Production Steam AppID requires public delivery")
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
    record.add_argument("--butler", default="butler")
    source = record.add_mutually_exclusive_group()
    source.add_argument("--fetch", action="store_true", help="download anonymously into a new directory")
    source.add_argument("--legacy", action="store_true", help="pre-Butler archive uploads only")
    push = commands.add_parser("push-itch", help="push verified desktop files to the fixed Butler channels")
    push.add_argument("--butler", default="butler")
    push.add_argument("--platform", choices=FILES)
    push.add_argument("--hidden", action="store_true", help="hide a newly created channel until manually activated")
    push.add_argument("--dry-run", action="store_true")
    client = commands.add_parser("verify-client", help="compare the Windows depot installed via Steam")
    client.add_argument("receipt", type=Path)
    client.add_argument("library", type=Path)
    client.add_argument("--app-id", type=int, required=True)
    client.add_argument("--build-id", type=int, required=True)
    verify = commands.add_parser("check", help="check the delivery receipt from a file or CHANNEL_RECEIPT")
    verify.add_argument("--receipt", type=Path)
    for cmd in (prepare, record, client, verify, push):
        cmd.add_argument("--downloads", type=Path, required=True)
        cmd.add_argument("--tag", required=True)
        cmd.add_argument("--commit", required=True)
    args = parser.parse_args()
    if args.action == "stage":
        stage(args.downloads, args.directory, args.launcher, args.tag, args.commit)
        return
    identity(args.tag, args.commit)
    archives = inventory(args.downloads)
    if args.action == "push-itch":
        subprocess.run([sys.executable, "-I", "-B", HERE / "release_notes.py", "--tag", args.tag,
                        "--commit", args.commit], check=True)
        subprocess.run([sys.executable, "-I", "-B", HERE / "verify-release.py", args.downloads, args.commit],
                       check=True)
        push_itch(args.downloads, args.tag, args.butler, [args.platform] if args.platform else FILES,
                  args.hidden, args.dry_run)
        return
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
        if not args.legacy:
            record_butler(args.downloads, args.itch, args.butler, report, args.fetch)
            args.receipt.write_text(json.dumps(report, indent=2) + "\n", "utf8")
            return
        for name in FILES.values():
            if (args.itch / name).samefile(args.downloads / name):
                raise ValueError("Use independent itch.io downloads")
        actual = {platform: sha(args.itch / name) for platform, name in FILES.items()}
        if actual != archives:
            raise ValueError("itch.io downloads differ")
        report.pop("butler", None)
        report["itch_downloads"] = actual
        args.receipt.write_text(json.dumps(report, indent=2) + "\n", "utf8")
        return
    reconcile(report, args.tag, args.commit, archives, os.getenv("STEAM_RELEASE_APP_ID"), args.downloads)
    status = ("Steam depots staged, no public Steam release" if report.get("steam_delivery") == "staged"
              else f"Steam build {report['steam']['build_id']} confirmed by the operator")
    print(f"{args.tag} matched both downloads. {status}.")


if __name__ == "__main__":
    main()
