"""Install the pinned Codex release for this game only. Never launches Codex."""

import argparse
from contextlib import contextmanager
from dataclasses import dataclass
import hashlib
from http.client import HTTPException
import os
from pathlib import Path
import platform
import re
import shutil
import stat
import sys
import tarfile
import tempfile
import time
from urllib.parse import urlsplit
from urllib.request import build_opener, HTTPRedirectHandler


VERSION = "0.180.0"
GAME = Path(__file__).absolute().parents[1]
RELEASE = f"https://github.com/openai/codex/releases/download/rust-v{VERSION}"
CHUNK = 1024 * 1024


@dataclass(frozen=True)
class Package:
    target: str
    archive_size: int
    archive_sha256: str
    executable: str
    executable_sha256: str
    version: str = VERSION


# Archive digests from https://github.com/openai/codex/releases/expanded_assets/rust-v0.180.0
PACKAGES = {
    "windows-x64": Package(
        "x86_64-pc-windows-msvc", 209374184,
        "d2a45511115ca306fe7827d55e202af3ac25a200962a6ac4cdbb35a621dcfa8b",
        "bin/codex.exe",
        "1ced3037c27ab68bd7e53e7ef5801293fea743ec7474b6318d2788c8d0bbf9a2",
    ),
    "linux-x64": Package(
        "x86_64-unknown-linux-musl", 199672769,
        "2cb8bcc392ab7d5a18e767bbd7350fbd88d499ada25d6ba7baaf33dc10b70cb2",
        "bin/codex",
        "046cfe6da4cb02263537141873d63f8a7b457062aabc4a47d99a08c37ccec51b",
    ),
}


def host_package():
    key = platform.system().lower() + "-x64"
    if key not in PACKAGES or platform.machine().lower() not in ("amd64", "x86_64"):
        raise ValueError("Only Windows x64 and Linux x64 are supported.")
    return PACKAGES[key]


def checked_path(path, *, directory=True):
    """Reject redirection at every existing level, including Windows junctions."""
    path = path.absolute()
    if ".." in path.parts or path.drive.startswith("\\\\"):
        raise ValueError("Use a local path without parent traversal.")
    if os.name == "nt" and any(part.endswith((".", " ")) for part in path.parts):
        raise ValueError("Windows path components may not end in a dot or space.")
    for item in (*reversed(path.parents), path):
        info = item.lstat()
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
            raise ValueError("Links and reparse points are not allowed.")
        if item == path and not directory:
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
                raise ValueError("The archive must be a regular file with no other links.")
        elif not stat.S_ISDIR(info.st_mode):
            raise ValueError("Expected a directory.")
    return path


class ReleaseRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        url = urlsplit(newurl)
        if url.scheme != "https" or url.netloc not in ("github.com", "release-assets.githubusercontent.com"):
            raise ValueError("Unexpected release download redirect.")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def fetch(package, archive, target):
    """Authenticate a private, size-bounded copy before parsing any archive data."""
    if archive is None:
        url = f"{RELEASE}/codex-package-{package.target}.tar.gz"
        source = build_opener(ReleaseRedirect()).open(url, timeout=90)
    else:
        source = checked_path(archive, directory=False).open("rb")
    digest = hashlib.sha256()
    remaining = package.archive_size
    with source, target.open("xb") as output:
        while block := source.read(min(CHUNK, remaining + 1)):
            remaining -= len(block)
            if remaining < 0:
                raise ValueError("Archive exceeds the pinned release size.")
            digest.update(block)
            output.write(block)
    if remaining or digest.hexdigest() != package.archive_sha256:
        raise ValueError("Archive SHA-256 or size mismatch.")


def extract(archive, stage, package):
    """Write ordinary files only, ignoring archive ownership and privileged mode bits."""
    remaining = 768 * CHUNK
    with tarfile.open(archive, mode="r:gz") as bundle:
        for index, entry in enumerate(bundle):
            parts = entry.name.split("/")
            if (index >= 256 or len(parts) > 8 or
                    parts[0] not in {"bin", "codex-package.json", "codex-path", "codex-resources"} or
                    any(not re.fullmatch(r"[A-Za-z0-9_-][A-Za-z0-9._-]*", part)
                        or part.endswith(".") or re.fullmatch(
                            r"(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\..*)?", part) for part in parts)):
                raise ValueError("Unsafe archive path or unexpected package layout.")
            output = stage.joinpath(*parts)
            if entry.isdir():
                output.mkdir(mode=0o700)
                continue
            if not entry.isfile() or entry.issparse() or not 0 <= entry.size <= remaining:
                raise ValueError("Unsafe archive member or extraction size.")
            remaining -= entry.size
            with bundle.extractfile(entry) as data, output.open("xb") as out:
                shutil.copyfileobj(data, out, CHUNK)
            output.chmod(0o700 if entry.mode & 0o111 else 0o600)
    binary = checked_path(stage / package.executable, directory=False)
    with binary.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != package.executable_sha256:
            raise ValueError("Codex executable SHA-256 mismatch.")
    if not os.access(binary, os.X_OK):
        raise ValueError("Codex executable lacks execute permission.")


