package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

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

class ManuscriptScratchTest {
    @TempDir Path profile;
    private static final String PAPER = "test-paper";
    private static final String ACCOUNT = "first-account";
    private static final String ORIGINAL = "Every edge has two endpoints.";
    private static final String PARTIAL = "  # Paths\r\n\r\nLet 𝑛 be even.\tThen $x = \\frac{";

    private ManuscriptScratch scratch(int step, String revision) throws IOException {
        return new ManuscriptScratch(profile, PAPER, revision, ACCOUNT, "DIRECT", step);
    }

    private List<Path> records() throws IOException {
        try (var files = Files.list(profile.resolve("manuscript-scratch"))) {
            return files.filter(p -> p.toString().endsWith(".bin")).toList();
        }
    }

    @Test void openingNeedsNoPublishedEditionAndStoresOnlyTheUnfinishedBody() throws IOException {
        String revision = "opening-" + PAPER;
        var workspace = scratch(1, revision);
        assertTrue(workspace.load().isEmpty());
        assertTrue(Files.notExists(profile.resolve("manuscript-scratch")));
        workspace.save(PARTIAL);
        assertEquals(PARTIAL, scratch(1, revision).load().orElseThrow());
        assertTrue(scratch(1, "v1").load().isEmpty());
        assertThrows(IOException.class, () -> scratch(1, "opening-other"));
        assertThrows(IOException.class, () -> scratch(3, revision));
        try (var files = Files.list(profile)) {
            assertEquals(List.of(profile.resolve("manuscript-scratch")), files.toList());
        }
        var record = records().getFirst();
        assertTrue(record.getFileName().toString().matches("[0-9a-f]{64}\\.bin"));
        for (var value : List.of(PAPER, ACCOUNT, "DIRECT", profile.toString(), revision))
            assertFalse(Files.readString(record).contains(value));
    }

    @Test void revisionsStepsAccountsAndHarnessesStayIndependent() throws IOException {
        for (int step : List.of(1, 3, 5, 6)) {
            var workspace = scratch(step, "v1");
            assertTrue(workspace.load().isEmpty());
            workspace.save("Round " + step);
        }
        for (int step : List.of(1, 3, 5, 6))
            assertEquals("Round " + step, scratch(step, "v1").load().orElseThrow());
        assertTrue(scratch(3, "v2").load().isEmpty());
        assertTrue(new ManuscriptScratch(profile, "other", "v1", ACCOUNT, "DIRECT", 3).load().isEmpty());
        assertTrue(new ManuscriptScratch(profile, PAPER, "v1", "second", "DIRECT", 3).load().isEmpty());
        assertTrue(new ManuscriptScratch(profile, PAPER, "v1", ACCOUNT, "CODEX", 3).load().isEmpty());
        for (int step : List.of(-1, 0, 2, 4, 7)) assertThrows(IOException.class, () -> scratch(step, "v1"));
        for (String revision : List.of("", " ", "v1\0x", "\ud800"))
            assertThrows(IOException.class, () -> scratch(5, revision));
    }

    @Test void revertingIsAllowedButAStaleWindowMustReloadFirst() throws IOException {
        var first = scratch(5, "v1");
        var second = scratch(5, "v1");
        assertTrue(first.load().isEmpty());
        assertTrue(second.load().isEmpty());
        first.save(PARTIAL);
        assertThrows(IOException.class, () -> second.save(ORIGINAL));
        assertEquals(PARTIAL, second.load().orElseThrow());
        first.save(PARTIAL + "x}{2}$.");
        assertThrows(IOException.class, () -> second.save(ORIGINAL));
        first.save(ORIGINAL);
        assertEquals(ORIGINAL, second.load().orElseThrow());
        assertEquals(1, records().size());
    }

    @Test void unsafeBodyDoesNotDisplaceTheLastRecoverableDraft() throws IOException {
        var workspace = scratch(6, "v1");
        workspace.save(ORIGINAL);
        for (String text : List.of("", " \t", "private\0test", "private\u202etest", "private\u200btest",
                "private\u2028test", "private\ud800test", "\\affiliation{Private}", "api_key=private-test",
                "C:\\Users\\private-test", "Author: Ada Example")) {
            var failure = assertThrows(IOException.class, () -> workspace.save(text));
            assertFalse(failure.getMessage().contains("private-test"));
        }
        assertThrows(IOException.class, () -> workspace.save(null));
        assertEquals(ORIGINAL, scratch(6, "v1").load().orElseThrow());
    }

    @Test void evenAnIntactChecksumNeedsFreshPrivacyReview() throws Exception {
        var workspace = scratch(3, "v1");
        workspace.save(ORIGINAL);
        Path record = records().getFirst();
        String key = record.getFileName().toString().substring(0, 64);
        String body = "password=private-test";
        String checksum = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest((key + "\n" + body).getBytes(UTF_8)));
        Files.writeString(record, "manuscript-scratch-v1\t" + key + "\t" + checksum + "\n" + body);
        var failure = assertThrows(IOException.class, () -> scratch(3, "v1").load());
        assertTrue(failure.getMessage().contains("私人信息"));
        assertFalse(failure.getMessage().contains("private-test"));
        assertThrows(IOException.class, () -> workspace.save(ORIGINAL));
        Files.write(record, new byte[]{(byte) 0xff});
        assertThrows(IOException.class, workspace::load);
    }

    @Test void copiedAndHardLinkedRecordsAreRejectedBeforeReadOrReplacement() throws IOException {
        var first = scratch(3, "v1");
        first.save(PARTIAL);
        Path record = records().getFirst();
        var other = new ManuscriptScratch(profile, PAPER, "v1", "other", "DIRECT", 3);
        other.save(ORIGINAL);
        var misplaced = records().stream().filter(p -> !p.equals(record)).findFirst().orElseThrow();
        byte[] prior = Files.readAllBytes(record);
        Files.write(misplaced, prior);
        assertThrows(IOException.class, other::load);
        assertThrows(IOException.class, () -> other.save(ORIGINAL));
        assertArrayEquals(prior, Files.readAllBytes(misplaced));
        Files.createLink(profile.resolve("linked"), record);
        assertThrows(IOException.class, first::load);
        assertThrows(IOException.class, () -> first.save(ORIGINAL));
        assertArrayEquals(prior, Files.readAllBytes(record));
    }
}
