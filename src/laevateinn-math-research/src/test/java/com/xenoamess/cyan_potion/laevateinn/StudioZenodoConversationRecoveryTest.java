package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.Sandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_END;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** The PDF reached the in-memory service, but the desktop never received its PUT acknowledgement. */
final class StudioZenodoConversationRecoveryTest {
    private static final Path RULES = Files.isDirectory(Path.of("math_research_public"))
            ? Path.of(".") : Path.of("src/laevateinn-math-research");
    private static final String STATEMENT = "A tree on two vertices has one edge.";
    @TempDir Path home;
    private final Sandbox server = new Sandbox();
    private String id, sha;

    @Test @Timeout(180)
    void interruptedPdfKeepsTheDiscussionAndOnlyInspectsTheSameDraftAcrossTwoReopens() throws Exception {
        var profile = home.resolve("player");
        List<Entry> interrupted, recovered;
        try (var room = new ResearchSession(home, profile, false, null, new ZenodoCredentials(server))) {
            var selection = prepare(room);
            open(room);
            ask(room, List.of(), "这次准备公开什么？", "先核对这一版的 PDF 和附件。");
            server.uploadLost = true;
            interruptUpload(room, selection);
            interrupted = history(room);
            assertEquals(List.of("PLAYER", "CODEX", "APPROVED", "RESULT"), kinds(interrupted));
            assertTrue(interrupted.getLast().text().contains("未完成"));
            assertTrue(interrupted.getLast().text().contains("已有草稿"));
            assertFalse(interrupted.getLast().text().contains("缺少 research.zip"));
        }
        var journal = new PublicationJournal(profile.resolve("publications"), "local", SANDBOX, id, "v1", sha);
        var checkpoint = journal.history();
        assertEquals(ZenodoClient.Stage.DRAFT, checkpoint.getLast().receipt().stage());
        assertEquals(123, checkpoint.getLast().receipt().depositId());
        var upload = List.of("POST /api/deposit/depositions", "GET /api/deposit/depositions/123",
                "PUT /api/files/123/main.pdf");
        assertEquals(upload, server.requests);

        try (var room = new ResearchSession(home, profile, false, null, new ZenodoCredentials(server))) {
            open(room);
            assertEquals(interrupted, history(room));
            ask(room, interrupted, "刚才已经公开了吗？", "只核对现有草稿，不重新上传。");
            click(room, "zenodo_publish");
            assertTrue(room.form.showing(), room.message);
            assertEquals(upload, server.requests);
            room.chatKey(GLFW_KEY_END, GLFW_MOD_CONTROL);
            room.chatText("仅查询沙盒 " + sha.substring(0, 12));
            click(room, "form_confirm");
            assertTrue(room.report.contains("缺少 research.zip") && room.report.contains("未续传或发布"), room.report);
            recovered = history(room);
            assertEquals(interrupted, recovered.subList(0, interrupted.size()));
            assertEquals(List.of("PLAYER", "CODEX", "APPROVED", "RESULT", "PLAYER", "CODEX", "PUBLISH", "RESULT"),
                    kinds(recovered));
            assertTrue(recovered.get(6).text().contains("只读核对"));
            assertTrue(recovered.getLast().text().contains("已有草稿"));
            assertTrue(recovered.getLast().text().endsWith("只读核对时，原草稿仅有本版主 PDF，缺少 research.zip。"));
            assertFalse(recovered.getLast().text().contains("DOI"));
        }
        try (var room = new ResearchSession(home, profile, false, null, new ZenodoCredentials(server))) {
            open(room);
            assertEquals(recovered, history(room));
            ask(room, recovered, "上次核对到哪一步？", "草稿还缺研究附件。");
            assertEquals(recovered, history(room).subList(0, recovered.size()));
            assertEquals(checkpoint, journal.history());
        }
        assertEquals(upload, server.requests.subList(0, upload.size()));
        assertEquals(List.of("GET /api/records/123", "GET /api/deposit/depositions/123",
                "GET /api/files/123/main.pdf", "GET /api/deposit/depositions/123"),
                server.requests.subList(upload.size(), server.requests.size()));
    }

    @Test @Timeout(180)
    void failedLookupCannotClaimAnEmptyDraftUntilTheFileListIsVerified() throws Exception {
        var profile = home.resolve("player");
        try (var room = new ResearchSession(home, profile, false, null, new ZenodoCredentials(server))) {
            var selection = prepare(room);
            open(room);
            server.forbidden = "PUT /api/files/123/main.pdf";
            interruptUpload(room, selection);
        }
        int sent = server.requests.size();
        try (var room = new ResearchSession(home, profile, false, null, new ZenodoCredentials(server))) {
            open(room);
            for (boolean denied : List.of(true, false)) {
                server.forbidden = denied ? "GET /api/deposit/depositions/123" : null;
                click(room, "zenodo_publish");
                assertTrue(room.form.showing(), room.message);
                room.chatKey(GLFW_KEY_END, GLFW_MOD_CONTROL);
                room.chatText("仅查询沙盒 " + sha.substring(0, 12));
                click(room, "form_confirm");
                assertTrue(room.report.contains(denied ? "403" : "当前尚无附件"), room.report);
                String result = history(room).getLast().text();
                assertEquals(denied, result.contains("未完成"));
                assertEquals(!denied, result.contains("原草稿尚无附件"));
                for (String hidden : List.of("缺少 research.zip", "校验结果", "403", "/api/", "mock-only"))
                    assertFalse(result.contains(hidden), result);
            }
        }
        assertEquals(List.of("GET /api/records/123", "GET /api/deposit/depositions/123",
                        "GET /api/records/123", "GET /api/deposit/depositions/123"),
                server.requests.subList(sent, server.requests.size()));
    }

