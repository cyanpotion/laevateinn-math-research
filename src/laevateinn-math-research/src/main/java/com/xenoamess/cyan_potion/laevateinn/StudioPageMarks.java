package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Private bookmarks, independent of the last reading position. */
final class StudioPageMarks {
    private static final String DIRECTORY = "reading-bookmarks";
    private static final int LIMIT = 4096;
    private static final String INVALID = "书签记录损坏或与本版不符，已保留原件。";

    private StudioPageMarks() { }

    /** Returns immutable, strictly increasing zero-based page numbers. Reading never creates a profile. */
    static List<Integer> load(Path profile, Path collection, String paper, int edition, String pdfHash)
            throws IOException {
        String file = filename(collection, paper, edition, pdfHash);
        return decode(file, ProfileFiles.read(absolute(profile), DIRECTORY, file, LIMIT));
    }

    static List<Integer> toggle(Path profile, Path collection, String paper, int edition, String pdfHash, int page)
            throws IOException {
        return toggle(profile, collection, paper, edition, pdfHash, page, Long.MAX_VALUE);
    }

    /** Check the latest on-disk pages against the open PDF before applying the edit under the profile lock. */
    static List<Integer> toggle(Path profile, Path collection, String paper, int edition, String pdfHash, int page,
                                long pageCount) throws IOException {
        if (page < 0) throw new IOException("请核对书签页码。");
        String file = filename(collection, paper, edition, pdfHash);
        var result = new ArrayList<Integer>();
        ProfileFiles.update(absolute(profile), DIRECTORY, file, current -> {
            var pages = decode(file, current);
            if (page >= pageCount || !pages.isEmpty() && pages.getLast() >= pageCount) throw new IOException(INVALID);
            result.addAll(pages);
            int position = Collections.binarySearch(result, page);
            if (position < 0) result.add(-position - 1, page);
            else result.remove(position);
            return encode(file, result);
        });
        return List.copyOf(result);
    }

    private static Path absolute(Path path) throws IOException {
        if (path == null) throw new IOException("请选择玩家档案和论文集合。");
        for (Path part : path) {
            if (part.toString().equals("..")) throw new IOException("请核对档案与论文集合目录。");
        }
        return path.toAbsolutePath().normalize();
    }

    private static String filename(Path collection, String paper, int edition, String pdfHash) throws IOException {
        if (paper == null || !paper.matches("[A-Za-z0-9_-]{1,96}") || edition < 1
                || pdfHash == null || !pdfHash.matches("[0-9a-f]{64}")) {
            throw new IOException("请核对书签的论文编号、版次和 PDF 摘要。");
        }
        Path root = absolute(collection);
        if (!RecoveryFiles.attributes(root).isDirectory()) throw new IOException("请核对论文集合目录。");
        return sha256(root.toRealPath() + "\0" + paper + "\0" + edition + "\0" + pdfHash) + ".tsv";
    }

    // Include the opaque filename in the checksum so a copied or renamed file cannot bind to a different PDF.
    private static byte[] encode(String file, List<Integer> pages) throws IOException {
        var body = new StringBuilder();
        for (int page : pages) body.append('\t').append(page);
        byte[] record = ("v1\t" + sha256(file + body) + body + "\n").getBytes(US_ASCII);
        if (record.length > LIMIT) throw new IOException("本版书签记录过大。");
        return record;
    }

    private static List<Integer> decode(String file, Optional<byte[]> current) throws IOException {
        if (current.isEmpty()) return List.of();
        byte[] bytes = current.get();
        if (bytes.length == 0 || bytes.length > LIMIT || bytes[bytes.length - 1] != '\n') throw new IOException(INVALID);
        String[] fields = new String(bytes, 0, bytes.length - 1, US_ASCII).split("\t", -1);
        var pages = new ArrayList<Integer>();
        try {
            for (int i = 2; i < fields.length; i++) {
                int page = Integer.parseInt(fields[i]);
                if (page < 0 || !pages.isEmpty() && page <= pages.getLast()) throw new IOException(INVALID);
                pages.add(page);
            }
        } catch (NumberFormatException malformed) {
            throw new IOException(INVALID);
        }
        if (!Arrays.equals(bytes, encode(file, pages))) throw new IOException(INVALID);
        return List.copyOf(pages);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }
}
