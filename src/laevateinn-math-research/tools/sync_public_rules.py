"""Review upstream rule drift without publishing private text, code or paths."""

import argparse
from decimal import Decimal
from functools import lru_cache
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import stat
import sys
from tempfile import NamedTemporaryFile
import unicodedata


PUBLIC = Path(__file__).resolve().parents[1] / "math_research_public"
POLICY = "docs/research/RESEARCH_REVIEW_V2.json"
MANIFEST = "rules.json"
AUTHOR_TEMPLATE = "templates/author-card.example.json"
INDEX_TEMPLATES = ("papers/INDEX.md", "docs/research/Research_Scouting_Index.md")
VALIDATOR = "analysis/render_review_zh.py"
TOPICS = "analysis/review_topics.py"
TOPIC_REVIEW = "docs/research/TOPIC_REVIEW.md"
TOPIC_SELECTION = "docs/research/TOPIC_SELECTION.md"
JOURNAL_POOL = "docs/research/JOURNAL_POOL.md"
CHECKLIST = "docs/paper_lessons_learned/paper_checklist.md"
ITERATION = "docs/research/ITERATION_PROTOCOL.md"
LITERATURE = "docs/research/LITERATURE_MONITORING.md"
LEAN = "docs/research/PALOMAR_RELEASE_GUIDE.md"
AUDIT = "docs/research/REFERENCE_AUDIT.md"
AUDIT_PROMPT = "docs/research/REFERENCE_AUDIT_PROMPT.md"
AUDIT_TEMPLATE = "docs/research/REFERENCE_AUDIT_TEMPLATE.md"
RUBRIC = "docs/research/REVIEW_RUBRIC.md"
STORAGE = "docs/research/Research_Storage.md"
ZENODO = "docs/research/ZENODO_RELEASE_GUIDE.md"
# Match the desktop execution pins, not a script or digest supplied by either checkout.
SCRIPT_PINS = {
    VALIDATOR: "7c9b1b33adb879f7d7b8c535fa37b8e0689a0ffa176fd239d729a7f4161a1738",
    TOPICS: "59a384d1765f2bd0ab26787d1ba777157f8f08bed5c20f0af87e96028ee3d60d",
}
# A manifest in either checkout cannot expand the read boundary.
FILES = (
    VALIDATOR, TOPICS, CHECKLIST, ITERATION, JOURNAL_POOL, LITERATURE, LEAN, AUDIT, AUDIT_PROMPT,
    AUDIT_TEMPLATE, POLICY, RUBRIC, STORAGE, TOPIC_REVIEW, TOPIC_SELECTION, ZENODO,
)
# The private tree's counterparts may contain identities, history or instructions.
# Never read these upstream, even if the public manifest references them.
PUBLIC_GUIDES = ("AGENTS.md", "README.md", "MEMORY.md", "docs/paper_lessons_learned/README.md")
PUBLIC_RULES = (*PUBLIC_GUIDES, *INDEX_TEMPLATES)
PUBLIC_ONLY = (MANIFEST, *PUBLIC_RULES, AUTHOR_TEMPLATE)
PACKAGE = PUBLIC_ONLY + FILES
PACKAGE_DIRS = {parent for name in PACKAGE for parent in Path(name).parents}
OPTIONAL_TESTS = ("analysis/test_review_metrics.py", "analysis/test_review_topics.py")
# A file listed for another task may never reach the current prompt. These are
# minimum direct dependencies. Additional reviewed inputs and links are allowed.
STEP_INPUTS = {
    "0": (TOPIC_REVIEW, TOPIC_SELECTION, JOURNAL_POOL, TOPICS, *INDEX_TEMPLATES),
    "1": (ITERATION, LITERATURE, AUDIT, STORAGE),
    "2": (TOPIC_SELECTION, JOURNAL_POOL),
    "3": (ITERATION, RUBRIC, POLICY),
    "4": (ITERATION, LEAN, STORAGE),
    "5": (ITERATION, RUBRIC, VALIDATOR, POLICY),
    "6": (AUDIT, AUDIT_PROMPT, AUDIT_TEMPLATE),
    "7": (ITERATION,),
}
OPTIONAL_INPUTS = {
    "reproduction": (STORAGE, ITERATION, LEAN, AUDIT, CHECKLIST),
    "publication_watch": (LITERATURE, AUDIT, ITERATION),
    "journal_delivery": (TOPIC_SELECTION, JOURNAL_POOL, CHECKLIST, AUDIT, STORAGE),
    "zenodo_preprint": (ZENODO, AUDIT),
}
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


def invalid_constant(_):
    # The desktop JSON reader rejects NaN and infinities even in unused fields.
    raise ValueError()


