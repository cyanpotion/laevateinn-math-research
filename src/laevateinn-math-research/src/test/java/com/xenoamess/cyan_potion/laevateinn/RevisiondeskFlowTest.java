package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RevisiondeskFlowTest {
    private static final String KEY = "revisiondesk";
    private static final String COMMENT = "Please state the hypothesis on n.";
    private static final String RESPONSE = "We now specify the minimum path order.";
    private static final String SUMMARY = "拟修改 1 条，拟保留 1 条，待处理 0 条";

    @Test
    void authorCompletesPrivateRepliesAcrossRestartWithoutRebindingToAnotherPaper(@TempDir Path home)
            throws IOException {
        Path profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        // Identical manuscript text and edition numbers must not make the two bindings interchangeable.
        String paper = makePaper(notebook, "first");
        String other = makePaper(notebook, "second");
        String form = StudioAssistantActions.template(KEY, notebook, paper, 2, home, profile);
        assertTrue(form.contains("对照版=1"));
        String partial = form.replace("意见=\n", "意见=" + COMMENT + "\n");
        String saved = StudioAssistantActions.save(KEY, notebook, paper, 2, home, profile, partial);
        assertTrue(saved.contains("[R1.1]  待裁定"), saved);
        assertFalse(saved.contains(COMMENT));

        var reopened = new Notebook(home, profile);
        String pending = StudioAssistantActions.template(KEY, reopened, paper, 2, home, profile);
        assertTrue(pending.contains(COMMENT));
        String confirmed = pending.replace("处理=待定", "处理=修改")
                .replace("回复=\n", "回复=" + RESPONSE + "\n")
                .replace("说明=\n", "说明=We added the lower bound on n.\n")
                .replace("原行=\n", "原行=1\n").replace("新行=\n", "新行=1\n")
                .replace("定位=\n", "定位=Lemma 1.\n") + """
                [R2.1]
                意见=Can the example be removed?
                处理=保留
                回复=We retained the boundary case.
                说明=It illustrates equality when n is two.
                原行=2
                新行=2
                定位=Example 1.
                """;
        assertTrue(StudioAssistantActions.save(KEY, reopened, other, 2, home, profile, confirmed)
                .startsWith("未保存"));
        String result = StudioAssistantActions.save(KEY, reopened, paper, 2, home, profile, confirmed);
        assertTrue(result.contains(SUMMARY), result);
        assertFalse(result.contains(RESPONSE));

        var restored = new Notebook(home, profile);
        String report = StudioAssistantActions.report(KEY, restored, paper, 2, home, profile);
        assertTrue(result.endsWith(report));
        assertFalse(report.contains(COMMENT));
        assertFalse(StudioAssistantActions.template(KEY, restored, other, 2, home, profile).contains(COMMENT));
        assertTrue(StudioAssistantActions.report(KEY, restored, other, 2, home, profile).contains("尚未录入意见"));
        String editable = StudioAssistantActions.template(KEY, restored, paper, 2, home, profile);
        assertTrue(editable.contains(RESPONSE));
        String letter = Files.readString(profile.resolve("revisiondesk/paper-" + paper
                + "-v2/2/Response-to-Reviewers.txt"));
        assertTrue(letter.contains(RESPONSE));
        assertTrue(letter.contains("We retained the boundary case."));
        assertFalse(letter.contains("[Pending]"));
        assertEquals(2, restored.store().open(paper).versions().size());
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());

        // An editor left open across a later manuscript save must not rewrite the historical answers.
        restored.saveDraft(paper, 2, "Path endpoints", "New manuscript.");
        assertThrows(IOException.class, () -> StudioAssistantActions.save(KEY, restored, paper, 2, home, profile,
                editable.replace(RESPONSE, "An edit intended for version three.")));
        assertEquals(report, StudioAssistantActions.report(KEY, restored, paper, 2, home, profile));
        assertFalse(StudioAssistantActions.template(KEY, restored, paper, 3, home, profile).contains(RESPONSE));
    }

    private static String makePaper(Notebook notebook, String name) throws IOException {
        var topic = notebook.topics().add("Paths " + name, "How many endpoints? Study " + name);
        var paper = notebook.start(topic.id(), "stable");
        assertTrue(Files.isDirectory(paper.directory().resolve(".git")));
        String example = "\nExample 1. A single edge has two endpoints.";
        notebook.saveDraft(paper.id(), 0, "Paths", "Lemma 1. A path has two endpoints." + example);
        notebook.saveDraft(paper.id(), 1, "Paths", "Lemma 1. A path of order n >= 2 has two endpoints." + example);
        return paper.id();
    }
}
