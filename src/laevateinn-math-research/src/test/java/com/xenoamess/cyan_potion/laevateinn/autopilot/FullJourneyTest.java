package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.FullJourneyDraw;
import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import com.xenoamess.cyan_potion.laevateinn.ResponsesJourney;
import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.career.Career.Achievement;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofEnvironment;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ManuscriptJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Steps 0–7 on one local paper with synthetic search results, model replies and cited material. */
@Timeout(480)
final class FullJourneyTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String TARGET = "Paths.degreeSum";
    private static final String TOTAL = "Every natural edge count $m$ satisfies $m + m = (1 + 1)m$.";
    private static final String GENERAL = "Counts.total";
    private static final String ZERO = "Counts.zero";
    private static final String PROOF_QUOTE = "本版全文所有数学结论均已完成形式化证明。";
    private static final String PROOF_SUMMARY = PROOF_QUOTE + "定理一采用分配律，定理二核对零值情形。";
    private static final String AUDIT_QUOTE = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
    private static final String AUDIT_SUMMARY = AUDIT_QUOTE + "共核对一条书目和一处引用。";
    private static final String NATIVE_ROOT = "laevateinn.proof.nativeRoot";
    private static final String FIRST_HEADER = "theorem " + GENERAL + " (m : Nat) : m + m = (1 + 1) * m := by";
    private static final String ZERO_HEADER = "theorem " + ZERO + " : (0 : Nat) + 0 = 0 ∧ (1 + 1) * (0 : Nat) = 0 := by";
    private static final ProofSources FILES = new ProofSources(
            FIRST_HEADER + " sorry\n" + ZERO_HEADER + " sorry\n",
            FIRST_HEADER + "\n  rw [Nat.add_mul, Nat.one_mul]\n" + ZERO_HEADER + "\n  constructor\n  rfl\n  rfl\n");
    private Article article;
    private boolean nativeProof;
    private boolean direct;
    private String approvedForm;
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id;
    private final Set<UUID> proofRequests = new HashSet<>();
    private final Opinions opinions = new Opinions();

    /** Correlate the fresh, tool-free requests with the receipts saved in the original workflow rounds. */
    static final class Opinions {
        private record Seen(UUID request, String digest) {}
        private final Map<Integer, Seen> seen = new HashMap<>();

        void observe(int step, UUID request, Message message) {
            var hashes = message.input().lines().filter(line -> line.matches("executionSha256=[0-9a-f]{64}")).toList();
            assertEquals(1, hashes.size());
            String digest = hashes.getFirst().substring("executionSha256=".length());
            assertNull(seen.put(step, new Seen(request, digest)), "Duplicate independent opinion");
        }

        void verify(ResearchRun finished, AuditJourneyTest.Script audit) {
            assertEquals(finished.skipped().contains(4) ? Set.of(6) : Set.of(4, 6), seen.keySet());
            assertEquals(List.of(seen.get(6).request()), audit.opinions);
            assertEquals(seen.size(), seen.values().stream().map(Seen::request).distinct().count());
            for (var event : finished.history()) {
                if (event.report() == null) continue;
                var report = event.report();
                var receipts = report.receipts().stream().filter(r -> r.check() == Check.MODEL_OPINION).toList();
                var expected = seen.get(event.step());
                if (expected == null || event.action() != Action.PASS) {
                    assertTrue(receipts.isEmpty());
                    continue;
                }
                assertEquals(event.step() == 4 ? PROOF_QUOTE : AUDIT_QUOTE, report.quote());
                assertEquals(event.step() == 4 ? PROOF_SUMMARY : AUDIT_SUMMARY, report.reply());
                assertEquals(1, receipts.size());
                var opinion = receipts.getFirst();
                assertEquals(report.revision(), opinion.revision());
                assertEquals(expected.request().toString(), opinion.source());
                assertTrue(opinion.location().matches("model-opinion-v1:" + event.step() + ":"
                        + expected.digest() + ":[0-9a-f]{64}"));
                assertTrue(report.gaps(event.step()).isEmpty());
            }
        }
    }

    // The article states arithmetic identities. The cited tree definition supplies context.
    private static Article counting() {
        String title = "Doubling an Edge Count";
        String before = "This follows by distributivity.";
        String support = "Distribute multiplication over the sum of two ones and use the multiplicative identity.";
        String after = support + "\n\nTheorem 2. " + AuditJourneyTest.ZERO + "\n\nProof. Evaluate both sides at zero.";
        String body = """
                # Abstract
                We compare two ways to write twice a natural number.

                # Introduction
                %s
                To keep two tallies of an edge count, let $m$ be any natural number, including zero.
                We compare the sum of the tallies with the product of their number and their common size.

                # Arithmetic
                Theorem 1. %s

                Proof. %s
                """.formatted(AuditJourneyTest.FIRST, TOTAL, before).strip();
        var opening = opening().put("title", title).put("body", body).put("terms", "tree edge count, doubling");
        ((ObjectNode) opening.at("/prior/0"))
                .put("comparison", "只采用树的定义作为背景，本稿核对两份计数的算术表达式");
        var revised = optimization().put("title", title).put("body", withReference(body.replace(before, after)))
                .put("question", "两份相同的自然数计数如何用乘法表示").put("claim", TOTAL).put("support", support)
                .put("before", before).put("after", after).put("deferred", "暂缓多份计数的推广")
                .put("weakness", "未展开分配律或说明零值").put("impact", "补充乘法单位元与零值计算")
                .put("assessment", "两种算术表达式及零值边界已有逐步说明");
        return new Article("How can two copies of a natural edge count be combined?", opening, revised);
    }

    private final class ThroughProof implements ResearchPilot.Channel {
        private final ManuscriptJourneyTest.Script author = new ManuscriptJourneyTest.Script(book, id, home, article);
        private final AuditJourneyTest.Script audit = new AuditJourneyTest.Script(book, id, 2, home, profile);

        @Override public boolean valid() { return author.valid(); }
        @Override public void close() { author.close(); audit.close(); }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                throws IOException {
            if (independent && !search) opinions.observe(step, request, message);
            if (step < 4) return author.send(request, message, search, independent, step);
            if (step > 4) return audit.send(request, message, search, independent, step);
            assertEquals(4, step);
            assertFalse(search);
            if (independent) {
                assertTrue(nativeProof);
                assertEquals(2, proofRequests.size());
                assertFalse(proofRequests.contains(request));
                assertEquals(2, ClaimDesk.reviewed(book, id, 2, profile).orElseThrow().rows().size());
                return proofVerdict(message, TOTAL);
            }
            assertTrue(proofRequests.add(request));
            var run = book.run(id).orElseThrow();
            assertEquals(Status.PENDING, run.status());
            assertEquals(proofRequests.size(), run.pending().number());
            if (nativeProof) {
                assertTrue(message.input().contains(TOTAL));
                if (run.used() == 0) return declarations(book.draft(id).orElseThrow().body().lines().toList());
                assertEquals(1, run.used(), run.gaps()::toString);
                assertTrue(ClaimDesk.reviewed(book, id, 2, profile).isPresent());
                return proofReply(JSON.createObjectNode());
            }
            assertTrue(message.input().contains(CLAIM));
            var lines = book.draft(id).orElseThrow().body().lines().toList();
            int theorem = lines.indexOf("Theorem 1. " + CLAIM) + 1;
            int proof = lines.indexOf(lines.stream().filter(line -> line.startsWith("Proof. ")).findFirst()
                    .orElseThrow()) + 1;
            assertTrue(theorem > 0 && proof > theorem);
            var reply = JSON.createObjectNode().put("status", "INCOMPLETE")
                    .put("summary", "已清点主定理。尚未核定声明或重放证明。").put("quote", "尚未核定声明或重放证明。");
            reply.putArray("gaps").add("需要核对声明及本机验证。");
            reply.putObject("data").putArray("claims").addObject()
                    .put("line", theorem).put("statement", CLAIM).put("target", TARGET)
                    .put("premises", "有限且非空的路径").put("evidenceLine", proof);
            return reply.toString();
        }
    }

    static String proofVerdict(Message message, String theorem) throws IOException {
        assertEquals("独立复核本机形式化证据。只依据提供的材料按约定返回结果。", message.instructions());
        String prompt = message.input();
        var data = JSON.readTree(prompt.substring(prompt.lastIndexOf('\n') + 1));
        assertTrue(data.path("context").asText().contains(theorem));
        assertEquals(proofReply(JSON.createObjectNode()), data.path("originalReply").textValue());
        var execution = JSON.readTree(data.path("execution").textValue());
        assertEquals("native", execution.path("mode").textValue());
        assertEquals(2, execution.path("claims").size());
        var runs = execution.path("runs");
        assertEquals(2, runs.size());
        assertEquals(Set.of("LEAN", "COMPARATOR"), runs.valueStream()
                .map(run -> run.path("tool").textValue()).collect(Collectors.toSet()));
        for (var run : runs) {
            assertEquals(0, run.path("exitCode").asInt(-1));
            assertFalse(run.path("timedOut").asBoolean(true));
            assertEquals(2, run.path("targets").size());
            assertFalse(run.path("output").asText().isBlank());
        }
        return ProofVerdictTest.pass(prompt);
    }

    static String proofReply(ObjectNode data) {
        var reply = JSON.createObjectNode().put("status", "COMPLETE")
                .put("summary", PROOF_SUMMARY).put("quote", PROOF_QUOTE);
        reply.putArray("gaps");
        if (!data.has("claims")) data.putArray("claims");
        reply.set("data", data);
        return reply.toString();
    }

    private String declarations(List<String> lines) {
        var data = JSON.createObjectNode();
        var claims = data.putArray("claims");
        for (String target : List.of(GENERAL, ZERO)) {
            String theorem = target.equals(GENERAL) ? "Theorem 1. " + TOTAL : "Theorem 2. " + AuditJourneyTest.ZERO;
            int line = lines.indexOf(theorem);
            assertTrue(line >= 0 && lines.get(line + 2).startsWith("Proof."));
            claims.addObject().put("line", line + 1).put("statement", theorem).put("target", target)
                    .put("premises", "无").put("evidenceLine", line + 3);
        }
        if (direct) return proofReply(data); // The actual Lean files arrive through workspace tools.
        var proofs = data.putArray("declarations");
        proofs.addObject().put("target", GENERAL).put("statement", "(m : Nat) : m + m = (1 + 1) * m")
                .put("proof", "rw [Nat.add_mul, Nat.one_mul]");
        proofs.addObject().put("target", ZERO).put("statement", ": (0 : Nat) + 0 = 0 ∧ (1 + 1) * (0 : Nat) = 0")
                .put("proof", "constructor\nrfl\nrfl");
        return proofReply(data);
    }

    private ResearchRun send(ResearchPilot pilot, ResearchPilot.Channel channel) throws Exception {
        var ready = book.run(id).orElseThrow();
        assertEquals(Status.READY, ready.status());
        var settled = pilot.start(ready, 35, Stage.revisionOf(book, id), channel)
                .toCompletableFuture().get(240, TimeUnit.SECONDS);
        assertFalse(pilot.busy());
        assertFalse(channel.valid());
        assertEquals(settled, book.run(id).orElseThrow());
        return settled;
    }

    private void approve(ResearchPilot pilot, ResearchRun result) throws Exception {
        assertEquals(Status.BLOCKED, result.status(), result.gaps()::toString);
        assertEquals(1, result.used());
        assertTrue(result.history().getLast().report().receipts().isEmpty());
        String preview = ClaimDesk.template(book, id, 2, home, profile);
        assertTrue(preview.contains(GENERAL) && preview.contains(ZERO) && preview.contains("Nat.add_mul"));
        ClaimDesk.save(book, id, 2, home, profile, preview.replace("启用候选=否", "启用候选=是")
                .replace("全文核定=否", "全文核定=是"));
        assertEquals(2, ClaimDesk.reviewed(book, id, 2, profile).orElseThrow().rows().size());
        approvedForm = ClaimDesk.template(book, id, 2, home, profile);
        var resumed = pilot.change(id, ResearchRun::recover);
        assertEquals(4, resumed.step());
        assertTrue(resumed.skipped().isEmpty());
    }

    private void restoreLegacyProofSkip(ResearchPilot pilot, ResearchRun result) throws Exception {
        for (int attempt = 1; attempt <= result.limit(); attempt++) {
            assertEquals(attempt, result.used());
            assertEquals(attempt, proofRequests.size());
            var report = result.history().getLast().report();
            assertNotNull(report);
            assertTrue(report.localGaps().contains("请在研究记录中固定本篇 Lean 版本。"), result.gaps()::toString);
            assertTrue(report.receipts().isEmpty());
            if (attempt == result.limit()) break;
            assertEquals(Status.BLOCKED, result.status());
            // A fresh player decision is needed for every further attempt at this prerequisite.
            pilot.change(id, ResearchRun::recover);
            result = send(pilot, new ThroughProof());
        }
        assertEquals(Status.LIMIT, result.status());
        assertTrue(ClaimDesk.template(book, id, 2, home, profile).contains(TARGET));
        assertTrue(ClaimDesk.reviewed(book, id, 2, profile).isEmpty());
        assertEquals(Notebook.Kind.NOTES, book.kind(id));
        assertThrows(IllegalStateException.class, () -> pilot.change(id, ResearchRun::skip));
        assertEquals(result, book.run(id).orElseThrow());
        var skipped = book.saveRun(id, LegacySkip.skip(result));
        assertEquals(5, skipped.step());
        assertEquals(Set.of(4), skipped.skipped());
    }

    @Test void fromTopicToReopenedSecondEditionWithALegacyUnverifiedProofSkip() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires local MiKTeX or TeX Live");
        journey(paths(), "stable", 10);
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void fromSingleDrawThroughNativeProofToReopenedShelfWithoutSkippingAnyStage() throws Exception {
        nativeJourney();
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void directResponsesFromSingleDrawThroughWorkspaceAndApprovalToReopenedShelf() throws Exception {
        direct = true;
        nativeJourney();
    }

    private void nativeJourney() throws Exception {
        assertTrue(TexCompiler.available(), "Requires local MiKTeX or TeX Live");
        Path tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        assertTrue(tools.isAbsolute() && Files.isDirectory(tools.resolve("bin")));
        String previous = System.setProperty(NATIVE_ROOT, tools.toString());
        try {
            nativeProof = true;
            journey(counting(), System.getProperty("laevateinn.test.nativeVersion", "4.37.1"), 1);
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
        }
    }

    private void checkNative(Stage.Context c, StepReport report) throws IOException {
        var review = ClaimDesk.reviewed(c.notebook(), id, c.edition(), profile).orElseThrow();
        assertThrows(IOException.class, () -> ClaimDesk.template(c.notebook(), id, 2, home, profile));
        assertThrows(IOException.class, () -> ClaimDesk.propose(c.notebook(), id, 2, profile, review.rows()));
        assertThrows(IOException.class, () -> ClaimDesk.save(c.notebook(), id, 2, home, profile, approvedForm));
        assertEquals(review, ClaimDesk.reviewed(c.notebook(), id, 2, profile).orElseThrow());
        assertTrue(ProofStage.current(c), "上架后同版证明回执仍须可核对");
        assertEquals(2, proofRequests.size());
        var receipt = report.receipts().stream().filter(r -> r.check() == Check.LOCAL_PROOFS).findFirst().orElseThrow();
        assertTrue(receipt.location().matches("sha256:[0-9a-f]{64}"));
        String path = "research/proofs/" + receipt.location().substring("sha256:".length()) + ".json";
        byte[] archive = c.notebook().store().readEvidence(id, path).orElseThrow();
        assertEquals("sha256:" + ProofStageInventory.hash(archive), receipt.location());
        var replay = JSON.readValue(archive, Formalization.Replay.class);
        assertEquals(c.revision(), replay.revision());
        assertEquals(receipt.source(), replay.session());
        assertEquals(Set.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR), replay.runs().stream()
                .map(Formalization.Run::tool).collect(Collectors.toSet()));
        for (var run : replay.runs()) {
            assertTrue(run.local() && run.cleanBuild() && !run.isolated());
            assertEquals(List.of(GENERAL, ZERO), run.targets().stream().map(Formalization.Target::target).toList());
        }
    }

    private Card drawAndStart(Article plan, String version, int count) throws Exception {
        article = plan;
        AuditJourneyTest.copyRules(home, 0);
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        Preference.LEAN.save(profile, version);
        if (direct) ResponsesJourney.selectDirect(profile);
        id = FullJourneyDraw.start(home, profile, article.title(), article.question(), AuditJourneyTest.ORIGIN, count);
        var reviews = book.topics().batches();
        assertEquals(1, reviews.size());
        var review = reviews.getFirst();
        assertEquals(count, review.target());
        assertEquals(count, review.registered());
        assertTrue(Files.isRegularFile(Path.of(review.report())));
        assertEquals(count, review.cards().size(), review.issues()::toString);
        var draw = book.topics().latestReveal().orElseThrow();
        assertEquals(review, draw);
        var card = draw.cards().stream().filter(c -> c.title().equals(article.title())).findFirst().orElseThrow();
        assertEquals(article.question(), card.question());
        assertFalse(card.manual() || card.started());
        assertEquals("B", card.grade());
        assertEquals(AuditJourneyTest.ORIGIN, card.source());
        assertEquals(review.id(), card.batchId());
        assertEquals(card, book.origin(id).orElseThrow());
        assertEquals(ResearchRun.start(id, 1, 10), book.run(id).orElseThrow());
        assertTrue(ProofEnvironment.load(profile).isEmpty());
        return card;
    }

    @Test void reopeningTheDrawnCardOfflineResumesTheSamePaperBeforeAnyCompilation() throws Exception {
        var card = drawAndStart(paths(), "stable", 10);
        try (var room = new ResearchSession(home, profile, false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("filter_topics", JSON.createObjectNode().put("conditions", "来源=抽取\n开题=是"));
            assertEquals(1, room.state().path("cards").intValue());
            room.execute("press", JSON.createObjectNode().put("id", "start"));
            var state = room.state();
            assertEquals("DESK", state.path("screen").textValue());
            assertEquals(1, state.path("step").intValue());
            assertEquals("READY", state.path("status").textValue());
        }
        assertEquals(1, book.store().list().size());
        assertEquals(card, book.origin(id).orElseThrow());
        assertEquals(ResearchRun.start(id, 1, 10), book.run(id).orElseThrow());
    }

    private void journey(Article plan, String version, int count) throws Exception {
        var card = drawAndStart(plan, version, count);
        String revised = article.revised();
        var stages = Map.<Integer, Stage>of(1, new OpeningStage(), 2, new JournalStage(), 3, new OptimizeStage(),
                4, new ProofStage(), 5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        ResearchRun finished;
        try (var responses = direct ? new ResponsesJourney(home, profile, id, AuditJourneyTest.ORIGIN, FILES) : null;
             var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> { })) {
            var first = new ThroughProof();
            var result = send(pilot, direct ? responses.channel(first) : first);
            assertTrue(opinions.seen.isEmpty());
            if (direct) responses.verifyDraft();
            assertEquals(List.of(1, 2, 3, 3), first.author.steps);
            assertEquals(revised, book.draft(id, 2).orElseThrow().body());
            assertEquals(4, result.step(), result.gaps()::toString);
            assertEquals(10, result.limit());
            if (nativeProof) approve(pilot, result);
            else restoreLegacyProofSkip(pilot, result);
            if (direct) responses.verifyApproved();
            AuditJourneyTest.registerSource(book, id, 2, home, profile);
            var continuation = new ThroughProof();
            finished = send(pilot, direct ? responses.channel(continuation) : continuation);
            if (direct) responses.verifyTurns();
            assertEquals(Status.SHELVED, finished.status(), () -> finished.step() + " " + finished.gaps());
            opinions.verify(finished, continuation.audit);
            assertEquals(List.of("5.1.independent", "5.1.main", "5.2.independent", "5.2.main",
                    "6.1.main", "6.2.independent", "6.2.main", "7.1.main"), continuation.audit.calls);
        }
        assertEquals(nativeProof ? 11 : 19, finished.total());
        assertEquals(nativeProof ? Set.of() : Set.of(4), finished.skipped());
        var passed = finished.history().stream().filter(e -> e.action() == Action.PASS).toList();
        assertEquals(nativeProof ? List.of(1, 2, 3, 4, 5, 6, 7) : List.of(1, 2, 3, 5, 6, 7),
                passed.stream().map(ResearchRun.Event::step).toList());
        assertEquals(nativeProof ? 1 : 0, finished.history().stream().filter(e -> e.report() != null)
                .flatMap(e -> e.report().receipts().stream()).filter(r -> r.check() == Check.LOCAL_PROOFS).count());
        var reopened = new Notebook(home, profile);
        assertEquals(finished, reopened.run(id).orElseThrow());
        if (direct) assertEquals(Notebook.Harness.DIRECT, reopened.harness(id).orElseThrow());
        assertEquals(Notebook.Kind.COMPLETED, reopened.kind(id));
        assertEquals(card, reopened.origin(id).orElseThrow());
        assertEquals(1, reopened.topics().batches().size());
        assertEquals(count, reopened.topics().cards().size());
        assertTrue(reopened.topics().latestReveal().orElseThrow().cards().contains(card));
        assertEquals(List.of(card.id()), reopened.topics().cards().stream()
                .filter(c -> id.equals(c.paperId())).map(Card::id).toList());
        assertEquals(List.of(id), reopened.store().readShelf(10).stream().map(row -> row.id()).toList());
        assertEquals(revised, reopened.draft(id).orElseThrow().body());
        for (int edition : List.of(1, 2)) assertTrue(reopened.articleBuildVerified(id, edition));
        for (var event : passed) {
            int edition = event.step() < 3 ? 1 : 2;
            assertEquals(LessonBook.archivedRevision(reopened.store(), id, edition), event.report().revision());
            assertTrue(event.report().receipts().stream().map(StepReport.Receipt::check).toList()
                    .containsAll(StepReport.required(event.step())));
        }
        var context = new Stage.Context(reopened, home, profile, finished, 2, 35, Stage.revisionOf(reopened, id));
        assertTrue(ReviewStage.current(context));
        ReferenceStage.verifyPublication(reopened, id, passed.stream().filter(e -> e.step() == 6).findFirst().orElseThrow());
        assertTrue(LessonsStage.matchesAudit(context));
        var career = new Career(profile).refresh(reopened);
        assertTrue(career.unreadable().isEmpty());
        assertEquals(1, career.completed());
        assertEquals(1.0, career.affection());
        assertEquals(nativeProof ? 0 : 1, career.skipped());
        assertEquals(nativeProof ? Set.of(id) : Set.of(), career.localProofs());
        assertEquals(nativeProof ? Set.of(Achievement.FIRST_PAPER, Achievement.LOCAL_PROOFS)
                : Set.of(Achievement.FIRST_PAPER), career.achievements());
        assertEquals(career, new Career(profile).refresh(reopened));
        if (nativeProof) checkNative(context, passed.get(3).report());
        var lessons = new LessonBook(home).inspect(reopened.store(), id, 2);
        assertTrue(lessons.indexed() && lessons.checklistReady());
        assertEquals(1, lessons.lessons().size());
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
        var root = reopened.store().open(id).directory();
        assertEquals("", git(root, "remote"));
        assertEquals("", git(root, "status", "--porcelain"));
        try (var room = new ResearchSession(home, profile, false)) {
            for (String control : List.of("library", "book_0")) {
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", control)).path("ok").asBoolean());
            }
            var state = room.state();
            assertEquals("DESK", state.path("screen").textValue());
            assertEquals("COMPLETED", state.path("kind").textValue());
            assertEquals(2, state.path("edition").intValue());
            assertTrue(state.path("pages").intValue() > 0);
        }
    }
}
