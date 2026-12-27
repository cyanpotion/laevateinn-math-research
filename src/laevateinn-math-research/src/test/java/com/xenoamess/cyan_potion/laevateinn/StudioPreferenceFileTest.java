package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class StudioPreferenceFileTest {
    @TempDir Path root;

    @Test void keepTheOriginalPreferenceFilesAndDoNotReadOrOverwriteAnotherFileThroughALink() throws IOException {
        Path profile = Files.createDirectory(root.resolve("玩家 Æ"));
        Path folder = Files.createDirectory(root.resolve("论文集合"));
        Path setting = profile.resolve("collection.txt");
        var external = Files.writeString(root.resolve("original.txt"), folder.toString());
        Files.createLink(setting, external);
        assertThrows(IOException.class, () -> new ResearchSession(root.resolve("game"), profile, false));
        assertThrows(IOException.class, () -> Preference.COLLECTION.save(profile, root.resolve("other").toString()));
        assertEquals(folder.toString(), Files.readString(external));
        assertTrue(Files.isSameFile(external, setting));

        Files.delete(setting);
        Files.writeString(setting, folder + "\r\n");
        assertEquals(folder.toString(), Preference.COLLECTION.read(profile).orElseThrow());
        assertTrue(Preference.LEAN.read(profile).isEmpty());
        Files.createLink(profile.resolve("lean.txt"), external);
        assertThrows(IOException.class, () -> Preference.LEAN.save(profile, "stable"));
        assertThrows(IOException.class, () -> new ResearchSession(root.resolve("game"), profile, false));
        assertEquals(folder.toString(), Files.readString(external));
    }

    @Test void insertingALinkInAnOpenRoomDoesNotSwitchCollectionsOrTruncateTheSource() throws IOException {
        Path home = root.resolve("home");
        Path profile = root.resolve("profile");
        Path replacement = Files.createDirectories(root.resolve("new shelf"));
        Path saved = profile.resolve("collection.txt");
        Preference.LEAN.save(profile, "stable");
        try (var room = new ResearchSession(home, profile, false)) {
            room.screen = ResearchSession.Screen.SETTINGS;
            Path first = room.collection;
            Files.writeString(saved, first.toString());
            Path other = Files.createLink(root.resolve("separate.txt"), saved);
            assertThrows(IOException.class, () -> room.switchCollection(replacement, false));
            assertEquals(first, room.collection);
            assertEquals(first.toString(), Files.readString(other));
            Files.delete(saved);
            room.switchCollection(replacement, false);
            assertEquals(replacement.toString(), Files.readString(saved));
            assertEquals(first.toString(), Files.readString(other));
        }
        try (var room = new ResearchSession(home, profile, false)) {
            assertEquals(replacement, room.collection);
            assertEquals("stable", Files.readString(profile.resolve("lean.txt")));
        }
    }
}
