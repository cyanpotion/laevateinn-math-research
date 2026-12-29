package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Offline preview of one archived edition. Only explicitly selected manuscript bytes and generated
 * documentation are included. No repository commands, scripts, document viewers or network calls run.
 */
public final class ReproductionBundle {
    /** Show this warning with the files and archive digest before accepting an approval. */
    public static final String DISCLOSURE =
            "论文 ID、原稿、注释和 PDF 属性可能含署名、个人路径或其他隐私。请逐份核对，只授权导出本次预览的原始字节。";

    /** Select only the materials authorized for this particular export. */
    public enum Material {
        SOURCE("paper/main.tex", "application/x-latex"),
        PDF("paper/main.pdf", "application/pdf");

        final String path;
        final String type;

        Material(String path, String type) {
            this.path = path;
            this.type = type;
        }
    }

    /** One uncompressed payload, including its byte length and SHA-256 digest. */
    @JsonPropertyOrder({"path", "mediaType", "bytes", "sha256"})
    public record Entry(String path, String mediaType, long bytes, String sha256) {}

    /** Portable identity, scope and limitations. No author profile, host paths or Git logs. */
    @JsonPropertyOrder({"schema", "paperId", "version", "files", "gaps"})
    public record Manifest(int schema, String paperId, int version, List<Entry> files, List<String> gaps) {
        public Manifest {
            files = List.copyOf(files);
            gaps = List.copyOf(gaps);
        }
    }

    /** Retain the digest separately to check the exact ZIP on another machine. */
    public record Receipt(Manifest manifest, String archiveSha256) {}

    /** Explicit consent to export the reviewed archive, including any embedded identity information. */
    public record Approval(String archiveSha256, boolean acceptOriginalBytesAndPossibleIdentifiers) {}

    private final PaperStore store;
    private final Path collection;
    private final SnapshotZip snapshot;
    private final String disclosure;

    private ReproductionBundle(PaperStore store, Path collection, SnapshotZip snapshot, String disclosure) {
        this.store = store;
        this.collection = collection;
        this.snapshot = snapshot;
        this.disclosure = disclosure;
    }

    /**
     * Freeze verified files from a numbered PaperStore edition. Requesting a missing material fails,
     * so a partial export requires a separate selection. PaperStore checks actual size and contents.
     */
    public static ReproductionBundle preview(PaperStore store, String id, int version, Set<Material> selected)
            throws IOException {
        try {
            return freeze(store, id, version, selected);
        } catch (OutOfMemoryError | StackOverflowError unavailable) {
            throw new IOException("原稿结构过深或可用内存不足，无法完整核对。");
        }
    }

    private static ReproductionBundle freeze(PaperStore store, String id, int version, Set<Material> selected)
            throws IOException {
        var paper = store.open(id);
        if (version < 1 || version > paper.versions().size() || selected.isEmpty()) {
            throw new IOException("请选择已存档的版本和要核对的材料");
        }
        var edition = paper.versions().get(version - 1);
        Set<Material> selection = Set.copyOf(selected);
        if (selection.contains(Material.PDF) && edition.pdf().isEmpty()) {
            throw new IOException("该稿未保存 PDF 或文件已缺失");
        }
        var materials = new EnumMap<Material, byte[]>(Material.class);
        for (Material item : selection) {
            // Freeze the bytes checked by PaperStore. Verifying a separately reopened path could
            // approve a different file from the one displayed in this preview.
            materials.put(item, switch (item) {
                case SOURCE -> store.readVersion(id, version).getBytes(UTF_8);
                case PDF -> store.readPdf(id, version);
            });
        }
        String disclosure = ExportChecks.disclosure(materials);
        var current = store.open(id);
        if (!paper.directory().equals(current.directory()) || current.versions().size() < version
                || !edition.equals(current.versions().get(version - 1))) {
            throw new IOException("存档材料已变化，请重新核对");
        }
        return new ReproductionBundle(store, paper.directory().getParent(), new SnapshotZip(id, version, materials), disclosure);
    }

    /** The exact archive digest and file inventory to present for approval. */
    public Receipt receipt() {
        return snapshot.receipt;
    }

