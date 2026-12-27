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


def public_fixture(public):
    # Standalone package metadata and reviewed executable bytes only. No private checkout.
    for name in (*sync.PUBLIC_ONLY, *sync.SCRIPT_PINS):
        path = public / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes((sync.PUBLIC / name).read_bytes())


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
        public_fixture(self.public)
        for name in sync.SCRIPT_PINS:
            (self.source / name).write_bytes((self.public / name).read_bytes())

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
        self.assertFalse((self.public / "papers/private").exists())

    def test_baseline_distinguishes_both_directions_and_existing_adaptations(self):
        (self.source / GUIDE).write_text(PRIVATE, encoding="utf-8")
        self.invoke(expected=1)
        snapshot = self.invoke("--snapshot")
        self.baseline.write_text(snapshot, encoding="utf-8")
        self.invoke("--baseline", self.baseline)
        (self.source / GUIDE).write_text(PRIVATE + " revised", encoding="utf-8")
        (self.public / "docs/research/REVIEW_RUBRIC.md").write_bytes(b"adapted")
        report = self.invoke("--baseline", self.baseline, expected=1)
        self.assertEqual(snapshot, self.baseline.read_text(encoding="utf-8"))
        self.assertRegex(report, r"source\s+docs/research/TOPIC_REVIEW.md")
        self.assertRegex(report, r"public\s+docs/research/REVIEW_RUBRIC.md")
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
        self.assertEqual((self.public / script).read_bytes(), (sync.PUBLIC / script).read_bytes())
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

    def test_public_only_files_are_bound_to_baseline_and_weight_approval(self):
        token = self.preview()
        snapshot = self.invoke("--snapshot")
        self.baseline.write_text(snapshot, encoding="utf-8")
        pairs = json.loads(snapshot)
        self.assertEqual(set(sync.PUBLIC_ONLY), {name for name, pair in pairs.items() if pair[0] is None})
        original = (self.public / sync.POLICY).read_bytes()
        for name in ("MEMORY.md", sync.MANIFEST):
            with self.subTest(name=name):
                file = self.public / name
                before = file.read_bytes()
                file.write_bytes(before + b"\n")
                self.assertRegex(self.invoke("--baseline", self.baseline, expected=1), rf"public\s+{name}")
                self.invoke("--apply-weights", token, expected=2)
                self.assertEqual(original, (self.public / sync.POLICY).read_bytes())
                file.write_bytes(before)
        pairs[sync.MANIFEST][0] = "0" * 64
        self.baseline.write_text(json.dumps(pairs), encoding="utf-8")
        self.invoke("--baseline", self.baseline, expected=2)
        self.baseline.write_text(json.dumps({name: pairs[name] for name in sync.FILES}), encoding="utf-8")
        self.invoke("--baseline", self.baseline, expected=2)

    def test_check_package_needs_no_upstream_and_matches_desktop_execution_pins(self):
        java = sync.PUBLIC.parent / "src/main/java/com/xenoamess/cyan_potion/laevateinn"
        for name, source in ((sync.TOPICS, "topics/TopicReview.java"), (sync.VALIDATOR, "review/ReviewTool.java")):
            self.assertIn('"' + sync.SCRIPT_PINS[name] + '"', (java / source).read_text(encoding="utf-8"))
        with patch.object(sync, "read_file", wraps=sync.read_file) as reads, redirect_stdout(StringIO()):
            self.assertEqual(0, sync.main(["--check-package", "--public", str(self.public)]))
        self.assertTrue(all(args[0].is_relative_to(self.public) or args[0] == sync.PUBLIC / sync.VALIDATOR
                            for (args, _) in reads.call_args_list))
        for name in sync.PUBLIC_ONLY:
            with self.subTest(name=name):
                path = self.public / name
                before = path.read_bytes()
                path.unlink()
                self.assertIn(name, self.invoke("--snapshot", expected=2))
                path.write_bytes(before)

    def test_manifest_cannot_add_private_reads_or_disable_a_required_entry(self):
        path = self.public / sync.MANIFEST
        original = path.read_bytes()
        for change in (
            lambda m: m["common"].append("../" + PRIVATE),
            lambda m: m["common"].append(sync.AUTHOR_TEMPLATE),
            lambda m: m["steps"]["5"].remove(sync.POLICY),
            lambda m: m["steps"].pop("7"),
            lambda m: m["optional"].pop("publication_watch"),
            lambda m: m["sections"]["6"].update(use="仅核验", independent="自动修订并复核至通过"),
        ):
            manifest = json.loads(original)
            change(manifest)
            path.write_text(json.dumps(manifest), encoding="utf-8")
            with patch.object(sync, "read_file", wraps=sync.read_file) as reads:
                self.assertIn(sync.MANIFEST, self.invoke("--snapshot", expected=2))
                reads.assert_called_once_with(path)

    def test_moving_a_draw_input_to_another_step_cannot_pass_release_or_baseline_checks(self):
        path = self.public / sync.MANIFEST
        original = path.read_bytes()
        for name in (GUIDE, "docs/research/TOPIC_SELECTION.md", "docs/research/JOURNAL_POOL.md",
                     sync.TOPICS, *sync.INDEX_TEMPLATES):
            with self.subTest(name=name):
                manifest = json.loads(original)
                steps = manifest["steps"]
                steps["0"].remove(name)
                if name not in steps["2"]:
                    steps["2"].append(name)
                path.write_text(json.dumps(manifest), encoding="utf-8")
                with redirect_stderr(StringIO()) as error, redirect_stdout(StringIO()):
                    self.assertEqual(2, sync.main(["--check-package", "--public", str(self.public)]))
                self.assertIn(sync.MANIFEST, error.getvalue())
                self.assertIn(sync.MANIFEST, self.invoke("--snapshot", expected=2))

    def test_a_complete_inventory_does_not_replace_required_task_inputs(self):
        path = self.public / sync.MANIFEST
        original = path.read_bytes()
        for group, name in (
            ("common", "docs/paper_lessons_learned/paper_checklist.md"),
            ("1", "docs/research/Research_Storage.md"),
            ("2", "docs/research/JOURNAL_POOL.md"),
            ("3", "docs/research/REVIEW_RUBRIC.md"),
            ("4", "docs/research/PALOMAR_RELEASE_GUIDE.md"),
            ("5", "docs/research/ITERATION_PROTOCOL.md"),
            ("7", "docs/research/ITERATION_PROTOCOL.md"),
            ("publication_watch", "docs/research/LITERATURE_MONITORING.md"),
            ("reproduction", "docs/research/PALOMAR_RELEASE_GUIDE.md"),
            ("journal_delivery", "docs/research/JOURNAL_POOL.md"),
            ("zenodo_preprint", "docs/research/REFERENCE_AUDIT.md"),
        ):
            with self.subTest(group=group, name=name):
                manifest = json.loads(original)
                entry = manifest if group == "common" else manifest["steps" if group.isdigit() else "optional"]
                entry[group].remove(name)
                entry[group].append(GUIDE)
                manifest["optional"]["extra"] = [name]
                path.write_text(json.dumps(manifest), encoding="utf-8")
                with redirect_stderr(StringIO()) as error, redirect_stdout(StringIO()):
                    self.assertEqual(2, sync.main(["--check-package", "--public", str(self.public)]))
                self.assertIn(sync.MANIFEST, error.getvalue())
                self.assertIn(sync.MANIFEST, self.invoke("--snapshot", expected=2))

        manifest = json.loads(original)
        manifest["steps"]["4"].append(GUIDE)
        manifest["optional"]["extra"] = [GUIDE]
        path.write_text(json.dumps(manifest), encoding="utf-8")
        with redirect_stdout(StringIO()):
            self.assertEqual(0, sync.main(["--check-package", "--public", str(self.public)]))

    def test_release_stops_at_unknown_files_without_reading_contents_or_printing_names(self):
        for name in (PRIVATE + ".md", "papers/" + PRIVATE, "docs/research/AUTHOR_PROFILE.md"):
            with self.subTest(name=name):
                path = self.public / name
                path.write_bytes(PRIVATE.encode())
                output = StringIO()
                with patch.object(sync, "read_file", wraps=sync.read_file) as reads, \
                        redirect_stdout(output), redirect_stderr(output):
                    self.assertEqual(2, sync.main(["--check-package", "--public", str(self.public)]))
                self.assertNotIn(PRIVATE, output.getvalue())
                self.assertNotIn(str(self.root), output.getvalue())
                self.assertNotIn(path, {args[0] for (args, _) in reads.call_args_list})
                path.unlink()

    def test_unreviewed_directory_instructions_cannot_reuse_approval(self):
        token = self.preview()
        before = (self.public / sync.POLICY).read_bytes()
        for name in ("AGENTS.override.md", "docs/AGENTS.md", "docs/research/AGENTS.override.md"):
            with self.subTest(name=name):
                path = self.public / name
                path.write_bytes(PRIVATE.encode())
                self.assertIn(name, self.invoke("--apply-weights", token, expected=2))
                self.assertEqual(before, (self.public / sync.POLICY).read_bytes())
                path.unlink()

    def test_personal_defaults_history_and_pasted_identifiers_block_packaging(self):
        card = json.loads((self.public / sync.AUTHOR_TEMPLATE).read_bytes())
        card["byline"]["title"] = PRIVATE
        for name, addition in (
            (sync.AUTHOR_TEMPLATE, json.dumps(card)),
            ("MEMORY.md", PRIVATE + "＠example.invalid"),
            ("AGENTS.md", "api\u200b_key = " + PRIVATE),
            (GUIDE, "\\author{" + PRIVATE + "}"),
            *((name, "\n| " + PRIVATE + " |\n") for name in sync.INDEX_TEMPLATES),
        ):
            with self.subTest(name=name):
                path = self.public / name
                before = path.read_bytes()
                path.write_bytes((b"" if name == sync.AUTHOR_TEMPLATE else before) + addition.encode())
                self.assertIn(name, self.invoke("--snapshot", expected=2))
                path.write_bytes(before)

    def test_untrusted_tool_is_never_executed_even_if_bundled_validator_changes(self):
        changed = b"raise AssertionError('do not execute changed code')"
        for name in sync.SCRIPT_PINS:
            path = self.public / name
            original = path.read_bytes()
            path.write_bytes(changed)
            self.assertIn(name, self.invoke("--snapshot", expected=2))
            path.write_bytes(original)
        with patch.object(sync, "PUBLIC", self.source):
            (self.source / sync.VALIDATOR).write_bytes(changed)
            self.assertIn(sync.POLICY, self.invoke("--snapshot", expected=2))

    def test_python_only_policy_variants_rejected_before_desktop_use(self):
        for change in (lambda p: p.update(schema_version=2.0),
                       lambda p: p.update(extra=float("nan")),
                       lambda p: p["foundation"][0].update(label_zh="a\nb"),
                       lambda p: p["composite"][0].update(score_source="foundation")):
            policy = json.loads((self.public / sync.POLICY).read_bytes())
            change(policy)
            (self.source / sync.POLICY).write_text(json.dumps(policy), encoding="utf-8")
            self.assertIn(sync.POLICY, self.invoke("--snapshot", expected=2))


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
        public_fixture(self.public)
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
