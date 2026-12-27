package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.laevateinn.StudioPageMarks.load;
import static com.xenoamess.cyan_potion.laevateinn.StudioPageMarks.toggle;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

class StudioPageMarksTest {
    private static final String PAPER = "Private_Paper-1";
    private static final String HASH = "ab".repeat(32);
    @TempDir Path home;
    private Path profile;
    private Path collection;

    @BeforeEach void setup() throws IOException {
        profile = home.resolve("本机玩家");
        collection = Files.createDirectory(home.resolve("Lævateinn 的论文"));
    }

    private List<Integer> pages() throws IOException {
        return load(profile, collection, PAPER, 1, HASH);
    }

    private List<Integer> mark(int page) throws IOException {
        return toggle(profile, collection, PAPER, 1, HASH, page);
    }

    private Path recordFile() throws IOException {
        try (var files = Files.list(profile.resolve("reading-bookmarks"))) {
            var data = files.filter(p -> !p.endsWith(".profile.lock")).toList();
            assertEquals(1, data.size());
            return data.getFirst();
        }
    }

    @Test void passiveReadAndSortedTogglesDoNotChangeTheLastReadingPosition() throws IOException {
        assertTrue(pages().isEmpty());
        assertFalse(Files.exists(profile));
        StudioLibraryMark.save(profile, collection, PAPER, 1, 2);
        assertEquals(List.of(9), mark(9));
        assertEquals(List.of(0, 9), mark(0));
        assertEquals(List.of(0, 3, 9), mark(3));
        var saved = pages();
        assertThrows(UnsupportedOperationException.class, () -> saved.add(7));
        var updated = mark(3);
        assertThrows(UnsupportedOperationException.class, updated::clear);
        assertEquals(List.of(0, 9), pages());
        assertEquals(List.of(0, 3, 9), saved);
        assertEquals(List.of(9), mark(0));
        assertTrue(mark(9).isEmpty());
        assertTrue(pages().isEmpty());
        assertEquals(new StudioLibraryMark.Mark(PAPER, 1, 2), StudioLibraryMark.load(profile, collection).orElseThrow());
        try (var files = Files.list(collection)) {
            assertTrue(files.findAny().isEmpty());
        }
        recordFile();
    }

    @Test void profilesCollectionsCaseSensitiveIdsEditionsAndActualPdfContentsAreIsolated() throws IOException {
        var other = home.resolve("other");
        var shelf = Files.createDirectory(home.resolve("another"));
        String changed = "cd".repeat(32);
        mark(21);
        Path file = recordFile();
        String contents = Files.readString(file);
        assertTrue(file.getFileName().toString().matches("[a-f0-9]{64}\\.tsv"));
        for (String secret : List.of(PAPER, HASH, collection.getFileName().toString(), profile.getFileName().toString())) {
            assertFalse(contents.contains(secret));
        }
        assertEquals(List.of(21), load(profile, collection.resolve("."), PAPER, 1, HASH));
        assertEquals(List.of(0), toggle(other, collection, PAPER, 1, HASH, 0));
        assertEquals(List.of(1), toggle(profile, shelf, PAPER, 1, HASH, 1));
        assertEquals(List.of(2), toggle(profile, collection, "private_paper-1", 1, HASH, 2));
        assertEquals(List.of(3), toggle(profile, collection, PAPER, 2, HASH, 3));
        assertEquals(List.of(4), toggle(profile, collection, PAPER, 1, changed, 4));
        assertEquals(List.of(21), pages());
        assertEquals(contents, Files.readString(file));
        // Moving a valid record to another edition cannot turn it into that edition's bookmarks.
        Path swapped;
        try (var files = Files.list(file.getParent())) {
            swapped = files.filter(p -> p.toString().endsWith(".tsv") && !p.equals(file)).findFirst().orElseThrow();
        }
        Files.write(file, Files.readAllBytes(swapped));
        assertThrows(IOException.class, this::pages);
        assertThrows(IOException.class, () -> mark(6));
    }

