package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class LettersFlowTest {
    @TempDir Path root;
    private final Path home = Files.isDirectory(Path.of("math_research_public"))
            ? Path.of(".") : Path.of("src/laevateinn-math-research");

    private Notebook reopen() throws IOException {
        return new Notebook(home, root.resolve("profile"), root.resolve("papers"));
    }

    private static String draft(Notebook book, String topic) throws IOException {
        var card = book.topics().add(topic, "Explore " + topic);
        String id = book.start(card.id(), "stable").id();
        book.saveDraft(id, 0, "Counting path edges", "A path on n vertices has n - 1 edges.");
        return id;
    }

    private String edit(Notebook book, String id) throws IOException {
        return StudioAssistantActions.template("letters", book, id, 1, home, root.resolve("profile"));
    }

    private String save(Notebook book, String id, String form) throws IOException {
        return StudioAssistantActions.save("letters", book, id, 1, home, root.resolve("profile"), form);
    }

    @Test void privateLettersForIdenticalDraftsSurviveRestartAndCannotBeSwapped() throws IOException {
        var book = reopen();
        String first = draft(book, "Trees");
        String second = draft(book, "Paths");
        assertEquals(book.store().readVersion(first, 1), book.store().readVersion(second, 1));
        String firstForm = edit(book, first);
        String secondForm = edit(book, second);
        assertTrue(firstForm.contains("Counting path edges"));
        String letter = """
                Dear Editors of Synthetic Graph Letters,

                Please consider “Counting path edges” as a short note.
                We count consecutive vertex pairs in a finite simple path.
                Readers of your teaching column can use this as a first counting example.
                There are no related preprints.
                We used an AI editor for grammar in the abstract and checked each edit.

                Sincerely,
                author@example.invalid""";
        String filled = firstForm.lines().findFirst().orElseThrow() + "\r\n" + letter;
        assertThrows(IOException.class, () -> save(book, second, filled));
        assertEquals(secondForm, edit(book, second));
        String receipt = save(book, first, filled);
        assertTrue(receipt.contains("本次读取投稿规范"), receipt);
        assertTrue(receipt.contains("已保存本地草稿"), receipt);
        assertTrue(receipt.contains("未发现已知占位项"), receipt);
        assertTrue(receipt.contains("内容未经核实"), receipt);
        assertTrue(receipt.contains("未投稿"), receipt);
        assertFalse(receipt.contains("Synthetic Graph Letters"));
        assertFalse(receipt.contains("author@example.invalid"));
        save(book, second, secondForm.replace("[Target journal]", "Synthetic Path Review"));

        var restarted = reopen();
        assertEquals(receipt, StudioAssistantActions.report("letters", restarted, first, 1, home, root.resolve("profile")));
        assertEquals(letter, edit(restarted, first).split("\\R", 2)[1]);
        assertTrue(edit(restarted, second).contains("Synthetic Path Review"));
        assertFalse(edit(restarted, second).contains("author@example.invalid"));

        String revision = edit(restarted, first).replace("short note", "research note");
        restarted.saveDraft(first, 1, "Counting edges revisited", "We count consecutive pairs.");
        assertThrows(IOException.class, () -> save(restarted, first, revision));
        assertEquals(receipt, StudioAssistantActions.report("letters", restarted, first, 1, home, root.resolve("profile")));
        String latest = StudioAssistantActions.template("letters", restarted, first, 2, home, root.resolve("profile"));
        assertTrue(latest.contains("Counting edges revisited"));
        assertFalse(latest.contains("author@example.invalid"));
    }
}
