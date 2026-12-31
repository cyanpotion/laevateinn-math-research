package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
final class StudioTransferPickerTest {
    @TempDir Path root;

    @Test void suggestsTheFirstUnusedChildWithoutReservingOrModifyingIt() throws IOException {
        Path parent = Files.createDirectory(root.resolve("本地 备份"));
        Path first = parent.resolve("论文库副本");
        assertEquals(first, StudioTransfer.suggest(parent));
        assertTrue(Files.notExists(first));
        Files.createDirectory(first);
        Path occupied = Files.writeString(parent.resolve("论文库副本 2"), "已有资料");
        Files.createDirectory(parent.resolve("论文库副本 4"));
        Path gap = parent.resolve("论文库副本 3");
        assertEquals(gap, StudioTransfer.suggest(parent));
        assertEquals(gap, StudioTransfer.suggest(parent));
        assertTrue(Files.notExists(gap));
        assertEquals("已有资料", Files.readString(occupied));
        Files.createDirectory(parent.resolve("投稿包"));
        assertEquals(parent.resolve("投稿包 2"), StudioTransfer.suggest(parent, "投稿包"));
        assertTrue(Files.notExists(parent.resolve("投稿包 2")));
    }

    @Test void invalidParentsAreNotCreatedOrEchoed() throws IOException {
        Path missing = root.resolve("缺少目录");
        Path file = Files.writeString(root.resolve("已有文件"), "原文");
        for (var invalid : new Path[]{Path.of("相对路径"), missing, file, missing.resolve("..")}) {
            var exception = assertThrows(IOException.class, () -> StudioTransfer.suggest(invalid));
            assertFalse(exception.getMessage().contains(invalid.toString()));
        }
        for (String name : new String[]{"", ".", "..", "../越界", "目录/嵌套", root.toString()}) {
            assertThrows(IOException.class, () -> StudioTransfer.suggest(root, name));
        }
        assertTrue(Files.notExists(missing));
        assertEquals("原文", Files.readString(file));
    }

    @Test void aCollisionAfterPreviewAllowsRepickingAndCancellingTheSwitch() throws Exception {
        Path parent = Files.createDirectory(root.resolve("本地 备份"));
        Files.createDirectory(parent.resolve("论文库副本"));
        Path occupied = parent.resolve("论文库副本 2");
        Path next = parent.resolve("论文库副本 3");
        Path profile = root.resolve("profile");
        try (var room = new ResearchSession(root.resolve("game"), profile, true)) {
            room.nativeEditor();
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("add_topic", JSON.createObjectNode().put("title", "Paths").put("question", "Count the edges"));
            room.execute("press", JSON.createObjectNode().put("id", "start"));
            room.execute("save_draft", JSON.createObjectNode().put("title", "Paths").put("body", "A path."));
            Path source = room.collection;
            Path paper = room.paper.directory().getFileName();
            room.execute("press", JSON.createObjectNode().put("id", "settings"));

            room.directoryChooser = reply -> reply.accept(null);
            click(room, "copy_collection");
            assertFalse(room.formOpen());
            assertTrue(Files.notExists(occupied));

            room.directoryChooser = reply -> reply.accept(parent);
            click(room, "copy_collection");
            assertFalse(room.state().toString().contains(parent.getFileName().toString()));
            assertTrue(room.form.showing(), room.message);
            assertTrue(Files.notExists(occupied));
            Files.writeString(occupied, "另一程序的文件");
            click(room, "form_confirm");
            assertTrue(room.message.contains("已存在"), room.message);
            assertEquals("另一程序的文件", Files.readString(occupied));
            assertEquals(source, room.collection);

            click(room, "copy_collection");
            assertTrue(room.form.showing(), room.message);
            assertTrue(Files.notExists(next));
            click(room, "form_confirm");
            assertTrue(Files.isDirectory(next.resolve(paper).resolve(".git")), room.message);
            assertEquals("另一程序的文件", Files.readString(occupied));
            click(room, "form_cancel");
            assertEquals(source, room.collection);
            assertTrue(Files.isDirectory(source.resolve(paper).resolve(".git")));
            assertTrue(Files.notExists(profile.resolve("collection.txt")));
        }
    }

    @Test void switchingOpensTheSelectedCollectionWithoutAPathForm() throws Exception {
        Path destination = Files.createDirectory(root.resolve("另一个论文库 Læ"));
        Path profile = root.resolve("profile");
        try (var room = new ResearchSession(root.resolve("game"), profile, true)) {
            room.nativeEditor();
            room.execute("press", JSON.createObjectNode().put("id", "settings"));
            Path source = room.collection;
            room.directoryChooser = reply -> reply.accept(null);
            click(room, "collection");
            assertFalse(room.formOpen());
            assertEquals(source, room.collection);
            assertTrue(Files.notExists(profile.resolve("collection.txt")));

            room.directoryChooser = reply -> reply.accept(destination);
            click(room, "collection");
            assertFalse(room.formOpen());
            assertEquals(destination, room.collection, room.message);
        }
        try (var reopened = new ResearchSession(root.resolve("game"), profile, false)) {
            assertEquals(destination, reopened.collection);
        }
    }

    private static void click(ResearchSession room, String id) throws InterruptedException {
        var control = room.state().path("controls").valueStream()
                .filter(button -> id.equals(button.path("id").asText())).findFirst()
                .orElseThrow(() -> new AssertionError(id + " " + room.message));
        assertTrue(control.path("nativeOnly").asBoolean(), id);
        var point = JSON.createObjectNode().put("x", control.get("x").asInt()).put("y", control.get("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
        do {
            room.tick();
            if (!room.researchInProgress()) return;
            Thread.sleep(10);
        } while (true);
    }
}
