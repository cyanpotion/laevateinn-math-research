package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioPrologueTest {
    private static final Set<String> READING = Set.of("language", "prologue_skip", "prologue_next");
    private static final Set<String> CHOICE = Set.of("language", "prologue_skip", "prologue_pool", "prologue_explain");

    @Test void onlyTheOpeningCaptionOffersAnOptionalLocalIdentityCard() throws IOException {
        var c = new StudioCanvas();
        var story = new StudioPrologue();
        assertEquals(READING, paint(c, story, false));
        assertEquals(Set.of("identity", "language", "prologue_skip", "prologue_next"), paint(c, story, true));
        var card = c.find("identity");
        assertTrue(card.w() >= 150 && card.h() >= 44);
        for (int i = 1; i < 12; i++) {
            story.next();
            assertFalse(paint(c, story, true).contains("identity"));
        }
        story.explain();
        assertEquals(READING, paint(c, story, true));
    }

    @Test void everyLineCanBeSkippedAndTheChoiceWaitsForInput() throws IOException {
        var c = new StudioCanvas();
        var story = new StudioPrologue();
        var frames = new HashSet<Integer>();
        for (int i = 1; i <= 12; i++) {
            assertEquals(i < 12 ? READING : CHOICE, paint(c, story));
            assertTrue(frames.add(frameHash(c)));
            story.next();
        }
        int choice = frameHash(c);
        assertEquals(CHOICE, paint(c, story));
        assertEquals(choice, frameHash(c));
    }

    @Test void lessonEndsAtThePoolOrRoomAndReplayRestoresTheOpening() throws IOException {
        var c = new StudioCanvas();
        var story = new StudioPrologue();
        assertEquals(READING, paint(c, story));
        int first = frameHash(c);
        for (int i = 1; i < 12; i++) story.next();
        assertEquals(CHOICE, paint(c, story));
        story.explain();
        var frames = new HashSet<Integer>();
        for (int i = 1; i <= 4; i++) {
            assertEquals(i < 4 ? READING : Set.of("language", "prologue_pool", "prologue_skip"), paint(c, story));
            assertTrue(frames.add(frameHash(c)));
            story.next();
        }
        story.restart();
        assertEquals(READING, paint(c, story));
        assertEquals(first, frameHash(c));
    }

    @Test void bothPathsPauseAtTheJunctionBeforeContinuingToTheOtherLeaves() throws IOException {
        var c = new StudioCanvas();
        var story = new StudioPrologue();
        for (int i = 1; i < 8; i++) story.next();
        paint(c, story);
        int plain = c.frame.getRGB(211, 238);
        story.next();
        paint(c, story);
        int a = c.frame.getRGB(211, 238);
        int cLeaf = c.frame.getRGB(309, 336);
        assertNotEquals(plain, a);
        assertNotEquals(plain, cLeaf);
        assertNotEquals(a, cLeaf);
        assertEquals(plain, c.frame.getRGB(113, 336));
        assertEquals(plain, c.frame.getRGB(211, 434));
        story.next();
        paint(c, story);
        assertEquals(a, c.frame.getRGB(113, 336));
        assertEquals(cLeaf, c.frame.getRGB(211, 434));
    }

    @Test void platformShelfIsOutsideTheInstallAndRespectsExistingSelections(@TempDir Path root) throws IOException {
        Path profile = root.resolve("player"), papers = root.resolve("papers");
        try (var room = StudioPrologue.openDesktop(root.resolve("game"), profile, papers)) {
            assertEquals(papers, room.collection);
            assertEquals("PROLOGUE", room.state().get("screen").asText());
        }
        try (var room = StudioPrologue.openDesktop(root.resolve("update"), profile, root.resolve("another"))) {
            assertEquals(papers, room.collection);
        }
    }

    @Test void keyboardAdvancesToTheChoiceWithoutSelectingEitherOption(@TempDir Path root) throws IOException {
        try (var room = StudioPrologue.openDesktop(root, root.resolve("profile"))) {
            for (int i = 0; i < 13; i++) {
                room.execute("ui_key", JSON.createObjectNode().put("key", i % 2 == 0 ? "SPACE" : "ENTER"));
            }
            assertEquals("PROLOGUE", room.state().get("screen").asText());
            press(room, "prologue_explain");
            room.execute("ui_key", JSON.createObjectNode().put("key", "ESCAPE"));
            assertEquals("ROOM", room.state().get("screen").asText());
            assertEquals(0, room.state().get("cards").asInt());
        }
    }

    @Test void lessonEntryIsOnlyValidAtTheChoiceAndDoesNotRewindOnANewClick() throws IOException {
        var c = new StudioCanvas();
        var story = new StudioPrologue();
        paint(c, story);
        int opening = frameHash(c);
        story.explain();
        paint(c, story);
        assertEquals(opening, frameHash(c));
        for (int i = 1; i < 12; i++) story.next();
        story.explain();
        story.next();
        paint(c, story);
        int traced = frameHash(c);
        story.explain();
        paint(c, story);
        assertEquals(traced, frameHash(c));
        story.restart();
        paint(c, story);
        assertEquals(opening, frameHash(c));
    }

    @Test void rapidClicksDoNotDismissTheAnswerOpenSettingsOrStartAPaper(@TempDir Path root) throws IOException {
        try (var room = StudioPrologue.openDesktop(root, root.resolve("profile"))) {
            clickTwice(room, "prologue_skip");
            assertEquals("ROOM", room.state().get("screen").asText());
        }
        try (var room = StudioPrologue.openDesktop(root.resolve("lesson"), root.resolve("student"))) {
            room.notebook.topics().add("Example", "Paths");
            for (int i = 1; i < 12; i++) press(room, "prologue_next");
            clickTwice(room, "prologue_explain");
            for (int i = 1; i < 3; i++) press(room, "prologue_next");
            clickTwice(room, "prologue_next");
            assertEquals("PROLOGUE", room.state().get("screen").asText());
            clickTwice(room, "prologue_pool");
            assertEquals("POOL", room.state().get("screen").asText());
            assertEquals(0, room.state().get("papers").asInt());
            assertEquals(1, room.state().get("cards").asInt());
            assertFalse(room.cards.getFirst().started());
        }
    }

    @Test void directPoolChoicePreservesAnEditionSavedWhileThePrologueWasOpen(@TempDir Path root) throws IOException {
        Path profile = root.resolve("profile");
        StudioLibraryMark.Mark mark;
        try (var room = StudioPrologue.openDesktop(root, profile)) {
            try (var other = new ResearchSession(root, profile, false)) {
                press(other, "pool");
                other.execute("add_topic", JSON.createObjectNode().put("title", "Trees").put("question", "Paths"));
                press(other, "start");
                other.execute("save_draft", JSON.createObjectNode().put("title", "Trees").put("body", "Count the edges."));
                mark = StudioLibraryMark.load(profile).orElseThrow();
            }
            for (int i = 1; i < 12; i++) press(room, "prologue_next");
            clickTwice(room, "prologue_pool");
            assertEquals("POOL", room.state().get("screen").asText());
            assertEquals(1, room.cards.size());
            assertTrue(room.cards.getFirst().started());
            assertEquals(mark, StudioLibraryMark.load(profile).orElseThrow());
            press(room, "room");
            press(room, "last_page");
            assertEquals(mark.paperId(), room.paper.id());
            assertEquals(mark.edition(), room.edition);
            assertEquals(mark.page(), room.page);
        }
    }

    private static void press(ResearchSession room, String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }

    private static void clickTwice(ResearchSession room, String id) {
        for (var control : room.state().get("controls")) {
            if (!control.get("id").asText().equals(id)) continue;
            ObjectNode location = JSON.createObjectNode().put("x", control.get("x").asInt())
                    .put("y", control.get("y").asInt());
            for (int i = 0; i < 2; i++) assertTrue(room.input("ui_click", location).get("ok").asBoolean());
            return;
        }
        fail("Missing control " + id);
    }

    private static int frameHash(StudioCanvas c) {
        return Arrays.hashCode(((DataBufferInt) c.frame.getRaster().getDataBuffer()).getData());
    }

    private static Set<String> paint(StudioCanvas c, StudioPrologue story) {
        return paint(c, story, false);
    }

    private static Set<String> paint(StudioCanvas c, StudioPrologue story, boolean invite) {
        c.controls.clear();
        c.g = c.frame.createGraphics();
        try {
            c.g.clearRect(0, 0, c.frame.getWidth(), c.frame.getHeight());
            story.paint(c, invite);
        } finally {
            c.g.dispose();
        }
        var ids = new HashSet<String>();
        for (var control : c.controls) {
            assertTrue(ids.add(control.id()));
            assertEquals(control.id().equals("identity"), control.nativeOnly());
            var bounds = new Rectangle(control.x(), control.y(), control.w(), control.h());
            assertTrue(c.frame.getRaster().getBounds().contains(bounds));
            assertEquals(control.id(), c.hit(control.x() + control.w() / 2, control.y() + control.h() / 2));
        }
        return ids;
    }
}
