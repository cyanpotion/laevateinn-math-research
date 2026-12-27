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
    @TempDir Path temp;

    @Test void twoEditionsAndBothAssistantSourcesStayInLocalHistoryWithoutTakingOtherEdits() throws Exception {
        // Keep the hashed TeX evidence path beyond MAX_PATH even under a short Windows test root.
        boolean windows = java.io.File.separatorChar == '\\';
        int padding = 120 - temp.toString().length();
        Path home = windows && padding > 0 ? Files.createDirectory(temp.resolve("w".repeat(padding))) : temp;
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
        assertFalse(git(root, "config", "--local", "--name-only", "--list").lines()
                .anyMatch("core.longpaths"::equalsIgnoreCase));
        assertEquals("4", git(root, "rev-list", "--count", baseline + "..HEAD").strip());
        assertEquals("lean/DraftV002.lean", git(root, "show", "--format=", "--name-only", "HEAD~1").strip());
        String texFile = git(root, "show", "--format=", "--name-only", "HEAD").strip();
        assertTrue(texFile.matches("research/texdesk/v002/r0001-[0-9a-f]{64}\\.tex"), texFile);
        if (windows) assertTrue(root.resolve(texFile).toString().length() > 260);
        assertEquals(tex, committed(root, texFile));
        assertTrue(committed(root, "lean/DraftV002.lean").endsWith(lean));
        assertEquals("Archived observations.", committed(root, other));
        assertEquals("Unfinished work.", Files.readString(root.resolve(other)));
        assertEquals(List.of(" M " + other, "?? scratch.txt"),
                git(root, "status", "--porcelain").lines().toList());

        String head = git(root, "rev-parse", "HEAD");
        var reopened = new Notebook(home, profile);
        assertEquals("First observation.", reopened.draft(id, 1).orElseThrow().body());
        assertEquals("Revised observation.", reopened.draft(id, 2).orElseThrow().body());
        assertEquals(reopened.store().readVersion(id, 1), committed(root, "editions/v001/main.tex"));
        assertEquals(reopened.store().readVersion(id, 2), committed(root, "editions/v002/main.tex"));
        assertEquals(lean, StudioAssistantActions.template("leandesk", reopened, id, 2, home, profile));
        assertTrue(StudioAssistantActions.template("texdesk", reopened, id, 2, home, profile).endsWith(tex));
        assertEquals(head, git(root, "rev-parse", "HEAD"));
    }

    // Read the committed blob directly. "show" also stats HEAD:path as a potential
    // worktree filename, which can exceed the Windows limit solely because of "HEAD:".
    private static String committed(Path root, String path) throws Exception {
        return git(root, "cat-file", "blob", "HEAD:" + path);
    }

    private static String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "--git-dir=.git", "--work-tree=.",
                "-c", "core.hooksPath=/dev/null", "-c", "core.longpaths=true"));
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
