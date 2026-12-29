package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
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

final class ReferenceFalsePositiveJourneyTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String BODY = "# Introduction\n" + AuditJourneyTest.FIRST + "\n" + AuditJourneyTest.SECOND
            + "\n# References\n[1] " + AuditJourneyTest.CITATION + " " + AuditJourneyTest.ORIGIN;
    private static final String CITED = "I1-L2-OMISSION1";
    private static final String LOCAL = "I1-L3-OMISSION1";
    private static final Set<String> ISSUES = Set.of(CITED, LOCAL);
    private static final String ORIGINAL = "首份主笔检索笔记";
    private static final String SEALED = "重查封存初核笔记";
    private static final String BLIND = "本轮独立盲核笔记";
    private static final String CONCLUSION = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
    @TempDir Path home;
    private Path profile;
    private String id, revision, initialAttempt;
    private Notebook book;
    private ResearchRun ready;

    @BeforeEach void reopenTheSameEditionAfterReportingAndAgainAfterSealing() throws Exception {
        assumeTrue(TexCompiler.available());
        AuditJourneyTest.copyRules(home, 6);
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", 1).id();
        book.saveArticle(id, 0, "Trees", BODY);
        AuditJourneyTest.registerSource(book, id, 1, home, profile);
        revision = Stage.revisionOf(book, id);
        var review = AuditJourneyTest.afterProofSkip(id, revision, 1).dispatch(revision, "legacy");
        ready = book.saveRun(id, LegacySkip.skip(review.finish(review.pending().id(),
                StepReport.unverified(revision, "未核实"))));

        var reported = run(new Channel(), "initial");
        var original = ReferenceStageArchive.committed(book, id, reported.history().getLast());
        assertEquals(JSON.createArrayNode().add(2).add(3), original.at("/coordinator/data/omissions"));
        assertNull(reopenForNextGroup(reported).initial());

        var sealed = run(new Channel(), "initial");
        var previous = reopenForNextGroup(sealed);
        assertNotNull(previous.initial(), sealed.gaps()::toString);
        assertEquals(audit(SEALED), previous.initial().data());
        initialAttempt = previous.attempt();
    }

    private ReferenceStageArchive.Previous reopenForNextGroup(ResearchRun result) throws IOException {
        assertEquals(ResearchRun.Status.LIMIT, result.status(), result.gaps()::toString);
        assertEquals(ResearchRun.Action.RETRY, result.history().getLast().action());
        assertFalse(result.history().getLast().report().receipts().stream()
                .anyMatch(r -> r.check() == StepReport.Check.MODEL_OPINION));
        ready = book.saveRun(id, result.extend());
        var previous = ReferenceStageArchive.previous(new Stage.Context(book, home, profile, ready, 1, 70, revision));
        assertEquals(ISSUES, previous.issues());
        return previous;
    }

    private ResearchRun run(Channel channel, String... calls) throws Exception {
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1,
                Map.of(6, new ReferenceStage(), 7, new LessonsStage()), ignored -> {})) {
            result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(120, TimeUnit.SECONDS);
        }
        assertEquals(List.of(calls), channel.calls, result.gaps()::toString);
        book = new Notebook(home, profile);
        assertEquals(result, book.run(id).orElseThrow());
        assertEquals(revision, Stage.revisionOf(book, id));
        return result;
    }

    @Test void blindCorrectionStaysPrivateAndItsFreshReportRequiresAnotherFullAudit() throws Exception {
        var channel = new Channel();
        channel.reportAgain = true;
        var rejected = run(channel, "blind", "blind repair", "compare");
        var stored = ReferenceStageArchive.committed(book, id, rejected.history().getLast());
        assertEquals(channel.blind.toString(), stored.at("/blind/session").asText());
        assertEquals(JSON.createArrayNode().add(3), stored.at("/blind/data/omissions"));
        assertEquals(comparison(), stored.at("/coordinator/data"));
        assertNull(reopenForNextGroup(rejected).initial());
    }

    @Test void correctingTheWrongLineKeepsTheSealedTableAndBlindReadForIndependentOpinion() throws Exception {
        var channel = new Channel();
        var result = run(channel, "blind", "compare", "repair", "opinion", "lesson");
        assertEquals(ResearchRun.Status.SHELVED, result.status(), result.gaps()::toString);
        var passed = result.history().stream().filter(e -> e.step() == 6 && e.action() == ResearchRun.Action.PASS)
                .findFirst().orElseThrow();
        var receipt = passed.report().receipts().getLast();
        assertEquals(StepReport.Check.MODEL_OPINION, receipt.check());
        assertEquals(channel.opinion.toString(), receipt.source());
        var archive = ReferenceStage.verifiedPublication(book, id, passed);
        assertEquals(1, archive.edition());
        assertEquals(initialAttempt, archive.comparison().required("initialAttempt").asText());
        assertEquals(channel.blind.toString(), archive.comparison().at("/blind/session").asText());
        assertEquals(channel.coordinator.toString(), archive.comparison().at("/coordinator/session").asText());
        assertEquals(comparison(), archive.comparison().at("/coordinator/data"));
    }

    private final class Channel implements ResearchPilot.Channel {
        private final List<String> calls = new ArrayList<>();
        private boolean reportAgain;
        private UUID blind, coordinator, opinion;

        @Override public boolean valid() { return true; }
        @Override public boolean workspaces() { return true; }
        @Override public boolean carryRegisteredSources() { return true; }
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
            if (step == 7) return lesson(input);
            assertEquals(6, step);
            if (independent) {
                if (coordinator == null) return blindRead(request, message, search);
                assertFalse(search);
                return opinion(request, input);
            }
            if (!search) {
                calls.add("repair");
                assertNotEquals(coordinator, request);
                assertTrue(message.instructions().contains("data.rechecks"));
                assertTrue(input.contains(LOCAL));
                return reply("COMPLETE", CONCLUSION, comparison());
            }
            assertTrue(input.contains(AuditJourneyTest.FIRST) && input.contains(AuditJourneyTest.SECOND));
            if (ready.group() == 1) {
                calls.add("initial");
                var data = audit(ORIGINAL);
                data.withArray("omissions").add(2).add(3);
                return reply("INCOMPLETE", "发现两处疑似漏引，仍需核查。", data);
            }
            for (String issue : ISSUES) assertTrue(input.contains(issue), issue);
            if (ready.group() == 2) {
                calls.add("initial");
                assertTrue(input.contains(ORIGINAL));
                return reply("INCOMPLETE", "本版全篇初核已完成，仍需独立盲核及对照。", audit(SEALED));
            }
            calls.add("compare");
            coordinator = request;
            assertTrue(input.contains(SEALED) && input.contains(BLIND));
            var data = comparison();
            if (!reportAgain) ((ObjectNode) data.at("/rechecks/1")).put("claim", AuditJourneyTest.QUOTE);
            return reply("COMPLETE", CONCLUSION, data);
        }

        private String blindRead(UUID request, Message message, boolean search) {
            String input = message.input();
            String prompt = message.instructions() + input;
            for (String hidden : List.of(CITED, LOCAL, ORIGINAL, SEALED)) assertFalse(prompt.contains(hidden), hidden);
            var data = audit(BLIND);
            if (search) {
                calls.add("blind");
                blind = request;
                assertTrue(input.contains(AuditJourneyTest.FIRST) && input.contains(AuditJourneyTest.SECOND));
                if (reportAgain) data.withArray("omissions").add(1); // Line 1 is a section heading.
            } else {
                calls.add("blind repair");
                assertNotEquals(blind, request);
                assertTrue(message.instructions().contains("data.omissions"));
                assertTrue(input.contains(BLIND));
                data.withArray("omissions").add(3);
            }
            return reply("COMPLETE", "本版全篇参考文献及引用的独立盲核已完成。", data);
        }

        private String opinion(UUID request, String input) throws IOException {
            calls.add("opinion");
            opinion = request;
            assertNotEquals(blind, opinion);
            var packet = JSON.readTree(input.substring(input.lastIndexOf('\n') + 1));
            var evidence = JSON.readTree(packet.required("evidence").asText());
            assertEquals(ISSUES, ReferenceStageIssues.stored(evidence.at("/coverage/priorIssues")));
            assertEquals(BODY, evidence.required("body").asText());
            for (String phase : List.of("initial", "blind", "comparison")) {
                assertEquals(JSON.createArrayNode(), evidence.at("/" + phase + "/omissions"));
            }
            assertEquals(comparison().get("rechecks"), evidence.at("/comparison/rechecks"));
            assertTrue(packet.required("blindReply").asText().contains(BLIND));
            return ReferenceVerdictTest.pass(input);
        }

        private String lesson(String input) {
            calls.add("lesson");
            var binding = Pattern.compile("经验绑定码 ([a-f0-9-]{36})").matcher(input);
            assertTrue(binding.find());
            var lesson = JSON.createObjectNode().put("binding", binding.group(1)).put("anchor", AuditJourneyTest.SECOND)
                    .put("judgment", "起初以为所有树都含至少一条边。").put("discovery", "单顶点树没有边，必须区分顶点数量。")
                    .put("scope", "适用于允许单顶点的有限树。").put("nextCheck", "先核对单顶点的边界情形。");
            lesson.putObject("selfCheck").put("evidence", true).put("scope", true).put("nextAction", true);
            return reply("COMPLETE", "本轮经验整理已完成。", lesson);
        }
    }

    private static ObjectNode audit(String note) {
        var data = AuditJourneyTest.audit(note, AuditJourneyTest.ORIGIN);
        data.putArray("omissions");
        return data;
    }

    private static ObjectNode comparison() {
        var data = AuditJourneyTest.compare();
        data.putArray("omissions");
        var rechecks = data.withArray("rechecks");
        rechecks.addObject().put("id", CITED).put("now", "C1").put("claim", AuditJourneyTest.QUOTE)
                .put("quote", AuditJourneyTest.QUOTE).put("locator", "Definition, p. 1").put("result", "PASS")
                .put("basis", "第 2 行已引 [1]，原文的树定义直接给出连通性。");
        rechecks.addObject().put("id", LOCAL).putNull("now").put("claim", AuditJourneyTest.SECOND)
                .put("result", "PASS").put("basis", "第 3 行单顶点情形没有相异顶点对，直接可知无边，无需外引。");
        return data;
    }

    private static String reply(String status, String summary, JsonNode data) {
        var envelope = JSON.createObjectNode().put("status", status).put("summary", summary).put("quote", summary);
        envelope.putArray("gaps");
        envelope.set("data", data);
        return envelope.toString();
    }
}
