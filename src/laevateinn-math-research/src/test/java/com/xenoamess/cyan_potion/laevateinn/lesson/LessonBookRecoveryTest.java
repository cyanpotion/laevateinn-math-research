package com.xenoamess.cyan_potion.laevateinn.lesson;

import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class LessonBookRecoveryTest {
    private static final Lesson FIRST = new Lesson("默认非空集", "空集给出反例", "引理二", "涉及最小元时", "先验集合非空");
    private static final Lesson SECOND = new Lesson("分母可约去", "分母可能为零", "命题三", "分式变形时", "先列零点");
    @TempDir Path home;
    private PaperStore papers;
    private ResearchRun pending;
    private Path article;
    private Path index;
    private Path checklist;

    @BeforeEach void seed() throws IOException {
        var library = home.resolve("paper_lessons_learned");
        article = library.resolve("one.md");
        index = library.resolve("README.md");
        checklist = library.resolve("paper_checklist.md");
        manuscript("Synthetic manuscript.");
        pending = ResearchRun.start("one", 7).dispatch(LessonBook.revision(papers, "one"), "rules");
        new LessonBook(home).save(papers, pending, FIRST);
    }

    private void manuscript(String source) throws IOException {
        var root = home.resolve("collection/paper-one");
        Files.writeString(Files.createDirectories(root.resolve("editions/v001")).resolve("main.tex"), source);
        Files.writeString(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), source);
        Files.writeString(root.resolve("paper.json"), """
                {"schema":1,"paper_id":"one","title":"Example","versions":[
                 {"number":1,"created":"2026-12-01T00:00:00Z","sourceSha256":"%s","pdfSha256":null}]}
                """.formatted(LessonBook.digest(source)));
        papers = new PaperStore(root.getParent());
    }

    @Test void matchingContentOnAnotherSourceDigestKeepsBothAssociations() throws Exception {
        manuscript("Replacement source in the same edition.");
        var book = new LessonBook(home);
        book.saveManual(papers, "one", 1, LessonBook.revision(papers, "one"), FIRST);
        var view = new LessonBook(home).inspect(papers, "one", 1);
        assertEquals(List.of(FIRST), view.lessons());
        assertEquals(1, view.otherEntries());
        assertTrue(view.checklistReady());
    }

    @Test void markdownHardBreakOnAnOrphanedLinkStillProtectsMissingAndEmptyHistory() throws Exception {
        String links = "\uFEFF- [one](one.md)  \r\n";
        Files.writeString(index, links);
        String checks = Files.readString(checklist);
        Files.delete(article);
        var book = new LessonBook(home);
        assertThrows(IOException.class, () -> book.save(papers, pending, FIRST));
        assertTrue(Files.notExists(article));
        Files.createFile(article);
        assertTrue(book.inspect(papers, "one", 1).indexed());
        assertThrows(IOException.class, () -> book.saveManual(papers, "one", 1, pending.pending().revision(), SECOND));
        assertEquals(0, Files.size(article));
        assertEquals(links, Files.readString(index));
        assertEquals(checks, Files.readString(checklist));
    }

    @Test void retryPreservesExistingMarkdownRowsWithTrailingSpaces() throws Exception {
        String links = Files.readString(index).stripTrailing() + "  \r\n";
        String checks = Files.readString(checklist).stripTrailing() + "  \r\n";
        Files.writeString(index, links);
        Files.writeString(checklist, checks);
        var book = new LessonBook(home);
        assertEquals(List.of(FIRST), book.select(List.of("one")));
        book.save(papers, pending, FIRST);
        assertEquals(links, Files.readString(index));
        assertEquals(checks, Files.readString(checklist));
    }

    // A backup can contain independently saved manual and automatic copies of the same entry.
    private String combinedBackup() throws IOException {
        Path other = home.resolve("other");
        new LessonBook(other).saveManual(papers, "one", 1, pending.pending().revision(), FIRST);
        String manual = Files.readString(other.resolve("paper_lessons_learned/one.md"));
        return manual + Files.readString(article).substring(manual.indexOf('\n') + 1);
    }

    @Test void reopenedBackupMergesRequestKeysOnlyWhenSavedAndRestoresBothSharedFiles() throws Exception {
        String restored = combinedBackup();
        Files.writeString(article, restored);
        Files.delete(index);
        Files.delete(checklist);
        var book = new LessonBook(home);
        assertEquals(List.of(FIRST), book.inspect(papers, "one", 1).lessons());
        assertEquals(restored, Files.readString(article));
        assertEquals(3, book.save(papers, pending, FIRST).size());
        String merged = Files.readString(article);
        assertEquals(1, merged.lines().filter(line -> line.startsWith("## ")).count());
        var reopened = new LessonBook(home);
        reopened.saveManual(papers, "one", 1, pending.pending().revision(), FIRST);
        assertThrows(IOException.class, () -> reopened.save(papers, pending, SECOND));
        assertEquals(merged, Files.readString(article));
        assertEquals(List.of(FIRST), reopened.select(List.of("one")));
    }

    @Test void damagedSecondCopyCannotHideBehindTheFirstOrRegenerateTheIndex() throws Exception {
        String combined = combinedBackup();
        int last = combined.lastIndexOf(" -->") - 1;
        char flipped = combined.charAt(last) == '0' ? '1' : '0';
        String damaged = combined.substring(0, last) + flipped + combined.substring(last + 1);
        Files.writeString(article, damaged);
        Files.delete(index);
        var book = new LessonBook(home);
        assertThrows(IOException.class, () -> book.save(papers, pending, FIRST));
        assertThrows(IOException.class, () -> book.inspect(papers, "one", 1));
        assertTrue(Files.notExists(index));
        assertEquals(damaged, Files.readString(article));
    }
}
