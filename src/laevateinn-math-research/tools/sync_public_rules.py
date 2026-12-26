"""Review upstream rule drift without publishing private text, code or paths."""

import argparse
from decimal import Decimal
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import stat
import sys
from tempfile import NamedTemporaryFile


PUBLIC = Path(__file__).resolve().parents[1] / "math_research_public"
POLICY = "docs/research/RESEARCH_REVIEW_V2.json"
# A manifest in either checkout cannot expand the read boundary.
FILES = (
    "analysis/render_review_zh.py",
    "analysis/review_topics.py",
    "docs/paper_lessons_learned/paper_checklist.md",
    "docs/research/ITERATION_PROTOCOL.md",
    "docs/research/JOURNAL_POOL.md",
    "docs/research/LITERATURE_MONITORING.md",
    "docs/research/PALOMAR_RELEASE_GUIDE.md",
    "docs/research/REFERENCE_AUDIT.md",
    "docs/research/REFERENCE_AUDIT_PROMPT.md",
    "docs/research/REFERENCE_AUDIT_TEMPLATE.md",
    POLICY,
    "docs/research/REVIEW_RUBRIC.md",
    "docs/research/Research_Storage.md",
    "docs/research/TOPIC_REVIEW.md",
    "docs/research/TOPIC_SELECTION.md",
    "docs/research/ZENODO_RELEASE_GUIDE.md",
)
MAX_BYTES = 2 * 1024 * 1024
INVALID = (OSError, ValueError, ArithmeticError, RecursionError, LookupError, TypeError, ImportError, SyntaxError)


class InvalidEntry(Exception):
    """The message contains only a static allowlisted name."""


def checked_path(path, *, directory=False):
    """Reject links at every level, including junctions and linked leaf files."""
    path = Path(path)
    if ".." in path.parts or path.drive.startswith("\\\\"):
        raise ValueError()
    path = path.absolute()
    for item in (*reversed(path.parents), path):
        info = item.lstat()
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
            raise ValueError()
        if directory or item != path:
            if not stat.S_ISDIR(info.st_mode):
                raise ValueError()
        elif not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
            raise ValueError()
    if path.resolve(strict=True) != path:
        raise ValueError()
    return path


def read_file(path):
    path = checked_path(path)
    with path.open("rb") as stream:
        before = os.fstat(stream.fileno())
        if not os.path.samestat(path.lstat(), before) or before.st_nlink != 1:
            raise ValueError()
        data = stream.read(MAX_BYTES + 1)
        after = checked_path(path).lstat()
        if (not os.path.samestat(before, after) or before.st_mtime_ns != after.st_mtime_ns
                or before.st_size != after.st_size or len(data) != before.st_size):
            raise ValueError()
    if not data or len(data) > MAX_BYTES:
        raise ValueError()
    return data


