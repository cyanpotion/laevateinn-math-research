package com.xenoamess.cyan_potion.laevateinn.dispatch;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class DiscussionLedgerTest {
    @TempDir Path profile;
    private final UUID owner = UUID.randomUUID();
    private static final String PAPER = "paper_001";

    @Test
    void lostReplySurvivesRestartAndStaleCompletionCannotClearAnotherRequest() throws IOException {
        var original = new DiscussionLedger(profile);
        assertTrue(original.pending(owner, PAPER).isEmpty());
        UUID first = original.begin(owner, PAPER);

        var restarted = new DiscussionLedger(profile);
        assertEquals(first, restarted.pending(owner, PAPER).orElseThrow());
        assertThrows(IOException.class, () -> restarted.begin(owner, PAPER));
        restarted.resolve(owner, PAPER, first);
        restarted.resolve(owner, PAPER, first);
        assertTrue(original.pending(owner, PAPER).isEmpty());
        UUID next = original.begin(owner, PAPER);
        assertNotEquals(first, next);
        assertThrows(IOException.class, () -> restarted.resolve(owner, PAPER, first));
        assertEquals(next, original.pending(owner, PAPER).orElseThrow());
    }

    @Test
    void interleavedDiscussionsKeepTheLatestPendingIdAfterPartialRestore() throws IOException {
        var first = new DiscussionLedger(profile);
        var second = new DiscussionLedger(profile);
        var finished = first.begin(owner, PAPER);
        first.resolve(owner, PAPER, finished);
        Path records = profile.resolve("dispatch").resolve(owner.toString());
        Path primary = records.resolve("paper-" + PAPER + ".json");
        byte[] oldSnapshot = Files.readAllBytes(primary);
        var outstanding = first.begin(owner, PAPER);
        var other = second.begin(owner, "paper_002");

        // A partial restore can leave an older but well-formed receipt or omit the latest file.
        Files.write(primary, oldSnapshot);
        Files.delete(records.resolve("paper-paper_002.json"));
        var restarted = new DiscussionLedger(profile);
        assertEquals(outstanding, restarted.pending(owner, PAPER).orElseThrow());
        assertEquals(other, restarted.pending(owner, "paper_002").orElseThrow());
        assertThrows(IOException.class, () -> restarted.resolve(owner, PAPER, finished));
        assertThrows(IOException.class, () -> restarted.resolve(owner, PAPER, other));
        assertThrows(IOException.class, () -> restarted.begin(owner, "paper_002"));
        assertThrows(IOException.class, () -> restarted.begin(owner, PAPER));
        restarted.resolve(owner, "paper_002", other);
        assertTrue(second.pending(owner, "paper_002").isEmpty());
        assertEquals(outstanding, first.pending(owner, PAPER).orElseThrow());
        restarted.resolve(owner, PAPER, outstanding);
        assertTrue(first.pending(owner, PAPER).isEmpty());
        assertNotEquals(outstanding, first.begin(owner, PAPER));
    }

    @Test
    void pendingClaimsCannotBeTransferredAndSingleFileReceiptsRemainReadable() throws IOException {
        var ledger = new DiscussionLedger(profile);
        UUID a = ledger.begin(owner, PAPER);
        UUID b = ledger.begin(owner, "paper_002");
        Path folder = profile.resolve("dispatch").resolve(owner.toString());
        Path marker = folder.resolve("paper-" + PAPER + ".json.pending");
        Path other = folder.resolve("paper-paper_002.json.pending");
        String original = Files.readString(marker);
        for (String wrong : List.of(Files.readString(other), original.replace(a.toString(), b.toString()),
                original.replace("PENDING", "RESOLVED"))) {
            Files.writeString(marker, wrong);
            assertThrows(IOException.class, () -> ledger.pending(owner, PAPER));
            assertThrows(IOException.class, () -> ledger.resolve(owner, PAPER, a));
            assertThrows(IOException.class, () -> ledger.begin(owner, PAPER));
            assertEquals(b, ledger.pending(owner, "paper_002").orElseThrow());
        }
        Files.delete(marker);
        var restarted = new DiscussionLedger(profile);
        assertEquals(a, restarted.pending(owner, PAPER).orElseThrow());
        restarted.resolve(owner, PAPER, a);
        restarted.resolve(owner, "paper_002", b);
        assertTrue(Files.notExists(other));
    }

    @Test
    void onlyTheExactRegistrationAndPaperCanReconcileTheReceipt() throws IOException {
        var ledger = new DiscussionLedger(profile);
        UUID other = UUID.randomUUID();
        UUID request = ledger.begin(owner, PAPER);
        assertTrue(ledger.pending(other, PAPER).isEmpty());
        assertThrows(IOException.class, () -> ledger.resolve(other, PAPER, request));
        UUID second = ledger.begin(owner, "paper_002");
        UUID otherRequest = ledger.begin(other, PAPER);
        assertThrows(IOException.class, () -> ledger.resolve(owner, "paper_002", request));
        assertThrows(IOException.class, () -> ledger.resolve(other, PAPER, request));
        ledger.resolve(owner, PAPER, request);
        assertEquals(second, ledger.pending(owner, "paper_002").orElseThrow());
        assertEquals(otherRequest, ledger.pending(other, PAPER).orElseThrow());
    }

    @Test
    void concurrentBeginsAcrossLedgerInstancesProduceOneReceipt() throws Exception {
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts = new ArrayList<Future<UUID>>();
            for (int i = 0; i < 8; i++) {
                attempts.add(workers.submit(() -> {
                    start.await();
                    try {
                        return new DiscussionLedger(profile).begin(owner, PAPER);
                    } catch (IOException alreadyPending) {
                        return null;
                    }
                }));
            }
            start.countDown();
            var winners = new ArrayList<UUID>();
            for (var attempt : attempts) {
                UUID id = attempt.get();
                if (id != null) winners.add(id);
            }
            assertEquals(List.of(new DiscussionLedger(profile).pending(owner, PAPER).orElseThrow()), winners);
        }
    }

    @Test
    void parallelPapersSurviveConcurrentBeginsAndIndependentRecovery() throws Exception {
        var start = new CountDownLatch(1);
        var fresh = new DiscussionLedger(profile);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = new ArrayList<Future<UUID>>();
            for (int i = 0; i < 60; i++) {
                int n = i;
                jobs.add(workers.submit(() -> {
                    start.await();
                    var ledger = new DiscussionLedger(profile);
                    String paper = "draft-" + n;
                    UUID request = ledger.begin(owner, paper);
                    if (n % 2 == 0) ledger.resolve(owner, paper, request);
                    return request;
                }));
            }
            start.countDown();
            for (int i = 0; i < jobs.size(); i++) {
                UUID issued = jobs.get(i).get();
                var pending = fresh.pending(owner, "draft-" + i);
                if (i % 2 == 0) assertTrue(pending.isEmpty());
                else assertEquals(issued, pending.orElseThrow());
            }
        }
    }

    @Test
    void corruptedOrMisplacedReceiptsNeverAuthorizeANewDispatch() throws IOException {
        var ledger = new DiscussionLedger(profile);
        UUID request = ledger.begin(owner, PAPER);
        Path receipt;
        try (var files = Files.walk(profile)) {
            receipt = files.filter(p -> p.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        var record = new ObjectMapper().readTree(receipt.toFile());
        assertEquals(4, record.size());
        assertEquals("PENDING", record.get("status").asText());
        assertEquals(request.toString(), record.get("requestId").asText());
        assertEquals(owner.toString(), record.get("owner").asText());
        assertEquals(PAPER, record.get("paperId").asText());
        ledger.resolve(owner, PAPER, request);
        assertEquals("RESOLVED", new ObjectMapper().readTree(receipt.toFile()).get("status").asText());

        for (String damaged : List.of("{", "null", record.toString().replace(PAPER, "paper_002"),
                record.toString().replace(owner.toString(), UUID.randomUUID().toString()))) {
            Files.writeString(receipt, damaged);
            assertThrows(IOException.class, () -> ledger.pending(owner, PAPER));
            assertThrows(IOException.class, () -> ledger.begin(owner, PAPER));
            assertThrows(IOException.class, () -> ledger.resolve(owner, PAPER, request));
            assertEquals(damaged, Files.readString(receipt));
        }
    }

    @Test
    void invalidResolvedRecordsCannotSilentlyUnlockAPaper() throws IOException {
        var ledger = new DiscussionLedger(profile);
        UUID id = ledger.begin(owner, "123");
        ledger.resolve(owner, "123", id);
        Path receipt = profile.resolve("dispatch").resolve(owner.toString()).resolve("paper-123.json");
        String valid = Files.readString(receipt);
        for (String damaged : List.of("", " ".repeat(4096) + valid, valid + "{}", valid.replace("\"123\"", "123"),
                valid.replace("\"RESOLVED\"", "1"), valid.replace(id.toString(), "1-1-1-1-1"),
                valid.replace("{", "{\"status\":\"PENDING\","), valid.replace("{", "{\"note\":\"private-text\","))) {
            Files.writeString(receipt, damaged);
            var error = assertThrows(IOException.class, () -> ledger.pending(owner, "123"));
            assertFalse(error.getMessage().contains("private-text"));
            assertThrows(IOException.class, () -> ledger.begin(owner, "123"));
            assertThrows(IOException.class, () -> ledger.resolve(owner, "123", id));
            assertEquals(damaged, Files.readString(receipt));
        }
    }

    @Test
    void rejectsHardLinkedReceiptsAndLocks() throws IOException {
        var ledger = new DiscussionLedger(profile);
        UUID id = ledger.begin(owner, PAPER);
        Path root = profile.resolve("dispatch");
        Path receipt = root.resolve(owner.toString()).resolve("paper-" + PAPER + ".json");
        Path alias = Files.createLink(profile.resolve("outside-record"), receipt);
        assertThrows(IOException.class, () -> ledger.pending(owner, PAPER));
        assertThrows(IOException.class, () -> ledger.resolve(owner, PAPER, id));
        assertTrue(Files.isSameFile(alias, receipt));
        Files.delete(alias);
        Files.createLink(profile.resolve("outside-lock"), root.resolve("discussions.lock"));
        assertThrows(IOException.class, () -> ledger.resolve(owner, PAPER, id));
        assertEquals(id, ledger.pending(owner, PAPER).orElseThrow());
    }

    @Test
    void refusesRedirectedProfileDispatchOrAccountBeforeCreatingChildren() throws Exception {
        Path outside = Files.createDirectory(profile.resolve("outside"));
        Path home = profile.resolve("player");
        var ledger = new DiscussionLedger(home);
        for (Path link : List.of(home, home.resolve("dispatch"), home.resolve("dispatch").resolve(owner.toString()))) {
            Files.createDirectories(link.getParent());
            if (java.io.File.separatorChar == '\\') {
                assertEquals(0, new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                        link.toString(), outside.toString()).redirectErrorStream(true).start().waitFor());
            } else {
                Files.createSymbolicLink(link, outside);
            }
            try {
                assertThrows(IOException.class, () -> ledger.pending(owner, PAPER));
                assertThrows(IOException.class, () -> ledger.begin(owner, PAPER));
                assertThrows(IOException.class, () -> ledger.resolve(owner, PAPER, UUID.randomUUID()));
                try (var children = Files.list(outside)) {
                    assertTrue(children.findAny().isEmpty());
                }
            } finally {
                Files.delete(link);
            }
        }
    }

    @Test
    void alreadyCancelledAttemptCannotStartOrReconcileAnExistingDiscussion() throws IOException {
        var ledger = new DiscussionLedger(profile);
        var pending = ledger.begin(owner, PAPER);
        Thread.currentThread().interrupt();
        try {
            assertThrows(java.io.InterruptedIOException.class, () -> ledger.begin(owner, "other"));
            assertThrows(java.io.InterruptedIOException.class, () -> ledger.resolve(owner, PAPER, pending));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        var restarted = new DiscussionLedger(profile);
        assertEquals(pending, restarted.pending(owner, PAPER).orElseThrow());
        assertTrue(restarted.pending(owner, "other").isEmpty());
    }

    @Test
    void rejectsMissingIdsAndPathsBeforeWriting() {
        var ledger = new DiscussionLedger(profile);
        assertThrows(IOException.class, () -> ledger.begin(null, PAPER));
        assertThrows(IOException.class, () -> ledger.resolve(owner, PAPER, null));
        for (String invalid : List.of("", "../another", "a\\b", "a".repeat(97))) {
            assertThrows(IOException.class, () -> ledger.begin(owner, invalid));
        }
        assertTrue(Files.notExists(profile.resolve("dispatch")));
    }
}
