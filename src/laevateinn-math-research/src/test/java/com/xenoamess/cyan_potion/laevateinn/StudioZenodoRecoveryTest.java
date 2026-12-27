package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.Sandbox;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static org.junit.jupiter.api.Assertions.*;

class StudioZenodoRecoveryTest {
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private String id;
    private PreprintDesk.Publication pub;
    private PublicationJournal journal;
    private final Sandbox server = new Sandbox();

    @BeforeEach void prepare() throws IOException {
        profile = home.resolve("player");
        book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.store().saveDraft(id, "\\section{Trees}\nTwo vertices.", PaperPdf.draft("Trees", "Two vertices."));
        String form = PreprintDesk.template(book, id, 1, home, profile)
                .replace("本机账号=", "本机账号=local").replace("英文题名=", "英文题名=Trees")
                .replace("摘要=", "摘要=Two vertices.").replace("AI 披露=", "AI 披露=Editing only.")
                .replace("日期=", "日期=2026-03-01").replace("许可=", "许可=cc-by-4.0")
                .replace("作者=", "作者=Test, Alice|Example Lab");
        assertTrue(PreprintDesk.save(book, id, 1, home, profile, form).startsWith("已保存"));
        pub = PreprintDesk.publication(book, id, 1, profile);
        journal = new PublicationJournal(profile.resolve("publications"), "local", SANDBOX, id, "v1", pub.sha256());
    }

    private Path log() throws IOException {
        try (var files = Files.list(profile.resolve("publications"))) {
            return files.findFirst().orElseThrow();
        }
    }

    private void publish() throws IOException {
        try (var client = server.apply(SANDBOX, "offline".toCharArray())) {
            var plan = client.prepare(id, "v1", pub.pdf(), pub.metadata());
            var review = new ZenodoClient.Review(pub.sha256(), "local", "checked", true);
            journal.publish(client, plan, review, ZenodoClient.Confirmation.PUBLIC_RELEASE, journal.history());
        }
    }

    @Test void restoredDenialCannotAuthorizeRetryOrKeepAStaleReadConfirmation() throws IOException {
        // First creation explicitly denied. A later publication lost its response.
        server.forbidden = "POST /api/deposit/depositions";
        assertThrows(IOException.class, this::publish);
        assertEquals(PublicationJournal.Recovery.CONFIRM_NEW, journal.recovery());
        server.forbidden = null;
        server.lost = true;
        assertThrows(IOException.class, this::publish);
        assertEquals(PublicationJournal.Recovery.CHECK_PUBLICATION, journal.recovery());
        try (var credentials = new ZenodoCredentials(server)) {
            credentials.apply(SANDBOX, "local", 0, ZenodoCredentialDialog.Choice.SAVE, "offline".toCharArray());
            var selection = new StudioZenodo.Selection(book, id, 1, home, profile, credentials);
            var preview = selection.preview();
            int sent = server.requests.size();
            Path file = log();
            var rows = Files.readAllLines(file);
            // A different history can end with the same PUBLISHING receipt.
            Files.write(file, rows.subList(2, rows.size()));
            var failure = assertThrows(IOException.class, () ->
                    preview.execute(preview.form() + "仅查询沙盒 " + pub.sha256().substring(0, 12)));
            assertEquals(sent, server.requests.size());
            // Restoring just the old denial must not tell the user to retry this uncertain release.
            Files.write(file, rows.subList(0, 2));
            String message = preview.failure(failure);
            assertTrue(message.contains("勿重复"), message);
            assertFalse(message.contains("拒绝创建") || message.contains("重新授权"), message);
        }
    }

    @Test void restoringAnotherDepositWhileOpeningTheClientCannotRedirectTheConfirmedQuery() throws IOException {
        server.lost = true;
        assertThrows(IOException.class, this::publish);
        assertEquals(PublicationJournal.Recovery.CHECK_PUBLICATION, journal.recovery());
        server.requests.clear();
        Path file = log();
        String backup = Files.readString(file);
        Files.writeString(file, backup.replace("\"depositId\":123", "\"depositId\":124"));
        try (var credentials = new ZenodoCredentials((site, token) -> {
            // Restore the original log after consent, before the journal selects the ID for its lookup.
            assertDoesNotThrow(() -> Files.writeString(file, backup));
            return server.apply(site, token);
        })) {
            credentials.apply(SANDBOX, "local", 0, ZenodoCredentialDialog.Choice.SAVE, "offline".toCharArray());
            var selection = new StudioZenodo.Selection(book, id, 1, home, profile, credentials);
            var preview = selection.preview();
            assertTrue(preview.form().contains("编号 124"));
            String consent = "仅查询沙盒 " + pub.sha256().substring(0, 12);
            assertThrows(IOException.class, () -> preview.execute(preview.form() + consent));
            assertTrue(server.requests.isEmpty(), server.requests.toString());
            assertEquals(backup, Files.readString(file));

            var current = selection.preview();
            assertTrue(current.form().contains("编号 123"));
            assertTrue(current.execute(current.form() + consent).contains("本版 DOI 10.5072/zenodo.123"));
            assertEquals(List.of("GET /api/records/123", "GET /api/records/123/files/main.pdf/content"), server.requests);
        }
    }

    @Test void verifiedWindowRechecksHistoryAndSiteWithoutNeedingACredential() throws IOException {
        publish();
        server.requests.clear();
        try (var credentials = new ZenodoCredentials(server)) {
            var selection = new StudioZenodo.Selection(book, id, 1, home, profile, credentials);
            // Use an invalid operation throughout, so even a regression cannot reach the desktop.
            var current = selection.preview();
            assertTrue(current.verified());
            String input = current.form() + "无操作";
            assertEquals("未选择操作。", current.openRecord(input));
            var restored = selection.preview();
            Path file = log();
            var rows = Files.readAllLines(file);
            Files.write(file, rows.subList(0, rows.size() - 1));
            assertThrows(IOException.class, () -> restored.openRecord(input));
            Files.write(file, rows);
            var switched = selection.preview();
            String changed = PreprintDesk.template(book, id, 1, home, profile).replace("站点=沙盒", "站点=正式站");
            assertTrue(PreprintDesk.save(book, id, 1, home, profile, changed).startsWith("已保存"));
            assertThrows(IOException.class, () -> switched.openRecord(input));
            assertTrue(server.requests.isEmpty());
        }
    }
}
