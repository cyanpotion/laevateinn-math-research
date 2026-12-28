package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceRestartTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String BODY = AuditJourneyTest.FIRST + "\n" + AuditJourneyTest.SECOND
            + "\n# References\n[1] " + AuditJourneyTest.CITATION + " " + AuditJourneyTest.ORIGIN;
    private static final String OLD = BODY.replace("by definition", "according to a corollary");
    private static final String PROBLEM = "初稿称该处为推论，来源只给出定义。";
    private static final String EDIT = "依据原文定义修订引文处的表述";
    private static final String SEALED = "改引文后初核书目";
    private static final String INTERRUPTED = "断开前盲核书目";
    private static final String REPEATED = "重开后盲核书目";
    private static final Set<String> ISSUES = Set.of("I1-C1-EDIT", "I1-R1-PENDING");
    @TempDir Path home;

    @Test void interruptedOpinionReusesOnlyTheRevisedSealAndRechecksBothOldIssuesAfterRestart() throws Exception {
        assumeTrue(TexCompiler.available());
        AuditJourneyTest.copyRules(home, 6);
        Path profile = home.resolve("profile");
        var first = new Notebook(home, profile);
        String id = first.start(first.topics().add("Trees", "What happens on one vertex?").id(), "", 5).id();
        first.saveArticle(id, 0, "Trees", OLD);
        AuditJourneyTest.registerSource(first, id, 1, home, profile);
        String original = Stage.revisionOf(first, id);
        var run = ResearchRun.start(id, 4, 5);
        while (run.step() < 6) {
            while (run.status() == ResearchRun.Status.READY) {
                run = run.dispatch(original, "legacy");
                run = run.finish(run.pending().id(), StepReport.unverified(original, "未核实"));
            }
            run = LegacySkip.skip(run);
        }
        first.saveRun(id, run);
        var before = new Channel(first, profile, id);
        var blocked = before.start(run);
        assertEquals(List.of("1.main", "2.blind", "2.main", "2.opinion", "3.main", "4.main",
                "5.blind", "5.main", "5.opinion"), before.calls, blocked.gaps()::toString);
        assertEquals(ResearchRun.Status.BLOCKED, blocked.status(), blocked.gaps()::toString);
        assertEquals(ResearchRun.Action.INTERRUPT, blocked.history().getLast().action());
        assertTrue(blocked.history().stream().filter(e -> e.step() == 6 && e.report() != null)
                .flatMap(e -> e.report().receipts().stream()).noneMatch(r -> r.check() == StepReport.Check.MODEL_OPINION));

        var reopened = new Notebook(home, profile);
        assertEquals(BODY, reopened.draft(id, 2).orElseThrow().body());
        assertNotEquals(original, Stage.revisionOf(reopened, id));
        var saved = reopened.run(id).orElseThrow();
        assertEquals(blocked, saved);
        var ready = reopened.saveRun(id, saved.recover().extend());
        var context = new Stage.Context(reopened, home, profile, ready, 2, 70, Stage.revisionOf(reopened, id));
        var previous = ReferenceStageArchive.previous(context);
        assertEquals(ISSUES, previous.issues());
        assertTrue(previous.initial().data().toString().contains(SEALED));
        assertFalse(previous.initial().data().toString().contains(INTERRUPTED));

        var after = new Channel(reopened, profile, id);
        var result = after.start(ready);
        assertEquals(List.of("1.blind", "1.main", "1.opinion", "lesson"), after.calls, result.gaps()::toString);
        assertEquals(ResearchRun.Status.SHELVED, result.status(), result.gaps()::toString);
        assertThrowsExactly(IOException.class, () -> ReferenceVerdict.read(before.approval, after.evidence));
        var passed = result.history().stream().filter(e -> e.step() == 6 && e.action() == ResearchRun.Action.PASS)
                .findFirst().orElseThrow();
        var receipt = passed.report().receipts().getLast();
        assertEquals(StepReport.Check.MODEL_OPINION, receipt.check());
        assertEquals(after.opinion.toString(), receipt.source());
        assertNotEquals(before.opinion, after.opinion);
        var archive = ReferenceStage.verifiedPublication(new Notebook(home, profile), id, passed);
        assertEquals(2, archive.edition());
        assertEquals(previous.attempt(), archive.comparison().required("initialAttempt").asText());
        assertEquals(after.blind.toString(), archive.comparison().at("/blind/session").asText());
        assertNotEquals(before.blind, after.blind);
    }

    private final class Channel implements ResearchPilot.Channel {
        private final Notebook book;
        private final Path profile;
        private final String id;
        private final List<String> calls = new ArrayList<>();
        private UUID blind, opinion;
        private String evidence, approval;

        Channel(Notebook book, Path profile, String id) {
            this.book = book;
            this.profile = profile;
            this.id = id;
        }

        ResearchRun start(ResearchRun ready) throws Exception {
            try (var pilot = new ResearchPilot(book, home, profile, 1,
                    Map.of(6, new ReferenceStage(), 7, new LessonsStage()), ignored -> {})) {
                return pilot.start(ready, 70, Stage.revisionOf(book, id), this)
                        .toCompletableFuture().get(180, TimeUnit.SECONDS);
            }
        }
        @Override public boolean valid() { return true; }
        @Override public boolean carryRegisteredSources() { return true; }
        @Override public boolean workspaces() { return true; }
        @Override public void remember(int step, UUID request, String revision, String text, String evidence)
                throws IOException {
            StageHistory.append(profile, id, step, "synthetic", "offline", request.toString(), revision, text, evidence);
        }
        @Override public StageHistory.Transcript priorContext(int step) throws IOException {
            return StageHistory.indexed(profile, id, step, "synthetic", "offline");
        }
        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                throws IOException {
            String input = message.input();
            if (step == 7) {
                calls.add("lesson");
                var binding = Pattern.compile("经验绑定码 ([a-f0-9-]{36})").matcher(input);
                assertTrue(binding.find());
                return """
                        {"status":"COMPLETE","summary":"已完成","quote":"已完成","gaps":[],
                         "data":{"selfCheck":{"evidence":true,"scope":true,"nextAction":true},"binding":"%s","anchor":"%s","judgment":"起初以为所有树都含至少一条边。",
                         "discovery":"单顶点树没有边，必须区分顶点数量。","scope":"适用于允许单顶点的有限树。",
                         "nextCheck":"先核对单顶点的边界情形。"}}
                        """.formatted(binding.group(1), AuditJourneyTest.SECOND);
            }
            assertEquals(6, step);
            var pending = book.run(id).orElseThrow().pending();
            boolean restarted = pending.group() == 2;
            int turn = pending.number();
            calls.add(turn + (!independent ? ".main" : search ? ".blind" : ".opinion"));
            if (!restarted && turn <= 2) {
                if (!search) return ReferenceVerdictTest.reject(input, "sourceSupport", "FAIL", PROBLEM);
                return new AuditJourneyTest.Script(book, id, 1, home, profile)
                        .send(request, message, true, independent, step);
            }
            if (!restarted && turn == 3) {
                assertTrue(input.contains(PROBLEM));
                return """
                        {"status":"INCOMPLETE","summary":"已修订引用，须复查。","quote":"已修订引用","gaps":[],
                         "data":{"mode":"revise","issues":["C1"],"pending":["R1"],"reason":"%s",
                         "title":"Trees","body":%s}}
                        """.formatted(EDIT, JSON.writeValueAsString(BODY));
            }
            if (!search) {
                assertTrue(independent);
                opinion = request;
                var packet = JSON.readTree(input.substring(input.lastIndexOf('\n') + 1));
                evidence = packet.required("evidence").asText();
                var material = JSON.readTree(evidence);
                assertEquals(BODY, material.required("body").asText());
                assertEquals(ISSUES, ReferenceStageIssues.stored(material.at("/coverage/priorIssues")));
                assertTrue(material.required("initial").toString().contains(SEALED));
                assertTrue(material.required("blind").toString().contains(restarted ? REPEATED : INTERRUPTED));
                assertEquals(2, material.at("/comparison/rechecks").size());
                assertFalse(evidence.contains(PROBLEM));
                approval = ReferenceVerdictTest.pass(input);
                if (!restarted) throw ResearchPilot.Unavailable.accepted(ResearchPilot.Unavailable.Issue.DISCONNECTED);
                assertFalse(evidence.contains(INTERRUPTED));
                assertTrue(packet.required("blindReply").asText().contains(REPEATED));
                return approval;
            }
            assertTrue(input.contains(AuditJourneyTest.FIRST));
            if (independent) {
                blind = request;
                String prompt = message.instructions() + input;
                for (String hidden : List.of("according to a corollary", PROBLEM, EDIT, SEALED, INTERRUPTED,
                        "初核独有的检索笔记", "盲核独有的检索笔记")) assertFalse(prompt.contains(hidden), hidden);
                for (String issue : ISSUES) assertFalse(prompt.contains(issue), issue);
                return audit(restarted ? REPEATED : INTERRUPTED, true);
            }
            if (!restarted && turn == 4) return audit(SEALED, false);
            String history = priorContext(step).text();
            assertTrue(input.endsWith(history));
            assertTrue(history.contains(PROBLEM) && history.contains(EDIT));
            if (restarted) assertTrue(history.contains(INTERRUPTED));
            String current = input.substring(0, input.length() - history.length());
            assertTrue(current.contains(SEALED) && current.contains(restarted ? REPEATED : INTERRUPTED));
            if (restarted) assertFalse(current.contains(INTERRUPTED));
            for (String issue : ISSUES) assertTrue(current.contains(issue));
            return """
                    {"status":"COMPLETE","summary":"本版全篇参考文献及引用均已核验完成，无遗留问题。",
                     "quote":"本版全篇参考文献及引用均已核验完成","gaps":[],
                     "data":{"mode":"compare","compared":["R1","C1"],"rulings":[],"pending":[],"rechecks":[
                     {"id":"I1-R1-PENDING","now":"R1","quote":"Every tree is connected","locator":"p.1",
                      "result":"PASS","basis":"书目已按原文首页复查。"},
                     {"id":"I1-C1-EDIT","now":"C1","quote":"Every tree is connected","locator":"p.1",
                      "result":"PASS","basis":"本版引用与原文定义逐字核对。"}]}}
                    """;
        }
    }

    private static String audit(String note, boolean blind) {
        String summary = blind ? "本版全篇参考文献及引用的独立盲核已完成。" : "本版初核已完成，仍需盲核。";
        var response = JSON.createObjectNode().put("status", blind ? "COMPLETE" : "INCOMPLETE")
                .put("summary", summary).put("quote", summary);
        response.putArray("gaps");
        var data = response.putObject("data").put("mode", "audit");
        var rows = data.putArray("rows");
        var work = rows.addObject().put("id", "R1").put("origin", AuditJourneyTest.ORIGIN)
                .put("corrections", AuditJourneyTest.ORIGIN + "/history").put("locator", "p.1")
                .put("quote", "Every tree is connected").putObject("checks");
        for (String metric : List.of("AUTHENTICITY", "METADATA", "CORRECTIONS", "CORRESPONDENCE")) {
            work.putObject(metric).put("result", "PASS").put("basis", note);
        }
        var citation = rows.addObject().put("id", "C1").put("ref", "R1").put("use", "MATHEMATICAL")
                .put("claim", "Every tree is connected").put("quote", "Every tree is connected")
                .put("locator", "p.1").putObject("checks");
        for (String metric : List.of("CORRESPONDENCE", "ORIGINAL_TEXT", "MATHEMATICS")) {
            citation.putObject(metric).put("result", "PASS").put("basis", "按树的定义核对连通性。");
        }
        var faults = data.putObject("faults");
        for (String fault : List.of("UNDISCLOSED_SECONDARY", "FABRICATION_OR_ATTRIBUTION", "SUBSTANTIVE_ERROR")) {
            faults.putArray(fault);
        }
        data.putArray("pending");
        return response.toString();
    }
}
