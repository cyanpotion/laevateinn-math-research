package com.xenoamess.cyan_potion.laevateinn.venues;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class VenueStoreTest {
    @TempDir Path dir;

    @Test void emptyTokensBindProfilePaperAndRevisionWithoutCreatingFiles() throws IOException {
        Path profile = dir.resolve("独立档案");
        var first = new VenueStore(profile, "Draft", "rev1");
        var initial = first.read();
        assertEquals("", initial.form());
        assertFalse(Files.exists(profile));
        for (var other : List.of(new VenueStore(dir, "Draft", "rev1"),
                new VenueStore(profile, "draft", "rev1"), new VenueStore(profile, "Draft", "rev2"))) {
            assertNotEquals(initial.token(), other.read().token());
            assertThrows(IOException.class, () -> other.save(initial.token(), "错误版本"));
            other.save(other.read().token(), "独立记录");
            assertEquals(initial, first.read());
        }
        String form = "来源=https://example.org/某刊\r\n费用=未知\n";
        first.save(initial.token(), form);
        var edited = new VenueStore(profile, "Draft", "rev1").read();
        assertEquals(form, edited.form());
        assertFalse(edited.toString().contains("某刊"));
        first.save(edited.token(), "");
        assertThrows(IOException.class, () -> first.save(initial.token(), "过期表单"));
        assertEquals("", first.read().form());
    }

    @Test void followUpRunsAfterReplacementBeforeUnlockAndNeverAfterConflict() throws IOException {
        var store = new VenueStore(dir, "A", "r1");
        String token = store.read().token();
        assertEquals("甲", store.save(token, "甲", () -> {
            try (var channel = FileChannel.open(dir.resolve("venues/write.lock"), StandardOpenOption.WRITE)) {
                assertThrows(OverlappingFileLockException.class, channel::tryLock);
            }
            return store.read().form();
        }));
        assertThrows(IOException.class, () -> store.save(token, "乙", () -> fail("unexpected follow-up")));
        assertThrows(IOException.class, () -> store.save(store.read().token(), "丙", () -> {
            throw new IOException("计划单独复核");
        }));
        assertEquals("丙", store.read().form());
    }

    @Test void simultaneousWindowsOnlySaveOneGeneration() throws Exception {
        var first = new VenueStore(dir, "A", "revision");
        var start = new CountDownLatch(1);
        String token = first.read().token();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts = List.of("甲", "乙").stream().map(value -> pool.submit(() -> {
                var window = new VenueStore(dir, "A", "revision");
                start.await();
                try {
                    window.save(token, value);
                    return value;
                } catch (IOException conflict) {
                    assertTrue(conflict.getMessage().contains("重开"));
                    return "";
                }
            })).toList();
            start.countDown();
            String result = attempts.getFirst().get() + attempts.getLast().get();
            assertTrue(List.of("甲", "乙").contains(result));
            assertEquals(result, first.read().form());
        }
    }

    @Test void damagedOrMisplacedFileIsNeverReplaced() throws IOException {
        var first = new VenueStore(dir, "A", "r1");
        first.save(first.read().token(), "政策");
        var token = first.read().token();
        Path file;
        try (var entries = Files.list(dir.resolve("venues"))) {
            file = entries.filter(path -> path.toString().endsWith(".txt")).findFirst().orElseThrow();
        }
        String original = Files.readString(file);
        var other = new VenueStore(dir, "A", "r2");
        other.save(other.read().token(), "政策");
        try (var entries = Files.list(file.getParent())) {
            var misplaced = entries.filter(p -> !p.equals(file) && p.toString().endsWith(".txt")).findFirst().orElseThrow();
            Files.writeString(file, Files.readString(misplaced));
        }
        assertThrows(IOException.class, first::read);
        for (String broken : List.of("", original + "\n", original.substring(0, original.length() - 1))) {
            Files.writeString(file, broken);
            assertThrows(IOException.class, first::read);
            assertThrows(IOException.class, () -> first.save(token, "不应覆盖"));
            assertEquals(broken, Files.readString(file));
        }
    }

    @Test void streamedRecordsReadAndWriteTheExistingDigestAndGenerationFormat() throws Exception {
        var sha = MessageDigest.getInstance("SHA-256");
        var hex = HexFormat.of();
        String key = hex.formatHex(sha.digest("Draft\0rev1".getBytes(UTF_8)));
        String text = "来源=手工核查\r\n费用=未知\n";
        String oldPayload = "e35afda3-68fc-4dfd-9f87-856e2f7d7ac2\n" + text;
        String digest = hex.formatHex(sha.digest((key + oldPayload).getBytes(UTF_8)));
        Path file = Files.createDirectory(dir.resolve("venues")).resolve(key + ".txt");
        Files.writeString(file, digest + "\n" + oldPayload);
        var store = new VenueStore(dir, "Draft", "rev1");
        assertEquals(text, store.read().form());
        String originalToken = hex.formatHex(sha.digest((file + "\0" + digest).getBytes(UTF_8)));
        store.save(originalToken, text);
        var fields = Files.readString(file).split("\n", 2);
        assertNotEquals(oldPayload, fields[1]);
        assertEquals(text, fields[1].split("\n", 2)[1]);
        assertEquals(hex.formatHex(sha.digest((key + fields[1]).getBytes(UTF_8))), fields[0]);
    }

    @Test void multiMegabyteFormPreservesUnicodeLineEndingsAndGeneration() throws IOException {
        var store = new VenueStore(dir, "A", "rev");
        String token = store.read().token();
        String content = "测".repeat(2_100_000) + "\r\n末行🧪\n";
        store.save(token, content);
        var fresh = new VenueStore(dir, "A", "rev");
        assertEquals(content, fresh.read().form());
        assertThrows(IOException.class, () -> store.save(token, "旧表单"));
        assertEquals(content, fresh.read().form());
    }

    @Test void invalidInputAndNonDirectoryCannotReplaceOtherData() throws IOException {
        assertThrows(IOException.class, () -> new VenueStore(dir, "../escape", "revision"));
        var store = new VenueStore(dir, "A", "rev");
        String token = store.read().token();
        assertThrows(IOException.class, () -> store.save(token, "\ud800"));
        Path occupied = Files.writeString(dir.resolve("venues"), "保留");
        assertThrows(IOException.class, store::read);
        assertThrows(IOException.class, () -> store.save(token, "错误写入"));
        assertEquals("保留", Files.readString(occupied));
    }
}
