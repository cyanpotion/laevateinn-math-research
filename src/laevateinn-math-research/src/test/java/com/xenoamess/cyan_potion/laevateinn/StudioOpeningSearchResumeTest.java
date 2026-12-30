package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Real studio consent, workspace, budget and opening workflow with a synthetic search transport. */
final class StudioOpeningSearchResumeTest {
    private static final String QUESTION = "How many edges does a finite path have?";
    private static final String PAGE = "https://example.org/paths";
    private static final String DRAFT_MARKER = "首轮待核查的标记";
    private static final String REPLY = """
            {"status":"COLLISION","summary":"前作定理一覆盖原题。","quote":"前作定理一覆盖原题。","gaps":[],
             "data":{"channels":"合成目录","terms":"finite paths","limits":"合成样本",
              "prior":[{"reference":"A. Example, Counting edges (2024).","url":"https://example.org/paths",
              "locator":"p. 2, Theorem 1","assumptions":"非空有限路径","result":"边数为顶点数减一",
              "comparison":"假设相同且回答了本题","relation":"covered"}]}}
            """;

    private static final class Search implements ResearchProvider {
        final List<Request> requests = new ArrayList<>();
        @Override public String id() { return "fixture"; }
        @Override public String label() { return "Synthetic search"; }
        @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }
        @Override public Session open(Request request) {
            return new Session() {
                @Override public Result execute(Control control) throws IOException {
                    control.check();
                    requests.add(request);
                    return switch (requests.size()) {
                        case 1 -> new Result(REPLY.replace("前作定理一覆盖原题", DRAFT_MARKER), List.of(), 8, 3);
                        case 2 -> new Result(REPLY, List.of(PAGE), 10, 4);
                        default -> fail("Unexpected additional request");
                    };
                }
                @Override public void close() { }
            };
        }
    }

    @ParameterizedTest @EnumSource(Notebook.Harness.class)
    void missingSourceRetriesWithinTheEmptyOpeningPreview(Notebook.Harness harness, @TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        if (harness == Notebook.Harness.DIRECT)
            new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["opening.md"]}}
                """);
        Files.writeString(rules.resolve("opening.md"), "Check the prior result for finite paths.");
        var advisor = SyntheticAdvisor.open(home, profile, (registration, browser) -> {});
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            var owner = advisor.addAccount("合成账号");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("fixture", "Test", List.of("high"))));
            advisor.select("fixture", "high");
            var book = room.notebook;
            var card = book.topics().add("Paths", QUESTION);
            var id = book.startReviewed(card, "", ResearchRun.UNLIMITED, harness).id();
            room.openQueued(id);
            var ready = book.run(id).orElseThrow();
            var revision = Stage.revisionOf(book, id);
            var search = new Search();
            ResearchRun run;
            try (var channel = new StudioChannel(room, id, profile, 70, 1, new ResearchRoutes(List.of(search)));
                 var pilot = new ResearchPilot(book, home, profile, 1, Map.of(1, new OpeningStage()), e -> {})) {
                assertEquals(harness.name(), channel.mode().name());
                var preview = room.authorizationText(ready, 70, channel);
                assertFalse(preview.contains("上轮开题线索（未核实）"));
                channel.approveOpening(ready, revision);
                assertTrue(channel.openingHistory().orElseThrow().preview().isEmpty());
                run = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(120, TimeUnit.SECONDS);
            }

            assertEquals(List.of(Action.DISPATCH, Action.RETRY, Action.DISPATCH, Action.COLLISION),
                    run.history().stream().map(ResearchRun.Event::action).toList(), run.gaps()::toString);
            var retry = run.history().get(1).report();
            assertTrue(retry.receipts().isEmpty());
            assertFalse(retry.reply().contains(DRAFT_MARKER));
            assertTrue(retry.localGaps().getFirst().contains("缺少可核对的查询或网页来源"));
            assertEquals(2, search.requests.size());
            var first = search.requests.getFirst();
            var next = search.requests.getLast();
            assertNotEquals(first.id(), next.id());
            assertTrue(next.message().instructions().contains("补查后重新交付本步"));
            assertFalse(first.message().input().contains(DRAFT_MARKER));
            assertTrue(next.message().input().contains(DRAFT_MARKER));
            assertTrue(next.message().input().contains("未采纳的交付草稿"));
            assertTrue(next.message().input().contains("草稿中的链接不能作为本次检索凭据"));
            assertFalse(next.message().input().contains("上轮开题线索（未核实）"));
            var receipts = BudgetLog.load(profile).receipts();
            assertEquals(List.of(Outcome.FAILED, Outcome.COMPLETED),
                    receipts.stream().map(row -> row.usage().outcome()).toList());
            for (int i = 0; i < search.requests.size(); i++) {
                var request = search.requests.get(i);
                assertEquals(ResearchProvider.WebSearch.REQUIRED, request.searchMode());
                assertFalse(request.independent());
                assertTrue(request.message().input().contains(QUESTION));
                var attempt = run.history().get(i * 2).attempt();
                assertEquals(revision, attempt.revision());
                assertEquals(1, attempt.step());
                assertEquals(BudgetLog.request(owner, id, 1, false, "fixture", request.id()), receipts.get(i).request());
            }
            var overlap = run.history().getLast().report().receipts().getFirst();
            assertEquals(Check.OVERLAP, overlap.check());
            assertEquals(next.id().toString(), overlap.source());
            var prior = overlap.location().split("#", 2)[0];
            var record = new String(book.store().readCommittedEvidence(id, prior, 65536).orElseThrow(), UTF_8);
            assertFalse(record.contains(DRAFT_MARKER));
            assertFalse(run.history().getLast().report().reply().contains(DRAFT_MARKER));
            assertTrue(record.contains("检索页 1  " + PAGE));
            assertTrue(record.contains("匹配（检索页 1）"));
            assertTrue(book.store().open(id).versions().isEmpty());
            assertEquals(run, new Notebook(home, profile).run(id).orElseThrow());
        }
    }
}
