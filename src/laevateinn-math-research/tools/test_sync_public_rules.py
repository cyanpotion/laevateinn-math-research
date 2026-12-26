"""All mutable inputs live in synthetic, independent temporary checkouts."""

from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import sync_public_rules as sync


PRIVATE = "SYNTHETIC-PRIVATE-RESEARCH"
GUIDE = "docs/research/TOPIC_REVIEW.md"


class SyncRulesTest(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.source = self.root / PRIVATE
        self.public = self.root / "public"
        self.baseline = self.root / "reviewed.json"
        self.policy = json.loads((sync.PUBLIC / sync.POLICY).read_text(encoding="utf-8"))
        for tree in (self.source, self.public):
            for name in sync.FILES:
                path = tree / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b"synthetic rule")
            (tree / sync.POLICY).write_text(json.dumps(self.policy), encoding="utf-8")

    def invoke(self, *options, expected=0):
        args = ["--source", str(self.source), "--public", str(self.public), *map(str, options)]
        out = StringIO()
        with redirect_stdout(out), redirect_stderr(out):
            result = sync.main(args)
        self.assertNotIn(PRIVATE, out.getvalue())
        self.assertNotIn(str(self.root), out.getvalue())
        self.assertEqual(expected, result, out.getvalue())
        return out.getvalue()

    def change_weights(self):
        weights = self.policy["composite"][2]["weights"]
        weights.update(novelty=50.1, depth=49.9)
        (self.source / sync.POLICY).write_text(json.dumps(self.policy), encoding="utf-8")

    def preview(self):
        self.change_weights()
        report = self.invoke(expected=1)
        self.assertIn("contribution.novelty  55 -> 50.1", report)
        return report.split("--apply-weights ")[1].strip()

    def test_paths_are_fixed_even_with_upstream_instructions_and_new_projects(self):
        for name in ("rules.json", "AGENTS.md", "MEMORY.md", "papers/INDEX.md",
                     "docs/research/Research_Scouting_Index.md", "docs/research/AUTHOR_PROFILE.md",
                     "docs/research/acknowledgments.tex", "templates/author-card.example.json",
                     "papers/private/manuscript.tex", "docs/research/scouting/secret/candidates.tsv"):
            path = self.source / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(json.dumps({"common": ["../" + PRIVATE]}), encoding="utf-8")
        with patch.object(sync, "read_file", wraps=sync.read_file) as reads:
            self.invoke()
            paths = {args[0].relative_to(self.source).as_posix() for (args, _) in reads.call_args_list
                     if args[0].is_relative_to(self.source)}
        self.assertEqual(paths, set(sync.FILES))
        self.assertFalse(any("papers/" in name or "AUTHOR" in name or "Index" in name for name in paths))
        self.assertFalse((self.public / "papers").exists())

    def test_baseline_distinguishes_both_directions_and_existing_adaptations(self):
        (self.source / GUIDE).write_text(PRIVATE, encoding="utf-8")
        self.invoke(expected=1)
        snapshot = self.invoke("--snapshot")
        self.baseline.write_text(snapshot, encoding="utf-8")
        self.invoke("--baseline", self.baseline)
        (self.source / GUIDE).write_text(PRIVATE + " revised", encoding="utf-8")
        (self.public / "analysis/review_topics.py").write_bytes(b"adapted")
        report = self.invoke("--baseline", self.baseline, expected=1)
        self.assertEqual(snapshot, self.baseline.read_text(encoding="utf-8"))
        self.assertRegex(report, r"source\s+docs/research/TOPIC_REVIEW.md")
        self.assertRegex(report, r"public\s+analysis/review_topics.py")
        (self.public / GUIDE).write_bytes(b"another adaptation")
        self.assertIn("source+public", self.invoke("--baseline", self.baseline, expected=1))

    def test_explicit_apply_changes_only_public_weights(self):
        (self.source / GUIDE).write_text(PRIVATE, encoding="utf-8")
        script = "analysis/review_topics.py"
        (self.source / script).write_text(f"raise RuntimeError('{PRIVATE}')", encoding="utf-8")
        original = (self.public / sync.POLICY).read_bytes()
        token = self.preview()
        self.assertEqual(original, (self.public / sync.POLICY).read_bytes())
        source_files = {name: (self.source / name).read_bytes() for name in sync.FILES}
        self.invoke("--apply-weights", token)
        self.assertEqual(json.loads((self.public / sync.POLICY).read_bytes()), self.policy)
        self.assertEqual(source_files, {name: (self.source / name).read_bytes() for name in sync.FILES})
        self.assertEqual((self.public / GUIDE).read_bytes(), b"synthetic rule")
        self.assertEqual((self.public / script).read_bytes(), b"synthetic rule")
        self.invoke("--apply-weights", token, expected=2)

    def test_never_transfer_extra_private_fields_or_text_inside_the_policy(self):
        original = (self.public / sync.POLICY).read_bytes()
        for field in ("description_zh", "author", "paper_titles"):
            with self.subTest(field=field):
                self.policy = json.loads(original)
                self.policy["foundation"][0][field] = PRIVATE
                self.change_weights()
                self.assertNotIn("--apply-weights", self.invoke(expected=1))
                self.invoke("--apply-weights", "no", expected=2)
                self.assertEqual(original, (self.public / sync.POLICY).read_bytes())

    def test_reject_stale_or_forged_approval(self):
        original = (self.public / sync.POLICY).read_bytes()
        token = self.preview()
        self.invoke("--apply-weights", "wrong", expected=2)
        (self.source / GUIDE).write_text(PRIVATE, encoding="utf-8")
        self.invoke("--apply-weights", token, expected=2)
        token = self.preview()
        (self.public / GUIDE).write_bytes(b"new public revision")
        self.invoke("--apply-weights", token, expected=2)
        self.assertEqual(original, (self.public / sync.POLICY).read_bytes())

    def test_no_staged_file_or_target_change_after_replace_failure(self):
        token = self.preview()
        path = self.public / sync.POLICY
        before = path.read_bytes()
        names = set(path.parent.iterdir())
        with patch.object(sync.os, "replace", side_effect=OSError(PRIVATE)):
            self.invoke("--apply-weights", token, expected=2)
        self.assertEqual(path.read_bytes(), before)
        self.assertEqual(set(path.parent.iterdir()), names)

    def test_reject_invalid_policy_and_baseline_without_echoing_parser_errors(self):
        snapshot = json.loads(self.invoke("--snapshot"))
        snapshot[PRIVATE] = ["invalid"]
        self.baseline.write_text(json.dumps(snapshot), encoding="utf-8")
        self.invoke("--baseline", self.baseline, expected=2)
        self.invoke("--baseline", self.source / GUIDE, expected=2)
        for bad in (PRIVATE, '{"key":1,"key":2}', json.dumps(self.policy).replace('"novelty": 55', '"novelty": 0'),
                    json.dumps(self.policy).replace("verified_contribution", PRIVATE)):
            (self.source / sync.POLICY).write_text(bad, encoding="utf-8")
            self.assertIn(sync.POLICY, self.invoke("--snapshot", expected=2))

    def test_reject_overlapping_roots_traversal_missing_and_oversize_files(self):
        self.invoke("--public", self.source, expected=2)
        self.invoke("--public", self.source / "analysis", expected=2)
        self.invoke("--source", self.source / "analysis" / "..", expected=2)
        path = self.source / GUIDE
        path.unlink()
        self.assertIn(GUIDE, self.invoke(expected=2))
        path.write_bytes(b"x" * (sync.MAX_BYTES + 1))
        self.assertIn(GUIDE, self.invoke(expected=2))

    def test_reject_hard_links_in_either_tree(self):
        secret = self.root / "private.txt"
        secret.write_bytes(PRIVATE.encode())
        for tree in (self.public, self.source):
            path = tree / GUIDE
            path.unlink()
            os.link(secret, path)
            self.assertIn(GUIDE, self.invoke(expected=2))
            path.unlink()
            path.write_bytes(b"safe")

    def test_reject_directory_links(self):
        path = self.source / "analysis"
        real = self.root / "private"
        path.rename(real)
        try:
            path.symlink_to(real, target_is_directory=True)
        except OSError:
            if os.name != "nt":
                raise
            import _winapi
            _winapi.CreateJunction(str(real), str(path))
        self.invoke(expected=2)


