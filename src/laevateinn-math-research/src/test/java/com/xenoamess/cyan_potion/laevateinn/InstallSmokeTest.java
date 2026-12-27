package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Offline first-run checks. A game without Codex must offer installation without running a probe. */
class InstallSmokeTest {
    private static final String VERSION = CodexAppServer.REQUIRED_VERSION;
    private static final String INSTALLER = "tools/install_codex.py";

    @Test void cleanGameIgnoresProfileAndPrereleaseExecutables(@TempDir Path root) throws IOException {
        Path game = Files.createDirectory(root.resolve("新研究室 æ"));
        Path profile = Files.createDirectory(root.resolve("新档案"));
        String binary = java.io.File.separatorChar == '\\' ? "codex.exe" : "codex";
        for (Path directory : new Path[]{profile.resolve("runtime/codex/" + VERSION + "/bin"),
                game.resolve("runtime/codex/" + VERSION + "-rc.1/bin")}) {
            Files.writeString(Files.createDirectories(directory).resolve(binary), "not executable");
        }
        try (var session = new ResearchSession(game, profile, false)) {
            assertFalse(session.codex.installed());
            session.execute("press", JSON.createObjectNode().put("id", "settings"));
            var check = session.state().path("controls").valueStream()
                    .filter(item -> item.path("id").asText().equals("verify_codex")).findFirst().orElseThrow();
            assertTrue(check.path("nativeOnly").asBoolean());
            var point = JSON.createObjectNode().put("x", check.path("x").asInt()).put("y", check.path("y").asInt());
            assertTrue(session.input("ui_click", point).path("ok").asBoolean());
            assertTrue(session.message.replace('\\', '/').contains(INSTALLER), session.message);
            assertEquals("SETTINGS", session.state().path("screen").asText());
            assertFalse(session.state().path("busy").asBoolean());
            assertFalse(session.advisor.signedIn());
            assertFalse(Files.exists(profile.resolve("probes")));
            assertFalse(Files.exists(game.resolve("runtime/codex/" + VERSION)));
        }
    }

    @Test void documentedWindowsInstallMatchesPackagedRuntime() throws IOException {
        var pins = new Properties();
        try (var input = CodexRuntime.class.getResourceAsStream("/codex-" + VERSION + ".properties")) {
            assertNotNull(input);
            pins.load(input);
        }
        String digest = pins.getProperty("windows-x64");
        assertTrue(digest.matches("[0-9a-f]{64}"));
        String desktop = Files.readString(Path.of("docs/desktop.md")).replace('\\', '/');
        String section = "检查与补装 Codex";
        assertTrue(desktop.contains("](getting-started.md#检查与补装-codex)"));
        String guide = Files.readString(Path.of("docs/getting-started.md")).replace('\\', '/');
        assertTrue(guide.contains("# " + section));
        assertTrue(guide.contains("runtime/codex/" + VERSION));
        assertTrue(guide.contains(INSTALLER));
        assertTrue(guide.contains("--archive"));
        String installer = Files.readString(Path.of(INSTALLER));
        assertTrue(installer.contains(digest));
        String runtime = Files.readString(Path.of("docs/agent-runtime.md"));
        assertTrue(runtime.contains(digest));
        assertTrue(runtime.contains("rust-v" + VERSION));
    }
}
