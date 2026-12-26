package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the native form dispatch without opening a window or handing anything to a model. */
final class LessonsdeskFlowTest {
    private static final String KEY = "lessonsdesk";
    private static final String CHECK = "先检查只有一个顶点的情形";
    @TempDir Path root;

    @Test void consentWritesOneSharedLessonWhilePaperHistoriesAndOtherEditionsStaySeparate() throws IOException {
        Path game = Files.createDirectory(root.resolve("game"));
        Path profile = root.resolve("profile");
        Path library = game.resolve("paper_lessons_learned");
        var notebook = new Notebook(game, profile);
        String paper = start(notebook, "Trees");
        String other = start(notebook, "Paths");
        assertEquals(notebook.store().readVersion(paper, 1), notebook.store().readVersion(other, 1));
        var research = notebook.run(paper).orElseThrow();
        Path head = notebook.store().open(paper).directory().resolve(".git/refs/heads/master");
        String commit = Files.readString(head);

        String draft = StudioAssistantActions.template(KEY, notebook, paper, 1, game, profile)
                .replace("【当时判断】", "【当时判断】树都有两个叶子")
                .replace("【后来发现】", "【后来发现】单点没有度为一的顶点")
                .replace("【证据位置】", "【证据位置】反例 E01")
                .replace("【适用边界】", "【适用边界】至少两个顶点的有限树")
                .replace("【下次先查什么】", "【下次先查什么】" + CHECK);
        assertTrue(draft.endsWith("否"));
        assertTrue(StudioAssistantActions.save(KEY, notebook, paper, 1, game, profile, draft).contains("未保存"));
        String approved = draft.substring(0, draft.length() - 1) + "是";
        assertTrue(StudioAssistantActions.save(KEY, notebook, other, 1, game, profile, approved).contains("未保存"));
        assertFalse(Files.exists(library));

        String receipt = StudioAssistantActions.save(KEY, notebook, paper, 1, game, profile, approved);
        assertTrue(receipt.contains("已回读"), receipt);
        assertTrue(Files.readString(library.resolve(paper + ".md")).contains("反例 E01"));
        assertTrue(Files.readString(library.resolve("README.md")).contains(paper + ".md"));
        assertTrue(Files.readString(library.resolve("paper_checklist.md")).contains(CHECK));
        assertFalse(Files.exists(library.resolve(other + ".md")));

        var reopened = new Notebook(game, profile);
        assertTrue(StudioAssistantActions.report(KEY, reopened, paper, 1, game, profile).contains(CHECK));
        assertFalse(StudioAssistantActions.report(KEY, reopened, other, 1, game, profile).contains(CHECK));
        assertEquals(commit, Files.readString(head));
        assertEquals(research, reopened.run(paper).orElseThrow());
        reopened.saveDraft(paper, 1, "Revised argument", "Check the single vertex separately.");
        assertThrows(IOException.class,
                () -> StudioAssistantActions.save(KEY, notebook, paper, 1, game, profile, approved));
        assertFalse(StudioAssistantActions.report(KEY, reopened, paper, 2, game, profile).contains(CHECK));
        assertTrue(StudioAssistantActions.report(KEY, reopened, paper, 1, game, profile).contains(CHECK));
    }

    private static String start(Notebook book, String subject) throws IOException {
        var topic = book.topics().add(subject, "What happens with one vertex in " + subject + "?");
        String id = book.start(topic.id(), "stable").id();
        book.saveDraft(id, 0, "A boundary case", "Example E01. One vertex has degree zero.");
        return id;
    }
}
