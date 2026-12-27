package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the launcher's session selection and real room controls without starting a graphics window. */
final class PrologueLaunchTest {
    @TempDir Path root;
    private Path home, profile, opening;
    private MathematicalDays.Options desktop;

    @BeforeEach void setup() throws IOException {
        home = Files.createDirectory(root.resolve("研究室"));
        profile = root.resolve("玩家");
        opening = profile.resolve("studio/prologue-opened.txt");
        desktop = MathematicalDays.Options.parse("--home", home.toString(), "--profile", profile.toString());
    }

    @Test void singleInstanceLockDoesNotSuppressTheFirstVisitAndEscapeIsFinal() throws Exception {
        try (var paths = DesktopPaths.open(home, profile, null);
             var lock = DesktopReopen.open(home, profile, "17");
             var room = desktop.openSession()) {
            assertFalse(lock.secondary());
            assertEquals("PROLOGUE", screen(room));
            key(room, "ESCAPE");
            assertEquals("ROOM", screen(room));
            assertTrue(Files.isRegularFile(opening));
            blank(room);
        }
        try (var reopened = desktop.openSession()) {
            assertEquals("ROOM", screen(reopened));
            press(reopened, "more");
            press(reopened, "prologue");
            assertEquals("PROLOGUE", screen(reopened));
            press(reopened, "prologue_skip");
            assertEquals("ROOM", screen(reopened));
            blank(reopened);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void bothChoicesReachAnEmptyPoolWithoutStartingAPaper(boolean lesson) throws Exception {
        Files.createDirectory(profile);
        Files.createDirectory(home.resolve("researches"));
        try (var room = desktop.openSession()) {
            assertEquals("PROLOGUE", screen(room));
            for (int i = 1; i < 12; i++) key(room, i % 2 == 0 ? "SPACE" : "ENTER");
            if (lesson) {
                press(room, "prologue_explain");
                for (int i = 1; i < 4; i++) press(room, "prologue_next");
            }
            press(room, "prologue_pool");
            assertEquals("POOL", screen(room));
            blank(room);
        }
        try (var reopened = desktop.openSession()) {
            assertEquals("ROOM", screen(reopened));
            blank(reopened);
        }
    }

    @Test void interruptedOpeningDoesNotForceAReplay() throws IOException {
        try (var room = desktop.openSession()) {
            assertEquals("PROLOGUE", screen(room));
            key(room, "SPACE");
        }
        try (var reopened = desktop.openSession()) {
            assertEquals("ROOM", screen(reopened));
        }
    }

    @Test void existingPreferencesWithoutAnOpeningMarkerArePreserved() throws IOException {
        Preference.LEAN.save(profile, "stable");
        try (var room = desktop.openSession()) {
            assertEquals("ROOM", screen(room));
            assertEquals("stable", Preference.LEAN.read(profile).orElseThrow());
            assertFalse(Files.exists(opening));
        }
    }

    @Test void existingShelfWithoutAnyPlayerFilesIsNotAFirstVisit() throws IOException {
        var old = new Notebook(home, root.resolve("原档案"));
        String id = old.start(old.topics().add("Trees", "Count the edges.").id(), "stable").id();
        old.saveDraft(id, "Trees", "An isolated vertex has no edges.");
        var before = old.store().readVersion(id, 1);
        assertFalse(Files.exists(profile));
        try (var room = desktop.openSession()) {
            assertEquals("ROOM", screen(room));
            assertEquals(1, room.state().path("papers").asInt());
            assertFalse(Files.exists(opening));
            assertEquals(before, old.store().readVersion(id, 1));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void explicitAutomationStartsInRoomAndCanOptInToReplay(boolean headless) throws Exception {
        var args = new java.util.ArrayList<>(java.util.List.of("--home", home.toString(), "--profile",
                profile.toString(), "--session", root.resolve("session.json").toString()));
        if (headless) args.add("--headless");
        var options = MathematicalDays.Options.parse(args.toArray(String[]::new));
        try (var paths = DesktopPaths.open(home, profile, options.session());
             var room = options.openSession()) {
            assertTrue(DesktopPaths.automated(profile));
            assertEquals("ROOM", screen(room));
            assertEquals(headless ? "headless" : "native", room.state().path("runtime").asText());
            press(room, "more");
            press(room, "prologue");
            assertEquals("PROLOGUE", screen(room));
            press(room, "prologue_skip");
            assertEquals("ROOM", screen(room));
            assertFalse(Files.exists(opening));
            blank(room);
        }
    }

    private void blank(ResearchSession room) throws IOException {
        var state = room.state();
        assertEquals(0, state.path("cards").asInt());
        assertEquals(0, state.path("papers").asInt());
        assertFalse(state.path("busy").asBoolean());
        var identity = new IdentityBook(profile);
        assertTrue(identity.aliases().isEmpty());
        assertTrue(identity.template().lines().filter(line -> !line.startsWith("#")).allMatch(line -> line.endsWith("=")));
        assertEquals(0.0, new Career(profile).refresh(new Notebook(home, profile)).affection());
    }

    private static String screen(ResearchSession room) { return room.state().path("screen").asText(); }

    private static void key(ResearchSession room, String key) {
        assertTrue(room.execute("ui_key", JSON.createObjectNode().put("key", key)).path("ok").asBoolean());
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
    }
}
