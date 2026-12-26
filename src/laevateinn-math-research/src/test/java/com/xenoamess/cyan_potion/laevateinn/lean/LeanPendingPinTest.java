package com.xenoamess.cyan_potion.laevateinn.lean;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains.*;
import static org.junit.jupiter.api.Assertions.*;

class LeanPendingPinTest {
    @TempDir Path root;

    private static Catalog checked(String version) throws IOException {
        var json = new ObjectMapper();
        var elan = json.createObjectNode();
        elan.putArray("stable").addObject().put("name", version);
        var github = json.createArrayNode();
        github.addObject().put("tag_name", "v4.99.0-rc2").put("prerelease", true).put("draft", false);
        github.addObject().put("tag_name", version).put("prerelease", false).put("draft", false);
        return verify(elan, github, Instant.parse("2030-01-01T00:00:00Z"));
    }

    @Test void offlinePaperCanBePinnedOnceAndReopenedAfterDefaultsChange() throws Exception {
        var notebook = new Notebook(root, root.resolve("profile"));
        var topic = notebook.topics().add("Number of leaves", "How many leaves can a tree have?");
        var paper = notebook.start(topic.id(), "stable");
        var store = notebook.store();
        Path head = paper.directory().resolve(".git/refs/heads/master");
        String original = Files.readString(head);
        var catalog = checked("v4.81.2");
        assertThrows(IOException.class, () -> pinPending(store, paper.id(), latest(), offline(catalog)));
        assertTrue(readLock(paper.directory()).isEmpty());
        assertEquals(original, Files.readString(head));

        String expected = "leanprover/lean4:v4.81.2";
        assertEquals(expected, pinPending(store, paper.id(), latest(), catalog));
        String pinned = Files.readString(head);
        assertNotEquals(original, pinned);
        var reopened = new Notebook(root, root.resolve("profile"));
        assertEquals(paper, reopened.start(topic.id(), "v4.82.0"));
        assertEquals(expected, pinPending(reopened.store(), paper.id(), latest(), checked("v4.82.0")));
        assertEquals(expected, pinPending(reopened.store(), paper.id(), choose("4.99.0-rc2"), offline()));
        assertEquals(pinned, Files.readString(head));
        assertEquals(expected + "\n", Files.readString(paper.directory().resolve("lean/lean-toolchain")));
    }

    @Test void sameAndDifferentChoicesStayIndependentEvenWithIdenticalTitles() throws IOException {
        var store = new PaperStore(root);
        var a = store.create("A", "Tree counts");
        var b = store.create("B", "Tree counts");
        var c = store.create("C", "Tree counts");
        var stable = checked("v4.80.3");
        String first = pinPending(store, a.id(), latest(), stable);
        assertEquals(first, pinPending(store, b.id(), choose("4.80.3"), offline()));
        var rc = local("4.99.0-rc2", root.resolve("test-installation"));
        assertTrue(rc.prerelease());
        String third = pinPending(store, c.id(), rc, stable);
        assertEquals("leanprover/lean4:v4.99.0-rc2", third);
        assertEquals(third + "\n", Files.readString(c.directory().resolve("lean/lean-toolchain")));
        assertEquals(Optional.of(first), resolveForPaper(a.directory(), rc, null, offline()));
        assertEquals(Optional.of(first), resolveForPaper(b.directory(), latest(), rc, stable));
        assertEquals(Optional.of(third), resolveForPaper(c.directory(), latest(), null, stable));
    }

    @Test void concurrentWritersCannotReassignTheSamePaper() throws Exception {
        var paper = new PaperStore(root).create("same", "Tree counts");
        Path log = paper.directory().resolve(".git/logs/HEAD");
        int initial = Files.readAllLines(log).size();
        var ready = new CountDownLatch(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = List.of("4.80.0", "4.91.0-rc3").stream().map(tag -> pool.submit(() -> {
                ready.countDown();
                ready.await();
                try {
                    return pinPending(new PaperStore(root), paper.id(), choose(tag), offline());
                } catch (IOException busy) {
                    return "";
                }
            })).toList();
            String first = tasks.getFirst().get();
            String second = tasks.getLast().get();
            String actual = readLock(paper.directory()).orElseThrow();
            assertTrue(List.of("leanprover/lean4:v4.80.0", "leanprover/lean4:v4.91.0-rc3").contains(actual));
            assertTrue(first.equals(actual) || second.equals(actual));
            assertTrue(first.isEmpty() || first.equals(actual));
            assertTrue(second.isEmpty() || second.equals(actual));
            assertEquals(initial + 1, Files.readAllLines(log).size());
        }
    }