def check_release_files(public):
    # Inspect names only inside known release directories. Never recurse into or
    # print an unexpected path (it might belong to a private checkout).
    allowed = {*PACKAGE, *OPTIONAL_TESTS} | {directory.as_posix() for directory in PACKAGE_DIRS}
    for directory in PACKAGE_DIRS:
        for entry in checked_path(public / directory, directory=True).iterdir():
            relative = entry.relative_to(public).as_posix()
            if relative not in allowed:
                raise InvalidEntry("public package (unexpected files or directories)")
            if relative in OPTIONAL_TESTS:
                try:
                    check_public_file(relative, read_file(entry))
                except INVALID:
                    raise InvalidEntry(relative) from None


def check_manifest(manifest):
    fields = {"format", "name", "languages", "common", "steps", "optional", "sections"}
    if (not isinstance(manifest, dict) or manifest.keys() - fields
            or type(manifest["format"]) is not int or manifest["format"] != 1
            or manifest["name"] != "math_research_public"):
        raise ValueError()
    steps, optional = manifest["steps"], manifest["optional"]
    if (not isinstance(steps, dict) or steps.keys() != STEP_INPUTS.keys()
            or not isinstance(optional, dict) or not OPTIONAL_INPUTS.keys() <= optional.keys()):
        raise ValueError()
    covered = set()
    for group in (manifest["common"], *steps.values(), *optional.values()):
        if not isinstance(group, list) or not group or len(set(group)) != len(group):
            raise ValueError()
        covered.update(group)
    if covered != set(FILES + PUBLIC_RULES):
        raise ValueError()
    if not set((*PUBLIC_GUIDES, CHECKLIST)).issubset(manifest["common"]):
        raise InvalidEntry(f"{MANIFEST} (missing common input)")
    for groups, required in ((steps, STEP_INPUTS), (optional, OPTIONAL_INPUTS)):
        for task, names in required.items():
            for name in names:
                if name not in groups[task]:
                    raise InvalidEntry(f"{MANIFEST} (task {task} requires {name})")
    roles = manifest["sections"]["6"]
    if (not all(isinstance(roles[key], str) and roles[key].strip() for key in ("use", "independent"))
            or roles["use"].strip() == roles["independent"].strip()
            or roles["use"].strip() == "仅核验" or roles["independent"].strip() == "自动修订并复核至通过"):
        raise ValueError()


def check_blank_card(card):
    if not isinstance(card, dict) or type(card["format"]) is not int or card != {
        "format": 1, "affiliations": [], "include_in_paper": [],
        "byline": dict.fromkeys(("display_name_en", "given_name", "family_name", "native_name",
                                 "title", "position", "orcid"), ""),
        "contact": {"corresponding_author": None, "email": "", "address_lines": [], "city": "",
                    "region": "", "postal_code": "", "country": ""},
        "declarations": dict.fromkeys(("contributions", "funding", "external_support", "patents",
                                       "conflicts", "acknowledgments", "ai_use")),
    }:
        raise ValueError()


def checked_script(name, data):
    # ReviewTool strips an optional BOM. TopicReview only normalizes CRLF.
    text = data.decode("utf-8-sig" if name == VALIDATOR else "utf-8").replace("\r\n", "\n")
    if sha256(text.encode()).hexdigest() != SCRIPT_PINS[name]:
        raise ValueError()
    return text


def check_public_file(name, data):
    if name in SCRIPT_PINS:
        checked_script(name, data)
        return
    text = data.decode("utf-8-sig").strip()
    if not text:
        raise ValueError()
    if name.endswith(".json"):
        parsed = json.loads(text, object_pairs_hook=unique_fields, parse_constant=invalid_constant)
        if name == MANIFEST:
            check_manifest(parsed)
        elif name == AUTHOR_TEMPLATE:
            check_blank_card(parsed)
        text = json.dumps(parsed, ensure_ascii=False, allow_nan=False)
    elif name in INDEX_TEMPLATES:
        # The public indices end with an empty table. Rows belong to players.
        rows = [line.strip() for line in text.splitlines() if line.strip().startswith("|")]
        if len(rows) != 2 or not re.fullmatch(r"\|(?:\s*:?-+:?\s*\|)+", rows[-1]) or not text.endswith(rows[-1]):
            raise ValueError()
    # Catch common pasted identifiers without printing a match or interpreting private source prose.
    visible = "".join(ch for ch in unicodedata.normalize("NFKC", text) if unicodedata.category(ch) != "Cf")
    if re.search(r"(?i)[\w.+-]@[\w.-]{1,255}\.\w+|\b(?:\d{4}-){3}\d{3}[\dx]\b|"
                 r"\b(?:api[_ -]?key|(?:access|refresh)[_ -]?token|password|client[_ -]?secret)"
                 r"""["']?\s*[:=]\s*["']?[^\s"'},;]|\\(?:author|affil|address|thanks)\s*\{""", visible):
        raise ValueError()


def decimal_weight(raw):
    # Reject any conversion that would round the JSON number on output.
    value = float(raw)
    if Decimal(str(value)) != Decimal(raw):
        raise ValueError()
    return value


