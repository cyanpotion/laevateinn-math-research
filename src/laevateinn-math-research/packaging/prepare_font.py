"""Prepare the shared Adobe Source Han Sans SC Normal 2.000R input before offline staging."""
import argparse
import hashlib
import os
from pathlib import Path
import sys
import tempfile
from urllib.request import build_opener, HTTPRedirectHandler

GAME = Path(__file__).absolute().parents[1]
sys.path.insert(0, str(GAME / "tools"))
import install_codex as codex

NAME = "SourceHanSansSC-Normal.otf"
URL = ("https://raw.githubusercontent.com/adobe-fonts/source-han-sans/"
       "d72bc9d258e2d1c5745ad1fe39b24cd87b3e1c89/OTF/SimplifiedChinese/" + NAME)
SHA256 = "c06f2a5873c8ddbc18aff8cdfe99acefbb4bef5b40a8aa8033f2ea5707327b9a"
SIZE = 17_209_700
ROOT = Path("Z:/cyan_potion") if os.name == "nt" and Path("Z:/").is_dir() else GAME / "target"
CACHE = ROOT / "runtimes/source-han-sans-2.000R" / NAME


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise ValueError("Unexpected Source Han Sans download redirect.")


def verified(stream):
    # Bound both downloads and local input. Stage exactly the bytes we authenticated.
    data = stream.read(SIZE + 1)
    if len(data) != SIZE or not data.startswith(b"OTTO") or hashlib.sha256(data).hexdigest() != SHA256:
        raise ValueError("Source Han Sans SC Normal 2.000R SHA-256 or size mismatch.")
    return data


def read_local(path):
    try:
        with codex.checked_path(path, directory=False).open("rb") as stream:
            return verified(stream)
    except FileNotFoundError:
        raise ValueError("Missing Source Han Sans SC Normal 2.000R. Run prepare_font.py first "
                         "or supply --source-han-font with the original OTF.") from None


def prepare(source=None):
    """Only this explicit preparation step may fetch a missing font."""
    parent = CACHE.parent.parent
    for directory in (*reversed(parent.parents), parent):
        if not os.path.lexists(directory):
            directory.mkdir(mode=0o700)
        codex.checked_path(directory)
    with codex.installation_lock(parent):
        if os.path.lexists(CACHE.parent):
            read_local(CACHE)
            return CACHE
        if source is None:
            with build_opener(NoRedirect()).open(URL, timeout=90) as response:
                data = verified(response)
        else:
            data = read_local(source)
        with tempfile.TemporaryDirectory(prefix=".source-han-", dir=parent) as directory:
            stage = codex.checked_path(Path(directory)) / "font"
            stage.mkdir(mode=0o700)
            with (stage / NAME).open("xb") as writer:
                writer.write(data)
            codex.checked_path(parent)
            codex.publish(stage, CACHE.parent)
    return CACHE


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--source", type=Path, help="Use a local Adobe OTF without downloading")
    try:
        print(prepare(parser.parse_args().source))
    except (OSError, ValueError) as failure:
        sys.exit(f"Font preparation failed: {failure}")
