package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Entry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Headless local game sessions. Only a synthetic Codex callback runs, with no Zenodo connection. */
class StudioPreprintThreadTest {
    private static final String PROPOSAL = """
            {"reply":"请核对摘要。","draft":"摘要=Two vertices.\\n|One edge.\\n关键词=trees; edges"}
            """;
    @TempDir Path home;
    private ResearchSession room;
    private StudioPreprintThread thread;
    private String id;

    @BeforeEach void setup() throws Exception {
        room = new ResearchSession(home, home.resolve("profile"), false);
        id = start("Trees");
        open();
    }

    private String start(String title) throws IOException {
        var book = room.notebook;
        var paper = book.start(book.topics().add(title, "Question on " + title).id(), "stable").id();
        book.store().saveDraft(paper, "private-source", PaperPdf.draft(title, "private-pdf-body"));
        return paper;
    }

    private void open() throws IOException {
        room.execute("press", JSON.createObjectNode().put("id", "library"));
        int index = room.papers.stream().map(paper -> paper.id()).toList().indexOf(id);
        for (String key : List.of("book_" + index, "research_record"))
            room.execute("press", JSON.createObjectNode().put("id", key));
        assertEquals(id, room.paper.id());
        thread = new StudioPreprintThread(room);
    }

    @AfterEach void close() {
        room.close();
    }

    private String template() throws IOException {
        return PreprintDesk.template(room.notebook, id, 1, home, room.profile);
    }

    private void save(String value) throws IOException {
        var result = PreprintDesk.save(room.notebook, id, 1, home, room.profile, value);
        assertTrue(result.startsWith("已保存"), result);
    }

    private void ask(String answer) throws Exception {
        var prompt = thread.preview("请检查。");
        thread.answer(prompt, prompt.body(), (rules, body, progress) -> answer, ignored -> {});
    }

    @Test void onlyTheApprovedPublicContextLeavesTheGameAndTheSuggestionIsLocalUntilReviewed() throws Exception {
        save(template().replace("本机账号=", "本机账号=private-alias")
                .replace("作者=", "作者=Smith, Jane|Private Lab").replace("英文题名=", "英文题名=Two trees")
                .replace("摘要=", "摘要=Old text.\n|Second line.").replace("许可=", "许可=cc-by-4.0"));
        room.zenodoCredentials.apply(SANDBOX, "private-alias", 0, ZenodoCredentialDialog.Choice.SAVE,
                "private-token".toCharArray());
        String old = template();
        var prompt = thread.preview("请修改摘要。");
        assertEquals(0, thread.history().size());
        assertEquals("PreprintPrompt", prompt.toString());
        thread.answer(prompt, prompt.body(), (rules, body, progress) -> {
            assertEquals(prompt.body(), body);
            assertTrue(StudioSubmissionModel.safe(rules));
            assertTrue(StudioSubmissionModel.safe(body));
            for (String required : List.of("Trees", "归档版次  1", "main.pdf", "main.tex", "沙盒", "本机发布记录",
                    "英文题名=Two trees", "摘要=Old text.\n|Second line.", "请修改摘要。"))
                assertTrue(body.contains(required), required);
            for (String hidden : List.of("private-", "Smith", "Private Lab", "绑定", "SHA-256", home.toString(), id))
                assertFalse(body.contains(hidden), hidden);
            return PROPOSAL;
        }, ignored -> {});
        assertEquals(old, template());
        assertFalse(Files.exists(room.profile.resolve("publications")));
        assertEquals("请核对摘要。", StudioPreprintThread.visible(PROPOSAL));
        assertEquals(old.replace("Old text.\n|Second line.", "Two vertices.\n|One edge.")
                .replace("关键词=", "关键词=trees; edges"), thread.draft());
        assertEquals(PROPOSAL, thread.history().entries().getLast().text());
        save(thread.draft());
        thread.note("DRAFT", "作者保存了本版草稿。");
        assertNull(thread.draft());
        assertTrue(template().contains("Two vertices."));
    }

    @Test void mathInBothReplyAndSuggestedAbstractCanBeReviewedAndDiscussed() throws Exception {
        String formula = "\\(x\\in\\mathbb{R}\\)";
        String response = JSON.writeValueAsString(java.util.Map.of("reply", formula, "draft", "摘要=Let " + formula + "."));
        ask(response);
        assertTrue(thread.draft().contains("摘要=Let " + formula + "."));
        var reopened = new StudioPreprintThread(room);
        assertEquals(response, reopened.history().entries().getLast().text());
        assertTrue(reopened.preview("可否只用文字？").body().contains("mathbb"));
    }