def unique_fields(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError()
    return result


def decimal_weight(raw):
    # Reject any conversion that would round the JSON number on output.
    value = float(raw)
    if Decimal(str(value)) != Decimal(raw):
        raise ValueError()
    return value


def read_policy(data):
    # Only the bundled validator is trusted. Never import code from a command line root.
    validator = checked_path(PUBLIC / "analysis/render_review_zh.py")
    sys.path.insert(0, str(validator.parent))
    try:
        from render_review_zh import validate_policy
    finally:
        sys.path.pop(0)
    policy = json.loads(data.decode("utf-8-sig"), object_pairs_hook=unique_fields,
                        parse_float=decimal_weight)
    validate_policy(policy)
    return policy


def weight_update(upstream, public):
    """Build from the reviewed public document. Copy only validated numeric leaves."""
    source = read_policy(upstream)
    candidate = read_policy(public)
    source_weights = {m["key"]: m["weights"] for m in source["composite"]}
    changes = []
    for metric in candidate["composite"]:
        key = metric["key"]
        for name, before in metric["weights"].items():
            after = source_weights[key][name]
            if type(before) not in (int, float) or type(after) not in (int, float):
                raise ValueError()
            if before != after:
                changes.append(f"{key}.{name}  {before} -> {after}")
                metric["weights"][name] = after
    if not changes or source != candidate:
        return None, ()
    result = (json.dumps(candidate, ensure_ascii=False, indent=2, allow_nan=False) + "\n").encode()
    read_policy(result)
    return result, changes


def verify(source, public, pairs):
    # Verify a complete second pass before producing a baseline or replacing a policy.
    # Check the destination last, after the other dependencies and the staged payload.
    for name in sorted(FILES, key=lambda entry: entry == POLICY):
        try:
            for root, expected in zip((source, public), pairs[name]):
                if sha256(read_file(root / name)).hexdigest() != expected:
                    raise ValueError()
        except INVALID:
            raise InvalidEntry(name) from None


def scan(source, public):
    pairs = {}
    for name in FILES:
        try:
            upstream = read_file(source / name)
            bundled = read_file(public / name)
            pairs[name] = [sha256(upstream).hexdigest(), sha256(bundled).hexdigest()]
            if name == POLICY:
                candidate, changes = weight_update(upstream, bundled)
        except INVALID:
            raise InvalidEntry(name) from None
    verify(source, public, pairs)
    return pairs, candidate, changes


def read_baseline(path, source, public):
    path = checked_path(path)
    if path.is_relative_to(source) or path.is_relative_to(public):
        raise ValueError()
    pairs = json.loads(read_file(path).decode("utf-8-sig"), object_pairs_hook=unique_fields)
    if not isinstance(pairs, dict) or pairs.keys() != set(FILES):
        raise ValueError()
    for pair in pairs.values():
        if not isinstance(pair, list) or len(pair) != 2 or not all(
                isinstance(digest, str) and re.fullmatch("[a-f0-9]{64}", digest) for digest in pair):
            raise ValueError()
    return pairs


def report(pairs, baseline):
    changed = False
    for name, pair in pairs.items():
        if baseline is None:
            status = "equal" if pair[0] == pair[1] else "different"
        else:
            status = "+".join(side for side, old, new in zip(("source", "public"), baseline[name], pair)
                              if old != new) or "reviewed"
        print(f"{status:14} {name}")
        changed |= status not in ("equal", "reviewed")
    return changed


def apply_weights(source, public, candidate, pairs):
    target = checked_path(public / POLICY)
    # All writers for this public checkout compete for the same exclusive directory.
    # Readers need no lock: they see an old or new complete file and verify their scan.
    lock = target.with_name(".sync-public-rules.lock")
    lock.mkdir(mode=0o700)
    try:
        current, reviewed, _ = scan(source, public)
        if current != pairs or reviewed is None or reviewed != candidate:
            raise ValueError()
        staged = NamedTemporaryFile(dir=target.parent, delete=False)
        temp = Path(staged.name)
        try:
            with staged:
                staged.write(reviewed)
                staged.flush()
                os.fsync(staged.fileno())
            if read_file(temp) != reviewed:
                raise ValueError()
            verify(source, public, current)
            os.replace(temp, target)
        finally:
            temp.unlink(missing_ok=True)
    finally:
        lock.rmdir()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--source", type=Path, required=True, help="read-only upstream checkout")
    parser.add_argument("--public", type=Path, default=PUBLIC, help="existing standalone public package")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--snapshot", action="store_true", help="print fingerprint pairs for local review")
    mode.add_argument("--baseline", type=Path, help="compare with a reviewed snapshot outside both trees")
    mode.add_argument("--apply-weights", metavar="SHA256", help="apply only the exact numeric update reviewed")
    args = parser.parse_args(argv)
    try:
        source = checked_path(args.source, directory=True)
        public = checked_path(args.public, directory=True)
        if source.is_relative_to(public) or public.is_relative_to(source) or source.samefile(public):
            raise ValueError()
        pairs, candidate, changes = scan(source, public)
        snapshot = json.dumps(pairs, indent=2, sort_keys=True)
        if args.snapshot:
            print(snapshot)
            return 0
        baseline = read_baseline(args.baseline, source, public) if args.baseline else None
        changed = report(pairs, baseline)
        if candidate:
            token = sha256(snapshot.encode() + candidate).hexdigest()
            for change in changes:
                print(change)
            print(f"--apply-weights {token}")
        if args.apply_weights is not None:
            if not candidate or args.apply_weights != token:
                print("No matching weight update. Review the current inputs.", file=sys.stderr)
                return 2
            apply_weights(source, public, candidate, pairs)
            print("Updated public weights only. Recheck remaining differences.")
            return 0
        return int(changed)
    except FileExistsError:
        print("Public checkout is locked. Retry after the current sync finishes. "
              "If interrupted, check .sync-public-rules.lock before retrying.", file=sys.stderr)
        return 2
    except InvalidEntry as error:
        print(f"Missing, unsafe or invalid file: {error}", file=sys.stderr)
        return 2
    except INVALID:
        # Source values, parser diagnostics and operating system errors can include private data.
        print("Check local paths, allowlisted files, policy and baseline. No update applied.", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
