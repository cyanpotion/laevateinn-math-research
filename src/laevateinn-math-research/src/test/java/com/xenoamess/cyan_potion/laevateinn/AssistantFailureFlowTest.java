package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class AssistantFailureFlowTest {
    @TempDir Path home;

    @Test void damagedArchiveAfterOpeningBlocksGitAndProfileWritesUntilRestored() throws IOException {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var paper = book.start(book.topics().add("Paths", "Count edges.").id(), "stable");
        String id = paper.id();
        book.saveDraft(id, 0, "Paths", "First edition.");
        String lean = "example : True := by trivial\n";
        StudioAssistantActions.save("leandesk", book, id, 1, home, profile, lean);
        var latest = book.saveDraft(id, 1, "Revised paths", "Second edition.");
        String tex = StudioAssistantActions.template("texdesk", book, id, 2, home, profile) + "\n% handwritten";
        String form = StudioAssistantActions.template("preprints", book, id, 2, home, profile)
                .replace("英文题名=", "英文题名=Draft title");
        Path root = paper.directory();
        Path head = root.resolve(".git/refs/heads/master");
        String commit = Files.readString(head);
        Path draft = root.resolve("lean/DraftV001.lean");
        byte[] proof = Files.readAllBytes(draft);
        Path archive = latest.versions().getLast().source();
        byte[] original = Files.readAllBytes(archive);

        Files.writeString(archive, "External change");
        var reopened = new Notebook(home, profile);
        assertThrows(IOException.class,
                () -> StudioAssistantActions.save("texdesk", reopened, id, 2, home, profile, tex));
        assertThrows(IOException.class,
                () -> StudioAssistantActions.save("leandesk", reopened, id, 2, home, profile, lean));
        assertTrue(StudioAssistantActions.save("preprints", reopened, id, 2, home, profile, form).startsWith("未保存"));
        assertThrows(IOException.class,
                () -> StudioAssistantActions.save("preprints", reopened, id, 3, home, profile, form));
        assertThrows(IOException.class,
                () -> StudioAssistantActions.save("leandesk", reopened, "unknown", 2, home, profile, lean));
        assertEquals("External change", Files.readString(archive));
        assertEquals(commit, Files.readString(head));
        assertFalse(Files.exists(root.resolve("lean/DraftV002.lean")));
        assertFalse(Files.exists(root.resolve("research/texdesk")));
        assertFalse(Files.exists(profile.resolve("preprint-drafts")));
        assertArrayEquals(proof, Files.readAllBytes(draft));

        Files.write(archive, original);
        assertTrue(StudioAssistantActions.save("preprints", reopened, id, 2, home, profile, form).startsWith("已保存"));
        assertTrue(StudioAssistantActions.template("preprints", reopened, id, 2, home, profile).contains("Draft title"));
        assertEquals(commit, Files.readString(head));
    }
}
