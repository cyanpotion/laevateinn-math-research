package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StudioGoalTest {
    @TempDir Path profile;
    private final String paper = UUID.randomUUID().toString();

    @Test void readDefaultDoesNotCreateAProfileAndExplicitEndpointsSurviveReload() throws IOException {
        var first = profile.resolve("玩家 Lævateinn");
        assertEquals(70, StudioGoal.target(first, paper));
        assertFalse(Files.exists(first));
        assertEquals(75, StudioGoal.save(first, paper, "75"));
        assertEquals(75, StudioGoal.target(first, paper));
        assertEquals(76, StudioGoal.save(first, paper, "  76% \n"));
        assertEquals(76, StudioGoal.target(first, paper));
        assertEquals(0, StudioGoal.save(first, paper, "０ ％"));
        assertEquals(0, StudioGoal.target(first, paper));
        assertEquals(100, StudioGoal.save(first, paper, "100%"));
        assertEquals(100, StudioGoal.target(first, paper));
        assertEquals(70, StudioGoal.target(profile, paper));
    }

    @Test void pastedChinesePercentagesKeepEndpointValuesAndRejectAmbiguousFields() throws IOException {
        assertEquals(0, StudioGoal.save(profile, paper, "\u00a0　０\u202f％\u00a0\r\n"));
        assertEquals(0, StudioGoal.target(profile, paper));
        assertEquals(100, StudioGoal.save(profile, paper, "\t\u2007１0０　％\u202f", 0));
        var file = profile.resolve("goals").resolve(HexFormat.of()
                .formatHex(paper.getBytes(StandardCharsets.US_ASCII)) + ".txt");
        assertEquals(paper + "\t100%\n", Files.readString(file));
        for (String bad : List.of("　\u00a0", "％", "１０１％", "１００％％", "１　００", "１\n００",
                "１００\r\n％", "\u200b７５％", "－１％", "７０．５％")) {
            assertThrows(IOException.class, () -> StudioGoal.save(profile, paper, bad));
        }
        assertEquals(100, StudioGoal.target(profile, paper));
        assertEquals(paper + "\t100%\n", Files.readString(file));
    }

    @Test void twoEditorsOfOnePaperCannotReplaceAChangedGoal() throws IOException {
        int first = StudioGoal.target(profile, paper);
        int second = StudioGoal.target(profile, paper);
        assertEquals(0, StudioGoal.save(profile, paper, "０％", first));
        assertThrows(IOException.class, () -> StudioGoal.save(profile, paper, "１００％", second));
        assertEquals(0, StudioGoal.target(profile, paper));
        assertEquals(70, StudioGoal.target(profile, "unrelated"));
        assertEquals(100, StudioGoal.save(profile, paper, "１００％", 0));
        assertThrows(IOException.class, () -> StudioGoal.save(profile, paper, "0", 0));
        assertEquals(100, StudioGoal.target(profile, paper));
    }

    @Test void localIdsAndCaseRemainDistinctAcrossOperatingSystems() throws IOException {
        for (String id : List.of("Draft_1", "draft_1", "CON", "a".repeat(96))) {
            assertEquals(70, StudioGoal.target(profile, id));
            assertEquals(89, StudioGoal.save(profile, id, "89%"));
        }
        StudioGoal.save(profile, "Draft_1", "50%");
        assertEquals(89, StudioGoal.target(profile, "draft_1"));
        try (var entries = Files.list(profile.resolve("goals"))) {
            assertEquals(4, entries.filter(p -> p.toString().endsWith(".txt")).count());
        }
    }

    @Test void invalidFieldsCannotReplaceTheOriginalValueOrSelectAnotherPath() throws IOException {
        StudioGoal.save(profile, paper, "65%");
        for (String bad : List.of("", " ", "-1", "+1", "101", "9999", "10.5", "10%%", "30\n70", "NaN", "75％x")) {
            assertThrows(IOException.class, () -> StudioGoal.save(profile, paper, bad));
        }
        assertThrows(IOException.class, () -> StudioGoal.save(profile, paper, null));
        for (String bad : List.of("", "..", "../other", "a\\b", "a:target", "a".repeat(97))) {
            assertThrows(IOException.class, () -> StudioGoal.save(profile, bad, "80"));
            assertThrows(IOException.class, () -> StudioGoal.target(profile, bad));
        }
        assertThrows(IOException.class, () -> StudioGoal.target(profile, null));
        assertEquals(65, StudioGoal.target(profile, paper));
    }

    @Test void corruptionAndWrongPaperAreNotTreatedAsMissingOrSilentlyOverwritten() throws IOException {
        StudioGoal.save(profile, paper, "82%");
        Path file;
        try (var entries = Files.list(profile.resolve("goals"))) {
            file = entries.filter(p -> p.toString().endsWith(".txt")).findFirst().orElseThrow();
        }
        for (String invalid : List.of("", "70", paper + "\t82", paper + "\t101%\n", "other\t82%\n", "x".repeat(500))) {
            Files.writeString(file, invalid);
            assertThrows(IOException.class, () -> StudioGoal.target(profile, paper));
            assertThrows(IOException.class, () -> StudioGoal.save(profile, paper, "75"));
            assertEquals(invalid, Files.readString(file));
        }
    }

    @Test void malformedFolderDoesNotGetReplaced() throws IOException {
        Files.writeString(profile.resolve("goals"), "unrelated");
        assertThrows(IOException.class, () -> StudioGoal.target(profile, paper));
        assertThrows(IOException.class, () -> StudioGoal.save(profile, paper, "32"));
        assertEquals("unrelated", Files.readString(profile.resolve("goals")));
    }

    @Test void legacyNamesWorkAcrossTheProfileFilenameLimit() throws IOException {
        var folder = Files.createDirectory(profile.resolve("goals"));
        for (int length : List.of(62, 63, 96)) {
            String id = "a".repeat(length);
            Path legacy = folder.resolve(HexFormat.of().formatHex(id.getBytes(StandardCharsets.US_ASCII)) + ".txt");
            Files.writeString(legacy, "damaged");
            assertThrows(IOException.class, () -> StudioGoal.save(profile, id, "30"));
            assertEquals("damaged", Files.readString(legacy));
            Files.writeString(legacy, id + "\t40%\n");
            assertEquals(40, StudioGoal.target(profile, id));
            StudioGoal.save(profile, id, "65");
            assertEquals(65, StudioGoal.target(profile, id));
            assertEquals(id + (length > 62 ? "\t40%\n" : "\t65%\n"), Files.readString(legacy));
        }
    }

    @Test void lockedCategoryAndAliasedDataCannotBeOverwritten() throws IOException {
        StudioGoal.save(profile, paper, "83");
        Path folder = profile.resolve("goals");
        try (var writer = FileChannel.open(folder.resolve(".profile.lock"), StandardOpenOption.WRITE);
             var lock = writer.lock()) {
            assertTrue(lock.isValid());
            assertThrows(IOException.class, () -> StudioGoal.save(profile, paper, "31"));
        }
        assertEquals(83, StudioGoal.target(profile, paper));
        Path goal = folder.resolve(HexFormat.of().formatHex(paper.getBytes(StandardCharsets.US_ASCII)) + ".txt");
        Path alias = Files.createLink(profile.resolve("alias"), goal);
        assertThrows(IOException.class, () -> StudioGoal.target(profile, paper));
        assertThrows(IOException.class, () -> StudioGoal.save(profile, paper, "76"));
        assertEquals(paper + "\t83%\n", Files.readString(alias));
    }
}
