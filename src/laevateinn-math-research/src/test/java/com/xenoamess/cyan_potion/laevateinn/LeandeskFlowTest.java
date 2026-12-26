package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the same local draft form as the desktop. These synthetic strings are never run. */
final class LeandeskFlowTest {
    @TempDir Path home;

    @Test void confirmReopenAndReviseOnlyTheSelectedPapersLeanSource() throws IOException {
        Path profile = home.resolve("profile");
        Path collection = home.resolve("shelf");
        var desk = new Notebook(home, profile, collection);
        String first = desk.start(desk.topics().add("Identity", "Is n equal to itself?").id(), "4.20.1").id();
        String other = desk.start(desk.topics().add("Truth", "Does True hold?").id(), "4.20.1").id();
        Path paper = desk.saveDraft(first, 0, "Identity", "Each natural number equals itself.").directory();
        Path second = desk.saveDraft(other, 0, "Truth", "A second synthetic paper.").directory();
        var run = desk.run(first).orElseThrow();
        String empty = StudioAssistantActions.template("leandesk", desk, first, 1, home, profile);
        String unfinished = empty + "theorem sample_identity (n : Nat) : n = n := by\n  sorry\n";
        String original = Files.readString(paper.resolve(".git/refs/heads/master"));
        String result = StudioAssistantActions.save("leandesk", desk, first, 1, home, profile, unfinished);
        assertTrue(result.contains("已保存") && result.contains("待补标记 1 处"), result);
        assertTrue(result.contains("未重放 Lean"));
        assertFalse(result.contains("sample_identity"));
        assertNotEquals(original, Files.readString(paper.resolve(".git/refs/heads/master")));
        assertFalse(Files.exists(second.resolve("lean/DraftV001.lean")));

        var reopened = new Notebook(home, profile, collection);
        String prior = StudioAssistantActions.template("leandesk", reopened, first, 1, home, profile);
        assertEquals(unfinished, prior);
        assertEquals(empty, StudioAssistantActions.template("leandesk", reopened, other, 1, home, profile));
        String independent = "theorem second_truth : True := by trivial\n";
        StudioAssistantActions.save("leandesk", reopened, other, 1, home, profile, independent);
        reopened.saveDraft(first, 1, "Identity", "The identity follows by reflexivity.");
        String revised = prior.replace("  sorry", "  rfl");
        assertThrows(IOException.class, () ->
                StudioAssistantActions.save("leandesk", desk, first, 1, home, profile, revised));
        String updated = StudioAssistantActions.save("leandesk", reopened, first, 2, home, profile, revised);
        assertTrue(updated.contains("首处差异") && updated.contains("待补标记 0 处"), updated);

        var finalDesk = new Notebook(home, profile, collection);
        String archived = StudioAssistantActions.report("leandesk", finalDesk, first, 1, home, profile);
        assertTrue(archived.contains("只读") && archived.contains("待补标记 1 处"), archived);
        assertEquals(revised, StudioAssistantActions.template("leandesk", finalDesk, first, 2, home, profile));
        assertEquals(independent, StudioAssistantActions.template("leandesk", finalDesk, other, 1, home, profile));
        assertEquals(run, finalDesk.run(first).orElseThrow());
        assertEquals(2, finalDesk.store().open(first).versions().size());
        assertEquals(1, finalDesk.store().open(other).versions().size());
    }
}