    @Test void theFullConversationFollowsThePaperAcrossEditionsButNeverCarriesAnApproval() throws Exception {
        new StudioSubmissionThread(room).note("PLAYER", "private-journal");
        var other = start("Triangles");
        SubmissionHistory.appendPreprint(home, room.notebook.collection(), other, null, 1, "PLAYER", "private-other");
        String math = "题名中用 \\(x\\in\\mathbb{R}\\) 合适吗？";
        var first = thread.preview(math);
        thread.answer(first, first.body(), (rules, body, progress) -> PROPOSAL, ignored -> {});
        for (String event : List.of("PUBLISH", "APPROVED", "RESULT")) thread.note(event, "本机记录 " + event);
        var saved = thread.history();
        var old = thread.preview("请按第一版核对。");
        room.notebook.store().saveDraft(id, "changed", PaperPdf.draft("Trees", "updated"));
        stale(thread, old, old.body());
        room.close();
        room = new ResearchSession(home, home.resolve("profile"), false);
        open();
        assertEquals(2, room.edition);
        assertEquals(saved, thread.history());
        assertTrue(saved.entries().stream().allMatch(row -> row.edition() == 1));
        stale(thread, old, old.body());
        var second = thread.preview("请看第二版。");
        assertFalse(second.body().contains("private-"));
        var records = JSON.readTree(second.body().split("本篇预印本历史\n")[1].split("\n作者本轮说")[0]);
        assertEquals(saved.size(), records.size());
        assertEquals(math, records.get(0).path("text").textValue());
        assertEquals(PROPOSAL, records.get(1).path("text").textValue());
        assertEquals("RESULT", records.get(4).path("role").textValue());
        thread.answer(second, second.body(), (rules, body, progress) -> "继续。", ignored -> {});
        assertEquals(2, thread.history().entries().getLast().edition());
    }

    private static void stale(StudioPreprintThread target, StudioPreprintThread.Prompt old, String approved) {
        assertThrows(IOException.class, () -> target.answer(old, approved,
                (rules, body, progress) -> fail("Sent a stale preview"), ignored -> {}));
        assertNull(target.draft());
    }

    @Test void thePreviewIsBoundToOneReviewOneDraftAndOneWindow() throws Exception {
        var old = thread.preview("核对站点。");
        stale(new StudioPreprintThread(room), old, old.body());
        stale(thread, old, old.body() + "!");
        save(template().replace("站点=沙盒", "站点=正式站"));
        stale(thread, old, old.body());
        assertEquals(0, thread.history().size());
        var next = thread.preview("重新核对。");
        assertTrue(next.body().contains("正式站"));
        thread.answer(next, next.body(), (rules, body, progress) -> "请核对。", ignored -> {});
        stale(thread, next, next.body());
        var pending = thread.preview("本轮未发送。");
        new StudioPreprintThread(room).note("DRAFT", "另一窗口的新记录。");
        stale(thread, pending, pending.body());
        thread.reload();
        assertEquals("DRAFT", thread.history().entries().getLast().kind());
    }

