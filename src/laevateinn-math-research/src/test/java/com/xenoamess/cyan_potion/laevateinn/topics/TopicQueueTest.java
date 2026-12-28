package com.xenoamess.cyan_potion.laevateinn.topics;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue.Entry;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue.Snapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class TopicQueueTest {
    @TempDir Path root;

    private TopicQueue queue() {
        return new TopicQueue(root.resolve("player"), root.resolve("未创建的论文集合"));
    }

    private static Card card(String id) {
        return new Card(id, "无标号图", "如何计数？", "图论", "手录", "B", true, false,
                "", "本地证据", "原评语", "需补证", "batch");
    }

    private static Entry entry(String id, int goal) {
        return Entry.of(card(id), goal);
    }

    private Path recordFile() throws IOException {
        try (var files = Files.list(root.resolve("player/topic-queues"))) {
            return files.filter(p -> p.toString().endsWith(".txt")).findFirst().orElseThrow();
        }
    }

    @Test
    void restartRestoresOnlyTheOrderedSelectionAndPerCardGoals() throws IOException {
        var queue = queue();
        Snapshot initial = queue.read();
        assertTrue(initial.entries().isEmpty());
        assertFalse(Files.exists(root.resolve("player")));
        Entry first = entry("b", 0);
        Entry second = entry("a", 100);
        var edits = new ArrayList<>(List.of(first, second, first));
        Snapshot saved = queue.replace(initial, edits);
        edits.clear();
        assertEquals(List.of(first, second), saved.entries());
        assertThrows(UnsupportedOperationException.class, () -> saved.entries().clear());
        assertEquals(saved, queue().read());
        Snapshot reordered = queue().replace(saved, List.of(second, entry("b", 60)));
        assertEquals(List.of(second, entry("b", 60)), queue.read().entries());
        assertNotEquals(saved.version(), reordered.version());
        String data = Files.readString(recordFile());
        for (String privateText : List.of("无标号图", "如何计数", "本地证据", "原评语", "batch", "未创建的论文集合",
                root.toString())) assertFalse(data.contains(privateText));
        assertFalse(Files.exists(root.resolve("未创建的论文集合")));
    }

    @Test
    void restoringAHandwrittenSelectionDoesNotOpenOrModifyThePool() throws IOException {
        Path player = root.resolve("player");
        var pool = new TopicPool(player, root.resolve("rules"));
        Card pending = pool.add("循环图着色", "相邻顶点颜色不同，有多少种着色？");
        Entry selected = Entry.of(pending, 70);
        Snapshot saved = queue().replace(queue().read(), List.of(selected));
        assertEquals(saved, queue().read());
        assertEquals(List.of(pending), new TopicPool(player, root.resolve("rules")).cards());
        assertTrue(selected.matches(pool.trash(pending.id())));
        assertTrue(selected.matches(pool.restore(pending.id())));
        assertTrue(selected.matches(pool.markStarted(pending.id(), "local-paper")));
        assertEquals(saved, queue().read());
    }

    @Test
    void staleAndForeignWindowsCannotOverwriteEvenAfterClearing() throws IOException {
        var queue = queue();
        var otherPlayer = new TopicQueue(root.resolve("other"), root.resolve("未创建的论文集合"));
        var otherCollection = new TopicQueue(root.resolve("player"), root.resolve("不同集合"));
        var same = new TopicQueue(root.resolve("player/."), root.resolve("x/../未创建的论文集合"));
        Snapshot empty = queue.read();
        Snapshot first = same.replace(empty, List.of(entry("card", 70)));
        for (TopicQueue other : List.of(otherPlayer, otherCollection)) {
            assertTrue(other.read().entries().isEmpty());
            assertThrows(IOException.class, () -> other.replace(empty, first.entries()));
            other.replace(other.read(), List.of(entry("card", 80)));
        }
        assertEquals(first, queue.read());
        Snapshot cleared = queue.replace(first, List.of());
        assertEquals(cleared, same.read());
        assertTrue(cleared.entries().isEmpty());
        assertThrows(IOException.class, () -> queue.replace(first, first.entries()));
        assertThrows(IOException.class, () -> queue.replace(empty, first.entries()));
        assertEquals(List.of(entry("card", 80)), otherCollection.read().entries());
    }

    @Test
    void fingerprintIncludesReassessmentAndQuestionButExcludesLiveStatus() {
        Entry pin = entry("id", 70);
        assertFalse(pin.matches(null));
        assertFalse(pin.matches(card("other")));
        assertTrue(pin.matches(new Card("id", "无标号图", "如何计数？", "图论", "手录", "B", true, true,
                "linked", "本地证据", "原评语", "需补证", "batch")));
        assertFalse(pin.matches(new Card("id", "无标号图", "如何计数？", "图论", "手录", "B", true, false,
                "", "本地证据", "原评语", "需补证", "new-batch")));
        assertFalse(pin.matches(new Card("id", "无标号图", "如何计数？", "图论", "手录", "冻结", true, false,
                "", "本地证据", "原评语", "需补证", "batch")));
        assertFalse(pin.matches(new Card("id", "无标号图", "如何计数？", "图论", "手录", "B", true, false,
                "", "本地证据", "原评语", "新条件", "batch")));
        assertFalse(pin.matches(new Card("id", "无标号图", "如何构造？", "图论", "手录", "B", true, false,
                "", "本地证据", "原评语", "需补证", "batch")));
        assertFalse(pin.matches(new Card("id", "无标号", "图如何计数？", "图论", "手录", "B", true, false,
                "", "本地证据", "原评语", "需补证", "batch")));
    }

    @Test
    void invalidInputsCannotSilentlyReplaceAnExistingQueue() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> entry("x", -1));
        assertThrows(IllegalArgumentException.class, () -> entry("x", 101));
        assertThrows(IllegalArgumentException.class, () -> entry("x\ny", 10));
        assertThrows(IllegalArgumentException.class, () -> new Entry("x", "untrusted text", 10));
        var queue = queue();
        var entries = IntStream.range(0, 1001).mapToObj(i -> entry("id" + i, 70)).toList();
        Snapshot full = queue.replace(queue.read(), entries);
        assertEquals(full, queue().read());
        var conflicting = new ArrayList<>(entries);
        conflicting.add(entry("id1000", 71));
        assertThrows(IOException.class, () -> queue.replace(full, conflicting));
        assertThrows(IOException.class, () -> queue.replace(full, List.of(entry("a", 70), entry("a", 80))));
        assertEquals(full, queue.read());
    }

    @Test void queueCanGrowPastTheProfileRecordQuotaReopenAndShrink() throws IOException {
        String prefix = "a".repeat(90), hash = "b".repeat(64);
        var entries = IntStream.range(0, 104_000)
                .mapToObj(i -> new Entry(prefix + (100_000 + i), hash, i % 101)).toList();
        var store = queue();
        var original = store.read();
        var saved = store.replace(original, entries);
        assertTrue(Files.size(recordFile()) > 16 * 1024 * 1024);
        var reopened = queue().read();
        assertEquals(saved.version(), reopened.version());
        assertTrue(entries.equals(reopened.entries()));
        assertThrows(IOException.class, () -> store.replace(original, List.of()));
        var reduced = queue().replace(reopened, List.of(entries.getLast(), entries.getFirst()));
        assertEquals(reduced, queue().read());
        assertEquals(List.of(entries.getLast(), entries.getFirst()), reduced.entries());
    }

    // Write the original v1 representation independently of the queue encoder.
    private static String legacy(Path file, String rows) throws Exception {
        String scope = file.getFileName().toString().substring("queue-".length(), "queue-".length() + 64);
        String body = "v1\t12345678-1234-1234-1234-123456789abc\n" + rows;
        var digest = MessageDigest.getInstance("SHA-256");
        for (String field : List.of(scope, body)) {
            var bytes = field.getBytes(UTF_8);
            digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
            digest.update(bytes);
        }
        String version = HexFormat.of().formatHex(digest.digest());
        Files.writeString(file, version + "\n" + body);
        return version;
    }

    @Test void oldV1QueuesStayEditableButMalformedRowsWithValidDigestsFailClosed() throws Exception {
        var store = queue();
        store.replace(store.read(), List.of());
        var file = recordFile();
        String row = "a\t" + "c".repeat(64) + "\t100\n";
        String version = legacy(file, row);
        var before = queue().read();
        assertEquals(new Snapshot(version, List.of(new Entry("a", "c".repeat(64), 100))), before);
        var saved = store.replace(before, List.of(entry("x", 0)));
        assertEquals(saved, queue().read());
        for (String invalid : List.of(row + row, row.replace("100", "00"), row.replace("100", "101"),
                "x".repeat(200_000) + row, "无效" + row, row + "\n", row.stripTrailing())) {
            legacy(file, invalid);
            var contents = Files.readAllBytes(file);
            assertThrows(IOException.class, store::read);
            assertThrows(IOException.class, () -> store.replace(saved, List.of()));
            assertArrayEquals(contents, Files.readAllBytes(file));
        }
    }

    @Test
    void modifiedOrMisplacedRecordsFailClosedOnReadAndReplace() throws IOException {
        var queue = queue();
        Snapshot saved = queue.replace(queue.read(), List.of(entry("a", 70)));
        Path file = recordFile();
        String original = Files.readString(file);
        var other = new TopicQueue(root.resolve("player"), root.resolve("different"));
        Snapshot otherSaved = other.replace(other.read(), List.of(entry("b", 80)));
        try (var files = Files.list(file.getParent())) {
            Path misplaced = files.filter(p -> !file.equals(p) && p.toString().endsWith(".txt")).findFirst().orElseThrow();
            Files.writeString(misplaced, original);
            assertThrows(IOException.class, other::read);
            assertThrows(IOException.class, () -> other.replace(otherSaved, List.of()));
        }
        for (String corrupt : List.of("", original.stripTrailing(), original.replace("\t70\n", "\t80\n"),
                original + "\n", "x".repeat(200_000))) {
            Files.writeString(file, corrupt);
            assertThrows(IOException.class, queue::read);
            assertThrows(IOException.class, () -> queue.replace(saved, List.of()));
            assertEquals(corrupt, Files.readString(file));
        }
    }

    @Test
    void exactlyOneConcurrentWindowCanSaveTheDisplayedVersion() throws Exception {
        Snapshot before = queue().read();
        var go = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = List.of("a", "b").stream().map(id -> workers.submit(() -> {
                var window = queue();
                go.await();
                try {
                    return window.replace(before, List.of(entry(id, 70)));
                } catch (IOException conflict) {
                    assertTrue(conflict.getMessage().contains("已更新"), conflict::getMessage);
                    return null;
                }
            })).toList();
            go.countDown();
            int saved = 0;
            for (var result : results) {
                Snapshot after = result.get(10, TimeUnit.SECONDS);
                if (after != null) {
                    assertEquals(after, queue().read());
                    saved++;
                }
            }
            assertEquals(1, saved);
        }
    }
}
