"""Prepare the pinned LWJGL-CI OpenAL Soft source archive before offline staging."""
import argparse
import hashlib
import os
from pathlib import Path
import sys
import tempfile
from urllib.request import build_opener, HTTPRedirectHandler

sys.path.insert(0, str(Path(__file__).absolute().parent))
import package

SOURCE = package.LWJGL["notices"]["lwjgl-openal"]["licenses/lwjgl/openal/" + package.OPENAL_SOURCE]
SIZE = 1_409_699


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise ValueError("Unexpected OpenAL Soft download redirect.")


def verified(stream):
    data = stream.read(SIZE + 1)
    if len(data) != SIZE or hashlib.sha256(data).hexdigest() != SOURCE["sha256"]:
        raise ValueError("OpenAL Soft source archive SHA-256 or size mismatch.")
    return data


def read_local(path):
    if package.in_paper_workspace(path):
        raise ValueError("Use a source archive outside research-workspaces.")
    with package.codex.checked_path(path, directory=False).open("rb") as stream:
        return verified(stream)


def prepare(source=None):
    cache = package.OPENAL_CACHE
    parent = cache.parent.parent
    for directory in (*reversed(parent.parents), parent):
        if not os.path.lexists(directory):
            directory.mkdir(mode=0o700)
        package.codex.checked_path(directory)
    with package.codex.installation_lock(parent):
        if os.path.lexists(cache.parent):
            read_local(cache)
            return cache
        if source is None:
            with build_opener(NoRedirect()).open(SOURCE["url"], timeout=90) as response:
                data = verified(response)
        else:
            data = read_local(source)
        with tempfile.TemporaryDirectory(prefix=".openal-", dir=parent) as directory:
            stage = package.codex.checked_path(Path(directory)) / "sources"
            stage.mkdir(mode=0o700)
            with (stage / cache.name).open("xb") as writer:
                writer.write(data)
            package.codex.checked_path(parent)
            package.codex.publish(stage, cache.parent)
    return cache


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--source", type=Path, help="Cache a verified local archive without downloading")
    try:
        print(prepare(parser.parse_args().source))
    except (OSError, ValueError) as failure:
        sys.exit(f"OpenAL Soft preparation failed: {failure}")
