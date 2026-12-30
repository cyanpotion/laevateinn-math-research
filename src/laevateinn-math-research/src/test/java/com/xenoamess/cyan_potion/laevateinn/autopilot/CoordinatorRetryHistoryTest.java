package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class CoordinatorRetryHistoryTest {
    private static final Path GAME = Path.of(".");
    private static final String BODY = "Every tree is connected by definition [1].\n# References\n"
            + "[1] A. Author. Graphs. 2020. https://example.org/trees";
    @TempDir Path profile;

    private Notebook open() throws IOException {
        return new Notebook(GAME, profile, profile.resolve("collection"));
    }

    private String start(Notebook book) throws IOException {
        String id = book.start(book.topics().add("Trees", "Check the definition.").id(), "stable", 1).id();
        book.saveDraft(id, 0, "Trees", BODY);
        return id;
    }

    private void record(String id, int step, String revision, String answer, String diagnosis) throws IOException {
        StageHistory.append(profile, id, step, "fixture", "offline", UUID.randomUUID().toString(),
                revision, answer, diagnosis);
    }

    private Message capture(ResearchRun ready, Stage stage, boolean missingSource) throws Exception {
        var book = open();
        String revision = Stage.revisionOf(book, ready.id());
        var requests = new ArrayList<Message>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public StageHistory.Transcript priorContext(int step) throws IOException {
                return StageHistory.indexed(profile, ready.id(), step, "fixture", "offline");
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                assertEquals(ready.step(), step);
                assertEquals(step == 6, search);
                assertFalse(independent);
                requests.add(message);
                if (missingSource) throw ResearchPilot.Unavailable.accepted(ResearchPilot.Unavailable.Issue.NO_SOURCE);
                throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
            }
        };
        try (var pilot = new ResearchPilot(book, GAME, profile, 1, Map.of(ready.step(), stage), ignored -> {})) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(1, requests.size(), result.gaps()::toString);
            if (missingSource) assertTrue(ResearchPilot.missingSourceRetry(result.history().getLast()));
        }
        return requests.getFirst();
    }

    @Test void revisedProofKeepsBothEarlierChecksAndTheReviewersObjectionInOrder() throws Exception {
        var book = open();
        String id = start(book);
        String old = Stage.revisionOf(book, id);
        record(id, 4, old, "提出归纳证明", "首轮诊断缺少单点情形");
        record(id, 4, old, "补上单点情形", "重放证明第二次已通过");
        record(id, 4, old, "独立复核指出图可能为空", "模型复核未通过。未列非空前提。");
        book.saveDraft(id, 1, "Trees", BODY.replace("Every tree", "Every nonempty tree"));
        var ready = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("new", "核实非空假设。"));
        var message = capture(ready, new ProofStage(), false);
        assertTrue(message.instructions().contains("旧版证据只供定位"));
        assertTrue(message.input().contains("核实非空假设。"));
        ordered(message.input(), "Every nonempty tree", "提出归纳证明", "首轮诊断缺少单点情形",
                "补上单点情形", "重放证明第二次已通过", "独立复核指出图可能为空", "未列非空前提。");
        var history = StageHistory.indexed(profile, id, 4, "fixture", "offline");
        assertEquals("", history.feedback(message.input(), Stage.revisionOf(book, id)));
    }

    @Test void missingSearchPreservesEarlierCorrectionsAndAuditDisagreementAcrossReopening() throws Exception {
        var book = open();
        String id = start(book);
        String revision = Stage.revisionOf(book, id);
        record(id, 6, revision, "更正引文位置", "第七页已改为第九页");
        record(id, 6, revision, "初核记录树的定义", "主笔对照认为 C1 是推论，仍需核对原文");
        var skipped = ResearchRun.start(id, 5, 1).dispatch(revision, "fixture");
        var ready = book.saveRun(id, skipped.finish(skipped.pending().id(),
                StepReport.unverified(revision, "未审阅")).skip());
        capture(ready, new ReferenceStage(), true);
        var reopened = open();
        var next = reopened.saveRun(id, reopened.run(id).orElseThrow().extend());
        var message = capture(next, new ReferenceStage(), false);
        assertTrue(message.instructions().contains("上一次检索没有取得可核对的网页来源"));
        assertFalse(message.instructions().contains("未采纳本轮答复"));
        assertFalse(message.instructions().contains("本次独立报告已有网页检索记录"));
        ordered(message.input(), "更正引文位置", "第七页已改为第九页", "初核记录树的定义", "主笔对照认为 C1 是推论");
    }

    private static void ordered(String text, String... parts) {
        int position = 0;
        for (var part : parts) {
            int found = text.indexOf(part, position);
            assertTrue(found >= 0, part);
            position = found + part.length();
        }
    }
}