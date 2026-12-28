package com.xenoamess.cyan_potion.laevateinn.lesson;

import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

final class LessonBookTest {
    private static final Lesson FIRST = new Lesson("默认非空集", "空集给出反例", "引理二的反例 E04",
            "涉及最小元时", "先验集合非空");
    private static final Lesson SECOND = new Lesson("分母可约去", "分母可能为零", "命题三的修正 C02",
            "分式变形时", "先列零点");
    @TempDir Path home;

    private Path library() {
        return home.resolve("paper_lessons_learned");
    }

    @Test void shelfRevisionsVerifyTheSameDraftArchiveAndIdAsSinglePaperReads() throws Exception {
        var papers = paper("one");
        Path root = papers.open("one").directory();
        assertEquals(List.of(LessonBook.revision(papers, "one")),
                papers.readWorkflows((entry, bytes) -> LessonBook.revision(entry)).readable());
        Files.writeString(root.resolve("manuscript/main.tex"), "new draft");
        assertEquals(List.of("one"), papers.readWorkflows((entry, bytes) -> LessonBook.revision(entry)).unavailable());
        Files.writeString(root.resolve("editions/v001/main.tex"), "new draft");
        assertEquals(List.of("one"), papers.readWorkflows((entry, bytes) -> LessonBook.revision(entry)).unavailable());
        assertEquals(List.of("README"), paper("README").readWorkflows((entry, bytes) -> LessonBook.revision(entry))
                .unavailable());
    }

    @Test void retainedEntryCannotBypassALaterShelfCheck() throws Exception {
        var papers = paper("one");
        var entry = papers.readWorkflows((source, bytes) -> source).readable().getFirst();
        assertEquals(papers.open("one"), entry.paper());
        assertThrows(IOException.class, entry::archived);
        assertThrows(IOException.class, entry::draft);
        assertThrows(IOException.class, () -> LessonBook.revision(entry));
    }

    @Test void verifiesAllThreeFilesAndSameRequestIsIdempotentAcrossRestarts() throws Exception {
        var papers = paper("one");
        var run = dispatch(papers, "one");
        var book = new LessonBook(home);
        var receipts = book.save(papers, run, FIRST);
        var report = new StepReport(run.pending().revision(), "经验已整理", StepReport.Meaning.COMPLETE,
                "经验已整理", List.of(), receipts);
        assertTrue(report.gaps(7).isEmpty());
        assertEquals(3, receipts.size());
        for (var receipt : receipts) {
            Path path = home.resolve(receipt.location());
            assertEquals(library(), path.getParent());
            assertFalse(Files.readString(path).contains("private"));
            Files.setLastModifiedTime(path, FileTime.fromMillis(1_700_000_000_000L));
        }
        assertEquals(receipts, new LessonBook(home).save(papers, run, FIRST));
        for (var receipt : receipts) {
            assertEquals(1_700_000_000_000L, Files.getLastModifiedTime(home.resolve(receipt.location())).toMillis());
        }
        assertThrows(IOException.class, () -> book.save(papers, run, SECOND));
        assertEquals(List.of(FIRST), book.select(List.of("one")));
        assertTrue(Files.readString(library().resolve("README.md")).contains("(one.md)"));
        assertTrue(Files.readString(library().resolve("paper_checklist.md")).contains(FIRST.nextCheck()));
    }

