package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class StudioArticleTest {
    private static final StudioCanvas.Control BUTTON = new StudioCanvas.Control("edit", 500, 300, 180, 48, true);
    @TempDir Path home;
    private final StudioArticle editor = new StudioArticle();
    private record Input(String caption, String initial, Consumer<String> accept) { }
    private final ArrayDeque<Input> dialogs = new ArrayDeque<>();
    private ResearchSession s;
    private String id;
    private int opened;

    @BeforeEach void desk() throws IOException {
        s = new ResearchSession(home, home.resolve("profile"), true);
        s.editor = (title, initial, accept) -> dialogs.add(new Input(title, initial, accept));
        s.execute("press", JSON.createObjectNode().put("id", "pool"));
        s.execute("add_topic", JSON.createObjectNode().put("title", "Sums").put("question", "Can we pair terms?"));
        s.execute("press", JSON.createObjectNode().put("id", "start"));
        id = s.paper.id();
    }

    @AfterEach void close() {
        if (s != null) s.close();
    }

    private void display(Paper paper) {
        s.paper = paper;
        s.edition = paper.versions().size();
    }

    private Input request(boolean formal) throws IOException {
        editor.request(s, formal, BUTTON, paper -> {
            opened++;
            display(paper);
        });
        assertEquals(1, dialogs.size(), () -> s.message);
        return dialogs.remove();
    }

    private Input click(String id) {
        localClick(id);
        assertEquals(1, dialogs.size(), () -> s.message);
        return dialogs.remove();
    }

    private void localClick(String id) {
        if ((id.equals("edit") || id.equals("compile_article")) && !s.manuscriptTools) {
            s.execute("press", JSON.createObjectNode().put("id", "paper_tools"));
            s.execute("press", JSON.createObjectNode().put("id", "manuscript"));
            assertTrue(s.manuscriptTools);
        }
        var button = s.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        var args = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", args));
        assertTrue(dialogs.isEmpty());
        assertTrue(s.input("ui_click", args).path("ok").asBoolean(), () -> s.message);
    }

    private void confirm(Input input, String value) throws Exception {
        input.accept.accept(value);
        long start = System.nanoTime();
        do {
            s.tick();
            if (!s.researchInProgress()) return;
            Thread.sleep(10);
        } while (System.nanoTime() - start < Duration.ofSeconds(60).toNanos());
        fail("Local manuscript operation timed out");
    }

    @Test void confirmedQuickNotesAndFormalRevisionsUseDifferentArchives() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX required");
        var run = s.run;
        String notes = "Finite sums\n# Proof\nPair the first and last terms.";
        var quick = click("edit");
        assertTrue(quick.caption.contains("快速笔记") && quick.caption.contains("不编译"));
        assertTrue(quick.initial.isEmpty());
        assertEquals(0, s.notebook.store().open(id).versions().size());
        confirm(quick, notes);
        assertEquals(1, s.edition, () -> s.message);
        assertFalse(StudioArticle.isArticle(s.notebook, s.paper, 1));
        assertFalse(s.notebook.articleBuildVerified(id, 1));

        var formal = click("compile_article");
        assertEquals(notes, formal.initial);
        assertTrue(formal.caption.contains("pdfLaTeX") && formal.caption.contains("确认"));
        assertEquals(1, s.notebook.store().open(id).versions().size());
        String text = notes + "\n\\[\\sum_{k=1}^n k = \\frac{n(n+1)}{2}.\\]";
        confirm(formal, text);
        assertEquals(2, s.edition, () -> s.message);
        assertTrue(s.notebook.articleBuildVerified(id, 2));
        assertTrue(StudioArticle.isArticle(s.notebook, s.paper, 2));
        assertThrows(IOException.class, () -> StudioArticle.checkQuick(s.notebook, s.paper, 2));
        assertThrows(IllegalArgumentException.class, () -> s.execute("save_draft",
                JSON.createObjectNode().put("title", "Fallback").put("body", "A new note.")));
        editor.request(s, false, BUTTON, ignored -> fail());
        assertTrue(dialogs.isEmpty());
        assertTrue(s.message.contains("正式"));

        var revision = click("edit");
        assertTrue(revision.caption.contains("正式排版"));
        assertEquals(text, revision.initial);
        String amended = text + "\nThis also holds for $n=0$.";
        confirm(revision, amended);
        assertEquals(3, s.edition, () -> s.message);
        assertTrue(s.notebook.articleBuildVerified(id, 3));
        s.screen = ResearchSession.Screen.PAPER_TOOLS;
        assertEquals(amended, request(true).initial);
        assertEquals(run, s.notebook.run(id).orElseThrow());
    }

    @Test void realCompilerFailureKeepsTheOriginalAndReturnsTheUncommittedText() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX required");
        String original = "Pairing\nWe pair the terms.";
        confirm(request(true), original);
        assertTrue(s.notebook.articleBuildVerified(id, 1), () -> s.message);
        Path head = s.paper.directory().resolve(".git/refs/heads/master");
        String prior = Files.readString(head);
        String broken = "Pairing\n# Proof\nWe pair the terms.\nThe private observation is $\\frac{1}$.";
        confirm(request(true), broken);
        assertEquals(1, opened);
        assertEquals(prior, Files.readString(head));
        assertEquals(1, s.notebook.store().open(id).versions().size());
        assertTrue(s.notebook.articleBuildVerified(id, 1));
        assertFalse(s.message.contains("private") || s.message.contains(home.toString()));
        assertTrue(s.message.contains("正文第 3 行"), () -> s.message);
        var retry = request(true);
        assertEquals(broken, retry.initial);
        assertTrue(retry.caption.contains("正文第 3 行"));
        assertTrue(retry.caption.contains("第 1 版与未保存稿对照"));
        assertTrue(retry.caption.contains("+ 正文 1  # Proof"));
        assertTrue(retry.caption.contains("+ 正文 3  The private observation"));
        assertFalse(retry.caption.contains("We pair the terms."));
        confirm(retry, broken.replace("\\frac{1}", "\\frac{1}{2}"));
        assertEquals(2, opened, () -> s.message);
        assertTrue(s.notebook.articleBuildVerified(id, 2));
    }

    @Test void formalArticleBeyondTheImportPageLimitOpensAndSearchesThroughTheLastPage() throws Exception {
        assumeTrue(TexCompiler.available(), "Local pdfLaTeX required");
        String body = "Private term $1+1=2$.\n\n".repeat(20_000) + "Concluding tally.";
        confirm(click("compile_article"), "Pairing\n" + body);
        assertTrue(s.formalArticle && s.pages > 300, () -> s.message);
        assertFalse(s.message.contains("Private") || s.message.contains(home.toString()));
        assertEquals(body, s.notebook.draft(id).orElseThrow().body());
        assertTrue(s.notebook.articleBuildVerified(id, 1));
        assertTrue(s.execute("press", JSON.createObjectNode().put("id", "reader")).path("ok").asBoolean());
        confirm(click("reader_find"), "Concluding tally");
        assertEquals(1, s.state().path("matchingPages").asInt(), () -> s.message);
        assertEquals(s.pages - 1, s.page);
        assertNotNull(s.pdf);
    }

    @Test void failedComparisonIsOnlyInThePrivateFormAndPagingDoesNotSaveOrChangeItsText() throws Exception {
        String original = "First.\nSaved paragraph.\nLast.";
        s.execute("save_draft", JSON.createObjectNode().put("title", "Pairing").put("body", original));
        String broken = "Revised title\nFirst.\nPrivate $unfinished\nLast.";
        confirm(click("compile_article"), broken);
        var restored = click("compile_article");
        assertEquals(broken, restored.initial);
        assertTrue(restored.caption.contains("− 标题  Pairing"));
        assertTrue(restored.caption.contains("+ 标题  Revised title"));
        assertTrue(restored.caption.contains("− 正文 2  Saved paragraph."));
        assertTrue(restored.caption.contains("+ 正文 2  Private $unfinished"));
        assertFalse(restored.caption.contains("First.") || restored.caption.contains("Last."));
        s.nativeEditor();
        s.nativeCapture(() -> fail("Local comparison must stay masked"));
        localClick("compile_article");
        byte[] mask = s.screenshot();
        localClick("form_next");
        assertArrayEquals(mask, s.screenshot());
        String state = s.state().toString();
        assertFalse(state.contains("Saved paragraph") || state.contains("Private") || state.contains("Revised title"));
        localClick("form_back");
        localClick("form_article_error");
        localClick("form_cancel");
        assertFalse(s.formOpen());
        assertEquals(new Notebook.Draft("Pairing", original), s.notebook.draft(id).orElseThrow());
        assertEquals(1, s.notebook.store().open(id).versions().size());
        s.editor = (title, initial, accept) -> dialogs.add(new Input(title, initial, accept));
        assertEquals(broken, click("compile_article").initial);
    }

    @Test void comparisonPreservesLineNumbersAcrossBlankLinesDeletionAndLongParagraphs() {
        String prefix = "𝑥".repeat(128);
        String notes = StudioArticleComparison.notes(7,
                "Title\r\nA\r\n\r\nB\r\nOld\r\nSame\r\n" + prefix + "A.",
                "Title\nA\nB\nSame\n" + prefix + "B.");
        assertTrue(notes.contains("− 正文 2  （空行）"));
        assertTrue(notes.contains("− 正文 4  Old"));
        assertTrue(notes.contains("− 正文 6  …") && notes.contains("A."));
        assertTrue(notes.contains("+ 正文 4  …") && notes.contains("B."));
        assertEquals(1, notes.split("− 正文 6", -1).length - 1);
        assertFalse(notes.contains("Same"));
        assertTrue(StudioArticleComparison.notes(1, "Title\nA\n", "Title\nA").contains("末尾换行"));
        String large = StudioArticleComparison.notes(1, "Title\n" + "Same\n".repeat(22000) + "A",
                "Title\n" + "Same\n".repeat(22000) + "B");
        assertTrue(large.contains("仅列首个不同位置") && large.contains("+ 正文 22001  B"));
        assertTrue(StudioArticleComparison.notes(1, "Title\n", "Title\n" + "X\n".repeat(50)).contains("仅列前 24 组"));
    }

    @Test void latestVersionWinsAndTheOldInputIsAvailableOnlyForCopying() throws Exception {
        var edit = request(true);
        var other = new Notebook(home, home.resolve("profile"));
        var latest = other.saveDraft(id, 0, "New", "A different observation.");
        String unsaved = "Late title\nMy unsaved observations.";
        confirm(edit, unsaved);
        assertEquals(0, opened);
        display(latest);
        var recovery = request(true);
        assertEquals(unsaved, recovery.initial);
        assertTrue(recovery.caption.contains("复制"));
        assertFalse(recovery.caption.contains("未保存稿对照"));
        confirm(recovery, unsaved);
        assertEquals(0, opened);
        assertEquals("New\nA different observation.", request(true).initial);
        assertEquals(latest, other.store().open(id));
    }

    @Test void historicalEditAndOutstandingRequestsCannotAppendAnEdition() throws Exception {
        display(s.notebook.saveDraft(id, 0, "First", "First edition."));
        display(s.notebook.saveDraft(id, 1, "Next", "Second edition."));
        s.edition = 1;
        editor.request(s, true, BUTTON, ignored -> fail());
        assertTrue(dialogs.isEmpty());
        assertThrows(IOException.class, () -> StudioArticle.checkQuick(s.notebook, s.paper, 1));
        s.edition = 2;
        var edit = request(true);
        var pending = s.run.dispatch("rev2", "rules").pause();
        s.notebook.saveRun(id, pending);
        confirm(edit, "Stale\nDo not compile.");
        s.run = pending;
        editor.request(s, true, BUTTON, ignored -> fail());
        assertTrue(dialogs.isEmpty());
        assertThrows(IOException.class, () -> StudioArticle.checkQuick(s.notebook, s.paper, 2));
        assertEquals(0, opened);
        assertEquals(2, s.notebook.store().open(id).versions().size());
    }

    @Test void badFormAndRejectedCommandsNeverBecomeNotesOrLeakToAnotherPaper() throws Exception {
        confirm(request(true), "Missing body");
        var retry = request(true);
        assertEquals("Missing body", retry.initial);
        String unsafe = "Test\nCheck $\\input{no}$ now.";
        confirm(retry, unsafe);
        assertTrue(s.message.contains("正文第 1 行"), () -> s.message);
        assertTrue(request(false).initial.isEmpty());
        assertEquals(unsafe, request(true).initial);
        assertEquals(0, opened);
        assertTrue(s.notebook.store().open(id).versions().isEmpty());
        var second = s.notebook.topics().add("Paths", "Is there a cycle?");
        display(s.notebook.start(second.id(), null));
        s.run = s.notebook.run(s.paper.id()).orElseThrow();
        var other = request(true);
        assertTrue(other.initial.isEmpty());
        assertFalse(other.caption.contains("报错位置"));
    }
}
