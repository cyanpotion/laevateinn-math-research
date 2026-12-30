"""Exercise source selection and release binding using two tiny, local Git repositories."""
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).absolute().parent))
import game_sources as kit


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
        self.enterContext(patch.multiple(kit, ROOT=self.repo, GAME_FILES=("LICENSE", "mvnw", self.java),
                                         ENGINE_FILES=("LICENSE", "src/base/src/main/java")))
        self.engine.mkdir(parents=True)
        for root in (self.repo, self.engine):
            git(root, "init", "-q")
        save(self.engine / "LICENSE", b"engine license")
        save(self.engine / "src/base/src/main/java/Base.java", b"class Base {}")
        git(self.engine, "add", "LICENSE", "src")
        git(self.engine, "commit", "-qm", "engine")
        self.pin = git(self.engine, "rev-parse", "HEAD")
        save(self.repo / "LICENSE", b"game license")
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

    def platform(self, root, engine=b"base"):
        rows = []
        for name, data in (("app/laevateinn.jar", b"game"), ("lib/base-1.jar", engine),
                           ("lib/engine-mcp-1.jar", b"mcp")):
            save(root / name, data)
            rows.append(f"{hashlib.sha256(data).hexdigest()}  {name}\n")
        (root / "SHA256SUMS").write_text("".join(rows), "ascii")

    def test_export_uses_committed_blobs_and_gitlink(self):
        kit.bundle(*self.args)
        save(self.repo / self.java / "Game.java", b"uncommitted")
        save(self.repo / self.java / "Local.java", b"untracked")
        save(self.engine / "LICENSE", b"newer engine")
        git(self.engine, "commit", "-qam", "advance engine HEAD")
        kit.verify(*self.args)
        with ZipFile(self.output) as z:
            self.assertEqual(z.read(f"{self.java}/Game.java"), b"class Game {}")
            self.assertEqual(z.read("LICENSE"), b"game license")
            self.assertEqual(z.read(f"{kit.ENGINE}/LICENSE"), b"engine license")
            self.assertEqual(z.getinfo("mvnw").external_attr >> 16, 0o100755)
            self.assertIn(self.pin, z.read("README.md").decode())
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

    def test_rebuild_check_compares_each_maven_jar(self):
        save(self.tmp / "RUNTIME.sha256", kit.runtime(self.windows))
        save(self.tmp / kit.GAME / "target/laevateinn-math-research-1.jar", b"game")
        for module, data in (("base", b"base"), ("engine-mcp", b"mcp")):
            save(self.tmp / kit.ENGINE / f"src/{module}/target/{module}-1.jar", data)
        cmd = [sys.executable, "-I", "-B", "-c", kit.VERIFY_REBUILD.decode()]
        subprocess.run(cmd, cwd=self.tmp, check=True, capture_output=True)
        save(self.tmp / kit.ENGINE / "src/engine-mcp/target/engine-mcp-1.jar", b"changed")
        result = subprocess.run(cmd, cwd=self.tmp, capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b"Engine rebuild differs", result.stderr)


if __name__ == "__main__":
    unittest.main()
