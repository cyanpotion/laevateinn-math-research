package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** The drawer belongs to a profile, while each citation comparison belongs to one archived version. */
final class BibdeskFlowTest {
    @TempDir Path home;

    @Test void pasteReopenAndCopyCitationsWithoutChangingEitherManuscript() throws IOException {
        Path profile = Files.createDirectory(home.resolve("profile"));
        var notebook = new Notebook(home, profile);
        String paths = manuscript(notebook, "Path lengths", "\\cite{Paths,Missing}\\cite{Paths}\\nocite{Trees}");
        String trees = manuscript(notebook, "Tree degrees", "\\cite{Trees}");
        String form = StudioAssistantActions.template("bibdesk", notebook, paths, 1, home, profile);
        String response = StudioAssistantActions.save("bibdesk", notebook, paths, 1, home, profile, form + """
                @article{Paths,
                    title={Length of a Path},
                    author={Example, Pat},
                    year=2026,
                    note={Private annotation}
                }
                """);
        assertTrue(response.contains("新增 1 条"), response);

        var reopened = new Notebook(home, profile);
        String pathsReport = StudioAssistantActions.report("bibdesk", reopened, paths, 1, home, profile);
        assertTrue(pathsReport.contains("库中匹配 1 个，未匹配 1 个"), pathsReport);
        assertFalse(pathsReport.contains("Paths"));
        assertFalse(pathsReport.contains("Length of a Path"));
        String treesReport = StudioAssistantActions.report("bibdesk", reopened, trees, 1, home, profile);
        assertTrue(treesReport.contains("库中匹配 0 个，未匹配 1 个"), treesReport);

        String another = StudioAssistantActions.template("bibdesk", reopened, trees, 1, home, profile);
        assertTrue(another.contains("\\cite{Paths}"));
        assertTrue(StudioAssistantActions.save("bibdesk", reopened, trees, 1, home, profile,
                another + "@book{Trees,title={Branching and Leaves}}").contains("新增 1 条"));
        Path library = profile.resolve("bibdesk/library.bib");
        byte[] saved = Files.readAllBytes(library);
        var resumed = new Notebook(home, profile);
        String citation = StudioAssistantActions.save("bibdesk", resumed, paths, 1, home, profile, "引用=Paths，Trees");
        assertTrue(citation.endsWith("\\cite{Paths,Trees}"), citation);
        String first = StudioAssistantActions.save("bibdesk", resumed, trees, 1, home, profile, "查找=Example");
        String second = StudioAssistantActions.save("bibdesk", resumed, paths, 1, home, profile, "查找=Branching");
        assertTrue(first.contains("\\cite{Paths}"));
        assertFalse(first.contains("\\cite{Trees}"));
        assertTrue(second.contains("\\cite{Trees}"));
        assertFalse(second.contains("\\cite{Paths}"));
        assertFalse(Files.readString(library).contains("Private annotation"));
        assertArrayEquals(saved, Files.readAllBytes(library));
        assertTrue(StudioAssistantActions.report("bibdesk", resumed, trees, 1, home, profile)
                .contains("库中匹配 1 个，未匹配 0 个"));
        assertEquals(pathsReport.replace("本机共 1 条", "本机共 2 条"),
                StudioAssistantActions.report("bibdesk", resumed, paths, 1, home, profile));
        for (String id : new String[]{paths, trees}) {
            assertEquals(1, resumed.store().open(id).versions().size());
            assertEquals(resumed.store().readVersion(id, 1), resumed.store().readDraft(id));
        }
        Path guest = Files.createDirectory(home.resolve("guest"));
        var other = new Notebook(home, guest);
        String separate = StudioAssistantActions.report("bibdesk", other, paths, 1, home, guest);
        assertTrue(separate.contains("库中匹配 0 个，未匹配 2 个"), separate);
        assertFalse(StudioAssistantActions.template("bibdesk", other, paths, 1, home, guest).contains("\\cite{Paths}"));
    }

    private static String manuscript(Notebook notebook, String title, String citations) throws IOException {
        var topic = notebook.topics().add(title, "Study " + title);
        String id = notebook.start(topic.id(), "stable").id();
        notebook.store().saveDraft(id, 0, "\\begin{document}\n" + citations + "\n\\end{document}", null);
        return id;
    }
}
