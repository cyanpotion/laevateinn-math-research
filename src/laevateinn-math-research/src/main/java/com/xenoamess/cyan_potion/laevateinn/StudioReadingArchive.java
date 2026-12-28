package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Private companion reading for one local PDF snapshot. The source text is never stored here. */
final class StudioReadingArchive {
    private static final String DIRECTORY = "reading-archive";
    private static final String INVALID = "中文伴读记录损坏或与本版不符，已保留原件。";
    private static final String MEMORY = "本机内存不足，无法处理完整伴读记录。";
    private static final int HEADER = "v1\t".length() + 64 + 1;
    private static final int POSITION_LIMIT = 128;
    private static final int MAX_PARTS = 2000;
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Set<String> MODES = Set.of("source", "chinese", "parallel", "notes");

    record Entry(String translation, String note, String revision) {
        @Override public String toString() { return "Entry[private reading aid]"; }
    }
    private record Anchor(int page, int part, String digest) {}
    private record Position(String mode, int index) {}

    private final Path profile;
    private final String scope;
    private final String cursor;
    private final Map<Anchor, Entry> entries;
    private Position position;

    static StudioReadingArchive open(Path profile, Path collection, String paper, int edition, String pdfHash)
            throws IOException {
        if (paper == null || !paper.matches("[A-Za-z0-9_-]{1,96}") || edition < 1
                || pdfHash == null || !HASH.matcher(pdfHash).matches()) {
            throw new IOException("请核对中文伴读的论文编号、版本和 PDF 摘要。");
        }
        Path root = absolute(collection);
        Path player = absolute(profile);
        if (!RecoveryFiles.attributes(root).isDirectory() || player.startsWith(root)
                || root.startsWith(player.resolve(DIRECTORY))) {
            throw new IOException("请核对玩家档案和论文集合目录。");
        }
        String key = digest(root.toRealPath() + "\0" + paper + "\0" + edition + "\0" + pdfHash);
        return new StudioReadingArchive(player, key);
    }

    private static Path absolute(Path path) throws IOException {
        if (path == null) throw new IOException("请选择玩家档案和论文集合。");
        for (Path part : path) {
            if (part.toString().equals("..")) throw new IOException("请核对档案与论文集合目录。");
        }
        return path.toAbsolutePath().normalize();
    }

    private StudioReadingArchive(Path profile, String key) throws IOException {
        this.profile = profile;
        scope = key;
        cursor = key + ".position.tsv";
        try {
            entries = readEntries(ProfileFiles.readReadingArchive(profile, scope));
        } catch (OutOfMemoryError unavailable) {
            throw new IOException(MEMORY);
        }
        position = readPosition(ProfileFiles.read(profile, DIRECTORY, cursor, POSITION_LIMIT));
    }

    synchronized String mode() { return position.mode; }
    synchronized int index() { return position.index; }

    // Moving between paragraphs must not rewrite or reread an entire book's translations.
    synchronized void position(String mode, int index) throws IOException {
        if (mode == null || !MODES.contains(mode) || index < 0 || index >= MAX_PARTS) {
            throw new IOException("请核对伴读模式和段落位置。");
        }
        ProfileFiles.update(profile, DIRECTORY, cursor, current -> {
            readPosition(current);
            return encode(cursor, index + "\t" + mode + "\n");
        });
        position = new Position(mode, index);
    }

    private Position readPosition(Optional<byte[]> current) throws IOException {
        if (current.isEmpty()) return new Position("source", 0);
        byte[] bytes = current.get();
        if (bytes.length > POSITION_LIMIT) throw new IOException(INVALID);
        String[] fields = new String(bytes, US_ASCII).stripTrailing().split("\t", 5);
        if (fields.length != 4 || !MODES.contains(fields[3])) throw new IOException(INVALID);
        int index = number(fields[2]);
        if (index < 0 || index >= MAX_PARTS || !Arrays.equals(bytes, encode(cursor, index + "\t" + fields[3] + "\n"))) {
            throw new IOException(INVALID);
        }
        return new Position(fields[3], index);
    }

    synchronized Entry get(int page, int part, String original) {
        Anchor key = anchor(page, part, original);
        return key == null ? null : entries.get(key);
    }

    synchronized void save(int page, int part, String original, Entry entry) throws IOException {
        Anchor key = anchor(page, part, original);
        if (key == null || !valid(entry)) throw new IOException("请核对伴读原文、页段编号和译注内容。");
        Entry previous = entries.get(key);
        // A new automatic result keeps the player's correction alongside it.
        boolean retranslated = previous != null && entry.revision.isEmpty()
                && (!entry.translation.equals(previous.translation) || !entry.note.equals(previous.note));
        Entry saved = retranslated ? new Entry(entry.translation, entry.note, previous.revision) : entry;
        try {
            ProfileFiles.updateReadingArchive(profile, scope, current -> {
                var latest = readEntries(current);
                if (!Objects.equals(previous, latest.get(key))) {
                    throw new IOException("本段译注已在其他窗口更新，请重新打开后核对。");
                }
                latest.put(key, saved);
                return encodeEntries(latest);
            });
            entries.put(key, saved);
        } catch (OutOfMemoryError unavailable) {
            throw new IOException(MEMORY);
        }
    }

