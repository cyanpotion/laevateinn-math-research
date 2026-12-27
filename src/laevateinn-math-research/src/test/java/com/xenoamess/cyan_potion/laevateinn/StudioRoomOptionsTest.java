package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioRoomOptions.Season;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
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

    @Test void musicIsIndependentOfGreetingsAndBothRespectQuietHours() throws IOException {
        var old = new StudioRoomOptions(true, false, false, LocalTime.of(22, 30), LocalTime.of(5, 45));
        assertEquals(28, old.volume());
        assertFalse(old.muted());
        assertFalse(old.greetingsAt(LocalTime.NOON));
        assertTrue(old.audibleAt(LocalTime.NOON));
        var music = StudioRoomOptions.save(root, old.template().replace("音乐音量=28", "音乐音量=100"));
        assertEquals(100, music.volume());
        assertTrue(music.audibleAt(LocalTime.of(22, 29, 59)));
        assertFalse(music.audibleAt(LocalTime.of(22, 30)));
        assertFalse(music.audibleAt(LocalTime.MIDNIGHT));
        assertTrue(music.audibleAt(LocalTime.of(5, 45)));
        assertEquals(music, StudioRoomOptions.load(root));

        var day = StudioRoomOptions.save(root, music.template().replace("22:30-05:45", "12:00-13:15"));
        assertTrue(day.audibleAt(LocalTime.MIDNIGHT));
        assertFalse(day.audibleAt(LocalTime.NOON));
        assertTrue(day.audibleAt(LocalTime.of(13, 15)));
    }

    @Test void mutePreservesTheLevelAndZeroIsSilentEvenAfterUnmuting() throws IOException {
        var loud = new StudioRoomOptions().template().replace("音乐音量=28", "音乐音量=73");
        var silent = StudioRoomOptions.save(root, loud.replace("静音=关", "静音=开"));
        assertTrue(silent.muted());
        assertFalse(silent.audibleAt(LocalTime.NOON));
        assertTrue(silent.greetingsAt(LocalTime.NOON));
        var on = StudioRoomOptions.save(root, StudioRoomOptions.load(root).template().replace("静音=开", "静音=关"));
        assertEquals(73, on.volume());
        assertTrue(on.audibleAt(LocalTime.NOON));
        var zero = StudioRoomOptions.save(root, on.template().replace("音乐音量=73", "音乐音量=0"));
        assertFalse(zero.muted());
        assertFalse(zero.audibleAt(LocalTime.NOON));
        assertTrue(zero.greetingsAt(LocalTime.NOON));
        assertEquals(zero, StudioRoomOptions.load(root));
    }

    @Test void anOldFormCannotResetTheLatestMusicPreferences() throws IOException {
        String legacy = "触碰=开\r\n动态光照=关\r\n按时问候=关";
        String period = "\r\n安静时段=18:00-19:30";
        ProfileFiles.write(root, "studio", "room.txt", ("\uFEFF" + legacy + period).getBytes(UTF_8));
        var read = StudioRoomOptions.load(root);
        assertEquals(28, read.volume());
        assertTrue(read.audibleAt(LocalTime.NOON));
        var mute = StudioRoomOptions.save(root, read.template().replace("音乐音量=28", "音乐音量=1")
                .replace("静音=关", "静音=开"));
        var result = StudioRoomOptions.save(root, legacy + period);
        assertEquals(mute, result);
        var switches = StudioRoomOptions.save(root, legacy + "\r\n安静时段=关");
        assertNull(switches.quietFrom());
        assertEquals(switches, StudioRoomOptions.save(root, legacy));
        assertEquals(1, switches.volume());
        assertTrue(switches.muted());
        assertEquals(switches, StudioRoomOptions.load(root));
    }

    @Test void invalidMusicSettingsAndIncompleteRecordsNeverReplaceAProfile() throws IOException {
        String form = new StudioRoomOptions().template();
        var original = StudioRoomOptions.save(root, form);
        for (String invalid : List.of("-1", "101", "1.5", "1e2", "999999999999", "", "7\n音乐音量=4")) {
            assertThrows(IOException.class,
                    () -> StudioRoomOptions.save(root, form.replace("音乐音量=28", "音乐音量=" + invalid)));
        }
        assertThrows(IOException.class, () -> StudioRoomOptions.save(root, form.replace("静音=关", "静音=1")));
        assertThrows(IOException.class, () -> StudioRoomOptions.save(root, form + "静音=开"));
        assertThrows(IllegalArgumentException.class, () -> new StudioRoomOptions(true, true, true, null, null, 101, false));
        assertEquals(original, StudioRoomOptions.load(root));
        Path file = root.resolve("studio/room.txt");
        String complete = Files.readString(file);
        for (String damaged : List.of(complete.replace("静音=关\n", ""), complete.replace("音乐音量=28\n", ""),
                complete + "环境声音量=53\n")) {
            ProfileFiles.write(root, "studio", "room.txt", damaged.getBytes(UTF_8));
            assertThrows(IOException.class, () -> StudioRoomOptions.load(root));
            assertThrows(IOException.class, () -> StudioRoomOptions.save(root, form));
            assertEquals(damaged, Files.readString(file));
        }
    }

    @Test void automaticWindowUsesTheLocalCalendarAndDefaultsToStillScenery() throws IOException {
        var north = StudioRoomOptions.load(root);
        assertEquals(Season.AUTO, north.season());
        assertFalse(north.motion());
        var south = StudioRoomOptions.save(root, north.template().replace("季节窗景=自动", "季节窗景=南半球"));
        assertEquals(Season.SOUTH, south.season());
        assertEquals(south, StudioRoomOptions.load(root));
        var seasons = List.of(Season.WINTER, Season.WINTER, Season.SPRING, Season.SPRING, Season.SPRING,
                Season.SUMMER, Season.SUMMER, Season.SUMMER, Season.AUTUMN, Season.AUTUMN, Season.AUTUMN, Season.WINTER);
        for (int month = 1; month <= 12; month++) {
            var first = LocalDate.of(2028, month, 1);
            for (var day : List.of(first, first.withDayOfMonth(first.lengthOfMonth()))) {
                assertEquals(seasons.get(month - 1), north.seasonFor(day));
                assertEquals(seasons.get((month + 5) % 12), south.seasonFor(day));
            }
        }
    }

    @Test void fixedSeasonsAndOffRoundTripWithoutResettingAudioOrOtherWindowChoices() throws IOException {
        String legacy = "触碰=关\r\n动态光照=关\r\n按时问候=开\r\n安静时段=22:30-05:45\r\n音乐音量=77\r\n静音=开";
        byte[] bytes = ("\uFEFF" + legacy).getBytes(UTF_8);
        ProfileFiles.write(root, "studio", "room.txt", bytes);
        var previous = new StudioRoomOptions(false, false, true, LocalTime.of(22, 30), LocalTime.of(5, 45), 77, true);
        assertEquals(previous, StudioRoomOptions.load(root));
        assertArrayEquals(bytes, Files.readAllBytes(root.resolve("studio/room.txt")));
        var labels = List.of("春", "夏", "秋", "冬", "关");
        var fixed = List.of(Season.SPRING, Season.SUMMER, Season.AUTUMN, Season.WINTER, Season.OFF);
        for (int index = 0; index < labels.size(); index++) {
            var form = legacy + "\r\n季节窗景 = " + labels.get(index) + "\r\n窗景动态 = 开启";
            var saved = StudioRoomOptions.save(root, form);
            assertEquals(fixed.get(index), saved.seasonFor(LocalDate.of(2027, 1, 5)));
            assertEquals(fixed.get(index), saved.seasonFor(LocalDate.of(2027, 7, 5)));
            assertTrue(saved.motion());
            assertTrue(saved.muted());
            assertEquals(77, saved.volume());
            assertEquals(previous.quietFrom(), saved.quietFrom());
            assertEquals(saved, StudioRoomOptions.load(root));
            assertEquals(saved, StudioRoomOptions.save(root, legacy));
        }
    }

    @Test void reducedRevealMotionIsIndependentOfWindowsAndSurvivesOlderEditors() throws IOException {
        String previous = "触碰=关\r\n动态光照=开\r\n按时问候=关\r\n安静时段=22:30-05:45\r\n音乐音量=73\r\n静音=开"
                + "\r\n季节窗景=冬\r\n窗景动态=开";
        var path = root.resolve("studio/room.txt");
        byte[] original = ("\uFEFF" + previous).getBytes(UTF_8);
        ProfileFiles.write(root, "studio", "room.txt", original);
        var legacy = StudioRoomOptions.load(root);
        assertFalse(legacy.reduceRevealMotion());
        assertTrue(legacy.template().contains("减少揭牌动效=关"));
        assertArrayEquals(original, Files.readAllBytes(path));
        var form = legacy.template().replace("减少揭牌动效=关", "减少揭牌动效=开");
        var reduced = StudioRoomOptions.save(root, form);
        assertTrue(reduced.reduceRevealMotion());
        assertTrue(reduced.motion());
        assertTrue(reduced.muted());
        assertEquals(73, reduced.volume());
        assertEquals(legacy.quietFrom(), reduced.quietFrom());
        assertEquals(Season.WINTER, reduced.season());
        assertEquals(reduced, StudioRoomOptions.load(root));
        assertEquals(reduced, StudioRoomOptions.save(root, previous));
        assertFalse(StudioRoomOptions.load(root.resolve("另一账号")).reduceRevealMotion());
        for (String invalid : List.of(form.replace("减少揭牌动效=开", "减少揭牌动效=private-input"),
                form + "减少揭牌动效=关", form.replace("减少揭牌动效=开", "减少揭牌动效="))) {
            var failure = assertThrows(IOException.class, () -> StudioRoomOptions.save(root, invalid));
            assertFalse(failure.getMessage().contains("private-input"));
            assertEquals(reduced, StudioRoomOptions.load(root));
        }
        assertEquals(legacy, StudioRoomOptions.save(root, legacy.template()));
    }

    @Test void invalidOrIncompleteWindowSettingsNeverOverwriteTheSavedProfile() throws IOException {
        var saved = StudioRoomOptions.save(root, new StudioRoomOptions().template());
        String form = saved.template();
        for (String invalid : List.of(form.replace("季节窗景=自动", "季节窗景="), form + "季节窗景=夏",
                form.replace("季节窗景=自动", "季节窗景=private-input"), form + "窗景动态=关",
                form.replace("窗景动态=关", "窗景动态=1"))) {
            var failure = assertThrows(IOException.class, () -> StudioRoomOptions.save(root, invalid));
            assertFalse(failure.getMessage().contains("private-input"));
            assertEquals(saved, StudioRoomOptions.load(root));
        }
        var path = root.resolve("studio/room.txt");
        String complete = Files.readString(path);
        for (String missing : List.of("窗景动态=关\n", "季节窗景=自动\n")) {
            String damaged = complete.replace(missing, "");
            ProfileFiles.write(root, "studio", "room.txt", damaged.getBytes(UTF_8));
            assertThrows(IOException.class, () -> StudioRoomOptions.load(root));
            assertThrows(IOException.class, () -> StudioRoomOptions.save(root, form));
            assertEquals(damaged, Files.readString(path));
        }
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

    @Test void oneOfTwoEditorsCanCommitTheSameSnapshot() throws Exception {
        var first = StudioRoomOptions.read(root);
        var second = StudioRoomOptions.read(root);
        assertFalse(first.damaged());
        assertTrue(first.canSave());
        assertFalse(Files.exists(root.resolve("studio")));
        var start = new CountDownLatch(1);
        try (var tasks = Executors.newVirtualThreadPerTaskExecutor()) {
            var winter = tasks.submit(() -> {
                start.await();
                return saveIfCurrent(first, first.template().replace("静音=关", "静音=开").replace("季节窗景=自动", "季节窗景=冬"));
            });
            var dim = tasks.submit(() -> {
                start.await();
                return saveIfCurrent(second, second.template().replace("动态光照=开", "动态光照=关"));
            });
            start.countDown();
            assertNotEquals(winter.get(), dim.get());
            var saved = StudioRoomOptions.load(root);
            assertEquals(winter.get(), saved.muted());
            assertEquals(winter.get() ? Season.WINTER : Season.AUTO, saved.season());
            assertEquals(!dim.get(), saved.lighting());
        }
    }

    private static boolean saveIfCurrent(StudioRoomOptions.Snapshot shown, String form) throws IOException {
        try {
            shown.save(form);
            return true;
        } catch (IOException failure) {
            if (!failure.getMessage().contains("已变化")) throw failure;
            return false;
        }
    }

    @Test void staleFullFormCannotUndoMuteAndAReopenedEditorKeepsOtherChanges() throws IOException {
        var before = StudioRoomOptions.save(root, new StudioRoomOptions().template());
        var stale = StudioRoomOptions.read(root);
        var current = StudioRoomOptions.read(root).save(before.template()
                .replace("季节窗景=自动", "季节窗景=冬").replace("静音=关", "静音=开"));
        assertThrows(IOException.class, () -> stale.save(stale.template().replace("动态光照=开", "动态光照=关")));
        var reopened = StudioRoomOptions.read(root);
        assertEquals(current, reopened.options());
        var changed = reopened.save(reopened.template().replace("动态光照=开", "动态光照=关"));
        assertTrue(changed.muted());
        assertEquals(Season.WINTER, changed.season());
        assertFalse(changed.lighting());
        var beforeDeletion = StudioRoomOptions.read(root);
        Path file = root.resolve("studio/room.txt");
        Files.delete(file);
        assertThrows(IOException.class, () -> beforeDeletion.save(beforeDeletion.template()));
        assertFalse(Files.exists(file));
    }

    @Test void damagedSettingsStayMutedUntilExplicitResetOfThatExactRecord() throws IOException {
        var file = root.resolve("studio/room.txt");
        var original = "触碰=开\n动态光照=关\n按时问候=开\n静音=开\nprivate-input".getBytes(UTF_8);
        ProfileFiles.write(root, "studio", "room.txt", original);
        var damaged = StudioRoomOptions.read(root);
        assertTrue(damaged.damaged());
        assertTrue(damaged.canSave());
        assertTrue(damaged.options().muted());
        assertFalse(damaged.options().touch());
        assertFalse(damaged.options().greetingsEnabled());
        assertFalse(damaged.options().audibleAt(LocalTime.of(18, 0)));
        String form = damaged.template();
        assertFalse(form.contains("private-input"));
        assertTrue(form.contains("静音=开"));
        assertTrue(form.contains("触碰=关"));
        assertTrue(form.contains("按时问候=关"));
        String reset = form.replace("确认重置=否", "确认重置=是");
        for (var refusal : List.of(form, form.replace("确认重置=否", "# 确认重置=是"), form + "确认重置=是",
                reset.replace("静音=开", ""), reset.replace("音乐音量=28", "音乐音量=101"))) {
            assertThrows(IOException.class, () -> damaged.save(refusal));
            assertArrayEquals(original, Files.readAllBytes(file));
        }
        assertThrows(IOException.class, () -> StudioRoomOptions.save(root, reset));
        var replacement = "other-broken-settings".getBytes(UTF_8);
        ProfileFiles.write(root, "studio", "room.txt", replacement);
        assertThrows(IOException.class, () -> damaged.save(reset));
        assertArrayEquals(replacement, Files.readAllBytes(file));
        var shown = StudioRoomOptions.read(root);
        var other = StudioRoomOptions.read(root);
        var saved = shown.save(shown.template().replace("确认重置=否", "确认重置=是")
                .replace("季节窗景=自动", "季节窗景=夏").replace("\n", "\r\n"));
        assertTrue(saved.muted());
        assertEquals(Season.SUMMER, saved.season());
        assertFalse(Files.readString(file).contains("确认重置"));
        assertThrows(IOException.class, () -> other.save(reset));
        assertThrows(IOException.class, () -> StudioRoomOptions.read(root).save(reset));
        assertEquals(saved, StudioRoomOptions.load(root));
    }

    @Test void unreadableSettingsStayMutedAndCannotBeResetFromAnUnknownVersion() throws IOException {
        var data = new byte[65_537];
        ProfileFiles.write(root, "studio", "room.txt", data);
        var blocked = StudioRoomOptions.read(root);
        assertTrue(blocked.damaged());
        assertFalse(blocked.canSave());
        assertTrue(blocked.options().muted());
        assertThrows(IOException.class, () -> blocked.save("确认重置=是\n" + new StudioRoomOptions().template()));
        assertArrayEquals(data, Files.readAllBytes(root.resolve("studio/room.txt")));
    }
}
