package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofVerdictTest;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.RetryProofReuseTest;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** No network or native tools. Exercise the desktop's actual authorization, workspace and history. */
final class StudioProofOpinionHistoryTest {
    private static final String CLAIM = "Theorem 1. One equals one.";
    private static final String HEAD = "theorem Trial.one : (1 : Nat) = 1 := by";
    private static final String AUTHOR = """
            {"status":"COMPLETE","summary":"本版全文所有数学结论均已完成形式化证明。",
             "quote":"本版全文所有数学结论均已完成形式化证明。","gaps":[],
             "data":{"claims":[{"line":1,"statement":"%s","target":"Trial.one","premises":"无","evidenceLine":2}]}}
            """.formatted(CLAIM).strip();
    // Force a paged request, with a supplementary code point before the last finding.
    private static final String PROBLEM = "coverage 证据不足。L1 尚有疑点。"
            + "需复查𝑛的取值。".repeat(1800) + "最后一处请核对 L2。";
    private static final String DIAGNOSIS = "模型复核依据不足。" + PROBLEM;
    @TempDir Path home;

    private static final class Offline implements ResearchProvider {
        private static final Pattern MORE = Pattern.compile("\\n\\[next offset=(\\d+)]\\z");
        private int calls;
        private UUID reader;
        private String opinion, retry;

        @Override public String id() { return "offline"; }
        @Override public String label() { return "Offline"; }
        @Override public Set<Capability> capabilities() { return Set.of(Capability.WEB_SEARCH); }
        @Override public Session open(Request request) {
            return new Session() {
                @Override public Result execute(Control control) throws IOException, InterruptedException {
                    control.check();
                    assertFalse(request.search());
                    switch (++calls) {
                        case 1 -> {
                            assertFalse(request.independent());
                            if (control.posts() != null) control.posts().beforeTool(1, 1);
                            write("Challenge", HEAD + " sorry\n");
                            write("Solution", HEAD + "\n  rfl\n");
                            if (control.posts() != null) control.posts().next();
                            return new Result(AUTHOR, List.of(), 1, 1);
                        }
                        case 2 -> {
                            assertTrue(request.independent());
                            reader = request.id();
                            opinion = ProofVerdictTest.reject(request.message().input(), "coverage", "UNKNOWN", PROBLEM);
                            return new Result(opinion, List.of(), 1, 1);
                        }
                        case 3 -> {
                            assertFalse(request.independent());
                            if (control.posts() != null) control.posts().beforeTool(1, 1);
                            retry = readRequest();
                            if (control.posts() != null) control.posts().next();
                            // The next writer has received the history. Do not produce another proposal.
                            throw new ResearchPilot.Unavailable(ResearchPilot.Delivery.REJECTED);
                        }
                        default -> throw new AssertionError("Unexpected dispatch");
                    }
                }

                private void write(String module, String text) throws IOException, InterruptedException {
                    assertEquals("saved", request.tools().call(module, "write_file", JsonNodeFactory.instance.objectNode()
                            .put("path", "lean/" + module + ".lean").put("content", text)));
                }

                private String readRequest() throws IOException, InterruptedException {
                    var input = new StringBuilder();
                    int offset = 0;
                    while (true) {
                        String page = request.tools().call("read-" + offset, "read_file",
                                JsonNodeFactory.instance.objectNode().put("path", "request.txt")
                                        .put("offset", offset).putNull("length"));
                        var more = MORE.matcher(page);
                        if (!more.find()) return input.append(page).toString();
                        input.append(page, 0, more.start());
                        int next = Integer.parseInt(more.group(1));
                        assertTrue(next > offset);
                        offset = next;
                    }
                }

                @Override public void close() { }
            };
        }
    }

    private static void select(ResearchSession room, UUID expected) throws IOException {
        var advisor = room.advisor;
        assertTrue(advisor.followPriority());
        var selected = StudioConsent.previewAccount(advisor.profiles());
        assertEquals(expected, selected.id());
        advisor.seedModels(selected, List.of(new Model("chosen", "Fixture", List.of("high"))));
        advisor.select("chosen", "high");
    }

