package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class PaperDirectoryTest {
    private static final UUID ID = UUID.fromString("f0ce3d29-572b-4690-ac37-533ce7f9674b");
    private static final boolean WINDOWS = File.separatorChar == '\\';
    @TempDir Path temp;
    private Path home;
    private Path shelf;
    private Path base;

    @BeforeEach void setup() throws IOException {
        home = Files.createDirectory(temp.resolve("安装 目录"));
        shelf = Files.createDirectory(home.resolve("researches"));
        base = home.resolve("research-workspaces");
    }

    @Test void existingPaperAdoptsOnlyItsOwnOldWorkAndContinuesInTheMovedProject() throws Exception {
        var id = ID.toString();
        var old = base.resolve("paper-" + id);
        try (var first = PaperDirectory.acquire(home, shelf, id)) {
            assertEquals(old, first.root());
            Files.writeString(old.resolve("check.py"), "original");
        }
        var project = new com.xenoamess.cyan_potion.laevateinn.storage.PaperStore(shelf).create(id, "稿件");
        ProjectWorkspace.prepare(home, shelf, id);
        Path work = project.directory().resolve("private/workspace");
        assertEquals("original", Files.readString(work.resolve("check.py")));
        try (var current = PaperDirectory.acquire(home, shelf, id)) {
            assertEquals(work, current.root());
            assertThrows(IOException.class, () -> ProjectWorkspace.checkIdle(project.directory()));
            Files.writeString(work.resolve("check.py"), "changed");
        }
        ProjectWorkspace.checkIdle(project.directory());
        assertEquals("original", Files.readString(old.resolve("check.py")));
        var other = Files.createDirectory(temp.resolve("另一库"));
        var moved = Files.move(project.directory(), other.resolve("已改名"));
        try (var reopened = PaperDirectory.acquire(home, other, id)) {
            assertEquals(moved.resolve("private/workspace"), reopened.root());
            assertEquals("changed", Files.readString(reopened.root().resolve("check.py")));
        }
    }

    @Test void oneDirectChildPerPaperSurvivesReopenAndMovingTheDefaultShelfWithTheGame() throws IOException {
        Path expected = base.resolve("paper-" + ID);
        try (var first = PaperDirectory.acquire(home, shelf, ID);
             var second = PaperDirectory.acquire(home, shelf, UUID.randomUUID())) {
            assertEquals(expected, first.root());
            assertEquals(expected.resolve(".workspace-state"), first.state());
            assertEquals(base, second.root().getParent());
            assertNotEquals(first.root(), second.root());
            Files.writeString(first.root().resolve("同名 论文.txt"), "first");
            Files.writeString(second.root().resolve("同名 论文.txt"), "second");
            Files.writeString(first.state().resolve("checkpoint"), "saved");
        }
        try (var reopened = PaperDirectory.acquire(home, shelf, ID.toString())) {
            assertEquals(expected, reopened.root());
            assertEquals("first", Files.readString(reopened.root().resolve("同名 论文.txt")));
        }
        var moved = Files.move(home, temp.resolve("新安装 位置"));
        try (var reopened = PaperDirectory.acquire(moved, moved.resolve("researches"), ID)) {
            assertEquals(moved.resolve("research-workspaces/paper-" + ID), reopened.root());
            assertEquals("first", Files.readString(reopened.root().resolve("同名 论文.txt")));
            assertEquals("saved", Files.readString(reopened.state().resolve("checkpoint")));
        }
    }

    @Test void sameIdInDifferentCollectionsAndCaseSensitiveLegacyIdsNeverAlias() throws IOException {
        Path other = Files.createDirectories(temp.resolve("一号/论文 库"));
        Path third = Files.createDirectories(temp.resolve("二号/论文 库"));
        Path external;
        try (var first = PaperDirectory.acquire(home, shelf, ID.toString());
             var second = PaperDirectory.acquire(home, other, ID);
             var last = PaperDirectory.acquire(home, third, ID)) {
            external = second.root();
            assertNotEquals(first.root(), external);
            assertNotEquals(last.root(), external);
            assertEquals(base, external.getParent());
            assertTrue(external.getFileName().toString().matches("paper-[0-9a-f]{64}"));
            Files.writeString(second.state().resolve("local"), "other");
            assertFalse(Files.exists(last.state().resolve("local")));
        }
        try (var reopened = PaperDirectory.acquire(home, other, ID.toString())) {
            assertEquals(external, reopened.root());
            assertEquals("other", Files.readString(reopened.state().resolve("local")));
        }
        var paths = new java.util.HashSet<Path>();
        for (String id : List.of(ID.toString(), ID.toString().toUpperCase(Locale.ROOT), "paper-" + ID,
                "Old_note", "old_note", "x".repeat(96))) {
            try (var paper = PaperDirectory.acquire(home, shelf, id)) {
                assertTrue(paths.add(paper.root()));
                assertEquals(base, paper.root().getParent());
            }
        }
    }

    public static final class Contender {
        public static void main(String[] args) {
            // Keep path arguments ASCII on hosts whose native code page cannot represent the fixture.
            Path home = Path.of(new String(Base64.getDecoder().decode(args[0]), StandardCharsets.UTF_8));
            Path shelf = Path.of(new String(Base64.getDecoder().decode(args[1]), StandardCharsets.UTF_8));
            try (var ignored = PaperDirectory.acquire(home, shelf, args[2])) {
                // A normal exit means that this second JVM acquired and released the lock.
            } catch (IOException unavailable) {
                System.exit(2);
            }
        }
    }

    private int otherProcess() throws Exception {
        Path executable = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java");
        // Directory selection reads paper.json through PaperStore, including in the contender JVM.
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String cp = java.util.Arrays.stream(classpath.split(java.util.regex.Pattern.quote(File.pathSeparator)))
                .map(part -> Path.of(part).toAbsolutePath().toString())
                .collect(java.util.stream.Collectors.joining(File.pathSeparator));
        var builder = new ProcessBuilder(executable.toString(), "--enable-native-access=ALL-UNNAMED",
                "-Djava.io.tmpdir=" + temp, "-Duser.home=" + temp, Contender.class.getName(),
                Base64.getEncoder().encodeToString(home.toString().getBytes(StandardCharsets.UTF_8)),
                Base64.getEncoder().encodeToString(shelf.toString().getBytes(StandardCharsets.UTF_8)),
                ID.toString()).directory(temp.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT);
        builder.environment().put("CLASSPATH", cp);
        for (String name : List.of("TEMP", "TMP", "TMPDIR", "USERPROFILE", "HOME"))
            builder.environment().put(name, temp.toString());
        var process = builder.start();
        try {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS));
            return process.exitValue();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @Test void anOverlappingLocalAttemptCannotReleaseTheCrossProcessLock() throws Exception {
        var first = PaperDirectory.acquire(home, shelf, ID);
        try (first) {
            assertThrows(IOException.class, () -> PaperDirectory.acquire(home, shelf, ID.toString()));
            assertEquals(2, otherProcess());
        }
        assertEquals(0, otherProcess());
        try (var reopened = PaperDirectory.acquire(home, shelf, ID)) {
            first.close();
            assertThrows(IOException.class, () -> PaperDirectory.acquire(home, shelf, ID));
        }
    }

    @Test void missingShelvesAndInvalidIdsNeverCreateAWorkspace() {
        for (String id : List.of("", ".", "..", "../paper", "name.txt", "a\\b", "x".repeat(97)))
            assertThrows(IOException.class, () -> PaperDirectory.acquire(home, shelf, id));
        Path missing = home.resolve("private missing");
        var failure = assertThrows(IOException.class, () -> PaperDirectory.acquire(home, missing, ID));
        assertFalse(failure.toString().contains("private"));
        assertTrue(Files.notExists(missing));
        assertTrue(Files.notExists(base));
    }

    @Test void conflictingFilesAndHardLinkedLocksAreNeverReplacedOrTruncated() throws IOException {
        var paper = base.resolve("paper-" + ID);
        var state = paper.resolve(".workspace-state");
        var lock = state.resolve(".paper.lock");
        for (Path conflict : List.of(base, paper, state, lock)) {
            Files.createDirectories(conflict.getParent());
            Files.writeString(conflict, "private");
            assertThrows(IOException.class, () -> PaperDirectory.acquire(home, shelf, ID));
            assertEquals("private", Files.readString(conflict));
            Files.delete(conflict);
        }
        var other = Files.createFile(temp.resolve("elsewhere"));
        Files.createLink(lock, other);
        assertThrows(IOException.class, () -> PaperDirectory.acquire(home, shelf, ID));
        assertTrue(Files.isSameFile(lock, other));
        Files.delete(lock);
        try (var recovered = PaperDirectory.acquire(home, shelf, ID)) {
            assertEquals(state, recovered.state());
        }
    }

    @Test void redirectedCollectionAndWorkspaceComponentsCannotReachAnOutsideDirectory() throws Exception {
        var outside = Files.createDirectory(temp.resolve("outside"));
        var paper = base.resolve("paper-" + ID);
        var alias = temp.resolve("shelf-link");
        for (Path link : List.of(alias, base, paper, paper.resolve(".workspace-state"))) {
            Files.createDirectories(link.getParent());
            try {
                Files.createSymbolicLink(link, outside);
            } catch (java.nio.file.FileSystemException unavailable) {
                if (!WINDOWS) throw unavailable;
                // Creating a symbolic link can require extra privileges. Junctions must fail too.
                var junction = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                        link.toString(), outside.toString()).start();
                assertEquals(0, junction.waitFor());
            }
            try {
                assertThrows(IOException.class, () -> PaperDirectory.acquire(home, link.equals(alias) ? alias : shelf, ID));
                try (var content = Files.list(outside)) {
                    assertEquals(0, content.count());
                }
            } finally {
                Files.delete(link);
            }
        }
    }
}
