package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Timeout(240)
class StudioSignatureEditionTest {
    @TempDir Path home;
    private record Prompt(String text, Consumer<String> accept) {}
    private final ArrayDeque<Prompt> prompts = new ArrayDeque<>();

    private static void press(ResearchSession room, String... controls) {
        for (String control : controls) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", control)).path("ok").asBoolean(),
                    room.message);
        }
    }

    private Prompt next(ResearchSession room) throws InterruptedException {
        while (room.researchInProgress()) {
            room.tick();
            Thread.sleep(10);
        }
        assertEquals(1, prompts.size(), room.screen == ResearchSession.Screen.REPORT ? room.report : room.message);
        return prompts.remove();
    }

    @Test void signedAndAnonymousPreviewsFollowTheSelectedEditionAfterRetitling() throws Exception {
        assumeTrue(TexCompiler.available());
        StudioReproductionTest.installReproductionRules(home);
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Initial topic", "How many edges are there?");
        String id = book.start(card.id(), "stable").id();
        book.saveArticle(id, 0, "Paths and trees", "A tree has no cycles.");
        book.saveArticle(id, 1, "Counting edges", "A triangle has three edges.");
        var cards = new IdentityBook(profile);
        cards.save("别名=乙\n英文署名=Ada Example");
        cards.bind(id, 1, "作者=乙");
        cards.save("别名=乙\n英文署名=Later Example");
        try (var room = new ResearchSession(home, profile, true)) {
            room.editor = (title, text, accept) -> prompts.add(new Prompt(text, accept));
            press(room, "library", "book_0", "reader", "older");
            checkPreviews(room, profile, 1, "Paths and trees", "Ada Example");
            press(room, "desk", "newer");
            checkPreviews(room, profile, 2, "Counting edges", "Later Example");
        }
        assertTrue(cards.snapshot(id, 2).anonymous());
    }

    private void checkPreviews(ResearchSession room, Path profile, int edition, String title, String author)
            throws InterruptedException {
        assertEquals(edition, room.edition);
        press(room, "paper_tools");
        Path target = home.resolve("edition-" + edition + ".zip");
        StudioExport.rebuild(room, home);
        next(room).accept.accept(target.toString());
        Prompt blind = next(room);
        assertTrue(blind.text.contains("\n" + title + "\n"));
        assertFalse(blind.text.contains("Example"));
        blind.accept.accept(blind.text + "!");
        assertFalse(Files.exists(target));

        press(room, "research_record");
        StudioSignature.request(room, profile);
        if (edition == 2) next(room).accept.accept("作者=乙");
        Prompt signed = next(room);
        assertEquals("第 " + edition + " 版 · " + title, signed.text.lines().findFirst().orElseThrow());
        assertTrue(signed.text.contains(author));
        signed.accept.accept(signed.text + "!");
        assertFalse(room.researchInProgress());
        assertFalse(Files.exists(profile.resolve("signed-copies")));
    }
}
