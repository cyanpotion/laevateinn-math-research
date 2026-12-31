package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

class ProjectWorkspaceTest {
    private static final String ID = "f0ce3d29-572b-4690-ac37-533ce7f9674b";
    @TempDir Path temp;
    private Path home;
    private Path shelf;
    private Path base;
    private Path paper;
    private Path state;
    private Path lock;

    @BeforeEach void setup() throws IOException {
        home = Files.createDirectory(temp.resolve("旧 安装"));
        shelf = Files.createDirectory(home.resolve("researches"));
        base = home.resolve("research-workspaces");
        paper = base.resolve("paper-" + ID);
        state = paper.resolve(".workspace-state");
        lock = state.resolve(".paper.lock");
    }

    private Path hashedWorkspace(String basis) throws IOException, NoSuchAlgorithmException {
        var digest = MessageDigest.getInstance("SHA-256").digest(basis.getBytes(UTF_8));
        return Files.createDirectory(base.resolve("paper-" + HexFormat.of().formatHex(digest)));
    }

    @Test void matchesOriginalDefaultExternalAndCaseSensitiveLegacyLayouts() throws Exception {
        Files.createDirectories(paper);
        Path other = Files.createDirectory(temp.resolve("外部 论文库"));
        Path legacy = hashedWorkspace("Old_Paper");
        Path external = hashedWorkspace(other.toRealPath().toUri().toASCIIString() + "\0" + ID);
        assertEquals(Optional.of(paper), ProjectWorkspace.locate(home, shelf, ID));
        assertEquals(Optional.of(legacy), ProjectWorkspace.locate(home, shelf, "Old_Paper"));
        assertTrue(ProjectWorkspace.locate(home, shelf, "old_paper").isEmpty());
        assertEquals(Optional.of(external), ProjectWorkspace.locate(home, other, ID));
        assertTrue(ProjectWorkspace.locate(home, other, "Old_Paper").isEmpty());
        Path moved = Files.move(home, temp.resolve("新 安装"));
        assertEquals(Optional.of(moved.resolve("research-workspaces/paper-" + ID)),
                ProjectWorkspace.locate(moved, moved.resolve("researches"), ID));
    }

    @Test void missingTreesStateAndLocksAreNeverCreated() throws IOException {
        Path missing = temp.resolve("absent");
        assertTrue(ProjectWorkspace.locate(home, missing, ID).isEmpty());
        assertTrue(Files.notExists(missing));
        assertTrue(ProjectWorkspace.locate(home, shelf, ID).isEmpty());
        assertTrue(Files.notExists(base));
        Files.createDirectory(base);
        assertTrue(ProjectWorkspace.locate(home, shelf, ID).isEmpty());
        assertTrue(Files.notExists(paper));
        Files.createDirectory(paper);
        Path request = Files.writeString(paper.resolve("request.txt"), "原始材料");
        assertEquals(Optional.of(paper), ProjectWorkspace.locate(home, shelf, ID));
        assertTrue(Files.notExists(state));
        Files.createDirectory(state);
        assertEquals(Optional.of(paper), ProjectWorkspace.locate(home, shelf, ID));
        assertTrue(Files.notExists(lock));
        assertEquals("原始材料", Files.readString(request));
    }

    @Test void lockedWorkspaceIsRejectedAndCanBeProbedAgainAfterRelease() throws IOException {
        Files.createDirectories(state);
        Files.createFile(lock);
        try (var channel = FileChannel.open(lock, WRITE); var held = channel.lock()) {
            assertThrows(IOException.class, () -> ProjectWorkspace.locate(home, shelf, ID));
            assertTrue(held.isValid());
        }
        assertEquals(Optional.of(paper), ProjectWorkspace.locate(home, shelf, ID));
        try (var channel = FileChannel.open(lock, WRITE); var available = channel.tryLock()) {
            assertNotNull(available);
        }
    }

    @Test void invalidNamesConflictsAndHardLinkedLocksAreNeverSilentlySkipped() throws IOException {
        for (String id : List.of("", "..", "../file", "name.txt", "x".repeat(97))) {
            assertThrows(IOException.class, () -> ProjectWorkspace.locate(home, shelf, id));
        }
        for (Path path : List.of(base, paper, state, lock)) {
            Files.createDirectories(path.getParent());
            Files.writeString(path, "private");
            IOException failure = assertThrows(IOException.class, () -> ProjectWorkspace.locate(home, shelf, ID));
            assertFalse(failure.getMessage().contains(path.toString()));
            assertEquals("private", Files.readString(path));
            Files.delete(path);
        }
        Path outside = Files.createFile(temp.resolve("elsewhere"));
        Files.createLink(lock, outside);
        assertThrows(IOException.class, () -> ProjectWorkspace.locate(home, shelf, ID));
        assertTrue(Files.isSameFile(lock, outside));
    }

    @Test void collectionAndWorkspaceLinksAreRejectedBeforeReadingTheirTargets() throws Exception {
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Path alias = temp.resolve("shelf-link");
        for (Path link : List.of(alias, base, paper, state)) {
            Files.createDirectories(link.getParent());
            try {
                Files.createSymbolicLink(link, outside);
            } catch (FileSystemException unavailable) {
                if (File.separatorChar != '\\') throw unavailable;
                var junction = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                        link.toString(), outside.toString()).start();
                assertEquals(0, junction.waitFor());
            }
            try {
                Path collection = link.equals(alias) ? alias : shelf;
                assertThrows(IOException.class, () -> ProjectWorkspace.locate(home, collection, ID));
            } finally {
                Files.delete(link);
            }
        }
    }

    @Test void retainsResearchFilesAndHistoryRegardlessOfExtension() {
        for (String file : List.of("request.txt", "history/commands/step-4/id/exit.txt",
                "history/commands/step-4/id/output.log", "history/files/scripts/check.py",
                "history/main-old.tex", "manuscript/main.tex", "checks/verify.json",
                "previous/目录.md", "refs/source.pdf", "lean/Challenge.lean", "lean/Solution.lean",
                "lean/claims.json", "lean/lake-manifest.json", "notes/实验.csv", "scripts/uv.lock",
                ".gitignore", "tools/verify.sh", "results/cache-study.json")) {
            assertTrue(ProjectWorkspace.include(file), file);
        }
    }

    @Test void filtersLocalAndNestedProcessAccountCacheAndVersionControlMaterials() {
        for (String file : List.of(".workspace-state/.paper.lock", ".WORKSPACE-STATE/revision",
                ".workspace-state/submissions/history.json", ".author-tmp/out.log", "helper.pid",
                "manuscript/writing-1337.tmp", "proof/.git", "refs/.GIT/config", ".svn/wc.db",
                "tools/.hg/store/data", "lean/.lake/build/result.olean", ".cache/results",
                "scripts/__pycache__/main.pyc", "tools/node_modules/lib/index.js",
                ".codex/auth.json", "codex-home/config.toml", "accounts/id/renewal.bin",
                "backup/chatgpt-registration.json", "send-accounts.json", "copy/AUTH.JSON",
                "credentials.json", ".git-credentials", "network/proxy.tsv", ".env.local")) {
            assertFalse(ProjectWorkspace.include(file), file);
        }
    }
}
