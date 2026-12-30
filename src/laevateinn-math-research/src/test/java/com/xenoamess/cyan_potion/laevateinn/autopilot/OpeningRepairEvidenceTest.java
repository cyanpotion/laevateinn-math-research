package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class OpeningRepairEvidenceTest {
    private static final String OBSERVED = "https://example.org/initial-search";
    private static final String FRESH = "https://example.org/new-search";
    private static final String CLAIM = "Only the first and last vertices have degree one.";
    private static final String PRIOR = """
            "channels":"合成目录","terms":"finite paths","limits":"仅查英文",
            "prior":[{"reference":"A. Example, Path endpoints (2024).","url":"%s",
                      "locator":"Theorem 1","assumptions":"非平凡有限路径","result":"端点数为二",
                      "comparison":"%s","relation":"%s"}]
            """;
    // A valid bibliography and manuscript, missing only the author's selfCheck.
    private static final String FIRST = """
            {"status":"COMPLETE","summary":"已完成初稿。","quote":"已完成初稿。","gaps":[],
             "data":{"title":"Counting Path Endpoints",
                     "body":"# Abstract\\nWe count endpoints of a finite path.\\n\\n# Introduction\\nWe use the path convention of [1].\\n\\nTheorem. A nontrivial path has two endpoints.\\n\\nProof. %s",
                     %s}}
            """.formatted(CLAIM, PRIOR.formatted("https://example.org/bibliography", "仍需核对适用范围", "partial"));
    private static final String SECOND = """
            {"status":"COLLISION","summary":"已有相同结论。","quote":"已有相同结论。","gaps":[],"data":{%s}}
            """.formatted(PRIOR.formatted(FRESH, "假设和结论均相同", "covered"));

    @ParameterizedTest
    @ValueSource(strings = {"INCOMPLETE", "BLOCKED", "EXHAUSTED"})
    void authorKeepsTheFirstDraftAndPublicLeadsButMustSearchAgain(String repair, @TempDir Path profile)
            throws Exception {
        var home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var id = book.start(book.topics().add("Paths", "How many endpoints does a nontrivial path have?").id(), "").id();
        var ready = book.run(id).orElseThrow();
        var revision = Stage.revisionOf(book, id);
        var history = StageHistory.opening(profile, ready, revision,
                book.rules().snapshot(1, RuleLoader.Role.COORDINATOR).digest(), "A", "CODEX");
        var repairs = new ArrayList<Message>();
        var searches = new ArrayList<Message>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public Optional<StageHistory.Opening> openingHistory() { return Optional.of(history); }
            @Override public String send(UUID request, Message message, boolean search, boolean blind, int step) {
                return fail("Expected a response with separate transport evidence");
            }
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                 boolean blind, int step) {
                assertEquals(1, step);
                assertFalse(blind);
                if (search) {
                    searches.add(message);
                    return switch (searches.size()) {
                        case 1 -> new ResearchPilot.Response(FIRST, List.of(OBSERVED,
                                "https://example.org/index?note=private-query", "http://localhost/private-page"));
                        case 2 -> new ResearchPilot.Response(SECOND, List.of(FRESH));
                        default -> fail("Unexpected extra search");
                    };
                }
                repairs.add(message);
                String reply = repair.equals("EXHAUSTED") ? "invalid envelope " + repairs.size() : """
                        {"status":"%s","summary":"原文待核。","quote":"原文待核。","gaps":["复核假设。"],"data":{}}
                        """.formatted(repair);
                return new ResearchPilot.Response(reply, List.of());
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(1, new OpeningStage()), ignored -> {})) {
            var end = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.COLLISION, end.status());
            assertEquals(2, searches.size());
            assertEquals(repair.equals("EXHAUSTED") ? FormatRepair.ATTEMPTS : 1, repairs.size());
            assertTrue(book.store().open(id).versions().isEmpty());
            assertTrue(book.store().readEvidence(id, OpeningStage.priorPath(1)).isEmpty());
            var saved = book.store().readCommittedEvidence(id, OpeningStage.priorPath(3), 65536).orElseThrow();
            var report = new String(saved, UTF_8);
            assertTrue(report.contains("检索页 1  " + FRESH));
            assertFalse(report.contains(OBSERVED));
            assertAll(() -> repairs.forEach(OpeningRepairEvidenceTest::assertLeads),
                    () -> assertLeads(searches.getLast()));
        }
    }

    private static void assertLeads(Message message) {
        var material = message.input();
        assertAll(() -> assertTrue(material.contains(CLAIM), "First manuscript"),
                () -> assertTrue(material.contains(OBSERVED), "Transport-only source"),
                () -> assertFalse(material.contains("private-query")),
                () -> assertFalse(material.contains("private-page")));
    }
}
