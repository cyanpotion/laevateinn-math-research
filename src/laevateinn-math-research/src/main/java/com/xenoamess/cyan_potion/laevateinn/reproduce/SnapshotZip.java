package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Entry;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Manifest;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Receipt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Schema 1 uses a deterministic, stored ZIP. The verifier accepts exactly this portable format. */
final class SnapshotZip {
    private static final String MANIFEST = "manifest.json";
    private static final String README = "README.md";
    private static final ObjectMapper JSON = new ObjectMapper();

    final EnumMap<Material, byte[]> materials;
    final String readme;
    final Receipt receipt;
    private final byte[] manifestBytes;

    SnapshotZip(String id, int version, EnumMap<Material, byte[]> materials) throws IOException {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,96}") || version < 1 || materials.isEmpty()) {
            throw new IOException("复现包缺少有效的论文身份、版本或材料");
        }
        this.materials = materials;
        var gaps = new ArrayList<String>();
        if (!materials.containsKey(Material.SOURCE)) {
            gaps.add("LaTeX source is missing from this selection.");
        }
        if (!materials.containsKey(Material.PDF)) {
            gaps.add("PDF is missing from this selection.");
        }
        gaps.add("The archived edition does not record a source commit.");
        gaps.add("External references, figures, proof environments and experimental inputs are out of scope.");
        gaps.add("No build, proof replay, experiment or independent reproduction was run.");
        readme = """
                # Manuscript snapshot

                Paper %s, archived edition %s

                See manifest.json for the selected files, media types, byte counts and SHA-256 digests.
                Open included LaTeX as UTF-8 text and use an isolated PDF reader for included PDFs.
                Review comments and document properties for personal information before sharing.
                Treat all material as untrusted. This snapshot supplies no execution environment.

                ## Known gaps

                - %s
                """.formatted(id, Integer.toString(version), String.join("\n- ", gaps));

        var entries = new ArrayList<Entry>();
        entries.add(describe(README, "text/markdown", readme.getBytes(UTF_8)));
        for (var item : materials.entrySet()) {
            byte[] bytes = item.getValue();
            if (item.getKey() == Material.SOURCE) {
                checkSource(bytes);
            } else if (bytes.length < 5 || !new String(bytes, 0, 5, UTF_8).equals("%PDF-")) {
                throw new IOException("缺少 PDF 文件头");
            }
            entries.add(describe(item.getKey().path, item.getKey().type, bytes));
        }
        Manifest manifest = new Manifest(1, id, version, entries, gaps);
        manifestBytes = JSON.writeValueAsBytes(manifest);
        var digest = sha256();
        write(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
        receipt = new Receipt(manifest, HexFormat.of().formatHex(digest.digest()));
    }

    private static void checkSource(byte[] bytes) throws IOException {
        boolean nonblank = false;
        try (var reader = new InputStreamReader(new ByteArrayInputStream(bytes), UTF_8.newDecoder())) {
            char[] block = new char[8192];
            for (int count; (count = reader.read(block)) >= 0;) {
                for (int i = 0; i < count; i++) {
                    if (block[i] == '\0') throw new IOException("未找到有效的 UTF-8 源稿");
                    if (!nonblank && !Character.isWhitespace(block[i])) nonblank = true;
                }
            }
        }
        if (!nonblank) throw new IOException("未找到有效的 UTF-8 源稿");
    }

    void write(OutputStream output) throws IOException {
        try (var zip = new ZipOutputStream(output, UTF_8)) {
            put(zip, MANIFEST, manifestBytes);
            put(zip, README, readme.getBytes(UTF_8));
            for (var item : materials.entrySet()) {
                put(zip, item.getKey().path, item.getValue());
            }
        }
    }

    static void put(ZipOutputStream zip, String path, byte[] bytes) throws IOException {
        var entry = new ZipEntry(path);
        entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(bytes.length);
        var crc = new CRC32();
        crc.update(bytes);
        entry.setCrc(crc.getValue());
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    static Receipt verify(Path archive) throws IOException {
        try {
            // The verifier holds the checked payloads once, without parsing or rendering the PDF.
            // Reject impossible sizes up front and let the VM reclaim temporary preview data.
            return verify(StoredArchive.read(archive.toAbsolutePath(), Runtime.getRuntime().maxMemory()));
        } catch (OutOfMemoryError | StackOverflowError unavailable) {
            throw new IOException("复现包结构过深或可用内存不足，无法完整核对。");
        }
    }

    private static Receipt verify(StoredArchive archive) throws IOException {
        JsonNode metadata;
        try {
            metadata = JSON.readTree(archive.manifest());
        } catch (JsonProcessingException invalidJson) {
            throw new IOException("复现包清单格式无效");
        }
        if (metadata == null || !metadata.path("paperId").isTextual() || !metadata.path("version").isInt()) {
            throw new IOException("复现包清单无效");
        }
        var rebuilt = new SnapshotZip(metadata.path("paperId").textValue(), metadata.path("version").intValue(),
                archive.materials());
        // Recreating the canonical archive also detects mismatched local/central names, extra metadata,
        // changed manifest digests or gaps, missing records, trailing data and alternate ZIP interpretations.
        if (!rebuilt.receipt.archiveSha256().equals(archive.digest())) {
            throw new IOException("复现包结构、清单或文件摘要不符");
        }
        return rebuilt.receipt;
    }

    static Entry describe(String path, String mediaType, byte[] bytes) {
        return new Entry(path, mediaType, bytes.length, HexFormat.of().formatHex(sha256().digest(bytes)));
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