    @Test void steeringCanReachAnInFlightTurnAndBothOutcomesAreReplayable() throws Exception {
        var prompt = thread.preview("请起草。");
        var steering = new FutureTask<>(() -> {
            thread.note("STEERING", "补一句。");
            thread.note("STEERED", "已送达。");
            return true;
        });
        thread.answer(prompt, prompt.body(), (rules, body, progress) -> {
            Thread.startVirtualThread(steering);
            try {
                assertTrue(steering.get(10, TimeUnit.SECONDS));
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
            return PROPOSAL;
        }, ignored -> {});
        assertNotNull(thread.draft());
        var reopened = new StudioPreprintThread(room);
        assertNull(reopened.draft());
        var next = reopened.preview("继续。");
        assertTrue(next.body().contains("补一句。"));
        assertThrows(IOException.class, () -> reopened.answer(next, next.body(), (rules, body, progress) -> {
            reopened.note("STEERING", "再补一句。");
            reopened.note("STEER_FAILED", "未能确认。");
            throw new IOException();
        }, ignored -> {}));
        thread.reload();
        assertNull(thread.draft());
        assertEquals(List.of("PLAYER", "STEERING", "STEERED", "CODEX",
                        "PLAYER", "STEERING", "STEER_FAILED", "INTERRUPTED"),
                thread.history().entries().stream().map(Entry::kind).toList());
        assertTrue(thread.preview("继续。").body().contains("再补一句。"));
    }

    @Test void freshRecordsOrAnEditedFormInvalidateInFlightReplies() throws Exception {
        var first = thread.preview("补充建议。");
        assertThrows(IOException.class, () -> thread.answer(first, first.body(), (rules, body, progress) -> {
            thread.note("RESULT", "已经核对。");
            return PROPOSAL;
        }, ignored -> {}));
        assertNull(thread.draft());
        var second = thread.preview("继续。");
        assertTrue(second.body().contains("上轮尚未保存完整回复"));
        assertThrows(IOException.class, () -> thread.answer(second, second.body(), (rules, body, progress) -> {
            save(template().replace("本机账号=", "本机账号=changed"));
            return PROPOSAL;
        }, ignored -> {}));
        assertNull(thread.draft());
        assertFalse(thread.history().entries().stream().anyMatch(e -> e.kind().equals("CODEX")));
        ask(PROPOSAL);
        assertNotNull(thread.draft());
        save(template().replace("站点=沙盒", "站点=正式站"));
        thread.reload();
        assertNull(thread.draft());
    }

    @Test void anInterruptKeepsOnlyTheQuestionAndAnInterruptionReceipt() throws Exception {
        var prompt = thread.preview("待解答的问题。");
        var task = new FutureTask<>(() -> {
            assertThrows(InterruptedException.class, () -> thread.answer(prompt, prompt.body(), (rules, body, progress) -> {
                progress.accept("临时片段");
                Thread.currentThread().interrupt();
                return PROPOSAL;
            }, ignored -> {}));
            return Thread.currentThread().isInterrupted();
        });
        Thread.startVirtualThread(task);
        assertTrue(task.get());
        var cold = new StudioPreprintThread(room);
        assertEquals(List.of("PLAYER", "INTERRUPTED"), cold.history().entries().stream().map(Entry::kind).toList());
        assertFalse(cold.preview("继续。").body().contains("临时片段"));
        assertNull(thread.draft());
    }

    @Test void rejectSecretsAndPrivateFilesBeforeAnyQuestionOrSuggestionIsStored() throws Exception {
        for (var secret : List.of("token=private", "sk-private", "A8b7".repeat(16),
                "C:\\private\\test", "/home/test/main.tex")) {
            assertThrows(IOException.class, () -> thread.preview(secret));
            assertThrows(IOException.class, () -> thread.note("STEERING", secret));
        }
        assertEquals(0, thread.history().size());
        assertThrows(IOException.class, () -> ask("{\"reply\":\"\\u0074oken=private\"}"));
        assertThrows(IOException.class, () -> ask("Bearer private"));
        assertFalse(thread.history().entries().stream().anyMatch(e -> e.text().contains("private")));
        SubmissionHistory.appendPreprint(home, room.notebook.collection(), id, thread.history().head(), 1,
                "STEERING", "\\\\server\\private");
        assertThrows(IOException.class, () -> thread.preview("继续。"));
    }

    @Test void malformedOrOverreachingSuggestionsNeverProduceAnEditorForm() throws Exception {
        for (var response : List.of("普通文字", PROPOSAL + "{}", "{\"reply\":\"...\",",
                "{\"reply\":\"a\",\"reply\":\"b\",\"draft\":\"摘要=x\"}",
                "{\"reply\":\"a\",\"draft\":\"摘要=x\",\"publish\":true}",
                "{\"reply\":\"a\",\"draft\":\"站点=正式站\"}", "{\"reply\":\"a\",\"draft\":\"本机账号=other\"}",
                "{\"reply\":\"a\",\"draft\":\"作者=Other, Person\"}", "{\"reply\":\"a\",\"draft\":\"日期=x\\n|y\"}",
                "{\"reply\":\"a\",\"draft\":\"摘要=x\\n摘要=y\"}")) {
            ask(response);
            assertEquals(response, thread.history().entries().getLast().text());
            assertNull(thread.draft());
        }
        assertFalse(Files.exists(room.profile.resolve("preprint-drafts")));
    }
}
