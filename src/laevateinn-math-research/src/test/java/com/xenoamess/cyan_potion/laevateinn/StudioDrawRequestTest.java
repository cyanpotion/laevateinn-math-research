package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDrawRequestTest {
    private static final String CATEGORY = "draw-requests";
    private static final String BODY = "仅供预览\t候选原文\nprivate-output";
    @TempDir Path profile;
    private final UUID id = UUID.randomUUID();
    private final List<Object> events = new ArrayList<>();
    private final ResponseActivity output = new ResponseActivity() {
        @Override public void activity(Phase phase) { events.add(phase); }
        @Override public void receipt(Receipt value) { events.add(value); }
        @Override public void accept(String text) { events.add(text); }
    };

    private List<String> fields() throws IOException {
        byte[] bytes = ProfileFiles.read(profile, CATEGORY, id.toString(), 4096).orElseThrow();
        String row = new String(bytes, UTF_8);
        assertEquals(1, row.lines().count());
        assertFalse(row.contains("候选原文"));
        assertFalse(row.contains("private-output"));
        return List.of(row.lines().findFirst().orElseThrow().split("\t", -1));
    }

    @Test void onlyOneBoundFinalPageListIsKeptOutOfTheStreamAndPersistentReceipt() throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 1);
        request.drawSources(List.of("https://example.org/unbound"), List.of());
        assertTrue(request.searchSources().isEmpty());
        request.bind(id);
        request.activity(Phase.CONNECTING);
        request.drawSources(List.of("https://EXAMPLE.org:443/open?tracking=x#p7", "https://example.org/open",
                        "http://127.0.0.1/local", "https://example.org/blocked?token=x"),
                List.of("https://example.org/open", "https://example.org/cited#p2", "https://user@example.org/path"));
        request.drawSources(List.of("https://example.org/replaced"), List.of());
        request.finish();
        request.drawSources(List.of(), List.of("https://example.org/late"));
        assertEquals(List.of("https://example.org/open"), request.searchSources());
        assertEquals(List.of("https://example.org/cited"), request.searchReferences());
        assertThrows(UnsupportedOperationException.class, () -> request.searchSources().clear());
        assertEquals(List.of(Phase.CONNECTING), events);
        assertEquals(List.of(id.toString(), "DIRECT", "1", "", "", "-1", "", ""), fields());
    }

    @Test void directForwardsEventsInOrderAndFlushesLastCursorWithoutThePreview() throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 1);
        request.bind(id);
        assertEquals(id, request.clientRequestId());
        var headers = new Receipt(id, "req_one", "", -1);
        var accepted = new Receipt(id, "req_one", "resp_one", 0);
        var last = new Receipt(id, "req_one", "resp_one", 7);
        request.activity(Phase.CONNECTING);
        assertEquals(List.of(id.toString(), "DIRECT", "1", "", "", "-1", "", ""), fields());
        request.receipt(headers);
        request.activity(Phase.ACCEPTED);
        request.receipt(accepted);
        request.accept(BODY);
        request.receipt(last);
        request.finish();

        assertEquals(List.of(Phase.CONNECTING, headers, Phase.ACCEPTED, accepted, BODY, last), events);
        assertFalse(request.saveFailed());
        assertEquals(List.of(id.toString(), "DIRECT", "1", "req_one", "resp_one", "7", "", ""), fields());
    }

    @Test void ignoresUnboundForeignAndLateReceipts() throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 1);
        var other = UUID.randomUUID();
        var valid = new Receipt(id, "req_right", "resp_right", 11);
        request.receipt(new Receipt(id, "req_unbound", "resp_unbound", 8));
        assertTrue(ProfileFiles.read(profile, CATEGORY, id.toString(), 4096).isEmpty());
        request.bind(id);
        assertThrows(IllegalStateException.class, () -> request.bind(other));
        request.receipt(valid);
        request.receipt(new Receipt(other, "req_wrong", "resp_wrong", 12));
        request.finish();
        var saved = fields();
        request.receipt(new Receipt(id, "req_late", "resp_late", 13));
        request.finish();

        assertEquals(List.of(valid), events);
        assertEquals(List.of(id.toString(), "DIRECT", "1", "req_right", "resp_right", "11", "", ""), saved);
        assertEquals(saved, fields());
        assertTrue(ProfileFiles.read(profile, CATEGORY, other.toString(), 4096).isEmpty());
    }

    @Test void rejectsRegressionsAndServerIdChangesWithoutBlockingLaterProgress() throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 1);
        var first = new Receipt(id, "req_fixed", "resp_fixed", 17);
        var next = new Receipt(id, "req_fixed", "resp_fixed", 18);
        request.bind(id);
        request.receipt(first);
        var saved = fields();
        request.receipt(new Receipt(id, "req_fixed", "resp_fixed", 16));
        request.receipt(new Receipt(id, "req_other", "resp_fixed", 19));
        request.receipt(new Receipt(id, "req_fixed", "resp_other", 19));
        request.receipt(new Receipt(id, "", "", 19));
        request.nativeTurn(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        assertEquals(saved, fields());
        request.receipt(next);
        request.finish();

        assertEquals(List.of(first, next), events);
        assertEquals(List.of(id.toString(), "DIRECT", "1", "req_fixed", "resp_fixed", "18", "", ""), fields());
    }

    @Test void codexUsesTheBoundFileAndStoresOnlyNativeIdentifiers() throws Exception {
        var text = new StringBuilder();
        var request = new StudioDrawRequest(profile, text::append, true, 1);
        var thread = UUID.randomUUID().toString();
        var turn = UUID.randomUUID().toString();
        request.bind(id);
        request.receipt(new Receipt(id, "req_wrong", "resp_wrong", 3));
        request.nativeTurn(BODY, turn);
        request.nativeTurn(thread, BODY);
        assertTrue(ProfileFiles.read(profile, CATEGORY, id.toString(), 4096).isEmpty());
        request.nativeTurn(thread, turn);
        request.nativeTurn(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        request.accept(BODY);
        request.finish();

        assertEquals(BODY, text.toString());
        assertEquals(List.of(id.toString(), "CODEX", "1", "", "", "-1", thread, turn), fields());
    }

    @Test void blockedProfilePathDoesNotSuppressOutputOrOverwriteTheBlocker() throws Exception {
        Path blocker = Files.writeString(profile.resolve(CATEGORY), "keep");
        var request = new StudioDrawRequest(profile, output, false, 1);
        var receipt = new Receipt(id, "req_one", "resp_one", 22);
        request.bind(id);
        request.receipt(receipt);
        request.activity(Phase.GENERATING);
        request.accept(BODY);
        request.finish();

        assertEquals(List.of(receipt, Phase.GENERATING, BODY), events);
        assertTrue(request.saveFailed());
        assertEquals("keep", Files.readString(blocker));
    }

    @Test void finishingAfterAWriteFailureRecoversTheCursorWithoutReplayingEvents() throws Exception {
        Path blocker = Files.createFile(profile.resolve(CATEGORY));
        var request = new StudioDrawRequest(profile, output, false, 1);
        var receipt = new Receipt(id, "req_one", "resp_one", 23);
        request.bind(id);
        request.receipt(receipt);
        assertTrue(request.saveFailed());
        Files.delete(blocker);
        request.finish();

        assertFalse(request.saveFailed());
        assertEquals(List.of(receipt), events);
        assertEquals(List.of(id.toString(), "DIRECT", "1", "req_one", "resp_one", "23", "", ""), fields());
    }
}
