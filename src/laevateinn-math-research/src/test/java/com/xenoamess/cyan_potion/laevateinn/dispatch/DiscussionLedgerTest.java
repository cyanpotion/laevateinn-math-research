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
