package com.xenoamess.cyan_potion.laevateinn.topics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopicPoolPrivacyTest {
    private static final Path RULES = Path.of("math_research_public");
    @TempDir Path home;

    @Test void linkedArchiveCannotExposeAnotherProfilesHistoryOrReplaceItsData() throws IOException {
        var source = new TopicPool(home.resolve("first"), RULES);
        var card = source.add("原始选题", "另一个档案的问题");
        var other = new TopicPool(home.resolve("second"), RULES);
        Path alias = Files.createLink(home.resolve("second/topics/pool.json"), home.resolve("first/topics/pool.json"));
        assertThrows(IOException.class, () -> other.request(10, "数学", List.of()));
        assertThrows(IOException.class, () -> other.add("新题", "其他问题"));
        assertTrue(Files.isSameFile(alias, home.resolve("first/topics/pool.json")));
        Files.delete(alias);
        assertEquals(List.of(card), source.cards());
        assertTrue(other.cards().isEmpty());
    }

    @Test void replacedDirectoryCannotReceiveAnInFlightDrawOrExposeItsContents() throws IOException {
        var first = new TopicPool(home, RULES);
        first.add("本机选题", "预览过的问题");
        var directory = home.resolve("topics");
        Files.move(directory, home.resolve("old"));
        var next = new TopicPool(home, RULES);
        var card = next.add("新档案", "未在本次授权的问题");
        assertThrows(IOException.class, () -> first.request(10, "数学", List.of()));
        assertThrows(IOException.class, () -> first.accept(10, "旧请求", List.of(),
                "{\"cutoff\":\"2025-01-01\",\"candidates\":[]}"));
        assertTrue(next.batches().isEmpty());
        assertEquals(List.of(card), next.cards());
        try (var entries = Files.list(directory)) {
            assertTrue(entries.noneMatch(Files::isDirectory));
        }
    }
}
