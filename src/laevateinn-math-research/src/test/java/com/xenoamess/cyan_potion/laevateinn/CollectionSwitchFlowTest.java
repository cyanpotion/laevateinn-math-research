package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.window.DesktopPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Headless room restart with a persisted collection preference. No native editor is opened. */
final class CollectionSwitchFlowTest {
    private static final String TITLE = "A finite sum";
    @TempDir Path root;

    @Test void sameTitleKeepsSeparateOriginsDraftsAndFrozenSignaturesAcrossCollectionChanges() throws IOException {
        Path home = Files.createDirectory(root.resolve("game"));
        Path profile = Files.createDirectory(root.resolve("player"));
        Path first = home.resolve("researches");
        Path other = Files.createDirectory(root.resolve("second shelf"));
        var identities = new IdentityBook(profile);
        identities.save("别名=甲\n英文署名=Test Alpha");
        String alpha;
        try (var room = new ResearchSession(home, profile, false)) {
            assertEquals(first, room.collection);
            press(room, "pool");
            alpha = write(room, "Counting pairs", "How many pairs?", "Pairs only.");
            identities.bind(alpha, 1, "作者=甲");
        }

        String beta;
        try (var room = reopen(home, profile, other)) {
            assertTrue(room.papers.isEmpty());
            press(room, "pool");
            assertEquals(alpha, room.cards.getFirst().paperId());
            // A linked card cannot be restarted as a duplicate in an empty collection.
            press(room, "deck_row_0");
            assertThrows(IllegalArgumentException.class, () -> press(room, "start"));
            assertTrue(room.notebook.store().list().isEmpty());
            beta = write(room, "Counting triples", "How many triples?", "Triples only.");
            assertNotEquals(alpha, beta);
            var player = new IdentityBook(profile);
            assertTrue(player.snapshot(beta, 1).anonymous());
            player.save("别名=乙\n英文署名=Test Beta");
            player.bind(beta, 1, "作者=乙");
        }

        try (var room = reopen(home, profile, first)) {
            assertEquals(2, room.cards.size());
            assertEquals(beta, room.cards.getFirst().paperId());
            assertEquals(alpha, room.cards.getLast().paperId());
            press(room, "pool");
            press(room, "deck_row_0");
            assertThrows(IllegalArgumentException.class, () -> press(room, "start"));
            press(room, "next");
            press(room, "start");
            checkDraft(room, alpha, "Counting pairs", "Pairs only.");
            var restored = new IdentityBook(profile);
            assertTrue(restored.template().contains("英文署名=Test Beta"));
            assertEquals("\\author{Test Alpha}", restored.snapshot(alpha, 1).latex());
            assertEquals("\\author{Test Beta}", restored.snapshot(beta, 1).latex());
        }
        try (var room = reopen(home, profile, other)) {
            press(room, "library");
            press(room, "book_0");
            checkDraft(room, beta, "Counting triples", "Triples only.");
        }
    }

    private static ResearchSession reopen(Path home, Path profile, Path collection) throws IOException {
        DesktopPaths.checkCollection(home, profile, collection);
        Files.writeString(profile.resolve("collection.txt"), collection.toString());
        return new ResearchSession(home, profile, false);
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }

    private static String write(ResearchSession room, String topic, String question, String body) {
        room.execute("add_topic", JSON.createObjectNode().put("title", topic).put("question", question));
        press(room, "start");
        room.execute("save_draft", JSON.createObjectNode().put("title", TITLE).put("body", body));
        return room.paper.id();
    }

    private static void checkDraft(ResearchSession room, String id, String topic, String body) throws IOException {
        assertEquals(1, room.notebook.store().list().size());
        assertEquals(id, room.paper.id());
        assertEquals(1, room.edition);
        assertEquals(topic, room.notebook.origin(id).orElseThrow().title());
        assertEquals(new Notebook.Draft(TITLE, body), room.notebook.draft(id, 1).orElseThrow());
    }
}
