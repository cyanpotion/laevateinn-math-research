package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch.Draft;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProofScratchTest {
    @TempDir Path root;
    private static final String ACCOUNT = "local-test-account";
    private static final String CHALLENGE = "theorem A (n : ℕ) : n = n := by sorry\r\n";
    private static final String SOLUTION = "theorem A (n : ℕ) : n = n := by rfl\n";
    private static final Draft BOTH = new Draft(CHALLENGE, SOLUTION);

    private ProofScratch scratch() throws IOException {
        return new ProofScratch(root, "paper", "v1", ACCOUNT, "DIRECT");
    }

    private List<Path> records() throws IOException {
        try (var files = Files.list(root.resolve("proof-scratch"))) {
            return files.filter(p -> p.toString().endsWith(".bin")).toList();
        }
    }

    @Test void partialAndCompleteModulesRoundTripExactlyAndStayLocal() throws IOException {
        assertTrue(scratch().load().isEmpty());
        assertTrue(Files.notExists(root.resolve("proof-scratch")));
        for (Draft draft : List.of(new Draft(CHALLENGE, ""), new Draft("", SOLUTION), BOTH)) {
            scratch().save(draft);
            assertEquals(draft, scratch().load().orElseThrow());
            assertFalse(draft.toString().contains("theorem"));
            assertEquals(1, records().size());
        }
        try (var files = Files.list(root)) {
            assertEquals(List.of(root.resolve("proof-scratch")), files.toList());
        }
        var record = records().getFirst();
        assertTrue(record.getFileName().toString().matches("[0-9a-f]{64}\\.bin"));
        assertFalse(Files.readString(record).contains(ACCOUNT));
    }

    @Test void identityIsBoundInsideTheRecordAsWellAsInItsName() throws IOException {
        scratch().save(BOTH);
        Path first = records().getFirst();
        var second = new ProofScratch(root, "paper", "v1", "another", "DIRECT");
        for (var other : List.of(second, new ProofScratch(root, "paper", "v1", ACCOUNT, "CODEX"),
                new ProofScratch(root, "paper", "v2", ACCOUNT, "DIRECT"),
                new ProofScratch(root, "other", "v1", ACCOUNT, "DIRECT"))) assertTrue(other.load().isEmpty());
        second.save(new Draft(CHALLENGE, ""));
        Path other = records().stream().filter(p -> !p.equals(first)).findFirst().orElseThrow();
        byte[] foreign = Files.readAllBytes(first);
        Files.write(other, foreign);
        assertThrows(IOException.class, second::load);
        assertThrows(IOException.class, () -> second.save(BOTH));
        assertArrayEquals(foreign, Files.readAllBytes(other));
        assertEquals(BOTH, scratch().load().orElseThrow());
        for (var invalid : List.of("", " ", "account\0DIRECT", "\ud800"))
            assertThrows(IOException.class, () -> new ProofScratch(root, "paper", "v1", invalid, "DIRECT"));
    }

    @Test void unsafeDraftsCannotReplaceTheLastGoodCopy() throws IOException {
        scratch().save(BOTH);
        for (var bad : List.of(new Draft("", ""), new Draft(null, SOLUTION), new Draft("bad\0split", ""),
                new Draft("⊢".repeat(350_000) + "\0", ""), new Draft("", "x".repeat(1024 * 1024 + 1) + "\t"),
                new Draft(CHALLENGE + "-- x\ty", ""), new Draft("", SOLUTION + "-- \u200b"),
                new Draft("-- C:\\Users\\local\\data", ""), new Draft("", "-- api_key=private-test"),
                new Draft("", "-- \\affiliation{Example}"))) {
            var failure = assertThrows(IOException.class, () -> scratch().save(bad));
            assertFalse(failure.getMessage().contains("private-test"));
        }
        assertEquals(BOTH, scratch().load().orElseThrow());
    }

    @Test void restoringChecksTheContentEvenWithACorrectChecksum() throws Exception {
        scratch().save(BOTH);
        Path record = records().getFirst();
        String key = record.getFileName().toString().substring(0, 64);
        String body = CHALLENGE + "\0-- password=private-test\n";
        String checksum = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest((key + "\n" + body).getBytes(UTF_8)));
        Files.writeString(record, "proof-scratch-v1\t" + key + "\t" + checksum + "\n" + body);
        var failure = assertThrows(IOException.class, () -> scratch().load());
        assertTrue(failure.getMessage().contains("私人信息"));
        assertFalse(failure.getMessage().contains("private-test"));
        Files.writeString(record, "broken");
        assertThrows(IOException.class, () -> scratch().load());
        assertThrows(IOException.class, () -> scratch().save(BOTH));
        assertEquals("broken", Files.readString(record));
    }

    @Test void hardLinksDenyBothReadAndReplacement() throws IOException {
        scratch().save(BOTH);
        Path record = records().getFirst();
        byte[] bytes = Files.readAllBytes(record);
        Path copy = Files.createLink(root.resolve("linked"), record);
        assertThrows(IOException.class, () -> scratch().load());
        assertThrows(IOException.class, () -> scratch().save(new Draft("", SOLUTION)));
        assertArrayEquals(bytes, Files.readAllBytes(copy));
    }
}
