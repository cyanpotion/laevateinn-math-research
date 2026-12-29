package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoVersionTest.Sandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipInputStream;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.SANDBOX;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** In-memory HTTP and synthetic review evidence. Each restart opens the real local shelf without a window. */
final class StudioPreprintRecoveryJourneyTest {
    private static final Path RULES_HOME = Files.isDirectory(Path.of("math_research_public"))
            ? Path.of(".") : Path.of("src/laevateinn-math-research");
    private static final String STATEMENT = "A tree on two vertices has one edge.";
    private final Sandbox server = new Sandbox();
    @TempDir Path home;

    @Test @Timeout(180)
    void lostPublicationReplyIsRecoveredOnceAndRemainsVisibleFromTheShelf() throws Exception {
        Path profile = home.resolve("player");
        Path selected = Files.writeString(home.resolve("trees.csv"), "vertices,edges\n2,1\n");
        Files.writeString(home.resolve("unselected.csv"), "private notes");
        String id, digest, authorization;
        try (var room = new ResearchSession(home, profile, false); var vault = new ZenodoCredentials(server)) {
            var book = room.notebook;
            id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable", 10).id();
            book.store().saveDraft(id, "\\section{Trees}\n" + STATEMENT, PaperPdf.draft("Trees", STATEMENT));
            String form = StudioAssistantActions.template("preprints", book, id, 1, RULES_HOME, profile)
                    .replace("本机账号=", "本机账号=local").replace("英文题名=", "英文题名=Trees")
                    .replace("摘要=", "摘要=Two vertices.").replace("AI 披露=", "AI 披露=Editing only.")
                    .replace("日期=", "日期=2026-03-01").replace("许可=", "许可=cc-by-4.0")
                    .replace("作者=", "作者=Test, Alice|Example Lab");
            assertTrue(StudioAssistantActions.save("preprints", book, id, 1, RULES_HOME, profile, form)
                    .startsWith("已保存"));
            digest = PreprintDesk.publication(book, id, 1, profile).sha256();
            prepareReview(book, id, digest);
            configure(vault);
            var preview = new StudioZenodo.Selection(book, id, 1, RULES_HOME, profile, vault,
                    (notebook, paper, event) -> assertEquals(event,
                            notebook.run(paper).orElseThrow().history().getLast())).preview(List.of(selected));
            assertTrue(preview.fresh());
            assertTrue(preview.form().contains("data/trees.csv"));
            assertFalse(preview.form().contains("unselected.csv") || preview.form().contains(home.toString()));
            authorization = preview.form().replace("本版原句=", "本版原句=" + STATEMENT)
                    .replace("本人核查过程=", "本人核查过程=Connectivity forces the only possible pair to be adjacent.")
                    + "授权公开到沙盒 " + digest.substring(0, 12);
            server.lost = true; // The server commits the publication, then drops its acknowledgement.
            var failure = assertThrows(IOException.class, () -> preview.execute(authorization));
            assertTrue(preview.failure(failure).contains("发布结果待确认"));
        }
        var journal = new PublicationJournal(profile.resolve("publications"), "local", SANDBOX, id, "v1", digest);
        var interrupted = journal.history();
        assertEquals(Stage.PUBLISHING, interrupted.getLast().receipt().stage());
        assertEquals(123, interrupted.getLast().receipt().depositId());
        var supplement = interrupted.getLast().supplementSha256();
        byte[] cached = ProfileFiles.publicationZip(profile, supplement);
        assertEquals(supplement, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cached)));
        assertTrue(authorization.contains(supplement));
        try (var zip = new ZipInputStream(new ByteArrayInputStream(cached))) {
            boolean found = false;
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (!entry.getName().startsWith("data/")) continue;
                assertEquals("data/trees.csv", entry.getName());
                assertFalse(found);
                found = true;
                assertArrayEquals(Files.readAllBytes(selected), zip.readAllBytes());
            }
            assertTrue(found);
        }
        Files.delete(selected); // Recovery after restart must use only the original, approved ZIP.
        int sent = server.requests.size();
        String doi;
        try (var room = new ResearchSession(home, profile, false); var vault = new ZenodoCredentials(server)) {
            openFromShelf(room, id);
            assertTrue(room.report.contains("发布结果未知") && room.report.contains("编号 123")
                    && room.report.contains("勿重新发布"), room.report);
            assertFalse(room.report.contains("10.5072/zenodo."));
            var selection = new StudioZenodo.Selection(room.notebook, id, room.edition, RULES_HOME, profile, vault);
            assertThrows(IOException.class, selection::preview);
            configure(vault);
            var recovery = selection.preview();
            assertTrue(recovery.caption().contains("只读恢复"));
            assertTrue(recovery.form().contains(supplement));
            assertThrows(IOException.class, () -> recovery.execute(authorization));
            assertEquals(sent, server.requests.size());

            String consent = "仅查询沙盒 " + digest.substring(0, 12);
            server.pending = true;
            var early = selection.preview();
            assertTrue(early.execute(early.form() + consent).contains("发布结果待确认"));
            assertEquals(interrupted, journal.history());
            server.pending = false;
            var retry = selection.preview();
            String confirmed = retry.execute(retry.form() + consent);
            var receipt = journal.history().getLast().receipt();
            assertEquals(Stage.VERIFIED, receipt.stage());
            assertTrue(journal.history().stream().allMatch(row -> row.supplementSha256().equals(supplement)));
            doi = receipt.doi();
            assertEquals("10.5072/zenodo.123", doi);
            assertTrue(confirmed.contains("本版 DOI " + doi), confirmed);
            assertThrows(IOException.class, () -> retry.execute(retry.form() + consent));
        }
        try (var room = new ResearchSession(home, profile, false); var vault = new ZenodoCredentials(server)) {
            openFromShelf(room, id);
            assertTrue(room.report.contains("版本 DOI " + doi), room.report);
            assertTrue(room.report.contains("系列 DOI 10.5072/zenodo.122"));
            var saved = new StudioZenodo.Selection(room.notebook, id, room.edition, RULES_HOME, profile, vault).preview();
            assertTrue(saved.verified());
            assertTrue(saved.form().contains("本版 DOI " + doi));
            assertThrows(IOException.class, () -> saved.execute(authorization));
        }
        assertEquals(List.of("GET /api/records/123", "GET /api/records/123", "GET /api/records/123/files/main.pdf/content",
                        "GET /api/records/123/files/research.zip/content"),
                server.requests.subList(sent, server.requests.size()));
        assertEquals(List.of("POST /api/deposit/depositions", "PUT /api/files/123/main.pdf",
                        "PUT /api/files/123/research.zip", "POST /api/deposit/depositions/123/actions/publish"),
                server.requests.stream().filter(action -> !action.startsWith("GET ")).toList());
    }

    private static void configure(ZenodoCredentials vault) throws IOException {
        vault.apply(SANDBOX, "local", 0, ZenodoCredentialDialog.Choice.SAVE, "mock-only".toCharArray());
    }

    private static void openFromShelf(ResearchSession room, String id) throws InterruptedException {
        for (String key : List.of("library", "book_0", "research_record", "assistants", "help_next", "help_next",
                "helper_preprints")) {
            room.execute("press", JSON.createObjectNode().put("id", key));
        }
        while (!room.progress.isEmpty()) {
            room.tick();
            Thread.sleep(10);
        }
        assertEquals(id, room.paper.id());
        assertEquals(1, room.edition);
        assertTrue(room.preprintControls(), room.message);
    }

    // Supply the local audit boundary used by the desktop preview, without a model or a TeX installation.
    private static void prepareReview(Notebook book, String id, String digest) throws IOException {
        var run = book.run(id).orElseThrow();
        while (run.step() < 6) {
            for (int i = 0; i < run.limit(); i++) {
                run = run.dispatch("draft", "rules");
                run = run.finish(run.pending().id(), StepReport.unverified("draft", "待核"));
            }
            run = LegacySkip.skip(run);
        }
        String revision = LessonBook.revision(book.store(), id);
        String rules = new RuleLoader(RULES_HOME.resolve("math_research_public"))
                .snapshot(6, RuleLoader.Role.COORDINATOR).digest();
        var sent = run.dispatch(revision, rules);
        var receipts = StepReport.required(6).stream().map(check -> check == StepReport.Check.FINAL_FILES
                ? new StepReport.Receipt(check, revision, "reference-files", "sha256:" + digest)
                : new StepReport.Receipt(check, revision, "synthetic-" + check, "location-" + check)).toList();
        String done = "本版全篇参考文献及引用均已核验完成，无遗留问题。";
        book.saveRun(id, sent.finish(sent.pending().id(), new StepReport(revision, done,
                StepReport.Meaning.COMPLETE, done, List.of(), receipts)));
    }
}
