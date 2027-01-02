"""Resumable release station. Plan by default. Every public action requires an explicit phase."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import build_release as builder
import bulletin
import distribution as channels
import release_notes as notes

ROOT = HERE.parent
BASE = Path("Z:/cyan_potion") if os.name == "nt" and Path("Z:/").is_dir() else ROOT / "target"
REPO = notes.PROJECT


def output(*args):
    return subprocess.check_output(args, cwd=ROOT, encoding="utf8").strip()


def gh(*args):
    return output("gh", *args)


def gh_json(*args):
    return json.loads(gh(*args))


def api(path):
    return gh_json("api", f"repos/{REPO}/{path}")


def save(path, data):
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, indent=2) + "\n", "utf8", newline="\n")
    tmp.replace(path)


def wait_for_run(run_id, sha):
    while True:
        run = api(f"actions/runs/{run_id}")
        if run["head_sha"] != sha or run["head_branch"] != "master":
            raise ValueError("Unexpected workflow branch or commit")
        if run["status"] == "completed":
            if run["conclusion"] != "success":
                raise RuntimeError("Check " + run["html_url"])
            return run["html_url"]
        time.sleep(30)


def dispatch(tag, report=None):
    ref = api("commits/master")["sha"]
    args = ["workflow", "run", "release.yml", "--ref", "master", "-f", "tag=" + tag]
    if report:
        args.extend(["-f", "channels=" + json.dumps(report, separators=(",", ":"))])
    result = gh(*args)
    match = re.search(r"/actions/runs/(\d+)", result)
    if not match:
        raise RuntimeError("Check the dispatched run in GitHub Actions. Update gh to return the run URL.")
    print("Workflow", match[0], flush=True)
    return wait_for_run(int(match[1]), ref)


def missing_assets(folder, assets):
    files = {p.name: p for p in folder.iterdir() if p.is_file()}
    for item in assets:
        path = files.pop(item["name"], None)
        if (not path or item["state"] != "uploaded" or item["size"] != path.stat().st_size
                or item["digest"] != "sha256:" + channels.sha(path)):
            raise ValueError("Unexpected, incomplete or changed draft asset: " + item["name"])
    return list(files.values())


def check_stage(root, tag, commit):
    stage = json.loads((root / "depots/stage.json").read_text("utf8"))
    if (stage.get("tag"), stage.get("commit")) != (tag, commit):
        raise ValueError("Staging folder belongs to another release")
    downloads = root / "downloads"
    builder.verifier().verify_files(downloads)
    if stage["archives"] != channels.inventory(downloads):
        raise ValueError("Inconsistent platform archives")
    for key in channels.FILES:
        if channels.sha(root / "depots" / (key + ".zip")) != stage["steam_zips"][key]:
            raise ValueError("Changed Steam depot: " + key)
    return stage


def snapshot(tag, downloads):
    release = gh_json("release", "view", tag, "--json", "isDraft,databaseId,assets,tagName")
    if not release["isDraft"] or release["tagName"] != tag or missing_assets(downloads, release["assets"]):
        raise ValueError("Incomplete or already published release")
    return [release["databaseId"], sorted(a["id"] for a in release["assets"])]


def draft(folder, tag, commit, title):
    runs = api(f"actions/workflows/build.yml/runs?head_sha={commit}&branch=master&event=push")["workflow_runs"]
    if not runs:
        raise RuntimeError("No push build for this commit on master")
    ci = wait_for_run(runs[0]["id"], commit)
    downloads = folder / "downloads"
    builder.verifier().verify(downloads, commit)
    if api("commits/master")["sha"] != commit and api("commits/" + tag)["sha"] != commit:
        raise ValueError("Remote master changed before tagging. Review the new commit.")
    if not output("git", "tag", "--list", tag):
        if output("git", "ls-remote", "--tags", "origin", "refs/tags/" + tag):
            builder.run("git", "fetch", "origin", "tag", tag)
        else:
            builder.run("git", "tag", "-a", tag, commit, "-m", title)
    if output("git", "rev-parse", tag + "^{commit}") != commit:
        raise ValueError("Existing tag points to a different commit")
    builder.run("git", "push", "origin", "refs/tags/" + tag)
    if api("commits/" + tag)["sha"] != commit:
        raise ValueError("Remote tag changed")
    known = gh_json("release", "list", "--limit", "100", "--json", "tagName,isDraft")
    current = next((x for x in known if x["tagName"] == tag), None)
    if current and not current["isDraft"]:
        raise ValueError("Already released. Use verify.")
    args = ["release", "edit" if current else "create", tag, "--title", title,
            "--notes-file", folder / "notes/github.md"]
    if not current:
        args += ["--verify-tag", "--draft"]
    gh(*args)
    assets = gh_json("release", "view", tag, "--json", "assets")["assets"]
    pending = missing_assets(downloads, assets)
    if pending:
        gh("release", "upload", tag, *pending)
    state = dict(tag=tag, commit=commit, ci=ci, assets=snapshot(tag, downloads))
    state["draft"] = dispatch(tag)
    if state["assets"] != snapshot(tag, downloads):
        raise RuntimeError("Draft changed during verification")
    save(folder / "verified.json", state)


def assert_draft(folder, tag, commit):
    state = json.loads((folder / "verified.json").read_text("utf8"))
    if ((state["tag"], state["commit"]) != (tag, commit) or api("commits/" + tag)["sha"] != commit
            or state["assets"] != snapshot(tag, folder / "downloads")):
        raise ValueError("Reverify the draft")
    return state


def butler_head(butler, channel):
    raw = output(butler, "status", channels.ITCH_PROJECT + ":" + channel, "--json", "--context-timeout=60")
    values = [e["value"] for e in map(json.loads, raw.splitlines()) if e.get("type") == "result"]
    if len(values) != 1 or values[0]["target"] != channels.ITCH_PROJECT:
        raise ValueError("Unexpected target in Butler status")
    rows = [c for c in values[0]["channels"] if c["name"] == channel]
    if len(rows) != 1:
        raise ValueError("Check the existing Butler channel " + channel)
    return rows[0]["head"]


def push_needed(head, version):
    current = head["userVersion"]
    if not re.fullmatch(notes.SEMVER, current) or head["state"] in ("failed", "cancelled"):
        raise ValueError("Check previous Butler build")
    if current == version:
        return False
    if tuple(map(int, current.split("."))) > tuple(map(int, version.split("."))):
        raise ValueError("Refusing to downgrade a public channel")
    if head["state"] != "completed":
        raise ValueError("Another build is still processing")
    return True


def distribute(folder, tag, commit, stage, butler):
    assert_draft(folder, tag, commit)
    downloads = folder / "downloads"
    version = tag[1:]
    heads = {p: butler_head(butler, c) for p, c in channels.CHANNELS.items()}
    todo = [p for p, head in heads.items() if push_needed(head, version)]
    if todo:
        builder.verifier().verify(downloads, commit)
        channels.push_itch(downloads, tag, butler, todo)
    for channel in channels.CHANNELS.values():
        deadline = time.monotonic() + 1800
        while True:
            head = butler_head(butler, channel)
            if head["state"] == "completed" and head["userVersion"] == version:
                break
            if head["state"] in ("failed", "cancelled") or time.monotonic() >= deadline:
                raise RuntimeError("Check Butler channel " + channel)
            time.sleep(15)
    with tempfile.TemporaryDirectory() as scratch:
        channels.record_butler(downloads, Path(scratch) / "public", butler, stage, fetch=True)
    save(folder / "depots/stage.json", stage)


def check_itch_heads(stage, butler, tag):
    for platform, row in channels.current_builds(butler, tag[1:]).items():
        if any(row[k] != stage["butler"][platform][k] for k in row):
            raise ValueError("Recheck the live itch.io build")


def verify_public(folder, tag, commit, stage, butler):
    latest = api("releases/latest")
    if (latest["tag_name"] != tag or api("commits/" + tag)["sha"] != commit
            or missing_assets(folder / "downloads", latest["assets"])):
        raise RuntimeError("Published files or tag do not match")
    entry = notes.load(tag, commit)[1]
    expected = notes.render(tag[1:], entry)["github.md"].strip()
    if (latest["body"].replace("\r\n", "\n").strip() != expected
            or latest["name"] != notes.localized(entry, "en").splitlines()[0][3:]):
        raise RuntimeError("Published changelog differs")
    check_itch_heads(stage, butler, tag)

    def check(platform):
        name = channels.FILES[platform]
        url = f"https://github.com/{REPO}/releases/download/{tag}/{name}"
        size = (folder / "downloads" / name).stat().st_size
        if channels.anonymous_download(name, lambda: url, expected_size=size) != stage["archives"][platform]:
            raise ValueError("Public archive digest mismatch: " + name)

    channels.check_platforms(check)
    save(folder / "public.json", {"url": latest["html_url"], "published": latest["published_at"],
                                  "receipt": stage})


def steam_app():
    pages = gh_json("api", f"repos/{REPO}/actions/variables?per_page=100", "--paginate", "--slurp")
    values = [v for page in pages for v in page["variables"]]
    if not pages or len(values) != pages[0]["total_count"]:
        raise ValueError("Incomplete release settings")
    app = channels.release_app(next((r["value"] for r in values if r["name"] == "STEAM_RELEASE_APP_ID"), None))
    print("Steam:", "public release required for " + app if app else "depots staged only", flush=True)
    return app


def release_commit(phase, tag, head):
    # A release-policy change can reach master after a verified game tag was cut.
    if phase in ("prepare", "plan"):
        return head
    if phase == "draft" and not output("git", "tag", "--list", tag):
        return head
    commit = output("git", "rev-parse", tag + "^{commit}")
    if commit != head:
        subprocess.run(["git", "merge-base", "--is-ancestor", commit, head], cwd=ROOT, check=True)
    return commit


def publish(folder, tag, commit, stage, butler, itch, steam):
    state = assert_draft(folder, tag, commit)
    app = steam_app()
    entry = notes.load(tag, commit)[1]
    stage["steam_delivery"] = "public" if app else "staged"
    stage["announcements"] = dict(version=tag[1:], sha256=notes.digest(entry), itch=itch, steam=steam)
    notes.verify_announcements(stage, app, tag[1:], entry)
    downloads = folder / "downloads"
    channels.reconcile(stage, tag, commit, stage["archives"], app, downloads)
    check_itch_heads(stage, butler, tag)
    save(folder / "depots/stage.json", stage)
    state["published"] = dispatch(tag, stage)
    save(folder / "verified.json", state)
    verify_public(folder, tag, commit, stage, butler)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", nargs="?", default="plan",
                        choices=["plan", "prepare", "draft", "distribute", "publish", "verify"])
    parser.add_argument("--tag", required=True)
    parser.add_argument("--base", type=Path, default=BASE)
    parser.add_argument("--butler", default=os.getenv("BUTLER_PATH", "butler"))
    parser.add_argument("--devlog", default="")
    parser.add_argument("--steam-news", default="")
    args = parser.parse_args()
    tag = args.tag
    version, entry = notes.load(tag)
    head = output("git", "rev-parse", "HEAD")
    commit = release_commit(args.phase, tag, head)
    previous = list(notes.parse(notes.read("CHANGELOG.md")))[1]
    base = args.base.resolve()
    folder = base / "releases" / ("Laevateinn-" + version)
    prior = folder.parent / ("Laevateinn-" + previous) / "downloads"
    print(tag, commit, "previous", previous, "folder", folder, flush=True)
    if args.phase == "plan":
        print("Seal both editions of Notes from the Study before freezing the release commit: python scripts/bulletin.py seal")
        print("prepare (offline checks and draft) -> distribute (public Butler) -> publish (announcements required)")
        return
    if (output("git", "branch", "--show-current") != "master" or output("git", "status", "--porcelain")
            or output("git", "rev-parse", "origin/master") != head):
        raise ValueError("Use a clean, pushed master checkout")
    if notes.load(tag, commit) != (version, entry):
        raise ValueError("Working tree and commit disagree")
    # v0.3.0 had already shipped when the first retrospective was compiled.
    if args.phase != "verify" or version != "0.3.0":
        bulletin.check(version, entry, commit, local=True)
    if gh("repo", "view", "--json", "nameWithOwner", "--jq", ".nameWithOwner").lower() != REPO:
        raise ValueError("Wrong GitHub project")
    if output("git", "submodule", "status").startswith(("+", "-", "U")):
        raise ValueError("Initialize the pinned engine checkout")
    if args.phase in ("prepare", "draft") and any(r["tagName"] == tag and not r["isDraft"]
            for r in gh_json("release", "list", "--limit", "100", "--json", "tagName,isDraft")):
        raise ValueError("Already published. Use verify.")
    folder.mkdir(parents=True, exist_ok=True)
    scratch = base / "tmp" / ("lm-release-" + version)
    scratch.mkdir(parents=True, exist_ok=True)
    for key in ("TEMP", "TMPDIR", "TMP"):
        os.environ[key] = str(scratch)
    tempfile.tempdir = str(scratch)
    os.environ.update(GH_CACHE_DIR=str(scratch / "gh"), JAVA_TOOL_OPTIONS=f'"-Djava.io.tmpdir={scratch}"')
    if args.phase == "prepare":
        builder.prepare(folder, prior, base / "runtimes/laevateinn-release", tag, commit)
    stage = check_stage(folder, tag, commit)
    if args.phase in ("prepare", "draft"):
        for name, text in notes.render(version, entry).items():
            (folder / "notes").mkdir(exist_ok=True)
            (folder / "notes" / name).write_text(text, "utf8", newline="\n")
        draft(folder, tag, commit, notes.localized(entry, "en").splitlines()[0][3:])
    elif args.phase == "distribute":
        steam_app()
        distribute(folder, tag, commit, stage, args.butler)
    elif args.phase == "publish":
        publish(folder, tag, commit, stage, args.butler, args.devlog, args.steam_news)
    else:
        verify_public(folder, tag, commit, stage, args.butler)
    print(tag, args.phase, "OK", flush=True)


if __name__ == "__main__":
    main()