    @Test void windowsMarkdownRestoresKeepTheirEncodingAndStillDetectChangedLessons() throws Exception {
        var papers = paper("one");
        var request = dispatch(papers, "one");
        new LessonBook(home).save(papers, request, FIRST);
        var article = library().resolve("one.md");
        var checklist = library().resolve("paper_checklist.md");
        for (Path path : List.of(article, checklist, library().resolve("README.md"))) {
            Files.writeString(path, "\uFEFF" + Files.readString(path).replace("\n", "\r\n"));
        }
        var restored = new LessonBook(home);
        var before = Files.readString(article);
        assertEquals(List.of(FIRST), restored.select(List.of("one")));
        restored.save(papers, request, FIRST);
        assertEquals(before, Files.readString(article));
        restored.save(papers, retry(request), SECOND);
        assertEquals(List.of(FIRST, SECOND), restored.inspect(papers, "one", 1).lessons());
        for (Path path : List.of(article, checklist)) {
            var text = Files.readString(path);
            assertTrue(text.startsWith("\uFEFF# "));
            assertFalse(text.replace("\r\n", "").contains("\n"));
        }
        var changed = Files.readString(article).replace(FIRST.evidence(), "另一条证据");
        Files.writeString(article, changed);
        assertThrows(IOException.class, () -> restored.save(papers, request, FIRST));
        assertEquals(changed, Files.readString(article));
    }

    @Test void retriesMergeWithoutDuplicatingEntriesAndRecoverMissingChecklist() throws Exception {
        var papers = paper("one");
        var request = dispatch(papers, "one");
        var book = new LessonBook(home);
        book.save(papers, request, FIRST);
        var retry = retry(request);
        book.save(papers, retry, FIRST);
        assertThrows(IOException.class, () -> book.save(papers, retry, SECOND));
        var extra = retry(retry);
        book.save(papers, extra, SECOND);
        var note = library().resolve("one.md");
        assertEquals(2, Files.readAllLines(note).stream().filter(line -> line.startsWith("## ")).count());
        var checklist = library().resolve("paper_checklist.md");
        Files.delete(checklist);
        assertThrows(IOException.class, () -> book.select(List.of("one")));
        book.save(papers, extra, SECOND);
        assertEquals(List.of(FIRST, SECOND), book.select(List.of("one", "one")));
        assertEquals(2, Files.readAllLines(checklist).stream().filter(line -> line.startsWith("- [ ]")).count());
    }

    @Test void restoringAnOlderChecklistBlocksReuseUntilEveryDistinctCheckIsRestored() throws Exception {
        var papers = paper("one");
        var run = dispatch(papers, "one");
        var book = new LessonBook(home);
        book.save(papers, run, FIRST);
        var checklist = library().resolve("paper_checklist.md");
        String old = Files.readString(checklist);
        var next = retry(run);
        book.save(papers, next, SECOND);
        var related = new Lesson("分式可消去", "零点需分类", "引理四", SECOND.scope(), SECOND.nextCheck());
        book.save(papers, retry(next), related);
        Files.writeString(checklist, old);
        assertFalse(book.inspect(papers, "one", 1).checklistReady());
        assertThrows(IOException.class, () -> book.select(List.of("one")));
        assertEquals(old, Files.readString(checklist));
        book.save(papers, next, SECOND);
        assertTrue(book.inspect(papers, "one", 1).checklistReady());
        assertEquals(List.of(FIRST, SECOND, related), book.select(List.of("one", "one")));
        assertEquals(2, Files.readAllLines(checklist).stream().filter(line -> line.startsWith("- [ ]")).count());
    }

    @Test void headerlessBomDoesNotDuplicateChecksOrHideAnOrphanedIndex() throws Exception {
        var papers = paper("one");
        var run = dispatch(papers, "one");
        var book = new LessonBook(home);
        book.save(papers, run, FIRST);
        for (String file : List.of("README.md", "paper_checklist.md")) {
            Path path = library().resolve(file);
            Files.writeString(path, "\uFEFF" + Files.readAllLines(path).getLast() + "\r\n");
        }
        assertTrue(book.inspect(papers, "one", 1).indexed());
        assertEquals(List.of(FIRST), book.select(List.of("one")));
        book.save(papers, run, FIRST);
        assertEquals(1, Files.readAllLines(library().resolve("paper_checklist.md")).size());
        Files.delete(library().resolve("one.md"));
        assertThrows(IOException.class, () -> book.save(papers, run, FIRST));
    }

