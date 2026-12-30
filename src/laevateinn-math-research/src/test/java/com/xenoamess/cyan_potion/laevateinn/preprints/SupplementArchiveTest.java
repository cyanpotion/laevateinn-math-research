package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.zip.ZipEntry.DEFLATED;
import static java.util.zip.ZipEntry.STORED;
import static org.junit.jupiter.api.Assertions.*;

final class SupplementArchiveTest {
    @TempDir Path home;

    private Notebook book() throws IOException {
        var book = new Notebook(home, home.resolve("profile"));
        book.store().create("test", "Counts");
        book.store().saveDraft("test", "Source", null);
        return book;
    }

    private static void put(ZipOutputStream zip, int method, String name, byte[] data, String comment)
            throws IOException {
        var entry = new ZipEntry(name);
        entry.setTimeLocal(java.time.LocalDateTime.of(2000, 1, 1, 0, 0));
        entry.setComment(comment);
        entry.setMethod(method);
        if (method == STORED) {
            var crc = new CRC32();
            crc.update(data);
            entry.setSize(data.length);
            entry.setCrc(crc.getValue());
        }
        zip.putNextEntry(entry);
        zip.write(data);
        zip.closeEntry();
    }

    private static byte[] archive(int method, String name, byte[] data, String comment) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, UTF_8)) {
            put(zip, method, "manifest.json", "{\"schema\":2,\"edition\":3}".getBytes(UTF_8), null);
            put(zip, method, name, data, comment);
        }
        return bytes.toByteArray();
    }

    private void rejected(Notebook book, String name, byte[] data) throws IOException {
        var path = Files.write(home.resolve(name), data);
        var error = assertThrows(IOException.class, () ->
                ResearchSupplement.build(book, "test", 1, List.of(path)));
        assertFalse(error.getMessage().contains("private"));
        assertFalse(error.getMessage().contains(home.toString()));
        assertNull(error.getCause());
    }

    @Test void firstFieldOfStoredFileCannotMergeWithItsName() throws IOException {
        rejected(book(), "results.zip", archive(STORED, "items.csv", "token=private".getBytes(UTF_8), null));
    }

    @Test void compressedEntriesAreCheckedEvenAfterRenamingTheOuterFile() throws IOException {
        var book = book();
        for (var value : List.of("token=private", "assistant: private", "x,y\napi_key=private",
                "C:\\Users\\private", "姓名：private")) {
            rejected(book, "results.dat", archive(DEFLATED, "items.csv", value.getBytes(UTF_8), null));
        }
    }

    @Test void nestedArchivesAndTheirNamesAreCheckedWithoutExtraction() throws IOException {
        var book = book();
        var inner = archive(DEFLATED, "data.csv", "secret=private".getBytes(UTF_8), null);
        rejected(book, "results.zip", archive(DEFLATED, "nested.dat", inner, null));
        for (String name : List.of("../private.csv", "/private.csv", "rows/../private", "rows/token=private")) {
            rejected(book, "results.zip", archive(DEFLATED, name, new byte[0], null));
        }
        assertFalse(Files.exists(home.resolve("rows")));
    }

    @Test void commentsAndConflictingDirectoryNamesAreCheckedSeparately() throws IOException {
        var book = book();
        rejected(book, "results.ZIP", archive(DEFLATED, "data.csv", new byte[0], "token=private"));
        var bytes = archive(DEFLATED, "data.csv", new byte[0], null);
        int end = bytes.length - ZipEntry.ENDHDR;
        int central = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(end + ZipEntry.ENDOFF);
        bytes[central + ZipEntry.CENHDR] = 'x';
        rejected(book, "results.zip", bytes);
        rejected(book, "results.zip", emptyArchive("assistant: private"));
    }

    @Test void truncatedOrCorruptZipCannotFallBackToPlainText() throws IOException {
        var book = book();
        var bytes = archive(STORED, "data.csv", "1,2".getBytes(UTF_8), null);
        rejected(book, "results.zip", Arrays.copyOf(bytes, bytes.length - 1));
        bytes[ZipEntry.LOCCRC] ^= 1;
        rejected(book, "results.zip", bytes);
        rejected(book, "results.ZIP", new byte[0]);
    }

    private static byte[] emptyArchive(String comment) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(buffer, UTF_8)) {
            zip.setComment(comment);
        }
        return buffer.toByteArray();
    }

    @Test void ordinaryPublicArchivesAreAttachedByteForByte() throws IOException {
        var book = book();
        var buffer = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(buffer, UTF_8)) {
            zip.setComment("公开数据");
            put(zip, STORED, "表格/", new byte[0], null);
            put(zip, STORED, "表格/计数.csv", "x,y\n1,2\n".getBytes(UTF_8), "试算");
            put(zip, DEFLATED, "array.bin", new byte[]{0, 10, -1, 42}, null);
            put(zip, DEFLATED, "other.zip", archive(DEFLATED, "items.csv", new byte[0], null), null);
            put(zip, DEFLATED, "empty.zip", emptyArchive("empty"), null);
        }
        var selected = Files.write(home.resolve("data.zip"), buffer.toByteArray());
        var supplement = ResearchSupplement.build(book, "test", 1, List.of(selected));
        try (var zip = new ZipInputStream(new ByteArrayInputStream(supplement.zip()), UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.getName().equals("data/data.zip")) {
                    assertArrayEquals(buffer.toByteArray(), zip.readAllBytes());
                    assertFalse(Files.exists(home.resolve("表格")));
                    return;
                }
            }
        }
        fail("Selected archive missing");
    }
}
