package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioPastShelvesTest {
    @TempDir Path root;
    private static void press(ResearchSession s, String action) {
        s.execute("press", JSON.createObjectNode().put("id", action));
    }

    @Test void archivedNamesStayLocalAndContinueToBlockAcrossACollectionSwitch() throws Exception {
        Path profile = root.resolve("profile"), home = root.resolve("home");
        Path second = Files.createDirectory(root.resolve("second"));
        Path first = home.resolve("researches");
        String originalCard;
        String originalId;
        try (var s = new ResearchSession(home, profile, false)) {
            press(s, "pool");
            s.execute("add_topic", JSON.createObjectNode().put("title", "题卡").put("question", "无向树的边数是多少"));
            originalCard = s.cards.getFirst().id();
            press(s, "start");
            originalId = s.paper.id();
            for (String title : List.of("Edges in trees", "Counting branches")) {
                s.execute("save_draft", JSON.createObjectNode().put("title", title).put("body", "An example."));
            }
            press(s, "settings");
            s.switchCollection(second, false);
            assertTrue(s.notebook.topicShelf().titles().isEmpty());
            String history = Files.readString(profile.resolve("topic-history/known-v1.sha256"));
            assertTrue(history.matches("(?:[a-f0-9]{64}\\n){4}"));
        }
        try (var s = new ResearchSession(home, profile, false)) {
            assertEquals(second, s.notebook.collection());
            var manual = s.notebook.topics().add("A new question", "ＥＤＧＥＳ－in trees?");
            assertThrows(Notebook.DuplicateTopic.class, () -> s.notebook.start(manual.id(), "stable"));
            assertTrue(s.notebook.store().list().isEmpty());
            var pool = new TopicPool(profile, Path.of("math_research_public"));
            var batch = pool.accept(10, "trees", List.of(), """
                    {"cutoff":"2026-01-01","candidates":[
                      {"title":"Counting branches","question":"Which trees have a branch?","source":"https://example.org/test",
                       "field":"graphs","confidence":"中","decision":"未入选","reason":"需复核","overlap":"clear",
                       "points":[4,4,4,4,4,4,4,4],"condition":"检查推广","evidence":"第 2 节"}]}
                    """);
            assertTrue(batch.cards().isEmpty());
            assertTrue(batch.issues().stream().anyMatch(issue -> issue.contains("已知论文重复")), batch.issues()::toString);
            press(s, "settings");
            s.switchCollection(first, false);
            assertEquals(originalId, s.notebook.start(originalCard, "stable").id());
        }
        var other = new Notebook(home, root.resolve("another"), second);
        var allowed = other.topics().add("Edges in trees", "Fresh work");
        assertNotNull(other.start(allowed.id(), "stable"));
    }

    @Test void damagedHistoryIsNeverReplacedOrIgnoredDuringANewOpening() throws Exception {
        Path profile = root.resolve("profile");
        var book = new Notebook(root, profile);
        var manual = book.topics().add("Branches", "Which trees have branches?");
        var file = Files.createDirectories(profile.resolve("topic-history")).resolve("known-v1.sha256");
        Files.writeString(file, "bad");
        assertThrows(IOException.class, () -> book.topics().rememberShelf(List.of("another")));
        assertThrows(IOException.class, () -> book.start(manual.id(), "stable"));
        assertEquals("bad", Files.readString(file));
        assertTrue(book.store().list().isEmpty());
    }
}
