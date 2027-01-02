package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;

import static org.junit.jupiter.api.Assertions.*;

class StudioRealtimeTest {
    @Test
    @EnabledIfSystemProperty(named = "laevateinn.codex.game", matches = ".+")
    void settingsProbeUsesNoAccountAndRelocalizesWithoutAnotherLaunch(@TempDir Path root) throws Exception {
        Path profile = Files.createDirectory(root.resolve("profile"));
        Files.writeString(profile.resolve("collection.txt"), root.resolve("library").toString());
        try (var s = new ResearchSession(Path.of(System.getProperty("laevateinn.codex.game")), profile, true)) {
            s.network.save("127.0.0.1:1");
            s.execute("press", JSON.createObjectNode().put("id", "settings"));
            var check = s.state().path("controls").valueStream()
                    .filter(control -> "verify_codex".equals(control.path("id").asText())).findFirst().orElseThrow();
            assertTrue(check.path("nativeOnly").asBoolean());
            assertTrue(s.input("ui_click", JSON.createObjectNode().put("x", check.path("x").asInt())
                    .put("y", check.path("y").asInt())).path("ok").asBoolean());
            assertTimeoutPreemptively(Duration.ofMinutes(2), () -> {
                while (s.state().path("busy").asBoolean()) {
                    Thread.sleep(16);
                    s.tick();
                }
            });
            assertTrue(s.displayMessage().contains("已读取实时音色目录"));
            assertTrue(s.displayMessage().contains("远控已关闭"));
            s.execute("press", JSON.createObjectNode().put("id", "language"));
            assertTrue(s.displayMessage().contains("Realtime voices listed"));
            assertTrue(s.displayMessage().contains("Remote control off"));
            assertFalse(s.advisor.signedIn());
            assertFalse(s.state().path("voiceEnabled").asBoolean());
            try (var probes = Files.list(profile.resolve("probes"))) {
                assertEquals(1, probes.count());
            }
        }
    }

    @Test void localDiagnosticsAndSessionStatesFollowLanguageAndFitTheExistingNotice() throws Exception {
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            for (String tag : new String[]{"en", "zh-CN"}) {
                assertTrue(c.language.texts().setLanguage(tag));
                boolean en = c.language.english();
                for (var status : CodexRealtime.Remote.values()) {
                    if (en) assertNotEquals(status.caption(), c.caption(status.caption()));
                    for (boolean voices : new boolean[]{true, false}) {
                        var check = new CodexRealtime.Capabilities(voices, status);
                        String notice = check.display(c::caption);
                        assertTrue(notice.contains(en ? "Microphone off" : "未开启麦克风"));
                        assertTrue(notice.contains(en ? "Call access untested" : "未验证通话资格"));
                        if (en) assertFalse(notice.matches("(?s).*\\p{IsHan}.*"));
                        assertFalse(c.wrap(notice, 860, 21, 3).getLast().endsWith("…"), notice);
                    }
                }
                for (var state : CodexRealtime.State.values()) {
                    if (en) assertNotEquals(state.caption(), c.caption(state.caption()));
                    else assertEquals(state.caption(), c.caption(state.caption()));
                }
            }
        } finally {
            c.g.dispose();
        }
    }
}