class SyncConcurrencyTest(unittest.TestCase):
    """Exercise disk races independently of the real bundled policy or validator."""

    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.source = self.root / PRIVATE
        self.other = self.root / "second-source"
        self.public = self.root / "synthetic-public"
        self.target = self.public / sync.POLICY
        for tree, amount in ((self.source, 40), (self.other, 35), (self.public, 55)):
            for name in sync.FILES:
                path = tree / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b"synthetic")
            policy = {"composite": [{"key": "score", "weights": {"x": amount, "y": 100 - amount}}]}
            (tree / sync.POLICY).write_text(json.dumps(policy), encoding="utf-8")
        self.original = self.target.read_bytes()
        self.names = set(self.target.parent.iterdir())
        self.enterContext(patch.object(sync, "read_policy", json.loads))

    def invoke(self, *options):
        out = StringIO()
        with redirect_stdout(out), redirect_stderr(out):
            code = sync.main(["--source", str(self.source), "--public", str(self.public), *options])
        self.assertNotIn(PRIVATE, out.getvalue())
        self.assertNotIn(str(self.root), out.getvalue())
        return code, out.getvalue()

    def test_snapshot_never_approves_a_mixture_of_two_revisions(self):
        read = sync.read_file
        for root in (self.source, self.public):
            with self.subTest(upstream=root == self.source):
                def edit_during_scan(path):
                    value = read(path)
                    if path == root / GUIDE:
                        (root / sync.FILES[0]).write_bytes(b"revised first")
                        (root / sync.FILES[-1]).write_bytes(b"revised last")
                    return value

                with patch.object(sync, "read_file", side_effect=edit_during_scan):
                    code, text = self.invoke("--snapshot")
                self.assertEqual(code, 2)
                self.assertNotIn("--apply-weights", text)
                self.assertNotIn("revised", text)
                self.assertEqual(self.target.read_bytes(), self.original)

    def test_drift_during_staging_never_overwrites_local_edits(self):
        read = sync.read_file
        for changed in (self.source / GUIDE, self.target):
            with self.subTest(upstream=changed != self.target):
                self.target.write_bytes(self.original)
                code, preview = self.invoke()
                self.assertEqual(code, 1)
                token = preview.split("--apply-weights ")[1].strip()
                replacement = json.dumps({"private": PRIVATE}).encode()

                def edit_during_staging(path):
                    value = read(path)
                    if path.parent == self.target.parent and path not in self.names:
                        changed.write_bytes(replacement)
                    return value

                with patch.object(sync, "read_file", side_effect=edit_during_staging):
                    code, _ = self.invoke("--apply-weights", token)
                self.assertEqual(code, 2)
                self.assertEqual(changed.read_bytes(), replacement)
                if changed != self.target:
                    self.assertEqual(self.target.read_bytes(), self.original)
                self.assertEqual(set(self.target.parent.iterdir()), self.names)

    def test_different_approved_sources_cannot_publish_against_the_same_base(self):
        from concurrent.futures import ThreadPoolExecutor
        from threading import Event
        first, candidate, _ = sync.scan(self.source, self.public)
        second, other, _ = sync.scan(self.other, self.public)
        ready, finish = Event(), Event()
        replace = sync.os.replace

        def hold_first(temp, target):
            if not ready.is_set():
                ready.set()
                self.assertTrue(finish.wait(10))
            replace(temp, target)

        with patch.object(sync.os, "replace", side_effect=hold_first), ThreadPoolExecutor(1) as worker:
            pending = worker.submit(sync.apply_weights, self.source, self.public, candidate, first)
            try:
                self.assertTrue(ready.wait(10))
                self.assertEqual(sync.scan(self.source, self.public)[0], first)
                self.assertEqual(self.target.read_bytes(), self.original)
                with self.assertRaises((ValueError, OSError, sync.InvalidEntry)):
                    sync.apply_weights(self.other, self.public, other, second)
            finally:
                finish.set()
            pending.result(timeout=10)
        self.assertEqual(self.target.read_bytes(), candidate)
        self.assertIsNone(sync.scan(self.source, self.public)[1])
        self.assertEqual(set(self.target.parent.iterdir()), self.names)

    def test_bad_policy_shape_does_not_echo_untrusted_keys(self):
        self.target.write_text(json.dumps({"composite": [{"key": PRIVATE, "weights": {"x": 1}}]}),
                               encoding="utf-8")
        code, output = self.invoke("--snapshot")
        self.assertEqual(code, 2)
        self.assertIn(sync.POLICY, output)

    def test_existing_writer_lock_is_not_removed_on_failure(self):
        _, preview = self.invoke()
        token = preview.split("--apply-weights ")[1].strip()
        lock = self.target.with_name(".sync-public-rules.lock")
        lock.mkdir()
        code, output = self.invoke("--apply-weights", token)
        self.assertEqual(code, 2)
        self.assertIn("locked", output)
        self.assertTrue(lock.is_dir())
        self.assertEqual(self.target.read_bytes(), self.original)

    def test_forged_candidate_does_not_reach_staging(self):
        pairs, _, _ = sync.scan(self.source, self.public)
        with patch.object(sync, "NamedTemporaryFile", wraps=sync.NamedTemporaryFile) as stage:
            with self.assertRaises((ValueError, sync.InvalidEntry)):
                sync.apply_weights(self.source, self.public, PRIVATE.encode(), pairs)
            stage.assert_not_called()
        self.assertEqual(self.target.read_bytes(), self.original)


if __name__ == "__main__":
    unittest.main()
