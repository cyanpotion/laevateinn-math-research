package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StageHistoryTest {
    private static final String PAPER = "local-paper";
    private static final String ACCOUNT = "local-account";
    @TempDir Path profile;

    private void append(String request, String revision, String answer, String diagnostics) throws IOException {
        StageHistory.append(profile, PAPER, 4, ACCOUNT, "CODEX", request, revision, answer, diagnostics);
    }

    private String read() throws IOException {
        return StageHistory.read(profile, PAPER, 4, ACCOUNT, "CODEX");
    }

    private boolean contains(String request, String revision) throws IOException {
        return StageHistory.containsRequest(profile, PAPER, 4, ACCOUNT, "CODEX", request, revision);
    }

    private Optional<String> preceding(String request, String revision) throws IOException {
        return StageHistory.precedingAnswer(profile, PAPER, 4, ACCOUNT, "CODEX", request, revision);
    }

    private List<Path> records() throws IOException {
        try (var files = Files.list(profile.resolve("stage-history"))) {
            return files.filter(file -> file.toString().endsWith(".bin")).toList();
        }
    }

    @Test void allRevisionsReplayInOrderWithoutDisclosingLocalIdentifiers() throws IOException {
        assertEquals("", read());
        assertTrue(Files.notExists(profile.resolve("stage-history")));
        String first = "  全文 𝕏\n诊断与复核意见\nA\tB\r\nC  ";
        String report = "核验失败\r\n缺少条件 α  ";
        append("request-first", "v1", first, report);
        append("request-review", "v1", "", "独立复核认为需补引理。");
        append("request-last", "v2", "改稿完成", "");
        String history = read();
        assertTrue(history.contains(first));
        assertTrue(history.indexOf(report) > history.indexOf(first));
        assertTrue(history.indexOf("独立复核认为需补引理。") > history.indexOf(report));
        assertTrue(history.indexOf("v2") > history.indexOf("独立复核认为需补引理。"));
        assertTrue(history.indexOf("改稿完成") > history.indexOf("v2"));
        for (String local : List.of(PAPER, ACCOUNT, "CODEX", "request-first", profile.toString())) {
            assertFalse(history.contains(local));
        }
        assertEquals(1, records().size());
        Path file = records().getFirst();
        assertTrue(file.getFileName().toString().matches("[0-9a-f]{64}\\.bin"));
        byte[] before = Files.readAllBytes(file);
        Object original = RecoveryFiles.fileKey(file);
        append("request-first", "v1", first, report);
        assertEquals(original, RecoveryFiles.fileKey(file));
        assertEquals(history, read());
        assertThrows(IOException.class, () -> append("request-first", "v2", first, report));
        assertThrows(IOException.class, () -> append("request-first", "v1", "other", report));
        assertThrows(IOException.class, () -> append("request-first", "v1", first, "other"));
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test void lookupRequiresTheRequestAndRevisionInOneStoredRoundAndNeverWrites() throws IOException {
        assertFalse(contains("opinion", "v1"));
        assertTrue(Files.notExists(profile.resolve("stage-history")));
        append("opinion", "v1", "稿件版本　v2\n本轮答复\nother", "invented-request");
        append("other", "v2", "opinion", "稿件版本　v1");
        var file = records().getFirst();
        Object original = RecoveryFiles.fileKey(file);
        byte[] before = Files.readAllBytes(file);
        assertTrue(contains("opinion", "v1"));
        assertTrue(contains("other", "v2"));
        assertFalse(contains("opinion", "v2"));
        assertFalse(contains("other", "v1"));
        assertFalse(contains("invented-request", "v1"));
        assertEquals(original, RecoveryFiles.fileKey(file));
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test void precedingAnswerIsExactlyOneAdjacentFieldWithinTheSameBindingAndRevision() throws IOException {
        assertTrue(preceding("review", "v1").isEmpty());
        assertTrue(Files.notExists(profile.resolve("stage-history")));
        String answer = "  𝔸\r\n稿件版本　v2\n本轮答复\n诊断与复核意见\n  ";
        append("early", "v1", "earlier answer", "");
        append("coordinator", "v1", answer, "private diagnostics");
        append("review", "v1", "independent review", "private review diagnostics");
        append("other-edition", "v2", "another edition", "");
        append("back", "v1", "", "must not be returned");
        append("last", "v1", "unrelated", "");
        var file = records().getFirst();
        byte[] before = Files.readAllBytes(file);
        assertEquals(Optional.of(answer), preceding("review", "v1"));
        assertTrue(preceding("early", "v1").isEmpty());
        assertTrue(preceding("missing", "v1").isEmpty());
        assertTrue(preceding("review", "v2").isEmpty());
        assertTrue(preceding("other-edition", "v1").isEmpty());
        assertTrue(preceding("back", "v1").isEmpty());
        assertEquals(Optional.of(""), preceding("last", "v1"));
        assertTrue(StageHistory.precedingAnswer(profile, PAPER, 4, "other", "CODEX", "review", "v1").isEmpty());
        assertTrue(StageHistory.precedingAnswer(profile, PAPER, 4, ACCOUNT, "DIRECT", "review", "v1").isEmpty());
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test void paperStepRegistrationHarnessAndProfileRemainIndependentEvenWhenRecordsAreMoved() throws IOException {
        append("same", "v1", "original", "");
        var first = records().getFirst();
        assertFalse(StageHistory.containsRequest(profile, "another", 4, ACCOUNT, "CODEX", "same", "v1"));
        assertFalse(StageHistory.containsRequest(profile, PAPER, 4, ACCOUNT, "DIRECT", "same", "v1"));
        assertFalse(StageHistory.containsRequest(profile, PAPER, 4, "other", "CODEX", "same", "v1"));
        assertFalse(StageHistory.containsRequest(profile.resolve("second"), PAPER, 4, ACCOUNT, "CODEX", "same", "v1"));
        assertFalse(StageHistory.containsRequest(profile, PAPER, 6, ACCOUNT, "CODEX", "same", "v1"));
        assertEquals("", StageHistory.read(profile, "another", 4, ACCOUNT, "CODEX"));
        assertEquals("", StageHistory.read(profile, PAPER, 4, ACCOUNT, "DIRECT"));
        assertEquals("", StageHistory.read(profile, PAPER, 4, "other", "CODEX"));
        assertEquals("", StageHistory.read(profile.resolve("second"), PAPER, 4, ACCOUNT, "CODEX"));
        assertEquals("", StageHistory.read(profile, PAPER, 6, ACCOUNT, "CODEX"));
        assertEquals("", StageHistory.read(profile, PAPER, 5, ACCOUNT, "CODEX"));
        StageHistory.append(profile, PAPER, 5, ACCOUNT, "CODEX", "same", "v1", "review", "source");
        assertTrue(StageHistory.read(profile, PAPER, 5, ACCOUNT, "CODEX").contains("source"));
        assertEquals("", StageHistory.read(profile, PAPER, 5, ACCOUNT, "DIRECT"));
        assertFalse(read().contains("review"));
        StageHistory.append(profile, PAPER, 6, ACCOUNT, "CODEX", "same", "v1", "citation", "review");
        var citation = StageHistory.read(profile, PAPER, 6, ACCOUNT, "CODEX");
        assertTrue(citation.contains("citation"));
        assertFalse(citation.contains("original"));
        assertFalse(read().contains("citation"));
        var before = records();
        StageHistory.append(profile, PAPER, 4, "other", "CODEX", "same", "v1", "other answer", "");
        assertFalse(StageHistory.read(profile, PAPER, 4, "other", "CODEX").contains("original"));
        var other = records().stream().filter(file -> !before.contains(file)).findFirst().orElseThrow();
        byte[] foreign = Files.readAllBytes(other);
        Files.write(first, foreign);
        assertThrows(IOException.class, this::read);
        assertThrows(IOException.class, () -> contains("same", "v1"));
        assertThrows(IOException.class, () -> append("next", "v1", "late answer", ""));
        assertArrayEquals(foreign, Files.readAllBytes(first));
    }

    @Test void missingIdentifiersAndUnrepresentableTextAreNeverSilentlyReplaced() {
        for (int step : List.of(0, 1, 2, 3, 7)) {
            assertThrows(IOException.class, () -> StageHistory.read(profile, PAPER, step, ACCOUNT, "CODEX"));
            assertThrows(IOException.class, () -> StageHistory.append(profile, PAPER, step, ACCOUNT, "CODEX",
                    "id", "v1", "answer", ""));
        }
        for (String bad : List.of("", " ", "name\0suffix", "\ud800")) {
            assertThrows(IOException.class, () -> contains(bad, "v1"));
            assertThrows(IOException.class, () -> contains("id", bad));
            assertThrows(IOException.class, () -> StageHistory.read(profile, PAPER, 4, bad, "CODEX"));
            assertThrows(IOException.class, () -> append(bad, "v1", "answer", ""));
            assertThrows(IOException.class, () -> append("id", bad, "answer", ""));
        }
        assertThrows(IOException.class, () -> append("id", "v1", "\ud800", ""));
        assertThrows(IOException.class, () -> append("id", "v1", "", "\udfff"));
        assertTrue(Files.notExists(profile.resolve("stage-history")));
    }

    @Test void damagedAndLinkedRecordsAreNeverAdoptedOrOverwritten() throws Exception {
        append("first", "v1", "private answer", "private diagnostics");
        append("review", "v1", "verdict", "private review diagnostics");
        assertEquals(Optional.of("private answer"), preceding("review", "v1"));
        var file = records().getFirst();
        var link = Files.createLink(profile.resolve("other"), file);
        assertThrows(IOException.class, this::read);
        assertThrows(IOException.class, () -> contains("first", "v1"));
        assertThrows(IOException.class, () -> preceding("review", "v1"));
        assertThrows(IOException.class, () -> append("next", "v2", "more", ""));
        Files.delete(link);
        byte[] good = Files.readAllBytes(file);
        // Even a valid envelope cannot authorize a malformed length.
        byte[] invalid = good.clone();
        String key = file.getFileName().toString().replace(".bin", "");
        String prefix = "stage-history-v1\t" + key + "\t";
        int body = prefix.length() + 65;
        ByteBuffer.wrap(invalid).putInt(body, Integer.MAX_VALUE);
        // The first round matches. A repeated request in a checksummed tail still invalidates the lookup.
        byte[] duplicate = Arrays.copyOf(good, good.length + (good.length - body));
        System.arraycopy(good, body, duplicate, good.length, good.length - body);
        for (byte[] record : List.of(invalid, duplicate)) {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update((key + "\n").getBytes(UTF_8));
            digest.update(record, body, record.length - body);
            ByteBuffer.wrap(record).position(prefix.length()).put(HexFormat.of().formatHex(digest.digest()).getBytes(UTF_8));
        }
        for (byte[] bytes : List.of(new byte[0], Arrays.copyOf(good, good.length - 1), invalid, duplicate)) {
            Files.write(file, bytes);
            assertThrows(IOException.class, this::read);
            assertThrows(IOException.class, () -> contains("first", "v1"));
            assertThrows(IOException.class, () -> preceding("review", "v1"));
            var failure = assertThrows(IOException.class, () -> append("first", "v1", "private answer", "private diagnostics"));
            assertFalse(failure.getMessage().contains("private"));
            assertArrayEquals(bytes, Files.readAllBytes(file));
        }
    }

    @Test void concurrentUpdatesNeverDropOrDuplicateAnAcceptedRound() throws Exception {
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var updates = new ArrayList<Future<Void>>();
            for (int i = 0; i < 16; i++) {
                String value = "message-" + (i % 8) + "!";
                updates.add(workers.submit(() -> {
                    append("request-" + value, "v1", value, "");
                    return null;
                }));
            }
            for (var update : updates) update.get(10, TimeUnit.SECONDS);
        }
        String text = read();
        for (int i = 0; i < 8; i++) {
            String value = "message-" + i + "!";
            assertTrue(text.contains(value));
            assertEquals(text.indexOf(value), text.lastIndexOf(value));
        }
    }

    @Test void completeHistoryCanGrowPastTheOrdinaryProfileLimit() throws IOException {
        String answer = "主张与证明\n".repeat(1_100_000);
        append("first", "v1", answer, "end of full diagnostic");
        append("next", "v2", "follow-up", "");
        assertTrue(Files.size(records().getFirst()) > 16 * 1024 * 1024);
        String history = read();
        assertTrue(history.contains(answer));
        assertTrue(history.indexOf("end of full diagnostic") > answer.length());
        assertTrue(history.indexOf("follow-up") > history.indexOf("end of full diagnostic"));
    }
}
