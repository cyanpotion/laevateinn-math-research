package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.window.LocalFilePicker;
import com.xenoamess.cyan_potion.laevateinn.window.PdfFilePicker;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.Sandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.ResearchSession.Screen.*;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.*;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Headless game canvas with desktop-only input. Only the in-memory fixture can publish. */
@Timeout(60)
class StudioPreprintEntryTest {
    private static final String ALIAS = "local-reviewer";
    private static final String TOKEN = "synthetic-private-value";
    @TempDir Path home;

    private ResearchSession room() throws IOException {
        var s = new ResearchSession(home, home.resolve("player"), false);
        s.nativeEditor();
        var book = s.notebook;
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.store().saveDraft(id, "\\section{Trees}\nTwo vertices.", PaperPdf.draft("Trees", "Two vertices."));
        for (String key : List.of("library", "book_0", "research_record")) press(s, key);
        assertEquals(RESEARCH, s.screen);
        return s;
    }

    private static void press(ResearchSession s, String id) {
        s.execute("press", JSON.createObjectNode().put("id", id));
    }

    private static void click(ResearchSession s, String id) throws InterruptedException {
        var button = s.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow(() -> new AssertionError(id));
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> press(s, id));
        assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", at));
        assertTrue(s.input("ui_click", at).path("ok").asBoolean(), id);
        settle(s);
    }

    private static void settle(ResearchSession s) throws InterruptedException {
        while (!s.progress.isEmpty() && !s.zenodoCredentials.showing()) {
            s.tick();
            Thread.sleep(5);
        }
        s.tick();
    }

    private static String template(ResearchSession s) throws IOException {
        return PreprintDesk.template(s.notebook, s.paper.id(), 1, s.installation(), s.profile);
    }

    private static void save(ResearchSession s, String input) throws IOException {
        assertTrue(PreprintDesk.save(s.notebook, s.paper.id(), 1, s.installation(), s.profile, input)
                .startsWith("已保存"));
    }

    @Test void firstVisitKeepsTheEditionAndSeparatesTheMaskedTokenFromTheDraft() throws Exception {
        try (var s = room()) {
            var paper = s.paper;
            click(s, "preprint_open");
            assertEquals(REPORT, s.screen);
            assertTrue(s.preprintOpen());
            assertTrue(s.message.contains("填写信息"), s.message);
            assertFalse(s.form.showing());
            byte[] masked = s.screenshot();
            click(s, "preprint_ask");
            assertTrue(s.form.showing());
            click(s, "form_cancel");
            assertTrue(s.preprintControls());
            assertFalse(Files.exists(s.profile.resolve("preprint-drafts")));
            click(s, "preprint_edit");
            s.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            s.chatText(template(s).replace("本机账号=", "本机账号=" + ALIAS));
            click(s, "form_confirm");
            assertFalse(s.form.showing());
            assertFalse(s.zenodoCredentials.showing(), "Saving a private draft needs no credential");
            click(s, "zenodo_publish");
            assertTrue(s.zenodoCredentials.showing(), s.message);
            s.chatText(TOKEN);
            assertArrayEquals(masked, s.screenshot());
            assertTrue(s.state().path("controls").valueStream().allMatch(c -> c.path("id").asText().startsWith("secret_")));
            click(s, "secret_save");
            assertSame(paper, s.paper);
            assertEquals(1, s.edition);
            assertTrue(s.preprintControls());
            assertTrue(s.message.contains("发布核对"), s.message);
            assertTrue(s.zenodoCredentials.revision(SANDBOX, ALIAS) > 0);
            assertEquals(0, s.zenodoCredentials.revision(PRODUCTION, ALIAS));
            assertFalse((s.report + s.message + s.state()).contains(ALIAS));
            assertFalse((s.report + s.message + s.state() + template(s)).contains(TOKEN));
            assertFalse(Files.exists(s.profile.resolve("publications")));
            click(s, "zenodo_publish");
            assertFalse(s.formOpen());
            assertTrue(s.message.contains("公开元数据待补充"), s.message);
            click(s, "report_close");
            assertEquals(RESEARCH, s.screen);
        }
    }

    @Test void nativeDraftPreviewCanBeCancelledOrExportedWithoutAnAccountOrAnyPublication() throws Exception {
        try (var s = room()) {
            var choices = new ArrayDeque<PdfFilePicker.FilesReply>();
            s.fileChooser = (kind, reply) -> {
                assertEquals(LocalFilePicker.Kind.SAVE_ZIP, kind);
                assertFalse(s.form.showing());
                choices.add(reply);
            };
            click(s, "preprint_open");
            click(s, "preprint_export");
            assertTrue(s.form.showing(), s.message);
            click(s, "form_cancel");
            assertFalse(s.form.showing());
            assertTrue(choices.isEmpty());
            click(s, "preprint_export");
            s.chatText("edited");
            click(s, "form_confirm");
            assertTrue(choices.isEmpty());
            assertTrue(s.message.contains("未导出"), s.message);
            Path target = home.resolve("draft.zip");
            click(s, "preprint_export");
            click(s, "form_confirm");
            choices.remove().complete(List.of(), "");
            settle(s);
            assertFalse(s.form.showing());
            assertTrue(s.message.contains("尚未导出"), s.message);
            assertFalse(Files.exists(target));
            click(s, "preprint_export");
            click(s, "form_confirm");
            choices.remove().complete(List.of(target), "");
            s.tick();
            settle(s);
            assertTrue(Files.isRegularFile(target), s.message);
            assertTrue(s.message.contains("未上传或发布"), s.message);
            assertFalse(s.zenodoCredentials.showing());
            assertFalse(Files.exists(s.profile.resolve("publications")));
            assertFalse(Files.exists(s.profile.resolve("preprint-drafts")));
            assertFalse(s.state().toString().contains(target.toString()));
        }
    }

    @Test void customDraftEditorKeepsTheOriginalPreviewAndPathContract() throws Exception {
        try (var s = room()) {
            click(s, "preprint_open");
            var target = home.resolve("custom.zip");
            var prompts = new ArrayDeque<Consumer<String>>();
            s.editor = (title, details, accept) -> {
                assertTrue(details.startsWith("\n"));
                assertTrue(details.contains("main.pdf  SHA-256"));
                prompts.add(path -> accept.accept(path + details));
            };
            s.fileChooser = (kind, reply) -> fail("Custom editor supplies the path");
            click(s, "preprint_export");
            prompts.remove().accept(target.toString());
            settle(s);
            assertTrue(Files.isRegularFile(target), s.message);
        }
    }

    @Test void assistantStartsWithMissingDetailsAndCancellationNeverGrantsConsent() throws Exception {
        try (var s = room()) {
            for (String key : List.of("assistants", "help_next", "help_next", "helper_preprints")) press(s, key);
            settle(s);
            click(s, "zenodo_publish");
            assertTrue(s.form.showing());
            click(s, "form_confirm");
            assertFalse(s.formOpen());
            assertTrue(s.message.contains("填写信息"));
            save(s, template(s).replace("站点=沙盒", "站点=正式站").replace("本机账号=", "本机账号=" + ALIAS));
            s.zenodoCredentials.apply(SANDBOX, ALIAS, 0, ZenodoCredentialDialog.Choice.SAVE, "local".toCharArray());
            click(s, "zenodo_publish");
            assertTrue(s.zenodoCredentials.showing());
            s.chatText(TOKEN);
            click(s, "secret_cancel");
            assertEquals(0, s.zenodoCredentials.revision(PRODUCTION, ALIAS));
            assertTrue(s.message.contains("已取消"), s.message);
            assertTrue(s.preprintControls());
            assertFalse(Files.exists(s.profile.resolve("publications")));
            press(s, "report_close");
            assertEquals(ASSISTANTS, s.screen);
        }
    }

    @Test void anotherWindowChangingTheTargetInvalidatesThePasswordPrompt() throws Exception {
        try (var s = room()) {
            save(s, template(s).replace("本机账号=", "本机账号=" + ALIAS));
            click(s, "preprint_open");
            assertFalse(s.zenodoCredentials.showing(), "Opening a draft needs no credential");
            click(s, "zenodo_credentials");
            assertTrue(s.zenodoCredentials.showing());
            save(s, template(s).replace("站点=沙盒", "站点=正式站"));
            s.chatText(TOKEN);
            click(s, "secret_save");
            for (var site : ZenodoClient.Site.values()) assertEquals(0, s.zenodoCredentials.revision(site, ALIAS));
            assertTrue(s.preprintControls());
            assertFalse(Files.exists(s.profile.resolve("publications")));
        }
    }

    @Test void verifiedRecordStillOpensOfflineWithoutAKey() throws Exception {
        try (var s = room()) {
            save(s, template(s).replace("本机账号=", "本机账号=" + ALIAS).replace("英文题名=", "英文题名=Trees")
                    .replace("摘要=", "摘要=Two vertices.").replace("AI 披露=", "AI 披露=Editing only.")
                    .replace("日期=", "日期=2026-03-01").replace("许可=", "许可=cc-by-4.0")
                    .replace("作者=", "作者=Test, Alice|Example Lab"));
            String id = s.paper.id();
            var pub = PreprintDesk.publication(s.notebook, id, 1, s.profile);
            var journal = new PublicationJournal(s.profile.resolve("publications"), ALIAS, SANDBOX, id, "v1", pub.sha256());
            var offline = new Sandbox();
            try (var client = offline.apply(SANDBOX, TOKEN.toCharArray())) {
                var plan = client.prepare(id, "v1", pub.pdf(), pub.metadata());
                var review = new ZenodoClient.Review(pub.sha256(), "local", "checked", true);
                journal.publish(client, plan, review, ZenodoClient.Confirmation.PUBLIC_RELEASE, journal.history());
            }
            var history = journal.history();
            click(s, "preprint_open");
            assertTrue(s.preprintControls());
            assertTrue(s.report.contains("版本 DOI 10.5072/zenodo.123"), s.report);
            click(s, "zenodo_publish");
            assertTrue(s.form.showing(), s.message);
            assertFalse(s.zenodoCredentials.showing());
            click(s, "form_cancel");
            assertEquals(history, journal.history());
            assertEquals(0, s.zenodoCredentials.revision(SANDBOX, ALIAS));
        }
    }
}
