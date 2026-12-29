package com.xenoamess.cyan_potion.laevateinn.budget;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamCause;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamStop;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class BudgetLogTest {
    @TempDir Path profile;
    private final UUID request = UUID.randomUUID();

    private Path file(UUID id) {
        return profile.resolve("research-session-receipts").resolve(id.toString());
    }

    @Test void oldPositionRemainsReadableWithoutInferringTheCause() throws Exception {
        var id = UUID.fromString("00000000-0000-0000-0000-000000000265");
        String original = "v1\t" + id + "\tresp_demo:2\t1978b38ce4fec1be3af3e6ce056e07d59a29d4997df09e3c5ddd7244511fc652";
        Files.createDirectories(file(id).getParent());
        Files.writeString(file(id), original);
        assertTrue(BudgetLog.responseStop(profile, id).isEmpty());
        assertEquals(new Receipt(id, "", "resp_demo", 2), BudgetLog.response(profile, id).orElseThrow());
        assertEquals(original, Files.readString(file(id)));
    }

    @Test void aStopCannotChangeTicketsBeErasedOrAuthorizeUnverifiedSearchRetries() throws Exception {
        var position = new Receipt(request, "", "resp_demo", 2);
        var stop = new StreamStop(request, StreamCause.STREAM_TEMPORARY, false);
        assertFalse(stop.toString().contains(request.toString()));
        assertThrows(IllegalArgumentException.class,
                () -> new StreamStop(request, StreamCause.SEARCH_UNVERIFIED, true));
        assertThrows(IOException.class, () -> BudgetLog.checkpointResponse(profile, position,
                new StreamStop(UUID.randomUUID(), StreamCause.MISSING_COMPLETION, true)));
        BudgetLog.checkpointResponse(profile, position, stop);
        assertThrows(IOException.class, () -> BudgetLog.checkpointResponse(profile, position));
        assertEquals(stop, BudgetLog.responseStop(profile, request).orElseThrow());
        Files.writeString(file(request), Files.readString(file(request)).replace("STREAM_TEMPORARY", "MISSING_COMPLETION"));
        assertThrows(IOException.class, () -> BudgetLog.responseStop(profile, request));
        assertThrows(IOException.class, () -> BudgetLog.response(profile, request));
    }

    @Test void aStopWithoutAPositionStaysBoundToItsPostAndCannotBecomeAReceipt() throws Exception {
        var stop = new StreamStop(request, StreamCause.TRUNCATED_EVENT, true);
        BudgetLog.checkpointResponseStop(profile, stop);
        BudgetLog.checkpointResponseStop(profile, stop);
        assertEquals(stop, BudgetLog.responseStop(profile, request).orElseThrow());
        assertTrue(BudgetLog.response(profile, request).isEmpty());
        assertTrue(BudgetLog.load(profile).empty());
        assertThrows(IOException.class, () -> BudgetLog.checkpointResponseStop(profile,
                new StreamStop(request, StreamCause.MISSING_COMPLETION, false)));
        assertThrows(IOException.class, () -> BudgetLog.checkpointResponse(profile,
                new Receipt(request, "", "resp_late", 0), stop));
        var other = UUID.randomUUID();
        Files.copy(file(request), file(other));
        assertThrows(IOException.class, () -> BudgetLog.responseStop(profile, other));
        Files.writeString(file(request), Files.readString(file(request)).replace("ELIGIBLE", "STOP"));
        assertThrows(IOException.class, () -> BudgetLog.checkpointResponseStop(profile, stop));
        assertThrows(IOException.class, () -> BudgetLog.responseStop(profile, request));
    }

    @Test void aStopWithoutANewPositionPreservesTheLastVerifiedPosition() throws Exception {
        var position = new Receipt(request, "", "resp_saved", 8);
        BudgetLog.checkpointResponse(profile, position);
        var stop = new StreamStop(request, StreamCause.MISSING_COMPLETION, false);
        BudgetLog.checkpointResponseStop(profile, stop);
        assertEquals(position, BudgetLog.response(profile, request).orElseThrow());
        assertEquals(stop, BudgetLog.responseStop(profile, request).orElseThrow());
    }

    @Test void optionalPositionNeverRewritesOrInvalidatesTheBudget() throws Exception {
        var initial = BudgetLog.load(profile);
        var saved = new BudgetLog(UUID.randomUUID(), initial.room(), Map.of(), List.of());
        saved.replace(profile, initial);
        Path ledger = profile.resolve("research-budget/requests.bin");
        byte[] bytes = Files.readAllBytes(ledger);
        assertTrue(BudgetLog.response(profile, request).isEmpty());
        BudgetLog.checkpointResponse(profile, new Receipt(request, "req_header", "resp_round", -1));
        var latest = new Receipt(request, "", "resp_round", Long.MAX_VALUE);
        BudgetLog.checkpointResponse(profile, latest);
        assertEquals(latest, BudgetLog.response(profile, request).orElseThrow());
        assertFalse(Files.readString(file(request)).contains("req_header"));
        assertArrayEquals(bytes, Files.readAllBytes(ledger));
        Files.writeString(file(request), "torn");
        assertThrows(IOException.class, () -> BudgetLog.response(profile, request));
        assertThrows(IOException.class, () -> BudgetLog.checkpointResponse(profile, latest));
        assertEquals(saved, BudgetLog.load(profile));
        var next = new BudgetLog(UUID.randomUUID(), saved.room(), Map.of(), List.of());
        next.replace(profile, saved);
        assertEquals(next, BudgetLog.load(profile));
    }

    @Test void neverMixOrRewindPositionsEvenWhenARecordIsRenamed() throws Exception {
        UUID other = UUID.randomUUID();
        var first = new Receipt(request, "", "resp_first", 7);
        var second = new Receipt(other, "", "resp_second", 9);
        BudgetLog.checkpointResponse(profile, first);
        BudgetLog.checkpointResponse(profile, second);
        for (var stale : List.of(new Receipt(request, "", "resp_second", 9),
                new Receipt(request, "", "resp_first", 6))) {
            assertThrows(IOException.class, () -> BudgetLog.checkpointResponse(profile, stale));
        }
        assertEquals(first, BudgetLog.response(profile, request).orElseThrow());
        assertEquals(second, BudgetLog.response(profile, other).orElseThrow());
        Files.write(file(other), Files.readAllBytes(file(request)));
        assertThrows(IOException.class, () -> BudgetLog.response(profile, other));
        Files.writeString(file(request), Files.readString(file(request)).replace(":7", ":8"));
        assertThrows(IOException.class, () -> BudgetLog.response(profile, request));
    }

    @Test void untrustedIdentifiersLeaveNoDiagnostic() {
        for (String invalid : List.of("", "sk-example", "Bearer test", "resp_x?token", "resp_sk-example",
                "resp_ghp_example", "resp_" + "a".repeat(124))) {
            assertThrows(IOException.class, () -> BudgetLog.checkpointResponse(profile,
                    new Receipt(request, "", invalid, 1)));
        }
        assertFalse(Files.exists(file(request)));
    }

    @Test void renamedCopiesAreStillOmittedFromManuscriptMigration() throws Exception {
        BudgetLog.checkpointResponse(profile, new Receipt(request, "", "resp_" + "x".repeat(123), Long.MAX_VALUE),
                new StreamStop(request, StreamCause.MISSING_COMPLETION, true));
        assertEquals(Long.MAX_VALUE, BudgetLog.response(profile, request).orElseThrow().sequenceNumber());
        var old = profile.resolve("old");
        var paper = Files.createDirectories(old.resolve("papers/Entry"));
        Files.writeString(paper.resolve("main.tex"), "A short note.");
        Files.writeString(paper.resolve("table.tsv"), "x".repeat(8190) + Files.readString(file(request)));
        var other = UUID.randomUUID();
        BudgetLog.checkpointResponseStop(profile, new StreamStop(other, StreamCause.MISSING_COMPLETION, false));
        Files.copy(file(other), paper.resolve("notes.tsv"));
        var candidate = LegacyPreview.scan(old).papers().getFirst();
        assertTrue(candidate.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex"), candidate.items().stream().map(LegacyPreview.Item::path).toList());
    }
}
