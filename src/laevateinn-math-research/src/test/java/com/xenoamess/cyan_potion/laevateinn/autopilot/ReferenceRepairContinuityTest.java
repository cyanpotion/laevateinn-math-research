package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;

class ReferenceRepairContinuityTest {
    private static final String SOURCE = "https://example.invalid/trees/errata-index";
    private static final String GAP = "C1 仍须核对定义是否涵盖单顶点树。";

    private static String malformed(int correction) {
        var table = audit("R1 已查到首版出版记录，核对稿 " + correction, ORIGIN);
        ((ObjectNode) table.at("/rows/0")).remove("corrections");
        return """
                {"status":"INCOMPLETE","summary":"书目仍待复核。","quote":"书目仍待复核","gaps":[],"data":%s}
                """.formatted(table).strip();
    }

    @Test void freshSearchReceivesPriorFindingsAndProgressAfterTenFailedCorrections(@TempDir Path home)
            throws Exception {
        copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Are trees connected?").id(), "", 1).id();
        String body = FIRST + "\n# References\n[1] " + CITATION + " " + ORIGIN;
        book.saveDraft(id, 0, "Trees", body);
        String revision = Stage.revisionOf(book, id);
        var review = afterProofSkip(id, revision, 1).dispatch(revision, "fixture");
        var ready = book.saveRun(id, review.finish(review.pending().id(),
                StepReport.unverified(revision, "未审稿")).skip());
        String first = """
                {"status":"INCOMPLETE","summary":"尚需修订。","quote":"尚需修订","gaps":["%s"],
                 "data":{"mode":"revise","title":"Trees","body":%s,"reason":"请核对定义适用范围。",
                         "issues":["C1"],"pending":["R1"]}}
                """.formatted(GAP, new JsonMapper().writeValueAsString(body));
        var searches = new ArrayList<String>();
        var repairs = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public boolean continueVerification() { return true; }
            @Override public void remember(int step, UUID request, String current, String text, String evidence)
                    throws IOException {
                StageHistory.append(profile, id, step, "fixture", "offline", request.toString(), current, text, evidence);
            }
            @Override public StageHistory.Transcript priorContext(int step) throws IOException {
                return StageHistory.indexed(profile, id, step, "fixture", "offline");
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertEquals(6, step);
                assertFalse(independent || search);
                assertEquals(2, searches.size());
                assertTrue(message.input().contains(malformed(repairs.size())));
                assertTrue(message.instructions().contains("data.rows[0].corrections"));
                repairs.add(request);
                return malformed(repairs.size());
            }
            @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search, int step,
                                                               String current, boolean proofFiles) throws IOException {
                assertEquals(6, step);
                assertTrue(search);
                assertEquals(revision, current);
                assertEquals(book.run(id).orElseThrow().pending().calls().coordinator(), request);
                searches.add(message.input());
                return switch (searches.size()) {
                    case 1 -> new ResearchPilot.Response(first, List.of(ORIGIN));
                    // The transport saw the errata page. The entire malformed table omits its address.
                    case 2 -> new ResearchPilot.Response(malformed(0), List.of(SOURCE,
                            "https://example.invalid/omitted?value=private", "file:///omitted-local", SOURCE));
                    default -> throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                };
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> {})) {
            result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
        assertEquals(3, searches.size(), result.gaps()::toString);
        assertEquals(10, repairs.size());
        assertEquals(10, repairs.stream().distinct().count());
        var rounds = result.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(2, rounds.size());
        assertTrue(rounds.getLast().report().localRetryOnly());
        String input = searches.getLast();
        assertTrue(input.contains("I1-C1-EDIT"));
        assertTrue(input.contains("I1-R1-PENDING"));
        assertTrue(input.contains(GAP));
        assertTrue(input.contains(malformed(10)));
        assertFalse(input.contains(ReferenceStage.SEALED_TABLE));
        String feedback = channel.priorContext(6).feedback(input, revision);
        assertTrue(feedback.contains("data.rows[0].corrections"), feedback);
        assertFalse(input.contains("omitted"));
        assertEquals(input.indexOf(SOURCE), input.lastIndexOf(SOURCE));
        assertTrue(input.contains(SOURCE), "下一轮缺少本次实际检索取得的勘误索引网址");
    }
}