    @Test void privateAndPlaceholderFieldsNeverSupplyReceiptsOrRepairInputs() throws Exception {
        var papers = paper("one");
        var run = dispatch(papers, "one");
        var book = new LessonBook(home);
        String version = run.pending().revision();
        for (String field : List.of("ＱＱ：1234567", "owner (at) example.invalid", "待补。", "ＴＯＤＯ")) {
            var invalid = new Lesson("判断", "观察", "引理三", "有限集", field);
            assertThrows(IOException.class, () -> book.saveManual(papers, "one", 1, version, invalid));
            assertThrows(IOException.class, () -> book.save(papers, run, invalid));
        }
        assertFalse(Files.exists(library()));

        // Before sharing checks were unified, a validly formatted entry could contain personal fields.
        Files.createDirectories(library());
        var legacy = new Lesson("判断", "观察", "引理三", "有限集", "QQ:1234567");
        String body = String.join("\n", legacy.lines());
        String key = LessonBook.digest("legacy");
        String hash = LessonBook.digest("one\n" + version + "\n" + key + "\n" + body);
        String text = "# 研究经验\n\n## 第 1 版\n<!-- lesson-v1 " + version + " " + key + " " + hash + " -->\n"
                + body + "\n";
        var article = library().resolve("one.md");
        Files.writeString(article, text);
        Files.writeString(library().resolve("README.md"), "- [one](one.md)");
        var checks = library().resolve("paper_checklist.md");
        Files.writeString(checks, "- [ ] 有限集 · QQ:1234567");
        assertEquals(List.of(legacy), book.inspect(papers, "one", 1).lessons());
        var failure = assertThrows(IOException.class, () -> book.select(List.of("one")));
        assertFalse(failure.getMessage().contains("1234567"));
        Files.delete(checks);
        assertThrows(IOException.class, () -> book.save(papers, run, SECOND));
        assertFalse(Files.exists(checks));
        assertEquals(text, Files.readString(article));
    }

    @Test void explicitSelectionNeverLoadsOtherPapersOrWritesFiles() throws Exception {
        var book = new LessonBook(home);
        assertEquals(List.of(), book.select(List.of()));
        assertFalse(Files.exists(library()));
        var papers = paper("one");
        book.save(papers, dispatch(papers, "one"), FIRST);
        var other = paper("two");
        book.save(other, dispatch(other, "two"), SECOND);
        Path file = library().resolve("two.md");
        Files.writeString(file, Files.readString(file).replace("分母可约去", "owner@example.invalid"));
        Files.delete(library().resolve(".writer.lock"));
        assertEquals(List.of(FIRST), book.select(List.of("one")));
        assertFalse(Files.exists(library().resolve(".writer.lock")));
        assertThrows(IOException.class, () -> book.select(List.of("two")));
        assertThrows(IOException.class, () -> book.save(other, dispatch(other, "two"), SECOND));
        assertTrue(Files.readString(file).contains("owner@example.invalid"));
        for (String invalid : List.of("../one", "README", "nul", "paper_checklist", "AGENTS", "a:b")) {
            assertThrows(IOException.class, () -> book.select(List.of(invalid)));
        }
    }

    @Test void manualAnnotationsShareEvidenceWithoutRequiringAModelAttempt() throws Exception {
        var papers = paper("one");
        var book = new LessonBook(home);
        String version = LessonBook.archivedRevision(papers, "one", 1);
        assertEquals(LessonBook.revision(papers, "one"), version);
        assertFalse(book.inspect(papers, "one", 1).indexed());
        assertThrows(IOException.class, () -> book.saveManual(papers, "one", 1, "stale", FIRST));
        assertFalse(Files.exists(library()));
        book.saveManual(papers, "one", 1, version, FIRST);
        assertEquals(List.of(FIRST), book.inspect(papers, "one", 1).lessons());
        assertTrue(book.inspect(papers, "one", 1).checklistReady());
        assertEquals(3, book.save(papers, dispatch(papers, "one"), FIRST).size());
        assertEquals(1, book.inspect(papers, "one", 1).lessons().size());
        assertEquals(List.of(FIRST), book.select(List.of("one")));
    }

