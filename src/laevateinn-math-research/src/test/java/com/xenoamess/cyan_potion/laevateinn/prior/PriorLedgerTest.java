package com.xenoamess.cyan_potion.laevateinn.prior;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PriorLedgerTest {
    private static final String SHA = "a".repeat(64);
    @TempDir Path temp;

    @Test void absentReadIsPassiveAndRevisionsAreIndependent() throws Exception {
        var profile = temp.resolve("player");
        assertEquals("", PriorLedger.read(profile, "A", 1, SHA));
        assertTrue(Files.notExists(profile));
        String first = "前作范围\r\n差异 ∀ ∈\n";
        PriorLedger.write(profile, "A", 1, SHA, "", first);
        PriorLedger.write(profile, "a", 1, SHA, "", "second");
        assertEquals(first, PriorLedger.read(profile, "A", 1, SHA));
        assertEquals("second", PriorLedger.read(profile, "a", 1, SHA));
        assertEquals("", PriorLedger.read(profile, "A", 2, SHA));
        assertEquals("", PriorLedger.read(profile, "A", 1, "b".repeat(64)));
        PriorLedger.write(profile, "A", 1, SHA, first, "新内容");
        assertEquals("新内容", PriorLedger.read(profile, "A", 1, SHA));
    }

    @Test void competingWindowsCannotReplaceTheSameSnapshot() throws Exception {
        PriorLedger.write(temp, "note", 1, SHA, "", "old");
        var ready = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> save(ready, "left"));
            var b = pool.submit(() -> save(ready, "right"));
            boolean left = a.get(10, TimeUnit.SECONDS);
            assertNotEquals(left, b.get(10, TimeUnit.SECONDS));
            assertEquals(left ? "left" : "right", PriorLedger.read(temp, "note", 1, SHA));
        }
    }

    private boolean save(CyclicBarrier ready, String decision) throws Exception {
        ready.await(5, TimeUnit.SECONDS);
        try {
            PriorLedger.write(temp, "note", 1, SHA, "old", decision);
            return true;
        } catch (IOException changed) {
            return false;
        }
    }

    @Test void damagedOrMisplacedEvidenceIsNeverSilentlyReplaced() throws Exception {
        PriorLedger.write(temp, "p", 1, SHA, "", "first");
        PriorLedger.write(temp, "p", 2, SHA, "", "second");
        try (var files = Files.list(temp.resolve("prior"))) {
            var sheets = files.filter(f -> f.toString().endsWith(".txt")).toList();
            assertEquals(2, sheets.size());
            Files.copy(sheets.getFirst(), sheets.getLast(), StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(sheets.getFirst(), "truncated");
            for (int edition : new int[] { 1, 2 }) {
                assertThrows(IOException.class, () -> PriorLedger.read(temp, "p", edition, SHA));
                assertThrows(IOException.class, () -> PriorLedger.write(temp, "p", edition, SHA, "", "new"));
            }
            assertEquals("truncated", Files.readString(sheets.getFirst()));
        }
    }

    @Test void unsafeOrMalformedInputsCannotChangeArchive() throws Exception {
        assertThrows(IOException.class, () -> PriorLedger.write(temp, "../outside", 1, SHA, "", "unsafe"));
        assertThrows(IOException.class, () -> PriorLedger.read(temp, "p", 0, SHA));
        assertThrows(IOException.class, () -> PriorLedger.read(temp, "p", 1, "../"));
        assertTrue(Files.notExists(temp.resolve("prior")));
        PriorLedger.write(temp, "p", 1, SHA, "", "saved");
        assertThrows(IOException.class, () -> PriorLedger.write(temp, "p", 1, SHA, "saved", null));
        assertThrows(IOException.class, () -> PriorLedger.write(temp, "p", 1, SHA, "saved", "invalid\ud800"));
        assertEquals("saved", PriorLedger.read(temp, "p", 1, SHA));
    }

    @Test void multibyteBodyBeyondTwoMiBPreservesTheOriginalArchiveFormat() throws Exception {
        String body = "字".repeat(800_000) + "\r\n∃ 𝔸";
        PriorLedger.write(temp, "p", 1, SHA, "", body);
        assertEquals(body, PriorLedger.read(temp, "p", 1, SHA));
        try (var files = Files.list(temp.resolve("prior"))) {
            Path file = files.filter(path -> path.toString().endsWith(".txt")).findFirst().orElseThrow();
            var sha = java.security.MessageDigest.getInstance("SHA-256");
            String expected = java.util.HexFormat.of().formatHex(sha.digest(
                    (file.getFileName() + "\n" + body).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            assertEquals(expected + "\n" + body, Files.readString(file));
            Files.writeString(file, expected + "\n" + body + "!");
            assertThrows(IOException.class, () -> PriorLedger.read(temp, "p", 1, SHA));
            assertThrows(IOException.class, () -> PriorLedger.write(temp, "p", 1, SHA, body, "new"));
            assertEquals(expected + "\n" + body + "!", Files.readString(file));
        }
    }
}
