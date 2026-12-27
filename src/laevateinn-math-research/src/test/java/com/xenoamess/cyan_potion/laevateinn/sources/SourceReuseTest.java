package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk.Availability;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SourceReuseTest {
    private static final String ORIGIN = "https://doi.org/10.1234/trees";
    private static final String QUOTE = "Every tree is connected.";
    private static final String REFERENCE = "Example. Trees. 2025. " + ORIGIN;
    private static final String FIRST = "Trees are connected [1].\n# References\n[1] " + REFERENCE;
    private static final String REVISED = "Paths [1] and trees [2] are connected.\n# References\n"
            + "[1] Example. Paths. 2025. https://example.org/paths\n[2] " + REFERENCE;
    private static final String USE = "操作=沿用\n编号=S1";

    @TempDir Path home;
    private Notebook book;
    private Path profile, pdf;
    private String paper;

    @BeforeEach void setUp() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        pdf = Files.write(home.resolve("Private source.pdf"), PaperPdf.draft("Example", QUOTE));
        paper = register("Trees");
    }

    private String register(String topic) throws IOException {
        String id = book.start(book.topics().add(topic, "Question on " + topic).id(), "stable").id();
        book.saveDraft(id, 0, "Trees", FIRST);
        var saved = SourceDesk.save(book, id, 1, home, profile, """
                操作=登记
                编号=S1
                题名=Private title
                来源=doi:10.1234/TREES
                版本=v1
                页码=1
                PDF=%s
                """.formatted(pdf));
        assertTrue(saved.contains("已登记 S1"), saved);
        return id;
    }

    private String save(String form) throws IOException {
        return SourceDesk.save(book, paper, 2, home, profile, form);
    }

    private String confirmed(String prompt) {
        assertFalse(prompt.contains("Private"));
        assertFalse(prompt.contains(QUOTE));
        assertFalse(prompt.contains(home.toString()));
        return USE + "\n" + prompt.lines().filter(line -> line.startsWith("确认码=")).findFirst().orElseThrow();
    }

    @Test void onlyExplicitlyConfirmedPointerSurvivesRenumberingAndRestart() throws IOException {
        book.saveDraft(paper, 1, "Trees revised", REVISED);
        Path head = book.store().open(paper).directory().resolve(".git/refs/heads/master");
        String commit = Files.readString(head);
        String form = SourceDesk.template(book, paper, 2, home, profile);
        assertTrue(form.contains("上版登记") && form.contains("S1") && form.contains("操作=沿用"));
        assertFalse(form.contains(pdf.toString()));
        String prompt = save(form.replace("操作=登记", "操作=沿用").replace("编号=\n", "编号=S1\n"));
        assertTrue(prompt.contains("第 1 版到第 2 版") && prompt.contains("第 1 页"), prompt);
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 2, profile, ORIGIN));
        assertTrue(SourceDesk.excerpt(book, paper, 2, home, profile).isEmpty());
        assertTrue(save(confirmed(prompt) + "\n页码=1").contains("另行登记"));
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 2, profile, ORIGIN));
        assertTrue(save(confirmed(prompt)).contains("已沿用 S1"));
        assertTrue(save(confirmed(prompt)).contains("未覆盖"));
        var reopened = new Notebook(home, profile);
        assertEquals(Availability.READY, SourceDesk.probe(reopened, paper, 2, profile, ORIGIN));
        assertTrue(SourceDesk.matchQuote(reopened, paper, 2, profile, ORIGIN, QUOTE).orElseThrow().endsWith("#page=1"));
        assertTrue(SourceDesk.report(reopened, paper, 1, home, profile).contains("S1"));
        assertEquals(commit, Files.readString(head));
        assertFalse(SourceDesk.excerpt(reopened, paper, 2, home, profile).contains(QUOTE));
    }

    @Test void confirmationCannotAuthorizeAnotherPaperProfileOrLaterEdition() throws IOException {
        String other = register("Paths");
        book.saveDraft(paper, 1, "Trees revised", REVISED);
        book.saveDraft(other, 1, "Trees revised", REVISED);
        String confirm = confirmed(save(USE));
        assertTrue(SourceDesk.save(book, other, 2, home, profile, confirm).contains("尚未沿用"));
        assertEquals(Availability.MISSING, SourceDesk.probe(book, other, 2, profile, ORIGIN));
        assertTrue(SourceDesk.save(book, paper, 2, home, home.resolve("another"), confirm).contains("上版没有"));
        book.saveDraft(paper, 2, "Third", REVISED + "\n");
        assertThrows(IOException.class, () -> save(confirm));
        assertTrue(SourceDesk.save(book, paper, 3, home, profile, confirm).contains("上版没有"));
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 3, profile, ORIGIN));
    }

    @Test void changedDigestBetweenPreviewAndApprovalCannotBeRebound() throws IOException {
        book.saveDraft(paper, 1, "Trees revised", REVISED);
        String confirm = confirmed(save(USE));
        var modified = Files.getLastModifiedTime(pdf);
        byte[] bytes = Files.readAllBytes(pdf);
        bytes[bytes.length - 1] ^= 1;
        Files.write(pdf, bytes);
        Files.setLastModifiedTime(pdf, modified);
        assertTrue(save(confirm).contains("已变"));
        Files.delete(pdf);
        assertTrue(save(confirm).contains("无法核对"));
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 2, profile, ORIGIN));
    }

    @Test void sameUrlWithChangedBibliographyRequiresRegistrationFromTheOriginal() throws IOException {
        book.saveDraft(paper, 1, "Trees revised", REVISED.replace("Trees. 2025", "Trees. 2026"));
        String rejected = save(USE);
        assertTrue(rejected.contains("重新登记"), rejected);
        assertFalse(rejected.contains("确认码="));
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 2, profile, ORIGIN));
    }

    @Test void duplicateBibliographyDoesNotSelectOneWorkAtTheSameUrl() throws IOException {
        book.saveDraft(paper, 1, "Trees revised", REVISED + "\n[3] Example. New trees. 2026. " + ORIGIN);
        assertTrue(save(USE).contains("重新登记"));
        assertEquals(Availability.MISSING, SourceDesk.probe(book, paper, 2, profile, ORIGIN));
    }

    @Test void originalConfirmationCannotOverrideAnotherFileForTheSameOrigin() throws IOException {
        book.saveDraft(paper, 1, "Trees revised", REVISED);
        String confirm = confirmed(save(USE));
        Path other = Files.write(home.resolve("Other.pdf"), PaperPdf.draft("Another", "Different source text."));
        assertTrue(save("""
                操作=登记
                编号=S2
                题名=Another
                来源=%s
                版本=v2
                页码=1
                PDF=%s
                """.formatted(ORIGIN, other)).contains("已登记 S2"));
        assertTrue(save(confirm).contains("不同的文件或版本"));
        assertEquals(Availability.READY, SourceDesk.probe(book, paper, 2, profile, ORIGIN));
        assertTrue(SourceDesk.matchQuote(book, paper, 2, profile, ORIGIN, QUOTE).isEmpty());
    }
}
