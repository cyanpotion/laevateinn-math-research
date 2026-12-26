package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class GitHistoryFlowTest {
    @TempDir Path home;

    @Test void twoEditionsAndBothAssistantSourcesStayInLocalHistoryWithoutTakingOtherEdits() throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Paths", "How many edges does a path have?");
        var paper = book.start(card.id(), "stable");
        String id = paper.id();
        Path root = paper.directory();
        String other = "research/observations.md";
        book.store().saveEvidence(id, other, "Archived observations.".getBytes(UTF_8));
        String baseline = git(root, "rev-parse", "HEAD").strip();
        Files.writeString(root.resolve(other), "Unfinished work.");
        Files.writeString(root.resolve("scratch.txt"), "Keep outside history.");

        book.saveDraft(id, 0, "Paths", "First observation.");
        book.saveDraft(id, 1, "Path lengths", "Revised observation.");
        String lean = "example (n : Nat) : n = n := by\n  rfl\n";
        String savedLean = StudioAssistantActions.save("leandesk", book, id, 2, home, profile, lean);
        assertTrue(savedLean.contains("未重放 Lean"), savedLean);
        String tex = "\\documentclass{article}\n\\begin{document}\nPath lengths.\n\\end{document}\n";
        String marker = StudioAssistantActions.template("texdesk", book, id, 2, home, profile)
                .lines().findFirst().orElseThrow();
        String savedTex = StudioAssistantActions.save("texdesk", book, id, 2, home, profile, marker + "\n" + tex);
        assertTrue(savedTex.contains("本地 Git"), savedTex);

        assertEquals("", git(root, "remote"));
        assertEquals("4", git(root, "rev-list", "--count", baseline + "..HEAD").strip());
        assertEquals("lean/DraftV002.lean", git(root, "show", "--format=", "--name-only", "HEAD~1").strip());
        String texFile = git(root, "show", "--format=", "--name-only", "HEAD").strip();
        assertTrue(texFile.matches("research/texdesk/v002/r0001-[0-9a-f]{64}\\.tex"), texFile);
        assertEquals(tex, git(root, "show", "HEAD:" + texFile));
        assertTrue(git(root, "show", "HEAD:lean/DraftV002.lean").endsWith(lean));
        assertEquals("Archived observations.", git(root, "show", "HEAD:" + other));
        assertEquals("Unfinished work.", Files.readString(root.resolve(other)));
        assertEquals(List.of(" M " + other, "?? scratch.txt"),
                git(root, "status", "--porcelain").lines().toList());

        String head = git(root, "rev-parse", "HEAD");
        var reopened = new Notebook(home, profile);
        assertEquals("First observation.", reopened.draft(id, 1).orElseThrow().body());
        assertEquals("Revised observation.", reopened.draft(id, 2).orElseThrow().body());
        assertEquals(reopened.store().readVersion(id, 1), git(root, "show", "HEAD:editions/v001/main.tex"));
        assertEquals(reopened.store().readVersion(id, 2), git(root, "show", "HEAD:editions/v002/main.tex"));
        assertEquals(lean, StudioAssistantActions.template("leandesk", reopened, id, 2, home, profile));
        assertTrue(StudioAssistantActions.template("texdesk", reopened, id, 2, home, profile).endsWith(tex));
        assertEquals(head, git(root, "rev-parse", "HEAD"));
    }

    private static String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "--git-dir=.git", "--work-tree=.", "-c", "core.hooksPath=/dev/null"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        var env = builder.environment();
        env.keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        var process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output;
    }
}
