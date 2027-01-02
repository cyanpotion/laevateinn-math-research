package com.xenoamess.cyan_potion.laevateinn.reading;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchBookDownloads.Failure;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchBookDownloads.Reason;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import static com.xenoamess.cyan_potion.laevateinn.reading.ItchBookDownloads.check;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;

/** One bounded outer ZIP. EPUB and CBZ files stay intact for the reader. */
final class ItchBookArchive {
    static final long MAX_UPLOAD = 2L << 30;
    static final long MAX_EXPANDED = 4L << 30;
    static final int MAX_ENTRIES = 8192;
    private static final int MAX_DIRECTORY = 8 << 20;

    private ItchBookArchive() {}

    static long byteBudget(String name) {
        return switch (BookReader.extension(name)) {
            case "txt", "md" -> TextBook.byteBudget();
            case "pdf" -> PaperPdf.bookByteBudget();
            default -> MAX_UPLOAD;
        };
    }

    static void checkUpload(String name, long size) throws Failure {
        if (size > byteBudget(name)) throw new Failure(Reason.TOO_LARGE);
        if (name == null || name.contains("/")) throw new Failure(Reason.INVALID);
        checkName(name);
        if (!BookReader.supports(name) && !BookReader.extension(name).equals("zip")) {
            throw new Failure(Reason.UNREADABLE);
        }
    }

    static void unpack(Path source, String name) throws IOException, InterruptedException {
        check();
        if (BookReader.supports(name)) {
            Path file = Files.move(source, target(source, name, new HashMap<>()));
            if (!readable(file)) throw new Failure(Reason.UNREADABLE);
            return;
        }
        try {
            extract(source, directory(source));
        } catch (ZipException | EOFException | IllegalArgumentException malformed) {
            throw new Failure(Reason.INVALID);
        }
        Files.delete(source);
    }

    private static void extract(Path source, Map<String, Member> members) throws IOException, InterruptedException {
        var names = new HashMap<String, Integer>();
        var block = new byte[65536];
        int accepted = 0;
        boolean oversized = false;
        try (var in = new ZipInputStream(new BufferedInputStream(Files.newInputStream(source, NOFOLLOW_LINKS)))) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null;) {
                check();
                String name = entry.getName();
                Member expected = members.remove(name);
                if (expected == null) throw new Failure(Reason.INVALID);
                Path file = null;
                if (!entry.isDirectory() && BookReader.supports(name) && !name.startsWith("__MACOSX/")
                        && !name.substring(name.lastIndexOf('/') + 1).startsWith("._")) {
                    if (expected.size > byteBudget(name)) oversized = true;
                    else file = target(source, name, names);
                }
                long size = 0;
                // Drain even skipped members under the same byte budget. ZipInputStream checks the
                // local CRC and size at EOF. Also match the independently bounded central directory.
                try (var out = file == null ? OutputStream.nullOutputStream() : Files.newOutputStream(file, CREATE_NEW)) {
                    for (int count; (count = in.read(block)) >= 0;) {
                        check();
                        size += count;
                        if (size > expected.size) throw new Failure(Reason.INVALID);
                        out.write(block, 0, count);
                    }
                }
                if (size != expected.size || entry.getCrc() != expected.crc) throw new Failure(Reason.INVALID);
                if (file != null) {
                    if (readable(file)) accepted++;
                    else Files.delete(file);
                }
            }
        }
        if (!members.isEmpty()) throw new Failure(Reason.INVALID);
        if (accepted == 0) throw new Failure(oversized ? Reason.TOO_LARGE : Reason.UNREADABLE);
    }

    private static boolean readable(Path file) throws InterruptedException {
        check();
        try (var reader = BookReader.open(file)) {
            return reader.pageCount() > 0;
        } catch (IOException broken) {
            check();
            return false;
        }
    }

    private static void checkName(String path) throws Failure {
        if (path.isBlank() || path.length() > 2048 || path.contains("\\") || path.contains(":")
                || path.chars().anyMatch(Character::isISOControl)) throw new Failure(Reason.INVALID);
        String relative = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        for (String part : relative.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..")) throw new Failure(Reason.INVALID);
        }
    }

    private static Path target(Path source, String name, Map<String, Integer> names) {
        // Only the sanitized leaf is resolved. Keep edition/language suffixes and disambiguate
        // identically named files in different subfolders, including case-insensitive volumes.
        String leaf = name.substring(name.lastIndexOf('/') + 1).replaceAll("[*?\"<>|]", "_");
        if (leaf.getBytes(UTF_8).length > 235) leaf = leaf.substring(leaf.offsetByCodePoints(leaf.length(), -55));
        if (leaf.startsWith(".") || leaf.matches("(?i)(?:con|prn|aux|nul|com[1-9]|lpt[1-9])\\..*")) {
            leaf = "_" + leaf;
        }
        String unique = leaf;
        while (names.putIfAbsent(unique.toLowerCase(Locale.ROOT), 1) != null) {
            unique = names.merge(leaf.toLowerCase(Locale.ROOT), 1, Integer::sum) + "-" + leaf;
        }
        return source.resolveSibling(unique);
    }

    private record Member(long size, long crc) {}

    // ZipInputStream alone cannot detect a missing central directory or Unix symlinks.
    private static Map<String, Member> directory(Path path) throws IOException {
        try (var channel = FileChannel.open(path, READ, NOFOLLOW_LINKS)) {
            var directory = BookArchive.directory(channel, MAX_DIRECTORY, MAX_ENTRIES);
            var central = BookArchive.read(channel, directory.start(), directory.bytes());
            var members = new HashMap<String, Member>();
            long total = 0;
            for (int index = 0; index < directory.count(); index++) {
                if (central.remaining() < ZipEntry.CENHDR || central.getInt(0) != ZipEntry.CENSIG) {
                    throw new Failure(Reason.INVALID);
                }
                int type = (central.getInt(ZipEntry.CENATX) >>> 16) & 0170000;
                if (type != 0 && type != 0100000 && type != 0040000) throw new Failure(Reason.INVALID);
                long bytes = Integer.toUnsignedLong(central.getInt(ZipEntry.CENLEN));
                total += bytes;
                if (bytes > MAX_UPLOAD || total > MAX_EXPANDED) throw new Failure(Reason.TOO_LARGE);
                int width = central.getChar(ZipEntry.CENNAM);
                int next = ZipEntry.CENHDR + width + central.getChar(ZipEntry.CENEXT) + central.getChar(ZipEntry.CENCOM);
                if (next > central.remaining()) throw new Failure(Reason.INVALID);
                String name = UTF_8.newDecoder().decode(central.slice(ZipEntry.CENHDR, width)).toString();
                checkName(name);
                long crc = Integer.toUnsignedLong(central.getInt(ZipEntry.CENCRC));
                if (members.put(name, new Member(bytes, crc)) != null) throw new Failure(Reason.INVALID);
                central = central.slice(next, central.remaining() - next).order(ByteOrder.LITTLE_ENDIAN);
            }
            if (central.hasRemaining()) throw new Failure(Reason.INVALID);
            return members;
        } catch (BookArchive.TooLarge oversized) {
            throw new Failure(Reason.TOO_LARGE);
        } catch (Failure failure) {
            throw failure;
        } catch (IOException malformed) {
            throw new Failure(Reason.INVALID);
        }
    }
}
