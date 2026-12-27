package com.xenoamess.cyan_potion.laevateinn.migration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.*;
import static org.junit.jupiter.api.Assertions.*;

class ProfileRecordScanTest {
    private static final String ID = "197de441-c987-4484-842e-2d8a73816f59";
    private static final String ACCOUNT = "{\"topics\":\"" + ID + "\"}";
    @TempDir Path workspace;

    @Test
    void anAuthorWarningCannotHidePrivateRecordsInThePrefixOrALaterChunk() throws IOException {
        Path paper = Files.createDirectories(workspace.resolve("papers/demo"));
        Files.writeString(paper.resolve("main.tex"), "Trees");
        String author = "\\author{Example}";
        String prefix = "x".repeat(8192);
        Files.writeString(paper.resolve("header.txt"), ACCOUNT + prefix + author);
        Files.writeString(paper.resolve("later.txt"), prefix + author + "x".repeat(32768) + ACCOUNT);
        Files.writeString(paper.resolve("notes.txt"), prefix + author);

        var preview = LegacyPreview.scan(workspace).papers().getFirst();
        assertTrue(preview.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertTrue(preview.issues().contains(LegacyPreview.Issue.POSSIBLE_IDENTITY));
        assertEquals(List.of("main.tex", "notes.txt"), preview.items().stream()
                .map(LegacyPreview.Item::path).sorted().toList());
        assertFalse(preview.toString().contains(ID));
    }

    @Test
    void oldWindowsExportsKeepTheirByteOrderWhenAnAccountMapStraddlesARead() throws IOException {
        Path paper = Files.createDirectories(workspace.resolve("papers/demo"));
        Files.writeString(paper.resolve("main.tex"), "Trees");
        String split = "\uFEFF" + "旧".repeat(4090) + ACCOUNT;
        Files.writeString(paper.resolve("little.txt"), split, UTF_16LE);
        Files.writeString(paper.resolve("big.txt"), split, UTF_16BE);
        Files.writeString(paper.resolve("table.tsv"), "v1\tclass\t1\t2\n", UTF_16);

        var preview = LegacyPreview.scan(workspace).papers().getFirst();
        assertTrue(preview.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex", "table.tsv"), preview.items().stream()
                .map(LegacyPreview.Item::path).sorted().toList());
        Path little = paper.resolve("little.txt");
        assertEquals(split, Files.readString(little, UTF_16LE));
        var error = assertThrows(IOException.class, () -> PreviewFiles.snapshot(little, PreviewFiles.inspect(little), 8191));
        assertEquals(LegacyPreview.Issue.PRIVATE_OMITTED, PreviewFiles.reason(error));
    }

    @Test
    void recognizesOlderReadingPositionsAndFormattedAccountMapsWithoutFlaggingMetadata() {
        for (String record : List.of("v1\t" + ID + "\t2\t0\n", "{\r\n  \"paper:topics\" : \"" + ID + "\"\n}")) {
            byte[] bytes = record.getBytes(UTF_8);
            var error = assertThrows(IOException.class,
                    () -> new CollectionHistory.CredentialCheck().accept(bytes, bytes.length));
            assertEquals(CollectionMigration.PRIVATE, error.getMessage());
        }
        assertFalse(ProfileRecords.contains("{\"paper_id\":\"" + ID + "\",\"title\":\"Trees\"}"));
        assertFalse(ProfileRecords.contains("v1\tclass\t1\t2\n"));
    }
}
