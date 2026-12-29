package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Approval;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ReproductionBundleTest {
    private static final String LATEX = "\\author{Example Author}\r\n\\section{四叶树}\r\nold input";
    private static final byte[] PDF = "%PDF-1.7\n/Author (Example Author)\n%%EOF".getBytes(UTF_8);
    private static final Set<Material> BOTH = Set.of(Material.SOURCE, Material.PDF);
    private static PaperStore store;
    private static Path paper;
    private static ReproductionBundle preview;
    private static Path exported;

    @TempDir
    static Path temp;

    @BeforeAll
    static void initialize() throws IOException {
        store = new PaperStore(temp.resolve("原始 论文库"));
        paper = store.create("a", "private shelf title").directory();
        store.saveDraft("a", LATEX, PDF);
        store.saveDraft("a", "new draft", null);
        Files.writeString(Files.createDirectory(paper.resolve("private")).resolve("id.txt"), "private identity");
        Files.writeString(paper.resolve("manuscript/notes.tex"), "not selected");
        store.create("b", "other paper");
        store.saveDraft("b", LATEX, PDF);
        preview = ReproductionBundle.preview(store, "a", 1, BOTH);
        exported = temp.resolve("已确认 æ.zip");
        assertEquals(preview.receipt(), preview.export(exported, approve(preview)));
    }

    @Test
    void preservesOnlyRequestedEditionAndVerifiesOutsideTheLibrary(@TempDir Path elsewhere) throws Exception {
        assertTrue(ReproductionBundle.DISCLOSURE.contains("署名"));
        var manifest = preview.receipt().manifest();
        assertEquals("a", manifest.paperId());
        assertEquals(1, manifest.version());
        assertTrue(preview.readme().contains("archived edition 1"));
        assertEquals(preview.receipt(), ReproductionBundle.preview(store, "a", 1, BOTH).receipt());
        assertTrue(manifest.gaps().stream().anyMatch(s -> s.contains("independent reproduction")));
        assertEquals("application/pdf", manifest.files().getLast().mediaType());
        byte[] copy = preview.bytes(Material.PDF);
        copy[0] = 0;
        assertArrayEquals(PDF, preview.bytes(Material.PDF));

        Path moved = Files.copy(exported, elsewhere.resolve("迁移.zip"));
        var entries = readEntries(moved);
        assertEquals(Set.of("README.md", "manifest.json", "paper/main.tex", "paper/main.pdf"), entries.keySet());
        assertArrayEquals(LATEX.getBytes(UTF_8), entries.get("paper/main.tex"));
        assertArrayEquals(PDF, entries.get("paper/main.pdf"));
        assertEquals(preview.readme(), new String(entries.get("README.md"), UTF_8));
        for (var item : manifest.files()) {
            byte[] bytes = entries.get(item.path());
            assertEquals(bytes.length, item.bytes());
            assertEquals(sha256(bytes), item.sha256());
        }
        String raw = Files.readString(moved, ISO_8859_1);
        for (String secret : Set.of("private shelf title", "new draft", "private identity", "not selected",
                "other paper", ".git/", "Research Desk", "paper.json", "desk@example.invalid")) {
            assertFalse(raw.contains(secret));
        }
        assertEquals(sha256(Files.readAllBytes(moved)), preview.receipt().archiveSha256());
        assertEquals(preview.receipt(), ReproductionBundle.verify(moved, preview.receipt().archiveSha256()));
        assertThrows(IOException.class, () -> ReproductionBundle.verify(moved, "0".repeat(64)));
        assertEquals("new draft", store.readDraft("a"));
    }

    @Test
    void bindsConsentToIdentityVersionAndSelectionAndNeverOverwrites(@TempDir Path output) throws IOException {
        Path target = output.resolve("result.zip");
        var other = ReproductionBundle.preview(store, "b", 1, BOTH);
        var restricted = ReproductionBundle.preview(store, "a", 1, Set.of(Material.SOURCE));
        assertThrows(IOException.class, () -> preview.export(target, null));
        assertThrows(IOException.class, () -> preview.export(target, new Approval(preview.receipt().archiveSha256(), false)));
        assertThrows(IOException.class, () -> preview.export(target, approve(other)));
        assertThrows(IOException.class, () -> restricted.export(target, approve(preview)));
        assertFalse(Files.exists(target));
        assertThrows(IOException.class, () -> preview.export(paper.resolve("bad.zip"), approve(preview)));
        assertThrows(IOException.class, () -> preview.export(store.open("b").directory().resolve("other.zip"), approve(preview)));
        Files.writeString(target, "mine");
        assertThrows(IOException.class, () -> preview.export(target, approve(preview)));
        assertEquals("mine", Files.readString(target));
    }

    @Test
    void interruptedSourceOnlyExportLeavesNoArchiveAndCanRetryAtTheSamePath(@TempDir Path output) throws IOException {
        Path target = output.resolve("retry.zip");
        var source = ReproductionBundle.preview(store, "a", 2, Set.of(Material.SOURCE));
        var consent = approve(source);
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> source.export(target, consent));
        } finally {
            assertTrue(Thread.interrupted());
        }
        try (var files = Files.list(output)) {
            assertTrue(files.findAny().isEmpty());
        }
        var reopened = ReproductionBundle.preview(store, "a", 2, Set.of(Material.SOURCE));
        assertEquals(source.receipt(), reopened.export(target, approve(reopened)));
        assertEquals(source.receipt(), ReproductionBundle.verify(target, source.receipt().archiveSha256()));
    }

    @Test
    void allowsExplicitPartialExportsAndListsTheGaps(@TempDir Path output) throws IOException {
        assertThrows(IOException.class, () -> ReproductionBundle.preview(store, "a", 0, BOTH));
        assertThrows(IOException.class, () -> ReproductionBundle.preview(store, "a", 2, BOTH));
        assertThrows(IOException.class, () -> ReproductionBundle.preview(store, "a", 1, Set.of()));
        var source = ReproductionBundle.preview(store, "a", 2, Set.of(Material.SOURCE));
        assertTrue(source.readme().contains("PDF is missing"));
        assertThrows(IllegalArgumentException.class, () -> source.bytes(Material.PDF));
        var pdf = ReproductionBundle.preview(store, "a", 1, Set.of(Material.PDF));
        assertTrue(pdf.readme().contains("LaTeX source is missing"));
        Path first = output.resolve("source.zip");
        Path second = output.resolve("pdf.zip");
        source.export(first, approve(source));
        pdf.export(second, approve(pdf));
        assertFalse(readEntries(first).containsKey("paper/main.pdf"));
        assertFalse(readEntries(second).containsKey("paper/main.tex"));
    }

    @Test
    void rejectsExternalChangesAfterApproval(@TempDir Path output) throws IOException {
        var local = new PaperStore(output.resolve("library"));
        local.create("p", "Review");
        var edition = local.saveDraft("p", LATEX, PDF).versions().getFirst();
        var selected = ReproductionBundle.preview(local, "p", 1, BOTH);
        Path target = output.resolve("result.zip");
        Files.writeString(edition.source(), "pending edit");
        assertThrows(IOException.class, () -> selected.export(target, approve(selected)));
        assertEquals("pending edit", Files.readString(edition.source()));
        Files.writeString(edition.source(), LATEX);
        Files.writeString(edition.pdf().orElseThrow(), "%PDF-other");
        assertThrows(IOException.class, () -> selected.export(target, approve(selected)));
        assertFalse(Files.exists(target));
    }

    @Test
    void rejectsSameLengthSubstitutionFromAnotherRegisteredEdition(@TempDir Path output) throws IOException {
        var local = new PaperStore(output.resolve("library"));
        local.create("p", "Review");
        String source = "\uFEFF" + LATEX + " 𝑥";
        String revised = source.replace("old input", "new input");
        byte[] revisedPdf = PDF.clone();
        revisedPdf[7] = '6';
        var original = local.saveDraft("p", source, PDF).versions().getFirst();
        local.saveDraft("p", revised, revisedPdf);
        var selected = ReproductionBundle.preview(local, "p", 1, BOTH);
        assertArrayEquals(source.getBytes(UTF_8), selected.bytes(Material.SOURCE));
        assertArrayEquals(PDF, selected.bytes(Material.PDF));

        Path pdf = original.pdf().orElseThrow();
        var timestamp = Files.getLastModifiedTime(pdf);
        Files.write(pdf, revisedPdf);
        Files.setLastModifiedTime(pdf, timestamp);
        assertThrows(IOException.class, () -> ReproductionBundle.preview(local, "p", 1, Set.of(Material.PDF)));
        assertThrows(IOException.class, () -> ReproductionBundle.preview(local, "p", 1, BOTH));
        assertArrayEquals(PDF, selected.bytes(Material.PDF));
        Path zip = output.resolve("stale.zip");
        assertThrows(IOException.class, () -> selected.export(zip, approve(selected)));
        assertFalse(Files.exists(zip));

        Files.write(pdf, PDF);
        Files.writeString(original.source(), revised);
        assertThrows(IOException.class, () -> ReproductionBundle.preview(local, "p", 1, BOTH));
        assertArrayEquals(PDF, ReproductionBundle.preview(local, "p", 1, Set.of(Material.PDF)).bytes(Material.PDF));
        assertArrayEquals(revisedPdf, ReproductionBundle.preview(local, "p", 2, BOTH).bytes(Material.PDF));
    }

    @Test
    void rejectsMalformedUtf8EvenWithMatchingRegisteredDigest(@TempDir Path output) throws Exception {
        var local = new PaperStore(output.resolve("library"));
        Path root = local.create("p", "Review").directory();
        Path source = local.saveDraft("p", LATEX, PDF).versions().getFirst().source();
        byte[] invalid = {(byte) 0xc3, 0x28};
        Path manifest = root.resolve("paper.json");
        String registered = Files.readString(manifest).replace(sha256(Files.readAllBytes(source)), sha256(invalid));
        Files.writeString(manifest, registered);
        Files.write(source, invalid);
        assertThrows(IOException.class, () -> ReproductionBundle.preview(local, "p", 1, Set.of(Material.SOURCE)));
        assertArrayEquals(PDF, ReproductionBundle.preview(local, "p", 1, Set.of(Material.PDF)).bytes(Material.PDF));
    }

    @Test
    void rejectsUnknownPathsDuplicatesAndCorruptionWithoutExtracting(@TempDir Path output) throws IOException {
        Path zip = output.resolve("test.zip");
        String raw = Files.readString(exported, ISO_8859_1);
        String path = "paper/main.tex";
        String unsafe = "../outside.tex";
        assertEquals(path.length(), unsafe.length());
        int central = raw.lastIndexOf(path);
        for (String corrupt : Set.of(raw.replace(path, unsafe), raw.replace(path, "C:/outside.tex"),
                raw.substring(0, central) + unsafe + raw.substring(central + path.length()),
                raw.replace("old input", "bad input"), raw + "trailing", raw.substring(0, raw.length() - 12))) {
            Files.writeString(zip, corrupt, ISO_8859_1);
            assertThrows(IOException.class, () -> ReproductionBundle.verify(zip));
        }

        var entries = readEntries(exported);
        entries.put("paper/twin.tex", LATEX.getBytes(UTF_8));
        writeEntries(zip, entries);
        String duplicate = Files.readString(zip, ISO_8859_1).replace("paper/twin.tex", path);
        Files.writeString(zip, duplicate, ISO_8859_1);
        assertThrows(IOException.class, () -> ReproductionBundle.verify(zip));
        assertFalse(Files.exists(output.resolve("outside.tex")));
    }

    @Test
    void streamedSourceCheckRejectsBlankMalformedAndNulTailsAcrossBufferBoundaries() {
        var materials = new EnumMap<Material, byte[]>(Material.class);
        String blanks = " ".repeat(8191);
        byte[] source = (blanks + "树").getBytes(UTF_8);
        materials.put(Material.SOURCE, source);
        assertDoesNotThrow(() -> new SnapshotZip("trees", 1, materials));
        source[source.length - 1] = (byte) 0xff;
        assertThrows(IOException.class, () -> new SnapshotZip("trees", 1, materials));
        materials.put(Material.SOURCE, (blanks + "A\0").getBytes(UTF_8));
        assertThrows(IOException.class, () -> new SnapshotZip("trees", 1, materials));
        materials.put(Material.SOURCE, (blanks + "\u2003").getBytes(UTF_8));
        assertThrows(IOException.class, () -> new SnapshotZip("trees", 1, materials));
    }

    @Test
    void rejectsUpdatedCrcWithStaleManifestAndMisleadingReadme(@TempDir Path output) throws IOException {
        Path zip = output.resolve("test.zip");
        var entries = readEntries(exported);
        writeEntries(zip, entries);
        assertEquals(preview.receipt(), ReproductionBundle.verify(zip));
        for (String path : Set.of("paper/main.tex", "README.md", "manifest.json")) {
            var modified = readEntries(exported);
            modified.put(path, "edited".getBytes(UTF_8));
            writeEntries(zip, modified);
            assertThrows(IOException.class, () -> ReproductionBundle.verify(zip));
        }
        byte[] oversized = Files.readAllBytes(exported);
        // Select the local header name, skipping the same string inside the manifest.
        String raw = new String(oversized, ISO_8859_1);
        int header = raw.indexOf("paper/main.pdf", raw.indexOf("old input"));
        ByteBuffer sizes = ByteBuffer.wrap(oversized).order(ByteOrder.LITTLE_ENDIAN);
        sizes.putInt(header - 12, oversized.length);
        sizes.putInt(header - 8, oversized.length);
        Files.write(zip, oversized);
        assertThrows(IOException.class, () -> ReproductionBundle.verify(zip));
    }

    private static Approval approve(ReproductionBundle bundle) {
        return new Approval(bundle.receipt().archiveSha256(), true);
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static Map<String, byte[]> readEntries(Path file) throws IOException {
        var result = new LinkedHashMap<String, byte[]>();
        try (var zip = new ZipFile(file.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                try (var input = zip.getInputStream(entry)) {
                    result.put(entry.getName(), input.readAllBytes());
                }
            }
        }
        return result;
    }

    private static void writeEntries(Path file, Map<String, byte[]> entries) throws IOException {
        try (var output = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var pair : entries.entrySet()) {
                var entry = new ZipEntry(pair.getKey());
                entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(pair.getValue().length);
                var crc = new CRC32();
                crc.update(pair.getValue());
                entry.setCrc(crc.getValue());
                output.putNextEntry(entry);
                output.write(pair.getValue());
                output.closeEntry();
            }
        }
    }
}