    @Test void invalidExistingLocksCannotBeRepairedByChangingDefaults() throws IOException {
        var store = new PaperStore(root);
        var paper = store.create("A", "Tree counts");
        Path file = Files.createDirectories(paper.directory().resolve("lean")).resolve("lean-toolchain");
        for (String invalid : List.of("stable", "4.91.0-rc", "4.91.0-rc1\n4.9.0", " ".repeat(257) + "4.9.0")) {
            Files.writeString(file, invalid);
            assertThrows(IOException.class, () -> pinPending(store, paper.id(), choose("4.80.3"), offline()));
            assertEquals(invalid, Files.readString(file));
        }
    }

    @Test void reopenedPaperCannotAdoptAnotherPapersMutableLockThroughAHardLink() throws IOException {
        var store = new PaperStore(root);
        var paper = store.create("A", "Tree counts");
        var other = store.create("B", "Path counts");
        String pin = pinPending(store, other.id(), choose("4.81.0"), offline());
        Path source = other.directory().resolve("lean/lean-toolchain");
        Path lock = Files.createDirectories(paper.directory().resolve("lean")).resolve("lean-toolchain");
        Files.createLink(lock, source);
        var reopened = new PaperStore(root);
        assertThrows(IOException.class, () -> resolveForPaper(paper.directory(), latest(), null, offline()));
        assertThrows(IOException.class, () -> pinPending(reopened, paper.id(), choose("4.80.0"), offline()));
        assertTrue(Files.isSameFile(lock, source));
        assertEquals(pin + "\n", Files.readString(source));

        // After the player restores separate files, the original exact choices are usable again.
        Files.delete(lock);
        assertEquals(pin, readLock(other.directory()).orElseThrow());
        assertEquals("leanprover/lean4:v4.80.0", pinPending(reopened, paper.id(), choose("4.80.0"), offline()));
        assertEquals(pin, readLock(other.directory()).orElseThrow());
    }

    @Test void manualSelectionsRejectRelativePathsNetworkSharesAndAmbiguousTags() {
        for (String invalid : List.of("v4.91.0-rc0", "4.91.0-rc01", "4.91.0-rc", "v4.91.0-RC1", "rc1",
                "nightly-2030-02-29", "4.91", "4.91.0+other", "leanprover/lean3:v4.9.0")) {
            assertThrows(IllegalArgumentException.class, () -> choose(invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> local("stable", root));
        assertThrows(IllegalArgumentException.class, () -> local("4.91.0", Path.of("")));
        assertThrows(IllegalArgumentException.class, () -> local("4.91.0", Path.of("bin")));
        assertThrows(IllegalArgumentException.class, () -> new Selection("4.91.0", "//server/share"));
        assertEquals(choose("4.91.0-rc12"), choose("leanprover/lean4:v4.91.0-rc12"));
    }

    @Test void aDirectoryAliasCannotAssignAnotherPapersVersion() throws Exception {
        Path other = Files.createDirectory(root.resolve("other"));
        Path alias = root.resolve("alias");
        if (File.separatorChar == '\\') {
            var child = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    alias.toString(), other.toString()).start();
            assertEquals(0, child.waitFor());
        } else {
            Files.createSymbolicLink(alias, other);
        }
        try {
            assertThrows(IOException.class, () -> lock(alias, "v4.93.0"));
            assertThrows(IOException.class, () -> lock(alias.resolve("new-paper"), "v4.93.0"));
            assertFalse(Files.exists(other.resolve("lean")));
            assertFalse(Files.exists(other.resolve("new-paper")));
        } finally {
            Files.delete(alias);
        }
    }
}
