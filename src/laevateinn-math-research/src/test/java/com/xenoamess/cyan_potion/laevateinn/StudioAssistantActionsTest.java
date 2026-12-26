package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioAssistantActionsTest {
    @Test void aFunctionTypeIsNotAFileLocation() throws IOException {
        String formula = "$f:\\mathbb{R}\\to\\mathbb{R}$";
        assertEquals(formula, StudioAssistantActions.checkedExcerpt(formula));
        assertThrows(IOException.class, () -> StudioAssistantActions.checkedExcerpt(formula + " D:\\paper\\draft.tex"));
    }

    @TempDir Path home;

    @Test void namesAreStableAndUnknownAssistantsAreRejected() {
        assertEquals("前作对照", StudioAssistantActions.title("prior"));
        assertEquals("研究经验", StudioAssistantActions.title("lessonsdesk"));
        assertEquals("修订说明", StudioAssistantActions.title("revisiondesk"));
        assertThrows(IllegalArgumentException.class, () -> StudioAssistantActions.title("helper_prior"));
        assertThrows(IllegalArgumentException.class, () -> StudioAssistantActions.title(null));
    }

    @Test void rejectsSensitiveExcerptsWithoutReturningOrEchoingFragments() throws IOException {
        String text = "第 2 版 · 定理 2\nx ≥ 1/2，查阅 https://doi.org/10.1000/example";
        assertEquals(text, StudioAssistantActions.checkedExcerpt(text));
        assertEquals("", StudioAssistantActions.checkedExcerpt("   "));
        for (String value : List.of("A@host.invalid", "x：Ｄ：＼资料", "来源 /home/private",
                "\\\\private\\notes", "密钥＝private", "英文署名：private", "0000-0000-0000-000X",
                "/work/private/notes", "https://localhost:8443/private", "000000000000000X",
                "资金和项目号=private", "Grant ID: private", "sk-proj-synthetic", "Bearer private", "ｔｏｋｅｎ＝private", "a\u200Bpi_key=private",
                "{\"access_token\":\"private\"}", "\\author{private}", "-----BEGIN PRIVATE KEY-----")) {
            var exception = assertThrows(IOException.class,
                    () -> StudioAssistantActions.checkedExcerpt(text + "\n" + value), value);
            assertFalse(exception.getMessage().contains(value));
            assertFalse(exception.getMessage().contains(text));
        }
    }

    @Test void rejectsUnknownKeysAndInvalidEditTargetsBeforeOpeningTheForm() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var store = notebook.store();
        store.create("a", "Synthetic");
        assertThrows(IOException.class, () ->
                StudioAssistantActions.template("crosspaper", notebook, "a", 0, home, profile));
        store.saveDraft("a", "synthetic", null);
        assertThrows(IOException.class, () ->
                StudioAssistantActions.report("helper_prior", notebook, "a", 1, home, profile));
        assertThrows(IOException.class, () ->
                StudioAssistantActions.template("crosspaper", notebook, "../a", 1, home, profile));
        assertThrows(IOException.class, () ->
                StudioAssistantActions.template("crosspaper", notebook, "a", 2, home, profile));
        assertThrows(IOException.class, () ->
                StudioAssistantActions.save("crosspaper", notebook, "missing", 1, home, profile, ""));
    }

    @Test void rechecksEditionAtConfirmationAndStillAllowsEarlierReports() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var other = new Notebook(home, profile);
        var store = notebook.store();
        store.create("a", "Synthetic");
        store.saveDraft("a", "first", null);
        var form = StudioAssistantActions.template("crosspaper", notebook, "a", 1, home, profile);
        assertFalse(form.isBlank());
        other.store().saveDraft("a", "second", null);

        assertThrows(IOException.class, () ->
                StudioAssistantActions.save("crosspaper", notebook, "a", 1, home, profile, form));
        assertThrows(IOException.class, () ->
                StudioAssistantActions.template("crosspaper", notebook, "a", 1, home, profile));
        assertFalse(StudioAssistantActions.report("crosspaper", notebook, "a", 1, home, profile).isBlank());
        assertThrows(IOException.class, () ->
                StudioAssistantActions.excerpt("sources", notebook, "a", 1, home, profile));
        assertThrows(IOException.class, () ->
                StudioAssistantActions.excerpt("sources", notebook, "other", 2, home, profile));
        assertEquals("", StudioAssistantActions.excerpt("sources", notebook, "a", 2, home, profile));
    }

    @Test void importedPdfBlocksSourceActionsButAllowsReadingAndPrivateAttachments() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        byte[] original = PaperPdf.draft("Synthetic", "Consider a triangle.");
        Path source = Files.write(home.resolve("Synthetic.pdf"), original);
        var paper = notebook.importPdf(source);
        String id = paper.id();
        Path archived = notebook.store().pdf(id, 1).orElseThrow();
        Path ref = paper.directory().resolve(".git/refs/heads/master");
        String head = Files.readString(ref);

        assertTrue(StudioAssistantActions.report("leandesk", notebook, id, 1, home, profile).contains("只读"));
        for (String key : List.of("leandesk", "claims", "texdesk", "refdesk", "revisiondesk")) {
            assertThrows(IOException.class, () ->
                    StudioAssistantActions.template(key, notebook, id, 1, home, profile), key);
            assertThrows(IOException.class, () ->
                    StudioAssistantActions.save(key, notebook, id, 1, home, profile, "new text"), key);
        }
        String query = StudioAssistantActions.template("crosspaper", notebook, id, 1, home, profile)
                .replace("词句=", "词句=triangle");
        String result = StudioAssistantActions.save("crosspaper", notebook, id, 1, home, profile, query);
        assertTrue(result.contains("PDF 第 1 页"), result);
        String form = StudioAssistantActions.template("letters", notebook, id, 1, home, profile);
        StudioAssistantActions.save("letters", notebook, id, 1, home, profile, form + " private note");
        String reopened = StudioAssistantActions.template("letters", notebook, id, 1, home, profile);
        assertTrue(reopened.contains("private note"));
        String excerpt = StudioAssistantActions.excerpt("letters", notebook, id, 1, home, profile);
        assertFalse(excerpt.isBlank());
        assertFalse(excerpt.contains("private note"));
        assertFalse(excerpt.contains(profile.toString()));
        assertEquals(head, Files.readString(ref));
        assertArrayEquals(original, Files.readAllBytes(archived));
        assertArrayEquals(original, Files.readAllBytes(source));

        Files.delete(archived);
        assertThrows(IOException.class, () ->
                StudioAssistantActions.save("letters", notebook, id, 1, home, profile, reopened + " changed"));
        for (String key : List.of("letters", "ideas", "preprints")) {
            assertThrows(IOException.class, () ->
                    StudioAssistantActions.template(key, notebook, id, 1, home, profile), key);
        }
        assertEquals(head, Files.readString(ref));
        assertArrayEquals(original, Files.readAllBytes(source));
    }

    @Test void savingLocalScratchSourceKeepsPapersAndProfilesIndependent() throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var other = new Notebook(home, home.resolve("other"), home.resolve("other-shelf"));
        for (var book : new Notebook[]{notebook, other}) {
            book.store().create("p", "Same title");
            book.store().saveDraft("p", "same notes", null);
        }
        String source = "theorem bridge : True := by trivial\n";
        StudioAssistantActions.save("leandesk", notebook, "p", 1, home, profile, source);
        assertNotEquals(source, StudioAssistantActions.template("leandesk", other, "p", 1, home, home.resolve("other")));
        assertEquals(source, StudioAssistantActions.template("leandesk", notebook, "p", 1, home, profile));
    }
}