    @Test void invalidInputsFailBeforeOpeningTheProfile() throws IOException {
        for (String id : List.of("", "../bad", "ab/c", "bad.txt", "\t", "x".repeat(97))) {
            assertThrows(IOException.class, () -> toggle(profile, collection, id, 1, HASH, 0));
        }
        for (String digest : List.of("", HASH.substring(1), HASH + "0", "gg".repeat(32), HASH.toUpperCase())) {
            assertThrows(IOException.class, () -> toggle(profile, collection, PAPER, 1, digest, 0));
        }
        assertThrows(IOException.class, () -> mark(-1));
        assertThrows(IOException.class, () -> load(profile, collection, PAPER, 0, HASH));
        assertThrows(IOException.class, () -> toggle(profile, home.resolve("absent"), PAPER, 1, HASH, 0));
        assertThrows(IOException.class, () -> toggle(profile, Files.createFile(home.resolve("plain")), PAPER, 1, HASH, 0));
        assertThrows(IOException.class, () -> toggle(profile.resolve("../other"), collection, PAPER, 1, HASH, 0));
        assertFalse(Files.exists(profile));
    }

    @Test void damagedAndNoncanonicalRecordsBlockBothReadsAndUpdates() throws Exception {
        mark(9);
        Path file = recordFile();
        String valid = Files.readString(file);
        var broken = new ArrayList<>(List.of("", valid.stripTrailing(), valid.repeat(2), valid.replace("\t9\n", "\t8\n"),
                valid.replace("v1\t", "v2\t"), "x".repeat(4097)));
        for (String body : List.of("\t0\t0", "\t9\t3", "\t-1", "\t01", "\t+2", "\t2147483648", "\t")) {
            String check = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((file.getFileName() + body).getBytes(UTF_8)));
            broken.add("v1\t" + check + body + "\n");
        }
        for (String invalid : broken) {
            Files.writeString(file, invalid);
            assertThrows(IOException.class, this::pages);
            assertThrows(IOException.class, () -> mark(4));
            assertEquals(invalid, Files.readString(file));
        }
    }

    @Test void hardLinkedRecordsAndRedirectedDirectoriesAreNeverUsed() throws Exception {
        mark(0);
        Path file = recordFile();
        byte[] before = Files.readAllBytes(file);
        Path alias = Files.createLink(home.resolve("shared"), file);
        assertThrows(IOException.class, this::pages);
        assertThrows(IOException.class, () -> mark(4));
        assertArrayEquals(before, Files.readAllBytes(alias));
        Path link = home.resolve("redirected");
        if (java.io.File.separatorChar == '\\') {
            var process = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", link.toString(),
                    collection.toString()).start();
            assertEquals(0, process.waitFor());
        } else {
            Files.createSymbolicLink(link, collection);
        }
        try {
            assertThrows(IOException.class, () -> load(link, collection, PAPER, 1, HASH));
            assertThrows(IOException.class, () -> toggle(link, collection, PAPER, 1, HASH, 9));
            assertThrows(IOException.class, () -> toggle(profile, link, PAPER, 1, HASH, 9));
            try (var files = Files.list(collection)) {
                assertTrue(files.findAny().isEmpty());
            }
        } finally {
            Files.delete(link);
        }
    }

    @Test void windowsApplyEveryToggleToTheLatestSetAndAConflictingLockDoesNotOverwriteIt() throws Exception {
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<Future<List<Integer>>>();
            for (int i = 0; i < 16; i++) {
                int page = i < 12 ? i : 99;
                tasks.add(workers.submit(() -> {
                    start.await();
                    return mark(page);
                }));
            }
            start.countDown();
            for (var task : tasks) task.get(20, TimeUnit.SECONDS);
        }
        var expected = IntStream.range(0, 12).boxed().toList();
        assertEquals(expected, pages());
        Path file = recordFile();
        try (var channel = FileChannel.open(file.resolveSibling(".profile.lock"), WRITE);
             var held = channel.lock()) {
            assertTrue(held.isValid());
            assertThrows(IOException.class, () -> mark(42));
        }
        assertEquals(expected, pages());
        assertEquals(13, mark(42).size());
    }
}
