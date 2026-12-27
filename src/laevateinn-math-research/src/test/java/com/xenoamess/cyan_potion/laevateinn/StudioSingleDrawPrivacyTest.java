package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Only the local reviewer runs. Capture the single search at its dispatch boundary. */
class StudioSingleDrawPrivacyTest {
    @Test void importedPdfNamesStayLocalDuringSingleDrawDeduplication(@TempDir Path root) throws Exception {
        String filename = "Private filename fixture";
        var source = Files.createDirectory(root.resolve("private-folder")).resolve(filename + ".PDF");
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            var info = document.getDocumentInformation();
            info.setTitle("Private document title");
            info.setAuthor("Private document author");
            info.setCustomMetadataValue("Contact", "private@example.invalid");
            document.save(source.toFile());
        }
        var profile = root.resolve("profile");
        var shelf = root.resolve("shelf");
        var writer = new Notebook(Path.of(""), profile, shelf);
        var imported = writer.importPdf(source);
        var ordinary = writer.topics().add("Finite paths", "Which paths have even length?");
        writer.start(ordinary.id(), "");
        var notebook = new Notebook(Path.of(""), profile, shelf);
        assertEquals(Notebook.Kind.IMPORTED, notebook.kind(imported.id()));

        var sent = new ArrayList<String>();
        var owner = UUID.randomUUID();
        var draw = new TopicDraw(notebook.topics(), owner, shelf, 1, "Graphs", Map.of(),
                notebook.topicShelf(), () -> true, request -> {
                    sent.add(request);
                    return """
                            {"cutoff":"2026-01-01","candidates":[{"title":"%s","question":"Count the leaves.",
                             "field":"Graphs","source":"https://example.invalid/trees","overlap":"clear",
                             "confidence":"中","decision":"未入选","reason":"需复核","condition":"检查推广",
                             "evidence":"第 2 节","points":[4,4,4,4,4,4,4,4]}]}
                            """.formatted(filename);
                }, 1);
        var result = draw.run(draw.preview(), ignored -> {});
        assertEquals(1, sent.size(), result.message());
        String request = sent.getFirst();
        assertEquals(draw.preview(), request);
        assertEquals(1, result.batch().registered());
        assertTrue(result.batch().cards().isEmpty());
        assertTrue(result.batch().issues().stream().anyMatch(issue -> issue.contains("与已知论文重复")));
        assertFalse(request.contains("private-folder"));
        assertFalse(request.contains("Private document title"));
        assertFalse(request.contains("Private document author"));
        assertFalse(request.contains("private@example.invalid"));
        assertFalse(request.contains(filename), "The filename of a local PDF must not become a search title");
        assertEquals(List.of(ordinary.title()), notebook.topicShelf().titles());
        var excluded = notebook.topicShelf().localExclusions();
        assertTrue(excluded.contains(filename));
        notebook.topics().rememberShelf(excluded);

        // Reopen the interrupted batch for preview only. Neither the rejected candidate nor
        // the local deduplication archive belongs in the next request.
        var reopened = new Notebook(Path.of(""), profile, shelf);
        var preview = new TopicDraw(reopened.topics(), owner, shelf, 1, "Graphs", Map.of(),
                reopened.topicShelf(), () -> true, requestBody -> fail("Preview must remain offline"), 1).preview();
        assertFalse(preview.contains(filename));
        for (var digest : Files.readAllLines(profile.resolve("topic-history/known-v1.sha256"))) {
            assertFalse(preview.contains(digest));
        }
    }

    @Test void missingOrUnreadableImportRecordsDoNotAuthorizeFilenameDisclosure(@TempDir Path root) throws Exception {
        var notebook = new Notebook(root, root.resolve("profile"));
        var incomplete = notebook.store().create("pending", "Unconfirmed local alias");
        assertTrue(notebook.topicShelf().titles().isEmpty());
        assertTrue(notebook.topicShelf().localExclusions().contains(incomplete.title()));
        notebook.store().saveEvidence(incomplete.id(), "research/workflow/state.json", new byte[]{'{'});
        assertTrue(notebook.topicShelf().titles().isEmpty());
        assertTrue(notebook.topicShelf().localExclusions().contains(incomplete.title()));
    }
}
