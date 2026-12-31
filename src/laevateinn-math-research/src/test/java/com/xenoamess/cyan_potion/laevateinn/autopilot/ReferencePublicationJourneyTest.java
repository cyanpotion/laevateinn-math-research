package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Real TeX, files, reservations and receipts. The channel supplies synthetic answers and observed pages. */
@EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
final class ReferencePublicationJourneyTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String DOI = "10.1234/trees";
    private static final String ARTICLE = "https://doi.org/" + DOI;
    private static final String RECORD = "https://api.crossref.org/works/" + DOI;
    private static final String PUBLISHER = "https://publisher.example.org/2025/trees";
    private static final String INITIAL = "初核私有的检索记录";
    private static final String GAP = "R1 尚缺出版登记依据。";
    private static final String RESOLVED = "已核对 R1 的出版登记及 DOI，均对应同一作品。";
    private static final String OBJECTION = "出版记录无法确认当前引用的版本。";
    private static final Map<String, String> BASIS = Map.of(
            "DOI", "出版商页面列出同一 DOI，标识与登记题名 Trees 相符。",
            "METADATA", "期刊卷期目录列出 A. Example、Trees 及出版年 2025。");
    private enum Case { RESOLVED, VETO, UNSOURCED, DUPLICATE, INCOMPLETE, UNSUPPORTED, MATH_FAIL, MISSING_CITATION }

    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id, revision;
    private UUID blind, decision, opinion;
    private ObjectNode submitted;
    private final Set<UUID> requests = new HashSet<>();

    @Test void sourcedDecisionsPreserveOriginalFindingsAndRequireAFreshFinalOpinion() throws Exception {
        var result = run(Case.RESOLVED);
        assertEquals(ResearchRun.Status.SHELVED, result.status(), result.gaps()::toString);
        var rounds = result.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(2, rounds.size());
        var passed = rounds.getLast();
        assertEquals(ResearchRun.Action.PASS, passed.action());
        assertEquals(List.of(opinion.toString()), passed.report().receipts().stream()
                .filter(r -> r.check() == Check.MODEL_OPINION).map(StepReport.Receipt::source).toList());
        assertEquals(List.of(blind.toString()), passed.report().receipts().stream()
                .filter(r -> r.check() == Check.BLIND).map(StepReport.Receipt::source).toList());
        assertEquals(passed.attempt().calls().independent(), blind);
        var archive = ReferenceStage.verifiedPublication(book, id, passed);
        assertEquals(rounds.getFirst().attempt().id(), archive.comparison().path("initialAttempt").textValue());
        assertFalse(archive.seal().at("/coordinator/data").has("publicationDecision"));
        var updated = archive.comparison().at("/blind/data");
        assertEquals(submitted.at("/rows/1"), updated.at("/rows/1"));
        assertTrue(updated.required("pending").isEmpty());
        var extra = updated.required("publicationDecision");
        assertEquals(decision.toString(), extra.required("requestId").textValue());
        assertEquals("INCOMPLETE", extra.required("originalStatus").textValue());
        assertEquals(GAP, extra.required("originalSummary").textValue());
        assertEquals(GAP, extra.required("originalQuote").textValue());
        assertEquals(JSON.valueToTree(List.of(GAP)), extra.required("originalGaps"));
        assertEquals(submitted.required("pending"), extra.required("originalPending"));
        assertEquals(RESOLVED, extra.required("summary").textValue());
        assertEquals(RESOLVED, extra.required("quote").textValue());
        assertEquals(2, extra.required("originals").size());
        assertEquals(2, extra.required("decisions").size());
        var seen = new HashSet<String>();
        for (var original : extra.path("originals")) {
            assertEquals("R1", original.path("id").textValue());
            String metric = original.path("metric").textValue();
            assertTrue(seen.add(metric));
            assertEquals(submitted.at("/rows/0/checks/" + metric), original.required("check"));
        }
        assertEquals(BASIS.keySet(), seen);
        for (var ruling : extra.path("decisions")) {
            String metric = ruling.path("metric").textValue();
            assertTrue(seen.remove(metric));
            assertEquals("R1", ruling.path("id").textValue());
            assertEquals(PUBLISHER, ruling.path("source").textValue());
            assertEquals(BASIS.get(metric), ruling.path("basis").textValue());
            var now = updated.at("/rows/0/checks/" + metric);
            assertEquals("PASS", now.path("result").textValue());
            assertTrue(now.path("basis").asText().contains(BASIS.get(metric)));
        }
    }

    @Test void anotherModelCanStillVetoTheFinalComparison() throws Exception {
        var rejected = rejected(Case.VETO);
        assertNotNull(opinion);
        assertTrue(rejected.gaps().stream().anyMatch(g -> g.contains(OBJECTION)));
        assertEquals(decision.toString(), ReferenceStageArchive.committed(book, id, rejected)
                .at("/blind/data/publicationDecision/requestId").textValue());
    }

    @Test void aSourceOnlyFoundByTheOtherReadersCannotBackTheDecision() throws Exception {
        unchanged(Case.UNSOURCED);
    }

    @Test void repeatingOneFieldCannotResolveAnother() throws Exception {
        unchanged(Case.DUPLICATE);
    }

    @Test void aPartialDecisionCannotReplaceEvenOneFinding() throws Exception {
        unchanged(Case.INCOMPLETE);
    }

    @Test void anUnsupportedChannelKeepsTheOriginalBlindReport() throws Exception {
        unchanged(Case.UNSUPPORTED);
    }

    @Test void aMathematicalFailureNeverTriggersAPublicationDecision() throws Exception {
        unchanged(Case.MATH_FAIL);
    }

    @Test void omittingACitationCannotTurnTheRemainingReportIntoAPublicationDispute() throws Exception {
        unchanged(Case.MISSING_CITATION);
    }

    private void unchanged(Case test) throws Exception {
        var rejected = rejected(test);
        if (test == Case.MATH_FAIL || test == Case.MISSING_CITATION) assertNull(decision);
        else assertNotNull(decision);
        assertNull(opinion);
        assertTrue(rejected.report().localGaps().contains(ReferenceStageArchive.BLIND_GAP));
        var packet = ReferenceStageArchive.committed(book, id, rejected);
        assertEquals("INCOMPLETE", packet.at("/blind/meaning").textValue());
        assertEquals(submitted, packet.at("/blind/data"));
    }

    private ResearchRun.Event rejected(Case test) throws Exception {
        var result = run(test);
        assertEquals(ResearchRun.Status.LIMIT, result.status(), result.gaps()::toString);
        var event = result.history().getLast();
        assertEquals(6, event.step());
        assertEquals(ResearchRun.Action.RETRY, event.action());
        assertEquals(List.of(Check.COMMIT), event.report().receipts().stream().map(StepReport.Receipt::check).toList());
        return event;
    }

    private ResearchRun run(Case test) throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 6);
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "Is a tree connected?").id(), "", 2).id();
        book.saveArticle(id, 0, "Trees", FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + ARTICLE);
        registerSource(book, id, 1, home, profile, ARTICLE);
        revision = Stage.revisionOf(book, id);
        var run = afterProofSkip(id, revision, 2);
        while (run.status() == ResearchRun.Status.READY) {
            run = run.dispatch(revision, "legacy");
            run = run.finish(run.pending().id(), StepReport.unverified(revision, "未审阅"));
        }
        var ready = book.saveRun(id, run.skip());
        try (var pilot = new ResearchPilot(book, home, profile, 1,
                Map.of(6, new ReferenceStage(), 7, new LessonsStage()), ignored -> {})) {
            run = pilot.start(ready, 70, revision, new Offline(test)).toCompletableFuture().get(180, TimeUnit.SECONDS);
        }
        book = new Notebook(home, profile);
        assertEquals(run, book.run(id).orElseThrow());
        return run;
    }

    private final class Offline implements ResearchPilot.Channel {
        private final Case test;
        private final List<String> fields;

        private Offline(Case test) {
            this.test = test;
            fields = test == Case.VETO ? List.of("DOI") : List.of("METADATA", "DOI");
        }

        @Override public boolean valid() { return true; }

        @Override public void remember(int step, UUID request, String version, String text, String evidence) {
            if (decision != null) assertFalse(evidence.contains(decision.toString()));
        }

        private void checkSupplement(String instructions, String input, boolean finalReview) throws IOException {
            assertFalse(input.contains(decision.toString()));
            assertFalse(instructions.contains(decision.toString()));
            assertTrue(instructions.contains("原盲核") && instructions.contains("合并表"));
            assertTrue(instructions.contains("originalGaps") && instructions.contains("originals"));
            var data = JSON.readTree(input.substring(input.lastIndexOf('\n') + 1));
            if (finalReview) {
                assertTrue(instructions.contains("补证不足以确认时填 UNKNOWN"));
                assertFalse(instructions.contains("blindReply 是独立盲核完整原答复"));
                var envelope = JSON.readTree(data.required("blindReply").textValue());
                assertEquals(RESOLVED, envelope.required("summary").textValue());
                data = envelope.required("data");
            }
            var supplement = data.required("publicationDecision");
            assertFalse(supplement.has("requestId"));
            assertEquals(GAP, supplement.required("originalSummary").textValue());
            assertEquals(JSON.valueToTree(List.of(GAP)), supplement.required("originalGaps"));
            assertEquals(fields.size(), supplement.required("originals").size());
            assertEquals(fields.size(), supplement.required("decisions").size());
            assertEquals(PUBLISHER, supplement.at("/decisions/0/source").textValue());
        }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
            throw new AssertionError("Expected an observed request");
        }

        @Override public Response sendObserved(UUID request, Message message, boolean search, boolean independent, int step)
                throws IOException {
            assertTrue(requests.add(request));
            if (step == 7) {
                var code = Pattern.compile("经验绑定码 ([a-f0-9-]{36})").matcher(message.input());
                assertTrue(code.find());
                var lesson = JSON.createObjectNode().put("binding", code.group(1)).put("anchor", SECOND)
                        .put("judgment", "原以为每棵树至少有一条边。").put("discovery", "单顶点树没有边。")
                        .put("scope", "包括单顶点的有限树。").put("nextCheck", "先核对单顶点这一边界情形。");
                lesson.putObject("selfCheck").put("evidence", true).put("scope", true).put("nextAction", true);
                return new Response(envelope(true, "本篇经验已完成。", lesson), List.of());
            }
            assertEquals(6, step);
            var attempt = book.run(id).orElseThrow().pending();
            String input = message.input();
            if (!search) {
                assertTrue(independent);
                assertNotNull(decision);
                assertNull(opinion);
                opinion = request;
                assertTrue(input.contains(BASIS.get("DOI")));
                checkSupplement(input.substring(0, input.lastIndexOf('\n')), input, true);
                String verdict = test == Case.VETO
                        ? ReferenceVerdictTest.reject(input, "sourceSupport", "UNKNOWN", OBJECTION)
                        : ReferenceVerdictTest.pass(input);
                return new Response(verdict, List.of());
            }
            assertEquals(independent ? attempt.calls().independent() : attempt.calls().coordinator(), request);
            if (attempt.number() == 1 || independent) {
                var data = audit(independent ? "对读原文" : INITIAL, ARTICLE);
                data.putArray("omissions");
                ((ObjectNode) data.at("/rows/0/checks")).putObject("DOI").put("result", "PASS").put("basis", DOI);
                if (!independent) return reply(false, "本版初核已完成，尚待独立盲核和对照。", data);
                assertNull(blind);
                blind = request;
                assertFalse(input.contains(INITIAL));
                for (String field : fields) ((ObjectNode) data.at("/rows/0/checks/" + field))
                        .put("result", "PENDING").put("basis", "缺少 " + field + " 的出版方证据。");
                data.withArray("pending").add("R1");
                if (test == Case.MATH_FAIL) ((ObjectNode) data.at("/rows/1/checks/MATHEMATICS"))
                        .put("result", "FAIL").put("basis", "数学适用条件有误。");
                if (test == Case.MISSING_CITATION) data.withArray("rows").remove(1);
                submitted = data.deepCopy();
                return reply(false, GAP, data);
            }
            assertNotNull(blind);
            assertTrue(input.contains(INITIAL));
            if (test == Case.RESOLVED || test == Case.VETO) checkSupplement(message.instructions(), input, false);
            for (String field : fields) assertEquals(test == Case.RESOLVED || test == Case.VETO,
                    input.contains(BASIS.get(field)), field);
            // An unconditional COMPLETE from the coordinator cannot replace missing independent evidence.
            return reply(true, "本版全篇参考文献及引用均已核验完成，无遗留问题。", compare());
        }

        @Override public Response publicationDecision(UUID request, Message message, String version, UUID blindRequest)
                throws IOException, InterruptedException {
            assertNotEquals(Case.MATH_FAIL, test);
            assertNotEquals(Case.MISSING_CITATION, test);
            assertNotNull(blind);
            assertEquals(blind, blindRequest);
            assertEquals(revision, version);
            assertTrue(requests.add(request));
            assertNull(decision);
            decision = request;
            String input = message.input();
            assertFalse(input.contains(INITIAL));
            assertFalse(input.contains(home.toString()));
            assertTrue(input.contains("R1") && input.contains(DOI));
            var question = JSON.readTree(input.lines().findFirst().orElseThrow());
            assertEquals(fields.size(), question.required("fields").size());
            var expected = new HashSet<>(fields);
            for (var field : question.required("fields")) {
                assertEquals("R1", field.path("id").textValue());
                String key = field.path("metric").textValue();
                assertTrue(expected.remove(key));
                assertEquals(submitted.at("/rows/0/checks/" + key + "/basis"), field.required("priorBasis"));
            }
            if (test == Case.UNSUPPORTED) return ResearchPilot.Channel.super.publicationDecision(
                    request, message, version, blindRequest);
            var data = JSON.createObjectNode().put("mode", "publicationDecision");
            var decisions = data.putArray("decisions");
            for (var key : fields) {
                String field = test == Case.DUPLICATE ? "DOI" : key;
                decisions.addObject().put("id", "R1").put("metric", field).put("result", "PASS")
                        .put("basis", BASIS.get(field)).put("source", PUBLISHER);
            }
            if (test == Case.INCOMPLETE) {
                ((ObjectNode) decisions.get(1)).put("result", "PENDING").put("basis", "尚未查明标识对应版本。");
                return new Response(envelope(false, "尚未查明 DOI 对应版本。", data), List.of(PUBLISHER));
            }
            return new Response(envelope(true, RESOLVED, data),
                    test == Case.UNSOURCED ? List.of(RECORD) : List.of(PUBLISHER));
        }
    }

    private static Response reply(boolean complete, String summary, ObjectNode data) {
        return new Response(envelope(complete, summary, data), List.of(ARTICLE, RECORD, PUBLISHER));
    }

    private static String envelope(boolean complete, String summary, ObjectNode data) {
        var result = JSON.createObjectNode().put("status", complete ? "COMPLETE" : "INCOMPLETE")
                .put("summary", summary).put("quote", summary);
        var gaps = result.putArray("gaps");
        if (!complete) gaps.add(summary);
        return result.set("data", data).toString();
    }
}
