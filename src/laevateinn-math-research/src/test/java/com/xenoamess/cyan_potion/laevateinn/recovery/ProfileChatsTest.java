package com.xenoamess.cyan_potion.laevateinn.recovery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

class ProfileChatsTest {
    @TempDir Path root;

    @Test void readingAnOlderProfileCreatesNeitherDirectoryNorLock() throws IOException {
        Path profile = root.resolve("player");
        assertTrue(ProfileFiles.readChats(profile).isEmpty());
        assertTrue(Files.notExists(profile));
        Files.createDirectory(profile);
        assertTrue(ProfileFiles.readChats(profile).isEmpty());
        Path directory = Files.createDirectory(profile.resolve("chat-history"));
        assertTrue(ProfileFiles.readChats(profile).isEmpty());
        try (var entries = Files.list(directory)) {
            assertEquals(0, entries.count());
        }
        assertThrows(IOException.class, () -> ProfileFiles.readChats(Path.of("player")));
        assertThrows(IOException.class, () -> ProfileFiles.updateChats(root.resolve("child/../player"), old -> fail()));
    }

    @Test void completeArchiveCanGrowPastTheSmallRecordLimitAndShrink() throws IOException {
        int length = 16 * 1024 * 1024 + 1;
        ProfileFiles.updateChats(root, old -> {
            assertTrue(old.isEmpty());
            byte[] data = new byte[length];
            data[length - 1] = 7;
            return data;
        });
        assertEquals(length, Files.size(root.resolve("chat-history/conversations.bin")));
        assertEquals(7, ProfileFiles.readChats(root).orElseThrow()[length - 1]);
        ProfileFiles.updateChats(root, old -> {
            byte[] data = old.orElseThrow();
            assertEquals(length, data.length);
            return new byte[]{data[length - 1]};
        });
        assertArrayEquals(new byte[]{7}, ProfileFiles.readChats(root).orElseThrow());
    }

    @Test void failedEditAndSameSizeConcurrentChangeLeaveTheDiskCopyIntact() throws IOException {
        ProfileFiles.updateChats(root, old -> new byte[]{1});
        assertThrows(IOException.class, () -> ProfileFiles.updateChats(root, old -> {
            old.orElseThrow()[0] = 2;
            throw new IOException("invalid archive");
        }));
        assertArrayEquals(new byte[]{1}, ProfileFiles.readChats(root).orElseThrow());
        assertThrows(IOException.class, () -> ProfileFiles.updateChats(root, old -> {
            Files.write(root.resolve("chat-history/conversations.bin"), new byte[]{3});
            return new byte[]{4};
        }));
        assertArrayEquals(new byte[]{3}, ProfileFiles.readChats(root).orElseThrow());
        try (var entries = Files.list(root.resolve("chat-history"))) {
            assertTrue(entries.noneMatch(path -> path.toString().endsWith(".tmp")));
        }
    }

    @Test void heldLockAndLinksToArchiveOrLockRejectTheEditBeforeItRuns() throws IOException {
        ProfileFiles.updateChats(root, old -> new byte[]{5});
        Path archive = root.resolve("chat-history/conversations.bin");
        Path lock = archive.resolveSibling(".profile.lock");
        try (var channel = FileChannel.open(lock, WRITE); var held = channel.tryLock()) {
            assertNotNull(held);
            assertThrows(IOException.class, () -> ProfileFiles.updateChats(root, old -> fail()));
        }
        Path alias = Files.createLink(root.resolve("linked-archive"), archive);
        assertThrows(IOException.class, () -> ProfileFiles.readChats(root));
        assertThrows(IOException.class, () -> ProfileFiles.updateChats(root, old -> fail()));
        Files.delete(alias);
        Files.createLink(root.resolve("linked-lock"), lock);
        assertThrows(IOException.class, () -> ProfileFiles.updateChats(root, old -> fail()));
        assertArrayEquals(new byte[]{5}, Files.readAllBytes(archive));
    }
}
