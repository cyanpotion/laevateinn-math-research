package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class CodexRuntimeTest {
    @TempDir Path root;

    @Test void refusesMissingAndReplacedExecutable() throws Exception {
        var runtime = new CodexRuntime(root);
        assertFalse(runtime.installed());
        assertThrows(IOException.class, runtime::verified);
        var bin = Files.createDirectories(root.resolve("runtime/codex/" + CodexAppServer.REQUIRED_VERSION + "/bin"));
        Files.writeString(bin.resolve("codex.exe"), "untrusted");
        Files.writeString(bin.resolve("codex"), "untrusted");
        assertTrue(runtime.installed());
        assertThrows(IOException.class, runtime::verified);
    }

    @Test void automationCannotStartProbeOrDiscussion() throws Exception {
        try (var session = new ResearchSession(root, root.resolve("profile"), false)) {
            session.execute("press", JSON.createObjectNode().put("id", "settings"));
            assertThrows(IllegalArgumentException.class, () -> session.execute("press",
                    JSON.createObjectNode().put("id", "verify_codex")));
            session.execute("press", JSON.createObjectNode().put("id", "pool"));
            session.execute("add_topic", JSON.createObjectNode().put("title", "Test").put("question", "A test case"));
            session.execute("press", JSON.createObjectNode().put("id", "start"));
            assertTrue(session.state().path("deskConversation").asBoolean());
            click(session, "paper_tools");
            click(session, "manuscript");
            assertTrue(session.state().path("controls").valueStream()
                    .anyMatch(c -> c.path("id").asText().equals("codex") && c.path("nativeOnly").asBoolean()));
            assertThrows(IllegalArgumentException.class, () -> session.execute("press",
                    JSON.createObjectNode().put("id", "codex")));
            click(session, "codex");
            assertEquals("SETTINGS", session.state().get("screen").asText());
            assertFalse(session.state().get("busy").asBoolean());
            assertFalse(Files.exists(root.resolve("profile/discussions")));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.codex.game", matches = ".+")
    void desktopProbeWithPinnedInstallation() throws Exception {
        Path game = Path.of(System.getProperty("laevateinn.codex.game"));
        Path profile = Files.createDirectory(root.resolve("profile"));
        Files.writeString(profile.resolve("collection.txt"), root.resolve("test-library").toString());
        try (var session = new ResearchSession(game, profile, true)) {
            session.execute("press", JSON.createObjectNode().put("id", "settings"));
            assertTrue(session.codex.installed());
            click(session, "verify_codex");
            // Allow for the token-free version check on a freshly installed Windows executable.
            assertTimeoutPreemptively(Duration.ofMinutes(2), () -> {
                while (session.state().get("busy").asBoolean()) {
                    Thread.sleep(16);
                    session.tick();
                }
            });
            assertTrue(session.message.contains(CodexAppServer.REQUIRED_VERSION), session.message);
            assertFalse(session.advisor.signedIn());
            assertFalse(session.state().get("shellEnabled").asBoolean());
        }
    }

    private static void click(ResearchSession session, String id) {
        for (var control : session.state().get("controls")) {
            if (control.get("id").asText().equals(id)) {
                assertTrue(session.input("ui_click", JSON.createObjectNode().put("x", control.get("x").asInt())
                        .put("y", control.get("y").asInt())).get("ok").asBoolean());
                return;
            }
        }
        fail("Missing control");
    }
}
