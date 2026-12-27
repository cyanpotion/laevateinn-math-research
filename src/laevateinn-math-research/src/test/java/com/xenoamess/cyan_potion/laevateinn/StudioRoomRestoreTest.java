package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioRoomRestoreTest {
    @TempDir Path home;
    private record Form(String text, Consumer<String> accept) {}

    private static Form settings(ResearchSession room) {
        if (room.screen == ResearchSession.Screen.ROOM) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", "daily")).path("ok").asBoolean());
        }
        ArrayDeque<Form> forms = new ArrayDeque<>();
        room.editor = (title, text, done) -> forms.add(new Form(text, done));
        var button = room.state().path("controls").valueStream()
                .filter(c -> c.path("id").asText().equals("room_options")).findFirst().orElseThrow();
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", at).path("ok").asBoolean());
        return forms.remove();
    }

    @Test void restoringOneWindowAfterTheOtherMutesWillNotPlayOrOverwriteOldSettings() throws Exception {
        Path player = home.resolve("player");
        try (var a = new ResearchSession(home, player, true);
             var b = new ResearchSession(home, player, true)) {
            b.audioVisible(true, true);
            var six = LocalDateTime.of(2025, 8, 1, 18, 0);
            assertTrue(b.hearTower(six));
            b.audioVisible(false, false);
            var muted = settings(a);
            muted.accept.accept(muted.text.replace("静音=关", "静音=开").replace("季节窗景=自动", "季节窗景=冬"));
            b.audioVisible(true, true);
            assertFalse(b.hearTower(six));
            assertEquals("WINTER", b.state().path("season").asText());
            var stale = settings(b);
            assertTrue(stale.text.contains("静音=开"));
            var fresh = settings(a);
            fresh.accept.accept(fresh.text.replace("季节窗景=冬", "季节窗景=春"));
            stale.accept.accept(stale.text.replace("动态光照=开", "动态光照=关"));
            assertTrue(b.message.contains("未保存"), b.message);
            assertEquals(a.options, b.options);
            assertTrue(b.options.muted() && b.options.lighting());
            assertEquals(StudioRoomOptions.Season.SPRING, StudioRoomOptions.load(player).season());
        }
    }

    @Test void truncatedOptionsStaySilentUntilThePlayerConfirmsRepair() throws Exception {
        Path player = home.resolve("player");
        Path broken = Files.createDirectories(player.resolve("studio")).resolve("room.txt");
        String damaged = "静音=开\n季节窗景=冬\n窗景动态=";
        Files.writeString(broken, damaged);
        try (var s = new ResearchSession(home, player, true)) {
            s.audioVisible(true, true);
            assertFalse(s.hearTower(LocalDateTime.of(2025, 1, 1, 18, 0)));
            assertTrue(s.options.muted() && s.message.contains("静音"));
            var initial = settings(s);
            initial.accept.accept(initial.text);
            assertEquals(damaged, Files.readString(broken));
            var retry = settings(s);
            retry.accept.accept(retry.text.replace("确认重置=否", "确认重置=是"));
            assertEquals(s.options, StudioRoomOptions.load(player));
            assertTrue(s.options.muted());
        }
    }
}
