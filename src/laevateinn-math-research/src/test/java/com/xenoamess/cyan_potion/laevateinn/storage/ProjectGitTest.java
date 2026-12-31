package com.xenoamess.cyan_potion.laevateinn.storage;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

final class ProjectGitTest {
    @TempDir Path temp;

    @Test void onlyPortableFilesHaveAnExportName() {
        String hash = "a1".repeat(20);
        String pack = ".git/objects/pack/pack-" + hash;
        String loose = ".git/objects/a1/" + hash.substring(2);
        for (String path : List.of(".git/HEAD", ".git/config", ".git/index", ".git/packed-refs",
                ".git/refs/heads/master", loose, pack + ".pack", pack + ".idx")) {
            assertTrue(ProjectGit.include(path), path);
        }
        for (String path : List.of(".git", ".git/", ".git/objects", "chapter/.git/HEAD", ".git/../.git/HEAD",
                ".git\\HEAD", ".Git/config", ".git//config", ".git/HEAD:note", ".git/config.worktree",
                ".git/hooks/post-commit", ".git/info/attributes", ".git/objects/info/alternates",
                ".git/commondir", ".git/ORIG_HEAD", ".git/COMMIT_EDITMSG", ".git/logs/HEAD", ".git/refs/stash",
                ".git/logs/refs/heads/master", ".git/refs/heads/master.lock", ".git/refs/remotes/origin/master",
                ".git/refs/replace/" + hash, ".git/sharedindex." + hash, ".git/index.lock", loose + "0",
                loose.toUpperCase(Locale.ROOT), pack + ".promisor", pack + ".rev", pack + ".pack.tmp")) {
            assertFalse(ProjectGit.include(path), path);
        }
    }

    @Test void newPaperAlreadyHasAnIndependentFirstCommit() throws Exception {
        Path paper = new PaperStore(temp).create("new", "尚未写稿").directory();
        assertEquals("Open research workspace", git(paper, "log", "-1", "--format=%s").strip());
        roundTrip(paper);
    }

    @Test void packedMasterAndPackedObjectsRetainBothEditions() throws Exception {
        var store = new PaperStore(temp);
        Path paper = store.create("packed", "历史").directory();
        store.saveDraft("packed", "第一版", null);
        store.saveDraft("packed", "第二版", null);
        git(paper, "repack", "-a", "-d");
        git(paper, "pack-refs", "--all", "--prune");
        assertTrue(Files.notExists(paper.resolve(".git/refs/heads/master")));
        assertTrue(Files.isRegularFile(paper.resolve(".git/packed-refs")));
        try (var packs = Files.list(paper.resolve(".git/objects/pack"))) {
            assertTrue(packs.anyMatch(path -> path.toString().endsWith(".pack")));
        }
        Path copy = roundTrip(paper);
        assertEquals("第一版", git(copy, "show", "HEAD:editions/v001/main.tex"));
        assertEquals("第二版", git(copy, "show", "HEAD:editions/v002/main.tex"));
    }

