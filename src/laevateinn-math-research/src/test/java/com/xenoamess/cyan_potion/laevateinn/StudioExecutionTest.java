package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature;
import com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.*;
import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

class StudioExecutionTest {
    @TempDir Path root;

    private Path profile() { return root.resolve("profile"); }
    private Path file() { return profile().resolve("execution/debug-modes.tsv"); }

    private static void all(StudioExecution settings, Mode expected) {
        for (var feature : Feature.values()) {
            assertEquals(expected, settings.mode(feature));
            assertEquals(expected == CODEX, settings.codex(feature));
        }
    }

    @Test void defaultsAreCodexWithoutCreatingFilesAndOnlyNewPapersShareTheirChoice() throws IOException {
        var settings = new StudioExecution(profile());
        assertFalse(settings.damaged());
        assertTrue(settings.current());
        all(settings, CODEX);
        assertTrue(Files.notExists(profile()));
        assertEquals("直连", DIRECT.label());
        assertEquals("Codex", CODEX.label());
        for (var paper : List.of(ADVICE, DISCUSSION, RESEARCH)) {
            assertEquals("新论文", paper.label());
            settings.save(paper, DIRECT);
            var reopened = new StudioExecution(profile());
            for (var alias : List.of(ADVICE, DISCUSSION, RESEARCH)) assertFalse(reopened.codex(alias));
            for (var separate : List.of(CHAT, DRAW, TEST)) assertTrue(reopened.codex(separate));
            assertEquals(List.of("CHAT\tCODEX", "DRAW\tCODEX", "RESEARCH\tDIRECT", "TEST\tCODEX"),
                    Files.readAllLines(file()).subList(1, 5));
            settings.save(RESEARCH, CODEX);
        }
        settings.saveAll(DIRECT);
        all(new StudioExecution(profile()), DIRECT);
        settings.save(DRAW, CODEX);
        assertTrue(settings.codex(DRAW));
        for (var other : List.of(CHAT, RESEARCH, TEST)) assertFalse(settings.codex(other));
        settings.saveAll(CODEX);
        all(new StudioExecution(profile()), CODEX);
        assertTrue(settings.current());
    }

    @Test void obsoleteDefaultsStayIgnoredButPreviouslyBoundPapersCanUseDirect() throws IOException {
        new StudioExecution(profile()).saveAll(DIRECT);
        Path old = Files.move(file(), file().resolveSibling("modes.tsv"));
        var previous = Files.readAllBytes(old);
        var player = new StudioExecution(profile());
        assertTrue(player.current());
        all(player, CODEX);
        assertEquals(CODEX, player.requireAvailable(CODEX));
        assertEquals(DIRECT, player.requireAvailable(DIRECT));
        assertTrue(Files.notExists(file()));
        player.saveAll(DIRECT);
        all(player, DIRECT);
        assertEquals(DIRECT, player.requireAvailable(DIRECT));
        Files.delete(file());
        assertThrows(StudioConsent.Unavailable.class, () -> player.requireAvailable(DIRECT));
        assertArrayEquals(previous, Files.readAllBytes(old));
        Files.writeString(old, "damaged legacy setting");
        assertTrue(new StudioExecution(profile()).current());
    }

    @Test void anotherWindowCannotReplaceAChangedRecordEvenAfterSwitchingBack() throws IOException {
        var first = new StudioExecution(profile());
        var absent = new StudioExecution(profile());
        first.saveAll(DIRECT);
        assertFalse(absent.current());
        assertThrows(IOException.class, () -> absent.save(CHAT, CODEX));
        var stale = new StudioExecution(profile());
        first.save(CHAT, CODEX);
        first.save(CHAT, DIRECT);
        var before = Files.readAllBytes(file());
        assertFalse(stale.current());
        assertThrows(IOException.class, () -> stale.saveAll(CODEX));
        assertArrayEquals(before, Files.readAllBytes(file()));
        all(stale, DIRECT);
        assertTrue(first.current());
        Files.delete(file());
        assertFalse(first.current());
        assertThrows(IOException.class, () -> first.save(TEST, CODEX));
        assertTrue(Files.notExists(file()));
    }

