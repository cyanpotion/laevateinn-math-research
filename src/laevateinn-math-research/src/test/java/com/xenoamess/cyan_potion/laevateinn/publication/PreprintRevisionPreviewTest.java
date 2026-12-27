package com.xenoamess.cyan_potion.laevateinn.publication;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Receipt;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Review;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoCredentialFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static org.junit.jupiter.api.Assertions.*;

class PreprintRevisionPreviewTest {
    @TempDir Path home;

    @Test void cancellingANewVersionLeavesTheNextPreviewWithOnlyItsOwnPdfAndNoPublishedDoi() throws IOException {
        Path profile = home.resolve("player");
        Path logs = profile.resolve("publications");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        var first = archive(book, profile, id, 1, "Original");
        var journal = new PublicationJournal(logs, "local", SANDBOX, id, "v1", first.sha256());
        // Only v1 has a verified historical record. No connection or remote write is needed.
        journal.checkpoint(new Receipt(SANDBOX, id, "v1", first.sha256(), Stage.CREATING, 0, "", ""));
        journal.checkpoint(new Receipt(SANDBOX, id, "v1", first.sha256(), Stage.DRAFT, 71, "", ""));
        journal.checkpoint(new Receipt(SANDBOX, id, "v1", first.sha256(), Stage.VERIFIED, 71,
                "10.5072/zenodo.71", "10.5072/zenodo.70"));
        var history = journal.history();
        var prior = history.getLast().receipt();
        try (var client = ZenodoCredentialFixture.create(SANDBOX, "offline".toCharArray(), () -> fail("Unexpected request"))) {
            var second = archive(book, profile, id, 2, "Abandoned");
            var preview = client.prepare(id, "v2", second.pdf(), second.metadata(), prior, () -> {});
            var cancelled = new PublicationJournal(logs, "local", SANDBOX, id, "v2", second.sha256());
            var review = new Review(preview.sha256(), "local", "checked", true);
            assertThrows(IOException.class, () -> cancelled.publish(client, preview, review, null));
            assertTrue(cancelled.history().isEmpty());

            var revised = archive(book, profile, id, 3, "Revised");
            var reopened = new Notebook(home, profile);
            var current = PreprintDesk.publication(reopened, id, 3, profile);
            var next = client.prepare(id, "v3", current.pdf(), current.metadata(), prior, () -> {});
            assertEquals("Revised", current.metadata().title());
            assertArrayEquals(reopened.store().readPdf(id, 3, 32 * 1024 * 1024), Files.readAllBytes(current.pdf()));
            assertEquals(revised.sha256(), next.sha256());
            assertNotEquals(first.sha256(), next.sha256());
            assertNotEquals(preview.sha256(), next.sha256());
            assertThrows(IOException.class, () -> client.rememberDeposit(next, prior.depositId()));
            String report = PreprintDesk.report(reopened, id, 3, home, profile);
            assertTrue(report.contains(next.sha256()) && report.contains("未找到本版"), report);
            assertFalse(report.contains(prior.doi()) || report.contains(prior.conceptDoi()));
            assertTrue(PreprintDesk.report(reopened, id, 1, home, profile).contains(prior.doi()));
            assertEquals(history, journal.history());
        }
    }

    private PreprintDesk.Publication archive(Notebook book, Path profile, String id, int edition, String title)
            throws IOException {
        book.store().saveDraft(id, "\\section{" + title + "}", PaperPdf.draft(title, "Two vertices."));
        String form = PreprintDesk.template(book, id, edition, home, profile)
                .replace("本机账号=", "本机账号=local").replace("作者=", "作者=Test, Alice")
                .replace("英文题名=", "英文题名=" + title).replace("摘要=", "摘要=Two vertices.")
                .replace("AI 披露=", "AI 披露=Editing only.").replace("日期=", "日期=2026-03-01")
                .replace("许可=", "许可=cc-by-4.0");
        assertTrue(PreprintDesk.save(book, id, edition, home, profile, form).startsWith("已保存"));
        return PreprintDesk.publication(book, id, edition, profile);
    }
}