    private Path roundTrip(Path paper) throws Exception {
        String history = git(paper, "log", "--format=%H");
        Map<Path, String> before = snapshot(paper.resolve(".git"));
        ProjectGit.validate(paper);
        Path zip = temp.resolve("project.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zip)); var tree = Files.walk(paper)) {
            out.putNextEntry(new ZipEntry(".git/refs/"));
            out.closeEntry();
            for (Path file : tree.filter(Files::isRegularFile).toList()) {
                String name = paper.relativize(file).toString().replace('\\', '/');
                if (name.startsWith(".local/") || name.startsWith(".git/") && !ProjectGit.include(name)) continue;
                out.putNextEntry(new ZipEntry(name));
                Files.copy(file, out);
                out.closeEntry();
            }
        }
        assertEquals(before, snapshot(paper.resolve(".git")));
        Path offline = Files.move(paper, temp.resolve("原库已离线"));
        Path copy = Files.createDirectory(temp.resolve("解压 副本"));
        try (var in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null;) {
                Path target = copy.resolve(entry.getName()).normalize();
                assertTrue(target.startsWith(copy));
                if (entry.isDirectory()) Files.createDirectories(target);
                else {
                    Files.createDirectories(target.getParent());
                    Files.copy(in, target);
                }
            }
        }
        assertTrue(Files.notExists(copy.resolve(".git/COMMIT_EDITMSG")));
        assertTrue(Files.notExists(copy.resolve(".git/logs")));
        assertEquals(history, git(copy, "log", "--format=%H"));
        assertEquals("", git(copy, "status", "--porcelain", "-uall"));
        Files.writeString(copy.resolve("note.txt"), "继续研究");
        new PaperGit(copy).commit("Continue", List.of("note.txt"));
        assertEquals(history, git(copy, "log", "--format=%H", "HEAD^"));
        assertEquals("", git(copy, "status", "--porcelain", "-uall"));
        assertEquals(before, snapshot(offline.resolve(".git")));
        return copy;
    }

    private static Map<Path, String> snapshot(Path git) throws IOException {
        var result = new HashMap<Path, String>();
        try (var files = Files.walk(git)) {
            for (Path path : files.filter(Files::isRegularFile).toList()) {
                result.put(git.relativize(path), RecoveryFiles.digest(path) + " " + Files.getLastModifiedTime(path));
            }
        }
        return result;
    }

    @Test void rejectsRedirectsCommandsAndIncompleteOperationsWithoutUsingThem() throws Exception {
        Path paper = new PaperStore(temp).create("guard", "配置").directory();
        Path git = paper.resolve(".git");
        Path config = git.resolve("config");
        for (String addition : List.of("[include]\n\tpath = ../other\n", "[core]\n\tworktree = ..\n",
                "[core]\n\tfsmonitor = example\n", "[filter \"command\"]\n\tsmudge = example\n")) {
            Files.writeString(config, PaperGit.CONFIG + addition);
            assertThrows(IOException.class, () -> ProjectGit.validate(paper));
        }
        Files.writeString(config, PaperGit.CONFIG);
        Path head = git.resolve("HEAD");
        String original = Files.readString(head);
        Files.writeString(head, "ref: refs/heads/other\n");
        assertThrows(IOException.class, () -> ProjectGit.validate(paper));
        Files.writeString(head, original);
        for (String name : List.of("commondir", "gitdir", "objects/info/alternates", "objects/info/http-alternates",
                "hooks/post-commit", "HEAD.lock", "index.lock", "refs/heads/master.lock", "packed-refs.lock",
                "MERGE_HEAD", "CHERRY_PICK_HEAD", "REVERT_HEAD", "rebase-apply", "rebase-merge", "sequencer",
                "objects/pack/pack-" + "a".repeat(40) + ".idx")) {
            Path marker = git.resolve(name);
            Files.createDirectories(marker.getParent());
            Files.writeString(marker, "incomplete\n");
            assertThrows(IOException.class, () -> ProjectGit.validate(paper), name);
            Files.delete(marker);
        }
        Path master = git.resolve("refs/heads/master");
        String id = Files.readString(master).strip();
        Path packed = git.resolve("packed-refs");
        Files.writeString(packed, id + " refs/heads/master\n" + id + " refs/replace/" + id + "\n");
        assertThrows(IOException.class, () -> ProjectGit.validate(paper));
        Files.delete(packed);
        Files.writeString(master, "ref: refs/heads/other\n");
        assertThrows(IOException.class, () -> ProjectGit.validate(paper));
        Files.writeString(master, id + "\n");
        ProjectGit.validate(paper);
    }

    @Test void stagedAndHiddenFilesAreNotPassedOffAsACleanHistory() throws Exception {
        Path paper = new PaperStore(temp).create("stage", "暂存区").directory();
        git(paper, "update-index", "--assume-unchanged", "paper.json");
        assertThrows(IOException.class, () -> ProjectGit.validate(paper));
        git(paper, "update-index", "--no-assume-unchanged", "paper.json");
        Files.writeString(paper.resolve("note.txt"), "本机笔记");
        git(paper, "add", "--", "note.txt");
        assertThrows(IOException.class, () -> ProjectGit.validate(paper));
        assertEquals("本机笔记", git(paper, "show", ":note.txt"));
        git(paper, "reset", "-q", "HEAD", "--", "note.txt");
        assertThrows(IOException.class, () -> ProjectGit.validate(paper), "discarded blob is still in objects");
    }

    @Test void linkedFilesAndGitDirectoryPointersNeverQualify() throws Exception {
        Path paper = new PaperStore(temp).create("links", "链接").directory();
        Path git = paper.resolve(".git");
        Path other = Files.createLink(temp.resolve("another-index"), git.resolve("index"));
        assertThrows(IOException.class, () -> ProjectGit.validate(paper));
        Files.delete(other);
        Path outside = Files.move(git, temp.resolve("repository"));
        Files.writeString(git, "gitdir: " + outside + "\n");
        assertThrows(IOException.class, () -> ProjectGit.validate(paper));
        assertTrue(Files.isRegularFile(outside.resolve("HEAD")));
    }

    private String git(Path paper, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "--no-optional-locks", "-c", "core.longpaths=true",
                "-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false", "-c", "gc.auto=0"));
        command.addAll(List.of(args));
        Path out = temp.resolve("git-output");
        var builder = new ProcessBuilder(command).directory(paper.toFile()).redirectErrorStream(true)
                .redirectOutput(out.toFile());
        var env = builder.environment();
        env.keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_ATTR_NOSYSTEM", "1");
        env.put("GIT_ALLOW_PROTOCOL", "");
        var process = builder.start();
        try {
            process.getOutputStream().close();
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), command::toString);
            String text = Files.readString(out);
            assertEquals(0, process.exitValue(), text);
            return text;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
