package com.xenoamess.cyan_potion.laevateinn.claims;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ClaimStoreTest {
    @TempDir Path root;

    @Test void unopenedProfileIsNotCreatedByReadsAndFormsRemainDistinct() throws IOException {
        Path profile = root.resolve("玩家");
        ClaimStore store = new ClaimStore(profile);
        assertEquals("", store.read("A", 1));
        assertFalse(Files.exists(profile));
        String body = "命题 α ∈ ℕ\r\n𝑋\n";
        store.write("A", 1, "", body);
        store.write("a", 1, "", "note");
        store.write("A", 2, "", "next");
        ClaimStore reloaded = new ClaimStore(profile);
        assertEquals(body, reloaded.read("A", 1));
        assertEquals("note", reloaded.read("a", 1));
        assertEquals("next", reloaded.read("A", 2));
        assertEquals("", reloaded.read("A", 3));
    }

    @Test void staleSubmissionDoesNotReplaceTheWinnerEvenAcrossInstances() throws Exception {
        var initial = new ClaimStore(root);
        initial.write("paper", 1, "", "old");
        var start = new CyclicBarrier(2);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = List.of("first", "second").stream().map(value -> threads.submit(() -> {
                var store = new ClaimStore(root);
                var before = store.read("paper", 1);
                start.await(10, TimeUnit.SECONDS);
                try {
                    store.write("paper", 1, before, value);
                    return value;
                } catch (IOException conflict) {
                    return "";
                }
            })).toList();
            var winner = results.get(0).get() + results.get(1).get();
            assertTrue(List.of("first", "second").contains(winner));
            assertThrows(IOException.class, () -> initial.write("paper", 1, "old", "stale"));
            assertEquals(winner, initial.read("paper", 1));
        }
    }

    @Test void heldLockAndInvalidInputLeaveExistingCopiesUntouched() throws Exception {
        var store = new ClaimStore(root);
        store.write("paper", 1, "", "old");
        Path guard = find(".lock");
        try (var channel = FileChannel.open(guard, java.nio.file.StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertThrows(IOException.class, () -> store.write("paper", 1, "old", "busy"));
        }
        for (String id : List.of("..", "../else", "C:", "a\\b", "x".repeat(97))) {
            assertThrows(IOException.class, () -> store.read(id, 1));
            assertThrows(IOException.class, () -> store.write(id, 1, "", "bad"));
        }
        assertThrows(IOException.class, () -> store.write("paper", 0, "", "new"));
        assertThrows(IOException.class, () -> store.write("paper", 1, "old", "\uD800"));
        assertThrows(IOException.class, () -> store.write("paper", 1, "old", ""));
        assertEquals("old", store.read("paper", 1));
        store.write("paper", 1, "old", "changed");
        assertEquals("changed", store.read("paper", 1));
    }

    @Test void brokenOrAliasedFormIsNeverTreatedAsMissing() throws IOException {
        var store = new ClaimStore(root);
        store.write("paper", 1, "", "initial");
        Path file = find(".txt");
        var invalidTail = new byte[4 * 1024 * 1024 + 1];
        invalidTail[invalidTail.length - 1] = (byte) 0xff;
        for (var corrupt : List.of(new byte[0], new byte[]{(byte) 0xff}, invalidTail)) {
            Files.write(file, corrupt);
            assertThrows(IOException.class, () -> store.read("paper", 1));
            assertThrows(IOException.class, () -> store.write("paper", 1, "", "replacement"));
            assertEquals(corrupt.length, Files.size(file));
        }
        Files.delete(file);
        Path other = Files.writeString(root.resolve("original"), "unrelated");
        Files.createLink(file, other);
        assertThrows(IOException.class, () -> store.read("paper", 1));
        assertThrows(IOException.class, () -> store.write("paper", 1, "unrelated", "replacement"));
        assertTrue(Files.isSameFile(other, file));
    }

    @Test void formalizationRecordsCanGrowPastTheGeneralProfileLimitAndStillDetectStaleWrites() throws IOException {
        String record = "a".repeat(16 * 1024 * 1024) + "\nlast";
        var store = new ClaimStore(root);
        store.write("paper", 1, "", record);
        var reopened = new ClaimStore(root);
        assertTrue(record.equals(reopened.read("paper", 1)));
        assertThrows(IOException.class, () -> reopened.write("paper", 1, "stale", "overwrite"));
        store.write("paper", 1, record, "updated");
        assertEquals("updated", reopened.read("paper", 1));
    }

    @Test void directoryRedirectsAreRejectedBeforeCreatingAnythingOutside() throws Exception {
        var store = new ClaimStore(root);
        Path folder = root.resolve("claims");
        Path other = Files.createDirectory(root.resolve("outside"));
        if (java.io.File.separatorChar == '\\') {
            var command = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    folder.toString(), other.toString()).start();
            assertEquals(0, command.waitFor());
        } else {
            Files.createSymbolicLink(folder, other);
        }
        try {
            assertThrows(IOException.class, () -> store.read("paper", 1));
            assertThrows(IOException.class, () -> store.write("paper", 1, "", "value"));
            try (var directory = Files.list(other)) {
                assertEquals(0, directory.count());
            }
        } finally {
            Files.delete(folder);
        }
    }

    private Path find(String suffix) throws IOException {
        try (var files = Files.list(root.resolve("claims"))) {
            return files.filter(f -> f.getFileName().toString().endsWith(suffix)).findFirst().orElseThrow();
        }
    }
}
