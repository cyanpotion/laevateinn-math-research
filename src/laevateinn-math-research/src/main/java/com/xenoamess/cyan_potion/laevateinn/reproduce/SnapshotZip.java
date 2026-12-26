package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Entry;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Manifest;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Receipt;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Schema 1 uses a deterministic, stored ZIP. The verifier accepts exactly this portable format. */
final class SnapshotZip {
    private static final String MANIFEST = "manifest.json";
    private static final String README = "README.md";
    private static final int DOC_LIMIT = 16 * 1024;
    private static final int ARCHIVE_LIMIT = Material.SOURCE.limit + Material.PDF.limit + 3 * DOC_LIMIT;
    private static final Map<String, Integer> LIMITS = Map.of(
            README, DOC_LIMIT, MANIFEST, DOC_LIMIT, Material.SOURCE.path, Material.SOURCE.limit,
            Material.PDF.path, Material.PDF.limit);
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
                String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                if (text.isBlank() || text.indexOf('\0') >= 0) {
                    throw new IOException("未找到有效的 UTF-8 源稿");
                }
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

    void write(OutputStream output) throws IOException {
        try (var zip = new ZipOutputStream(output, UTF_8)) {
            put(zip, MANIFEST, manifestBytes);
            put(zip, README, readme.getBytes(UTF_8));
            for (var item : materials.entrySet()) {
                put(zip, item.getKey().path, item.getValue());
            }
        }
    }

    private static void put(ZipOutputStream zip, String path, byte[] bytes) throws IOException {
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
        checkSize(archive, ARCHIVE_LIMIT);
        var digest = sha256();
        var contents = new HashMap<String, byte[]>();
        try (var stream = new DigestInputStream(Files.newInputStream(archive, NOFOLLOW_LINKS), digest);
             var zip = new ZipInputStream(stream, UTF_8)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                String name = entry.getName();
                Integer limit = LIMITS.get(name);
                if (limit == null || contents.containsKey(name) || entry.getMethod() != ZipEntry.STORED
                        || entry.getSize() < 1 || entry.getSize() > limit || entry.getCompressedSize() != entry.getSize()) {
                    throw new IOException("不支持的、重复的或过大的复现包条目");
                }
                byte[] bytes = zip.readNBytes(limit + 1);
                if (bytes.length != entry.getSize()) {
                    throw new IOException("复现包条目大小不符");
                }
                contents.put(name, bytes);
            }
            // Include the central directory and end record in the digest, with a bounded read.
            if (stream.readNBytes(DOC_LIMIT + 1).length > DOC_LIMIT) {
                throw new IOException("复现包尾部过长");
            }
        } catch (IllegalArgumentException malformedZip) {
            throw new IOException("复现包编码无效", malformedZip);
        }
        if (!contents.containsKey(MANIFEST) || !contents.containsKey(README)) {
            throw new IOException("复现包缺少清单或说明");
        }
        JsonNode metadata;
        try {
            metadata = JSON.readTree(contents.get(MANIFEST));
        } catch (JsonProcessingException invalidJson) {
            throw new IOException("复现包清单格式无效");
        }
        if (metadata == null || !metadata.path("paperId").isTextual() || !metadata.path("version").isInt()) {
            throw new IOException("复现包清单无效");
        }
        var materials = new EnumMap<Material, byte[]>(Material.class);
        for (var item : Material.values()) {
            if (contents.containsKey(item.path)) {
                materials.put(item, contents.get(item.path));
            }
        }
        var rebuilt = new SnapshotZip(metadata.path("paperId").textValue(), metadata.path("version").intValue(), materials);
        // Recreating the canonical archive also detects mismatched local/central names, extra metadata,
        // changed manifest digests or gaps, missing records, trailing data and alternate ZIP interpretations.
        if (!rebuilt.receipt.archiveSha256().equals(HexFormat.of().formatHex(digest.digest()))) {
            throw new IOException("复现包结构、清单或文件摘要不符");
        }
        return rebuilt.receipt;
    }

    static byte[] readLimited(Path path, int limit) throws IOException {
        var before = checkSize(path, limit);
        try (var input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(limit + 1);
            var after = checkSize(path, limit);
            if (bytes.length != before.size() || bytes.length != after.size()
                    || !Objects.equals(before.fileKey(), after.fileKey())
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())) {
                throw new IOException("读取期间存档文件已变化");
            }
            return bytes;
        }
    }

    private static BasicFileAttributes checkSize(Path file, int limit) throws IOException {
        var attributes = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() > limit) {
            throw new IOException("复现材料缺失、类型无效或过大");
        }
        return attributes;
    }

    private static Entry describe(String path, String mediaType, byte[] bytes) {
        return new Entry(path, mediaType, bytes.length, HexFormat.of().formatHex(sha256().digest(bytes)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
