package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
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

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledIfSystemProperty(named = "laevateinn.test.tex", matches = "true")
final class ReferenceUpdatesJourneyTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String WORK = "10.1234/trees";
    private static final String NOTICE = "10.1234/fix";
    private static final String ARTICLE = "https://doi.org/" + WORK;
    private static final String RECORD = "https://api.crossref.org/v1/works/" + WORK;
    private static final String NOTICE_RECORD = "https://api.crossref.org/v1/works/" + NOTICE;
    private static final String NOTICE_PAGE = "https://publisher.test/trees/correction";
    private static final String INDEX_ONLY = WORK + " 的 updated-by 列出 " + NOTICE + "，仅有索引，缺少更正正文。";
    private static final String CHECKED = NOTICE + " 的 update-to 指向 " + WORK + "。在 " + NOTICE_PAGE
            + " 查到通知原文 “Replace Figure 2 by Figure 3.” 仅改图号，第 1 页连通性定义不变。";
    private static final String PROBLEM = "R1 勘误缺少通知正文，无法确认对引用的影响。";
    private static final List<String> DUE = List.of("I2-R1-CORRECTIONS", "I2-R1-PENDING");
    private static final String BODY = FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + ARTICLE;

    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id;
    private final List<UUID> opinions = new ArrayList<>();

    @Test void anIndexedCorrectionStillNeedsTheOriginalRechecksAndAnUninterruptedVerdict() throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 5);
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", 9).id();
        book.saveArticle(id, 0, "Trees", BODY);
        var first = book.saveRun(id, afterProofSkip(id, Stage.revisionOf(book, id), 9));
        var missing = run(first);
        assertEquals(ResearchRun.Status.BLOCKED, missing.status(), missing.gaps()::toString);
        assertEquals(6, missing.step());
        var review = missing.history().stream().filter(e -> e.step() == 5 && e.report() != null)
                .flatMap(e -> e.report().receipts().stream()).filter(r -> r.check() == Check.REVIEW)
                .findFirst().orElseThrow();
        var sheet = JSON.readTree(book.store().readCommittedEvidence(id, review.location()).orElseThrow());
        assertTrue(sheet.required("issues").textValue().lines()
                .anyMatch(line -> line.startsWith("处理.1.1=") && line.endsWith(RECORD)));
        assertTrue(ReviewStageArchive.outstanding(book, id, profile).isEmpty());
        assertTrue(missing.gaps().contains("R1 缺原文"), missing.gaps()::toString);
        var initial = ReferenceStageArchive.committed(book, id, missing.history().getLast());
        assertEquals(1, initial.at("/coordinator/correctionSearch/listed").asInt());
        assertEquals(Set.copyOf(DUE), ReferenceStageIssues.stored(initial.path("issues")));
        assertFalse(initial.has("sealed"));
        assertTrue(opinions.isEmpty());

        registerSource(book, id, 2, home, profile, ARTICLE);
        // Each pair starts with a new seal. Round 3 omits rechecks, 5 gets UNKNOWN, 7 loses the verdict.
        var stopped = run(book.saveRun(id, missing.recover()));
        assertEquals(ResearchRun.Status.BLOCKED, stopped.status(), stopped.gaps()::toString);
        assertEquals(6, stopped.step());
        assertNull(stopped.pending());
        assertEquals(Action.INTERRUPT, stopped.history().getLast().action());
        assertEquals(2, opinions.size());
        var checks = stopped.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(6, checks.size());
        assertTrue(checks.get(2).gaps().stream().anyMatch(s -> s.contains(DUE.getFirst())));
        assertTrue(checks.get(4).gaps().stream().anyMatch(s -> s.contains(PROBLEM)));
        for (var event : checks) {
            assertNotEquals(Action.PASS, event.action());
            assertTrue(event.report().receipts().stream().noneMatch(r -> r.check() == Check.MODEL_OPINION));
            var packet = ReferenceStageArchive.committed(book, id, event);
            assertEquals(Set.copyOf(DUE), ReferenceStageIssues.stored(packet.path("issues")));
        }

        book = new Notebook(home, profile);
        assertEquals(stopped, book.run(id).orElseThrow());
        var result = run(book.saveRun(id, stopped.recover()));
        assertEquals(ResearchRun.Status.SHELVED, result.status(), result.gaps()::toString);
        var passed = result.history().stream().filter(e -> e.step() == 6 && e.action() == Action.PASS)
                .findFirst().orElseThrow();
        var archive = ReferenceStage.verifiedPublication(new Notebook(home, profile), id, passed);
        assertEquals(checks.getLast().attempt().id(), archive.comparison().path("initialAttempt").textValue());
        assertEquals(ARTICLE, archive.seal().at("/coordinator/data/rows/0/origin").textValue());
        assertEquals(NOTICE_RECORD, archive.comparison().at("/blind/data/rows/0/corrections").textValue());
        assertEquals(3, Set.copyOf(opinions).size());
        assertEquals(List.of(opinions.getLast().toString()), passed.report().receipts().stream()
                .filter(r -> r.check() == Check.MODEL_OPINION).map(StepReport.Receipt::source).toList());
    }

    private ResearchRun run(ResearchRun ready) throws Exception {
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> {})) {
            return pilot.start(ready, 70, Stage.revisionOf(book, id), new Offline()).toCompletableFuture()
                    .get(360, TimeUnit.SECONDS);
        }
    }

    private final class Offline implements ResearchPilot.Channel {
        @Override public boolean valid() { return true; }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
            throw new AssertionError("Expected an observed request");
        }

        @Override public Response sendObserved(UUID request, Message message, boolean search, boolean blind, int step)
                throws IOException {
            var attempt = book.run(id).orElseThrow().pending();
            int n = attempt.number();
            String input = message.input();
            if (step == 5) return review(n, input, blind);
            if (step == 7) return new Response(new Script(book, id, 2, home, profile)
                    .send(request, message, search, blind, step), List.of());
            assertEquals(6, step);
            if (!search) {
                assertTrue(blind);
                assertNotEquals(attempt.calls().independent(), request);
                assertNotEquals(attempt.calls().coordinator(), request);
                return verdict(n, request, input);
            }
            boolean full = n >= 6;
            String basis = full ? CHECKED : INDEX_ONLY;
            var pages = full ? List.of(ARTICLE, RECORD, NOTICE_RECORD, NOTICE_PAGE) : List.of(RECORD);
            if (blind) {
                assertEquals(attempt.calls().independent(), request);
                assertFalse(input.contains(DUE.getFirst()) || input.contains(INDEX_ONLY) || input.contains(CHECKED));
                return reply(true, "本版独立盲核已完成。", table(full), pages);
            }
            assertEquals(attempt.calls().coordinator(), request);
            if (n > 1) DUE.forEach(issue -> assertTrue(input.contains(issue), issue));
            if (n == 1 || n == 2 || n == 4 || n == 6) {
                var data = table(full);
                if (n == 1) {
                    ((ObjectNode) data.at("/rows/0/checks/CORRECTIONS")).put("result", "PENDING");
                    data.withArray("pending").add("R1");
                }
                return reply(false, "本版已交初核表，仍需独立核验。", data, pages);
            }
            assertTrue(input.contains(basis));
            var comparison = compare();
            // On round three even both readers' PASS and a matched metadata URL cannot erase old issues.
            if (n != 3) for (String issue : DUE) {
                comparison.withArray("rechecks").addObject().put("id", issue).put("now", "R1")
                        .put("quote", QUOTE).put("locator", "PDF p. 1").put("result", "PASS").put("basis", basis);
            }
            return reply(true, "本版全篇引用均已对照核验完成。", comparison, pages);
        }
    }

    // Simulate the coordinator's public URL list after publication_updates.includeIn, without a network request.
    private Response review(int n, String input, boolean blind) throws IOException {
        if (blind) {
            var code = Pattern.compile("(?m)^本版核对码 (RV1-[a-f0-9]{64})$").matcher(input);
            assertTrue(code.find());
            var data = AuditJourneyTest.review(book, id, n == 1 ? 1 : 2, home, profile, n == 3 ? SECOND : FIRST, false)
                    .put("basis", code.group(1));
            if (n == 1) data.put("noAdvice", false).put("exhausted", false).withArray("issues")
                    .add("请确认期刊记录是否列出更正通知，并交代单顶点情形。");
            return reply(true, "已完成本轮独立审稿。", data, List.of(ARTICLE));
        }
        var data = respond(n == 3 ? FIRST : SECOND, false);
        if (n == 1) {
            data.put("clear", false).putObject("replacement").put("title", "Trees")
                    .put("body", "# Boundary case\n" + BODY);
            return reply(false, "已标明边界情形，仍需核对出版记录。", data, List.of());
        }
        if (n == 2) {
            data.withArray("resolutions").addObject().put("id", "1.1").put("excerpt", FIRST)
                    .put("change", "已确认期刊索引列有更正通知，单顶点情形见首节。")
                    .putArray("sourceUrls").add(RECORD);
        }
        return reply(true, "本轮审稿已完成。", data, n == 2 ? List.of(RECORD) : List.of());
    }

    private static ObjectNode table(boolean full) {
        var table = audit("核对原文", ARTICLE);
        var row = (ObjectNode) table.at("/rows/0");
        row.put("corrections", full ? NOTICE_RECORD : RECORD);
        ((ObjectNode) row.path("checks")).putObject("DOI").put("result", "PASS").put("basis", WORK);
        ((ObjectNode) row.at("/checks/CORRECTIONS")).put("basis", full ? CHECKED : INDEX_ONLY);
        return table;
    }

    private Response verdict(int n, UUID request, String input) throws IOException {
        opinions.add(request);
        var envelope = JSON.readTree(input.substring(input.lastIndexOf('\n') + 1));
        var material = JSON.readTree(envelope.required("evidence").textValue());
        assertEquals(JSON.valueToTree(DUE), material.at("/coverage/priorIssues"));
        for (String role : List.of("initial", "blind")) {
            var row = material.at("/" + role + "/rows/0");
            assertEquals(ARTICLE, row.path("origin").textValue());
            assertEquals(WORK, row.at("/checks/DOI/basis").textValue());
            assertEquals(n == 5 ? INDEX_ONLY : CHECKED, row.at("/checks/CORRECTIONS/basis").textValue());
        }
        assertEquals(2, material.at("/comparison/rechecks").size());
        return switch (n) {
            case 5 -> new Response(ReferenceVerdictTest.reject(input, "sourceSupport", "UNKNOWN", PROBLEM), List.of());
            case 7 -> throw Unavailable.accepted(Unavailable.Issue.DISCONNECTED);
            case 8 -> new Response(ReferenceVerdictTest.pass(input), List.of());
            default -> fail("Unexpected final verdict at round " + n);
        };
    }

    private static Response reply(boolean complete, String summary, ObjectNode data, List<String> pages) {
        var answer = JSON.createObjectNode().put("status", complete ? "COMPLETE" : "INCOMPLETE")
                .put("summary", summary).put("quote", summary);
        answer.putArray("gaps");
        return new Response(answer.set("data", data).toString(), pages);
    }
}
