package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

final class ProjectZipTest {
    private static final String EMPTY = digest(new byte[0]);
    private static final byte[] DATA = "稿件\n".getBytes(UTF_8);
    private static final String SHA = digest(DATA);

    @TempDir Path output;

    private static String digest(byte[] bytes) {
        return HexFormat.of().formatHex(SnapshotZip.sha256().digest(bytes));
    }

    private List<String> contents() throws IOException {
        try (var files = Files.list(output)) {
            return files.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test void orderedFilesAndExplicitEmptyDirectoriesSurviveReopening() throws IOException {
        var expected = new LinkedHashMap<String, String>();
        expected.put("论文/main.tex", SHA);
        expected.put(".git/refs/", EMPTY);
        expected.put("论文/", EMPTY);
        expected.put("论文/empty.txt", EMPTY);
        expected.put(".git/HEAD", SHA);
        var names = List.copyOf(expected.keySet());
        var calls = new ArrayList<String>();
        var streams = new ArrayList<OutputStream>();
        Path target = output.resolve("工程.zip");
        ProjectZip.write(target, expected, (name, out) -> {
            assertFalse(Files.exists(target));
            expected.clear(); // Changing the caller's map cannot alter the frozen selection.
            calls.add(name);
            if (!streams.isEmpty()) assertThrows(IOException.class, () -> streams.getLast().write(1));
            streams.add(out);
            if (!name.endsWith("empty.txt")) {
                out.write(DATA[0]);
                out.write(DATA, 1, DATA.length - 1);
            }
            out.close();
        });
        assertEquals(List.of("论文/main.tex", "论文/empty.txt", ".git/HEAD"), calls);
        assertEquals(List.of("工程.zip"), contents());
        assertTrue(RecoveryFiles.inspect(target).attributes().isRegularFile());
        try (var archive = new ZipFile(target.toFile(), UTF_8)) {
            assertEquals(names, archive.stream().map(ZipEntry::getName).toList());
            for (String name : names) {
                var entry = archive.getEntry(name);
                assertEquals(name.endsWith("/"), entry.isDirectory());
                assertEquals(LocalDateTime.of(2000, 1, 1, 0, 0), entry.getTimeLocal());
                try (var in = archive.getInputStream(entry)) {
                    assertArrayEquals(name.endsWith("/") || name.endsWith("empty.txt") ? new byte[0] : DATA,
                            in.readAllBytes());
                }
            }
        }
    }

    @Test void directoryOnlyAndChunkedBinaryExportsDoNotNeedASecondSourceRead() throws IOException {
        var directoryOnly = output.resolve("empty.zip");
        ProjectZip.write(directoryOnly, Map.of(".git/refs/", EMPTY), (name, out) -> fail());
        try (var zip = new ZipFile(directoryOnly.toFile())) {
            assertTrue(zip.getEntry(".git/refs/").isDirectory());
            assertEquals(0, zip.getEntry(".git/refs/").getSize());
        }
        var block = new byte[8193];
        for (int i = 0; i < block.length; i++) block[i] = (byte) i;
        var digest = SnapshotZip.sha256();
        for (int i = 0; i < 32; i++) digest.update(block);
        var expected = Map.of("binary.dat", HexFormat.of().formatHex(digest.digest()));
        var calls = new ArrayList<String>();
        var file = output.resolve("binary.zip");
        ProjectZip.write(file, expected, (name, out) -> {
            calls.add(name);
            for (int i = 0; i < 32; i++) out.write(block);
        });
        assertEquals(List.of("binary.dat"), calls);
        try (var zip = new ZipFile(file.toFile()); var in = zip.getInputStream(zip.getEntry("binary.dat"))) {
            for (int i = 0; i < 32; i++) assertArrayEquals(block, in.readNBytes(block.length));
            assertEquals(-1, in.read());
        }
    }

    private void rejectBeforeReading(Map<String, String> expected) {
        assertThrows(IOException.class, () -> ProjectZip.write(output.resolve("result.zip"), expected,
                (name, out) -> fail("Invalid manifest reached the file reader")));
    }

    @Test void checksEveryPathComponentAndDigestBeforeReadingAnySource() throws IOException {
        rejectBeforeReading(Map.of());
        rejectBeforeReading(Map.of("empty/", SHA));
        for (String hash : List.of("", "0".repeat(63), "0".repeat(65), "A".repeat(64), "g".repeat(64))) {
            rejectBeforeReading(Map.of("file", hash));
        }
        for (String bad : List.of("", "/", "../p", "./p", "p/..", "/root", "p//q", "dir//", "p/ /q", "p/./q",
                "a\\b", "\\\\host\\file", "C:/p", "p:stream", "p/\0", "a\nb", "p/aux.txt", "Con .log",
                "LPT¹/s", "clock$/", "conout$.txt", "PRN", "a?b", "e|f", "a*.txt", "f./q", "p/s ",
                "a\u202etxt", "\ud800", "文".repeat(86))) {
            var manifest = new LinkedHashMap<String, String>();
            manifest.put("first", SHA);
            manifest.put(bad, EMPTY);
            rejectBeforeReading(manifest);
        }
        assertEquals(List.of(), contents());
    }

    @Test void refusesCaseAliasesAndFileDirectoryConflictsInEitherOrder() throws IOException {
        for (var pair : List.of(List.of("p", "P"), List.of("a", "a/"), List.of("a", "a/b"),
                List.of("A/b", "a/c"), List.of("f/", "F/x"), List.of("p/Café/x", "p/Cafe\u0301/y"))) {
            for (var order : List.of(pair, pair.reversed())) {
                var entries = new LinkedHashMap<String, String>();
                order.forEach(name -> entries.put(name, EMPTY));
                rejectBeforeReading(entries);
            }
        }
        assertEquals(List.of(), contents());
    }

    @Test void validatesDestinationBeforeReadingAndRefusesAnOccupiedNameAtPublication() throws IOException {
        var existing = Files.writeString(output.resolve("Existing.zip"), "mine");
        var entries = Map.of("main.tex", SHA);
        for (Path target : List.of(existing, output.resolve("existing.zip"), output.resolve("NUL.zip"),
                output.resolve("wrong.ext"), output.resolve("missing/result.zip"), existing.resolve("invalid.zip"),
                output.resolve("gone/../result.zip"))) {
            assertThrows(IOException.class, () -> ProjectZip.write(target, entries, (name, out) -> fail()));
        }
        assertEquals("mine", Files.readString(existing));
        var target = output.resolve("late.zip");
        assertThrows(IOException.class, () -> ProjectZip.write(target, entries, (name, out) -> {
            out.write(DATA);
            Files.writeString(target, "another export");
        }));
        assertEquals("another export", Files.readString(target));
        assertEquals(List.of("Existing.zip", "late.zip"), contents());
    }

    @Test void mismatchesWriterFailuresAndCancellationLeaveNoPartialArchive() throws IOException {
        var target = output.resolve("retry.zip");
        var entries = Map.of("main.tex", SHA);
        var multiple = new LinkedHashMap<>(entries);
        multiple.put("later.tex", SHA);
        assertThrows(IOException.class, () -> ProjectZip.write(target, multiple, (name, out) -> {
            assertEquals("main.tex", name);
            out.write(new byte[DATA.length]);
        }));
        assertThrows(IOException.class, () -> ProjectZip.write(target, entries, (name, out) -> {
            out.write(1);
            throw new IOException("read failed");
        }));
        try {
            assertThrows(InterruptedIOException.class, () -> ProjectZip.write(target, entries, (name, out) -> {
                out.write(DATA);
                Thread.currentThread().interrupt();
            }));
        } finally {
            assertTrue(Thread.interrupted());
        }
        assertEquals(List.of(), contents());
        ProjectZip.write(target, entries, (name, out) -> out.write(DATA));
        assertEquals(List.of("retry.zip"), contents());
    }

    @Test void readbackDetectsEvenAnEditOutsideThePayload() throws IOException {
        var target = output.resolve("changed.zip");
        assertThrows(IOException.class, () -> ProjectZip.write(target, Map.of("main.tex", SHA), (name, out) -> {
            out.write(DATA);
            out.flush();
            var files = contents();
            assertEquals(1, files.size());
            // Change only the local header time. The uncompressed file and its CRC still match.
            try (var channel = FileChannel.open(output.resolve(files.getFirst()), WRITE)) {
                assertTrue(channel.size() > 30);
                assertEquals(1, channel.write(ByteBuffer.wrap(new byte[]{1}), 10));
            }
        }));
        assertEquals(List.of(), contents());
    }
}
