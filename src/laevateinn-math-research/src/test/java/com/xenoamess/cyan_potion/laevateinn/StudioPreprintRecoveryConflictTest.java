package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Log;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.Sandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.PRODUCTION;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Reopen a newer preprint conversation alongside an older player backup. All HTTP is in memory. */
@Timeout(120)
class StudioPreprintRecoveryConflictTest {
    @TempDir Path home;
    private final Sandbox server = new Sandbox();

    private ResearchSession room() throws IOException {
        return new ResearchSession(home, home.resolve("player"), false, null, new ZenodoCredentials(server));
    }

    private static void signIn(ResearchSession s) throws IOException {
        s.zenodoCredentials.apply(SANDBOX, "local", 0, ZenodoCredentialDialog.Choice.SAVE, "mock".toCharArray());
    }

    private static void open(ResearchSession s, boolean assistant) throws Exception {
        s.nativeEditor();
        for (String id : List.of("library", "book_0", "research_record"))
            s.execute("press", JSON.createObjectNode().put("id", id));
        if (assistant) {
            for (String id : List.of("assistants", "help_next", "help_next", "helper_preprints"))
                s.execute("press", JSON.createObjectNode().put("id", id));
        } else StudioPreprintEntry.open(s);
        settle(s);
    }

    private static void settle(ResearchSession s) throws InterruptedException {
        while (!s.progress.isEmpty() && !s.zenodoCredentials.showing()) {
            Thread.sleep(5);
            s.tick();
        }
    }

    private static Entry entry(String kind, String text) {
        return new Entry(UUID.randomUUID(), Instant.now(), 1, kind, text);
    }

    @Test void onlyTheSameEditionAndSiteCanContradictANewRelease() {
        String observed = "本次操作未完成。Zenodo 正式站 · 已有草稿，尚未确认公开。";
        var denied = new Log(home, List.of(entry("PLAYER", observed), entry("CODEX", observed),
                entry("APPROVED", "作者已核对材料并授权本次公开到 Zenodo 正式站。"),
                entry("RESULT", "本次操作未完成。Zenodo 正式站 · 创建草稿被拒。")));
        assertFalse(StudioPreprintThread.hasRecord(denied, 1, PRODUCTION));
        for (var record : List.of(entry("RESULT", observed),
                entry("PUBLISH", "正在只读核对 Zenodo 正式站 的原记录，不上传或发布。"))) {
            var history = new Log(home, List.of(record));
            assertTrue(StudioPreprintThread.hasRecord(history, 1, PRODUCTION));
            assertFalse(StudioPreprintThread.hasRecord(history, 2, PRODUCTION));
            assertFalse(StudioPreprintThread.hasRecord(history, 1, SANDBOX));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void aMissingJournalOrAnEarlierDenialCannotRestartAnObservedRelease(boolean denial) throws Exception {
        Path file;
        byte[] rejected;
        try (var s = room()) {
            var book = s.notebook;
            String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
            book.store().saveDraft(id, "Two vertices.", PaperPdf.draft("Trees", "Two vertices."));
            var form = PreprintDesk.template(book, id, 1, home, s.profile)
                    .replace("本机账号=", "本机账号=local").replace("英文题名=", "英文题名=Trees")
                    .replace("摘要=", "摘要=Two vertices.").replace("AI 披露=", "AI 披露=Editing only.")
                    .replace("日期=", "日期=2026-03-01").replace("许可=", "许可=cc-by-4.0")
                    .replace("作者=", "作者=Test, Alice|Example Lab");
            assertTrue(PreprintDesk.save(book, id, 1, home, s.profile, form).startsWith("已保存"));
            var pub = PreprintDesk.publication(book, id, 1, s.profile);
            Path directory = s.profile.resolve("publications");
            var journal = new PublicationJournal(directory, "local", SANDBOX, id, "v1", pub.sha256());
            try (var client = server.apply(SANDBOX, "mock".toCharArray())) {
                var plan = client.prepare(id, "v1", pub.pdf(), pub.metadata());
                var review = new ZenodoClient.Review(pub.sha256(), "local", "checked", true);
                server.forbidden = "POST /api/deposit/depositions";
                assertThrows(IOException.class, () -> journal.publish(client, plan, review,
                        ZenodoClient.Confirmation.PUBLIC_RELEASE));
                try (var files = Files.list(directory)) { file = files.findFirst().orElseThrow(); }
                rejected = Files.readAllBytes(file);
            }
            server.forbidden = null;
            server.lost = true;
            try (var client = server.apply(SANDBOX, "mock".toCharArray())) {
                var plan = client.prepare(id, "v1", pub.pdf(), pub.metadata());
                var review = new ZenodoClient.Review(pub.sha256(), "local", "checked", true);
                assertThrows(IOException.class, () -> journal.publish(client, plan, review,
                        ZenodoClient.Confirmation.PUBLIC_RELEASE, journal.history()));
            }
            assertEquals(PublicationJournal.Recovery.CHECK_PUBLICATION, journal.recovery());
            signIn(s);
            server.pending = denial;
            var selection = new StudioZenodo.Selection(book, id, 1, home, s.profile, s.zenodoCredentials);
            var preview = selection.preview();
            var result = new StudioZenodo.Conversation(selection, home).execute(preview,
                    preview.form() + "仅查询沙盒 " + pub.sha256().substring(0, 12));
            assertTrue(result.contains(denial ? "发布结果待确认" : "10.5072/zenodo.123"), result);
            var log = SubmissionHistory.readPreprints(home, book.collection(), id);
            assertEquals("RESULT", log.entries().getLast().kind());
            for (var record : log.entries())
                assertTrue(StudioPreprintThread.hasRecord(new Log(log.directory(), List.of(record)), 1, SANDBOX));
            SubmissionHistory.appendPreprint(home, book.collection(), id, log.head(), 1, "PLAYER", "请继续核对。");
        }
        var sent = List.copyOf(server.requests);
        byte[] original = Files.readAllBytes(file);
        if (denial) Files.write(file, rejected);
        else Files.delete(file);
        try (var s = room()) {
            if (denial) signIn(s);
            open(s, denial);
            assertFalse(s.zenodoCredentials.showing(), s.message);
            StudioPreprintEntry.publish(s);
            settle(s);
            assertTrue(s.message.contains("勿重复提交"), s.message);
            assertFalse(s.formOpen());
            assertEquals(sent, server.requests);
            Files.write(file, original);
            if (!denial) signIn(s);
            StudioPreprintEntry.publish(s);
            settle(s);
            assertTrue(s.form.showing(), s.message);
            assertEquals(sent, server.requests);
        }
    }
}
