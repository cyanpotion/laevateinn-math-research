package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioRoomOptionsTest {
    @TempDir Path root;

    @Test void defaultReadHasNoSideEffectsAndAllSwitchesAreIndependent() throws IOException {
        var profile = root.resolve("玩家甲");
        var defaults = new StudioRoomOptions(true, true, true);
        assertEquals(defaults, StudioRoomOptions.load(profile));
        assertFalse(Files.exists(profile));
        for (int mask = 0; mask < 8; mask++) {
            var expected = new StudioRoomOptions((mask & 4) != 0, (mask & 2) != 0, (mask & 1) != 0);
            var form = expected.template().replace("\n", "\r\n");
            assertEquals(expected, StudioRoomOptions.save(profile, form));
            assertEquals(expected, StudioRoomOptions.load(profile));
        }
        StudioRoomOptions.save(profile, "按时问候 = 关闭\n触碰 = 开启\n动态光照 = 关\n# 私人注释");
        assertEquals(new StudioRoomOptions(true, false, false), StudioRoomOptions.load(profile));
        assertFalse(Files.readString(profile.resolve("studio/room.txt")).contains("私人注释"));
        assertEquals(defaults, StudioRoomOptions.load(root.resolve("玩家乙")));
    }

    @Test void badFormsNeverPartiallyResetTheRoom() throws IOException {
        var original = new StudioRoomOptions(false, false, true);
        StudioRoomOptions.save(root, original.template());
        String form = original.template();
        for (String invalid : List.of("", "# 仅注释", form.replace("触碰=关", "触碰="),
                form.replace("动态光照=关", ""), form + "触碰=开", form + "音量=开",
                form.replace("按时问候=开", "按时问候=private-input"), form + "x".repeat(4096))) {
            var error = assertThrows(IOException.class, () -> StudioRoomOptions.save(root, invalid));
            assertFalse(error.getMessage().contains("private-input"));
        }
        assertThrows(IOException.class, () -> StudioRoomOptions.save(root, null));
        assertEquals(original, StudioRoomOptions.load(root));
    }

    @Test void overnightQuietHoursSurviveWindowsLineEndingsAndRoomReentry() throws IOException {
        Path profile = root.resolve("玩家");
        ProfileFiles.write(profile, "studio", "room.txt", "\uFEFF触碰=关\r\n动态光照=开\r\n按时问候=开\r\n".getBytes(UTF_8));
        var legacy = StudioRoomOptions.load(profile);
        assertEquals(new StudioRoomOptions(false, true, true), legacy);
        var night = StudioRoomOptions.save(profile, legacy.template().replace("安静时段=关", "安静时段=22:30-05:45"));
        assertEquals(night, StudioRoomOptions.load(profile));
        assertTrue(night.greetingsAt(LocalTime.of(22, 29, 59)));
        assertFalse(night.greetingsAt(LocalTime.of(22, 30)));
        assertFalse(night.greetingsAt(LocalTime.MIDNIGHT));
        assertTrue(night.greetingsAt(LocalTime.of(5, 45)));
        assertTrue(night.template().contains("按时问候=开"));

        var now = LocalTime.now().withSecond(0).withNano(0);
        String schedule = now.minusHours(6) + "-" + now.plusHours(6);
        StudioRoomOptions.save(profile, night.template().replace("安静时段=22:30-05:45", "安静时段=" + schedule));
        try (var room = new ResearchSession(root, profile, false)) {
            assertEquals("研究室已就绪。", room.message);
            assertFalse(room.options.touch());
            assertTrue(room.options.lighting());
            assertTrue(room.options.template().contains("安静时段=" + schedule));
        }
    }

    @Test void daytimeScheduleDoesNotOverrideDisabledGreetingsAndRequiresExplicitRemoval() throws IOException {
        String form = new StudioRoomOptions().template().replace("安静时段=关", "安静时段=12:00-13:15");
        var day = StudioRoomOptions.save(root, form);
        assertTrue(day.greetingsAt(LocalTime.of(11, 59)));
        assertFalse(day.greetingsAt(LocalTime.NOON));
        assertTrue(day.greetingsAt(LocalTime.of(13, 15)));
        for (String bad : List.of("", "22:00-22:00", "24:00-06:00", "12:60-13:10", "12:00-13:00\n安静时段=关")) {
            assertThrows(IOException.class, () -> StudioRoomOptions.save(root, form.replace("12:00-13:15", bad)));
        }
        assertThrows(IOException.class, () -> StudioRoomOptions.save(root, form.replace("安静时段=12:00-13:15", "")));
        assertEquals(day, StudioRoomOptions.load(root));
        var disabled = StudioRoomOptions.save(root, form.replace("按时问候=开", "按时问候=关"));
        assertFalse(disabled.greetingsAt(LocalTime.of(14, 0)));
        assertEquals(new StudioRoomOptions(), StudioRoomOptions.save(root, form.replace("12:00-13:15", "关")));
    }

    @Test void anExplicitlyDisabledQuietPeriodRestoresAllSwitchesWithoutRewritingTheFile() throws IOException {
        var legacy = "触碰=关\r\n动态光照=开\r\n按时问候=关";
        var expected = new StudioRoomOptions(false, true, false);
        Path file = root.resolve("studio/room.txt");
        for (String suffix : List.of("", "\r\n安静时段=关", "\r\n安静时段=关\r\n")) {
            byte[] bytes = ("\uFEFF" + legacy + suffix).getBytes(UTF_8);
            ProfileFiles.write(root, "studio", "room.txt", bytes);
            assertEquals(expected, StudioRoomOptions.load(root));
            assertArrayEquals(bytes, Files.readAllBytes(file));
        }
        var result = StudioRoomOptions.save(root, expected.template().replace("安静时段=关", "安静时段=21:00-08:00"));
        assertFalse(result.touch());
        assertTrue(result.lighting());
        assertFalse(result.greetingsAt(LocalTime.NOON));
        assertEquals(result, StudioRoomOptions.load(root));
    }

    @Test void futureSettingsAreNotSilentlyDroppedWhenAnOlderClientSaves() throws IOException {
        byte[] record = "触碰=开\n动态光照=关\n按时问候=开\n安静时段=关\n其他选项=关\n".getBytes(UTF_8);
        ProfileFiles.write(root, "studio", "room.txt", record);
        ProfileFiles.write(root, "studio", "other.txt", "个人偏好".getBytes(UTF_8));
        assertThrows(IOException.class, () -> StudioRoomOptions.load(root));
        assertThrows(IOException.class, () -> StudioRoomOptions.save(root, new StudioRoomOptions().template()));
        assertArrayEquals(record, Files.readAllBytes(root.resolve("studio/room.txt")));
        assertEquals("个人偏好", Files.readString(root.resolve("studio/other.txt")));
    }

    @Test void damagedRecordCannotBeSilentlyReplaced() throws IOException {
        var original = "触碰=开\n动态光照=关\n".getBytes(UTF_8);
        ProfileFiles.write(root, "studio", "room.txt", original);
        assertThrows(IOException.class, () -> StudioRoomOptions.load(root));
        assertThrows(IOException.class, () -> StudioRoomOptions.save(root, new StudioRoomOptions().template()));
        assertArrayEquals(original, Files.readAllBytes(root.resolve("studio/room.txt")));
    }
}
