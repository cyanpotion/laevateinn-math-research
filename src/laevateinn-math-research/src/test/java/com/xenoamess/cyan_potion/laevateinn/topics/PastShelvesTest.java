package com.xenoamess.cyan_potion.laevateinn.topics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.APPEND;
import static org.junit.jupiter.api.Assertions.*;

class PastShelvesTest {
    private static final int OLD_LIMIT = 16 * 1024 * 1024;
    private static final int OLD_ROWS = OLD_LIMIT / 65;
    @TempDir Path profile;

    private Path history() throws IOException {
        return Files.createDirectories(profile.resolve("topic-history")).resolve("known-v1.sha256");
    }

    private static String row(int i) {
        return "0".repeat(56) + HexFormat.of().toHexDigits(i);
    }

    private static byte[] checksum(Path file) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var stream = new DigestInputStream(Files.newInputStream(file), digest)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        return digest.digest();
    }

    private TopicPool openPool() throws IOException {
        return new TopicPool(profile, Path.of("math_research_public"));
    }

    @Test
    void concurrentSavesCrossTheOldBoundaryWithoutLosingHistoryOrIgnoringTailDamage() throws Exception {
        Path file = history();
        try (var writer = Files.newBufferedWriter(file, US_ASCII)) {
            for (int i = 0; i < OLD_ROWS; i++) writer.append(row(i)).append('\n');
        }
        assertEquals(OLD_ROWS * 65L, Files.size(file));
        var left = openPool();
        var right = openPool();
        var start = new CyclicBarrier(2);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> {
                start.await();
                left.rememberShelf(List.of("甲", "共-同", ""));
                return null;
            });
            var second = workers.submit(() -> {
                start.await();
                right.rememberShelf(List.of("乙", "共同", "乙"));
                return null;
            });
            first.get();
            second.get();
        }
        assertTrue(Files.size(file) > OLD_LIMIT);
        assertEquals((OLD_ROWS + 3) * 65L, Files.size(file));
        var reopened = openPool();
        var card = reopened.add("新题", "共 同？");
        assertTrue(reopened.knownOnPastShelf(card));
        checkMatches();
        try (var reader = Files.newBufferedReader(file, US_ASCII)) {
            for (int i = 0; i < OLD_ROWS; i++) assertEquals(row(i), reader.readLine());
            var added = reader.lines().toList();
            assertEquals(3, added.size());
            assertEquals(added.stream().distinct().sorted().toList(), added);
        }

        // A duplicate beyond the old read boundary must also stop the next save.
        Files.writeString(file, row(0) + "\n", US_ASCII, APPEND);
        var original = checksum(file);
        assertThrows(IOException.class, () -> reopened.knownOnPastShelf(card));
        assertThrows(IOException.class, () -> reopened.rememberShelf(List.of("新题")));
        assertArrayEquals(original, checksum(file));
    }

    private void checkMatches() throws IOException {
        var reopened = PastShelves.read(profile);
        for (String key : List.of("甲", "乙", "共同")) assertTrue(reopened.matches(key));
        assertFalse(reopened.matches("新题"));
        assertFalse(reopened.matches(""));
    }

    @Test
    void legacyRowsNeedNotBeSortedAndStillUseLowercaseUtf8Fingerprints() throws Exception {
        assertTrue(PastShelves.read(profile).isEmpty());
        var file = history();
        var digest = MessageDigest.getInstance("SHA-256").digest("旧题".getBytes(UTF_8));
        String old = HexFormat.of().formatHex(digest);
        String unsorted = old + "\n" + row(0) + "\n";
        Files.writeString(file, unsorted, US_ASCII);
        assertTrue(PastShelves.read(profile).matches("旧题"));
        assertEquals(unsorted, Files.readString(file));
        PastShelves.remember(profile, List.of("旧题", "", "旧题"));
        assertEquals(row(0) + "\n" + old + "\n", Files.readString(file));
    }

    @Test
    void malformedRecordsRemainUntouched() throws Exception {
        var file = history();
        for (String bad : List.of("", row(1), row(1) + "\r\n", "A".repeat(64) + "\n",
                "g".repeat(64) + "\n", "é".repeat(32) + "\n", row(0) + "\n" + row(0) + "\n")) {
            Files.writeString(file, bad);
            assertThrows(IOException.class, () -> PastShelves.read(profile));
            assertThrows(IOException.class, () -> PastShelves.remember(profile, List.of("新题")));
            assertEquals(bad, Files.readString(file));
        }
    }
}
