package com.xenoamess.cyan_potion.laevateinn.recovery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ProfileFilesCaseTest {
    @TempDir Path temp;

    private Path profile() { return temp.resolve("个人档案 One"); }

    @Test void differentlyCasedRecordCannotReadOrOverwriteAnExistingRecord() throws IOException {
        Path directory = Files.createDirectories(profile().resolve("Goals"));
        Path original = Files.writeString(directory.resolve("Paper-A.txt"), "old");
        Path variant = directory.resolve("paper-a.txt");
        if (Files.exists(variant)) {
            assertAll(
                    () -> assertThrows(IOException.class,
                            () -> ProfileFiles.read(profile(), "Goals", "paper-a.txt", 16)),
                    () -> assertThrows(IOException.class,
                            () -> ProfileFiles.write(profile(), "Goals", "paper-a.txt", "new".getBytes(UTF_8))),
                    () -> assertEquals("old", Files.readString(original)));
        } else {
            assertTrue(ProfileFiles.read(profile(), "Goals", "paper-a.txt", 16).isEmpty());
            ProfileFiles.write(profile(), "Goals", "paper-a.txt", "new".getBytes(UTF_8));
            assertEquals("new", Files.readString(variant));
        }
        assertEquals("old", Files.readString(original));
    }

    @Test void categoryAliasCannotAccessAnExistingRecordOrCreateALockOrAnUnrelatedRecord() throws IOException {
        Path directory = Files.createDirectories(profile().resolve("Goals"));
        Files.writeString(directory.resolve("paper.txt"), "old");
        if (Files.exists(profile().resolve("goals"))) {
            assertAll(
                    () -> assertThrows(IOException.class,
                            () -> ProfileFiles.read(profile(), "goals", "paper.txt", 16)),
                    () -> assertThrows(IOException.class,
                            () -> ProfileFiles.read(profile(), "goals", "other.txt", 16)),
                    () -> assertThrows(IOException.class,
                            () -> ProfileFiles.write(profile(), "goals", "other.txt", new byte[1])),
                    () -> assertTrue(Files.notExists(directory.resolve(".profile.lock"))));
        } else {
            assertTrue(ProfileFiles.read(profile(), "goals", "paper.txt", 16).isEmpty());
            ProfileFiles.write(profile(), "goals", "other.txt", new byte[1]);
        }
        assertTrue(Files.notExists(directory.resolve("other.txt")));
    }

    @Test void externalCaseOnlyRenameDuringEditKeepsTheRenamedRecord() throws IOException {
        Path directory = Files.createDirectories(profile().resolve("Goals"));
        Path original = Files.writeString(directory.resolve("Paper.txt"), "old");
        Path renamed = directory.resolve("PAPER.txt");
        assertThrows(IOException.class, () -> ProfileFiles.update(profile(), "Goals", "Paper.txt", current -> {
            Files.move(Files.move(original, directory.resolve("renaming")), renamed);
            return "new".getBytes(UTF_8);
        }));
        assertEquals("old", Files.readString(renamed));
        try (var entries = Files.list(directory)) {
            assertFalse(entries.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test void exactLegacyNamesStillWorkWhenTheTrustedProfileRootHasDifferentCasing() throws IOException {
        Path directory = Files.createDirectories(profile().resolve("Goals"));
        Path file = Files.writeString(directory.resolve("Paper-A.TXT"), "old");
        Path alternate = temp.resolve("个人档案 one");
        Path root = Files.exists(alternate) ? alternate : profile();
        assertArrayEquals("old".getBytes(UTF_8), ProfileFiles.read(root, "Goals", "Paper-A.TXT", 16).orElseThrow());
        ProfileFiles.write(root, "Goals", "Paper-A.TXT", "new".getBytes(UTF_8));
        assertEquals("new", Files.readString(file));
    }
}
