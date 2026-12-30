package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.Sandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static org.junit.jupiter.api.Assertions.*;

/** A verified upload to the in-memory sandbox survives restart independently of journal decisions. */
final class SandboxCareerFlowTest {
    @Test void verifiedSandboxReceiptCannotEarnJournalOrShelfCredit(@TempDir Path home) throws IOException {
        Path profile = home.resolve("player");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.store().saveDraft(id, "\\section{Trees}\nTwo vertices.", PaperPdf.draft("Trees", "Two vertices."));
        var before = new Career(profile).refresh(book);
        String form = PreprintDesk.template(book, id, 1, home, profile)
                .replace("本机账号=", "本机账号=local").replace("英文题名=", "英文题名=Trees")
                .replace("摘要=", "摘要=Two vertices.").replace("AI 披露=", "AI 披露=Editing only.")
                .replace("日期=", "日期=2026-03-01").replace("许可=", "许可=cc-by-4.0")
                .replace("作者=", "作者=Test, Alice|Example Lab");
        assertTrue(PreprintDesk.save(book, id, 1, home, profile, form).startsWith("已保存"));
        var pub = PreprintDesk.publication(book, id, 1, profile);
        assertEquals(SANDBOX, pub.destination().site());
        var server = new Sandbox();
        try (var client = server.apply(SANDBOX, "offline".toCharArray())) {
            var journal = new PublicationJournal(profile.resolve("publications"), pub.destination().account(),
                    SANDBOX, id, "v1", pub.sha256());
            var plan = client.prepare(id, "v1", pub.pdf(), pub.metadata());
            var review = new ZenodoClient.Review(pub.sha256(), "local", "checked", true);
            var receipt = journal.publish(client, plan, review, ZenodoClient.Confirmation.PUBLIC_RELEASE);
            assertEquals(ZenodoClient.Stage.VERIFIED, receipt.stage());
            assertEquals("10.5072/zenodo.123", receipt.doi());
        }

        int sent = server.requests.size();
        var reopened = new Notebook(home, profile);
        try (var credentials = new ZenodoCredentials(server)) {
            var preview = new StudioZenodo.Selection(reopened, id, 1, home, profile, credentials).preview();
            assertTrue(preview.verified());
            assertTrue(preview.form().contains("10.5072/zenodo.123"));
        }
        assertEquals(sent, server.requests.size());
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
        var after = new Career(profile).refresh(reopened);
        assertEquals(before, after);
        assertTrue(after.accepted().isEmpty() && after.published().isEmpty() && after.zoneOne().isEmpty());
        assertEquals(Set.of(Career.Achievement.MANUAL_TOPIC, Career.Achievement.FIRST_PROJECT,
                Career.Achievement.FIRST_DRAFT), after.achievements());
        assertEquals(0, after.affection());
    }
}
