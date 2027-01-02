"""Exercise source selection and release binding using two tiny, local Git repositories."""
import hashlib
from io import BytesIO
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile, ZipInfo

sys.path.insert(0, str(Path(__file__).absolute().parent))
import game_sources as kit

OLD = b"game license"
NEW = (kit.ROOT / "LICENSE").read_bytes()
NOTICE = (kit.ROOT / kit.NOTICE).read_bytes()


def pom(name):
    return (f'<project xmlns="http://maven.apache.org/POM/4.0.0"><licenses><license><name>{name}</name>'
            '</license></licenses><properties><module.license.directory>${project.basedir}/../..'
            '</module.license.directory></properties></project>').encode()


def game_jar(name="GPL-3.0-or-later", license_text=OLD, notice=None, client_id=None):
    result = BytesIO()
    with ZipFile(result, "w") as jar:
        for key, data in ((kit.JAR_POM, pom(name)), ("META-INF/LICENSE", license_text), ("META-INF/NOTICE", notice),
                          (kit.ITCH_CLIENT, client_id)):
            if data is not None:
                jar.writestr(ZipInfo(key), data)
    return result.getvalue()


def git(root, *args):
    return subprocess.check_output(["git", "-C", root, "-c", "user.name=Source Test",
                                    "-c", "user.email=source@example.invalid", *args]).decode().strip()


def save(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)


class GameSourcesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.dict(os.environ, GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1"))
        self.repo = self.tmp / "repo"
        self.engine = self.repo / kit.ENGINE
        self.java = f"{kit.GAME}/src/main/java"
        self.resources = f"{kit.GAME}/src/main/resources"
        self.characters = next(path for path in kit.GAME_FILES if path.endswith("/docs/characters"))
        self.enterContext(patch.multiple(kit, ROOT=self.repo,
                                         LEGACY_SHA256=hashlib.sha256(OLD).hexdigest(),
                                         GAME_FILES=("LICENSE", "mvnw", f"{kit.GAME}/pom.xml",
                                                     self.java, self.resources, self.characters),
                                         ENGINE_FILES=("LICENSE", "src/base/src/main/java")))
        self.engine.mkdir(parents=True)
        for root in (self.repo, self.engine):
            git(root, "init", "-q")
        save(self.engine / "LICENSE", b"engine license")
        save(self.engine / "src/base/src/main/java/Base.java", b"class Base {}")
        git(self.engine, "add", "LICENSE", "src")
        git(self.engine, "commit", "-qm", "engine")
        self.pin = git(self.engine, "rev-parse", "HEAD")
        save(self.repo / "LICENSE", OLD)
        save(self.repo / kit.GAME / "pom.xml", pom("GPL-3.0-or-later"))
        save(self.repo / self.resources / "log4j.properties", b"log settings")
        save(self.repo / self.characters / "README.md", b"[Combinatorics](CO.md)")
        save(self.repo / self.characters / "CO.md", b"character card")
        save(self.repo / "mvnw", b"wrapper")
        save(self.repo / self.java / "Game.java", b"class Game {}")
        save(self.repo / kit.GAME / "researches/paper.txt", b"private")
        save(self.repo / kit.GAME / "runtime/auth.json", b"private")
        save(self.repo / "src/other/Main.java", b"unrelated")
        git(self.repo, "add", "LICENSE", "src", "mvnw")
        git(self.repo, "update-index", "--chmod=+x", "mvnw")
        git(self.repo, "update-index", "--add", "--cacheinfo", f"160000,{self.pin},{kit.ENGINE}")
        git(self.repo, "commit", "-qm", "game")
        self.commit = git(self.repo, "rev-parse", "HEAD")
        self.note = self.tmp / "SOURCE-MATERIALS.md"
        self.note.write_text(f"游戏提交 {self.commit}，引擎提交 {self.pin}。\n", "utf-8")
        self.windows, self.linux = self.tmp / "windows", self.tmp / "linux"
        for root in (self.windows, self.linux):
            self.platform(root)
        self.output = self.tmp / kit.NAME
        self.args = self.commit, self.windows, self.linux, self.output

    def platform(self, root, engine=b"base", game=None):
        rows = []
        for name, data in (("app/laevateinn.jar", game or game_jar()), ("lib/base-1.jar", engine),
                           ("lib/engine-mcp-1.jar", b"mcp")):
            save(root / name, data)
            rows.append(f"{hashlib.sha256(data).hexdigest()}  {name}\n")
        (root / "SHA256SUMS").write_text("".join(rows), "ascii")

    def test_export_uses_committed_blobs_and_gitlink(self):
        kit.bundle(*self.args)
        save(self.repo / self.java / "Game.java", b"uncommitted")
        save(self.repo / self.java / "Local.java", b"untracked")
        save(self.repo / "LICENSE", NEW)
        save(self.repo / kit.NOTICE, NOTICE)
        save(self.engine / "LICENSE", b"newer engine")
        git(self.engine, "commit", "-qam", "advance engine HEAD")
        kit.verify(*self.args)
        with ZipFile(self.output) as z:
            self.assertEqual(z.read(f"{self.java}/Game.java"), b"class Game {}")
            self.assertEqual(z.read(f"{self.characters}/README.md"), b"[Combinatorics](CO.md)")
            self.assertEqual(z.read(f"{self.characters}/CO.md"), b"character card")
            self.assertEqual(z.read("LICENSE"), b"game license")
            self.assertEqual(z.read(f"{kit.ENGINE}/LICENSE"), b"engine license")
            self.assertEqual(z.getinfo("mvnw").external_attr >> 16, 0o100755)
            self.assertIn(self.pin, z.read("README.md").decode())
            self.assertNotIn(b"AGPL", z.read("README.md"))
            self.assertNotIn(kit.NOTICE, z.namelist())
            self.assertEqual(z.read("RUNTIME.sha256"), kit.runtime(self.windows))
            compile(z.read("verify_rebuild.py"), "verify_rebuild.py", "exec")
            self.assertFalse(any(key in name for name in z.namelist()
                                 for key in ("Local.java", "auth.json", "researches", "other/", ".git")))
        with self.assertRaises(FileExistsError):
            kit.bundle(*self.args)
        with self.output.open("ab") as stream:
            stream.write(b"unexpected")
        with self.assertRaisesRegex(ValueError, "ZIP"):
            kit.verify(*self.args)

    def agpl_commit(self, license_text=NEW, notice=NOTICE):
        save(self.repo / "LICENSE", license_text)
        save(self.repo / kit.GAME / "pom.xml", pom("AGPL-3.0-only"))
        if notice is not None:
            save(self.repo / kit.NOTICE, notice)
        git(self.repo, "add", "LICENSE", "src")
        git(self.repo, "commit", "-qm", "game license update")
        commit = git(self.repo, "rev-parse", "HEAD")
        self.note.write_text(f"游戏提交 {commit}，引擎提交 {self.pin}。\n", "utf-8")
        return commit, self.windows, self.linux, self.output

    def test_agpl_matches_root_license_notice_and_both_release_jars(self):
        args = self.agpl_commit()
        save(self.repo / "LICENSE", OLD)
        save(self.repo / kit.NOTICE, b"local edits")
        for root in (self.windows, self.linux):
            self.platform(root, game=game_jar("AGPL-3.0-only", NEW, NOTICE))
        kit.bundle(*args)
        kit.verify(*args)
        with ZipFile(self.output) as z:
            self.assertEqual(z.read("LICENSE"), NEW)
            self.assertEqual(z.read(kit.NOTICE), NOTICE)
            self.assertIn("[AGPL-3.0-only](LICENSE)", z.read("README.md").decode())
            self.assertIn(kit.NOTICE, z.read("README.md").decode())
            self.assertNotIn(f"{kit.GAME}/LICENSE", z.namelist())
            self.assertEqual(z.read(f"{kit.ENGINE}/LICENSE"), b"engine license")

    def test_agpl_rejects_mismatched_jar_even_with_matching_platform_manifests(self):
        args = self.agpl_commit()
        for jar in (game_jar(), game_jar("AGPL-3.0-only", OLD, NOTICE), game_jar("AGPL-3.0-only", NEW),
                    game_jar("AGPL-3.0-only", NEW, b"different notice")):
            for root in (self.windows, self.linux):
                self.platform(root, game=jar)
            with self.assertRaisesRegex(ValueError, "Game JAR differs"):
                kit.bundle(*args)
        self.assertFalse(self.output.exists())

    def test_public_itch_client_matches_the_commit_and_offline_builds_can_leave_it_blank(self):
        for index, value in enumerate((b"", b"test-client.123~_\n", b"id\nsecret=private")):
            save(self.repo / kit.ITCH_RESOURCE, value)
            commit, windows, linux, _ = self.agpl_commit()
            target = self.tmp / f"game-{index}.zip"
            for root in (windows, linux):
                self.platform(root, game=game_jar("AGPL-3.0-only", NEW, NOTICE, value))
            if b"secret" in value:
                with self.assertRaisesRegex(ValueError, "public client ID"):
                    kit.bundle(commit, windows, linux, target)
                continue
            save(self.repo / kit.ITCH_RESOURCE, b"uncommitted")
            kit.bundle(commit, windows, linux, target)
            with ZipFile(target) as archive:
                self.assertEqual(value, archive.read(kit.ITCH_RESOURCE))
            for root in (windows, linux):
                self.platform(root, game=game_jar("AGPL-3.0-only", NEW, NOTICE, b"changed"))
            with self.assertRaisesRegex(ValueError, kit.ITCH_CLIENT):
                kit.verify(commit, windows, linux, target)

    def test_agpl_requires_pinned_license_and_committed_notice(self):
        with self.assertRaisesRegex(ValueError, "NOTICE"):
            kit.bundle(*self.agpl_commit(notice=None))
        with self.assertRaisesRegex(ValueError, "Inconsistent game license"):
            kit.bundle(*self.agpl_commit(license_text=NEW.replace(b"\n", b"\r\n")))
        self.assertFalse(self.output.exists())

    def test_requires_exact_release_and_consistent_jars(self):
        with self.assertRaises(ValueError):
            kit.engine_commit("HEAD")
        with self.assertRaisesRegex(ValueError, "gitlink"):
            with patch.object(kit, "ROOT", self.engine):
                kit.engine_commit(self.pin)
        self.platform(self.linux, engine=b"different")
        with self.assertRaisesRegex(ValueError, "same game"):
            kit.bundle(*self.args)
        save(self.linux / "app/laevateinn.jar", b"unlisted replacement")
        with self.assertRaisesRegex(ValueError, "SHA256SUMS"):
            kit.bundle(*self.args)
        self.note.write_text(f"游戏提交 {self.commit}，引擎提交 {self.commit}。", "utf-8")
        with self.assertRaisesRegex(ValueError, "record"):
            kit.bundle(*self.args)
        self.assertFalse(self.output.exists())

    def test_refuses_unlisted_character_files(self):
        names = ("ZZ.md", "draft.md", "AC.txt", "notes/AC.md")
        for name in names:
            save(self.repo / self.characters / name, b"not a character card")
        git(self.repo, "add", "src")
        git(self.repo, "commit", "-qm", "unexpected character files")
        for name in names:
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "Unsafe"):
                list(kit.sources(self.repo, "HEAD", (f"{self.characters}/{name}",)))

    def test_refuses_unknown_or_linked_source_and_incomplete_tree(self):
        save(self.repo / self.java / "auth.json", b"unexpected")
        git(self.repo, "add", "src")
        git(self.repo, "commit", "-qm", "invalid source")
        with self.assertRaisesRegex(ValueError, "Unsafe"):
            list(kit.sources(self.repo, "HEAD", kit.GAME_FILES))
        oid = git(self.repo, "rev-parse", "HEAD:LICENSE")
        git(self.repo, "update-index", "--cacheinfo", f"120000,{oid},mvnw")
        git(self.repo, "commit", "-qm", "linked wrapper")
        with self.assertRaisesRegex(ValueError, "Unsafe"):
            list(kit.sources(self.repo, "HEAD", ("mvnw",)))
        with patch.object(kit, "ENGINE_FILES", ("missing",)):
            with self.assertRaisesRegex(ValueError, "Missing required"):
                kit.bundle(*self.args)
        self.assertFalse(self.output.exists())
        self.assertFalse(list(self.tmp.glob(".game-sources-*")))

    def test_only_the_original_bilingual_release_can_omit_form_catalogs(self):
        save(self.engine / "src/i18n/pom.xml", b"<project/>")
        save(self.engine / "src/i18n/src/main/java/I18n.java", b"class I18n {}")
        git(self.engine, "add", "src")
        git(self.engine, "commit", "-qm", "i18n")
        pin = git(self.engine, "rev-parse", "HEAD")
        for name in (*kit.BASE_LANGUAGES, "settings/LaevateinnSettings.x8l", "resources/www/icon/icon.png"):
            save(self.repo / name, b"data")
        git(self.repo, "add", "settings", "resources")
        git(self.repo, "update-index", "--cacheinfo", f"160000,{pin},{kit.ENGINE}")
        git(self.repo, "commit", "-qm", "two languages")
        commit = git(self.repo, "rev-parse", "HEAD")
        self.note.write_text(f"游戏提交 {commit}，引擎提交 {pin}。\n", "utf-8")
        for root in (self.windows, self.linux):
            save(root / "lib/i18n-1.jar", b"language")
            for name in kit.BASE_LANGUAGES:
                save(root / name, b"data")
            with (root / "SHA256SUMS").open("a", encoding="ascii") as manifest:
                manifest.write(hashlib.sha256(b"language").hexdigest() + "  lib/i18n-1.jar\n")
        with patch.object(kit, "GAME_FILES", (*kit.GAME_FILES, "settings/LaevateinnSettings.x8l")):
            with self.assertRaisesRegex(ValueError, "forms.json"):
                kit.bundle(commit, self.windows, self.linux, self.output)
            with patch.object(kit, "BEFORE_FORMS", commit):
                kit.bundle(commit, self.windows, self.linux, self.output)
                save(self.linux / "resources/i18n/en/game.json", b"stale")
                with self.assertRaisesRegex(ValueError, "linux language file differs"):
                    kit.verify(commit, self.windows, self.linux, self.output)
        with ZipFile(self.output) as archive:
            self.assertTrue(set(kit.BASE_LANGUAGES).issubset(archive.namelist()))
            self.assertNotIn("resources/i18n/en/forms.json", archive.namelist())

    def test_language_files_come_from_the_release_commit(self):
        for name in (*kit.BASE_LANGUAGES, "resources/i18n/en/forms.json", "resources/i18n/zh-CN/forms.json",
                     "resources/i18n/en/feature-a.json"):
            save(self.repo / name, b"data")
        git(self.repo, "add", "resources")
        git(self.repo, "commit", "-qm", "incomplete translation")
        missing = "resources/i18n/zh-CN/feature-a.json"
        with self.assertRaisesRegex(ValueError, missing):
            kit.committed_languages(git(self.repo, "rev-parse", "HEAD"))
        save(self.repo / missing, b"translation")
        git(self.repo, "add", "resources")
        git(self.repo, "commit", "-qm", "complete translation")
        commit = git(self.repo, "rev-parse", "HEAD")
        save(self.repo / missing, b"local change")
        save(self.repo / "resources/i18n/en/other.json", b"untracked")
        selected = {path: data for path, _, data in kit.sources(self.repo, commit, kit.committed_languages(commit))}
        self.assertEqual(selected[missing], b"translation")
        self.assertEqual(len(selected), 7)

    def test_i18n_is_required_by_the_pinned_engine(self):
        save(self.engine / "src/i18n/pom.xml", b"<project/>")
        save(self.engine / "src/i18n/src/main/java/I18n.java", b"class I18n {}")
        git(self.engine, "add", "src")
        git(self.engine, "commit", "-qm", "i18n")
        pin = git(self.engine, "rev-parse", "HEAD")
        git(self.repo, "update-index", "--cacheinfo", f"160000,{pin},{kit.ENGINE}")
        git(self.repo, "commit", "-qm", "upgrade")
        commit = git(self.repo, "rev-parse", "HEAD")
        self.note.write_text(f"游戏提交 {commit}，引擎提交 {pin}。\n", "utf-8")
        args = commit, self.windows, self.linux, self.output
        with self.assertRaisesRegex(ValueError, "Expected one i18n"):
            kit.bundle(*args)
        for root in (self.windows, self.linux):
            save(root / "lib/i18n-1.jar", b"language")
            manifest = root / "SHA256SUMS"
            line = hashlib.sha256(b"language").hexdigest() + "  lib/i18n-1.jar\n"
            old = manifest.read_text("ascii")
            manifest.write_text(old + line.replace("i18n-1", "i18n-2"), "ascii")
            with self.assertRaisesRegex(ValueError, "Mixed engine"):
                kit.runtime(root, (*kit.ENGINE_MODULES, "i18n"))
            manifest.write_text(old + line, "ascii")
        kit.bundle(*args)
        with ZipFile(self.output) as archive:
            self.assertIn(f"{kit.ENGINE}/src/i18n/src/main/java/I18n.java", archive.namelist())
            self.assertIn(b"src/i18n</module>", archive.read("pom.xml"))
            self.assertIn(b"lib/i18n-1.jar", archive.read("RUNTIME.sha256"))
            self.assertIn(b'"i18n"', archive.read("verify_rebuild.py"))

    def test_rebuild_check_compares_each_maven_jar(self):
        save(self.tmp / "RUNTIME.sha256", kit.runtime(self.windows))
        save(self.tmp / kit.GAME / "target/laevateinn-math-research-1.jar", game_jar())
        for module, data in (("base", b"base"), ("engine-mcp", b"mcp")):
            save(self.tmp / kit.ENGINE / f"src/{module}/target/{module}-1.jar", data)
        cmd = [sys.executable, "-I", "-B", "-c", kit.verify_rebuild(kit.ENGINE_MODULES).decode()]
        subprocess.run(cmd, cwd=self.tmp, check=True, capture_output=True)
        save(self.tmp / kit.ENGINE / "src/engine-mcp/target/engine-mcp-1.jar", b"changed")
        result = subprocess.run(cmd, cwd=self.tmp, capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b"Engine rebuild differs", result.stderr)


if __name__ == "__main__":
    unittest.main()
