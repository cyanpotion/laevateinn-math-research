package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Diagnostic;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.DrawProblem;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.Stage;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.Stop;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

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
        assertEquals(List.of("https://example.org/open#p7", "https://example.org/open"), request.searchSources());
        assertEquals(List.of("https://example.org/cited#p2"), request.searchReferences());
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

    @Test void bothSourceListsKeepLatePagesAndExcludeOpenedLinksFromReferences() {
        var request = new StudioDrawRequest(profile, output, false, 1);
        request.bind(id);
        var opened = new ArrayList<String>();
        var cited = new ArrayList<String>();
        for (int i = 0; i < 513; i++) {
            opened.add("https://example.org/open/" + i);
            cited.add("https://example.org/cited/" + i);
        }
        var raw = new ArrayList<>(cited);
        raw.add(opened.getLast() + "#page");
        raw.add(cited.getLast() + "#abstract");
        raw.add("https://example.org/blocked?token=x");
        request.drawSources(opened, raw);
        request.finish();
        assertEquals(opened, request.searchSources());
        cited.add(cited.getLast() + "#abstract");
        assertEquals(cited, request.searchReferences());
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

    private List<String> archived(int post) throws IOException {
        var bytes = ProfileFiles.read(profile, CATEGORY, id + ".http-" + post, 512).orElseThrow();
        return List.of(new String(bytes, UTF_8).split("\t", -1));
    }

    @Test void retryRotatesOnlyOnTheBoundNewPostAndDoesNotMixReceiptOrSearchEvidence() throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 30, () -> true);
        request.bind(id);
        var start = new Receipt(id, "", "", -1);
        request.receipt(start);
        request.activity(Phase.CONNECTING);
        request.activity(Phase.ACCEPTED);
        request.receipt(new Receipt(id, "req_old", "resp_old", 0));
        request.receipt(new Receipt(id, "req_old", "resp_old", 51));
        request.drawSources(List.of("https://example.org/old"), List.of("https://example.org/old-reference"));
        request.accept(BODY);
        request.drawInterrupted(Diagnostic.RESET_AFTER_DONE);
        request.activity(Phase.RETRYING);
        request.activity(Phase.RETRYING);
        request.receipt(new Receipt(UUID.randomUUID(), "", "", -1));
        request.receipt(new Receipt(id, "req_unexpected", "", -1));
        assertEquals(0, request.reconnects());
        assertTrue(ProfileFiles.read(profile, CATEGORY, id + ".http-1", 512).isEmpty());
        request.beforeDrawReconnect();
        request.receipt(start);
        request.activity(Phase.CONNECTING);
        assertEquals(1, request.reconnects());
        assertEquals(id, request.clientRequestId());
        assertEquals(List.of(id.toString(), "DIRECT", "30", "req_old", "resp_old", "51", "", ""), archived(1));
        var empty = List.of(id.toString(), "DIRECT", "30", "", "", "-1", "", "");
        assertEquals(empty, fields());
        assertTrue(request.searchSources().isEmpty());
        assertTrue(request.searchReferences().isEmpty());
        request.receipt(new Receipt(id, "req_old", "resp_old", 52));
        request.receipt(new Receipt(id, "", "resp_old", 52));
        assertEquals(empty, fields());
        request.receipt(new Receipt(id, "req_new", "", -1));
        request.receipt(new Receipt(id, "req_new", "resp_new", 0));
        request.receipt(new Receipt(id, "req_old", "resp_old", 53));
        request.activity(Phase.ACCEPTED);
        request.drawSources(List.of("https://example.org/new"), List.of());
        request.finish();
        assertFalse(request.saveFailed());
        assertEquals(List.of(id.toString(), "DIRECT", "30", "req_new", "resp_new", "0", "", ""), fields());
        assertEquals(List.of("https://example.org/new"), request.searchSources());
        assertTrue(request.searchReferences().isEmpty());
        assertFalse(Files.exists(profile.resolve("draw-stops")));
    }

    @Test void fiveReconnectsKeepSixSeparateCursorsAndOnlyTheLastFailureInThePreview() throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 30, () -> true);
        request.bind(id);
        for (int i = 0; i <= 5; i++) {
            if (i > 0) {
                request.activity(Phase.RETRYING);
                request.beforeDrawReconnect();
                assertEquals(i - 1, request.reconnects());
            }
            request.receipt(new Receipt(id, "", "", -1));
            request.activity(Phase.CONNECTING);
            assertEquals(i, request.reconnects());
            request.receipt(new Receipt(id, "req_" + i, "", -1));
            request.activity(Phase.CONNECTED);
            if (i < 5) {
                request.activity(Phase.ACCEPTED);
                request.receipt(new Receipt(id, "req_" + i, "resp_" + i, 51 - i));
                request.drawInterrupted(Diagnostic.RESET_AFTER_DONE);
            }
        }
        String finalNotice = request.finish(new Stop(Stage.SEARCH, DrawProblem.SOCKET_RESET));
        assertTrue(finalNotice.contains("受理情况未知") && finalNotice.contains("重置"), finalNotice);
        assertFalse(finalNotice.contains("事件序号") || finalNotice.contains("完成事件"));
        assertEquals(List.of(id.toString(), "DIRECT", "30", "req_5", "", "-1", "", ""), fields());
        for (int i = 0; i < 5; i++) {
            assertEquals(List.of(id.toString(), "DIRECT", "30", "req_" + i, "resp_" + i,
                    Integer.toString(51 - i), "", ""), archived(i + 1));
        }
        String previous = StudioDrawRequest.previous(profile, id, 30);
        assertTrue(previous.contains("重连 5 次") && previous.contains(finalNotice), previous);
        assertFalse(previous.contains(id.toString()) || previous.contains("req_") || previous.contains("resp_"));
        var stop = profile.resolve("draw-stops").resolve(id.toString());
        String record = Files.readString(stop);
        assertTrue(record.contains("RETRIES_5"));
        Files.writeString(stop, record.replace("RETRIES_5", "RETRIES_4"));
        assertEquals("受理情况和终止原因未知", StudioDrawRequest.previous(profile, id, 30));
    }

    @Test void revocationOrCancellationDuringBackoffLeavesTheOldReceiptAndCountUntouched() throws Exception {
        var allowed = new AtomicBoolean(true);
        var request = new StudioDrawRequest(profile, output, false, 30, allowed::get);
        assertThrows(IOException.class, request::beforeDrawReconnect);
        request.bind(id);
        request.receipt(new Receipt(id, "req_one", "resp_one", 51));
        request.activity(Phase.ACCEPTED);
        request.activity(Phase.SEARCHING);
        request.activity(Phase.RETRYING);
        allowed.set(false);
        assertThrows(IOException.class, request::beforeDrawReconnect);
        allowed.set(true);
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, request::beforeDrawReconnect);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        var summary = request.finish(new Stop(Stage.SEARCH, DrawProblem.CANCELLED));
        assertThrows(IOException.class, request::beforeDrawReconnect);
        request.receipt(new Receipt(id, "", "", -1));
        assertEquals(0, request.reconnects());
        assertTrue(summary.contains("检索网页") && summary.contains("已取消"));
        assertEquals(summary, StudioDrawRequest.previous(profile, id, 30));
        assertEquals(List.of(id.toString(), "DIRECT", "30", "req_one", "resp_one", "51", "", ""), fields());
        assertTrue(ProfileFiles.read(profile, CATEGORY, id + ".http-1", 512).isEmpty());
    }

    @Test void aMissingGrantOrFinishingDuringTheGrantCheckFailsClosed() {
        var legacy = new StudioDrawRequest(profile, output, false, 1);
        legacy.bind(id);
        assertThrows(IOException.class, legacy::beforeDrawReconnect);
        var unavailable = new StudioDrawRequest(profile, output, false, 1, () -> {
            throw new IllegalStateException("private-account");
        });
        unavailable.bind(id);
        assertFalse(assertThrows(IOException.class, unavailable::beforeDrawReconnect)
                .getMessage().contains("private-account"));
        var holder = new StudioDrawRequest[1];
        holder[0] = new StudioDrawRequest(profile, output, false, 1, () -> {
            holder[0].finish();
            return true;
        });
        holder[0].bind(id);
        assertThrows(IOException.class, holder[0]::beforeDrawReconnect);
    }

    @Test void archiveFailureDoesNotBlockTheLatestReceiptAndCanRecoverOnFinish() throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 1, () -> true);
        request.bind(id);
        request.receipt(new Receipt(id, "req_old", "resp_old", 51));
        Path blocker = Files.createDirectory(profile.resolve(CATEGORY).resolve(id + ".http-1"));
        request.activity(Phase.RETRYING);
        request.beforeDrawReconnect();
        request.receipt(new Receipt(id, "", "", -1));
        request.receipt(new Receipt(id, "req_new", "resp_new", 2));
        assertTrue(request.saveFailed());
        assertEquals(List.of(id.toString(), "DIRECT", "1", "req_new", "resp_new", "2", "", ""), fields());
        Files.delete(blocker);
        request.activity(Phase.ACCEPTED);
        request.drawInterrupted(Diagnostic.INTERRUPTED_AFTER_COMPLETION);
        var summary = request.finish(new Stop(Stage.SEARCH, DrawProblem.TRUNCATED_BODY));
        assertFalse(request.saveFailed());
        assertTrue(summary.contains("已收到完成事件") && summary.contains("事件序号为 2"));
        assertEquals(List.of(id.toString(), "DIRECT", "1", "req_old", "resp_old", "51", "", ""), archived(1));
        var reopened = StudioDrawRequest.previous(profile, id, 1);
        assertTrue(reopened.contains("重连 1 次") && reopened.contains(summary));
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
        request.activity(Phase.RETRYING);
        request.receipt(new Receipt(id, "", "", -1));
        assertThrows(IOException.class, request::beforeDrawReconnect);
        assertEquals(0, request.reconnects());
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

    @Test void identifiersAndEvenASequenceDoNotProveAcceptance() throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 1);
        request.activity(Phase.ACCEPTED); // Not bound to a draw yet.
        request.bind(id);
        request.activity(Phase.CONNECTING);
        request.activity(Phase.CONNECTED);
        request.receipt(new Receipt(id, "req_one", "resp_one", 1));
        assertEquals("受理情况和终止原因未知", StudioDrawRequest.previous(profile, id, 1));
        request.finish(new Stop(Stage.SEARCH, DrawProblem.MISSING_COMPLETION));
        request.activity(Phase.ACCEPTED); // Too late.
        request.finish(new Stop(Stage.REVIEW, DrawProblem.INVALID_REVIEW));
        String message = StudioDrawRequest.previous(profile, id, 1);
        assertTrue(message.contains("受理情况未知"), message);
        assertTrue(message.contains("未收到完成信号"), message);
        assertFalse(message.contains("已受理"));
        assertEquals(List.of(id.toString(), "DIRECT", "1", "req_one", "resp_one", "1", "", ""), fields());
    }

    @ParameterizedTest
    @EnumSource(value = DrawProblem.class, names = {
            "INVALID_STREAM", "MALFORMED_JSON", "CONFLICTING_EVENT", "MISSING_EVENT_DATA", "CONFLICTING_RESPONSE",
            "SEQUENCE_MISSING", "SEQUENCE_INVALID", "SEQUENCE_REPEATED", "SEQUENCE_REVERSED", "SEQUENCE_GAP",
            "INVALID_DELTA", "INVALID_MESSAGE", "INVALID_TEXT_PART", "INVALID_COMPLETION", "INVALID_TOOL_CALL"
    })
    void protocolStopsReopenFromV1CodesWithoutSavingTheStream(DrawProblem problem) throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 1);
        request.bind(id);
        request.activity(Phase.CONNECTING);
        request.activity(Phase.ACCEPTED);
        request.activity(Phase.SEARCHED);
        request.receipt(new Receipt(id, "req_one", "resp_one", 74));
        request.accept(BODY);
        request.activity(Phase.HEARTBEAT);
        String summary = request.finish(new Stop(Stage.SEARCH, problem));
        assertEquals(summary, StudioDrawRequest.previous(profile, id, 1));
        assertTrue(summary.contains("服务已受理，完成一次网页检索时停止。") && summary.contains(problem.description()));
        assertEquals(problem.name().startsWith("SEQUENCE_"), summary.contains("最后记录的事件序号为 74"));
        assertFalse(summary.contains("private-output"));
        assertFalse(summary.contains("resp_one"));
        assertEquals(List.of(id.toString(), "DIRECT", "1", "req_one", "resp_one", "74", "", ""), fields());
        String file = Files.readString(profile.resolve("draw-stops").resolve(id.toString()));
        assertTrue(file.matches("v1\t" + id + "\tACCEPTED:SEARCHED:SEARCH:" + problem + "\t[0-9a-f]{64}"));
        if (problem == DrawProblem.INVALID_STREAM) assertTrue(summary.contains("事件格式或顺序异常"));
    }

    @Test void aBadFirstSequenceCannotImplyAdmissionOrInventAPreviousEvent() {
        var request = new StudioDrawRequest(profile, output, false, 1);
        request.bind(id);
        request.activity(Phase.CONNECTING);
        request.activity(Phase.CONNECTED);
        request.activity(Phase.HEARTBEAT);
        String summary = request.finish(new Stop(Stage.SEARCH, DrawProblem.SEQUENCE_INVALID));
        assertEquals("受理情况未知，等待受理时停止。检索回复的事件序号无效", summary);
        assertEquals(summary, StudioDrawRequest.previous(profile, id, 1));
    }

    @ParameterizedTest
    @CsvSource({
            "RESET_AFTER_COMPLETION, SOCKET_RESET, 已收到完成事件，随后, 连接被重置",
            "RESET_AFTER_DONE, SOCKET_RESET, 已收到完成事件和结束标记, 连接被重置",
            "RESET_DONE_ONLY, SOCKET_RESET, 仅收到结束标记，未收到完成事件, 连接被重置",
            "INTERRUPTED_AFTER_COMPLETION, SOCKET_CLOSED, 已收到完成事件，随后, 连接已关闭",
            "INTERRUPTED_AFTER_DONE, TRUNCATED_BODY, 已收到完成事件和结束标记, 数据提前结束",
            "INTERRUPTED_DONE_ONLY, TIMEOUT, 仅收到结束标记，未收到完成事件, 超时",
            "TRAILING_EVENT, MISSING_COMPLETION, 已收到完成事件, 后续事件残缺",
            "TRUNCATED_EVENT, MISSING_COMPLETION, 事件中途结束, 未收到完成事件",
            "STREAM_EOF_TIMEOUT, TIMEOUT, 已收到, 等待传输结束超时"
    })
    void interruptedStreamPreservesBothTheTerminalEvidenceAndCause(Diagnostic diagnostic, DrawProblem cause,
                                                                  String evidence, String reason) throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 30);
        request.bind(id);
        request.activity(Phase.CONNECTING);
        request.activity(Phase.ACCEPTED);
        request.activity(Phase.SEARCHING);
        request.receipt(new Receipt(id, "req_private", "resp_private", 51));
        request.drawInterrupted(diagnostic);
        String summary = request.finish(new Stop(Stage.SEARCH, cause));
        assertEquals(summary, StudioDrawRequest.previous(profile, id, 30));
        assertTrue(summary.contains(evidence) && summary.contains(reason), summary);
        assertTrue(summary.contains("最后记录的事件序号为 51"), summary);
        assertFalse(summary.contains("未收到完成信号"));
        assertFalse(summary.contains("private"));
        assertFalse(summary.contains(id.toString()));
        assertEquals(List.of(id.toString(), "DIRECT", "30", "req_private", "resp_private", "51", "", ""), fields());
        Path file = profile.resolve("draw-stops").resolve(id.toString());
        String saved = Files.readString(file);
        assertTrue(saved.matches("v1\t" + id + "\tACCEPTED:SEARCHING:SEARCH:" + cause + ":[A-Z_]+\t[0-9a-f]{64}"));
        assertFalse(saved.contains("private"));
        Files.writeString(file, saved.replaceFirst(":[A-Z_]+\\t", ":OTHER\t"));
        assertEquals("受理情况和终止原因未知", StudioDrawRequest.previous(profile, id, 30));
    }

    @Test void anOldSocketReceiptCanShowItsSequenceButCannotImplyACompletion() throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 30);
        request.bind(id);
        request.activity(Phase.CONNECTING);
        request.activity(Phase.ACCEPTED);
        request.activity(Phase.SEARCHING);
        request.receipt(new Receipt(id, "req_private", "resp_private", 51));
        request.finish(new Stop(Stage.SEARCH, DrawProblem.SOCKET_INTERRUPTED));
        String saved = Files.readString(profile.resolve("draw-stops").resolve(id.toString()));
        assertTrue(saved.matches("v1\t" + id + "\tACCEPTED:SEARCHING:SEARCH:SOCKET_INTERRUPTED\t[0-9a-f]{64}"));
        String summary = StudioDrawRequest.previous(profile, id, 30);
        assertTrue(summary.contains("读取时连接异常，最后记录的事件序号为 51"), summary);
        assertFalse(summary.contains("完成事件") || summary.contains("重置") || summary.contains("private"));
    }

    @Test void cancellationTakesPrecedenceOverALateTransportDiagnostic() {
        var request = new StudioDrawRequest(profile, output, false, 1);
        request.bind(id);
        request.activity(Phase.CONNECTING);
        request.drawInterrupted(Diagnostic.INTERRUPTED_AFTER_DONE);
        String summary = request.finish(new Stop(Stage.SEARCH, DrawProblem.CANCELLED));
        request.drawInterrupted(Diagnostic.RESET_AFTER_DONE);
        assertEquals(summary, StudioDrawRequest.previous(profile, id, 1));
        assertTrue(summary.contains("已取消"));
        assertFalse(summary.contains("完成事件") || summary.contains("最后记录的事件序号"));
    }

    @Test void anInterruptedWorkerFlushesTheActualPhaseAndKeepsItsInterruptFlag() throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 1);
        request.bind(id);
        request.activity(Phase.CONNECTING);
        request.activity(Phase.ACCEPTED);
        request.activity(Phase.SEARCHING);
        request.receipt(new Receipt(id, "req_one", "resp_one", 0));
        request.receipt(new Receipt(id, "req_one", "resp_one", 1));
        request.activity(Phase.HEARTBEAT);
        Thread.currentThread().interrupt();
        try {
            request.finish(new Stop(Stage.SEARCH, DrawProblem.CANCELLED));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertFalse(request.saveFailed());
        assertEquals("1", fields().get(5));
        String summary = StudioDrawRequest.previous(profile, id, 1);
        assertTrue(summary.contains("已受理") && summary.contains("检索网页") && summary.contains("已取消"), summary);
    }

    @Test void timeoutKeepsTheLastMeaningfulStageInsteadOfReplacingItWithTheTimer() {
        var request = new StudioDrawRequest(profile, output, false, 1);
        request.bind(id);
        request.activity(Phase.CONNECTING);
        request.activity(Phase.ACCEPTED);
        request.activity(Phase.GENERATING);
        request.activity(Phase.STALLED);
        request.finish(new Stop(Stage.SEARCH, DrawProblem.TIMEOUT));
        String summary = StudioDrawRequest.previous(profile, id, 1);
        assertTrue(summary.contains("已受理") && summary.contains("接收正文") && summary.contains("超时"), summary);
    }

    @Test void stopAndReceiptMustMatchAndNeitherCanInjectTextIntoAReopenedPreview() throws Exception {
        var request = new StudioDrawRequest(profile, output, false, 1);
        request.bind(id);
        request.activity(Phase.CONNECTING);
        request.activity(Phase.ACCEPTED);
        request.accept(BODY);
        request.receipt(new Receipt(id, "req_one", "resp_one", 1));
        request.finish(new Stop(Stage.REVIEW, DrawProblem.INVALID_REVIEW));
        String summary = StudioDrawRequest.previous(profile, id, 1);
        assertTrue(summary.contains("本机审核") && summary.contains("返回格式未通过"), summary);
        var file = profile.resolve("draw-stops").resolve(id.toString());
        String original = Files.readString(file);
        assertFalse(original.contains("private-output"));
        assertEquals("受理情况和终止原因未知", StudioDrawRequest.previous(profile, id, 10));
        for (String bad : List.of(BODY, original.replace("INVALID_REVIEW", "TIMEOUT"), original + "\n" + BODY)) {
            Files.writeString(file, bad);
            assertEquals("受理情况和终止原因未知", StudioDrawRequest.previous(profile, id, 1));
        }
        Files.writeString(file, original);
        ProfileFiles.write(profile, CATEGORY, id.toString(), String.join("\t", fields())
                .replace("resp_one", "resp_other").getBytes(UTF_8));
        assertEquals("受理情况和终止原因未知", StudioDrawRequest.previous(profile, id, 1));
    }

    @Test void unavailableDiagnosticStorageNeverChangesAnEightColumnReceipt() throws Exception {
        Path blocker = Files.writeString(profile.resolve("draw-stops"), "keep");
        var request = new StudioDrawRequest(profile, output, false, 1);
        request.bind(id);
        request.activity(Phase.CONNECTING);
        request.receipt(new Receipt(id, "req_one", "", -1));
        request.finish(new Stop(Stage.SEARCH, DrawProblem.CONNECTION));
        assertTrue(request.saveFailed());
        assertEquals("keep", Files.readString(blocker));
        assertEquals(List.of(id.toString(), "DIRECT", "1", "req_one", "", "-1", "", ""), fields());
        assertEquals("受理情况和终止原因未知", StudioDrawRequest.previous(profile, id, 1));
    }
}
