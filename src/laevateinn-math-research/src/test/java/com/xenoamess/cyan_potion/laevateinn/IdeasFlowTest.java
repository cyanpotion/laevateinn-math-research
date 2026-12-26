package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the same paper selection and form dispatch as the desktop conjecture book. */
final class IdeasFlowTest {
    @TempDir Path game;

    private Path profile() { return game.resolve("profile"); }

    private static String draft(Notebook notebook, String subject) throws IOException {
        var card = notebook.topics().add(subject, "Study simple paths in " + subject);
        String id = notebook.start(card.id(), "stable").id();
        notebook.saveDraft(id, 0, "Paths", "Conjecture. Every two longest paths share an edge.");
        return id;
    }

    private String form(Notebook notebook, String id, String action) throws IOException {
        return StudioAssistantActions.template("ideas", notebook, id, 1, game, profile())
                .replace("操作=猜想", "操作=" + action);
    }

    private String submit(Notebook notebook, String id, String form) throws IOException {
        return StudioAssistantActions.save("ideas", notebook, id, 1, game, profile(), form);
    }

    private static String reference(String response) {
        var match = Pattern.compile("猜想号 ([a-f0-9-]{36})").matcher(response);
        assertTrue(match.find(), response);
        return match.group(1);
    }

    @Test void identicalDraftsKeepSeparateHypothesesAndReadOnlyRevisionSearchAfterRestart() throws IOException {
        var notebook = new Notebook(game, profile());
        String first = draft(notebook, "Trees");
        String second = draft(notebook, "Forests");
        assertEquals(notebook.store().readVersion(first, 1), notebook.store().readVersion(second, 1));
        Path head = notebook.store().open(first).directory().resolve(".git/logs/HEAD");
        String history = Files.readString(head);
        String statement = "任意两条最长路径都有公共边";
        String original = form(notebook, first, "猜想").replace("陈述=", "陈述=" + statement)
                .replace("条件=", "条件=有限树且边数 m>=1");
        String parent = reference(submit(notebook, first, original));
        String stale = submit(notebook, second, original);
        assertTrue(stale.contains("版签"), stale);
        String peer = reference(submit(notebook, second, form(notebook, second, "猜想")
                .replace("陈述=", "陈述=" + statement).replace("条件=", "条件=有限树且边数 m>=1")));
        assertNotEquals(parent, peer);
        String revision = submit(notebook, first, original.replace("猜想号=", "猜想号=" + parent)
                .replace("m>=1", "m>=1 且直径为奇数").replace("理由=", "理由=排除星形树反例"));
        String child = reference(revision);
        assertNotEquals(parent, child);

        var reopened = new Notebook(game, profile());
        Path archive = profile().resolve("conjectures/book.json");
        byte[] saved = Files.readAllBytes(archive);
        String report = StudioAssistantActions.report("ideas", reopened, first, 1, game, profile());
        assertTrue(report.contains(parent) && report.contains(child), report);
        assertFalse(report.contains(peer));

        String branch = form(reopened, first, "检索").replace("猜想号=", "猜想号=" + parent);
        String family = submit(reopened, first, branch);
        assertTrue(family.contains("2 条") && family.contains(parent) && family.contains(child), family);
        assertFalse(family.contains(peer));
        String filtered = submit(reopened, first, branch.replace("关键词=", "关键词=奇数"));
        assertTrue(filtered.contains("1 条") && filtered.contains(child), filtered);
        String peerSearch = form(reopened, second, "检索");
        assertTrue(submit(reopened, second, peerSearch.replace("关键词=", "关键词=奇数")).contains("没有符合"));
        String own = submit(reopened, second, peerSearch);
        assertTrue(own.contains(peer) && !own.contains(parent) && !own.contains(child), own);
        assertEquals(family, submit(reopened, first, branch));
        assertArrayEquals(saved, Files.readAllBytes(archive));
        assertEquals(history, Files.readString(head));
    }
}
