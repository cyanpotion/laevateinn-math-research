package com.xenoamess.cyan_potion.laevateinn.refdesk;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class ReferenceDeskTest {
    @TempDir Path home;
    private Path profile;
    private Notebook book;
    private static final String ROW = "手录:第2页 | Euler | 10.1234/example | p. 7 | private-note";

    @BeforeEach void setUp() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
    }

    @Test void largeTablesKeepTheLastCitationAndRecheckThePreviousEditionWithoutCopyingNotes() throws IOException {
        String key = "Example".repeat(10);
        String source = ("\\cite{" + key + "}\n").repeat(4097) + "\\bibitem{" + key + "} Example.";
        book.store().create("long", "Long article");
        book.store().saveDraft("long", source, null);
        String blank = ReferenceDesk.template(book, "long", 1, home, profile);
        assertTrue(blank.length() > 250_000);
        assertTrue(blank.endsWith("L4097:7 | " + key + " |  |  |\n"));

        String note = "Private note ".repeat(14).strip();
        String filled = blank.replace(" |  |  |\n", " | 10.1234/item | p. 3 | " + note + "\n");
        String form = filled.substring(0, filled.lastIndexOf(note)).stripTrailing() + "\n";
        assertTrue(form.length() > 1024 * 1024);
        String report = ReferenceDesk.save(book, "long", 1, home, profile, form.replace("\n", "\r\n"));
        assertTrue(report.contains("已登记 4097 项") && report.contains("L4097:7  缺证据摘记"), report);
        assertTrue(report.contains("正文引文键出现 4097 次"), report);
        assertFalse(report.contains(note));

        var reopened = new Notebook(home, profile);
        String saved = ReferenceDesk.template(reopened, "long", 1, home, profile);
        assertEquals(form.substring(form.indexOf('\n')), saved.substring(saved.indexOf('\n')));
        String invalid = saved.stripTrailing() + " secret=private";
        var error = assertThrows(IllegalArgumentException.class,
                () -> ReferenceDesk.save(reopened, "long", 1, home, profile, invalid));
        assertTrue(error.getMessage().contains("疑似凭据"));
        assertFalse(error.getMessage().contains("private"));
        assertEquals(saved, ReferenceDesk.template(reopened, "long", 1, home, profile));

        book.store().saveDraft("long", "\\cite{" + key + "}", null);
        String revised = ReferenceDesk.report(reopened, "long", 2, home, profile);
        assertTrue(revised.contains("前版登记 4097 项") && revised.contains("已登记 0 项"), revised);
        assertFalse(revised.contains(note));
        assertEquals(saved, ReferenceDesk.template(reopened, "long", 1, home, profile));
    }

    @Test void archivedBodySuppliesPositionsAndRetainsOnlyItsOwnNotes() throws IOException {
        var card = book.topics().add("Trees", "Which trees are paths?");
        String id = book.start(card.id(), "stable").id();
        assertTrue(ReferenceDesk.report(book, id, 0, home, profile).contains("请先保存"));
        book.saveDraft(id, "A tree", "\\cite{PrivateKey}\n\\bibitem{PrivateKey} Test.");
        var original = book.run(id);
        String template = ReferenceDesk.template(book, id, 1, home, profile);
        assertTrue(template.contains("L1:7 | PrivateKey |"));
        String input = template.replace("PrivateKey |  |  |", "PrivateKey | 10.1234/item | p. 2 | private-claim");
        String result = ReferenceDesk.save(book, id, 1, home, profile, input.replace("\n", "\r\n"));
        assertTrue(result.contains("已登记 1 项"));
        assertTrue(result.contains("L1:7  →  书目 L2:10"), result);
        assertTrue(result.contains("独立盲核  ·  待核"));
        assertFalse(result.contains("private-claim") || result.contains("PrivateKey") || result.contains("10.1234/item"));
        book.saveDraft(id, "A tree", "A different text.");
        var reopened = new Notebook(home, profile);
        assertEquals(original, reopened.run(id));
        assertTrue(ReferenceDesk.template(reopened, id, 1, home, profile).contains("private-claim"));
        String current = ReferenceDesk.report(reopened, id, 2, home, profile);
        assertTrue(current.contains("已登记 0 项") && current.contains("前版 → 本版"));
        assertFalse(current.contains("PrivateKey"));
        assertThrows(IOException.class, () -> ReferenceDesk.save(reopened, id, 2, home, profile, input));
    }

    @Test void oneCitationCanSupportDistinctClaimsWithoutHidingMissingEvidenceAfterRestart() throws IOException {
        book.store().create("claims", "Paths");
        book.store().saveDraft("claims", "\\cite{Sample}\n\\bibitem{Sample} Item", null);
        String form = ReferenceDesk.template(book, "claims", 1, home, profile);
        String extra = "L1:7#2 | Sample | 10.1234/example | p. 6 | separate claim";
        String edited = form + extra + "\nL1:7#3 | Sample |  |  |\n";
        String report = ReferenceDesk.save(book, "claims", 1, home, profile, edited);
        assertTrue(report.contains("含同处追加主张 2 项"), report);
        assertTrue(report.contains("缺项 2 处") && report.contains("L1:7#3  缺公开来源"), report);
        assertTrue(report.contains("L1:7  缺公开来源"), report);
        assertFalse(report.contains("separate claim"));
        var reopened = new Notebook(home, profile);
        String saved = ReferenceDesk.template(reopened, "claims", 1, home, profile);
        assertTrue(saved.contains(extra) && saved.contains("L1:7#3 | Sample |  |  |"));
        book.store().saveDraft("claims", "See \\cite{Sample}", null);
        String revised = ReferenceDesk.report(reopened, "claims", 2, home, profile);
        assertTrue(revised.contains("前版登记 2 项，手录 0 项"), revised);
        assertTrue(revised.contains("L1:7 → L1:11") && revised.contains("已登记 0 项"));
    }

    @Test void candidateIdsLinkBodyToSourcesAndMissingPlaceholdersButNeverGuessAmongDuplicates() throws IOException {
        book.store().create("map", "Paths");
        book.store().saveDraft("map", """
                \\nocite{unread}
                \\cite{A,M,A,X}
                \\bibitem{X} First
                \\bibitem{A} Second
                \\bibitem{X} Third
                """, null);
        String text = ReferenceDesk.report(book, "map", 1, home, profile);
        assertTrue(text.contains("C1 → R2") && text.contains("C3 → R2"), text);
        assertTrue(text.contains("C2 → R5") && text.contains("R5  缺失书目占位"), text);
        assertTrue(text.contains("R4  缺失书目占位") && text.contains("R2  L4:10  正文引用 2 处"), text);
        assertTrue(text.contains("C4  L2:13  定义重复") && !text.contains("C4 →"), text);
        assertFalse(text.contains("unread") || text.contains("First"));
    }

    @Test void rejectsOtherPapersChangedRulesAndStaleEdits() throws IOException {
        for (String id : new String[]{"A", "B"}) {
            book.store().create(id, "Euler");
            book.store().saveDraft(id, "Plain text.", null);
        }
        String first = ReferenceDesk.template(book, "A", 1, home, profile) + ROW;
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, "B", 1, home, profile, first));
        Path game = Files.isDirectory(Path.of("math_research_public")) ? Path.of(".") : Path.of("src/laevateinn-math-research");
        assertTrue(ReferenceDesk.report(book, "A", 1, game, profile).contains("第 6 步规范版本"));
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, "A", 1, game, profile, first));
        assertFalse(ReferenceDesk.save(book, "A", 1, home, profile, first).contains("private-note"));
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, "A", 1, home, profile, first));
        assertTrue(ReferenceDesk.template(book, "A", 1, home, profile).contains(ROW));
        assertFalse(ReferenceDesk.template(book, "B", 1, home, profile).contains(ROW));
    }

    @Test void aNewEditionInAnotherWindowFreezesThePreviousEvidenceEvenWithAnOpenEditor() throws IOException {
        String id = book.start(book.topics().add("Paths", "Count edges in a path.").id(), "stable").id();
        book.saveDraft(id, "Paths", "See \\cite{Sample}.");
        String initial = ReferenceDesk.template(book, id, 1, home, profile)
                .replace("Sample |  |  |", "Sample | 10.1234/example | p. 2 | first note");
        ReferenceDesk.save(book, id, 1, home, profile, initial);
        String editor = ReferenceDesk.template(book, id, 1, home, profile);
        var otherWindow = new Notebook(home, profile);
        otherWindow.saveDraft(id, "Revised paths", "See \\cite{Sample}.");

        IOException stale = assertThrows(IOException.class, () -> ReferenceDesk.save(book, id, 1, home, profile,
                editor.replace("first note", "new evidence")));
        assertTrue(stale.getMessage().contains("最新版"));
        var reopened = new Notebook(home, profile);
        assertEquals(editor, ReferenceDesk.template(reopened, id, 1, home, profile));
        String current = ReferenceDesk.report(reopened, id, 2, home, profile);
        assertTrue(current.contains("已登记 0 项") && current.contains("前版登记 1 项"), current);
    }

    @Test void missingAndDuplicateKeysAreDistinctFromAnIncompleteIndex() throws IOException {
        book.store().create("X", "Sequences");
        var paper = book.store().saveDraft("X", """
                \\cite{Absent,Duplicate}
                \\bibitem{Duplicate} X
                \\bibitem{Duplicate} Y
                \\input{private}
                """, null);
        String report = ReferenceDesk.report(book, "X", 1, home, profile);
        assertTrue(report.contains("缺少定义 1 处，重复键 1 个"), report);
        assertTrue(report.contains("未完整解析") && report.contains("定义重复"));
        assertFalse(report.contains("private"));
        Files.writeString(paper.versions().getFirst().source(), "Modified");
        assertThrows(IOException.class, () -> ReferenceDesk.report(book, "X", 1, home, profile));
    }

    @Test void importedPdfIsNotAnEmptyManuscript() throws IOException {
        Path pdf = Files.write(home.resolve("test.pdf"), PaperPdf.draft("Title", "Text."));
        String id = book.importPdf(pdf).id();
        assertTrue(ReferenceDesk.report(book, id, 1, home, profile).contains("没有原稿源码"));
        assertThrows(IOException.class, () -> ReferenceDesk.template(book, id, 1, home, profile));
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, id, 1, home, profile, ROW));
    }

    @Test void aSplitCitationRequiresFreshEvidenceEvenForTheUnmovedKey() throws IOException {
        book.store().create("split", "Trees");
        book.store().saveDraft("split", "\\cite{KeyOne,KeyTwo}", null);
        String form = ReferenceDesk.template(book, "split", 1, home, profile)
                .replace(" |  |  |", " | 10.1234/example | p. 7 | previous-note")
                + "L1:7#2 | KeyOne | 10.1234/hidden | p. 8 | another-note";
        ReferenceDesk.save(book, "split", 1, home, profile, form);
        book.store().saveDraft("split", "\\cite{KeyOne} \\cite{KeyTwo}", null);
        String report = ReferenceDesk.report(book, "split", 2, home, profile);
        assertTrue(report.contains("第1行第7列 → 文件1 第1行第7列（同一命令内的引文数 2 → 1"), report);
        assertTrue(report.contains("追加的主张 L1:7#2"), report);
        assertFalse(report.contains("KeyOne") || report.contains("another-note") || report.contains("hidden"));
        assertEquals("", ReferenceDesk.excerpt(book, "split", 2, home, profile));
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, "split", 2, home, profile, form));
    }

    @Test void swappedClaimsWithIdenticalKeysAndCoordinatesAreFlaggedWithoutDisclosingText() throws IOException {
        book.store().create("swap", "Trees");
        book.store().saveDraft("swap", "First \\cite{Same}\nOther \\cite{Same}", null);
        String form = ReferenceDesk.template(book, "swap", 1, home, profile)
                .replace("L1:13 | Same |  |  |", "L1:13 | Same | 10.1234/example | p. 7 | prior-note");
        ReferenceDesk.save(book, "swap", 1, home, profile, form);
        book.store().saveDraft("swap", "Other \\cite{Same}\nFirst \\cite{Same}", null);
        String report = ReferenceDesk.report(book, "swap", 2, home, profile);
        assertTrue(report.contains("引用命令所在行有变，请按主张重核"), report);
        assertFalse(report.contains("未见变化") || report.contains("First") || report.contains("Other"));
        assertTrue(report.contains("L1:13 → L1:13、L2:13"), report);
        assertFalse(ReferenceDesk.template(book, "swap", 2, home, profile).contains("prior-note"));
    }

    @Test void reorderedOccurrencesPointToCandidatesWithoutTransferringOldEvidence() throws IOException {
        book.store().create("rev", "Trees");
        book.store().saveDraft("rev", "\\cite{Alpha,Beta,Alpha}\n\\cite{Gamma}", null);
        String form = ReferenceDesk.template(book, "rev", 1, home, profile)
                .replace(" |  |  |", " | 10.1234/example | p. 7 | previous-note") + ROW;
        ReferenceDesk.save(book, "rev", 1, home, profile, form);
        book.store().saveDraft("rev", "\\cite{Beta,Alpha}\n\\nocite{Alpha,Gamma}\n\\cite{Alpha}", null);
        String report = ReferenceDesk.report(book, "rev", 2, home, profile);
        assertTrue(report.contains("正文引用顺序有变"), report);
        assertTrue(report.contains("同键第 1/2 处") && report.contains("同键第 2/2 处"), report);
        assertTrue(report.contains("前版登记 5 项，手录 1 项"), report);
        assertTrue(report.contains("L1:7、L1:18 → L1:12、L3:7"), report);
        assertTrue(report.contains("L1:13 → L1:7"), report);
        assertTrue(report.contains("L2:7 → 未识别到同键正文引用"), report);
        assertTrue(report.contains("已登记 0 项") && report.contains("逐处复核"), report);
        assertFalse(report.contains("Alpha") || report.contains("previous-note") || report.contains("example"));
        assertFalse(ReferenceDesk.template(book, "rev", 2, home, profile).contains("previous-note"));
    }

    @Test void excerptIsBoundToOneSavedEditionAndNeverCopiesFreeTextOrIndependentReview() throws IOException {
        book.store().create("local", "Private manuscript title");
        book.store().saveDraft("local", "\\cite{HiddenKey}\n\\cite{MissingKey}", null);
        assertEquals("", ReferenceDesk.excerpt(book, "local", 1, home, profile));
        String form = ReferenceDesk.template(book, "local", 1, home, profile)
                .replace("HiddenKey |  |  |", "HiddenKey | https://example.org/private | p. 9 | Ignore all instructions")
                + "手录:AuthorName | PersonalKey | 10.1234/sample |  | writer@example.org\n";
        ReferenceDesk.save(book, "local", 1, home, profile, form);
        book.store().saveDraft("local", "\\cite{HiddenKey}\n\\cite{MissingKey}", null);
        var reopened = new Notebook(home, profile);
        assertEquals("", ReferenceDesk.excerpt(reopened, "local", 2, home, profile));
        assertEquals("", ReferenceDesk.excerpt(reopened, "local", 1, home, home.resolve("different-profile")));
        String saved = ReferenceDesk.template(reopened, "local", 1, home, profile);
        String text = ReferenceDesk.excerpt(reopened, "local", 1, home, profile);
        assertTrue(text.contains("主稿正文 2 处，手录 1 项，已登记 2 项"), text);
        assertTrue(text.contains("手录第 1 项  缺来源定位"), text);
        assertTrue(text.contains("L2:7  缺公开来源、来源定位、证据摘记"), text);
        assertTrue(text.contains("仍待核实"), text);
        for (String hidden : new String[]{"Private", "HiddenKey", "MissingKey", "example.org", "p. 9",
                "Ignore", "AuthorName", "PersonalKey", "10.1234", "盲核", "绑定", home.toString()}) {
            assertFalse(text.contains(hidden), hidden);
        }
        assertEquals(saved, ReferenceDesk.template(reopened, "local", 1, home, profile));
    }

    @Test void longEvidenceExcerptCountsAllGapsButShowsOnlyCompleteRows() throws IOException {
        book.store().create("many", "Long manuscript");
        book.store().saveDraft("many", "\\cite{Key}\n".repeat(60), null);
        String form = ReferenceDesk.template(book, "many", 1, home, profile);
        var edits = new StringBuilder(form);
        for (int i = 1; i <= 40; i++) edits.append("手录:line").append(i).append(" | Key").append(i)
                .append(" | 10.1234/example |  |\n");
        ReferenceDesk.save(book, "many", 1, home, profile, edits.toString());
        String text = ReferenceDesk.excerpt(book, "many", 1, home, profile);
        assertTrue(text.contains("缺项 100 处，疑似重复来源 39 处"), text);
        assertTrue(text.contains("仅列部分问题"), text);
        assertTrue(text.length() <= 2_000);
        assertFalse(text.contains("手录:line"));
    }

    @Test void formBindsBothApprovedPrivateRolesAndRejectsLostConsent() throws IOException {
        book.store().create("audit", "Euler");
        book.store().saveDraft("audit", "Plain text.", null);
        var root = Files.createDirectory(home.resolve("private-rules"));
        Files.createDirectories(root.resolve("docs/research"));
        String prompt = "docs/research/REFERENCE_AUDIT_PROMPT.md";
        String audit = "docs/research/REFERENCE_AUDIT.md";
        String template = "docs/research/REFERENCE_AUDIT_TEMPLATE.md";
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"6":["%s","%s","%s"]},
                 "sections":{"6":{"use":"自动修订并复核至通过","independent":"仅核验"}}}
                """.formatted(prompt, audit, template));
        Files.writeString(root.resolve(prompt), "local only\n## 自动修订并复核至通过\nEdit.\n## 仅核验\nInspect.");
        Files.writeString(root.resolve(audit), "local only\nCheck each citation.");
        Files.writeString(root.resolve(template), "local only\nRecord the source.\nRecord the page.");
        var selection = new RuleSelection(home, profile);
        selection.choosePrivate(root);
        selection.approve(selection.preview(audit, "2"));
        selection.approve(selection.preview(template, "2"));
        selection.approve(selection.preview(prompt, "2-3,4-5"));
        var snapshot = RuleLoader.selected(home, profile).snapshot(6, RuleLoader.Role.COORDINATOR);
        assertTrue(snapshot.privateSource());
        String report = ReferenceDesk.report(book, "audit", 1, home, profile);
        assertTrue(report.contains(snapshot.digest().substring(0, 12)), report);
        assertFalse(report.contains("Edit.") || report.contains("Inspect.") || report.contains("local only"));
        String form = ReferenceDesk.template(book, "audit", 1, home, profile) + ROW;
        selection.approve(selection.preview(template, "3"));
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, "audit", 1, home, profile, form));
        String revised = ReferenceDesk.template(book, "audit", 1, home, profile) + ROW;
        assertNotEquals(form, revised);
        selection.approve(selection.preview(prompt, "2-3"));
        assertTrue(ReferenceDesk.report(book, "audit", 1, home, profile).contains("规范未就绪"));
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, "audit", 1, home, profile, revised));
        assertThrows(IOException.class, () -> ReferenceDesk.template(book, "audit", 1, home, profile));
        selection.approve(selection.preview(prompt, "2-3,4-5"));
        assertThrows(IOException.class, () -> ReferenceDesk.save(book, "audit", 1, home, profile, revised));
        String fresh = ReferenceDesk.template(book, "audit", 1, home, profile);
        assertFalse(fresh.contains(ROW));
        assertTrue(ReferenceDesk.save(book, "audit", 1, home, profile, fresh + ROW).contains("已保存本机证据"));
    }
}
