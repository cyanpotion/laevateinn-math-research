package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise both sides of the input boundary with in-memory desktop forms and synthetic files. */
@Timeout(90)
final class StudioRuleLibraryTest {
    private static final String FILE = "local-guidance.md";
    private static final String OMITTED = "Never include this local paragraph.";
    private static final String FIRST = "Check the finite sample carefully.";
    private static final String SECOND = "Examine the boundary cases independently.";
    private static final String MANIFEST = """
            {"format":1,"name":"math_research_public","common":[],"steps":{"3":["local-guidance.md"]}}
            """;
    private record Form(String text, Consumer<String> accept) {}

    @TempDir Path temp;
    private final ArrayDeque<Form> forms = new ArrayDeque<>();
    private ResearchSession room;
    private RuleSelection selection;
    private RuleLoader loader;

    private void open(boolean desktop) throws Exception {
        var home = Files.createDirectory(temp.resolve("game"));
        var bundled = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(bundled.resolve("rules.json"), MANIFEST);
        Files.writeString(bundled.resolve(FILE), "Built-in procedure.");
        var profile = temp.resolve("player");
        selection = new RuleSelection(home, profile);
        loader = RuleLoader.selected(home, profile);
        room = new ResearchSession(home, profile, desktop);
        room.editor = (title, text, accept) -> forms.add(new Form(text, accept));
        // The settings shortcut is hidden. Exercise the retained local panel's consent checks in isolation.
        room.screen = ResearchSession.Screen.RULE_LIBRARY;
        assertEquals("RULE_LIBRARY", room.state().path("screen").asText());
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void press(String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
    }

    private ObjectNode desktopButton(String id) {
        var control = room.state().path("controls").valueStream()
                .filter(item -> id.equals(item.path("id").asText())).findFirst().orElseThrow();
        assertTrue(control.path("nativeOnly").asBoolean(), id);
        return JSON.createObjectNode().put("x", control.get("x").asInt()).put("y", control.get("y").asInt());
    }

    private void finish() throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            if (!room.progress.isEmpty()) Thread.sleep(5);
        }
    }

    private Form prompt(String id) throws Exception {
        assertTrue(room.input("ui_click", desktopButton(id)).path("ok").asBoolean(), id);
        finish();
        assertEquals(1, forms.size(), room.message);
        return forms.remove();
    }

    private void submit(Form form, String value) throws InterruptedException {
        form.accept().accept(value);
        finish();
    }

    private Path choose(String directory, String excerpt) throws Exception {
        var source = Files.createDirectory(temp.resolve(directory));
        Files.writeString(source.resolve("rules.json"), MANIFEST);
        Files.writeString(source.resolve(FILE), OMITTED + "\n" + excerpt);
        submit(prompt("rule_choose"), source.toString());
        assertEquals(source, selection.status().root(), room.message);
        assertTrue(selection.status().approvals().isEmpty());
        return source;
    }

    private Form preview(String excerpt) throws Exception {
        submit(prompt("rule_preview"), FILE + "\n2");
        assertEquals(1, forms.size(), room.message);
        var preview = forms.remove();
        assertTrue(preview.text.contains(excerpt));
        assertFalse(preview.text.contains(OMITTED));
        assertTrue(selection.status().approvals().isEmpty());
        return preview;
    }

    private void assertPrivate() {
        String publicView = room.state().toString() + room.report + room.reportTitle + room.message
                + room.progress + room.reply;
        for (String hidden : List.of("PrivateAlpha", "PrivateBeta", FIRST, SECOND, OMITTED, FILE)) {
            assertFalse(publicView.contains(hidden), "Private material reached the game or MCP state");
        }
    }

    @Test void hiddenShortcutDoesNotResetAnExistingPrivateSelection() throws Exception {
        var home = Files.createDirectory(temp.resolve("game"));
        var profile = temp.resolve("player");
        var source = Files.createDirectory(temp.resolve("PrivateAlpha"));
        Files.writeString(source.resolve("rules.json"), MANIFEST);
        Files.writeString(source.resolve(FILE), OMITTED + "\n" + FIRST);
        selection = new RuleSelection(home, profile);
        selection.choosePrivate(source);
        selection.approve(selection.preview(FILE, "2"));
        var saved = Files.readAllBytes(profile.resolve("rules/selection.json"));
        room = new ResearchSession(home, profile, true);
        room.editor = (title, text, accept) -> forms.add(new Form(text, accept));
        press("settings");
        assertTrue(room.state().path("controls").valueStream()
                .noneMatch(c -> c.path("id").asText().startsWith("rule_")));
        for (String id : List.of("rule_library", "rule_choose", "rule_preview", "rule_revoke", "rule_status", "rule_bundled")) {
            assertThrows(IllegalArgumentException.class, () -> press(id), id);
        }
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", 363).put("y", 141)).path("ok").asBoolean());
        assertEquals(ResearchSession.Screen.SETTINGS, room.screen);
        assertTrue(forms.isEmpty());
        assertPrivate();
        var snapshot = RuleLoader.selected(home, profile).snapshot(3, RuleLoader.Role.COORDINATOR);
        assertTrue(snapshot.privateSource());
        assertTrue(snapshot.text().contains(FIRST));
        assertFalse(snapshot.text().contains(OMITTED));
        room.close();
        room = null;
        assertArrayEquals(saved, Files.readAllBytes(profile.resolve("rules/selection.json")));
    }

    @Test void automationCannotInspectOrChangeTheRetainedLocalPanel() throws Exception {
        open(false);
        for (String id : List.of("rule_choose", "rule_preview", "rule_revoke", "rule_status", "rule_bundled")) {
            var at = desktopButton(id);
            assertThrows(IllegalArgumentException.class, () -> press(id));
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
            assertTrue(forms.isEmpty());
            assertTrue(room.progress.isEmpty());
        }
        assertFalse(selection.status().isPrivate());
        press("rule_back");
        assertEquals("SETTINGS", room.state().path("screen").asText());
    }

    @Test void cancellingTheDirectoryChooserKeepsExistingApprovals() throws Exception {
        open(true);
        var source = choose("PrivateAlpha", FIRST);
        var proposed = preview(FIRST);
        submit(proposed, proposed.text + "\n核准");
        room.nativeEditor();
        room.directoryChooser = reply -> reply.accept(null);
        assertTrue(room.input("ui_click", desktopButton("rule_choose")).path("ok").asBoolean());
        room.tick();
        finish();
        assertFalse(room.formOpen());
        assertEquals(source, selection.status().root());
        assertEquals(Map.of(FILE, "2"), selection.status().approvals());
        assertPrivate();
    }

    @Test void approvalRevokeAndReturnToBundledTakeEffectInTheAlreadyOpenRoom() throws Exception {
        open(true);
        var source = choose("PrivateAlpha", FIRST);
        assertThrows(IOException.class, () -> loader.snapshot(3, RuleLoader.Role.COORDINATOR));
        var proposed = preview(FIRST);
        assertPrivate();
        submit(proposed, proposed.text);
        assertTrue(selection.status().approvals().isEmpty());
        var approved = preview(FIRST);
        submit(approved, approved.text + "\n核准");
        assertEquals(Map.of(FILE, "2"), selection.status().approvals(), room.message);
        var actual = loader.snapshot(3, RuleLoader.Role.COORDINATOR);
        assertTrue(actual.privateSource());
        assertTrue(actual.text().contains(FIRST));
        assertFalse(actual.text().contains(OMITTED));
        var local = prompt("rule_status");
        assertTrue(local.text.contains(source.toString()));
        assertTrue(local.text.contains(FILE));
        submit(local, "恢复内置");
        assertEquals(Map.of(FILE, "2"), selection.status().approvals());
        assertPrivate();
        submit(prompt("rule_revoke"), FILE);
        assertTrue(selection.status().approvals().isEmpty());
        assertThrows(IOException.class, () -> loader.snapshot(3, RuleLoader.Role.COORDINATOR));
        var restore = prompt("rule_bundled");
        assertNotEquals("恢复内置", restore.text.strip());
        submit(restore, restore.text);
        assertTrue(selection.status().isPrivate());
        submit(prompt("rule_bundled"), "恢复内置");
        assertFalse(selection.status().isPrivate());
        assertTrue(loader.snapshot(3, RuleLoader.Role.COORDINATOR).text().contains("Built-in procedure."));
        assertPrivate();
    }

    @Test void editedPreviewChangedSourceAndLeavingThePageCannotGrantConsent() throws Exception {
        open(true);
        var source = choose("PrivateAlpha", FIRST);
        submit(prompt("rule_preview"), FILE + "\n1-2");
        assertTrue(forms.isEmpty());
        assertTrue(selection.status().approvals().isEmpty());
        assertPrivate();
        var edited = preview(FIRST);
        submit(edited, edited.text.replace(FIRST, SECOND) + "\n核准");
        assertTrue(selection.status().approvals().isEmpty());
        var stale = preview(FIRST);
        Files.writeString(source.resolve(FILE), OMITTED + "\n" + SECOND);
        submit(stale, stale.text + "\n核准");
        assertTrue(selection.status().approvals().isEmpty());
        assertPrivate();
        var closed = preview(SECOND);
        press("rule_back");
        submit(closed, closed.text + "\n核准");
        assertTrue(selection.status().approvals().isEmpty());
        assertPrivate();
    }

    @Test void differentPathsAndExcerptsProduceIdenticalAutomationScreenshots() throws Exception {
        open(true);
        choose("PrivateAlpha", FIRST);
        preview(FIRST);
        assertPrivate();
        var previewImage = room.screenshot();
        var first = prompt("rule_status");
        assertTrue(first.text.contains("PrivateAlpha"));
        var statusImage = room.screenshot();
        choose("PrivateBeta", SECOND);
        preview(SECOND);
        assertPrivate();
        assertArrayEquals(previewImage, room.screenshot());
        var second = prompt("rule_status");
        assertTrue(second.text.contains("PrivateBeta"));
        assertPrivate();
        assertArrayEquals(statusImage, room.screenshot());
    }

    @Test void aTaskStartingDuringTheEditorBlocksASourceChange() throws Exception {
        open(true);
        var source = choose("PrivateAlpha", FIRST);
        var restore = prompt("rule_bundled");
        var release = new CountDownLatch(1);
        room.async("测试任务", () -> {
            release.await();
            return () -> {};
        });
        try {
            assertTrue(room.researchInProgress());
            assertTrue(room.state().path("controls").valueStream()
                    .noneMatch(c -> "rule_bundled".equals(c.path("id").asText())));
            restore.accept.accept("恢复内置");
        } finally {
            release.countDown();
            finish();
        }
        assertEquals(source, selection.status().root());
        assertPrivate();
    }
}