    @Test void manualRetryRepairsAnInterruptedIndexWithoutRewritingTheArchivedLesson() throws Exception {
        var papers = paper("one");
        var book = new LessonBook(home);
        String version = LessonBook.archivedRevision(papers, "one", 1);
        Files.createDirectories(library());
        Path index = library().resolve("README.md");
        // Even a full legacy-sized index can grow. Then simulate a restore with only the article.
        Files.writeString(index, "x".repeat(8 * 1024 * 1024));
        book.saveManual(papers, "one", 1, version, FIRST);
        assertTrue(Files.size(index) > 8 * 1024 * 1024);
        assertTrue(book.inspect(papers, "one", 1).indexed());
        Files.delete(index);
        Files.delete(library().resolve("paper_checklist.md"));
        Path article = library().resolve("one.md");
        String saved = Files.readString(article);
        assertEquals(List.of(FIRST), book.inspect(papers, "one", 1).lessons());
        assertFalse(book.inspect(papers, "one", 1).indexed());
        assertThrows(IOException.class, () -> book.select(List.of("one")));

        String existing = "- [other](other.md)";
        Files.writeString(index, existing);
        Files.writeString(papers.open("one").directory().resolve("manuscript/main.tex"), "unsaved edits");
        var restarted = new LessonBook(home);
        assertThrows(IOException.class, () -> restarted.saveManual(papers, "one", 1, "stale", FIRST));
        assertEquals(existing, Files.readString(index));
        restarted.saveManual(papers, "one", 1, version, FIRST);
        restarted.saveManual(papers, "one", 1, version, FIRST);
        assertEquals(saved, Files.readString(article));
        assertEquals(List.of(existing, "- [one](one.md)"), Files.readAllLines(index));
        assertTrue(restarted.inspect(papers, "one", 1).checklistReady());
        assertEquals(List.of(FIRST), restarted.select(List.of("one")));
    }

    @Test void anExistingIndexDoesNotAuthorizeRecreatingLostHistoryFromOneManualEntry() throws Exception {
        var papers = paper("one");
        var book = new LessonBook(home);
        String version = LessonBook.archivedRevision(papers, "one", 1);
        book.saveManual(papers, "one", 1, version, FIRST);
        book.saveManual(papers, "one", 1, version, SECOND);
        Path article = library().resolve("one.md");
        Path index = library().resolve("README.md");
        Path checklist = library().resolve("paper_checklist.md");
        String links = Files.readString(index);
        String checks = Files.readString(checklist);
        Files.delete(article);
        assertThrows(IOException.class, () -> book.saveManual(papers, "one", 1, version, SECOND));
        assertFalse(Files.exists(article));
        assertEquals(links, Files.readString(index));
        assertEquals(checks, Files.readString(checklist));
    }

    @Test void staleMismatchedAndNonStepSevenRequestsCannotWrite() throws Exception {
        var papers = paper("one");
        var book = new LessonBook(home);
        var request = dispatch(papers, "one");
        var stale = ResearchRun.start("one", 7).dispatch("old", "rules");
        var wrong = ResearchRun.start("one", 6).dispatch(request.pending().revision(), "rules");
        for (var invalid : List.of(stale, wrong, request.pause(), request.instruct("1", "核对空集"))) {
            assertThrows(IOException.class, () -> book.save(papers, invalid, FIRST));
        }
        Files.writeString(papers.open("one").directory().resolve("manuscript/main.tex"), "changed");
        assertThrows(IOException.class, () -> book.save(papers, request, FIRST));
        Files.writeString(papers.open("one").versions().getFirst().source(), "changed");
        assertThrows(IOException.class, () -> LessonBook.revision(papers, "one"));
        assertFalse(Files.exists(library()));
    }

