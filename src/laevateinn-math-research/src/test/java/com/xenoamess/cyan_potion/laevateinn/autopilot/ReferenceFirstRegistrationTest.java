package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprintTest;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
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
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceFirstRegistrationTest {
    private static final String CLAIM = "Two different pairs give the same label";
    private static final String TYPED = "f(7, 18, t) = f(3, 18, t) = z.";
    private static final String EXACT = "f(7, 18,t) = f(3, 18,t) = z.";

    private static String initial(String quote) {
        var data = audit("本轮初核", PREPRINT);
        ((ObjectNode) data.at("/rows/1")).put("claim", CLAIM).put("locator", "PDF p.1").put("quote", quote);
        return """
                {"status":"INCOMPLETE","summary":"初核已完成，仍需独立盲核及对照。","quote":"初核已完成",
                 "gaps":["仍需独立盲核及对照。"],"data":%s}
                """.formatted(data);
    }

    @Test void firstDownloadAllowsSameRoundSpacingRepairBeforeSealing(@TempDir Path home) throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "Which pairs give the same label?").id(), "", 1).id();
        book.saveArticle(id, 0, "Trees", CLAIM + " [1].\n# References\n[1] " + CITATION + " " + PREPRINT);
        String revision = Stage.revisionOf(book, id);
        // A single audit round makes a later wholesale retry distinguishable from a format correction.
        var review = afterProofSkip(id, revision, 1).dispatch(revision, "legacy");
        var ready = book.saveRun(id, LegacySkip.skip(review.finish(review.pending().id(),
                StepReport.unverified(revision, "未核实"))));
        assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(book, id, 1, profile, PREPRINT));
        var bytes = PublicPreprintTest.stamped("2401.12345v2", QUOTE + ".\n" + EXACT + "\nCacheOnly.");
        var pages = List.of(PREPRINT, PREPRINT + "/history");
        var order = new ArrayList<String>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public Optional<ResearchPilot.Preprints> preprints() {
                return Optional.of((origin, active) -> {
                    assertTrue(active.getAsBoolean());
                    assertEquals(PREPRINT, origin);
                    order.add("download");
                    return Optional.of(PublicPreprint.verify(origin, bytes));
                });
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                return fail("Expected observed requests");
            }
            @Override public Response sendObserved(UUID request, Message message, boolean search,
                                                   boolean independent, int step) throws IOException {
                assertEquals(6, step);
                assertFalse(independent);
                var calls = book.run(id).orElseThrow().pending().calls();
                if (search) {
                    assertEquals(calls.coordinator(), request);
                    order.add("initial");
                    return new Response(initial(TYPED), pages);
                }
                assertNotEquals(calls.coordinator(), request);
                assertNotEquals(calls.independent(), request);
                var rules = message.instructions();
                assertTrue(rules.contains("没有执行或搜索权限") && rules.contains("初核表 C1 的 quote"));
                assertTrue(rules.contains("第 8 个字符后删一个空格") && rules.contains("第 22 个字符后删一个空格"));
                assertTrue(message.input().contains(TYPED));
                assertFalse((rules + message.input()).contains(EXACT));
                assertFalse((rules + message.input()).contains("CacheOnly"));
                order.add("repair");
                return new Response(initial(EXACT), List.of());
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> {})) {
            result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(120, TimeUnit.SECONDS);
        }
        assertEquals(List.of("initial", "download", "repair"), order, result.gaps()::toString);
        var reopened = new Notebook(home, profile);
        var event = reopened.run(id).orElseThrow().history().getLast();
        assertTrue(event.report().receipts().stream().anyMatch(r -> r.check() == StepReport.Check.INITIAL));
        var packet = ReferenceStageArchive.committed(reopened, id, event);
        assertTrue(packet.path("sealed").asBoolean());
        assertFalse(packet.has("sourceRepair"));
        assertTrue(SourceDesk.matchQuote(reopened, id, 1, profile, PREPRINT, TYPED, 1).isEmpty());
        assertEquals("sha256:" + ReferenceStageInventory.sha(bytes) + "#page=1", packet.at("/sourcePages/C1").textValue());
        var saved = packet.path("coordinator");
        assertEquals(event.attempt().calls().coordinator().toString(), saved.path("session").textValue());
        assertEquals(EXACT, saved.at("/data/rows/1/quote").textValue());
        assertEquals(pages.size(), saved.at("/correctionSearch/sourceCount").intValue());
        assertEquals(1, saved.at("/correctionSearch/listed").intValue());
    }
}
