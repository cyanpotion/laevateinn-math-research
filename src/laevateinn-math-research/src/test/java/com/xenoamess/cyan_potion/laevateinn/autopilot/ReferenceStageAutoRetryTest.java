package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ReferenceStageAutoRetryTest {
    private static final String BODY = AuditJourneyTest.FIRST + "\n" + AuditJourneyTest.SECOND
            + "\n# References\n[1] " + AuditJourneyTest.CITATION + " ";
    private static final String BAD_INITIAL = "https://example.invalid:0/trees/history";
    private static final String BAD_BLIND = "https://example.invalid:99999/trees/history";

    @Test void proposalsNeedUsablePortsButOlderManuscriptsRetainTheirEditTargets() throws Exception {
        for (String url : List.of("https://doi.org/10.1234/abc", "https://example.org:443/a?key=x#p",
                "https://example.org:1/p", "https://example.org:8443/p", "https://example.org:65535/p")) {
            assertTrue(ReferenceStageInventory.https(url), url);
            ReferenceStageInventory.checkStructure(BODY + url);
        }
        for (String port : List.of("", "0", "65536", "99999")) {
            String url = "https://example.org:" + port + "/p";
            assertFalse(ReferenceStageInventory.https(url), url);
            String old = BODY + url;
            var error = assertThrows(IOException.class, () -> ReferenceStageInventory.checkStructure(old));
            assertTrue(error.getMessage().contains("R1") && error.getMessage().contains("端口"));
            assertEquals(List.of(url), ReferenceStageInventory.scan("", "", old, "[1][1]").origins());
            assertEquals(Set.of("R1", "C1"), ReferenceStageInventory.checkEditIds(old, Set.of("R1")));
            ReferenceStageInventory.preserveStructure(old, BODY + AuditJourneyTest.ORIGIN);
            assertThrows(IOException.class, () -> ReferenceStageInventory.preserveStructure(old, old));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {1, 3})
    void malformedPortsAreCorrectedByEachReaderBeforeComparisonAndOpinion(int limit, @TempDir Path home)
            throws Exception {
        assumeTrue(TexCompiler.available());
        AuditJourneyTest.copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", limit).id();
        book.saveArticle(id, 0, "Trees", BODY + AuditJourneyTest.ORIGIN);
        AuditJourneyTest.registerSource(book, id, 1, home, profile);
        String revision = Stage.revisionOf(book, id);
        var run = ResearchRun.start(id, 4, limit);
        while (run.step() < 6) {
            while (run.status() == ResearchRun.Status.READY) {
                run = run.dispatch(revision, "legacy");
                run = run.finish(run.pending().id(), StepReport.unverified(revision, "未核实"));
            }
            run = LegacySkip.skip(run);
        }
        book.saveRun(id, run);
        var script = new AuditJourneyTest.Script(book, id, 1, home, profile);
        var repairs = new ArrayList<String>();
        var channel = new ResearchPilot.Channel() {
            private String corrected;
            @Override public boolean continueVerification() { return limit == 1; }
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                if (step == 7) {
                    var code = Pattern.compile("经验绑定码 ([a-f0-9-]{36})").matcher(message.input());
                    assertTrue(code.find());
                    return """
                            {"status":"COMPLETE","summary":"已完成","quote":"已完成","gaps":[],
                             "data":{"selfCheck":{"evidence":true,"scope":true,"nextAction":true},"binding":"%s","anchor":"%s","judgment":"起初以为所有树都含至少一条边。",
                              "discovery":"单顶点树没有边，必须区分顶点数量。","scope":"适用于允许单顶点的有限树。",
                              "nextCheck":"先核对单顶点的边界情形。"}}
                            """.formatted(code.group(1), AuditJourneyTest.SECOND);
                }
                assertEquals(6, step);
                if (corrected != null) {
                    assertFalse(search);
                    assertTrue(message.instructions().contains("data.rows[0].corrections"));
                    assertTrue(message.input().contains(independent ? BAD_BLIND : BAD_INITIAL));
                    repairs.add(independent ? "blind" : "initial");
                    String reply = corrected;
                    corrected = null;
                    return reply;
                }
                assertFalse(message.input().contains(BAD_BLIND));
                assertFalse(message.input().contains(BAD_INITIAL));
                String reply = script.send(request, message, search, independent, step);
                if (!search) return reply;
                var audit = new JsonMapper().readTree(reply);
                if (!audit.at("/data/mode").asText().equals("audit")) return reply;
                corrected = reply;
                ((ObjectNode) audit.at("/data/rows/0")).put("corrections", independent ? BAD_BLIND : BAD_INITIAL);
                return audit.toString();
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1,
                Map.of(6, new ReferenceStage(), 7, new LessonsStage()), ignored -> {})) {
            result = pilot.start(run, 70, revision, channel).toCompletableFuture().get(120, TimeUnit.SECONDS);
        }
        assertEquals(ResearchRun.Status.SHELVED, result.status(), result.gaps()::toString);
        assertEquals(List.of("initial", "blind"), repairs);
        assertEquals(limit == 1 ? 1 : 0, result.history().stream()
                .filter(e -> e.step() == 6 && e.action() == ResearchRun.Action.EXTEND).count());
        assertEquals(result, new Notebook(home, profile).run(id).orElseThrow());
        assertEquals(List.of("6.1.main", "6.2.independent", "6.2.main"), script.calls);
        assertEquals(1, script.opinions.size());
        var decisions = result.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(2, decisions.size());
        assertEquals(ResearchRun.Action.PASS, decisions.get(1).action());
        assertTrue(decisions.get(1).report().receipts().stream().anyMatch(r -> r.check() == StepReport.Check.MODEL_OPINION));
    }
}