@contextmanager
def installation_lock(parent):
    """Exclude other installers before downloading. The OS releases ownership on exit."""
    if os.name == "nt":
        # Open only a brand-new file, never a link or another installer's lock.
        flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_TEMPORARY
        try:
            fd = os.open(parent / ".install.lock", flags, 0o600)
        except FileExistsError as error:
            raise ValueError("A Codex installation is in progress.") from error
    else:
        # The parent directory is stable across publication and needs no lock-file cleanup.
        fd = os.open(parent, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        if os.name != "nt":
            import fcntl
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError as error:
                raise ValueError("A Codex installation is in progress.") from error
        yield
    finally:
        os.close(fd)


def _publish_windows(stage, destination):
    """Wait briefly if a scanner still has the newly extracted files open."""
    # Concurrent release builds can keep the large executable busy for several
    # seconds. Cap each delay at one second and total waiting at 9.55 seconds.
    delays = (0.05, 0.1, 0.2, 0.4, 0.8) + (1.0,) * 8
    for attempt in range(len(delays) + 1):
        try:
            stage.rename(destination)  # Windows rejects existing destinations atomically.
            return
        except OSError as error:
            # Access denied, sharing violation or lock violation. Preserve persistent failures.
            if (getattr(error, "winerror", None) not in (5, 32, 33) or
                    attempt == len(delays) or os.path.lexists(destination)):
                raise
            time.sleep(delays[attempt])
            checked_path(stage)
            if os.path.lexists(destination):
                raise FileExistsError("Codex destination appeared during installation.") from error


def publish(stage, destination):
    """An atomic move that cannot replace even an empty destination created mid-install."""
    if os.name == "nt":
        return _publish_windows(stage, destination)
    # Linux rename() can silently replace empty directories. Require RENAME_NOREPLACE
    # even when another program does not cooperate with the install lock.
    import ctypes
    rename = getattr(ctypes.CDLL(None, use_errno=True), "renameat2", None)
    if rename is None:
        raise OSError("This system lacks atomic no-replace publication.")
    rename.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint]
    rename.restype = ctypes.c_int
    at_fdcwd, no_replace = -100, 1
    if rename(at_fdcwd, os.fsencode(stage), at_fdcwd, os.fsencode(destination), no_replace) != 0:
        code = ctypes.get_errno()
        raise OSError(code, os.strerror(code), destination)


def install(root, package, archive=None):
    if package.version != VERSION:
        raise ValueError(f"Expected Codex version {VERSION}.")
    parent = checked_path(root)
    if parent == parent.parent:
        raise ValueError("Use a game directory, not a filesystem root.")
    for component in ("runtime", "codex"):
        parent /= component
        parent.mkdir(mode=0o700, exist_ok=True)
        checked_path(parent)
    destination = parent / VERSION
    with installation_lock(parent):
        if os.path.lexists(destination):
            raise ValueError(f"Codex {VERSION} destination already exists. No files replaced.")
        # Keep all unverified data in a unique staging directory on the destination volume.
        with tempfile.TemporaryDirectory(prefix=".install-", dir=parent) as directory:
            scratch = checked_path(Path(directory))
            compressed = scratch / "package.tar.gz"
            stage = scratch / "package"
            stage.mkdir(mode=0o700)
            fetch(package, archive, compressed)
            extract(compressed, stage, package)
            checked_path(parent)
            publish(stage, destination)
    return destination / package.executable


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--game-root", type=Path, default=GAME,
                        help="existing game folder (default: parent of tools)")
    parser.add_argument("--archive", type=Path,
                        help="use an official local .tar.gz offline instead of downloading from GitHub")
    args = parser.parse_args(argv)
    try:
        binary = install(args.game_root, host_package(), args.archive)
    except (OSError, HTTPException, EOFError, tarfile.TarError, ValueError) as error:
        print(f"Codex installation failed: {error}", file=sys.stderr)
        return 1
    print(f"Installed Codex {VERSION} at {binary}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