    private void interruptUpload(ResearchSession room, StudioZenodo.Selection selection) throws IOException {
        var conversation = new StudioZenodo.Conversation(selection, room.installation());
        var preview = selection.preview();
        assertTrue(preview.fresh());
        String authorization = preview.form().replace("本版原句=", "本版原句=" + STATEMENT)
                .replace("本人核查过程=", "本人核查过程=private-check: Connectivity forces this edge.")
                + "授权公开到沙盒 " + sha.substring(0, 12);
        server.pending = true;
        String failure = conversation.execute(preview, authorization);
        assertTrue(failure.contains("编号 123") && failure.contains("已有草稿"), failure);
    }

    private void open(ResearchSession room) throws Exception {
        room.nativeEditor();
        for (String key : List.of("library", "book_0", "research_record", "preprint_open")) click(room, key);
        assertEquals(id, room.paper.id());
        assertEquals(1, room.edition);
        assertFalse(room.zenodoCredentials.showing(), room.message);
        click(room, "zenodo_credentials");
        assertTrue(room.zenodoCredentials.showing(), room.message);
        room.chatText("mock-only");
        click(room, "secret_save");
        assertTrue(room.preprintOpen(), room.message);
    }

    private static void click(ResearchSession room, String key) throws InterruptedException {
        var b = room.state().path("controls").valueStream().filter(c -> key.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(key + " · " + room.message));
        var point = JSON.createObjectNode().put("x", b.path("x").asInt()).put("y", b.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), key);
        room.tick();
        while (!room.progress.isEmpty() && !room.zenodoCredentials.showing()) {
            Thread.sleep(5);
            room.tick();
        }
    }

    private List<Entry> history(ResearchSession room) throws IOException {
        return SubmissionHistory.readPreprints(room.installation(), room.notebook.collection(), id).entries();
    }

    private static List<String> kinds(List<Entry> entries) {
        return entries.stream().map(Entry::kind).toList();
    }

    private void ask(ResearchSession room, List<Entry> before, String question, String reply) throws Exception {
        var sent = new AtomicReference<String>();
        room.publicationModel = ignored -> new StudioPublicationTurn.Channel("offline", (rules, body, delta) -> {
            assertTrue(sent.compareAndSet(null, body));
            return JSON.createObjectNode().put("reply", reply).toString();
        }, () -> false, text -> fail());
        click(room, "preprint_ask");
        room.chatText(question);
        click(room, "form_confirm");
        assertTrue(room.approval.showing(), room.message);
        while (room.state().path("controls").valueStream()
                .noneMatch(c -> "approval_confirm".equals(c.path("id").asText()))) {
            Thread.sleep(5);
            room.tick();
        }
        assertNull(sent.get());
        click(room, "approval_confirm");
        var prompt = sent.get();
        assertNotNull(prompt, room.message);
        assertTrue(prompt.endsWith(question));
        var expected = JSON.createArrayNode();
        for (var entry : before) expected.addObject().put("time", entry.time().toString())
                .put("version", entry.edition()).put("role", entry.kind()).put("text", entry.text());
        assertEquals(expected, JSON.readTree(prompt.split("本篇预印本历史\n", 2)[1].lines().findFirst().orElseThrow()));
        for (var hidden : List.of("mock-only", "private-check", "Test, Alice", home.toString()))
            assertFalse(prompt.contains(hidden));
        var after = history(room);
        assertEquals(before.size() + 2, after.size());
        assertEquals(before, after.subList(0, before.size()));
        assertEquals(question, after.get(before.size()).text());
        assertEquals(reply, JSON.readTree(after.getLast().text()).path("reply").asText());
    }

    // Substitute the local review evidence only. Every check after the failed PUT uses the desktop path.
    private StudioZenodo.Selection prepare(ResearchSession room) throws IOException {
        var book = room.notebook;
        id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable", 1).id();
        book.store().saveDraft(id, "\\section{Trees}\n" + STATEMENT, PaperPdf.draft("Trees", STATEMENT));
        String form = PreprintDesk.template(book, id, 1, RULES, room.profile)
                .replace("本机账号=", "本机账号=local").replace("英文题名=", "英文题名=Trees")
                .replace("摘要=", "摘要=Two vertices.").replace("AI 披露=", "AI 披露=Editing only.")
                .replace("日期=", "日期=2026-03-01").replace("许可=", "许可=cc-by-4.0")
                .replace("作者=", "作者=Test, Alice|Example Lab");
        assertTrue(PreprintDesk.save(book, id, 1, RULES, room.profile, form).startsWith("已保存"));
        sha = PreprintDesk.publication(book, id, 1, room.profile).sha256();
        var run = book.run(id).orElseThrow();
        while (run.step() < 6) {
            run = run.dispatch("draft", "rules");
            run = LegacySkip.skip(run.finish(run.pending().id(), StepReport.unverified("draft", "待核")));
        }
        String revision = LessonBook.revision(book.store(), id);
        String rules = new RuleLoader(RULES.resolve("math_research_public"))
                .snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        var sent = run.dispatch(revision, rules);
        var receipts = StepReport.required(6).stream().map(check -> check == StepReport.Check.FINAL_FILES
                ? new StepReport.Receipt(check, revision, "reference-files", "sha256:" + sha)
                : new StepReport.Receipt(check, revision, "synthetic-" + check, "location-" + check)).toList();
        String done = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
        book.saveRun(id, sent.finish(sent.pending().id(), new StepReport(revision, done,
                StepReport.Meaning.COMPLETE, done, List.of(), receipts)));
        return new StudioZenodo.Selection(book, id, 1, RULES, room.profile, room.zenodoCredentials,
                (notebook, paper, event) -> assertEquals(event, notebook.run(paper).orElseThrow().history().getLast()));
    }
}
