package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Timeout(180)
final class OptimizeQuoteRepairJourneyTest {
    private static final String MARKER = "@manuscript/main.tex";
    private static final String ORIGINAL = "https://example.invalid/revision";
    private static final String REPAIR = "https://example.invalid/correction";

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void authorCorrectsOnlyTheExcerptAgainstTheFrozenManuscriptInTheSameAttempt(
            boolean intermediate, @TempDir Path profile) throws Exception {
        assumeTrue(TexCompiler.available(), "Requires a local MiKTeX or TeX Live installation");
        var home = Path.of(".");
        var shelf = profile.resolve("researches");
        var book = new Notebook(home, profile, shelf);
        var article = ManuscriptJourneyTest.paths();
        var id = book.start(book.topics().add(article.title(), article.question()).id(), "stable", 1).id();
        var script = new ManuscriptJourneyTest.Script(book, id, home, article);
        var channel = new ResearchPilot.Channel() {
            UUID author;
            ResearchRun.Attempt reserved;
            String rejected;
            String corrected;
            int corrections;

            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean blind, int step) {
                return fail("Expected a response with transport metadata");
            }

            @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search,
                    int step, String revision, boolean proofFiles) throws IOException {
                var reply = script.send(request, message, search, false, step);
                if (step != 3) return new ResearchPilot.Response(reply, List.of());
                assertNull(author, "A format correction must not restart the research");
                author = request;
                reserved = book.run(id).orElseThrow().pending();
                assertNotNull(reserved);
                assertTrue(message.instructions().contains(MARKER));
                var envelope = (ObjectNode) new JsonMapper().readTree(reply);
                var data = (ObjectNode) envelope.required("data");
                // Undo the script's unrelated old-draft error. Only the new support excerpt is wrong.
                data.set("before", article.optimization().required("before"));
                data.put("body", MARKER);
                var sources = data.putObject("sources");
                sources.putArray("estimate").add(ORIGINAL);
                sources.putArray("policy");
                sources.putArray("comparable");
                if (intermediate) {
                    envelope.put("status", "INCOMPLETE").putArray("gaps").add("还可精简推导。");
                    data.put("stop", "continue");
                    ((ObjectNode) data.required("selfCheck")).put("stopping", false);
                }
                corrected = envelope.toString();
                // The bibliography is in the file, but cannot serve as evidence from the main text.
                data.put("support", AuditJourneyTest.CITATION);
                rejected = envelope.toString();
                return new ResearchPilot.Response(rejected, List.of(ORIGINAL), null, article.revised());
            }

            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                    boolean blind, int step) throws IOException {
                assertEquals(3, step);
                assertFalse(search);
                assertFalse(blind);
                assertEquals(1, ++corrections);
                assertNotEquals(author, request);
                assertEquals(reserved, book.run(id).orElseThrow().pending());
                assertEquals(1, book.store().open(id).versions().size());
                assertTrue(message.instructions().contains("data.support"));
                assertTrue(message.instructions().contains("保留原标记 " + MARKER));
                assertTrue(message.input().contains(rejected));
                assertTrue(message.input().contains(article.revised()));
                assertTrue(message.input().contains("本轮主笔检索地址"));
                // A correction cannot supply a second search or substitute a new workspace snapshot.
                return new ResearchPilot.Response(corrected, List.of(REPAIR), null, "Unselected replacement.");
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(1, new OpeningStage(),
                2, new JournalStage(), 3, new OptimizeStage(), 4, new ProofStage()), ignored -> {})) {
            result = pilot.start(book.run(id).orElseThrow(), 35, Stage.revisionOf(book, id), channel)
                    .toCompletableFuture().get(150, TimeUnit.SECONDS);
        }
        assertEquals(List.of(1, 2, 3), script.steps, result.gaps()::toString);
        assertEquals(1, channel.corrections, result.gaps()::toString);
        var events = result.history().stream().filter(e -> e.step() == 3).toList();
        assertEquals(List.of(Action.DISPATCH, intermediate ? Action.RETRY : Action.PASS),
                events.stream().map(ResearchRun.Event::action).toList());
        var accepted = events.getLast();
        assertEquals(channel.reserved, accepted.attempt());
        assertEquals(intermediate ? 3 : 4, result.step());
        if (intermediate) {
            assertEquals(ResearchRun.Status.LIMIT, result.status());
            assertTrue(accepted.gaps().contains("还可精简推导。"));
        } else {
            assertTrue(accepted.report().receipts().stream().anyMatch(r -> r.check() == Check.TARGET));
        }
        var reopened = new Notebook(home, profile, shelf);
        assertEquals(result, reopened.run(id).orElseThrow());
        assertEquals(2, reopened.store().open(id).versions().size());
        assertEquals(article.revised(), reopened.draft(id, 2).orElseThrow().body());
        assertTrue(reopened.articleBuildVerified(id, 2));
        var report = OptimizeStage.searchReport(reopened, id, accepted).orElseThrow();
        assertTrue(report.contains("本轮估计依据 | `" + ORIGINAL + "` | 检索页 1"));
        assertFalse(report.contains(REPAIR));
    }
}
