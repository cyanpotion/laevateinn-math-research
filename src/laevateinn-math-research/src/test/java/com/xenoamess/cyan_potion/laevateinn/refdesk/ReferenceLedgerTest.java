package com.xenoamess.cyan_potion.laevateinn.refdesk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.refdesk.ReferenceLedger.read;
import static com.xenoamess.cyan_potion.laevateinn.refdesk.ReferenceLedger.save;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ReferenceLedgerTest {
    private static final String DIGEST = "ab".repeat(32);
    @TempDir Path temp;

    @Test void isolatesPaperEditionAndDigestWithoutWritingOnRead() throws IOException {
        Path profile = temp.resolve("player");
        assertEquals("", read(profile, "A", 1, DIGEST));
        assertFalse(Files.exists(profile));
        String text = "引文一\t第 13 页\np. 12 → p. 13\r\n";
        save(profile, "A", 1, DIGEST, "", text);
        assertEquals(text, read(profile, "A", 1, DIGEST));
        assertEquals("", read(profile, "a", 1, DIGEST));
        assertEquals("", read(profile, "A", 2, DIGEST));
        assertEquals("", read(profile, "A", 1, "ac".repeat(32)));
        save(profile, "A", 1, DIGEST, text, "已订正");
        assertThrows(IOException.class, () -> save(profile, "A", 1, DIGEST, text, "陈旧编辑"));
        assertEquals("已订正", read(profile, "A", 1, DIGEST));
    }

    @Test void growsPastTheOldByteLimitAndStillRejectsMalformedUtf8AtTheEnd() throws IOException {
        String previous = "文".repeat(174762) + "ab";
        save(temp, "A", 1, DIGEST, "", previous);
        assertEquals(previous, read(temp, "A", 1, DIGEST));
        String next = previous + "末行𐐀";
        save(temp, "A", 1, DIGEST, previous, next);
        assertThrows(IOException.class, () -> save(temp, "A", 1, DIGEST, next, next + "\ud800"));
        assertEquals(next, read(temp, "A", 1, DIGEST));
    }

    @Test void readsAndReplacesTablesBeyondTheOrdinaryProfileQuota() throws IOException {
        String table = "x".repeat(16 * 1024 * 1024) + "tail";
        save(temp, "A", 1, DIGEST, "", table);
        assertEquals(table, read(temp, "A", 1, DIGEST));
        save(temp, "A", 1, DIGEST, table, "updated");
        assertEquals("updated", read(temp, "A", 1, DIGEST));
    }

    @Test void onlyOneRacingEditCanUseTheSameBaseline() throws Exception {
        save(temp, "A", 1, DIGEST, "", "old");
        var barrier = new CyclicBarrier(2);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var edits = List.of("first", "second").stream().map(value -> workers.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                try {
                    save(temp, "A", 1, DIGEST, "old", value);
                    return value;
                } catch (IOException conflict) {
                    assertTrue(conflict.getMessage().contains("已更新"));
                    return "";
                }
            })).toList();
            String first = edits.getFirst().get(10, TimeUnit.SECONDS);
            String second = edits.getLast().get(10, TimeUnit.SECONDS);
            assertNotEquals(first.isEmpty(), second.isEmpty());
            assertEquals(first + second, read(temp, "A", 1, DIGEST));
        }
    }

    @Test void rejectsDamagedOrSwappedEvidenceAndKeepsTheOriginal() throws IOException {
        save(temp, "A", 1, DIGEST, "", "old");
        Path file = onlyRecord();
        String record = Files.readString(file);
        Files.writeString(file, record.replace("old", "new"));
        assertThrows(IOException.class, () -> read(temp, "A", 1, DIGEST));
        assertThrows(IOException.class, () -> save(temp, "A", 1, DIGEST, "new", "another"));
        assertEquals(record.replace("old", "new"), Files.readString(file));
        Files.writeString(file, record);
        save(temp, "A", 2, DIGEST, "", "next");
        try (var files = Files.newDirectoryStream(temp.resolve("reference-desk"), "*.txt")) {
            for (Path other : files) if (!other.equals(file)) Files.writeString(other, record);
        }
        assertThrows(IOException.class, () -> read(temp, "A", 2, DIGEST));
    }

    private Path onlyRecord() throws IOException {
        try (var files = Files.newDirectoryStream(temp.resolve("reference-desk"), "*.txt")) {
            return files.iterator().next();
        }
    }

    @Test void refusesValidButHardLinkedEvidenceEvenForAWritersExistingSnapshot() throws IOException {
        save(temp, "A", 1, DIGEST, "", "old");
        String openWindow = read(temp, "A", 1, DIGEST);
        Path file = onlyRecord();
        String original = Files.readString(file);
        Path alias = Files.createLink(temp.resolve("outside.txt"), file);
        assertThrows(IOException.class, () -> read(temp, "A", 1, DIGEST));
        assertThrows(IOException.class, () -> save(temp, "A", 1, DIGEST, openWindow, "new"));
        assertTrue(Files.isSameFile(alias, file));
        assertEquals(original, Files.readString(alias));
        Files.delete(alias);
        assertEquals(openWindow, read(temp, "A", 1, DIGEST));
    }

    @Test void legacyFileRemainsReadableAndGetsPrivatePermissionsOnReplacement() throws Exception {
        // Older releases wrote the same header under directory-inherited permissions.
        var hash = MessageDigest.getInstance("SHA-256");
        var hex = HexFormat.of();
        String name = hex.formatHex(hash.digest(("A\n1\n" + DIGEST).getBytes(UTF_8))) + ".txt";
        Path file = Files.createDirectory(temp.resolve("reference-desk")).resolve(name);
        String checksum = hex.formatHex(hash.digest("old".getBytes(UTF_8)));
        Files.writeString(file, name + "\t" + checksum + "\nold");
        String opened = read(temp, "A", 1, DIGEST);
        assertEquals("old", opened);
        save(temp, "A", 1, DIGEST, opened, "new");
        assertEquals("new", read(temp, "A", 1, DIGEST));
        var acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (acl == null) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        } else {
            var owner = acl.getOwner();
            assertTrue(acl.getAcl().stream().anyMatch(e -> e.type() == AclEntryType.ALLOW && e.principal().equals(owner)));
            assertFalse(acl.getAcl().stream().anyMatch(e -> e.type() == AclEntryType.ALLOW && !e.principal().equals(owner)));
        }
    }

    @Test void refusesUnsafeKeysAndDirectoryRedirection() throws Exception {
        assertThrows(IOException.class, () -> read(temp, "../x", 1, DIGEST));
        assertThrows(IOException.class, () -> read(temp, "A", 0, DIGEST));
        assertThrows(IOException.class, () -> read(temp, "A", 1, "bad"));
        save(temp, "A", 1, DIGEST, "", "old");
        String openWindow = read(temp, "A", 1, DIGEST);
        Path alias = temp.resolve("reference-desk");
        Path outside = Files.move(alias, temp.resolve("outside"));
        if (java.io.File.separatorChar == '\\') {
            var process = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    alias.toString(), outside.toString()).start();
            assertEquals(0, process.waitFor());
        } else {
            Files.createSymbolicLink(alias, outside);
        }
        try {
            assertThrows(IOException.class, () -> read(temp, "A", 1, DIGEST));
            assertThrows(IOException.class, () -> save(temp, "A", 1, DIGEST, openWindow, "new"));
            assertThrows(IOException.class, () -> save(temp, "A", 2, DIGEST, "", "new"));
        } finally {
            Files.delete(alias);
            Files.move(outside, alias);
        }
        assertEquals(openWindow, read(temp, "A", 1, DIGEST));
        assertEquals("", read(temp, "A", 2, DIGEST));
    }
}