    @Test void changingTheArchiveEvenWithTheSameEditionNumberInvalidatesTheRequest() throws Exception {
        var papers = paper("one");
        var stale = dispatch(papers, "one");
        Path paper = papers.open("one").directory();
        String replacement = "a newly registered source";
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(replacement.getBytes(UTF_8)));
        Path manifest = paper.resolve("paper.json");
        Files.writeString(manifest, Files.readString(manifest).replaceFirst("[a-f0-9]{64}", sha));
        Files.writeString(paper.resolve("manuscript/main.tex"), replacement);
        Files.writeString(paper.resolve("editions/v001/main.tex"), replacement);
        assertNotEquals(stale.pending().revision(), LessonBook.revision(papers, "one"));
        var book = new LessonBook(home);
        assertThrows(IOException.class, () -> book.save(papers, stale, FIRST));
        assertFalse(Files.exists(library()));
        Files.createDirectories(library());
        Path index = library().resolve("README.md");
        Files.writeString(index, "玩家手写的索引");
        book.save(papers, dispatch(papers, "one"), FIRST);
        assertTrue(Files.readString(index).startsWith("玩家手写的索引\n"));
    }

    @Test void concurrentWriterAndUnrecognizedFilesFailClosed() throws Exception {
        var book = new LessonBook(home);
        var papers = paper("one");
        var request = dispatch(papers, "one");
        book.save(papers, request, FIRST);
        try (var channel = FileChannel.open(library().resolve(".writer.lock"), WRITE);
             var lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertThrows(IOException.class, () -> book.save(papers, retry(request), SECOND));
        }
        Path note = library().resolve("one.md");
        Files.writeString(note, "玩家手写的经验");
        assertThrows(IOException.class, () -> book.save(papers, retry(request), SECOND));
        assertEquals("玩家手写的经验", Files.readString(note));
    }

    @Test void rejectsIdentifiersPathsSecretsAndMalformedFieldsWithoutEchoingInput() {
        String longText = "文字".repeat(1025);
        assertEquals(longText, new Lesson("判断", "观察", longText, "适用边界", "复查").evidence());
        for (String unsafe : List.of("", "  ", "多行\n另一段", "\u00a0", "我叫李某", "账号 甲", "作者：甲", "owner@example.invalid",
                "owner＠example.invalid", "ORCID 0000-0001-2345-6789", "13812345678", "C:\\Users\\x\\draft",
                "/home/user", "../paper", "\\\\server\\folder", "https://host", "api_key=rawsecret",
                "Bearer ss012345", "sk-abc12345678", "private key", "token:secret", "插入\u200B隐藏标记",
                longText + "owner@example.invalid")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> new Lesson("判断", "观察", unsafe, "适用边界", "复查"));
            if (!unsafe.isBlank()) assertFalse(error.getMessage().contains(unsafe));
        }
        assertFalse(FIRST.toString().contains(FIRST.judgment()));
    }

    private static ResearchRun dispatch(PaperStore papers, String id) throws IOException {
        return ResearchRun.start(id, 7).dispatch(LessonBook.revision(papers, id), "rules");
    }

    private static ResearchRun retry(ResearchRun request) {
        var pending = request.pending();
        return request.interrupted(pending.id(), "暂未收到完整答复").recover()
                .dispatch(pending.revision(), pending.rulesVersion());
    }

    /** A registered source-only edition, without initializing Git, accounts or the game. */
    private PaperStore paper(String id) throws Exception {
        Path collection = home.resolve("collection-" + id);
        Path root = collection.resolve("paper-" + id);
        Files.createDirectories(root.resolve("editions/v001"));
        Files.createDirectories(root.resolve("manuscript"));
        String source = "private manuscript";
        var sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(UTF_8)));
        Files.writeString(root.resolve("editions/v001/main.tex"), source);
        Files.writeString(root.resolve("manuscript/main.tex"), source);
        Files.writeString(root.resolve("paper.json"), """
                {"schema":1,"paper_id":"%s","title":"private title","versions":[
                 {"number":1,"created":"2026-12-01T00:00:00Z","sourceSha256":"%s","pdfSha256":null}]}
                """.formatted(id, sha));
        return new PaperStore(collection);
    }
}
