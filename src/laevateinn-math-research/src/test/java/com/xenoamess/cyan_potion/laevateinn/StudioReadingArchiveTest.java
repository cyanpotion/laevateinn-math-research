package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioReadingArchive.Entry;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Base64;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioReadingArchive.open;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

class StudioReadingArchiveTest {
    private static final String PAPER = "Tree_Notes-1";
    private static final String HASH = "ab".repeat(32);
    private static final String SOURCE = "Two paths share a common edge.";
    private static final Entry FIRST = new Entry("两条路径\t有一条公共边。", "对比 common vertex\n∑ 𝔸", "边\r\n不是顶点。");
    private static final Entry SECOND = new Entry("第二段。", "另一处批注。", "");

    @TempDir Path home;
    private Path player;
    private Path shelf;

    @BeforeEach void setup() throws IOException {
        player = home.resolve("本机玩家");
        shelf = Files.createDirectory(home.resolve("论文 集合"));
    }

    private StudioReadingArchive read() throws IOException {
        return open(player, shelf, PAPER, 1, HASH);
    }

    private Path record(boolean position) throws IOException {
        try (var files = Files.list(player.resolve("reading-archive"))) {
            var records = files.filter(file -> file.getFileName().toString()
                    .matches("[a-f0-9]{64}" + (position ? "\\.position" : "") + "\\.tsv")).toList();
            assertEquals(1, records.size());
            return records.getFirst();
        }
    }

    private static void assertEmpty(StudioReadingArchive archive) {
        assertEquals("source", archive.mode());
        assertEquals(0, archive.index());
        assertNull(archive.get(1, 1, SOURCE));
    }

    @Test void passiveOpenAndOfflineReadingDoNotChangeBookmarksTheLastPageOrThePdf() throws IOException {
        var archive = read();
        assertEmpty(archive);
        assertFalse(Files.exists(player));
        StudioLibraryMark.save(player, shelf, PAPER, 1, 5);
        StudioPageMarks.toggle(player, shelf, PAPER, 1, HASH, 9);
        archive.save(1, 1, SOURCE, FIRST);
        Path entries = record(false);
        byte[] before = Files.readAllBytes(entries);
        Object identity = Files.readAttributes(entries, BasicFileAttributes.class).fileKey();
        for (String mode : List.of("chinese", "parallel", "notes", "source")) {
            archive.position(mode, 8);
            var restored = read();
            assertEquals(mode, restored.mode());
            assertEquals(8, restored.index());
            assertEquals(FIRST, restored.get(1, 1, SOURCE));
        }
        assertArrayEquals(before, Files.readAllBytes(entries));
        assertEquals(identity, Files.readAttributes(entries, BasicFileAttributes.class).fileKey());
        for (String secret : List.of(FIRST.translation(), FIRST.note(), FIRST.revision())) {
            assertFalse(FIRST.toString().contains(secret));
        }
        for (Path file : List.of(entries, record(true))) {
            String content = Files.readString(file);
            assertTrue(content.matches("(?s)v1\t[a-f0-9]{64}\t[0-9]+[\t\n].*"));
            for (String secret : List.of(PAPER, HASH, SOURCE, shelf.toString(), player.toString())) {
                assertFalse(content.contains(secret));
            }
        }
        assertEquals(new StudioLibraryMark.Mark(PAPER, 1, 5), StudioLibraryMark.load(player, shelf).orElseThrow());
        assertEquals(List.of(9), StudioPageMarks.load(player, shelf, PAPER, 1, HASH));
        try (var list = Files.list(shelf)) {
            assertTrue(list.findAny().isEmpty());
        }
    }

    @Test void onlyTheExactLocalEditionPagePartAndOriginalCanReuseAnEntry() throws IOException {
        var archive = read();
        archive.position("parallel", 17);
        archive.save(1, 1, SOURCE, FIRST);
        assertEmpty(open(home.resolve("other"), shelf, PAPER, 1, HASH));
        assertEmpty(open(player, Files.createDirectory(home.resolve("other")), PAPER, 1, HASH));
        assertEmpty(open(player, shelf, "tree_notes-1", 1, HASH));
        assertEmpty(open(player, shelf, PAPER, 2, HASH));
        assertEmpty(open(player, shelf, PAPER, 1, "cd".repeat(32)));
        var current = open(player, shelf.resolve("."), PAPER, 1, HASH);
        assertNull(current.get(1, 2, SOURCE));
        assertNull(current.get(2, 1, SOURCE));
        assertNull(current.get(1, 1, SOURCE + " "));
        current.save(1, 2, SOURCE, SECOND);
        current.save(2, 1, SOURCE, SECOND);
        current.save(1, 1, SOURCE + " ", SECOND);
        var restored = read();
        assertEquals(FIRST, restored.get(1, 1, SOURCE));
        assertEquals(SECOND, restored.get(1, 2, SOURCE));
        assertEquals(SECOND, restored.get(2, 1, SOURCE));
        assertEquals(SECOND, restored.get(1, 1, SOURCE + " "));
        assertEquals(17, restored.index());
    }

