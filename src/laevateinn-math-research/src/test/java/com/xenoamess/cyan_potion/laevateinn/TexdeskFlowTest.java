package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class TexdeskFlowTest {
    @TempDir Path root;

    @Test void identicalNotebookTextDoesNotLetAnEditorCrossPapersAfterRestart() throws IOException {
        Path home = root.resolve("game");
        Path profile = root.resolve("profile");
        Path library = root.resolve("private-library");
        var notebook = new Notebook(home, profile, library);
        var a = notebook.start(notebook.topics().add("Paths A", "Count vertices.").id(), "stable");
        var b = notebook.start(notebook.topics().add("Paths B", "Count edges.").id(), "stable");
        for (var paper : new String[]{a.id(), b.id()}) {
            notebook.saveDraft(paper, "Paths", "Preliminary counting notes.");
        }
        String original = notebook.store().readVersion(a.id(), 1);
        assertEquals(original, notebook.store().readVersion(b.id(), 1));
        var run = notebook.run(a.id());
        Path history = Path.of(".git/refs/heads/master");
        String beforeA = Files.readString(a.directory().resolve(history));
        String beforeB = Files.readString(b.directory().resolve(history));
        String editor = StudioAssistantActions.template("texdesk", notebook, a.id(), 1, home, profile);
        assertTrue(editor.endsWith(original));
        String tex = """
                \\documentclass{article}
                \\begin{document}
                An anonymous path with $n$ vertices has $n-1$ edges.
                \\end{document}
                """;
        String form = editor.substring(0, editor.indexOf('\n')) + "\r\n" + tex;
        String wrongPaper = StudioAssistantActions.save("texdesk", notebook, b.id(), 1, home, profile, form);
        assertTrue(wrongPaper.contains("未保存"), wrongPaper);
        String saved = StudioAssistantActions.save("texdesk", notebook, a.id(), 1, home, profile, form);
        assertTrue(saved.contains("本地 Git"), saved);
        assertNotEquals(beforeA, Files.readString(a.directory().resolve(history)));
        assertEquals(beforeB, Files.readString(b.directory().resolve(history)));

        var reopened = new Notebook(home, profile, library);
        String report = StudioAssistantActions.report("texdesk", reopened, a.id(), 1, home, profile);
        String relative = report.lines().filter(s -> s.startsWith("research/texdesk/v001/r0001-"))
                .findFirst().orElseThrow(() -> new AssertionError(report));
        assertTrue(saved.contains(relative));
        assertTrue(report.contains("未编译"));
        assertFalse(report.contains("anonymous path"));
        assertFalse(report.contains(library.toString()));
        assertEquals(tex, Files.readString(a.directory().resolve(relative)));
        String restored = StudioAssistantActions.template("texdesk", reopened, a.id(), 1, home, profile);
        assertEquals(tex, restored.substring(restored.indexOf('\n') + 1));
        assertEquals(original, reopened.store().readVersion(a.id(), 1));
        assertEquals(run, reopened.run(a.id()));
        assertTrue(StudioAssistantActions.template("texdesk", reopened, b.id(), 1, home, profile).endsWith(original));
        assertTrue(StudioAssistantActions.report("texdesk", reopened, b.id(), 1, home, profile).contains("尚无手写"));
        assertFalse(Files.exists(b.directory().resolve("research/texdesk")));
    }
}
