package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.FIRST;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.ZERO;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
@EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@Timeout(480)
final class ReviewEvidenceJourneyTest {
    private static final String NATIVE_ROOT = "laevateinn.proof.nativeRoot";
    private static final String PAGE = "https://publisher.test/trees/definition";
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path home;

    @Test void unchangedExcerptsCanBeVerifiedAfterAnAbstractRevisionAndFreshProof() throws Exception {
        String previous = System.setProperty(NATIVE_ROOT, System.getProperty("laevateinn.test.nativeLean"));
        try {
            AuditJourneyTest.copyRules(home, 4);
            Path profile = home.resolve("profile");
            var book = new Notebook(home, profile);
            var article = FullJourneyTest.counting();
            var version = LeanToolchains.choose(System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
            String lock = LeanToolchains.resolve(version, LeanToolchains.offline()).orElseThrow();
            String id = book.start(book.topics().add(article.title(), article.question()).id(), lock, 2).id();
            String original = article.revised().replace(AuditJourneyTest.ORIGIN, PAGE);
            String revised = original.replace("We compare two ways to write twice a natural number.",
                    "We compare a repeated sum with multiplication, including the zero boundary case.");
            assertNotEquals(original, revised);
            book.saveArticle(id, 0, article.title(), original);
            var ready = book.saveRun(id, ResearchRun.start(id, 4, 2).instruct("start", "核对双计数及边界。"));
            var channel = new ResearchPilot.Channel() {
                private int stage, repairs;
                private String corrected;

            private int reviewRound() throws IOException {
                var run = book.run(id).orElseThrow();
                return (run.group() - 1) * 2 + run.pending().number();
            }

                @Override public boolean valid() { return true; }
                @Override public boolean continueVerification() { return true; }
                // Step four uses the counting fixture's declaration format. Step five reads frozen proof files.
                @Override public boolean workspaces() { return stage == 5; }

                @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                        throws IOException {
                    if (step == 5) {
                        assertFalse(independent || search);
                        assertEquals(1, ++repairs);
                        assertTrue(message.instructions().contains("data.resolutions 第 2 项"));
                        assertTrue(message.input().contains("本轮主笔检索地址"));
                        assertTrue(message.input().endsWith(PAGE));
                        assertNotNull(corrected);
                        return corrected;
                    }
                    assertEquals(4, step);
                    if (independent) return ProofVerdictTest.pass(message.input());
                    var run = book.run(id).orElseThrow();
                    int edition = run.pending().number();
                    String body = book.draft(id, edition).orElseThrow().body();
                    if (edition == 2) {
                        assertEquals(5, run.proofRevisionStep());
                        assertEquals(revised, body);
                    }
                    return FullJourneyTest.countingProof(body);
                }

                @Override public ResearchPilot.Response reviewObserved(UUID request, Message message, int step,
                                                                        ReviewMaterials materials) throws IOException {
                    assertEquals(5, step);
                    assertTrue(materials.hasProof());
                    int round = reviewRound();
                    var data = AuditJourneyTest.review(book, id, round == 1 ? 1 : 2, home, profile,
                            round == 3 ? ZERO : FIRST, true);
                    var code = Pattern.compile("(?m)^本版核对码 (RV1-[a-f0-9]{64})$").matcher(message.input());
                    assertTrue(code.find());
                    data.put("basis", code.group(1));
                    if (round == 1) {
                        data.put("noAdvice", false).put("exhausted", false);
                        data.withArray("issues").add("定理一的等式可能只证明了特例，请逐行核对证明表，必要时收窄摘要。")
                                .add("引言可能误引树的定义，请查阅文献 R1 核实连通性并纠正不符之处。");
                    }
                    return new ResearchPilot.Response(reply(true, "本轮独立审稿已完成。", data), List.of());
                }

                @Override public ResearchPilot.Response coordinateReview(UUID request, Message message, boolean search,
                                                                          int step, String revision,
                                                                          ReviewMaterials materials) throws IOException {
                    assertEquals(5, step);
                    assertEquals(revision, materials.revision());
                    int round = reviewRound();
                    var data = AuditJourneyTest.respond(round == 3 ? FIRST : ZERO, true);
                    if (round == 1) {
                        data.put("clear", false).put("impact", "摘要明确覆盖零值边界，待新稿补验证明并核实引言出处。");
                        data.putObject("replacement").put("title", article.title()).put("body", revised);
                        return new ResearchPilot.Response(reply(false, "已修订摘要，待补验。", data), List.of());
                    }
                    var pending = ReviewStageArchive.outstanding(book, id, profile);
                    if (round == 2) {
                        assertEquals(Set.of("1.1", "1.2"), pending.keySet());
                        var files = materials.documents();
                        var claim = JSON.readTree(files.get("claims.json")).required(0);
                        String target = claim.required("target").textValue();
                        assertEquals("Counts.total", target);
                        String excerpt = revised.lines().toList().get(claim.at("/lines/0").intValue() - 1);
                        for (var quote : List.of(excerpt, FIRST)) {
                            assertTrue(original.lines().anyMatch(quote::equals));
                            assertTrue(revised.lines().anyMatch(quote::equals));
                        }
                        var resolutions = data.withArray("resolutions");
                        resolutions.addObject().put("id", "1.1").put("excerpt", excerpt)
                                .put("change", "题面、解答和重放记录均覆盖定理一的任意自然数计数，原式成立。")
                                .putArray("proofTargets").add(target);
                        resolutions.addObject().put("id", "1.2").put("excerpt", FIRST)
                                .put("change", "对读 R1 原文，树的定义支持连通性，仅用作背景，不支撑算术结论。")
                                .putArray("sourceUrls").add(PAGE);
                        corrected = reply(true, "已核对证明及引言出处。", data);
                        // An unchanged quotation mistakenly submitted as new text must stay in this round.
                        ((ObjectNode) resolutions.get(1)).remove("sourceUrls");
                        return new ResearchPilot.Response(reply(true, "已核对证明及引言出处。", data), List.of(PAGE));
                    }
                    assertTrue(pending.isEmpty());
                    return new ResearchPilot.Response(reply(true, "本轮复核完成。", data), List.of());
                }
            };
            var boundary = new Stage() {
                private ResearchPilot pilot;
                @Override public String format(boolean independent) { return ""; }
                @Override public String context(Context context) throws IOException {
                    pilot.change(id, ResearchRun::pause);
                    return "";
                }
                @Override public Evidence apply(Context context, Answer main, Answer independent) {
                    throw new AssertionError("Unexpected citation audit");
                }
            };
            ResearchRun done;
            var stages = Map.<Integer, Stage>of(4, new ProofStage(), 5, new ReviewStage(), 6, boundary);
            try (var pilot = new ResearchPilot(book, home, profile, 1, stages, p -> channel.stage = p.step())) {
                boundary.pilot = pilot;
                done = pilot.start(ready, 70, Stage.revisionOf(book, id), channel)
                        .toCompletableFuture().get(360, TimeUnit.SECONDS);
            }
            assertEquals(1, channel.repairs);
            assertEquals(6, done.step(), done.gaps()::toString);
            assertEquals(ResearchRun.Status.PAUSED, done.status(), done.gaps()::toString);
            verifyReopened(new Notebook(home, profile), profile, done);
        } finally {
            if (previous == null) System.clearProperty(NATIVE_ROOT);
            else System.setProperty(NATIVE_ROOT, previous);
        }
    }

    private void verifyReopened(Notebook book, Path profile, ResearchRun done) throws IOException {
        String id = done.id();
        assertEquals(done, book.run(id).orElseThrow());
        assertTrue(done.skipped().isEmpty());
        var rounds = done.history().stream().filter(e -> e.report() != null).toList();
        assertEquals(List.of(4, 5, 4, 5, 5), rounds.stream().map(ResearchRun.Event::step).toList());
        assertEquals(List.of(Action.PASS, Action.RETRY, Action.PASS, Action.RETRY, Action.PASS),
                rounds.stream().map(ResearchRun.Event::action).toList());
        assertTrue(ResearchRun.requiresRevisionProof(rounds.get(1)));
        // The second review spent the last slot, with a valid sheet but no same-version pair.
        assertEquals(1, rounds.get(3).group());
        assertEquals(2, rounds.get(4).group());
        assertEquals(1, rounds.get(4).attempt().number());
        assertEquals(rounds.get(3).report().revision(), rounds.get(4).report().revision());
        var revision = Stage.revisionOf(book, id);
        var ctx = new Stage.Context(book, home, profile, done, 2, 70, revision);
        assertTrue(ProofStage.current(ctx));
        assertTrue(ReviewStage.current(ctx));
        assertTrue(ReviewStageArchive.outstanding(book, id, profile).isEmpty());
        assertTrue(rounds.getLast().report().receipts().stream().anyMatch(r -> r.check() == Check.EQUAL_REVIEWS));
        var first = rounds.get(3).report().receipts().stream().filter(r -> r.check() == Check.REVIEW)
                .findFirst().orElseThrow();
        assertEquals(revision, first.revision());
        var sheet = JSON.readTree(book.store().readCommittedEvidence(id, first.location(), 1 << 20).orElseThrow());
        assertEquals(2, sheet.required("edition").intValue());
        String issues = sheet.required("issues").textValue();
        assertTrue(issues.lines().anyMatch(s -> s.startsWith("处理.1.1=") && s.contains("Counts.total")
                && s.contains("execution.json SHA-256")));
        assertTrue(issues.lines().anyMatch(s -> s.startsWith("处理.1.2=") && s.contains(PAGE)));
    }

    private static String reply(boolean complete, String summary, ObjectNode data) {
        var answer = JSON.createObjectNode().put("status", complete ? "COMPLETE" : "INCOMPLETE")
                .put("summary", summary).put("quote", summary);
        answer.putArray("gaps");
        return answer.set("data", data).toString();
    }
}
