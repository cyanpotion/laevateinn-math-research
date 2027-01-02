package com.xenoamess.cyan_potion.laevateinn.reading;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

/** Random access to individual book members. Names are never resolved on the filesystem. */
final class BookArchive {
    private BookArchive() {}

    static BookReader open(Path path, boolean epub) throws IOException {
        var source = RecoveryFiles.inspect(path);
        if (!source.attributes().isRegularFile()) throw new IOException("Invalid book file.");
        // ZipFile allocates the central directory during construction. Bound that allocation first.
        try (var channel = FileChannel.open(path, READ, NOFOLLOW_LINKS)) {
            directory(channel, 16 * 1024 * 1024, 65535);
        }
        try (var zip = new ZipFile(path.toFile())) {
            RecoveryFiles.verifyPath(path, List.of(source));
            Set<String> names = members(zip);
            BookReader book;
            if (epub) {
                book = TextBook.layout(EpubText.read(zip));
            } else {
                var pages = ComicPage.pages(names);
                ComicPage.checkCover(zip, pages.getFirst());
                // Never keep a ZipFile or a decoded image alive between page requests.
                book = new BookReader(pages.size(), (index, width) -> {
                    RecoveryFiles.verifyPath(path, List.of(source));
                    try (var current = new ZipFile(path.toFile())) {
                        var image = ComicPage.render(current, pages.get(index), width);
                        RecoveryFiles.verifyPath(path, List.of(source));
                        return image;
                    }
                });
            }
            RecoveryFiles.verifyPath(path, List.of(source));
            return book;
        }
    }

    static final class TooLarge extends IOException {
        private static final long serialVersionUID = 1L;
    }

    record Directory(long start, int bytes, int count) {}

    /** Read the classic ZIP trailer before opening a reader or unpacking an outer itch upload. */
    static Directory directory(FileChannel channel, int maxBytes, int maxEntries) throws IOException {
        final int zip64Locator = 20;
        int length = (int) Math.min(channel.size(), ZipEntry.ENDHDR + zip64Locator + 65535);
        long offset = channel.size() - length;
        var tail = read(channel, offset, length);
        int end = length - ZipEntry.ENDHDR;
        while (end >= 0 && (tail.getInt(end) != ZipEntry.ENDSIG
                || end + ZipEntry.ENDHDR + tail.getChar(end + ZipEntry.ENDCOM) != length)) end--;
        if (end < 0 || tail.getInt(end + 4) != 0
                || end >= zip64Locator && tail.getInt(end - zip64Locator) == 0x07064b50) {
            throw new IOException("Missing or unsupported book directory.");
        }
        int count = tail.getChar(end + ZipEntry.ENDTOT);
        long size = Integer.toUnsignedLong(tail.getInt(end + ZipEntry.ENDSIZ));
        long start = Integer.toUnsignedLong(tail.getInt(end + ZipEntry.ENDOFF));
        if (size > maxBytes || count > maxEntries) throw new TooLarge();
        if (start + size != offset + end || count != tail.getChar(end + ZipEntry.ENDSUB)
                || size < (long) count * ZipEntry.CENHDR) {
            throw new IOException("Invalid book directory.");
        }
        return new Directory(start, (int) size, count);
    }

    static ByteBuffer read(FileChannel channel, long start, int size) throws IOException {
        var bytes = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        channel.position(start);
        while (bytes.hasRemaining()) {
            BookReader.checkInterrupted();
            if (channel.read(bytes) < 0) throw new IOException("Truncated book archive.");
        }
        return bytes.flip();
    }

    private static Set<String> members(ZipFile zip) throws IOException {
        if (zip.size() > 65_536) throw new IOException("Book directory is too large.");
        var names = new HashSet<String>();
        var entries = zip.entries();
        int remaining = 8 * 1024 * 1024;
        while (entries.hasMoreElements()) {
            BookReader.checkInterrupted();
            var entry = entries.nextElement();
            String name = entry.getName();
            remaining -= name.length();
            if (remaining < 0 || name.length() > 2048 || name.isBlank() || name.startsWith("/")
                    || name.contains("\\") || name.contains(":") || name.contains("\0")
                    || name.contains("//") || name.startsWith("../") || name.contains("/../")
                    || name.startsWith("./") || name.contains("/./") || name.endsWith("/..")
                    || name.equals("..") || !names.add(name)) {
                throw new IOException("Invalid book directory.");
            }
        }
        return names;
    }

    /** Check both advertised and actual expanded size before passing any input to a decoder. */
    static byte[] read(ZipFile zip, String name, int budget) throws IOException {
        BookReader.checkInterrupted();
        var entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory() || entry.getSize() < 0 || entry.getSize() > budget) {
            throw new IOException("Missing or oversized book entry.");
        }
        try (var stream = zip.getInputStream(entry)) {
            byte[] bytes = new byte[(int) entry.getSize()];
            int offset = 0;
            while (offset < bytes.length) {
                BookReader.checkInterrupted();
                int count = stream.read(bytes, offset, Math.min(65536, bytes.length - offset));
                if (count < 0) throw new IOException("Truncated book entry.");
                offset += count;
            }
            CRC32 checksum = new CRC32();
            checksum.update(bytes);
            if (stream.read() != -1 || checksum.getValue() != entry.getCrc()) {
                throw new IOException("Invalid book entry.");
            }
            return bytes;
        }
    }
}
