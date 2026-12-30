package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReviewJourneyProgress.Round;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprintTest;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceInitialSpacingJourneyTest {
    private static final String CLAIM = "We order the pairs lexicographically";
    private static final String EXACT = "(t, u) pairs are ordered lexicographically.";
    private static final String TYPED = "(t,u) pairs are ordered lexicographically.";
    private static final String INITIAL = "主笔初核专用依据";
    private static final String BLIND = "独立盲核专用依据";

    private static String table(String note, String quote) {
        var data = audit(note, PREPRINT);
        ((ObjectNode) data.at("/rows/0")).put("corrections", PREPRINT);
        var second = ((ObjectNode) data.at("/rows/1")).deepCopy()
                .put("id", "C2").put("claim", CLAIM).put("locator", "PDF p.1").put("quote", quote);
        data.withArray("rows").add(second);
        return note.equals(INITIAL) ? """
                {"status":"INCOMPLETE","summary":"初核已完成，仍需独立盲核及对照。","quote":"初核已完成",
                 "gaps":["仍需独立盲核及对照。"],"data":%s}
                """.formatted(data) : complete(data);
    }

    private static String complete(ObjectNode data) {
        return """
                {"status":"COMPLETE","summary":"已完成全文引用核验。","quote":"已完成全文引用核验",
                 "gaps":[],"data":%s}
                """.formatted(data);
    }

    @Test void initialSpacingRepairKeepsTheFirstSearchAndSealsBeforeBlindReview(@TempDir Path home)
            throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 5);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "How are the pairs ordered?").id(), "", 2).id();
        book.saveArticle(id, 0, "Trees", FIRST + "\n" + SECOND + "\n" + CLAIM + " [1].\n# References\n[1] "
                + CITATION + " " + PREPRINT);
        var pdf = PublicPreprintTest.stamped("2401.12345v2", QUOTE + ".\n" + EXACT + "\nCacheOnly.");
        assertTrue(SourceDesk.registerPublic(book, id, 1, profile, PREPRINT, "2401.12345v2", pdf));
        assertTrue(SourceDesk.matchQuote(book, id, 1, profile, PREPRINT, TYPED, 1).isEmpty());
        String location = SourceDesk.matchQuote(book, id, 1, profile, PREPRINT, EXACT, 1).orElseThrow();
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, afterProofSkip(id, revision, 2));
        var other = new Script(book, id, 1, home, profile);
        var order = new ArrayList<String>();
        var pages = List.of(PREPRINT, "https://arxiv.org/pdf/2401.12345v2");
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                return fail("Expected observed requests");
            }
            @Override public Response sendObserved(UUID request, Message message, boolean search,
                                                   boolean independent, int step) throws IOException {
                if (step != 6) return new Response(other.send(request, message, search, independent, step),
                        search ? List.of(PREPRINT) : List.of());
                var run = book.run(id).orElseThrow();
                var pending = run.pending();
                var calls = pending.calls();
                String input = message.input(), rules = message.instructions();
                if (pending.number() == 1) {
                    assertFalse(independent);
                    if (search) {
                        assertEquals(calls.coordinator(), request);
                        order.add("initial");
                        return new Response(table(INITIAL, TYPED), pages);
                    }
                    assertNotEquals(calls.coordinator(), request);
                    assertNotEquals(calls.independent(), request);
                    assertTrue(rules.contains("仅修复上一份最终交付的格式") && rules.contains("没有执行或搜索权限"));
                    assertTrue(rules.contains("初核表 C2 的 quote") && rules.contains("第 3 个字符后加一个空格"));
                    assertTrue(input.contains(TYPED) && input.contains(INITIAL));
                    for (String hidden : List.of(BLIND, EXACT, "CacheOnly")) assertFalse((rules + input).contains(hidden));
                    order.add("spacing");
                    return new Response(table(INITIAL, EXACT), List.of());
                }
                if (independent && search) {
                    assertEquals(calls.independent(), request);
                    assertFalse((rules + input).contains(INITIAL));
                    assertFalse(input.contains(TYPED));
                    order.add("blind");
                    return new Response(table(BLIND, EXACT), List.of(PREPRINT));
                }
                if (independent) {
                    order.add("opinion");
                    return new Response(ReferenceVerdictTest.pass(input), List.of());
                }
                assertEquals(List.of("initial", "spacing", "blind"), order, run.gaps()::toString);
                assertTrue(search && input.contains(INITIAL) && input.contains(BLIND));
                assertEquals(calls.coordinator(), request);
                order.add("compare");
                var data = compare();
                data.withArray("compared").add("C2");
                return new Response(complete(data), List.of(PREPRINT));
            }
        };
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        ResearchRun result;
        var progress = new ReviewJourneyProgress();
        var expectedRounds = List.of(new Round(5, 1, 1), new Round(5, 1, 2),
                new Round(6, 1, 1), new Round(6, 1, 2), new Round(7, 1, 1));
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, progress::accept)) {
            result = progress.await(pilot.start(ready, 70, revision, channel), Duration.ofSeconds(180), expectedRounds);
        }
        assertEquals(List.of("initial", "spacing", "blind", "compare", "opinion"), order, result.gaps()::toString);
        assertEquals(ResearchRun.Status.SHELVED, result.status(), result.gaps()::toString);
        var reopened = new Notebook(home, profile);
        var audits = reopened.run(id).orElseThrow().history().stream()
                .filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(List.of(ResearchRun.Action.RETRY, ResearchRun.Action.PASS),
                audits.stream().map(ResearchRun.Event::action).toList());
        var initial = audits.getFirst();
        assertTrue(initial.report().receipts().stream().anyMatch(r -> r.check() == Check.INITIAL));
        var archive = ReferenceStage.verifiedPublication(reopened, id, audits.getLast());
        assertEquals(initial.attempt().id(), archive.comparison().path("initialAttempt").textValue());
        assertEquals(location, archive.seal().at("/sourcePages/C2").textValue());
        var saved = archive.seal().path("coordinator");
        assertEquals(initial.attempt().calls().coordinator().toString(), saved.path("session").textValue());
        assertEquals(EXACT, saved.at("/data/rows/2/quote").textValue());
        assertEquals(pages.size(), saved.at("/correctionSearch/sourceCount").intValue());
        assertEquals(1, saved.at("/correctionSearch/listed").intValue());
    }
}
