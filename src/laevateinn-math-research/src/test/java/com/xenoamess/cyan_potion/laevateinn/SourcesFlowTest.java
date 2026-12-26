package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class SourcesFlowTest {
    @Test void confirmationIsBoundToOnePaperEvenWhenTheDraftAndSourceAreIdentical(@TempDir Path home)
            throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String first = start(notebook, "Counting vertices");
        String other = start(notebook, "Counting edges");
        assertEquals(notebook.store().readVersion(first, 1), notebook.store().readVersion(other, 1));
        Path head = notebook.store().open(first).directory().resolve(".git/refs/heads/master");
        String commit = Files.readString(head);
        Path pdf = home.resolve("前作 私人批注.pdf");
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            document.addPage(new PDPage());
            document.save(pdf.toFile());
        }
        byte[] original = Files.readAllBytes(pdf);

        for (String paper : new String[]{first, other}) {
            String form = StudioAssistantActions.template("sources", notebook, paper, 1, home, profile)
                    .replace("编号=\n", "编号=S1\n")
                    .replace("题名=\n", "题名=私人讲义\n")
                    .replace("来源=\n", "来源=图论研讨班\n")
                    .replace("版本=\n", "版本=v3\n")
                    .replace("用途=\n", "用途=核对路径的定义\n")
                    .replace("页码=\n", "页码=1\n")
                    .replace("PDF=\n", "PDF=\"" + pdf + "\"\n");
            String receipt = StudioAssistantActions.save("sources", notebook, paper, 1, home, profile, form);
            assertTrue(receipt.contains("已登记 S1"), receipt);
        }

        String update = StudioAssistantActions.template("sources", notebook, first, 1, home, profile)
                .replace("编号=\n", "编号=S1\n").replace("页码=\n", "页码=2\n");
        String prompt = StudioAssistantActions.save("sources", notebook, first, 1, home, profile, update);
        assertTrue(prompt.contains("第 1 页改为第 2 页"), prompt);
        String code = prompt.lines().filter(line -> line.startsWith("确认码=")).findFirst().orElseThrow();
        String confirmed = update.replace("确认码=\n", code + "\n");
        String mismatch = StudioAssistantActions.save("sources", notebook, other, 1, home, profile, confirmed);
        assertTrue(mismatch.contains("仍保留"), mismatch);
        assertTrue(StudioAssistantActions.report("sources", notebook, first, 1, home, profile).contains("第 1 页，共 2 页"));
        String changed = StudioAssistantActions.save("sources", notebook, first, 1, home, profile, confirmed);
        assertTrue(changed.contains("已登记 S1"), changed);

        var reopened = new Notebook(home, profile);
        String report = StudioAssistantActions.report("sources", reopened, first, 1, home, profile);
        assertTrue(report.contains("第 2 页，共 2 页"), report);
        assertTrue(report.contains("内容一致"), report);
        assertFalse(report.contains(pdf.getFileName().toString()));
        assertFalse(report.contains("私人讲义"));
        String editor = StudioAssistantActions.template("sources", reopened, first, 1, home, profile);
        assertTrue(editor.contains("私人讲义 · 图论研讨班 · v3 · 核对路径的定义 · 第 2 页"), editor);
        assertFalse(editor.contains(pdf.toString()));
        String unchanged = StudioAssistantActions.report("sources", reopened, other, 1, home, profile);
        assertTrue(unchanged.contains("第 1 页，共 2 页"), unchanged);
        assertArrayEquals(original, Files.readAllBytes(pdf));
        assertEquals(commit, Files.readString(head), "Private PDF registrations must stay out of paper history");
    }

    private static String start(Notebook notebook, String topic) throws IOException {
        var card = notebook.topics().add(topic, topic + " on a finite path");
        String id = notebook.start(card.id(), "stable").id();
        notebook.saveDraft(id, 0, "Paths", "A path on n vertices has n - 1 edges.");
        return id;
    }
}
