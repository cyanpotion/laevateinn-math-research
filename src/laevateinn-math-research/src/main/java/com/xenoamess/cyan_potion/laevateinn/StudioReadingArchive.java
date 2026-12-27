package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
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
    private static final int LIMIT = 16 << 20;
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
    private final String file;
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
        file = key + ".tsv";
        cursor = key + ".position.tsv";
        entries = readEntries(ProfileFiles.read(profile, DIRECTORY, file, LIMIT));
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
        if (key == null || !valid(entry)) throw new IOException("请核对伴读原文、页段编号和译注长度。");
        Entry previous = entries.get(key);
        // A new automatic result keeps the player's correction alongside it.
        boolean retranslated = previous != null && entry.revision.isEmpty()
                && (!entry.translation.equals(previous.translation) || !entry.note.equals(previous.note));
        Entry saved = retranslated ? new Entry(entry.translation, entry.note, previous.revision) : entry;
        ProfileFiles.update(profile, DIRECTORY, file, current -> {
            var latest = readEntries(current);
            if (!Objects.equals(previous, latest.get(key))) {
                throw new IOException("本段译注已在其他窗口更新，请重新打开后核对。");
            }
            latest.put(key, saved);
            return encodeEntries(latest);
        });
        entries.put(key, saved);
    }

    private static Anchor anchor(int page, int part, String original) {
        if (!validLocation(page, part) || !text(original, 1600) || original.isBlank()) return null;
        return new Anchor(page, part, digest(original));
    }

    private static boolean validLocation(int page, int part) {
        return page > 0 && page <= 300 && part > 0 && part <= MAX_PARTS;
    }

    private static boolean valid(Entry entry) {
        return entry != null && text(entry.translation, 8000) && text(entry.note, 4000) && text(entry.revision, 8000)
                && !(entry.translation.isBlank() && entry.note.isBlank() && entry.revision.isBlank());
    }

    private static boolean text(String value, int limit) {
        return value != null && value.length() <= limit && UTF_8.newEncoder().canEncode(value);
    }

    private Map<Anchor, Entry> readEntries(Optional<byte[]> current) throws IOException {
        var rows = new LinkedHashMap<Anchor, Entry>();
        if (current.isEmpty()) return rows;
        byte[] bytes = current.get();
        var lines = new String(bytes, US_ASCII).lines().iterator();
        if (!lines.hasNext() || lines.next().length() > POSITION_LIMIT) throw new IOException(INVALID);
        while (lines.hasNext()) {
            String row = lines.next();
            // Three fields of at most 20,000 UTF-16 units in total, encoded as UTF-8 then Base64.
            if (row.length() > 80_128) throw new IOException(INVALID);
            String[] fields = row.split("\t", 7);
            if (fields.length != 6 || !HASH.matcher(fields[2]).matches()) throw new IOException(INVALID);
            var anchor = new Anchor(number(fields[0]), number(fields[1]), fields[2]);
            var entry = new Entry(decode(fields[3]), decode(fields[4]), decode(fields[5]));
            if (!validLocation(anchor.page, anchor.part) || !valid(entry) || rows.put(anchor, entry) != null) {
                throw new IOException(INVALID);
            }
        }
        // A canonical round trip also checks the version, checksum, count, UTF-8 and line endings.
        if (!Arrays.equals(bytes, encodeEntries(rows))) throw new IOException(INVALID);
        return rows;
    }

    private byte[] encodeEntries(Map<Anchor, Entry> rows) throws IOException {
        var body = new StringBuilder().append(rows.size()).append('\n');
        rows.forEach((key, entry) -> body.append(key.page).append('\t').append(key.part).append('\t')
                .append(key.digest).append('\t').append(field(entry.translation)).append('\t')
                .append(field(entry.note)).append('\t').append(field(entry.revision)).append('\n'));
        byte[] record = encode(file, body.toString());
        if (record.length > LIMIT) throw new IOException("本版伴读记录超过 16 MiB，已保留原件。");
        return record;
    }

    private static int number(String value) throws IOException {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new IOException(INVALID);
        }
    }

    private static String field(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(UTF_8));
    }

    private static String decode(String value) throws IOException {
        try {
            return new String(Base64.getDecoder().decode(value), UTF_8);
        } catch (IllegalArgumentException invalid) {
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