    @Test void retranslationKeepsTheManualCorrectionSeparateUntilExplicitlyCleared() throws IOException {
        var archive = read();
        archive.save(1, 1, SOURCE, FIRST);
        archive.save(1, 1, SOURCE, SECOND);
        var combined = new Entry(SECOND.translation(), SECOND.note(), FIRST.revision());
        assertEquals(combined, archive.get(1, 1, SOURCE));
        assertEquals(combined, read().get(1, 1, SOURCE));
        archive.save(1, 1, SOURCE, SECOND);
        assertEquals(SECOND, read().get(1, 1, SOURCE));
    }

    @Test void oldV1PayloadAndChecksumAreUnchanged() throws IOException {
        read().save(1, 1, SOURCE, FIRST);
        Path file = record(false);
        String body = "1\n1\t1\t" + StudioReadTools.hash(SOURCE.getBytes(UTF_8));
        for (String field : List.of(FIRST.translation(), FIRST.note(), FIRST.revision())) {
            body += "\t" + Base64.getEncoder().encodeToString(field.getBytes(UTF_8));
        }
        body += "\n";
        String hash = StudioReadTools.hash((file.getFileName() + "\t" + body).getBytes(UTF_8));
        assertEquals("v1\t" + hash + "\t" + body, Files.readString(file));
    }

    @Test void invalidScopeOrTextRejectsBeforeAnyWriteAndTheOriginalSelectionLimitStillApplies() throws IOException {
        assertThrows(IOException.class, () -> open(player, shelf, "../bad", 1, HASH));
        assertThrows(IOException.class, () -> open(player, shelf, PAPER, 0, HASH));
        assertThrows(IOException.class, () -> open(player, shelf, PAPER, 1, HASH.toUpperCase()));
        assertThrows(IOException.class, () -> open(player, shelf.resolve("missing"), PAPER, 1, HASH));
        assertThrows(IOException.class, () -> open(player.resolve("../other"), shelf, PAPER, 1, HASH));
        assertThrows(IOException.class, () -> open(shelf.resolve("private"), shelf, PAPER, 1, HASH));
        var archive = read();
        assertThrows(IOException.class, () -> archive.position("English", 0));
        assertThrows(IOException.class, () -> archive.position("source", -1));
        assertThrows(IOException.class, () -> archive.save(0, 1, SOURCE, FIRST));
        assertThrows(IOException.class, () -> archive.save(-1, 1, SOURCE, FIRST));
        assertThrows(IOException.class, () -> archive.save(1, 0, SOURCE, FIRST));
        assertThrows(IOException.class, () -> archive.save(1, -1, SOURCE, FIRST));
        String original = "𝔸".repeat(800);
        var longEntry = new Entry("译".repeat(8191) + "𝔸", "注".repeat(20_000), "改".repeat(40_000));
        for (String bad : List.of(" ", "\ud800", original + "x")) {
            assertNull(archive.get(1, 1, bad));
            assertThrows(IOException.class, () -> archive.save(1, 1, bad, FIRST));
        }
        for (Entry bad : List.of(new Entry("", " ", ""), new Entry("x", "\udc00", ""),
                new Entry(longEntry.translation() + "\ud800", "", ""), new Entry("x", null, ""),
                new Entry("x", "", longEntry.revision() + "\udc00"))) {
            assertThrows(IOException.class, () -> archive.save(1, 1, SOURCE, bad));
        }
        assertFalse(Files.exists(player));
        archive.position("notes", 12000);
        archive.save(301, 12001, original, longEntry);
        var restored = read();
        assertEquals(12000, restored.index());
        assertEquals("notes", restored.mode());
        assertEquals(longEntry, restored.get(301, 12001, original));
        assertNull(restored.get(301, 12001, original.substring(2)));
        assertNull(restored.get(300, 12001, original));
    }

    @Test void fullArchiveKeepsLongCorrectionsAcrossRetranslationAndOtherProfileLimitsStayInPlace() throws IOException {
        var archive = read();
        var entry = new Entry("译".repeat(1_500_000), "注".repeat(1_500_000), "改".repeat(1_500_000));
        archive.save(1, 1, SOURCE, entry);
        Path file = record(false);
        assertTrue(Files.size(file) > (16L << 20));
        assertEquals(entry, read().get(1, 1, SOURCE));
        assertThrows(IOException.class, () -> ProfileFiles.read(player, "reading-archive",
                file.getFileName().toString(), 16 << 20));
        for (String invalid : List.of("../" + HASH, HASH + ".position", HASH + ".tsv", HASH.toUpperCase())) {
            assertThrows(IOException.class, () -> ProfileFiles.readReadingArchive(player, invalid));
            assertThrows(IOException.class, () -> ProfileFiles.updateReadingArchive(player, invalid, old -> fail()));
        }
        var next = new Entry("新".repeat(12_000), "讲解".repeat(4_000), "");
        archive.save(1, 1, SOURCE, next);
        assertEquals(new Entry(next.translation(), next.note(), entry.revision()), read().get(1, 1, SOURCE));
    }

