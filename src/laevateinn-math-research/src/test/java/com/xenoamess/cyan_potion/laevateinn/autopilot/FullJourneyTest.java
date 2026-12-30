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
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprintTest;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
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
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ManuscriptJourneyTest.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Steps 0–7 on one local paper with synthetic search results, model replies and cited material. */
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
    private boolean repairErrors;
    private ProofRound proofRound;
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id;
    private final Set<UUID> proofRequests = new HashSet<>();
    private final Opinions opinions = new Opinions();
    private NativeRounds nativeRounds;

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
    static Article counting() {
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

    /** Keep every research request on the original channel. Only the public PDF transport is offline. */
    static final class OfflineSources implements ResearchPilot.Channel {
        private final ResearchPilot.Channel channel;
        private int downloads;

        OfflineSources(ResearchPilot.Channel channel) { this.channel = channel; }

        @Override public boolean valid() { return channel.valid(); }
        @Override public boolean workspaces() { return channel.workspaces(); }
        @Override public boolean carryRegisteredSources() { return channel.carryRegisteredSources(); }
        @Override public void close() { channel.close(); }
        @Override public boolean allowsOpeningSummary(String summary) { return channel.allowsOpeningSummary(summary); }
        @Override public String previousAttempts(int step) throws IOException { return channel.previousAttempts(step); }
        @Override public void remember(int step, UUID request, String revision, String text, String evidence)
                throws IOException {
            channel.remember(step, request, revision, text, evidence);
        }
        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                throws IOException, InterruptedException {
            return channel.send(request, message, search, independent, step);
        }
        @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                              boolean independent, int step) throws IOException, InterruptedException {
            return channel.sendObserved(request, message, search, independent, step);
        }
        @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search,
                                                            int step, String revision, boolean proofFiles)
                throws IOException, InterruptedException {
            return channel.coordinate(request, message, search, step, revision, proofFiles);
        }
        @Override public ResearchPilot.Response reviewObserved(UUID request, Message message, int step,
                                                               ReviewMaterials review)
                throws IOException, InterruptedException {
            return channel.reviewObserved(request, message, step, review);
        }
        @Override public ResearchPilot.Response blindReferences(UUID request, Message message, String revision)
                throws IOException, InterruptedException {
            return channel.blindReferences(request, message, revision);
        }
        @Override public ResearchPilot.Response coordinateReview(UUID request, Message message, boolean search,
                                                                 int step, String revision, ReviewMaterials review)
                throws IOException, InterruptedException {
            return channel.coordinateReview(request, message, search, step, revision, review);
        }

        @Override public Optional<ResearchPilot.Preprints> preprints() {
            return Optional.of((origin, active) -> {
                assertTrue(active.getAsBoolean());
                assertEquals(AuditJourneyTest.PREPRINT, origin);
                assertEquals(1, ++downloads);
                var pdf = PublicPreprintTest.stamped("2401.12345v2", "Trees\nEvery tree is connected.");
                return Optional.of(PublicPreprint.verify(origin, pdf));
            });
        }

        void verify() { assertEquals(1, downloads); }
    }

    private final class ThroughProof implements ResearchPilot.Channel {
        private final ManuscriptJourneyTest.Script author = new ManuscriptJourneyTest.Script(book, id, home, article);
        private final AuditJourneyTest.Script audit = new AuditJourneyTest.Script(book, id, 2, home, profile, repairErrors);

        @Override public boolean valid() { return author.valid(); }
        @Override public void close() { author.close(); audit.close(); }

        @Override public void remember(int step, UUID request, String current, String text, String evidence)
                throws IOException {
            if (repairErrors) StageHistory.append(profile, id, step, "synthetic", "offline",
                    request.toString(), current, text, evidence);
        }

        @Override public String previousAttempts(int step) throws IOException {
            return repairErrors ? StageHistory.read(profile, id, step, "synthetic", "offline") : "";
        }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                throws IOException {
            if (independent && !search) opinions.observe(step, request, message);
            if (step < 4) return author.send(request, message, search, independent, step);
            if (step > 4) return audit.send(request, message, search, independent, step);
            assertEquals(4, step);
            assertFalse(search);
            if (nativeProof) return proofRound.send(request, message, independent, direct, repairErrors);
            assertFalse(independent);
            assertTrue(proofRequests.add(request));
            var run = book.run(id).orElseThrow();
            assertEquals(Status.PENDING, run.status());
            assertEquals(proofRequests.size(), run.pending().number());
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

    /**
     * Supply a synthetic local PDF for the saved second edition before the first review.
     * This fixture does not exercise acquiring the cited original.
     */
    static Consumer<ResearchPilot.Progress> citationFixture(Notebook book, Path home, Path profile) {
        var registered = new AtomicBoolean();
        return progress -> {
            if (progress.step() == 5 && registered.compareAndSet(false, true))
                assertDoesNotThrow(() -> AuditJourneyTest.registerSource(book, progress.id(), 2, home, profile));
        };
    }

    /** One coordinator submission and a distinct, read-only opinion on the very same attempt. */
    static final class ProofRound {
        private final Notebook book;
        private final String id;
        private final Path home;
        private final Path profile;
        private final String theorem;
        private final List<String> targets;
        private final ProofSources files;
        private ResearchRun.Attempt failed;
        private UUID failedRequest;
        private boolean failedInWorkspace;
        private String failedReply;
        private ResearchRun.Attempt attempt;
        private UUID coordinator;
        private String reply;
        private ClaimDesk.Review automatic;
        private String form;

        ProofRound(Notebook book, String id, Path home, Path profile, String theorem, List<String> targets,
                   ProofSources files) {
            this.book = book;
            this.id = id;
            this.home = home;
            this.profile = profile;
            this.theorem = theorem;
            this.targets = targets;
            this.files = files;
        }

        String send(UUID request, Message message, boolean independent, boolean workspace, boolean failFirst)
                throws IOException {
            var run = book.run(id).orElseThrow();
            assertEquals(4, run.step());
            assertEquals(Status.PENDING, run.status());
            assertEquals(failed == null ? 0 : 1, run.used(), run.gaps()::toString);
            assertEquals(failed == null ? 1 : 2, run.pending().number());
            assertEquals(Stage.revisionOf(book, id), run.pending().revision());
            assertTrue(ClaimDesk.reviewed(book, id, 2, profile).isEmpty());
            if (!independent) {
                assertNull(coordinator, "Unexpected second proof submission");
                assertTrue(message.input().contains(theorem));
                if (failed != null) {
                    assertNotEquals(failedRequest, request);
                    assertEquals(failed.revision(), run.pending().revision());
                    assertTrue(message.input().contains(failedReply));
                    if (failedInWorkspace) {
                        assertTrue(message.instructions().contains("已恢复上轮未核定草稿"));
                        assertTrue(message.input().contains("Solution.lean 隔离试编 exit=1"));
                        assertTrue(message.input().contains("lean/Solution.lean") && message.input().contains("rfl"));
                    } else {
                        assertTrue(message.input().contains("本机 Lean 核验未完成（solution）"));
                    }
                }
                if (failed == null || failedInWorkspace) {
                    assertTrue(ClaimDesk.automatic(book, id, 2, profile).isEmpty());
                    assertTrue(book.store().readEvidence(id, "lean/Challenge.lean").isEmpty());
                    assertTrue(book.store().readEvidence(id, "lean/Solution.lean").isEmpty());
                } else {
                    assertTrue(ClaimDesk.automatic(book, id, 2, profile).isPresent());
                    assertArrayEquals(files.solution().replace("rw [Nat.add_mul, Nat.one_mul]", "rfl").getBytes(UTF_8),
                            book.store().readEvidence(id, "lean/Solution.lean").orElseThrow());
                }
                reply = declarations(book.draft(id, 2).orElseThrow().body().lines().toList(), theorem, targets, workspace);
                if (failFirst && failed == null) {
                    // The two sides are propositionally equal but are not definitionally equal for variable m.
                    var invalid = JSON.readTree(reply);
                    if (workspace) assertFalse(invalid.required("data").has("declarations"));
                    else ((ObjectNode) invalid.at("/data/declarations/0")).put("proof", "rfl");
                    failedInWorkspace = workspace;
                    failed = run.pending();
                    failedRequest = request;
                    failedReply = invalid.toString();
                    return failedReply;
                }
                attempt = run.pending();
                coordinator = request;
                return reply;
            }
            assertEquals(attempt, run.pending());
            assertNotEquals(coordinator, request);
            assertNotEquals(failedRequest, request);
            automatic = ClaimDesk.automatic(book, id, 2, profile).orElseThrow();
            assertTrue(automatic.approvalSha256().matches("auto:[0-9a-f]{64}"));
            assertEquals(targets, automatic.rows().stream().map(ClaimDesk.Row::target).toList());
            assertEquals(ProofStageInventory.hash(files.challenge().getBytes(UTF_8)), automatic.challengeSha256());
            verifyFiles(book);
            form = ClaimDesk.template(book, id, 2, home, profile);
            assertTrue(targets.stream().allMatch(form::contains));
            assertFalse(form.contains("全文核定=是"));
            return proofVerdict(message, automatic, reply, files);
        }

        private void verifyFiles(Notebook notebook) throws IOException {
            assertArrayEquals(files.challenge().getBytes(UTF_8),
                    notebook.store().readEvidence(id, "lean/Challenge.lean").orElseThrow());
            assertArrayEquals(files.solution().getBytes(UTF_8),
                    notebook.store().readEvidence(id, "lean/Solution.lean").orElseThrow());
        }

        void verifyReopened(Stage.Context c, boolean expectIsolated) throws IOException {
            assertTrue(c.run().history().stream().allMatch(e ->
                    e.action() == Action.DISPATCH || e.action() == Action.RETRY || e.action() == Action.PASS));
            var events = c.run().history().stream().filter(e -> e.step() == 4).toList();
            assertEquals(failed == null ? List.of(Action.DISPATCH, Action.PASS)
                            : List.of(Action.DISPATCH, Action.RETRY, Action.DISPATCH, Action.PASS),
                    events.stream().map(ResearchRun.Event::action).toList());
            if (failed != null) {
                var rejected = events.get(1);
                assertEquals(failed, rejected.attempt());
                assertEquals(c.revision(), rejected.report().revision());
                if (failedInWorkspace) {
                    assertTrue(rejected.report().localGaps().stream().anyMatch(g -> g.contains("解答未通过隔离试编")));
                    assertTrue(rejected.report().receipts().isEmpty());
                } else {
                    assertTrue(rejected.report().localGaps().stream().anyMatch(g -> g.contains("（solution）")));
                    assertTrue(rejected.report().localGaps().stream().anyMatch(g -> g.contains("最后一条退出码 1。")));
                    assertEquals(List.of(Check.INVENTORY), rejected.report().receipts().stream()
                            .map(StepReport.Receipt::check).toList());
                }
            }
            assertEquals(attempt, events.getLast().attempt());
            assertEquals(c.revision(), attempt.revision());
            assertEquals(c.revision(), events.getLast().report().revision());
            var reopened = c.notebook();
            verifyFiles(reopened);
            assertEquals(automatic, ClaimDesk.automatic(reopened, id, 2, profile).orElseThrow());
            assertThrows(IOException.class, () -> ClaimDesk.template(reopened, id, 2, home, profile));
            assertThrows(IOException.class, () -> ClaimDesk.propose(reopened, id, 2, profile, automatic.rows()));
            assertThrows(IOException.class, () -> ClaimDesk.save(reopened, id, 2, home, profile, form));
            assertTrue(ClaimDesk.reviewed(reopened, id, 2, profile).isEmpty());
            assertEquals(automatic, ClaimDesk.automatic(reopened, id, 2, profile).orElseThrow());
            assertTrue(ProofStage.current(c), "上架后同版证明回执仍须可核对");
            var receipt = events.getLast().report().receipts().stream()
                    .filter(r -> r.check() == Check.LOCAL_PROOFS).findFirst().orElseThrow();
            assertTrue(receipt.location().matches("sha256:[0-9a-f]{64}"));
            String path = "research/proofs/" + receipt.location().substring("sha256:".length()) + ".json";
            byte[] archive = reopened.store().readEvidence(id, path).orElseThrow();
            assertEquals("sha256:" + ProofStageInventory.hash(archive), receipt.location());
            var replay = JSON.readValue(archive, Formalization.Replay.class);
            assertEquals(c.revision(), replay.revision());
            assertEquals(receipt.source(), replay.session());
            assertEquals(Set.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR), replay.runs().stream()
                    .map(Formalization.Run::tool).collect(Collectors.toSet()));
            for (var run : replay.runs()) {
                assertTrue(run.local() && run.cleanBuild());
                assertEquals(expectIsolated, run.isolated());
                assertEquals(0, run.exitCode());
                assertEquals(targets, run.targets().stream().map(Formalization.Target::target).toList());
            }
        }
    }

    private static String proofVerdict(Message message, ClaimDesk.Review review, String reply, ProofSources files)
            throws IOException {
        assertEquals("独立复核本机形式化证据。只依据提供的材料按约定返回结果。", message.instructions());
        String prompt = message.input();
        var data = JSON.readTree(prompt.substring(prompt.lastIndexOf('\n') + 1));
        String context = data.path("context").asText();
        for (var row : review.rows()) assertTrue(context.contains(row.statement()));
        assertTrue(context.contains(files.challenge()));
        assertTrue(context.contains(files.solution()));
        assertEquals(reply, data.path("originalReply").textValue());
        var execution = JSON.readTree(data.path("execution").textValue());
        assertEquals("native", execution.path("mode").textValue());
        assertEquals(review.rows().stream().map(ClaimDesk.Row::target).toList(),
                execution.path("claims").valueStream().map(row -> row.path("target").textValue()).toList());
        var runs = execution.path("runs");
        assertEquals(2, runs.size());
        assertEquals(Set.of("LEAN", "COMPARATOR"), runs.valueStream()
                .map(run -> run.path("tool").textValue()).collect(Collectors.toSet()));
        for (var run : runs) {
            assertEquals(0, run.path("exitCode").asInt(-1));
            assertFalse(run.path("timedOut").asBoolean(true));
            var targets = run.has("targets") ? run.get("targets") : execution.at(run.required("targetsRef").textValue());
            var output = run.has("output") ? run.get("output") : execution.at(run.required("outputRef").textValue());
            assertEquals(2, targets.size());
            assertFalse(output.asText().isBlank());
        }
        return ProofVerdictTest.pass(prompt);
    }

    private static String proofReply(ObjectNode data) {
        var reply = JSON.createObjectNode().put("status", "COMPLETE")
                .put("summary", PROOF_SUMMARY).put("quote", PROOF_QUOTE);
        reply.putArray("gaps");
        assertEquals(2, data.path("claims").size());
        reply.set("data", data);
        return reply.toString();
    }

    static String countingProof(String body) {
        return declarations(body.lines().toList(), TOTAL, List.of(GENERAL, ZERO), false);
    }

    private static String declarations(List<String> lines, String total, List<String> targets, boolean workspace) {
        var data = JSON.createObjectNode();
        var claims = data.putArray("claims");
        for (String target : targets) {
            String theorem = target.equals(targets.getFirst()) ? "Theorem 1. " + total : "Theorem 2. " + AuditJourneyTest.ZERO;
            int line = lines.indexOf(theorem);
            assertTrue(line >= 0 && lines.get(line + 2).startsWith("Proof."));
            claims.addObject().put("line", line + 1).put("statement", theorem).put("target", target)
                    .put("premises", "无").put("evidenceLine", line + 3);
        }
        if (workspace) return proofReply(data); // The actual Lean files arrive through workspace tools.
        var proofs = data.putArray("declarations");
        proofs.addObject().put("target", GENERAL).put("statement", "(m : Nat) : m + m = (1 + 1) * m")
                .put("proof", "rw [Nat.add_mul, Nat.one_mul]");
        proofs.addObject().put("target", ZERO).put("statement", ": (0 : Nat) + 0 = 0 ∧ (1 + 1) * (0 : Nat) = 0")
                .put("proof", "constructor\nrfl\nrfl");
        return proofReply(data);
    }

    private static boolean windowsLean4371() {
        return java.io.File.separatorChar == '\\'
                && "4.37.1".equals(System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
    }

    static boolean isolatedWorkspace(boolean workspace) {
        return workspace && windowsLean4371();
    }

    // A Windows source replay provisions separate AppContainers. Repair also repeats the
    // proof submission and the citation audit, for 19 simulated turns instead of 15.
    private static int waitSeconds(boolean workspace, boolean repair) {
        if (isolatedWorkspace(workspace)) return repair ? 1200 : 900;
        // The Windows native repair also repeats both checks, without the workspace setup cost.
        return repair && (workspace || windowsLean4371()) ? 420 : 240;
    }

    static void workspaceJourney(boolean repair, Executable journey) {
        // Allow for the draw, teardown and verification of the reopened shelf outside the pilot.
        int seconds = isolatedWorkspace(true) ? waitSeconds(true, repair) + 120 : 660;
        assertTimeoutPreemptively(Duration.ofSeconds(seconds), journey);
    }

    static ResearchRun awaitJourney(CompletionStage<ResearchRun> pending, Notebook book, String id,
                                     boolean workspace, boolean repair) throws InterruptedException, ExecutionException {
        int seconds = waitSeconds(workspace, repair);
        try {
            return pending.toCompletableFuture().get(seconds, TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            String checkpoint;
            try {
                checkpoint = book.run(id).map(run -> "step=" + run.step() + " group=" + run.group()
                        + " used=" + run.used() + " status=" + run.status()).orElse("no saved run");
            } catch (IOException | RuntimeException unavailable) {
                checkpoint = "saved run unreadable";
            }
            throw new AssertionError("Research pilot timed out after " + seconds + "s (repair=" + repair
                    + "), last checkpoint: " + checkpoint, timeout);
        }
    }

    private record Round(int step, int group, int attempt) {}

    // drawAndStart already checks step 0. A single native delegation must advance through
    // exactly these rounds, including both reviews and any planned proof or citation repairs.
    private static final class NativeRounds {
        private final List<Round> expected = new ArrayList<>();
        private final LinkedBlockingQueue<Optional<Round>> changes = new LinkedBlockingQueue<>();
        private volatile Round current;

        NativeRounds(boolean repair) {
            var attempts = List.of(1, 1, 2, repair ? 2 : 1, 2, repair ? 4 : 2, 1);
            for (int step = 1; step <= attempts.size(); step++) {
                for (int number = 1; number <= attempts.get(step - 1); number++) {
                    expected.add(new Round(step, 1, number));
                }
            }
        }

        void accept(ResearchPilot.Progress event) {
            var next = new Round(event.step(), event.group(), event.attempt());
            if (next.equals(current)) return;
            current = next;
            changes.add(Optional.of(next));
        }

        ResearchRun await(CompletionStage<ResearchRun> pending) throws InterruptedException, ExecutionException {
            var completed = pending.toCompletableFuture();
            completed.whenComplete((result, failure) -> changes.add(Optional.empty()));
            int index = 0;
            while (true) {
                // Tool activity and repeated status messages never renew this deadline.
                var change = changes.poll(2, TimeUnit.MINUTES);
                assertNotNull(change, () -> "Native journey stalled at " + current);
                if (change.isEmpty()) {
                    var done = completed.get();
                    assertEquals(expected.size(), index, done.gaps()::toString);
                    assertEquals(expected, done.history().stream().filter(e -> e.action() == Action.DISPATCH)
                            .map(e -> new Round(e.step(), e.group(), e.attempt().number())).toList());
                    return done;
                }
                assertTrue(index < expected.size(), () -> "Unexpected extra round " + change.get());
                assertEquals(expected.get(index++), change.get());
            }
        }
    }

    private ResearchRun send(ResearchPilot pilot, ResearchPilot.Channel channel) throws Exception {
        var ready = book.run(id).orElseThrow();
        assertEquals(Status.READY, ready.status());
        var pending = pilot.start(ready, 35, Stage.revisionOf(book, id), channel);
        var settled = nativeRounds == null ? awaitJourney(pending, book, id, direct, repairErrors)
                : nativeRounds.await(pending);
        assertFalse(pilot.busy());
        assertFalse(channel.valid());
        assertEquals(settled, book.run(id).orElseThrow());
        return settled;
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
        assertTrue(ClaimDesk.automatic(book, id, 2, profile).isEmpty());
        assertEquals(Notebook.Kind.NOTES, book.kind(id));
        assertThrows(IllegalStateException.class, () -> pilot.change(id, ResearchRun::skip));
        assertEquals(result, book.run(id).orElseThrow());
        var skipped = book.saveRun(id, LegacySkip.skip(result));
        assertEquals(5, skipped.step());
        assertEquals(Set.of(4), skipped.skipped());
    }

    @Test @Timeout(480)
    void fromTopicToReopenedSecondEditionWithALegacyUnverifiedProofSkip() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires local MiKTeX or TeX Live");
        journey(paths(), "stable", 10);
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    @Timeout(value = 15, unit = TimeUnit.MINUTES)
    void fromSingleDrawThroughNativeProofToReopenedShelfWithoutSkippingAnyStage() throws Exception {
        nativeJourney();
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    @Timeout(value = 15, unit = TimeUnit.MINUTES)
    void singleAuthorizationRepairsNativeProofAndUnsupportedBlindQuoteThroughReopenedShelf() throws Exception {
        repairErrors = true;
        nativeJourney();
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void directResponsesFromSingleDrawThroughWorkspaceAndAutomaticProofToReopenedShelf() {
        direct = true;
        workspaceJourney(repairErrors, this::nativeJourney);
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    @EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
    @EnabledIfSystemProperty(named = "laevateinn.test.leanWorkspace", matches = "true")
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void directResponsesRepairsWorkspaceProofAndUnsupportedBlindQuoteThroughReopenedShelf() {
        direct = true;
        repairErrors = true;
        workspaceJourney(repairErrors, this::nativeJourney);
    }

    private void nativeJourney() throws Exception {
        assertTrue(TexCompiler.available(), "Requires local MiKTeX or TeX Live");
        Path tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        assertTrue(tools.isAbsolute() && Files.isDirectory(tools.resolve("bin")));
        String previous = System.setProperty(NATIVE_ROOT, tools.toString());
        try {
            nativeProof = true;
            var plan = counting();
            if (repairErrors) {
                // Use the automatic source lookup for the revised bibliography, with an offline transport.
                plan.optimization().put("body", plan.revised().replace(AuditJourneyTest.ORIGIN, AuditJourneyTest.PREPRINT));
            }
            journey(plan, System.getProperty("laevateinn.test.nativeVersion", "4.37.1"), 1);
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
        }
    }

    private Card drawAndStart(Article plan, String version, int count, int limit) throws Exception {
        article = plan;
        AuditJourneyTest.copyRules(home, 0);
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        Preference.LEAN.save(profile, version);
        if (limit != ResearchRun.UNLIMITED) {
            ProfileFiles.write(profile, "studio", "schedule.txt",
                    ("并行论文=不限\n每步轮次=" + limit + "\n").getBytes(UTF_8));
        }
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
        assertEquals(ResearchRun.start(id, 1, limit), book.run(id).orElseThrow());
        assertTrue(ProofEnvironment.load(profile).isEmpty());
        return card;
    }

    @Test @Timeout(480)
    void reopeningTheDrawnCardOfflineResumesTheSamePaperBeforeAnyCompilation() throws Exception {
        var card = drawAndStart(paths(), "stable", 10, ResearchRun.UNLIMITED);
        try (var room = new ResearchSession(home, profile, false)) {
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("press", JSON.createObjectNode().put("id", "deck_row_0"));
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
        assertEquals(ResearchRun.start(id, 1), book.run(id).orElseThrow());
    }

    private void journey(Article plan, String version, int count) throws Exception {
        int limit = nativeProof ? ResearchRun.UNLIMITED : 10;
        var card = drawAndStart(plan, version, count, limit);
        String revised = article.revised();
        var stages = Map.<Integer, Stage>of(1, new OpeningStage(), 2, new JournalStage(), 3, new OptimizeStage(),
                4, new ProofStage(), 5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        ResearchRun finished;
        Consumer<ResearchPilot.Progress> progress = repairErrors ? ignored -> {} : citationFixture(book, home, profile);
        if (nativeProof && !direct) {
            nativeRounds = new NativeRounds(repairErrors);
            progress = progress.andThen(nativeRounds::accept);
        }
        try (var responses = direct ? new ResponsesJourney(home, profile, id, AuditJourneyTest.ORIGIN, FILES,
                     repairErrors ? AuditJourneyTest.PREPRINT : null) : null;
             var pilot = new ResearchPilot(book, home, profile, 1, stages, progress)) {
            if (nativeProof) proofRound = new ProofRound(book, id, home, profile, TOTAL, List.of(GENERAL, ZERO), FILES);
            var script = new ThroughProof();
            var channel = direct ? responses.channel(script) : script;
            var offline = repairErrors ? new OfflineSources(channel) : null;
            var result = send(pilot, offline == null ? channel : offline);
            if (direct) responses.verifyTurns();
            assertEquals(List.of(1, 2, 3, 3), script.author.steps);
            assertEquals(revised, book.draft(id, 2).orElseThrow().body());
            assertEquals(limit, result.limit());
            if (nativeProof) {
                finished = result;
            } else {
                assertTrue(opinions.seen.isEmpty());
                assertEquals(4, result.step(), result.gaps()::toString);
                restoreLegacyProofSkip(pilot, result);
                script = new ThroughProof();
                finished = send(pilot, script);
            }
            assertEquals(Status.SHELVED, finished.status(), () -> finished.step() + " " + finished.gaps());
            opinions.verify(finished, script.audit);
            if (offline != null) offline.verify();
            script.audit.verifyCalls();
        }
        assertEquals(repairErrors ? 13 : nativeProof ? 10 : 19, finished.total());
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
        if (repairErrors) verifyRepairedAudit(context);
        assertTrue(ReviewStage.current(context));
        ReferenceStage.verifyPublication(reopened, id, passed.stream().filter(e -> e.step() == 6).findFirst().orElseThrow());
        assertTrue(LessonsStage.matchesAudit(context));
        var career = new Career(profile).refresh(reopened);
        assertTrue(career.unreadable().isEmpty());
        assertEquals(1, career.completed());
        assertEquals(1.0, career.affection());
        assertEquals(nativeProof ? 0 : 1, career.skipped());
        assertEquals(nativeProof ? Set.of(id) : Set.of(), career.localProofs());
        var earned = EnumSet.of(Achievement.FIRST_DRAW, Achievement.FIRST_PROJECT, Achievement.FIRST_DRAFT,
                Achievement.OPENING, Achievement.JOURNAL_PLAN, Achievement.REVISION, Achievement.PEER_REVIEW,
                Achievement.CITATIONS, Achievement.LESSON, Achievement.FIRST_PAPER);
        if (nativeProof) {
            earned.add(Achievement.LOCAL_PROOFS);
            earned.add(Achievement.NO_SKIPS);
        }
        assertEquals(earned, career.achievements());
        assertEquals(career, new Career(profile).refresh(reopened));
        if (nativeProof) proofRound.verifyReopened(context, isolatedWorkspace(direct));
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
            var reader = room.state();
            assertEquals("READER", reader.path("screen").textValue());
            assertEquals("COMPLETED", reader.path("kind").textValue());
            assertEquals(2, reader.path("edition").intValue());
            assertTrue(reader.path("pages").intValue() > 0);
            assertEquals(1, reader.path("page").intValue());
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", "reader_close")).path("ok").asBoolean());
            var state = room.state();
            assertEquals("DESK", state.path("screen").textValue());
            assertEquals("COMPLETED", state.path("kind").textValue());
            assertEquals(2, state.path("edition").intValue());
            assertTrue(state.path("pages").intValue() > 0);
        }
    }

    static void verifyRepairedAudit(Stage.Context c) throws IOException {
        String id = c.id();
        var events = c.run().history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(List.of(Action.RETRY, Action.RETRY, Action.RETRY, Action.PASS),
                events.stream().map(ResearchRun.Event::action).toList());
        assertTrue(events.stream().allMatch(e -> c.revision().equals(e.report().revision())));
        var rejected = events.get(1);
        assertEquals(List.of("C1 摘录未能唯一定位"), rejected.report().localGaps());
        assertEquals(List.of(Check.COMMIT), rejected.report().receipts().stream().map(StepReport.Receipt::check).toList());
        var bad = ReferenceStageArchive.committed(c.notebook(), id, rejected);
        assertEquals("QUOTE", bad.at("/sourceRepair/kind").textValue());
        assertEquals(AuditJourneyTest.UNSUPPORTED, bad.at("/blind/data/rows/1/quote").textValue());
        var repeated = events.get(2);
        var fresh = ReferenceStageArchive.committed(c.notebook(), id, repeated);
        assertTrue(fresh.required("sealed").asBoolean());
        var passed = ReferenceStageArchive.committed(c.notebook(), id, events.getLast());
        assertEquals(repeated.attempt().id(), passed.required("initialAttempt").asText());
        assertNotEquals(events.getFirst().attempt().id(), passed.required("initialAttempt").asText());
        assertNotEquals(bad.at("/blind/session").asText(), passed.at("/blind/session").asText());
        assertEquals("Every tree is connected", passed.at("/blind/data/rows/1/quote").textValue());
        assertEquals(SourceDesk.Availability.READY, SourceDesk.probe(c.notebook(), id, c.edition(), c.profile(),
                AuditJourneyTest.PREPRINT));
    }
}
