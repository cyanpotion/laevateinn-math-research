package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceRevisionJourneyTest {
    private static final String ORIGINAL = FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + ORIGIN;
    private static final String REPLACEMENT = "A tree is a connected acyclic graph";
    private static final String REVISED = ORIGINAL.replace(FIRST, REPLACEMENT + " [1].").replace("2025", "2026");
    private static final String PROBLEM = "所引定义已经改版，请核对原文并更正版本年份。";
    private static final String COMPLETE = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
    @TempDir Path home;

    @Test void workspaceRevisionRequiresFreshPagesEvenWhenTheSourceKeepsItsNameIdAndUrl() throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", 3).id();
        book.saveArticle(id, 0, "Trees", ORIGINAL);
        registerSource(book, id, 1, home, profile);
        String oldPage = SourceDesk.matchQuote(book, id, 1, profile, ORIGIN, QUOTE).orElseThrow();
        String revision = Stage.revisionOf(book, id);
        var run = afterProofSkip(id, revision, 3);
        while (run.status() == ResearchRun.Status.READY) {
            run = run.dispatch(revision, "fixture");
            run = run.finish(run.pending().id(), StepReport.unverified(revision, "未审阅"));
        }
        var stopped = new Channel(book, profile, id).start(book.saveRun(id, run.skip()));
        assertEquals(ResearchRun.Status.LIMIT, stopped.status(), stopped.gaps()::toString);
        var reopened = new Notebook(home, profile);
        assertEquals(REVISED, reopened.draft(id, 2).orElseThrow().body());
        assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(reopened, id, 2, profile, ORIGIN));

        // Same filename, registration and URL. Only the source version and its contents change.
        var pdf = Files.write(Files.createDirectory(home.resolve("new")).resolve("local-source.pdf"),
                PaperPdf.draft("Trees", REPLACEMENT));
        String form = "操作=登记\n编号=S1\n题名=Trees\n来源=" + ORIGIN
                + "\n版本=2026\n用途=Definition\n页码=1\nPDF=" + pdf + "\n";
        assertTrue(SourceDesk.save(reopened, id, 2, home, profile, form).contains("已登记"));
        assertEquals(SourceDesk.Availability.STALE, SourceDesk.probe(reopened, id, 1, profile, ORIGIN));
        assertTrue(SourceDesk.matchQuote(reopened, id, 2, profile, ORIGIN, QUOTE).isEmpty());
        String newPage = SourceDesk.matchQuote(reopened, id, 2, profile, ORIGIN, REPLACEMENT).orElseThrow();
        assertNotEquals(oldPage, newPage);

        var ready = reopened.saveRun(id, reopened.run(id).orElseThrow().extend());
        var result = new Channel(reopened, profile, id).start(ready);
        assertEquals(ResearchRun.Status.SHELVED, result.status(), result.gaps()::toString);
        var rounds = result.history().stream().filter(e -> e.step() == 6 && e.group() == 2 && e.report() != null).toList();
        assertEquals(3, rounds.size());
        assertTrue(rounds.getFirst().gaps().stream().anyMatch(g -> g.contains("R1 缺原文")), rounds::toString);
        assertFalse(rounds.getFirst().report().receipts().stream().anyMatch(r -> r.check() == StepReport.Check.INITIAL));
        var archive = ReferenceStage.verifiedPublication(new Notebook(home, profile), id, rounds.getLast());
        assertEquals(2, archive.edition());
        assertEquals(rounds.get(1).attempt().id(), archive.comparison().required("initialAttempt").asText());
        for (String row : List.of("R1", "C1")) {
            assertEquals(newPage, archive.seal().at("/sourcePages/" + row).asText());
            assertEquals(newPage, archive.comparison().at("/sourcePages/" + row).asText());
        }
    }

    private record Channel(Notebook book, Path profile, String id) implements ResearchPilot.Channel {
        ResearchRun start(ResearchRun ready) throws Exception {
            try (var pilot = new ResearchPilot(book, profile.getParent(), profile, 1,
                    Map.of(6, new ReferenceStage(), 7, new LessonsStage()), ignored -> {})) {
                return pilot.start(ready, 70, Stage.revisionOf(book, id), this)
                        .toCompletableFuture().get(180, TimeUnit.SECONDS);
            }
        }

        @Override public boolean valid() { return true; }
        @Override public boolean workspaces() { return true; }
        @Override public boolean carryRegisteredSources() { return true; }
        @Override public void remember(int step, UUID request, String revision, String text, String evidence)
                throws IOException {
            StageHistory.append(profile, id, step, "fixture", "offline", request.toString(), revision, text, evidence);
        }
        @Override public StageHistory.Transcript priorContext(int step) throws IOException {
            return StageHistory.indexed(profile, id, step, "fixture", "offline");
        }

        @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search, int step,
                                                           String revision, boolean proofFiles)
                throws IOException, InterruptedException {
            var pending = book.run(id).orElseThrow().pending();
            if (step != 6 || pending.group() != 1 || pending.number() != 3)
                return ResearchPilot.Channel.super.coordinate(request, message, search, step, revision, proofFiles);
            assertTrue(message.input().contains(PROBLEM));
            var home = profile.getParent();
            try (var workspace = PaperWorkspace.author(home, home.resolve("researches"), id, revision,
                    message.input(), "", this::valid, null)) {
                workspace.restoreManuscript(book.draft(id, 1).orElseThrow().body());
                assertEquals(ORIGINAL, workspace.manuscript().orElseThrow());
                assertEquals("saved", workspace.tools().call("repair", "write_file", JsonNodeFactory.instance
                        .objectNode().put("path", "manuscript/main.tex").put("content", REVISED)));
                var data = JsonNodeFactory.instance.objectNode().put("mode", "revise").put("title", "Trees")
                        .put("reason", "按新版原文更正定义和出版年份。").put("body", "@manuscript/main.tex");
                data.putArray("issues").add("R1").add("C1");
                data.putArray("pending");
                return new ResearchPilot.Response(reply(false, "已修订引用，须复查。", data),
                        List.of(ORIGIN), null, workspace.manuscript().orElseThrow());
            }
        }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                throws IOException {
            String input = message.input();
            if (step == 7) {
                var binding = Pattern.compile("经验绑定码 ([a-f0-9-]{36})").matcher(input);
                assertTrue(binding.find());
                return """
                        {"status":"COMPLETE","summary":"已完成","quote":"已完成","gaps":[],
                         "data":{"selfCheck":{"evidence":true,"scope":true,"nextAction":true},"binding":"%s",
                         "anchor":"%s","judgment":"起初以为所有树都含至少一条边。",
                         "discovery":"单顶点树没有边，必须区分顶点数量。","scope":"适用于允许单顶点的有限树。",
                         "nextCheck":"先核对单顶点的边界情形。"}}
                        """.formatted(binding.group(1), SECOND);
            }
            assertEquals(6, step);
            var pending = book.run(id).orElseThrow().pending();
            if (pending.group() == 1) {
                if (!search) return ReferenceVerdictTest.reject(input, "sourceSupport", "FAIL", PROBLEM);
                return new Script(book, id, 1, profile.getParent(), profile)
                        .send(request, message, true, independent, step);
            }
            if (!search) return ReferenceVerdictTest.pass(input);
            assertTrue(input.contains(REPLACEMENT));
            if (independent) {
                assertEquals(3, pending.number());
                assertTrue(input.contains(CITATION.replace("2025", "2026")));
                for (String hidden : List.of(QUOTE, CITATION, PROBLEM, "第二版初核笔记"))
                    assertFalse((message.instructions() + input).contains(hidden), hidden);
                return reply(true, "本版全篇参考文献及引用的独立盲核已完成。", fresh("新版独立核对"));
            }
            if (pending.number() == 1) return reply(false, "待盲核。", audit("误用了旧版引文", ORIGIN));
            if (pending.number() == 2) return reply(false, "初核已完成，待盲核。", fresh("第二版初核笔记"));
            var data = compare();
            for (String row : List.of("R1", "C1")) {
                data.withArray("rechecks").addObject().put("id", "I1-" + row + "-EDIT").put("now", row)
                        .put("quote", REPLACEMENT).put("locator", "p.1").put("result", "PASS")
                        .put("basis", "按新版原文首页核对定义及出版年份。");
            }
            return reply(true, COMPLETE, data);
        }

        private static ObjectNode fresh(String note) {
            var data = audit(note, ORIGIN);
            ((ObjectNode) data.at("/rows/0")).put("quote", REPLACEMENT);
            ((ObjectNode) data.at("/rows/1")).put("quote", REPLACEMENT).put("claim", REPLACEMENT);
            return data;
        }

        private static String reply(boolean complete, String summary, ObjectNode data) {
            return """
                    {"status":"%s","summary":"%s","quote":"%s","gaps":[],"data":%s}
                    """.formatted(complete ? "COMPLETE" : "INCOMPLETE", summary, summary, data);
        }
    }
}