    @Test void independentEditsMergeAndStaleWindowsCannotOverwriteAnUpdatedParagraph() throws IOException {
        var left = read();
        var right = read();
        left.save(1, 1, SOURCE, FIRST);
        right.save(1, 2, SOURCE, SECOND);
        right.position("notes", 1);
        assertThrows(IOException.class, () -> right.save(1, 1, SOURCE, SECOND));
        var current = read();
        assertEquals(FIRST, current.get(1, 1, SOURCE));
        assertEquals(SECOND, current.get(1, 2, SOURCE));
        assertEquals("notes", current.mode());
        try (var channel = FileChannel.open(record(false).resolveSibling(".profile.lock"), WRITE);
             var lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertThrows(IOException.class, () -> current.save(1, 1, SOURCE, SECOND));
            assertThrows(IOException.class, () -> current.position("source", 0));
        }
        assertEquals(FIRST, current.get(1, 1, SOURCE));
        assertEquals(1, current.index());
        assertEquals("notes", read().mode());
    }

    @Test void bothFilesAreBoundToTheEditionAndCannotBeSwappedOrSilentlyRepaired() throws IOException {
        var archive = read();
        archive.save(1, 1, SOURCE, FIRST);
        archive.position("chinese", 1);
        for (boolean cursor : List.of(false, true)) {
            Path file = record(cursor);
            String valid = Files.readString(file);
            for (String damaged : List.of("", valid.stripTrailing(), valid.repeat(2), valid.replace("v1\t", "v2\t"),
                    valid.replaceFirst("\t1", "\t2"), Files.readString(record(!cursor)))) {
                Files.writeString(file, damaged);
                assertThrows(IOException.class, this::read);
                if (cursor) assertThrows(IOException.class, () -> archive.position("notes", 0));
                else assertThrows(IOException.class, () -> archive.save(1, 1, SOURCE, SECOND));
                assertEquals(damaged, Files.readString(file));
            }
            Files.writeString(file, valid);
        }
        Path file = record(false);
        String original = Files.readString(file);
        open(player, shelf, PAPER, 2, HASH).save(1, 1, SOURCE, FIRST);
        try (var files = Files.list(file.getParent())) {
            Path another = files.filter(path -> path.getFileName().toString().matches("[a-f0-9]{64}\\.tsv")
                    && !path.equals(file)).findFirst().orElseThrow();
            Files.writeString(file, Files.readString(another));
        }
        assertThrows(IOException.class, this::read);
        Files.writeString(file, original);
        assertEquals(FIRST, read().get(1, 1, SOURCE));
    }

    @Test void correctlyChecksummedDuplicateRowsInvalidAnchorsAndMalformedTextAreRejected() throws IOException {
        var archive = read();
        archive.save(1, 1, SOURCE, FIRST);
        Path file = record(false);
        String row = Files.readAllLines(file).getLast() + "\n";
        for (String body : List.of("2\n" + row + row, "1\n0" + row, "1\n" + row.replaceFirst("1", "0"),
                "1\n" + row.replaceFirst("1", "2147483648"), "1\n" + row.replaceFirst("1", "x"),
                "1\n1\t1\t" + HASH + "\t/w==\t\t\n", "1\n1\t1\t" + HASH + "\t***\t\t\n")) {
            String check = StudioReadTools.hash((file.getFileName() + "\t" + body).getBytes(UTF_8));
            Files.writeString(file, "v1\t" + check + "\t" + body);
            assertThrows(IOException.class, this::read);
        }
    }

    @Test void anInvalidCursorCannotReplaceAnExistingPositionOrAffectTheTranslations() throws IOException {
        var archive = read();
        archive.save(1, 1, SOURCE, FIRST);
        archive.position("parallel", 4);
        Path file = record(true);
        String valid = Files.readString(file);
        for (String body : List.of("-1\tsource\n", "00\tchinese\n", "2147483648\tnotes\n", "0\tother\n")) {
            String check = StudioReadTools.hash((file.getFileName() + "\t" + body).getBytes(UTF_8));
            Files.writeString(file, "v1\t" + check + "\t" + body);
            assertThrows(IOException.class, this::read);
            assertThrows(IOException.class, () -> archive.position("source", 0));
            assertEquals(4, archive.index());
        }
        Files.writeString(file, valid);
        assertEquals(FIRST, read().get(1, 1, SOURCE));
    }

    @Test void aliasesCannotReadOrReplacePrivateEntries() throws IOException {
        var archive = read();
        archive.save(1, 1, SOURCE, FIRST);
        Path file = record(false);
        byte[] before = Files.readAllBytes(file);
        Path alias = Files.createLink(home.resolve("shared"), file);
        assertThrows(IOException.class, this::read);
        assertThrows(IOException.class, () -> archive.save(1, 1, SOURCE, SECOND));
        assertArrayEquals(before, Files.readAllBytes(alias));
    }
}