    private static Anchor anchor(int page, int part, String original) {
        if (!validLocation(page, part) || !text(original) || original.length() > 1600 || original.isBlank()) return null;
        return new Anchor(page, part, digest(original));
    }

    private static boolean validLocation(int page, int part) {
        return page > 0 && page <= 300 && part > 0 && part <= MAX_PARTS;
    }

    private static boolean valid(Entry entry) {
        return entry != null && text(entry.translation) && text(entry.note) && text(entry.revision)
                && !(entry.translation.isBlank() && entry.note.isBlank() && entry.revision.isBlank());
    }

    private static boolean text(String value) {
        // A valid surrogate pair appears as a single supplementary code point.
        return value != null && value.codePoints().noneMatch(cp -> cp >= 0xd800 && cp <= 0xdfff);
    }

    private Map<Anchor, Entry> readEntries(Optional<byte[]> current) throws IOException {
        var rows = new LinkedHashMap<Anchor, Entry>();
        if (current.isEmpty()) return rows;
        byte[] bytes = current.get();
        var input = ByteBuffer.wrap(bytes);
        if (field(input, '\n').remaining() > POSITION_LIMIT) throw new IOException(INVALID);
        while (input.hasRemaining()) {
            var anchor = new Anchor(number(ascii(input)), number(ascii(input)), ascii(input));
            if (!HASH.matcher(anchor.digest).matches()) throw new IOException(INVALID);
            var entry = new Entry(decode(input, '\t'), decode(input, '\t'), decode(input, '\n'));
            if (!validLocation(anchor.page, anchor.part) || !valid(entry) || rows.put(anchor, entry) != null) {
                throw new IOException(INVALID);
            }
        }
        // A canonical round trip also checks the version, checksum, count, UTF-8 and line endings.
        if (!Arrays.equals(bytes, encodeEntries(rows))) throw new IOException(INVALID);
        return rows;
    }

    private byte[] encodeEntries(Map<Anchor, Entry> rows) throws IOException {
        // Keep the v1 bytes and checksum. Stream the fields without building a second book-sized String.
        var body = new ByteArrayOutputStream();
        body.writeBytes(new byte[HEADER]);
        body.writeBytes((rows.size() + "\n").getBytes(US_ASCII));
        for (var row : rows.entrySet()) {
            var key = row.getKey();
            var entry = row.getValue();
            body.writeBytes((key.page + "\t" + key.part + "\t" + key.digest).getBytes(US_ASCII));
            append(body, entry.translation);
            append(body, entry.note);
            append(body, entry.revision);
            body.write('\n');
        }
        byte[] record = body.toByteArray();
        MessageDigest hash;
        try {
            hash = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
        hash.update((scope + ".tsv\t").getBytes(US_ASCII));
        hash.update(record, HEADER, record.length - HEADER);
        byte[] prefix = ("v1\t" + HexFormat.of().formatHex(hash.digest()) + "\t").getBytes(US_ASCII);
        System.arraycopy(prefix, 0, record, 0, HEADER);
        return record;
    }

    private static int number(String value) throws IOException {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new IOException(INVALID);
        }
    }

    private static void append(ByteArrayOutputStream output, String value) throws IOException {
        output.write('\t');
        if (value.isEmpty()) return;
        // Most paragraphs fit in one chunk. Avoid a writer buffer per field on every book update.
        int chunk = 8192;
        if (value.length() <= chunk) {
            output.writeBytes(Base64.getEncoder().encode(value.getBytes(UTF_8)));
            return;
        }
        // Closing the wrapper pads just this field. ByteArrayOutputStream stays usable after close.
        try (var writer = new OutputStreamWriter(Base64.getEncoder().wrap(output), UTF_8.newEncoder())) {
            for (int start = 0; start < value.length();) {
                int count = Math.min(chunk, value.length() - start);
                writer.write(value, start, count);
                start += count;
            }
        }
    }

    private static ByteBuffer field(ByteBuffer input, char delimiter) throws IOException {
        int start = input.position();
        while (input.hasRemaining()) {
            if (input.get() == delimiter) return input.slice(start, input.position() - 1 - start);
        }
        throw new IOException(INVALID);
    }

    private static String ascii(ByteBuffer input) throws IOException {
        return US_ASCII.newDecoder().decode(field(input, '\t')).toString();
    }

    private static String decode(ByteBuffer input, char end) throws IOException {
        try {
            var bytes = Base64.getDecoder().decode(field(input, end));
            return UTF_8.newDecoder().decode(bytes).toString();
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException invalid) {
            throw new IOException(INVALID);
        }
    }

    private static byte[] encode(String file, String body) {
        return ("v1\t" + digest(file + "\t" + body) + "\t" + body).getBytes(US_ASCII);
    }

    private static String digest(String value) {
        return StudioReadTools.hash(value.getBytes(UTF_8));
    }
}