@lru_cache(maxsize=1)
def bundled_validator(data):
    # Execute exactly the pinned bytes. No sys.path search, stale module or bytecode cache.
    namespace = {"__name__": "_bundled_review"}
    exec(compile(checked_script(VALIDATOR, data), VALIDATOR, "exec"), namespace)
    return namespace["validate_policy"]


def read_policy(data):
    validate_policy = bundled_validator(read_file(PUBLIC / VALIDATOR))
    policy = json.loads(data.decode("utf-8-sig"), object_pairs_hook=unique_fields,
                        parse_float=decimal_weight, parse_constant=invalid_constant)
    validate_policy(policy)
    # Also satisfy the desktop's integer schema and explicit score-source constraints.
    if (type(policy["schema_version"]) is not int or len(data) > 256 * 1024
            or any(not item["label_zh"].isprintable() for item in policy["foundation"] + policy["composite"])
            or any("score_source" in item and item["score_source"] != "verified_contribution"
                   for item in policy["composite"])):
        raise ValueError()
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
    # Extra directory instructions can shadow the reviewed public AGENTS.md.
    for directory in PACKAGE_DIRS:
        parent = checked_path(public / directory, directory=True)
        for name in ("AGENTS.override.md", "AGENTS.md"):
            relative = directory / name
            if relative.as_posix() == "AGENTS.md":
                continue
            try:
                (parent / name).lstat()
            except FileNotFoundError:
                continue
            raise InvalidEntry(relative.as_posix())
    for name in sorted(PACKAGE, key=lambda entry: entry == POLICY):
        try:
            if source is not None and name in FILES and sha256(read_file(source / name)).hexdigest() != pairs[name][0]:
                raise ValueError()
            if sha256(read_file(public / name)).hexdigest() != pairs[name][1]:
                raise ValueError()
        except INVALID:
            raise InvalidEntry(name) from None


def scan(source, public):
    pairs = {}
    candidate, changes = None, ()
    for name in PACKAGE:
        try:
            bundled = read_file(public / name)
            check_public_file(name, bundled)
            pairs[name] = [None, sha256(bundled).hexdigest()]
            if source is not None and name in FILES:
                upstream = read_file(source / name)
                pairs[name][0] = sha256(upstream).hexdigest()
                if name == POLICY:
                    candidate, changes = weight_update(upstream, bundled)
            elif name == POLICY:
                read_policy(bundled)
        except INVALID:
            raise InvalidEntry(name) from None
    verify(source, public, pairs)
    return pairs, candidate, changes


def check_package(public):
    """Check a standalone release tree without consulting an upstream checkout."""
    scan(None, public)
    check_release_files(public)


def read_baseline(path, source, public):
    path = checked_path(path)
    if path.is_relative_to(source) or path.is_relative_to(public):
        raise ValueError()
    pairs = json.loads(read_file(path).decode("utf-8-sig"), object_pairs_hook=unique_fields)
    if not isinstance(pairs, dict) or pairs.keys() != set(PACKAGE):
        raise ValueError()
    for name, pair in pairs.items():
        if not isinstance(pair, list) or len(pair) != 2:
            raise ValueError()
        if name in PUBLIC_ONLY and pair[0] is not None:
            raise ValueError()
        if not all(isinstance(value, str) and re.fullmatch("[a-f0-9]{64}", value)
                   for value in (pair[1:] if name in PUBLIC_ONLY else pair)):
            raise ValueError()
    return pairs


def report(pairs, baseline):
    changed = False
    for name, pair in pairs.items():
        if baseline is None:
            status = "public-only" if name in PUBLIC_ONLY else "equal" if pair[0] == pair[1] else "different"
        else:
            status = "+".join(side for side, old, new in zip(("source", "public"), baseline[name], pair)
                              if old != new) or "reviewed"
        print(f"{status:14} {name}")
        changed |= status not in ("equal", "reviewed", "public-only")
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
    inputs = parser.add_mutually_exclusive_group(required=True)
    inputs.add_argument("--source", type=Path, help="read-only upstream checkout")
    inputs.add_argument("--check-package", action="store_true", help="validate just the public package for release")
    parser.add_argument("--public", type=Path, default=PUBLIC, help="existing standalone public package")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--snapshot", action="store_true", help="print fingerprint pairs for local review")
    mode.add_argument("--baseline", type=Path, help="compare with a reviewed snapshot outside both trees")
    mode.add_argument("--apply-weights", metavar="SHA256", help="apply only the exact numeric update reviewed")
    args = parser.parse_args(argv)
    try:
        public = checked_path(args.public, directory=True)
        if args.check_package:
            if args.snapshot or args.baseline or args.apply_weights is not None:
                raise ValueError()
            check_package(public)
            print(f"Checked {len(PACKAGE)} public files including both pinned tools and blank templates.")
            return 0
        source = checked_path(args.source, directory=True)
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
