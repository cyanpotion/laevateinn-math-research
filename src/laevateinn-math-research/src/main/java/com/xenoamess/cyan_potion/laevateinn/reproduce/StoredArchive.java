package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

/** Both snapshot formats use this fixed order. Callers must compare the canonical ZIP digest. */
record StoredArchive(byte[] manifest, byte[] readme, EnumMap<Material, byte[]> materials, String digest) {
    private static final int DOC_LIMIT = 16 * 1024;

    static StoredArchive read(Path file, long budget) throws IOException {
        var before = RecoveryFiles.inspect(file);
        long size = before.attributes().size();
        if (!before.attributes().isRegularFile() || size > budget) {
            throw new IOException("请选择可在本机完整核对的复现包文件。");
        }
        var consumed = SnapshotZip.sha256();
        try (var channel = FileChannel.open(file, READ, NOFOLLOW_LINKS);
             var input = new DigestInputStream(Channels.newInputStream(channel), consumed);
             var zip = new ZipInputStream(input, UTF_8)) {
            if (channel.size() != size) throw new IOException();
            byte[] manifest = readEntry(zip, zip.getNextEntry(), channel, size, "manifest.json", DOC_LIMIT);
            byte[] readme = readEntry(zip, zip.getNextEntry(), channel, size, "README.md", DOC_LIMIT);
            var materials = new EnumMap<Material, byte[]>(Material.class);
            var entry = zip.getNextEntry();
            for (var item : Material.values()) {
                if (entry != null && item.path.equals(entry.getName())) {
                    materials.put(item, readEntry(zip, entry, channel, size, item.path, Integer.MAX_VALUE));
                    entry = zip.getNextEntry();
                }
            }
            if (entry != null || materials.isEmpty()) throw new IOException("复现包条目缺失、重复或顺序不符");
            // ZipInputStream stops at the central directory. Include the rest of this same file
            // without letting a growing file extend the authorized read.
            byte[] block = new byte[8192];
            while (channel.position() < size) {
                if (input.read(block, 0, (int) Math.min(block.length, size - channel.position())) < 0) {
                    throw new IOException();
                }
            }
            var after = RecoveryFiles.inspect(file);
            if (channel.position() != size || input.read() != -1 || !after.key().equals(before.key())
                    || after.attributes().size() != size
                    || !after.attributes().lastModifiedTime().equals(before.attributes().lastModifiedTime())) {
                throw new IOException("复现包已变化，请重新核对。");
            }
            return new StoredArchive(manifest, readme, materials, HexFormat.of().formatHex(consumed.digest()));
        } catch (IllegalArgumentException malformed) {
            throw new IOException("复现包编码无效");
        }
    }

    private static byte[] readEntry(ZipInputStream zip, ZipEntry entry, FileChannel channel, long size,
                                    String name, int limit) throws IOException {
        // Never trust a declared size until it fits the remainder of the checked, uncompressed file.
        if (entry == null || !name.equals(entry.getName()) || entry.getMethod() != ZipEntry.STORED
                || entry.getSize() != entry.getCompressedSize() || entry.getSize() < 1
                || entry.getSize() > limit || channel.size() != size || entry.getSize() > size - channel.position()) {
            throw new IOException("复现包条目缺失、格式不符或过大");
        }
        byte[] data = new byte[(int) entry.getSize()];
        if (zip.readNBytes(data, 0, data.length) != data.length || zip.read() != -1) {
            throw new IOException("复现包条目大小不符");
        }
        return data;
    }
}
