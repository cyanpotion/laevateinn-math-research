package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioDeskEntries.Entry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioDeskActivityTest {
    private static final String PAPER = "Private_Paper-1";
    @TempDir Path home;
    private Path profile;
    private Path collection;

    @BeforeEach void setup() throws IOException {
        profile = home.resolve("玩家");
        collection = Files.createDirectory(home.resolve("论文集"));
    }

    private StudioDeskActivity open() {
        return new StudioDeskActivity(profile, collection, PAPER);
    }

    private Path onlyRecord() throws IOException {
        try (var files = Files.list(profile.resolve("desk-activity"))) {
            var records = files.filter(file -> !file.endsWith(".profile.lock")).toList();
            assertEquals(1, records.size());
            return records.getFirst();
        }
    }

    private static Entry entry(String id) {
        return new Entry(id, 1, 0, "记录", "", id, id.startsWith("player"));
    }

    @Test void mergesBeforeInstructionsAndSharedReplyEventsAndRetainsStableTimesAfterRestart() throws IOException {
        var history = List.of(entry("topic"), entry("topic-evidence"), entry("event:0"), entry("player-a"),
                entry("player-b"), entry("reply:3"), entry("event:3"), entry("shelf"));
        List<Entry> rows;
        Instant start = Instant.now();
        try (var activity = open()) {
            assertFalse(activity.failed());
            assertEquals(history, activity.merge(history));
            assertFalse(Files.exists(profile));
            activity.add(0, 1, "开题");
            activity.add(1, 1, "检索图论");
            activity.add(2, 1, "打开来源");
            activity.add(3, 1, "正在编译");
            activity.add(3, 1, "编译通过");
            activity.add(4, 7, "核验完成");
            assertEquals(6, activity.revision());
            rows = activity.merge(history);
            assertEquals(List.of("topic", "topic-evidence", "开题", "event:0", "检索图论", "player-a", "打开来源",
                    "player-b", "正在编译", "编译通过", "reply:3", "event:3", "核验完成", "shelf"),
                    rows.stream().map(Entry::text).toList());
            assertEquals(rows, activity.merge(rows));
            assertThrows(UnsupportedOperationException.class, rows::clear);
            assertFalse(rows.get(2).time().isBlank());
            assertEquals(7, rows.get(12).step());
        }
        var lines = Files.readAllLines(onlyRecord());
        assertEquals(7, lines.size());
        Instant first = Instant.parse(lines.get(1).split("\t")[3]);
        assertFalse(first.isBefore(start));
        assertFalse(first.isAfter(Instant.now()));
        try (var restarted = open()) {
            assertFalse(restarted.failed());
            assertEquals(rows, restarted.merge(history));
        }
    }

    @Test void onlyPublicDetailsReachMemoryAndDiskAndTheLiveViewDoesNotRepeatTheLastEvent() throws IOException {
        String cleaned = "翻阅 https://example.test/paper，核对 χ(G)\n第 2 页\t已完成";
        try (var activity = open()) {
            for (String privateText : List.of("Bearer fixture", "a＠example.test", "C:\\Users\\fixture",
                    "/home/fixture", "https://example.test/path?token=fixture", "账号：甲", "\u202e", "  ")) {
                activity.add(0, 1, privateText);
            }
            activity.add(0, 1, null);
            activity.add(-1, 1, "无效事件");
            activity.add(0, 8, "无效步骤");
            assertEquals(0, activity.revision());
            assertFalse(Files.exists(profile));
            activity.add(0, 1, "翻阅 https://example.test/paper?q=fixture#hidden，核对 χ(G)\n第 2 页\t已完成");
            var live = new Entry("live", 1, 0, "当前操作", "", cleaned, false);
            var rows = activity.merge(List.of(live));
            assertEquals(1, rows.size());
            assertEquals(cleaned, rows.getFirst().text());
            assertTrue(rows.getFirst().id().startsWith("activity:"));
        }
        var lines = Files.readAllLines(onlyRecord());
        assertEquals(2, lines.size());
        assertEquals(cleaned, new String(Base64.getDecoder().decode(lines.get(1).split("\t")[4]), UTF_8));
        try (var restarted = open()) {
            assertEquals(cleaned, restarted.merge(List.of()).getFirst().text());
        }
    }

    @Test void archivesDoNotFollowAnotherProfileCollectionOrPaper() throws IOException {
        try (var activity = open()) {
            activity.add(1, 2, "正在选刊");
        }
        var other = home.resolve("another");
        var shelf = Files.createDirectory(home.resolve("second"));
        Path file = onlyRecord();
        assertTrue(file.getFileName().toString().matches("[0-9a-f]{64}\\.tsv"));
        assertFalse(Files.readString(file).contains(PAPER));
        Files.copy(file, Files.createDirectories(other.resolve("desk-activity")).resolve(file.getFileName()));
        try (var different = new StudioDeskActivity(other, collection, PAPER);
             var elsewhere = new StudioDeskActivity(profile, shelf, PAPER);
             var paper = new StudioDeskActivity(profile, collection, "private_paper-1");
             var invalid = new StudioDeskActivity(profile, collection, "../paper")) {
            for (var one : List.of(different, elsewhere, paper)) {
                assertFalse(one.failed());
                assertTrue(one.merge(List.of()).isEmpty());
            }
            assertTrue(invalid.failed());
        }
        try (var files = Files.list(collection)) {
            assertTrue(files.findAny().isEmpty());
        }
    }

    @Test void burstsAndConcurrentWindowsAreMergedUnderTheProfileLock() {
        var first = open();
        var second = open();
        try (first; second) {
            for (int i = 0; i < 70; i++) {
                first.add(2 * i, 4, "构建 " + i);
                second.add(2 * i + 1, 4, "验证 " + i);
            }
        }
        assertFalse(first.failed());
        assertFalse(second.failed());
        first.add(141, 4, "已关闭");
        first.close();
        try (var restarted = open()) {
            var rows = restarted.merge(List.of());
            assertEquals(140, rows.size());
            assertEquals(140, rows.stream().map(Entry::id).distinct().count());
            for (int i = 0; i < 70; i++) {
                assertEquals("构建 " + i, rows.get(2 * i).text());
                assertEquals("验证 " + i, rows.get(2 * i + 1).text());
            }
        }
    }

    @Test void aDamagedOrPrivateArchiveBlocksWritesButKeepsNewPublicActivityInMemory() throws IOException {
        try (var activity = open()) {
            activity.add(0, 1, "开题");
        }
        Path file = onlyRecord();
        String scope = file.getFileName().toString().replace(".tsv", "");
        String data = Files.readString(file);
        String row = data.substring(data.indexOf('\n') + 1);
        String secret = Base64.getEncoder().encodeToString("/home/fixture".getBytes(UTF_8));
        String privateRow = row.substring(0, row.lastIndexOf('\t') + 1) + secret + "\n";
        String check = StudioReadTools.hash((scope + "\n" + privateRow).getBytes(US_ASCII));
        for (String invalid : List.of("", data.stripTrailing(), data.repeat(2), "v1\t" + check + "\n" + privateRow)) {
            Files.writeString(file, invalid);
            try (var activity = open()) {
                assertTrue(activity.failed());
                assertTrue(activity.merge(List.of()).isEmpty());
                activity.add(1, 1, "新进度");
                assertEquals("新进度", activity.merge(List.of()).getFirst().text());
            }
            assertEquals(invalid, Files.readString(file));
        }
    }

    @Test void aWriteFailureIsReportedAndNeverReplacesAnExternalChange() throws IOException {
        try (var activity = open()) {
            activity.add(0, 1, "开题");
        }
        Path file = onlyRecord();
        var active = open();
        try (active) {
            Files.writeString(file, "changed");
            active.add(1, 1, "完成");
        }
        assertTrue(active.failed());
        assertEquals(2, active.merge(List.of()).size());
        assertEquals("changed", Files.readString(file));
    }
}
