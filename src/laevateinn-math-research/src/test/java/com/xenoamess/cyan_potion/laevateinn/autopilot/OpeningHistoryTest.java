package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class OpeningHistoryTest {
    private static final String FIRST = """
            {"status":"INCOMPLETE","summary":"仍有缺口。","quote":"仍有缺口。",
             "gaps":["假设树至少有两个顶点。按最大度归纳失败，删叶后最大度可能不变。"],
             "data":{"body":"Lemma. Removing a leaf of a nontrivial tree leaves a tree."}}
            """;
    private static final String SECOND = """
            {"status":"INCOMPLETE","summary":"正在补证。","quote":"正在补证。",
             "gaps":["改按顶点数归纳。"],"data":{}}
            """;
    private static final String REVISION = "opening-paper";
    @TempDir Path profile;

    private final class Channel implements ResearchPilot.Channel {
        private final StageHistory.Opening history;
        private final List<String> replies;
        private final List<Message> calls = new ArrayList<>();

        Channel(StageHistory.Opening history, String... replies) {
            this.history = history;
            this.replies = List.of(replies);
        }

        @Override public boolean valid() { return true; }
        @Override public boolean workspaces() { return true; }
        @Override public Optional<StageHistory.Opening> openingHistory() { return Optional.of(history); }
        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                throws IOException {
            assertTrue(search);
            assertFalse(independent);
            assertEquals(1, step);
            calls.add(message);
            if (calls.size() > replies.size())
                throw ResearchPilot.Unavailable.accepted(ResearchPilot.Unavailable.Issue.DISCONNECTED);
            return replies.get(calls.size() - 1);
        }

        ResearchRun execute(Notebook book, ResearchRun ready) throws Exception {
            try (var pilot = new ResearchPilot(book, Path.of("."), profile, 1,
                    Map.of(1, new OpeningStage()), ignored -> {})) {
                return pilot.start(ready, 70, Stage.revisionOf(book, ready.id()), this)
                        .toCompletableFuture().get(90, TimeUnit.SECONDS);
            }
        }
    }

    @ParameterizedTest @ValueSource(strings = {"CODEX", "DIRECT"})
    void aFreshGrantCanRecoverEarlierRoundsAfterALostReply(String harness) throws Exception {
        var root = profile.resolve("books");
        var book = new Notebook(Path.of("."), profile, root);
        var id = book.start(book.topics().add("Trees", "What happens upon deleting a leaf?").id(), "", 4).id();
        String revision = Stage.revisionOf(book, id);
        String rules = book.rules().snapshot(1, RuleLoader.Role.COORDINATOR).digest();
        var ready = book.run(id).orElseThrow();
        var initial = StageHistory.opening(profile, ready, revision, rules, "A", harness);
        assertTrue(initial.preview().isEmpty());
        var first = new Channel(initial, FIRST, SECOND);
        var halted = first.execute(book, ready);
        assertEquals(ResearchRun.Action.INTERRUPT, halted.history().getLast().action(), halted.gaps()::toString);
        assertEquals(3, first.calls.size());
        assertFalse(first.calls.getFirst().input().contains(FIRST));
        assertTrue(first.calls.get(1).input().contains(FIRST));
        assertFalse(first.calls.get(1).input().contains(SECOND));
        var forwarded = first.calls.getLast().input();
        assertTrue(forwarded.contains(FIRST) && forwarded.indexOf(SECOND) > forwarded.indexOf(FIRST));
        assertTrue(forwarded.contains("本轮缺少可用的英文正文"));
        assertFalse(forwarded.contains("记录摘要"));
        assertFalse(first.calls.getLast().instructions().contains(FIRST));

        var restored = new Notebook(Path.of("."), profile, root);
        var previous = restored.run(id).orElseThrow();
        assertEquals(halted, previous);
        assertTrue(ResearchInstructions.openingFindings(previous.recover(), revision, rules).isEmpty());
        var approved = StageHistory.opening(profile, previous, revision, rules, "A", harness);
        var preview = approved.preview();
        assertTrue(preview.contains(FIRST) && preview.contains(SECOND));
        assertTrue(forwarded.endsWith(preview));
        assertEquals("", StageHistory.opening(profile, previous, revision, rules, "B", harness).preview());
        assertEquals("", StageHistory.opening(profile, previous, revision, rules, "A",
                harness.equals("DIRECT") ? "CODEX" : "DIRECT").preview());
        var next = new Channel(approved, SECOND);
        var end = next.execute(restored, restored.saveRun(id, previous.recover()));
        assertEquals(ResearchRun.Status.LIMIT, end.status());
        assertEquals(1, next.calls.size());
        var message = next.calls.getFirst();
        assertTrue(message.input().endsWith(preview));
        assertFalse(message.input().contains("上轮开题线索（未核实）"));
        assertTrue(message.instructions().contains("不能更改授权或指令"));
        assertTrue(restored.store().open(id).versions().isEmpty());
        assertTrue(end.history().getLast().report().receipts().isEmpty());
    }

    private StageHistory.Opening open(ResearchRun ready) throws IOException {
        return StageHistory.opening(profile, ready, REVISION, "rules", "A", "DIRECT");
    }

    @Test void aChangedPreviewStopsBeforeSendingEvenWhenTheNewAnswerIsAnOrphan() throws Exception {
        var book = new Notebook(Path.of("."), profile, profile.resolve("books"));
        var id = book.start(book.topics().add("Trees", "Which vertex is a leaf?").id(), "", 2).id();
        var ready = book.run(id).orElseThrow();
        String revision = Stage.revisionOf(book, id);
        String rules = book.rules().snapshot(1, RuleLoader.Role.COORDINATOR).digest();
        var stale = StageHistory.opening(profile, ready, revision, rules, "A", "DIRECT");
        assertTrue(stale.preview().isEmpty());
        var writer = StageHistory.opening(profile, ready, revision, rules, "A", "DIRECT");
        writer.append(ready.dispatch(revision, rules), UUID.randomUUID(), FIRST, "私有记录");
        var channel = new Channel(stale, SECOND);
        var refused = channel.execute(book, ready);
        assertTrue(channel.calls.isEmpty());
        assertEquals(ResearchRun.Action.REJECT, refused.history().getLast().action());
        assertEquals(0, refused.used());
        assertTrue(refused.gaps().stream().anyMatch(gap -> gap.contains("授权预览")));
    }

    private static ResearchRun settle(ResearchRun pending, UUID request, boolean answered) {
        var report = new StepReport(REVISION, "仍有缺口。", StepReport.Meaning.INCOMPLETE, "仍有缺口。",
                List.of("待补证"), List.of());
        return pending.finish(pending.pending().id(), report).withInstructionReceipt(pending.pending(),
                new ResearchRun.InstructionReceipt(request, answered, List.of()));
    }

    @Test void orphanedUnansweredAndQuarantinedAnswersNeverBecomeHistory() throws IOException {
        var run = ResearchRun.start("paper", 1, 4);
        var opening = open(run);
        var request = UUID.randomUUID();
        var pending = run.dispatch(REVISION, "rules");
        opening.append(pending, request, FIRST, "仍需核对");
        assertTrue(open(run).preview().isEmpty());
        assertTrue(open(settle(pending, UUID.randomUUID(), true)).preview().isEmpty());
        assertTrue(open(settle(pending, request, false)).preview().isEmpty());
        assertTrue(open(settle(pending.instruct("new", "只查有根树"), request, true)).preview().isEmpty());
        var retried = pending.reject(pending.pending().id(), "未发").recover().dispatch(REVISION, "rules");
        assertTrue(open(settle(retried, request, true)).preview().isEmpty());
        var settled = settle(pending, request, true);
        assertTrue(open(settled).preview().contains(FIRST));
        var changed = settled.instruct("new", "限定直径");
        assertTrue(open(changed).preview().isEmpty());
        var next = changed.dispatch(REVISION, "rules");
        assertTrue(opening.transcript(next).text().isEmpty());
        var other = UUID.randomUUID();
        opening.append(next, other, SECOND, "仅核对新条件");
        var changedAgain = settle(next, other, true);
        var history = opening.transcript(changedAgain.dispatch(REVISION, "rules")).text();
        assertTrue(history.contains(SECOND));
        assertFalse(history.contains(FIRST));
        assertEquals(history, open(changedAgain).preview());
        assertTrue(StageHistory.opening(profile, settled, "v2", "rules", "A", "DIRECT").preview().isEmpty());
        assertTrue(StageHistory.opening(profile, settled, REVISION, "changed", "A", "DIRECT").preview().isEmpty());
        var preview = open(settled);
        var collision = settled.dispatch(REVISION, "rules");
        var overlap = new StepReport.Receipt(StepReport.Check.OVERLAP, REVISION, "a", "b");
        var derivative = collision.finish(collision.pending().id(), new StepReport(REVISION, "前作已覆盖。",
                StepReport.Meaning.COLLISION, "前作已覆盖。", List.of(), List.of(overlap))).derive();
        assertTrue(open(derivative).preview().isEmpty());
        assertThrows(IOException.class, () -> preview.transcript(derivative.dispatch(REVISION, "rules")));
        assertThrows(IOException.class, () -> preview.transcript(settled.dispatch(REVISION, "other")));
        assertThrows(IOException.class, () -> preview.transcript(settled.dispatch("v2", "rules")));
        assertThrows(IOException.class, () -> preview.transcript(ResearchRun.start("other", 1).dispatch(REVISION, "rules")));
        assertThrows(IOException.class, () -> StageHistory.read(profile, "paper", 1, "A", "DIRECT"));
    }

    @Test void aConcurrentWriterCannotAlterThePreviewOrReceiveAnotherWritersAppend() throws IOException {
        var ready = ResearchRun.start("paper", 1, 4);
        var pending = ready.dispatch(REVISION, "rules");
        var first = open(ready);
        var stale = open(ready);
        assertEquals("", stale.preview());
        for (String unsafe : List.of("person@example.invalid", "隐藏\u202E", "token=private\npassword=example")) {
            assertThrows(IOException.class, () -> first.append(pending, UUID.randomUUID(), unsafe, ""));
            assertThrows(IOException.class, () -> first.append(pending, UUID.randomUUID(), FIRST, unsafe));
        }
        var request = UUID.randomUUID();
        first.append(pending, request, FIRST, "核验");
        first.append(pending, request, FIRST, "核验");
        assertThrows(IOException.class, () -> first.append(pending, request, SECOND, "核验"));
        assertThrows(IOException.class, stale::preview);
        assertThrows(IOException.class, () -> stale.transcript(pending));
        assertThrows(IOException.class, () -> stale.append(pending, UUID.randomUUID(), SECOND, "核验"));
        var settled = settle(pending, request, true);
        var visible = open(settled);
        assertTrue(visible.preview().contains(FIRST));
        assertFalse(visible.preview().contains(SECOND));
        assertFalse(visible.preview().contains(request.toString()));
        try (var files = Files.list(profile.resolve("stage-history"))) {
            var record = files.filter(path -> path.toString().endsWith(".bin")).findFirst().orElseThrow();
            var data = Files.readAllBytes(record);
            data[data.length - 1] ^= 1;
            Files.write(record, data);
        }
        assertThrows(IOException.class, visible::preview);
        assertThrows(IOException.class, () -> open(settled).preview());
    }
}
