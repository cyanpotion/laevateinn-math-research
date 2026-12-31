package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class OpeningRepairSearchTest {
    private static final String PAGE = "https://example.org/paths";
    private static final String CHECK = "复核路径文献的永久链接和原文定理号。";
    private static final String BLOCKED = """
            {"status":"BLOCKED","summary":"暂时无法核对前作。","quote":"暂时无法核对前作。",
             "gaps":["%s"],"data":{}}
            """.formatted(CHECK);
    private static final String CHOICE = """
            {"status":"BLOCKED","summary":"两种定义会得到不同题目。","quote":"两种定义会得到不同题目。",
             "gaps":["目标是否包含退化路径？"],"data":{"playerDecision":"TARGET"}}
            """;
    private static final String BAD_URL = """
            {"status":"COMPLETE","summary":"初稿已写完。","quote":"初稿已写完。","gaps":[],
             "data":{"title":"Path lengths","body":"A candidate manuscript.",
                     "channels":"合成目录","terms":"finite paths","limits":"仅查合成目录",
                     "prior":[{"reference":"A. Example, Path lengths (2024).","url":"待核",
                               "locator":"p. 2","assumptions":"有限路径","result":"给出边数",
                               "comparison":"仍需比对条件","relation":"partial"}]}}
            """;
    private static final String COLLISION = """
            {"status":"COLLISION","summary":"定理一覆盖了本题。","quote":"定理一覆盖了本题。","gaps":[],
             "data":{"channels":"合成目录","terms":"finite paths","limits":"仅查合成目录",
                     "prior":[{"reference":"A. Example, Path lengths (2024).","url":"%s",
                               "locator":"p. 2, Theorem 1","assumptions":"有限路径","result":"边数等于顶点数减一",
                               "comparison":"条件一致，已给出相同结论","relation":"covered"}]}}
            """.formatted(PAGE);

    @TempDir Path profile;
    private final List<Boolean> searches = new ArrayList<>();

    // Use the same blocked answer in all cases. Only the original decision and request phase differ.
    private ResearchRun run(boolean withHistory, String... replies) throws Exception {
        var home = Path.of(".");
        var shelf = profile.resolve("collection");
        var book = new Notebook(home, profile, shelf);
        var id = book.start(book.topics().add("Paths", "How many edges does a finite path have?").id(), "").id();
        var ready = book.run(id).orElseThrow();
        var revision = Stage.revisionOf(book, id);
        var history = withHistory ? Optional.of(StageHistory.opening(profile, ready, revision,
                book.rules().snapshot(1, RuleLoader.Role.COORDINATOR).digest(), "A", "CODEX"))
                : Optional.<StageHistory.Opening>empty();
        var requests = new HashSet<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public Optional<StageHistory.Opening> openingHistory() { return history; }
            @Override public String send(UUID request, Message message, boolean search, boolean blind, int step) {
                return fail("Missing transport evidence");
            }
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                 boolean blind, int step) throws IOException {
                assertEquals(1, step);
                assertFalse(blind);
                assertTrue(requests.add(request));
                int index = searches.size();
                searches.add(search);
                assertTrue(index < replies.length, "Unexpected dispatch");
                if (!search) {
                    assertEquals(1, index);
                    assertTrue(message.input().contains(replies[0]));
                    if (replies[0].equals(BAD_URL)) assertTrue(message.instructions().contains("data.prior[0].url"));
                }
                if (index == 2) {
                    // The screened draft stays in this grant. Free-form gaps need approved history.
                    assertEquals(withHistory, message.input().contains(CHECK));
                    assertTrue(message.input().contains(BAD_URL));
                    assertEquals(1, book.run(id).orElseThrow().total());
                    assertTrue(book.store().open(id).versions().isEmpty());
                }
                return new ResearchPilot.Response(replies[index], search
                        ? List.of(index == 0 ? "https://example.org/index" : PAGE) : List.of());
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(1, new OpeningStage()), ignored -> {})) {
            var run = pilot.start(ready, 70, revision, channel)
                    .toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(run, new Notebook(home, profile, shelf).run(id).orElseThrow());
            assertTrue(book.store().open(id).versions().isEmpty());
            assertTrue(book.store().readEvidence(id, OpeningStage.priorPath(1)).isEmpty());
            if (run.status() == Status.COLLISION) {
                var saved = book.store().readCommittedEvidence(id, OpeningStage.priorPath(3), 65536).orElseThrow();
                var comparison = new String(saved, UTF_8);
                assertTrue(comparison.contains("检索页 1  " + PAGE));
                assertFalse(comparison.contains("https://example.org/index"));
            }
            return run;
        }
    }

    @Test void aMissingPermanentLinkDuringFormatRepairGetsANewSearchBeforeAnyOverlapDecision() throws Exception {
        var run = run(true, BAD_URL, BLOCKED, COLLISION);
        assertEquals(List.of(true, false, true), searches);
        assertEquals(List.of(Action.DISPATCH, Action.RETRY, Action.DISPATCH, Action.COLLISION),
                run.history().stream().map(ResearchRun.Event::action).toList());
        var retry = run.history().get(1).report();
        assertEquals(StepReport.Meaning.INCOMPLETE, retry.meaning());
        assertTrue(retry.receipts().isEmpty());
        assertTrue(retry.unresolved().contains(CHECK));
        assertEquals(Status.COLLISION, run.status());
        assertEquals(StepReport.Check.OVERLAP, run.history().getLast().report().receipts().getFirst().check());
    }

    @Test void missingPublicEvidenceIsRetriedBeforeARealChoice() throws Exception {
        var run = run(false, BLOCKED, CHOICE);
        assertEquals(List.of(true, true), searches);
        var retry = run.history().get(1);
        assertEquals(Action.RETRY, retry.action());
        assertEquals(StepReport.Meaning.INCOMPLETE, retry.report().meaning());
        assertTrue(retry.report().unresolved().contains(CHECK));
        assertEquals(Status.BLOCKED, run.status());
        assertTrue(run.gaps().contains("目标是否包含退化路径？"));
    }

    @Test void aDecisionOnTheResearchTargetStopsBeforeAnyEditing() throws Exception {
        var run = run(false, CHOICE);
        assertEquals(List.of(true), searches);
        assertEquals(Action.BLOCK, run.history().getLast().action());
        assertEquals(Status.BLOCKED, run.status());
    }

    @Test void aBlockConfirmedWithSearchAvailableEndsTheRetry() throws Exception {
        var run = run(false, BAD_URL, BLOCKED, CHOICE);
        assertEquals(List.of(true, false, true), searches);
        assertEquals(List.of(Action.DISPATCH, Action.RETRY, Action.DISPATCH, Action.BLOCK),
                run.history().stream().map(ResearchRun.Event::action).toList());
        assertEquals(Status.BLOCKED, run.status());
    }

    @Test void repairingAMissingQuoteDoesNotEraseAnExplicitOriginalBlock() throws Exception {
        var run = run(false, CHOICE.replace("\"quote\":\"两种定义会得到不同题目。\",", ""), CHOICE);
        assertEquals(List.of(true, false), searches);
        assertEquals(Action.BLOCK, run.history().getLast().action());
        assertEquals(Status.BLOCKED, run.status());
    }
}
