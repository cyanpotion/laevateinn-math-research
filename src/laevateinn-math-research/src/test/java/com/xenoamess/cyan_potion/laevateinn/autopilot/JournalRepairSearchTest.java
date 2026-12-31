package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class JournalRepairSearchTest {
    private static final String FIRST = "https://synthetic.invalid/original";
    private static final String REPAIR = "https://synthetic.invalid/format";
    private static final String FRESH = "https://synthetic.invalid/rechecked";
    private static final String BLOCKED = """
            {"status":"BLOCKED","summary":"仍需核对费用。","quote":"仍需核对费用。","gaps":["是否允许新增费用？"],"data":{"playerDecision":"COST"}}
            """;

    private static String survey(String journal, String page, boolean missingFee) {
        var data = JournalStageTest.sample();
        var first = (ObjectNode) data.at("/routes/0");
        first.put("期刊", journal);
        for (var route : data.path("routes")) {
            for (var field : JournalStage.SOURCES) {
                var source = route.path(field).asText();
                ((ObjectNode) route).put(field, page + source.substring(source.indexOf(" | ")));
            }
        }
        if (missingFee) first.remove("费用来源");
        data.putObject("selfCheck").put("policy", true).put("cost", true).put("fit", true);
        return """
                {"status":"COMPLETE","summary":"选刊完成。","quote":"选刊完成。","gaps":[],"data":%s}
                """.formatted(data);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void onlyTheSearchBehindTheAcceptedSurveyCanSupplyItsCandidateAndPages(
            boolean repairBlocked, @TempDir Path profile) throws Exception {
        var home = Path.of(".");
        var shelf = profile.resolve("collection");
        var book = new Notebook(home, profile, shelf);
        var id = book.start(book.topics().add("Trees", "Is a path unique?").id(), "stable").id();
        book.saveDraft(id, "Trees", "A tree has a unique path between any two vertices.");
        var revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, ResearchRun.start(id, 2).instruct("survey", "核实公开费用条款。"));
        var searches = new ArrayList<Boolean>();
        var requests = new ArrayList<UUID>();
        String selected = repairBlocked ? "Second Survey" : "First Survey";
        String other = repairBlocked ? "First Survey" : "Second Survey";
        var channel = new ResearchPilot.Channel() {
            String first;
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean blind, int step) {
                return fail("Expected a response with transport metadata");
            }
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                 boolean blind, int step) throws IOException {
                assertFalse(blind);
                if (step == 3) {
                    assertTrue(message.input().contains(selected));
                    assertFalse(message.input().contains(other));
                    return new ResearchPilot.Response(BLOCKED, List.of(FRESH));
                }
                assertEquals(2, step);
                assertFalse(requests.contains(request));
                requests.add(request);
                searches.add(search);
                assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
                assertTrue(book.store().readEvidence(id, JournalSearchReport.FILE).isEmpty());
                assertTrue(new VenueAutomation(book, id, 1, home, profile).registered().isEmpty());
                if (requests.size() == 1) {
                    first = survey("First Survey", FIRST, true);
                    return new ResearchPilot.Response(first, List.of(FIRST));
                }
                assertTrue(message.input().contains(first));
                if (requests.size() == 2) {
                    assertFalse(search);
                    assertTrue(message.instructions().contains("data.routes[0].费用来源"));
                    return new ResearchPilot.Response(repairBlocked ? BLOCKED : survey("First Survey", FIRST, false),
                            List.of(REPAIR));
                }
                assertTrue(repairBlocked && search);
                assertEquals(3, requests.size());
                return new ResearchPilot.Response(survey("Second Survey", FRESH, false), List.of(FRESH));
            }
        };
        ResearchRun run;
        try (var pilot = new ResearchPilot(book, home, profile, 1,
                Map.of(2, new JournalStage(), 3, new OptimizeStage()), ignored -> {})) {
            run = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
        assertEquals(repairBlocked ? List.of(true, false, true) : List.of(true, false), searches);
        var events = run.history().stream().filter(e -> e.step() == 2 && e.report() != null).toList();
        assertEquals(repairBlocked ? List.of(Action.RETRY, Action.PASS) : List.of(Action.PASS),
                events.stream().map(ResearchRun.Event::action).toList());
        if (repairBlocked) {
            assertEquals(Meaning.INCOMPLETE, events.getFirst().report().meaning());
            assertTrue(events.getFirst().report().receipts().isEmpty());
        }
        var accepted = events.getLast().report();
        String source = (repairBlocked ? requests.getLast() : requests.getFirst()).toString();
        assertFalse(accepted.receipts().isEmpty());
        assertTrue(accepted.receipts().stream().allMatch(r -> source.equals(r.source()) && revision.equals(r.revision())));
        assertEquals(3, run.step());
        assertEquals(Action.BLOCK, run.history().getLast().action());
        var cold = new Notebook(home, profile, shelf);
        assertEquals(run, cold.run(id).orElseThrow());
        var slot = new VenueAutomation(cold, id, 1, home, profile).registered().orElseThrow();
        assertEquals(selected, slot.target().journal().name());
        assertFalse(slot.submitted());
        var report = new String(cold.store().readCommittedEvidence(id, JournalSearchReport.FILE, 1 << 20)
                .orElseThrow(), UTF_8);
        assertTrue(report.contains("本轮检索元数据共列出 1 个可比对页面"));
        assertTrue(report.contains("其中 33 栏的网址在清单中"));
        assertTrue(report.contains(repairBlocked ? FRESH : FIRST));
        assertFalse(report.contains(other) || report.contains(REPAIR));
    }
}
