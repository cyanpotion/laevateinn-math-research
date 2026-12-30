package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioKeymapTest {
    @TempDir Path root;

    @Test void absentKeymapKeepsBothLegacyShortcutsWithoutWritingAnything() throws IOException {
        var profile = root.resolve("甲");
        var loaded = StudioKeymap.load(profile);
        assertFalse(Files.exists(profile));
        var choices = StudioKeymap.choices();
        assertEquals(21, new HashSet<>(choices).size());
        assertEquals(21, choices.size());
        assertThrows(UnsupportedOperationException.class, () -> choices.add("CTRL+V"));
        var original = List.of("room", "pool", "library", "settings");
        for (int i = 1; i <= 12; i++) {
            String expected = i <= 4 ? original.get(i - 1) : "";
            assertEquals("F" + i, choices.get(i - 1));
            assertEquals(expected, loaded.action("F" + i));
            if (i <= 9) {
                assertEquals("ALT+" + i, choices.get(11 + i));
                assertEquals(expected, loaded.action("ALT+" + i));
            }
        }
        assertEquals(StudioKeymap.defaults().template(), loaded.template());
        assertEquals("F1、Alt+1", loaded.keys("room"));
        assertEquals("无", loaded.keys("more"));
        assertEquals("", loaded.action(null));
    }

    @Test void editorReassignsKeysAcrossPagesAndCanClearOrRestoreAll() throws IOException {
        var initial = StudioKeymap.load(root);
        String form = initial.template().replace("研究室=F1、Alt+1", "研究室 = alt+1")
                .replace("思维池=F2、Alt+2", "思维池=无").replace("更多功能=无", "更多功能=F1, f10，Alt+9、Alt+2")
                .replace("研究成就=无", "研究成就=F12")
                .replace("研究状态=无", "研究状态=F2").replace("操作手册=无", "操作手册=F11")
                .replace("\n", "\r\n") + "# private-comment";
        var saved = initial.save(root, form);
        var restored = StudioKeymap.load(root);
        assertEquals(saved.template(), restored.template());
        assertEquals("more", restored.action("F1"));
        assertEquals("more", restored.action("ALT+9"));
        assertEquals("F1、F10、Alt+2、Alt+9", restored.keys("more"));
        assertEquals("more", restored.action("ALT+2"));
        assertEquals("career", restored.action("F12"));
        assertEquals("resources", restored.action("F2"));
        assertEquals("guide", restored.action("F11"));
        assertEquals("无", restored.keys("pool"));
        assertFalse(Files.readString(root.resolve("studio/keymap.txt")).contains("private-comment"));
        var cleared = restored.save(root, "清空全部\r\n");
        assertTrue(StudioKeymap.choices().stream().allMatch(key -> cleared.action(key).isEmpty()));
        assertEquals(cleared.template(), StudioKeymap.load(root).template());
        var reset = cleared.save(root, "恢复默认");
        assertEquals(initial.template(), reset.template());
        assertEquals(initial.template(), StudioKeymap.load(root).template());
    }

    @Test void savedDailyKeysJoinMoreWithoutEditingTheProfileUntilSave() throws IOException {
        var old = """
                v1 186adad4-ab98-4448-889c-3cc3be38e171
                room=F1
                pool=F2
                library=F3
                settings=F4
                more=F5
                daily=F8、Alt+6
                career=无
                resources=无
                guide=无
                """;
        ProfileFiles.write(root, "studio", "keymap.txt", old.getBytes(UTF_8));
        var loaded = StudioKeymap.load(root);
        assertEquals("F5、F8、Alt+6", loaded.keys("more"));
        assertEquals("more", loaded.action("ALT+6"));
        assertFalse(loaded.template().contains("窗边日常"));
        var file = root.resolve("studio/keymap.txt");
        assertEquals(old, Files.readString(file));
        loaded.save(root, loaded.template());
        assertTrue(Files.readString(file).contains("more=F5、F8、Alt+6\ndaily=无\n"));
        assertEquals(loaded.template(), StudioKeymap.load(root).template());
    }

    @Test void conflictsReservedKeysAndPastedCommandsCannotChangeAnyBinding() throws IOException {
        var current = StudioKeymap.defaults().save(root, "恢复默认");
        String form = current.template();
        var file = root.resolve("studio/keymap.txt");
        byte[] prior = Files.readAllBytes(file);
        var conflict = assertThrows(IOException.class, () ->
                current.save(root, form.replace("更多功能=无", "更多功能=alt+1")));
        assertTrue(conflict.getMessage().contains("研究室") && conflict.getMessage().contains("更多功能"));
        for (String key : List.of("F13", "F0", "Alt+0", "Alt+10", "Ctrl+V", "Tab", "Esc", "Shift+F1",
                "Alt+F4", "Alt+Space", "Ctrl+Space", "F5、f5", "F5,,F6", "F5，", "无,F8", "", "private-key")) {
            String bad = form.replace("更多功能=无", "更多功能=" + key);
            var failure = assertThrows(IOException.class, () -> current.save(root, bad));
            assertFalse(failure.getMessage().contains("private-key"));
            assertEquals("", current.action(key));
        }
        for (var invalid : List.of(form.replace("思维池=F2、Alt+2", ""), form + "研究室=无", "恢复默认\n" + form,
                form.replace("研究状态=无", "auto_start=F5"), form + "授权=F5", "x".repeat(4097))) {
            assertThrows(IOException.class, () -> current.save(root, invalid));
        }
        assertThrows(IOException.class, () -> current.save(root, null));
        assertArrayEquals(prior, Files.readAllBytes(file));
    }

    @Test void concurrentEditorsCannotOverwriteEvenAfterBindingsAreRestored() throws Exception {
        var initial = StudioKeymap.load(root);
        Callable<Boolean> change = () -> {
            try {
                initial.save(root, initial.template().replace("更多功能=无", "更多功能=F5"));
                return true;
            } catch (IOException stale) {
                return false;
            }
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = pool.invokeAll(List.of(change, change));
            assertNotEquals(results.getFirst().get(), results.getLast().get());
        }
        var first = StudioKeymap.load(root);
        assertEquals("more", first.action("F5"));
        var reset = first.save(root, "恢复默认");
        reset.save(root, first.template());
        assertThrows(IOException.class, () -> first.save(root, "清空全部"));
        assertEquals("more", StudioKeymap.load(root).action("F5"));
        var other = root.resolve("乙");
        assertThrows(IOException.class, () -> initial.save(other, "恢复默认"));
        assertFalse(Files.exists(other));
    }

    @Test void oldProfilesAndUnknownKeymapLayoutsAreNeverSilentlyReplaced() throws IOException {
        ProfileFiles.write(root, "studio", "room.txt", "原有偏好".getBytes(UTF_8));
        var initial = StudioKeymap.load(root);
        var saved = initial.save(root, "恢复默认");
        Path file = root.resolve("studio/keymap.txt");
        String canonical = Files.readString(file);
        for (String bad : List.of(canonical.replace("v1 ", "v2 "), canonical.replace("room=", "auto_start="),
                canonical.replace("F1、", "F2、"), canonical.replace("guide=无\n", ""), "private-input")) {
            ProfileFiles.write(root, "studio", "keymap.txt", bad.getBytes(UTF_8));
            var failure = assertThrows(IOException.class, () -> StudioKeymap.load(root));
            assertFalse(failure.getMessage().contains("private-input"));
            assertFalse(failure.getMessage().contains(root.toString()));
            assertThrows(IOException.class, () -> saved.save(root, "恢复默认"));
            assertThrows(IOException.class, () -> StudioKeymap.defaults().save(root, "清空全部"));
            assertEquals(bad, Files.readString(file));
        }
        assertEquals("原有偏好", Files.readString(root.resolve("studio/room.txt")));
    }
}
