package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk.Publication;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.Sandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage.*;
import static org.junit.jupiter.api.Assertions.*;

class StudioZenodoRevisionRecoveryTest {
    private static final String RECORD = "GET /api/records/124";
    private static final String PDF = RECORD + "/files/main.pdf/content";
    @TempDir Path home;
    private final Sandbox server = new Sandbox();
    private String id;
    private Path profile;

    private Publication archive(Notebook book, int edition, String text) throws IOException {
        book.store().saveDraft(id, "\\section{Trees}\n" + text, PaperPdf.draft("Trees", text));
        String form = PreprintDesk.template(book, id, edition, home, profile)
                .replace("本机账号=", "本机账号=local").replace("英文题名=", "英文题名=Trees")
                .replace("摘要=", "摘要=Counting edges.").replace("AI 披露=", "AI 披露=Editing only.")
                .replace("日期=", "日期=2026-03-01").replace("许可=", "许可=cc-by-4.0")
                .replace("作者=", "作者=Test, Alice|Example Lab");
        assertTrue(PreprintDesk.save(book, id, edition, home, profile, form).startsWith("已保存"));
        return PreprintDesk.publication(book, id, edition, profile);
    }

    private PublicationJournal journal(int edition, Publication pub) throws IOException {
        return new PublicationJournal(profile.resolve("publications"), "local", SANDBOX, id, "v" + edition, pub.sha256());
    }

    private ZenodoClient.Receipt publish(int edition, Publication pub, ZenodoClient.Receipt prior) throws IOException {
        try (var client = server.apply(SANDBOX, "offline".toCharArray())) {
            var plan = client.prepare(id, "v" + edition, pub.pdf(), pub.metadata(), prior, () -> {});
            return journal(edition, pub).publish(client, plan,
                    new ZenodoClient.Review(pub.sha256(), "local", "checked", true),
                    ZenodoClient.Confirmation.PUBLIC_RELEASE);
        }
    }

    private enum Reply { NOT_VISIBLE, OLD_PDF, CURRENT_PDF }

    private void reopenAndCheck(Publication revision, Reply reply) throws IOException {
        int sent = server.requests.size();
        var book = new Notebook(home, profile);
        try (var credentials = new ZenodoCredentials(server)) {
            var old = new StudioZenodo.Selection(book, id, 1, home, profile, credentials).preview();
            assertTrue(old.verified());
            assertTrue(old.form().contains("本版 DOI 10.5072/zenodo.123"));
            var selection = new StudioZenodo.Selection(book, id, 2, home, profile, credentials);
            assertTrue(assertThrows(IOException.class, selection::preview).getMessage().contains("配置令牌"));
            credentials.apply(SANDBOX, "local", 0, ZenodoCredentialDialog.Choice.SAVE, "offline".toCharArray());
            var latest = new StudioZenodo.Selection(book, id, 3, home, profile, credentials);
            assertTrue(assertThrows(IOException.class, latest::preview).getMessage().contains("状态未确认"));

            String digest = revision.sha256().substring(0, 12);
            var duplicate = selection.preview();
            var denied = assertThrows(IOException.class, () -> duplicate.execute(duplicate.form() + "授权公开到沙盒 " + digest));
            assertTrue(denied.getMessage().contains("查询未确认"));
            var check = selection.preview();
            assertFalse(check.fresh() || check.verified());
            assertTrue(check.form().contains("编号 124") && check.form().contains("原版 DOI 10.5072/zenodo.123"));
            assertEquals(sent, server.requests.size());

            String answer = check.form() + "仅查询沙盒 " + digest;
            if (reply == Reply.CURRENT_PDF) {
                assertTrue(check.execute(answer).contains("本版 DOI 10.5072/zenodo.124"));
            } else {
                String message;
                if (reply == Reply.OLD_PDF) {
                    var stale = assertThrows(IOException.class, () -> check.execute(answer));
                    assertTrue(stale.getMessage().contains("公开 PDF 与本次发布版本不一致"));
                    message = check.failure(stale);
                } else {
                    message = check.execute(answer);
                }
                assertTrue(message.contains("发布结果待确认") && message.contains("编号 124"), message);
                assertFalse(message.contains("本版 DOI"), message);
            }
            assertThrows(IOException.class, () -> check.execute(answer));
            assertEquals(reply == Reply.NOT_VISIBLE ? List.of(RECORD) : List.of(RECORD, PDF),
                    server.requests.subList(sent, server.requests.size()));
        }
    }

    @Test void lostRevisionReplyAndRepeatedStaleDownloadsNeverRepublishOrReplaceTheParent() throws Exception {
        profile = home.resolve("player");
        var book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        var original = archive(book, 1, "Two vertices.");
        var parent = publish(1, original, null);
        var first = journal(1, original).history();
        assertEquals(VERIFIED, parent.stage());
        var revision = archive(book, 2, "Three vertices and two edges.");
        assertNotEquals(original.sha256(), revision.sha256());
        server.lost = true;
        assertThrows(IOException.class, () -> publish(2, revision, parent));
        var interrupted = journal(2, revision).history();
        assertEquals(PUBLISHING, interrupted.getLast().receipt().stage());
        assertEquals(124, interrupted.getLast().receipt().depositId());
        archive(book, 3, "Four vertices and three edges.");

        server.pending = true;
        reopenAndCheck(revision, Reply.NOT_VISIBLE);
        assertEquals(interrupted, journal(2, revision).history());
        server.pending = false;
        // Change only the in-memory fixture's download bytes. The record still advertises v2's checksum.
        var download = Sandbox.class.getDeclaredField("pdf");
        download.setAccessible(true);
        assertArrayEquals(Files.readAllBytes(revision.pdf()), (byte[]) download.get(server));
        download.set(server, Files.readAllBytes(original.pdf()));
        for (int i = 0; i < 2; i++) {
            reopenAndCheck(revision, Reply.OLD_PDF);
            assertEquals(interrupted, journal(2, revision).history());
        }
        download.set(server, Files.readAllBytes(revision.pdf()));
        reopenAndCheck(revision, Reply.CURRENT_PDF);
        int sent = server.requests.size();
        try (var credentials = new ZenodoCredentials(server)) {
            var reopened = new Notebook(home, profile);
            var verified = new StudioZenodo.Selection(reopened, id, 2, home, profile, credentials).preview();
            assertTrue(verified.verified());
            assertTrue(verified.form().contains("本版 DOI 10.5072/zenodo.124"));
            assertTrue(verified.form().contains("系列 DOI " + parent.conceptDoi()));
            assertThrows(IOException.class, () -> verified.execute(verified.form()));
        }
        assertEquals(sent, server.requests.size());
        assertEquals(first, journal(1, original).history());
        var repaired = journal(2, revision).history();
        assertEquals(interrupted.size() + 1, repaired.size());
        assertEquals(interrupted, repaired.subList(0, interrupted.size()));
        assertEquals(VERIFIED, repaired.getLast().receipt().stage());
        assertEquals(List.of("POST /api/deposit/depositions", "PUT /api/files/123/main.pdf",
                        "POST /api/deposit/depositions/123/actions/publish",
                        "POST /api/deposit/depositions/123/actions/newversion", "PUT /api/deposit/depositions/124",
                        "PUT /api/files/124/main.pdf", "POST /api/deposit/depositions/124/actions/publish"),
                server.requests.stream().filter(request -> !request.startsWith("GET ")).toList());
    }
}
