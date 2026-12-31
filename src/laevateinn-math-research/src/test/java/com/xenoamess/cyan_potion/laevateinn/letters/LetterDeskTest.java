package com.xenoamess.cyan_potion.laevateinn.letters;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LetterDeskTest {
    private static final Path GAME = Path.of(".");
    @TempDir Path root;

    @Test void aCurrentLocalPlanPrefillsANewLetterWithoutSavingOrReplacingPrivateText() throws IOException {
        Path profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.saveDraft(id, "Counting leaves", "A finite tree.");
        var ledger = new SubmissionLedger(profile);
        var plan = new SubmissionLedger.Registration(UUID.randomUUID(), id, "Tree Letters", "Short Note");
        ledger.open(plan, new SubmissionLedger.Event(UUID.randomUUID(), SubmissionLedger.Type.PLANNED, null,
                new SubmissionLedger.Delivery(1, "Private-number", ""), null, null, null));
        var before = ledger.timelines();
        String form = LetterDesk.template(book, id, 1, GAME, profile);
        assertTrue(form.contains("Dear Editors of Tree Letters,"));
        assertTrue(form.contains("“Counting leaves” for publication as Short Note."));
        assertTrue(form.contains("[Author to sign personally]"));
        assertFalse(form.contains("Private-number"));
        assertFalse(LetterDesk.report(book, id, 1, GAME, profile).contains("Tree Letters"));
        assertTrue(LetterDesk.saved(book, id, 1, GAME, profile).isEmpty());
        assertFalse(Files.exists(profile.resolve("letters")));
        assertEquals(before, ledger.timelines());

        ledger.record(plan.id(), SubmissionLedger.Event.decision(UUID.randomUUID(), SubmissionLedger.Type.CANCELLED,
                null, null));
        assertThrows(IOException.class, () -> LetterDesk.save(book, id, 1, GAME, profile, form));
        String replacement = LetterDesk.template(book, id, 1, GAME, profile);
        assertTrue(replacement.contains("[Target journal]") && replacement.contains("[Article type]"));
        LetterDesk.save(book, id, 1, GAME, profile, replacement.replace("[Target journal]", "Author's choice"));
        var changed = new SubmissionLedger.Registration(UUID.randomUUID(), id, "New Review", "Article");
        ledger.open(changed, new SubmissionLedger.Event(UUID.randomUUID(), SubmissionLedger.Type.PLANNED, null,
                new SubmissionLedger.Delivery(1, "", ""), null, null, null));
        var reopened = new Notebook(root, profile);
        String saved = LetterDesk.template(reopened, id, 1, GAME, profile);
        assertTrue(saved.contains("Author's choice") && !saved.contains("New Review"));
        reopened.saveDraft(id, "Revised result", "A finite graph.");
        String fresh = LetterDesk.template(reopened, id, 2, GAME, profile);
        assertTrue(fresh.contains("Revised result") && fresh.contains("[Target journal]"));
        assertFalse(fresh.contains("Author's choice") || fresh.contains("New Review"));
    }

    @Test void openingDoesNotCreateLettersAndNoDraftIsNotAnEdition() throws IOException {
        Path profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("A", "Question").id(), "stable").id();
        for (int version : new int[]{0, 1}) {
            assertTrue(LetterDesk.report(book, id, version, GAME, profile).contains("先保存"));
            assertThrows(IOException.class, () -> LetterDesk.template(book, id, version, GAME, profile));
            assertThrows(IOException.class, () -> LetterDesk.saved(book, id, version, GAME, profile));
        }
        assertFalse(Files.exists(profile.resolve("letters")));
    }

    @Test void usesOnlyTheSelectedEditionAndProtectsPrivateText() throws Exception {
        Path profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("池中题名", "First question").id(), "stable").id();
        book.saveDraft(id, "Counting trees & leaves", "First body.");
        var paper = book.saveDraft(id, "The second title", "Second body.");
        String selected = LetterDesk.template(book, id, 1, GAME, profile);
        assertTrue(selected.contains("Counting trees & leaves"));
        assertFalse(selected.contains("池中题名"));
        assertFalse(selected.contains("Second body"));
        assertFalse(selected.contains("The second title"));
        assertFalse(selected.contains("no conflicts"));
        assertTrue(LetterDesk.saved(book, id, 1, GAME, profile).isEmpty());
        assertFalse(Files.exists(profile.resolve("letters")));
        var state = book.run(id);
        Path log = paper.directory().resolve(".git/logs/HEAD");
        String history = Files.readString(log);
        String marker = "PrivateAuthor@example.invalid";
        String first = selected.replace("[Target journal]", "Synthetic Journal")
                .replace("[Author to sign personally]", marker);
        String report = LetterDesk.save(book, id, 1, GAME, profile, first);
        assertTrue(report.contains("已保存本地草稿"));
        assertTrue(report.contains("未投稿"));
        assertTrue(report.contains("本次读取投稿规范"));
        assertTrue(report.contains("未找到明确说明"));
        assertTrue(report.contains("实质贡献与定理前提"));
        assertFalse(report.contains("目标期刊"));
        assertFalse(report.contains(marker));
        assertFalse(report.contains("Synthetic Journal"));
        assertFalse(report.contains("Counting trees"));
        assertFalse(report.contains(root.toString()));
        var restored = new Notebook(root, profile);
        assertEquals(report, LetterDesk.report(restored, id, 1, GAME, profile));
        var letter = LetterDesk.saved(restored, id, 1, GAME, profile).orElseThrow();
        assertEquals(1, letter.edition());
        assertTrue(letter.text().equals(first.substring(first.indexOf('\n') + 1)));
        assertTrue(letter.text().contains(marker));
        assertTrue(letter.binding().matches("[0-9a-f]{64}"));
        assertTrue(LetterDesk.template(restored, id, 1, GAME, profile).endsWith(letter.binding() + "\n" + letter.text()));
        assertFalse(letter.toString().contains(marker));
        assertFalse(letter.toString().contains(letter.binding()));
        assertTrue(LetterDesk.saved(restored, id, 2, GAME, profile).isEmpty());
        assertTrue(LetterDesk.saved(restored, id, 1, GAME, root.resolve("other")).isEmpty());
        assertFalse(LetterDesk.template(restored, id, 2, GAME, profile).contains(marker));
        assertFalse(LetterDesk.template(restored, id, 1, GAME, root.resolve("other")).contains(marker));
        assertEquals(state, restored.run(id));
        assertEquals(history, Files.readString(log));
        assertEquals(2, restored.store().open(id).versions().size());
        assertThrows(IOException.class, () -> LetterDesk.save(book, id, 2, GAME, profile, first));
        assertThrows(IOException.class, () -> LetterDesk.save(book, id, 1, GAME, profile, selected));
        var updated = LetterDesk.template(restored, id, 1, GAME, profile)
                .replaceFirst("(?s)\\[Check the journal's AI[^]]*]",
                        "AI-assisted editing was used in the abstract.");
        assertTrue(LetterDesk.save(restored, id, 1, GAME, profile, updated).contains("内容未经核实"));
        assertNotEquals(letter.binding(), LetterDesk.saved(restored, id, 1, GAME, profile).orElseThrow().binding());
        assertTrue(LetterDesk.report(restored, id, 1, root, profile).contains("规范不可用"));
    }

    @Test void savedLettersRespectPrivateRuleRevocationAndReapproval() throws IOException {
        Path home = root.resolve("game"), profile = root.resolve("profile");
        Path library = Files.createDirectory(root.resolve("local-rules"));
        Files.writeString(library.resolve("rules.json"), """
                {"name":"math_research_public","format":1,"common":[],"optional":{"journal_delivery":["MEMORY.md"]}}
                """);
        Files.writeString(library.resolve("MEMORY.md"), "Private guidance.\nOther guidance.");
        var book = new Notebook(home, profile);
        book.store().create("paper", "Trees");
        book.store().saveDraft("paper", "A sample lemma.", null);
        var choice = new RuleSelection(home, profile);
        choice.choosePrivate(library);
        choice.approve(choice.preview("MEMORY.md", "1"));
        String header = LetterDesk.template(book, "paper", 1, home, profile).lines().findFirst().orElseThrow();
        String body = "Dear Editors,\n\nPlease consider this paper.\nPrivate signature";
        LetterDesk.save(book, "paper", 1, home, profile, header + "\n" + body);
        var before = LetterDesk.saved(book, "paper", 1, home, profile).orElseThrow();
        assertEquals(body, before.text());
        book.store().create("other", "Trees");
        book.store().saveDraft("other", "A sample lemma.", null);
        assertTrue(LetterDesk.saved(book, "other", 1, home, profile).isEmpty());
        choice.revoke("MEMORY.md");
        assertTrue(LetterDesk.saved(book, "paper", 1, home, profile).isEmpty());
        assertTrue(LetterDesk.template(book, "paper", 1, home, profile).endsWith(body));
        choice.approve(choice.preview("MEMORY.md", "1"));
        var after = LetterDesk.saved(book, "paper", 1, home, profile).orElseThrow();
        assertEquals(body, after.text());
        assertNotEquals(before.binding(), after.binding());
    }

    @Test void disclosurePromptsDoNotMakeClaimsOrTreatTitleAndOldPlaceholderAsEvidence() throws IOException {
        Path profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("Trees", "Count the trees").id(), "stable").id();
        book.saveDraft(id, "AI and Counting Trees", "First observations.");
        String form = LetterDesk.template(book, id, 1, GAME, profile);
        assertTrue(form.contains("name the tools"));
        assertTrue(form.contains("verified the work"));
        assertFalse(form.contains("We used"));
        String old = form.replaceFirst("(?s)\\[Check the journal's AI[^]]*]",
                "[Check the journal's AI policy and supply any required disclosure.]");
        assertTrue(LetterDesk.save(book, id, 1, GAME, profile, old).contains("未找到明确说明"));
        String removed = LetterDesk.template(book, id, 1, GAME, profile)
                .replace("[Check the journal's AI policy and supply any required disclosure.]", "");
        String report = LetterDesk.save(book, id, 1, GAME, profile, removed);
        assertTrue(report.contains("未找到明确说明"));
        assertTrue(report.contains("作者复核方式"));
    }

    @Test void blankDamagedOrUnboundEditsDoNotReplaceTheLastDraft() throws IOException {
        Path profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("A", "Question").id(), "stable").id();
        var paper = book.saveDraft(id, "Manuscript", "Body");
        String form = LetterDesk.template(book, id, 1, GAME, profile);
        LetterDesk.save(book, id, 1, GAME, profile, form);
        String saved = LetterDesk.template(book, id, 1, GAME, profile);
        String header = saved.substring(0, saved.indexOf('\n'));
        for (String bad : new String[]{"", "Dear editor", header + "\n ", header + "\nA\0B",
                header + "\n" + "A".repeat(131073) + "\ud800"}) {
            assertThrows(IOException.class, () -> LetterDesk.save(book, id, 1, GAME, profile, bad));
        }
        assertEquals(saved, LetterDesk.template(book, id, 1, GAME, profile));
        Files.writeString(paper.versions().getFirst().source(), "Changed");
        assertThrows(IOException.class, () -> LetterDesk.save(book, id, 1, GAME, profile, saved));
    }

    @Test void longLettersKeepTheLastLineWithoutExposingItOrAcceptingStaleEdits() throws IOException {
        Path profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("Trees", "Count leaves").id(), "stable").id();
        book.saveDraft(id, "Trees", "Theorem 1. All trees are connected.");
        String header = LetterDesk.template(book, id, 1, GAME, profile).lines().findFirst().orElseThrow();
        String body = "Trees\n" + "Our arguments use distinct paths.\n".repeat(4_000)
                + "We prove Theorem 1.\nPrivate signature.";
        assertTrue(body.length() > 128 * 1024);
        String form = header + "\n" + body;
        String report = LetterDesk.save(book, id, 1, GAME, profile, form);
        assertTrue(report.contains("附信第 4002 行第 1 句，请对照正文第 1 行。"));
        assertFalse(report.contains("Private signature"));
        var reopened = new Notebook(root, profile);
        String saved = LetterDesk.template(reopened, id, 1, GAME, profile);
        assertTrue(saved.endsWith("\n" + body));
        assertTrue(body.equals(LetterDesk.saved(reopened, id, 1, GAME, profile).orElseThrow().text()));
        assertFalse(LetterDesk.excerpt(reopened, id, 1, GAME, profile).contains("Private signature"));
        assertThrows(IOException.class, () -> LetterDesk.save(book, id, 1, GAME, profile, form + " stale"));
        assertTrue(saved.equals(LetterDesk.template(book, id, 1, GAME, profile)));
    }

    @Test void aLargeImportedBookBindsTheLetterToTheVerifiedPdfIncludingItsTail() throws IOException {
        Path profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        Path source = root.resolve("Private book.pdf");
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            var stream = document.getDocument().createCOSStream();
            try (var out = stream.createOutputStream()) {
                byte[] block = new byte[1024 * 1024];
                for (int i = 0; i < 32; i++) out.write(block);
            }
            document.getDocumentCatalog().getCOSObject().setItem(COSName.getPDFName("Padding"), stream);
            document.save(source.toFile());
        }
        assertTrue(Files.size(source) > 32 * 1024 * 1024);
        var paper = book.importPdf(source);
        String id = paper.id();
        String form = LetterDesk.template(book, id, 1, GAME, profile);
        assertFalse(form.contains("Private book"));
        LetterDesk.save(book, id, 1, GAME, profile, form + " local");
        var reopened = new Notebook(root, profile);
        String saved = LetterDesk.template(reopened, id, 1, GAME, profile);
        assertTrue(saved.endsWith(" local"));
        Path archived = paper.versions().getFirst().pdf().orElseThrow();
        Files.writeString(archived, " ", java.nio.file.StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> LetterDesk.save(reopened, id, 1, GAME, profile, saved + " stale"));
        assertEquals("", LetterDesk.excerpt(reopened, id, 1, GAME, profile));
        Files.copy(source, archived, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertEquals(saved, LetterDesk.template(reopened, id, 1, GAME, profile));
    }

    @Test void importedPdfNeverSuppliesAnAuthorOrTitleFromItsFileName() throws IOException {
        Path profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        Path source = root.resolve("Some Author.pdf");
        Files.write(source, PaperPdf.draft("Synthetic title", "By a synthetic author"));
        var paper = book.importPdf(source);
        String form = LetterDesk.template(book, paper.id(), 1, GAME, profile);
        assertTrue(form.contains("[Full manuscript title]"));
        assertFalse(form.contains("Some Author"));
        assertFalse(form.contains("synthetic author"));
        Path archived = paper.versions().getFirst().pdf().orElseThrow();
        byte[] original = Files.readAllBytes(archived);
        LetterDesk.save(book, paper.id(), 1, GAME, profile, form + " edited");
        Files.write(archived, PaperPdf.draft("Replacement", "An unrelated manuscript"));
        IOException failure = assertThrows(IOException.class,
                () -> LetterDesk.report(book, paper.id(), 1, GAME, profile));
        assertTrue(failure.getMessage().contains("摘要"));
        assertFalse(failure.getMessage().contains(root.toString()));
        assertThrows(IOException.class, () -> LetterDesk.template(book, paper.id(), 1, GAME, profile));
        assertThrows(IOException.class, () -> LetterDesk.saved(book, paper.id(), 1, GAME, profile));
        assertThrows(IOException.class, () -> LetterDesk.save(book, paper.id(), 1, GAME, profile, form));
        Files.write(archived, original);
        assertTrue(LetterDesk.template(book, paper.id(), 1, GAME, profile).endsWith(" edited"));
        Files.delete(archived);
        assertThrows(IOException.class, () -> LetterDesk.save(book, paper.id(), 1, GAME, profile, form));
    }

    @Test void damagedPrivateDraftCannotBeReportedAsSavedOrOverwrittenAfterRestart() throws IOException {
        Path profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("Trees", "Count leaves").id(), "stable").id();
        book.saveDraft(id, "Trees and leaves", "A synthetic draft.");
        String first = LetterDesk.template(book, id, 1, root, profile).replace("[Target journal]", "Example");
        LetterDesk.save(book, id, 1, root, profile, first);
        Path file;
        try (var files = Files.list(profile.resolve("letters"))) {
            file = files.filter(path -> path.getFileName().toString().endsWith(".txt")).findFirst().orElseThrow();
        }
        String saved = LetterDesk.template(book, id, 1, root, profile);
        byte[] valid = Files.readAllBytes(file);
        for (byte[] damaged : new byte[][]{"Private\0Name".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                {(byte) 0xc2}, {' ', '\n', '\t'}}) {
            Files.write(file, damaged);
            var restarted = new Notebook(root, profile);
            IOException error = assertThrows(IOException.class, () -> LetterDesk.report(restarted, id, 1, root, profile));
            assertTrue(error.getMessage().contains("附信"));
            assertFalse(error.getMessage().contains("Private"));
            assertFalse(error.getMessage().contains(root.toString()));
            assertThrows(IOException.class, () -> LetterDesk.template(restarted, id, 1, root, profile));
            assertThrows(IOException.class, () -> LetterDesk.saved(restarted, id, 1, root, profile));
            assertThrows(IOException.class, () -> LetterDesk.save(restarted, id, 1, root, profile, saved));
            assertArrayEquals(damaged, Files.readAllBytes(file));
        }
        Files.write(file, valid);
        assertEquals(saved, LetterDesk.template(new Notebook(root, profile), id, 1, root, profile));
    }
}