    /**
     * Show these selection-specific findings before approval. The check covers common source patterns,
     * selected TeX dependencies and a bounded PDF text and structure check. The warnings use only
     * categories and locations within the document. Images and unrecognized content still require review.
     *
     * @return a warning without excerpts, dependency names or local paths
     */
    public String disclosure() {
        return disclosure;
    }

    /** Inspect a defensive copy, including PDF properties and LaTeX comments, before approving. */
    public byte[] bytes(Material material) {
        byte[] selected = snapshot.materials.get(material);
        if (selected == null) {
            throw new IllegalArgumentException("该材料未选中");
        }
        return selected.clone();
    }

    /** English instructions that will be included in the archive. */
    public String readme() {
        return snapshot.readme;
    }

    /**
     * Check that a new ZIP name is portable and distinct within the destination directory.
     * A Linux or Windows folder can contain canonically equivalent Unicode spellings. Refuse
     * ambiguous siblings without silently renaming the user's selected path.
     *
     * @param destination proposed archive in an existing local directory
     * @throws IOException if the name cannot be used or the directory cannot be checked
     */
    public static void checkArchiveName(Path destination) throws IOException {
        Path file = destination.toAbsolutePath();
        Path parent = file.getParent();
        if (parent == null || !file.equals(file.normalize()) || !ExportChecks.portableName(file.getFileName().toString())
                || !parent.toRealPath().equals(parent) || !Files.notExists(file, NOFOLLOW_LINKS)) {
            throw new IOException("请选择尚不存在的 ZIP 文件，并检查文件名字符及长度。");
        }
        String name = Normalizer.normalize(file.getFileName().toString(), Normalizer.Form.NFC);
        try (var siblings = Files.newDirectoryStream(parent)) {
            for (Path sibling : siblings) {
                String other = sibling.getFileName().toString();
                if (name.equalsIgnoreCase(Normalizer.normalize(other, Normalizer.Form.NFC))) {
                    throw new IOException("目标目录已有仅大小写或字符组合方式不同的同名文件，请更换文件名。");
                }
            }
        } catch (DirectoryIteratorException unavailable) {
            throw unavailable.getCause();
        }
    }

    /**
     * Recheck the edition and consent, verify the complete ZIP, then publish to a new file outside
     * the collection. The destination directory must already exist.
     */
    public Receipt export(Path destination, Approval approval) throws IOException {
        if (approval == null || !approval.acceptOriginalBytesAndPossibleIdentifiers()
                || !receipt().archiveSha256().equals(approval.archiveSha256())) {
            throw new IOException("尚未授权导出本次核对的完整内容");
        }
        checkCancelled();
        Path file = destination.toAbsolutePath();
        Path parent = file.getParent();
        if (parent == null || parent.startsWith(collection)) {
            throw new IOException("请选择论文集合外尚不存在的 ZIP 文件");
        }
        checkArchiveName(file);
        recheckPreview();
        Path temp = Files.createTempFile(parent, ".reproduction-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temp, NOFOLLOW_LINKS)) {
                snapshot.write(output);
            }
            Receipt checked = verify(temp, receipt().archiveSha256());
            checkCancelled();
            Files.move(temp, file);
            return checked;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    // Release the second preview before reading back the staged archive.
    private void recheckPreview() throws IOException {
        Manifest manifest = receipt().manifest();
        var current = preview(store, manifest.paperId(), manifest.version(), snapshot.materials.keySet());
        if (!current.receipt().equals(receipt()) || !current.collection.equals(collection)
                || !disclosure.equals(current.disclosure)) {
            throw new IOException("论文内容已变化，请重新核对导出授权");
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消导出原稿快照。");
    }

    /**
     * Validate the canonical schema-1 ZIP without extracting or opening documents. Repacking invalidates
     * the receipt. Sender identity, proof validity and research results require separate verification.
     */
    public static Receipt verify(Path archive) throws IOException {
        return SnapshotZip.verify(archive);
    }

    /** Also require an independently retained digest, for example from the original export receipt. */
    public static Receipt verify(Path archive, String expectedSha256) throws IOException {
        Receipt receipt = verify(archive);
        if (!receipt.archiveSha256().equals(expectedSha256)) {
            throw new IOException("复现包与原始回执不符");
        }
        return receipt;
    }
}
