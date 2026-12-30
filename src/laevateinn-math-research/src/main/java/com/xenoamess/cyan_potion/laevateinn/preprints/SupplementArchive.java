package com.xenoamess.cyan_potion.laevateinn.preprints;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Inspect the selected snapshot in memory. Never extract entries or rewrite the approved bytes. */
final class SupplementArchive {
    private SupplementArchive() {}

    static void check(String name, byte[] data) throws IOException {
        var bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        boolean zipHeader = data.length >= 4 && (bytes.getInt(0) == ZipEntry.LOCSIG || bytes.getInt(0) == ZipEntry.ENDSIG);
        if (!zipHeader && !name.regionMatches(true, name.length() - 4, ".zip", 0, 4)) {
            ResearchSupplement.check(new String(data, UTF_8));
            return;
        }
        if (!zipHeader) throw new IOException();
        var entries = new HashMap<String, ZipEntry>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(data), UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String path = entry.getName();
                if (entries.put(path, entry) != null) throw new IOException();
                String relative = entry.isDirectory() ? path.substring(0, path.length() - 1) : path;
                for (String part : relative.split("/", -1)) {
                    if (part.isEmpty()) throw new IOException();
                    ResearchSupplement.checkName(part);
                }
                if (entry.getExtra() != null) ResearchSupplement.check(new String(entry.getExtra(), UTF_8));
                // Read through EOF for the JDK's CRC and size checks, including data descriptors.
                byte[] content = zip.readAllBytes();
                if (entry.isDirectory()) {
                    if (content.length != 0) throw new IOException();
                } else {
                    check(path, content);
                }
            }
        }
        directory(bytes, entries);
    }

    // ZipInputStream reads local names but stops before the directory and its public comments.
    // Match the directory against the entries already checked without scanning compressed bytes as text.
    private static void directory(ByteBuffer bytes, Map<String, ZipEntry> entries) throws IOException {
        int end = bytes.limit() - ZipEntry.ENDHDR;
        while (end >= 0 && (bytes.getInt(end) != ZipEntry.ENDSIG
                || bytes.limit() - end - ZipEntry.ENDHDR != unsigned(bytes, end + ZipEntry.ENDCOM))) end--;
        if (end < 0) throw new IOException();
        int count = unsigned(bytes, end + ZipEntry.ENDTOT);
        // The classic entry count saturates for ZIP64. Check every directory entry either way.
        if (count != Math.min(entries.size(), 0xffff)) throw new IOException();
        int offset = bytes.getInt(end + ZipEntry.ENDOFF);
        int limit = Math.addExact(offset, bytes.getInt(end + ZipEntry.ENDSIZ));
        if (offset < 0 || limit < offset || limit > end || entries.isEmpty() && offset != 0) throw new IOException();
        inspect(bytes, end + ZipEntry.ENDHDR, bytes.limit() - end - ZipEntry.ENDHDR);
        bytes.limit(limit);
        while (offset < limit) {
            if (bytes.getInt(offset) != ZipEntry.CENSIG) throw new IOException();
            int length = unsigned(bytes, offset + ZipEntry.CENNAM);
            int comment = unsigned(bytes, offset + ZipEntry.CENCOM);
            int start = offset + ZipEntry.CENHDR;
            String path = UTF_8.newDecoder().decode(bytes.slice(start, length)).toString();
            var entry = entries.remove(path);
            if (entry == null || entry.getCrc() != Integer.toUnsignedLong(bytes.getInt(offset + ZipEntry.CENCRC))
                    || entry.getMethod() != unsigned(bytes, offset + ZipEntry.CENHOW)) throw new IOException();
            int local = bytes.getInt(offset + ZipEntry.CENOFF);
            int localName = Math.addExact(local, ZipEntry.LOCHDR);
            if (bytes.getInt(local) != ZipEntry.LOCSIG || unsigned(bytes, local + ZipEntry.LOCNAM) != length
                    || !Arrays.equals(bytes.array(), start, start + length, bytes.array(), localName, localName + length))
                throw new IOException();
            int extra = unsigned(bytes, offset + ZipEntry.CENEXT);
            inspect(bytes, start + length, extra);
            int text = start + length + extra;
            inspect(bytes, text, comment);
            offset = text + comment;
        }
        if (!entries.isEmpty()) throw new IOException();
    }

    private static int unsigned(ByteBuffer bytes, int offset) {
        return Short.toUnsignedInt(bytes.getShort(offset));
    }

    private static void inspect(ByteBuffer bytes, int start, int length) throws IOException {
        if (length > 0) ResearchSupplement.check(UTF_8.decode(bytes.slice(start, length)).toString());
    }
}
