package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofVerdictTest;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReviewStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.researchagent.SyntheticCodexCheck;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Real local verification and review storage. All model turns use in-memory app-server pipes. */
@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@Timeout(600)
final class StudioReviewHandoffJourneyTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String ROOT = "laevateinn.proof.nativeRoot";
    private static final String CLAIM = "Theorem 1. One equals one.";
    private static final String PROOF = "Proof. Apply reflexivity.";
    private static final String HEADER = "theorem Example.one : (1 : Nat) = 1 := by";
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id, revision;
    private final List<SyntheticCodexCheck> sessions = new ArrayList<>();
    private final List<Map<String, String>> evidence = new ArrayList<>();

    private void rules() throws IOException {
        Path from = Path.of("math_research_public"), to = home.resolve("math_research_public");
        var loader = new RuleLoader(from);
        var files = new HashSet<>(loader.snapshot(4, RuleLoader.Role.COORDINATOR).paths());
        for (var role : RuleLoader.Role.values()) files.addAll(loader.snapshot(5, role).paths());
        for (String path : files) {
            Files.createDirectories(to.resolve(path).getParent());
            Files.copy(from.resolve(path), to.resolve(path));
        }
    }

    private String reply(Request request, boolean first) throws IOException, InterruptedException {
        var input = request.message().input();
        var run = book.run(id).orElseThrow();
        if (run.step() == 4 && request.independent()) return ProofVerdictTest.pass(input);
        ObjectNode data = JSON.createObjectNode();
        String summary;
        if (run.step() == 4) {
            assertTrue(first);
            for (String name : List.of("Challenge", "Solution")) {
                request.tools().call(name, "write_file", JSON.createObjectNode().put("path", "lean/" + name + ".lean")
                        .put("content", HEADER + (name.equals("Challenge") ? " sorry\n" : "\n  rfl\n")));
            }
            data.putArray("claims").addObject().put("line", 1).put("statement", CLAIM)
                    .put("target", "Example.one").put("premises", "无").put("evidenceLine", 2);
            summary = "本版全文所有数学结论均已完成形式化证明。";
        } else {
            assertEquals(5, run.step());
            assertEquals(request.independent(), request.tools().readOnlyReview());
            var files = new HashMap<String, String>();
            for (String name : List.of("Challenge.lean", "Solution.lean", "claims.json", "execution.json")) {
                files.put(name, request.tools().call(name, "read_evidence", JSON.createObjectNode()
                        .put("path", name).putNull("offset").putNull("length")));
            }
            evidence.add(files);
            String observation = first ? "首轮核对反身律" : "复审核对等式两侧的类型";
            if (request.independent()) {
                assertFalse(input.contains("主笔私记"));
                data.put("basis", "R1").put("excerpt", first ? CLAIM : PROOF)
                        .put("review", observation).put("noAdvice", true).put("exhausted", true);
                data.putArray("issues");
                var scores = data.putObject("scores");
                for (var line : ReviewDesk.template(book, id, 1, home, profile).lines().toList()) {
                    if (line.startsWith("基础·") || line.startsWith("已验证贡献·")) {
                        scores.putObject(line.substring(0, line.length() - 1)).put("score", 4.5)
                                .put("at", "定理一").put("reason", observation).put("gap", "无").put("confidence", "高");
                    }
                }
                summary = "已完成独立审稿。";
            } else {
                assertTrue(input.contains(observation));
                data.put("clear", true).put("excerpt", first ? PROOF : CLAIM)
                        .put("impact", "核对结论和证明，等式成立。").putNull("replacement");
                data.putArray("resolutions");
                summary = first ? "主笔私记，已核对意见。" : "已核对复审意见。";
            }
        }
        var result = JSON.createObjectNode().put("status", "COMPLETE").put("summary", summary).put("quote", summary);
        result.putArray("gaps");
        result.set("data", data);
        return result.toString();
    }

    private ResearchRoutes routes(ResearchSession room, UUID owner, boolean first) throws IOException {
        var roster = SyntheticAccounts.restore(profile, ignored -> SyntheticAccounts.Refresh.OK);
        roster.select(owner);
        return new ResearchRoutes(List.of(new CodexResearchProvider(request -> {
            String answer;
            try {
                answer = reply(request, first);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IOException(stopped);
            }
            String thread = "thread-" + sessions.size();
            var server = new SyntheticCodexCheck(thread, "A");
            sessions.add(server);
            server.events = (request.search() && request.independent() ? """
                    {"method":"item/started","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"ws"}}}
                    {"method":"rawResponseItem/completed","params":{"threadId":"T","turnId":"A","item":{"type":"web_search_call","id":"ws","status":"completed","action":{"type":"open_page","url":"https://example.test/equality"}}}}
                    {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"webSearch","id":"ws","action":{"type":"openPage","url":"https://example.test/equality"}}}}
                    """ : "") + """
                    {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"m","phase":"final_answer","text":%s}}}
                    {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
                    """.formatted(JSON.writeValueAsString(answer));
            server.events = server.events.replace("\"T\"", "\"" + thread + "\"");
            return server.bindRequest(roster, owner, home.resolve("unused"), profile.resolve("research-runs").resolve(id),
                    request.id(), book.rules(), request.model(), request.effort(), request.search(), ignored -> {});
        }, room.network, true, true)));
    }

    private ResearchRun run(ResearchSession room, ResearchRun checkpoint, UUID prior) throws Exception {
        var advisor = room.advisor;
        var target = StudioConsent.previewAccount(advisor.profiles());
        advisor.seedModels(target, List.of(new Model("chosen", "Fixture", List.of("high"))));
        advisor.select("chosen", "high");
        // The first review may automatically extend to seek its peer. Stop before allocating another request.
        room.budget.save(id, room.budget.template(id).replace(prior == null ? "本篇累计请求=不限" : "本篇累计请求=4",
                prior == null ? "本篇累计请求=4" : "本篇累计请求=6"));
        try (var channel = new StudioChannel(room, id, profile, 70, checkpoint.step(), routes(room, target.id(), prior == null));
             var pilot = new ResearchPilot(book, home, profile, 1,
                     Map.of(4, new ProofStage(), 5, new ReviewStage()), ignored -> {})) {
            assertEquals(StudioExecution.Mode.CODEX, channel.mode());
            var task = new AtomicReference<CompletionStage<ResearchRun>>();
            if (prior == null) {
                var confirm = new AtomicReference<ResearchSession.Edit>();
                room.consent.request(advisor::profiles, (title, text, submit) -> confirm.set(submit),
                        error -> fail(error), id, "研究", CLAIM,
                        approved -> task.set(pilot.start(checkpoint, 70, revision, channel)));
                confirm.get().accept(CLAIM);
            } else {
                assertEquals(prior, room.consent.binding(id));
                assertEquals(ResearchRun.Action.REJECT, StudioHandoff.researchStop(checkpoint));
                assertEquals("", channel.previousAttempts(4));
                assertEquals("", channel.previousAttempts(5));
                room.consent.handoff(id, prior, target, advisor::profiles,
                        () -> task.set(pilot.start(book.saveRun(id, checkpoint.recover()), 70, revision, channel)));
            }
            var after = task.get().toCompletableFuture().get(420, TimeUnit.SECONDS);
            assertEquals(target.id(), room.consent.binding(id));
            assertEquals(5, after.step(), after.gaps()::toString);
            assertEquals(prior == null ? ResearchRun.Status.BLOCKED : ResearchRun.Status.LIMIT,
                    after.status(), after.gaps()::toString);
            var reopened = new Notebook(home, profile);
            assertEquals(after, reopened.run(id).orElseThrow());
            assertTrue(ProofStage.current(new Stage.Context(reopened, home, profile, after, 1, 70, revision)));
            return after;
        }
    }

    @Test void sameEditionProofAndFirstOpinionSurviveHandoffButTheWriterThreadDoesNot() throws Exception {
        rules();
        profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (owner, browser) -> {});
        String previous = System.setProperty(ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            UUID a = advisor.addAccount("甲"), b = advisor.addAccount("乙");
            advisor.login(a);
            advisor.login(b);
            assertTrue(advisor.followPriority());
            book = room.notebook;
            var version = LeanToolchains.choose(System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
            String lock = LeanToolchains.resolve(version, LeanToolchains.offline()).orElseThrow();
            id = book.start(book.topics().add("Equality", "Is one equal to one?").id(), lock, 1).id();
            book.saveDraft(id, "Equality", CLAIM + "\n" + PROOF);
            revision = Stage.revisionOf(book, id);
            var ready = book.saveRun(id, ResearchRun.start(id, 4, 1).instruct("start", "核对定理一。"));
            var first = run(room, ready, null);
            assertTrue(first.history().stream().anyMatch(e -> e.step() == 4 && e.action() == ResearchRun.Action.PASS
                    && e.report().receipts().stream().anyMatch(r -> r.check() == Check.LOCAL_PROOFS)));
            var sheet = first.history().stream().filter(e -> e.step() == 5 && e.report() != null)
                    .flatMap(e -> e.report().receipts().stream())
                    .filter(r -> r.check() == Check.REVIEW).findFirst().orElseThrow();
            byte[] opinion = book.store().readCommittedEvidence(id, sheet.location(), 1 << 20).orElseThrow();
            assertTrue(JSON.readTree(opinion).toString().contains("首轮核对反身律"));
            assertTrue(StageHistory.indexed(profile, id, 5, a.toString(), "CODEX").text().contains("主笔私记"));
            assertEquals(4, sessions.size());
            assertTrue(sessions.stream().noneMatch(s -> s.pipe.isAlive()));

            SyntheticAccounts.open(profile).markUsageLimited(a);
            assertTrue(advisor.refreshUsagePause());
            assertTrue(advisor.followPriority());
            assertEquals(b, StudioConsent.previewAccount(advisor.profiles()).id());
            var second = run(room, first, a);
            assertEquals(first.history(), second.history().subList(0, first.history().size()));
            assertEquals(revision, Stage.revisionOf(book, id));
            assertArrayEquals(opinion, book.store().readCommittedEvidence(id, sheet.location(), 1 << 20).orElseThrow());
            assertTrue(second.history().getLast().report().receipts().stream()
                    .anyMatch(r -> r.check() == Check.EQUAL_REVIEWS));
            assertEquals(4, evidence.size());
            assertEquals(1, evidence.stream().distinct().count());
            assertTrue(evidence.getFirst().get("Solution.lean").contains("rfl"));
            assertEquals(List.of(a, a, a, a, b, b), BudgetLog.load(profile).receipts().stream()
                    .map(row -> row.request().owner().registration()).toList());
            assertEquals(6, sessions.size());
            for (int i = 4; i < 6; i++) {
                var pipe = sessions.get(i).pipe;
                assertEquals("thread/start", pipe.sent(0).path("method").textValue());
                assertEquals("thread-" + i, pipe.sent(1).at("/params/threadId").textValue());
                assertFalse(pipe.sent(1).toString().contains("主笔私记"));
                assertFalse(pipe.isAlive());
            }
        } finally {
            if (previous == null) System.clearProperty(ROOT);
            else System.setProperty(ROOT, previous);
        }
    }
}
