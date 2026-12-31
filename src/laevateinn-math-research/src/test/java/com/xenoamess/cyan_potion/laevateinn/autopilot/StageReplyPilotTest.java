package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Real opening, verification and persistence with a synthetic transport. */
final class StageReplyPilotTest {
    private static final String PAGE = "https://example.org/paths";
    private static final String ORIGINAL = """
            {Status:"COLLISION", " ＳＵＭＭＡＲＹ ":"前作已覆盖。", quote:"前作已覆盖。", gaps:[],
             "DATA":{"channels":"合成目录","terms":"finite paths","limits":"仅查英文",
                     "prior":[{"reference":"A. Example, Path endpoints (2024).","url":"%s",
                      "locator":"Theorem 1","assumptions":"非平凡有限路径","result":"端点数为二",
                      "comparison":"假设和结论均相同","relation":"covered"}]}}
            """.formatted(PAGE);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void oneDispatchKeepsOriginalSearchAndLocalReceipt(boolean needsQuote, @TempDir Path profile) throws Exception {
        var home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var topic = book.topics().add("Paths", "How many endpoints does a nontrivial path have?");
        var id = book.start(topic.id(), "", 1).id();
        var initial = needsQuote ? ORIGINAL.replace("quote:\"前作已覆盖。\",", "") : ORIGINAL;
        var calls = new ArrayList<UUID>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean blind, int step) {
                return fail("Expected transport evidence.");
            }
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                 boolean blind, int step) {
                assertEquals(1, step);
                assertFalse(blind);
                calls.add(request);
                if (calls.size() == 1) {
                    assertTrue(search);
                    return new ResearchPilot.Response(initial, List.of(PAGE));
                }
                assertTrue(needsQuote);
                assertEquals(2, calls.size());
                assertFalse(search);
                assertTrue(message.input().contains(initial));
                assertTrue(message.instructions().contains("只补交顶层字段 quote"));
                return new ResearchPilot.Response("{quote:\"前作已覆盖。\"}", List.of("https://example.org/correction"));
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(1, new OpeningStage()), ignored -> {})) {
            var run = pilot.start(book.run(id).orElseThrow(), 70, Stage.revisionOf(book, id), channel)
                    .toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(ResearchRun.Status.COLLISION, run.status());
            assertEquals(1, run.total());
            assertEquals(needsQuote ? 2 : 1, calls.size());
            var report = run.history().getLast().report();
            assertEquals("前作已覆盖。", report.quote());
            var receipt = report.receipts().getFirst();
            assertEquals(StepReport.Check.OVERLAP, receipt.check());
            assertEquals(calls.getFirst().toString(), receipt.source());
            var archive = book.store().readCommittedEvidence(id, OpeningStage.priorPath(1), 65536).orElseThrow();
            assertTrue(new String(archive, UTF_8).contains("检索页 1  " + PAGE));
            assertFalse(new String(archive, UTF_8).contains("/correction"));
        }
    }
}
