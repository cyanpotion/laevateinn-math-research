package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioTransferDestinationTest {
    @TempDir Path root;

    @Test void checksNetworkAndMalformedNamesWithoutProbingTheFilesystem() {
        assertNull(StudioTransfer.localTarget("\\\\example.invalid\\share\\copy"));
        assertNull(StudioTransfer.localTarget(" //example.invalid/share/copy "));
        assertNull(StudioTransfer.localTarget("invalid\0path"));
        assertNull(StudioTransfer.localTarget(root.resolve("../copy").toString()));
        assertEquals(root.resolve("副本"), StudioTransfer.localTarget(" " + root.resolve("副本") + " "));
    }

    private String choose(String input) throws Exception {
        Path home = root.resolve("安装目录");
        Path profile = root.resolve("玩家");
        Path source = Files.createDirectories(home.resolve("researches"));
        try (var room = new ResearchSession(home, profile, false)) {
            room.execute("press", JSON.createObjectNode().put("id", "settings"));
            room.editor = (title, text, accept) -> {
                assertEquals("", text, "An empty collection cannot reach the copy decision");
                accept.accept(input);
            };
            StudioTransfer.request(room, home, profile);
            long start = System.nanoTime();
            while (room.researchInProgress()) {
                if (System.nanoTime() - start > Duration.ofSeconds(10).toNanos()) fail("Preview did not finish");
                Thread.sleep(10);
                room.tick();
            }
            assertEquals(source, room.collection);
            assertFalse(Files.exists(profile.resolve("collection.txt")));
            assertFalse(room.message.contains(root.toString()));
            return room.message;
        }
    }

    @Test void invalidOrReservedLocationsExplainHowToRetryWithoutEchoingTheInput() throws Exception {
        var relative = choose("相对路径");
        assertTrue(relative.contains("本机绝对路径"), relative);
        Path reserved = root.resolve("安装目录/target/副本");
        var blocked = choose(reserved.toString());
        assertTrue(blocked.contains("构建输出"), blocked);
        assertFalse(Files.exists(reserved));
    }

    @Test void distinguishesAnOccupiedTargetAndMissingParentFromAnEmptyOriginal() throws Exception {
        Path target = Files.createDirectory(root.resolve("中文 目录"));
        var occupied = choose(target.toString());
        assertTrue(occupied.contains("已存在"), occupied);
        var missingParent = choose(root.resolve("缺少父目录/新副本").toString());
        assertTrue(missingParent.contains("父目录"), missingParent);
        assertFalse(Files.exists(root.resolve("缺少父目录")));
        var empty = choose(target.resolve("新副本").toString());
        assertTrue(empty.contains("没有可迁移"), empty);
        assertFalse(Files.exists(target.resolve("新副本")));
    }
}
