package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class RevisionToShelfFlowTest {
    private static final String DESK = "revisiondesk";
    @TempDir Path home;
    private Path profile;
    private String paper;

    @Test void switchingJournalsKeepsBothOlderRepliesOutOfTheNewReview() throws IOException {
        profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var topic = notebook.topics().add("Paths", "When are the endpoints distinct?");
        paper = notebook.start(topic.id(), "stable").id();
        notebook.saveDraft(paper, 0, "Paths", "A path has two endpoints.");
        record("投稿", "First Journal", 1);
        record("大修", "", 0);
        notebook.saveDraft(paper, 1, "Paths", "A nontrivial path has two endpoints.");
        saveComment(notebook, 2, "Please exclude the trivial path.");
        record("修回", "", 2);
        record("小修", "", 0);
        notebook.saveDraft(paper, 2, "Paths", "A nontrivial path has two distinct endpoints.");
        saveComment(notebook, 3, "Please clarify distinctness.");
        String previous = StudioAssistantActions.template(DESK, notebook, paper, 3, home, profile);

        record("拒稿", "", 0);
        record("投稿", "New Journal", 3);
        record("大修", "", 0);
        var restored = new Notebook(home, profile);
        String history = StudioSubmissions.report(profile, paper);
        assertTrue(history.contains("First Journal  ·  拒稿") && history.contains("New Journal  ·  大修"), history);
        assertTrue(history.contains("最近投出第 3 版"), history);
        String status = StudioAssistantActions.report(DESK, restored, paper, 3, home, profile);
        assertTrue(status.contains("投出第 3 版") && status.contains("旧答复未绑定本轮"), status);
        assertFalse(status.contains("待处理 1 条"));
        assertEquals("", StudioAssistantActions.excerpt(DESK, restored, paper, 3, home, profile));
        assertTrue(StudioAssistantActions.save(DESK, restored, paper, 3, home, profile, previous).startsWith("未保存"));

        restored.saveDraft(paper, 3, "Paths", "Every finite nontrivial path has two distinct endpoints.");
        var reopened = new Notebook(home, profile);
        assertEquals(4, reopened.store().list().getFirst().versions().size());
        for (int edition : new int[]{2, 3}) {
            String archive = StudioAssistantActions.report(DESK, reopened, paper, edition, home, profile);
            assertTrue(archive.contains("对照第 " + (edition - 1) + " 版与第 " + edition + " 版"), archive);
            assertTrue(archive.contains("待处理 1 条"), archive);
            assertFalse(archive.contains("Please") || archive.contains("本机登记"), archive);
            assertThrows(IOException.class, () ->
                    StudioAssistantActions.excerpt(DESK, reopened, paper, edition, home, profile));
            Path letter = profile.resolve("revisiondesk/paper-" + paper + "-v" + edition + "/1/Response-to-Reviewers.txt");
            assertTrue(Files.readString(letter).contains(edition == 2 ? "trivial path" : "distinctness"));
        }
        String latest = StudioAssistantActions.report(DESK, reopened, paper, 4, home, profile);
        assertTrue(latest.contains("对照第 3 版与第 4 版") && latest.contains("尚未录入意见"), latest);
        String form = StudioAssistantActions.template(DESK, reopened, paper, 4, home, profile);
        assertTrue(form.contains("对照版=3") && !form.contains("Please"), form);
    }

    private void record(String event, String journal, int edition) throws IOException {
        String form = StudioSubmissions.template(profile, paper).replace("\n事件=", "\n事件=" + event);
        if (!journal.isEmpty()) form = form.replace("\n期刊=", "\n期刊=" + journal);
        if (edition > 0) form = form.replace("\n版本=", "\n版本=" + edition);
        String result = StudioSubmissions.record(profile, paper, form);
        assertTrue(result.startsWith("已在本机登记"), result);
    }

    private void saveComment(Notebook notebook, int edition, String comment) throws IOException {
        String input = StudioAssistantActions.template(DESK, notebook, paper, edition, home, profile)
                .replace("意见=\n", "意见=" + comment + "\n");
        String saved = StudioAssistantActions.save(DESK, notebook, paper, edition, home, profile, input);
        assertTrue(saved.contains("待处理 1 条"), saved);
    }
}
