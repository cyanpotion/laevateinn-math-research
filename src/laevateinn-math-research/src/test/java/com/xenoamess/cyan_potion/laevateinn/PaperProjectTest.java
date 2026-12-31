package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class PaperProjectTest {
    @TempDir Path tmp;

    private static void addTurn(Paper paper, boolean reviewer, String answer) throws IOException {
        var request = new ResearchProvider.Request(UUID.randomUUID(), new Message("仅检查此稿。", "Which paths?"),
                "local-model", "high", false, reviewer);
        var turn = new ProjectConversation(paper, request, StudioExecution.Mode.CODEX, 4);
        turn.received(new ResearchProvider.Result(answer, List.of(), 5, 2), false);
        turn.save(null);
    }

    @Test void oneFolderHasEveryEditionWorkInProgressFullDialogueAndPortableGit() throws Exception {
        Path game = Files.createDirectory(tmp.resolve("游戏"));
        Path profile = game.resolve("player");
        StudioReproductionTest.installReproductionRules(game);
        Notebook book = new Notebook(game, profile);
        var first = book.start(book.topics().add("Paths", "How long is the path?").id(), "stable");
        String id = first.id();
        book.saveDraft(id, "A short path", "There are three edges.");
        book.saveDraft(id, "The path", "There are four edges.");
        var current = book.store().open(id);
        String answer = "有两种情形，𝕋\n" + "z".repeat(30000) + " 末行";
        addTurn(current, false, answer);
        addTurn(current, true, "The second case needs a proof.");
        var other = book.start(book.topics().add("Disks", "What is the radius?").id(), "stable");
        addTurn(other, false, "do not include this paper");
        Files.writeString(profile.resolve("private-player-setting"), "do not export");
        try (var notes = new StudioDeskActivity(profile, book.collection(), id)) {
            notes.add(0, 1, "正在查阅定理五");
        }
        Path workspace = Files.createDirectories(game.resolve("research-workspaces/paper-" + id));
        var proof = Files.createDirectories(workspace.resolve("lean")).resolve("Solution.lean");
        Files.writeString(proof, "theorem unfinished : True := by trivial");
        Files.writeString(Files.createDirectories(workspace.resolve("checks")).resolve("test.py"), "print(3)");
        var project = PaperProject.preview(book, game, profile, current);
        Path zip = tmp.resolve("外部续写.zip");
        project.export(zip);
        var outside = Files.createDirectory(tmp.resolve("独立工程"));
        Path copy = outside.resolve("paper-" + id);
        try (var archive = new ZipFile(zip.toFile())) {
            for (var entry : archive.stream().toList()) {
                String name = entry.getName();
                assertTrue(name.startsWith("paper-" + id + "/"), name);
                assertFalse(name.endsWith(".lock") || name.contains(other.id()) || name.contains("player-setting"), name);
                Path out = outside.resolve(name).normalize();
                assertTrue(out.startsWith(copy));
                if (entry.isDirectory()) Files.createDirectories(out);
                else {
                    Files.createDirectories(out.getParent());
                    try (var stream = archive.getInputStream(entry)) {
                        Files.copy(stream, out);
                    }
                }
            }
        }
        assertEquals(Files.readString(proof), Files.readString(copy.resolve("private/workspace/lean/Solution.lean")));
        assertEquals("print(3)", Files.readString(copy.resolve("private/workspace/checks/test.py")));
        assertTrue(Files.exists(copy.resolve("editions/v001/main.tex")));
        assertTrue(Files.exists(copy.resolve("editions/v002/main.pdf")));
        assertTrue(Files.exists(copy.resolve(".git/HEAD")));
        assertTrue(Files.exists(copy.resolve("research/workflow/state.json")));
        var handoff = copy.resolve("private/handoff");
        var dialogue = Files.readString(handoff.resolve("dialogue.md"));
        assertTrue(dialogue.contains("Which paths?") && dialogue.contains("仅检查此稿。"));
        assertTrue(dialogue.contains(answer) && dialogue.contains("The second case needs a proof."));
        assertFalse(dialogue.contains("do not include this paper"));
        var timeline = Files.readString(handoff.resolve("timeline.md"));
        assertTrue(timeline.contains("How long is the path?") && timeline.contains("正在查阅定理五"), timeline);
        for (var row : Files.readAllLines(handoff.resolve("SHA256SUMS"))) {
            assertEquals(row.substring(0, 64), StudioReadTools.hash(Files.readAllBytes(copy.resolve(row.substring(66)))));
        }
        var external = new com.xenoamess.cyan_potion.laevateinn.storage.PaperStore(outside);
        assertEquals(2, external.open(id).versions().size());
        external.saveDraft(id, "An external edit", null);
        assertEquals(3, external.open(id).versions().size());
        assertEquals(2, book.store().open(id).versions().size());
        assertEquals(2, ProjectConversation.files(external.open(id)).size());

        // Re-export from the independent working copy, retaining all prior notes and the new reply.
        Files.writeString(handoff.resolve("README.md"), "原来的手写批注");
        Files.writeString(Files.createDirectory(handoff.resolve("previous-1")).resolve("timeline.md"), "旧版");
        addTurn(external.open(id), false, "续写第三版");
        var reopened = new Notebook(game, profile, outside);
        var second = tmp.resolve("续写后的工程.zip");
        PaperProject.preview(reopened, game, profile, external.open(id)).export(second);
        String prefix = "paper-" + id + "/private/handoff/";
        try (var archive = new ZipFile(second.toFile())) {
            assertEquals("旧版", read(archive, prefix + "previous-1/timeline.md"));
            assertEquals("原来的手写批注", read(archive, prefix + "previous-2/README.md"));
            assertEquals(dialogue, read(archive, prefix + "previous-2/dialogue.md"));
            assertTrue(read(archive, prefix + "dialogue.md").contains("续写第三版"));
            assertTrue(read(archive, prefix + "README.md").contains("已保存 3 版"));
        }
        assertEquals("原来的手写批注", Files.readString(handoff.resolve("README.md")));
    }

    private static String read(ZipFile archive, String name) throws IOException {
        try (var input = archive.getInputStream(archive.getEntry(name))) {
            return new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    @Test void beforeFirstEditionAnyChangeAfterConfirmationRequiresANewExport() throws Exception {
        var home = Files.createDirectory(tmp.resolve("game"));
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var paper = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable");
        var plan = PaperProject.preview(book, home, profile, paper);
        Path target = tmp.resolve("handoff.zip");
        addTurn(paper, false, "a later reply");
        assertThrows(IOException.class, () -> plan.export(target));
        assertFalse(Files.exists(target));
        PaperProject.preview(book, home, profile, paper).export(target);
        assertTrue(Files.isRegularFile(target));
    }
}