    @ParameterizedTest @EnumSource(Notebook.Harness.class)
    void unknownIsRedeliveredAndReopensOnlyForItsWriter(Notebook.Harness mode) throws Exception {
        var rules = Path.of("math_research_public");
        for (String name : new RuleLoader(rules).snapshot(4, RuleLoader.Role.COORDINATOR).paths()) {
            var copy = home.resolve("math_research_public").resolve(name);
            Files.createDirectories(copy.getParent());
            Files.copy(rules.resolve(name), copy);
        }
        var profile = home.resolve("profile");
        if (mode == Notebook.Harness.DIRECT)
            new StudioExecution(profile).save(StudioExecution.Feature.RESEARCH, StudioExecution.Mode.DIRECT);
        var model = new Offline();
        var routes = new ResearchRoutes(List.of(model));
        String id, revision;
        UUID owner, replacement;
        ResearchRun settled;
        var advisor = SyntheticAdvisor.open(home, profile, (account, browser) -> {});
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            owner = advisor.addAccount("First");
            replacement = advisor.addAccount("Replacement");
            advisor.login(owner);
            advisor.login(replacement);
            select(room, owner);
            var book = room.notebook;
            var card = book.topics().add("One", "Prove reflexivity.");
            id = book.startReviewed(card, "leanprover/lean4:v4.10.0", 1, mode).id();
            book.saveDraft(id, "One", CLAIM + "\nProof. By reflexivity.");
            revision = Stage.revisionOf(book, id);
            var ready = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("all", "核对全文。"));
            StudioGoal.save(profile, id, "70");
            try (var channel = new StudioChannel(room, id, profile, 70, 4, routes);
                 var pilot = new ResearchPilot(book, home, profile, 1,
                         Map.of(4, RetryProofReuseTest.syntheticStage()), ignored -> {})) {
                assertEquals(mode.name(), channel.mode().name());
                var accept = new AtomicReference<ResearchSession.Edit>();
                var task = new AtomicReference<CompletionStage<ResearchRun>>();
                room.consent.request(advisor::profiles, (title, text, confirm) -> accept.set(confirm),
                        message -> fail(message), id, "研究", CLAIM,
                        approved -> task.set(pilot.start(ready, 70, revision, channel)));
                accept.get().accept(CLAIM);
                settled = task.get().toCompletableFuture().get(300, TimeUnit.SECONDS);
            }
            assertEquals(owner, room.consent.binding(id));
            assertEquals(3, model.calls, settled.gaps()::toString);
            assertTrue(model.retry.contains(model.opinion));
            assertTrue(model.retry.contains(DIAGNOSIS));
        }

        try (var room = new ResearchSession(home, profile, false, SyntheticAdvisor.remembered(home, profile, 0))) {
            room.accounts.refresh.close();
            select(room, owner);
            var saved = room.notebook.run(id).orElseThrow();
            assertEquals(settled, saved);
            assertEquals(owner, room.consent.binding(id));
            assertNull(saved.pending());
            assertEquals(4, saved.step());
            assertEquals(2, saved.group());
            assertTrue(saved.history().stream().anyMatch(e -> e.action() == ResearchRun.Action.EXTEND));
            var retry = saved.history().stream().filter(e -> e.action() == ResearchRun.Action.RETRY).findFirst().orElseThrow();
            var report = retry.report();
            assertEquals(revision, report.revision());
            assertEquals(StepReport.Meaning.INCOMPLETE, report.meaning());
            assertEquals(List.of(DIAGNOSIS), report.localGaps());
            assertEquals(List.of(StepReport.Check.COMMIT), report.receipts().stream().map(StepReport.Receipt::check).toList());
            String reader = report.receipts().getFirst().source();
            assertEquals(model.reader.toString(), reader);
            try (var channel = new StudioChannel(room, id, profile, 70, 4, routes)) {
                var history = channel.priorContext(4);
                assertEquals(revision, history.revision());
                assertEquals(DIAGNOSIS, history.diagnostics());
                assertTrue(history.text().contains(model.opinion));
                assertTrue(StageHistory.containsRequest(profile, id, 4, owner.toString(), mode.name(), reader, revision));
                assertTrue(model.retry.endsWith(history.text()));
                assertEquals(AUTHOR, StageHistory.precedingAnswer(profile, id, 4, owner.toString(),
                        mode.name(), reader, revision).orElseThrow());
                assertFalse(history.feedback(model.retry, revision).isEmpty());
                room.notebook.saveDraft(id, "One", CLAIM + "\nProof. Apply reflexivity again.");
                String changed = Stage.revisionOf(room.notebook, id);
                assertNotEquals(revision, changed);
                assertTrue(history.feedback(model.retry, changed).isEmpty());
                assertFalse(StageHistory.containsRequest(profile, id, 4, owner.toString(), mode.name(), reader, changed));
            }
            assertFalse(StageHistory.containsRequest(profile, id, 4, replacement.toString(), mode.name(), reader, revision));
            SyntheticAccounts.open(profile).markUsageLimited(owner);
            assertTrue(room.advisor.refreshUsagePause());
            select(room, replacement);
            try (var other = new StudioChannel(room, id, profile, 70, 4, routes)) {
                assertTrue(other.previousAttempts(4).isEmpty());
            }
            assertEquals(3, model.calls);
        }
    }
}