    @Test void malformedOrPartialRecordsAreNeverOverwritten() throws IOException {
        var editor = new StudioExecution(profile());
        editor.saveAll(DIRECT);
        var text = Files.readString(file());
        for (var invalid : List.of("", text.substring(0, text.length() - 1), "x".repeat(513),
                text.replace("v1", "v2"), text.replace("DRAW", "CHAT"), text.replace("DIRECT", "DEFAULT"),
                text.replace("RESEARCH", "ADVICE"), text.substring(0, 3) + "bad" + text.substring(text.indexOf('\n')),
                text + "TEST\tCODEX\n")) {
            Files.writeString(file(), invalid);
            var damaged = new StudioExecution(profile());
            assertTrue(damaged.damaged());
            assertFalse(damaged.current());
            assertThrows(StudioConsent.Unavailable.class, () -> damaged.requireAvailable(DIRECT));
            assertFalse(editor.current());
            assertThrows(IOException.class, () -> damaged.save(CHAT, DIRECT));
            assertThrows(IOException.class, () -> damaged.saveAll(CODEX));
            assertThrows(IOException.class, () -> editor.saveAll(CODEX));
            assertEquals(invalid, Files.readString(file()));
            all(editor, DIRECT);
        }
    }

    @Test void hardLinksAndRedirectedFoldersAreRejectedBeforeSaving() throws Exception {
        var editor = new StudioExecution(profile());
        editor.saveAll(DIRECT);
        var copy = Files.createLink(root.resolve("outside"), file());
        byte[] saved = Files.readAllBytes(copy);
        assertTrue(new StudioExecution(profile()).damaged());
        assertFalse(editor.current());
        assertThrows(IOException.class, () -> editor.saveAll(CODEX));
        assertArrayEquals(saved, Files.readAllBytes(copy));

        var other = Files.createDirectory(root.resolve("other-profile"));
        var redirected = Files.createDirectory(root.resolve("outside-folder"));
        var alias = other.resolve("execution");
        if (File.separatorChar == '\\') {
            var child = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                    alias.toString(), redirected.toString()).start();
            assertEquals(0, child.waitFor());
        } else {
            Files.createSymbolicLink(alias, redirected);
        }
        try {
            var blocked = new StudioExecution(other);
            assertTrue(blocked.damaged());
            assertFalse(blocked.current());
            assertThrows(IOException.class, () -> blocked.save(CHAT, DIRECT));
            try (var files = Files.list(redirected)) {
                assertTrue(files.findAny().isEmpty());
            }
        } finally {
            Files.delete(alias);
        }
    }

    @Test void simultaneousWindowsCommitOnlyOneCompleteSetOfChoices() throws Exception {
        var a = new StudioExecution(profile());
        var b = new StudioExecution(profile());
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = pool.submit(() -> race(a, DIRECT, barrier));
            var right = pool.submit(() -> race(b, CODEX, barrier));
            boolean firstWon = left.get(10, TimeUnit.SECONDS);
            assertNotEquals(firstWon, right.get(10, TimeUnit.SECONDS));
            assertEquals(firstWon, a.current());
            assertEquals(!firstWon, b.current());
            var winner = firstWon ? a : b;
            var expected = firstWon ? DIRECT : CODEX;
            pool.submit(() -> all(winner, expected)).get(10, TimeUnit.SECONDS);
            all(new StudioExecution(profile()), expected);
        }
    }

    private static boolean race(StudioExecution settings, Mode mode, CyclicBarrier barrier) throws Exception {
        barrier.await(5, TimeUnit.SECONDS);
        try {
            settings.saveAll(mode);
            return true;
        } catch (IOException stale) {
            return false;
        }
    }
}
