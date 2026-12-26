package com.xenoamess.cyan_potion.laevateinn.letters;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class LetterDeskTest {
    private static final Path GAME = Path.of(".");
    @TempDir Path root;

    @Test void openingDoesNotCreateLettersAndNoDraftIsNotAnEdition() throws IOException {
        Path profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        String id = book.start(book.topics().add("A", "Question").id(), "stable").id();
        for (int version : new int[]{0, 1}) {
            assertTrue(LetterDesk.report(book, id, version, GAME, profile).contains("先保存"));
            assertThrows(IOException.class, () -> LetterDesk.template(book, id, version, GAME, profile));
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
        assertTrue(LetterDesk.template(restored, id, 1, GAME, profile).contains(marker));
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
        assertTrue(LetterDesk.report(restored, id, 1, root, profile).contains("规范不可用"));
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
                header + "\n" + "A".repeat(131073)}) {
            assertThrows(IOException.class, () -> LetterDesk.save(book, id, 1, GAME, profile, bad));
        }
        assertEquals(saved, LetterDesk.template(book, id, 1, GAME, profile));
        Files.writeString(paper.versions().getFirst().source(), "Changed");
        assertThrows(IOException.class, () -> LetterDesk.save(book, id, 1, GAME, profile, saved));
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
            assertThrows(IOException.class, () -> LetterDesk.save(restarted, id, 1, root, profile, saved));
            assertArrayEquals(damaged, Files.readAllBytes(file));
        }
        Files.write(file, valid);
        assertEquals(saved, LetterDesk.template(new Notebook(root, profile), id, 1, root, profile));
    }
}
