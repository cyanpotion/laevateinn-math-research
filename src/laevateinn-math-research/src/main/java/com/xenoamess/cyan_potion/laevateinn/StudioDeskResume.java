package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Local restart candidates. The caller rechecks the live binding, run and pending receipts before dispatch. */
final class StudioDeskResume {
    private static final Pattern PAPER = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private static final String INVALID = "无法核对本机研究恢复记录，已保留原件。";
    private static final String MEMORY = "本机内存不足，无法处理完整研究恢复记录。";
    private final Path profile;
    private final String scope;

    // A not-yet-dispatched opening may resume only for its original topic and rules.
    record Entry(String paperId, UUID owner, StudioExecution.Mode mode, int goal, Instant started, String openingScope) {
        Entry(String paperId, UUID owner, StudioExecution.Mode mode, int goal, Instant started) {
            this(paperId, owner, mode, goal, started, null);
        }

        Entry {
            if (paperId == null || !PAPER.matcher(paperId).matches() || owner == null || mode == null
                    || goal < 0 || goal > 100 || started == null
                    || openingScope != null && !openingScope.matches("[0-9a-f]{64}")) throw new IllegalArgumentException(INVALID);
        }

        private String row() {
            return paperId + "\t" + owner + "\t" + mode.name() + "\t" + goal + "\t" + started
                    + (openingScope == null ? "" : "\t" + openingScope);
        }
    }

    private StudioDeskResume(Path profile, Path collection) throws IOException {
        if (profile == null || collection == null) throw new IOException("请选择玩家档案和论文集合。");
        this.profile = profile.toAbsolutePath().normalize();
        Path shelf = collection.toAbsolutePath().normalize();
        if (this.profile.startsWith(shelf) || shelf.startsWith(this.profile.resolve("desk-resume"))) {
            throw new IOException("请将研究恢复记录保存在独立的玩家档案中。");
        }
        scope = StudioReadTools.hash((pathKey(this.profile) + "\0" + pathKey(shelf)).getBytes(UTF_8));
    }

    // Match Windows path equality even when the selected shelf has not yet been created.
    static String pathKey(Path path) {
        String value = path.toString();
        if (!path.getFileSystem().getSeparator().equals("\\")) return value;
        var key = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) key.append(Character.toUpperCase(value.charAt(i)));
        return key.toString();
    }

    /** Only after a player-initiated start or continuation has been accepted. */
    static void remember(Path profile, Path collection, Entry entry) throws IOException {
        if (entry == null) throw new IOException(INVALID);
        new StudioDeskResume(profile, collection).update(entry.paperId(), entry);
    }

    /** Pause and completion remove the paper. Interruptions leave its original start intact. */
    static void forget(Path profile, Path collection, String paperId) throws IOException {
        if (paperId == null || !PAPER.matcher(paperId).matches()) throw new IOException("论文编号无效。");
        new StudioDeskResume(profile, collection).update(paperId, null);
    }

    static List<Entry> read(Path profile, Path collection) throws IOException {
        var store = new StudioDeskResume(profile, collection);
        try {
            var current = ProfileFiles.readDeskResume(store.profile, store.scope);
            return List.copyOf(store.decode(current).values());
        } catch (OutOfMemoryError unavailable) {
            throw new IOException(MEMORY, unavailable);
        }
    }

    private void update(String paperId, Entry entry) throws IOException {
        try {
            ProfileFiles.updateDeskResume(profile, scope, current -> {
                var entries = decode(current);
                if (Objects.equals(entries.get(paperId), entry)) throw new Unchanged();
                if (entry == null) entries.remove(paperId);
                else entries.put(paperId, entry);
                var body = new StringBuilder();
                for (Entry item : entries.values()) body.append(item.row()).append('\n');
                return (header(body) + body).getBytes(US_ASCII);
            });
        } catch (Unchanged ignored) {
            // A repeated start or removal does not replace the file.
        } catch (OutOfMemoryError unavailable) {
            throw new IOException(MEMORY, unavailable);
        }
    }

    private static final class Unchanged extends IOException { }

    private LinkedHashMap<String, Entry> decode(Optional<byte[]> current) throws IOException {
        var entries = new LinkedHashMap<String, Entry>();
        if (current.isEmpty()) return entries;
        String data = new String(current.get(), US_ASCII);
        int start = data.indexOf('\n') + 1;
        if (start == 0 || !data.endsWith("\n") || !data.startsWith(header(data.substring(start)))) {
            throw new IOException(INVALID);
        }
        try {
            while (start < data.length()) {
                int end = data.indexOf('\n', start);
                String row = data.substring(start, end);
                String[] fields = row.split("\t", 6);
                if (fields.length < 5) throw new IOException(INVALID);
                var entry = new Entry(fields[0], UUID.fromString(fields[1]), StudioExecution.Mode.valueOf(fields[2]),
                        Integer.parseInt(fields[3]), Instant.parse(fields[4]), fields.length == 6 ? fields[5] : null);
                if (!entry.row().equals(row) || entries.putIfAbsent(entry.paperId(), entry) != null) {
                    throw new IOException(INVALID);
                }
                start = end + 1;
            }
        } catch (IllegalArgumentException | DateTimeException invalid) {
            throw new IOException(INVALID);
        }
        return entries;
    }

    private String header(CharSequence body) {
        return "v1\t" + StudioReadTools.hash((scope + "\0" + body).getBytes(US_ASCII)) + "\n";
    }
}
