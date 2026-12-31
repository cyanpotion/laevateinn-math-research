package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioDeskEntries.Entry;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.ProjectDeskRecords.Kind.ACTIVITY;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Public pilot callbacks for one paper. Never pass prompts, raw tool payloads or reviewer messages here. */
final class StudioDeskActivity implements AutoCloseable {
    private static final String INVALID = "本机研究进度记录损坏或与本篇不符，已保留原件。";
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());
    private static final int HEADER = "v1\t".length() + 64 + 1;
    private final List<Note> notes = new ArrayList<>();
    private ProjectDeskRecords records;
    private ProjectDeskRecords.Current saved;
    private int written;
    private long revision;
    private boolean failed, closed, snapshot;
    private Thread writer;

    private record Note(UUID id, int historySize, int step, Instant at, String text) {
        String row() {
            return id + "\t" + historySize + "\t" + step + "\t" + at + "\t"
                    + Base64.getEncoder().encodeToString(text.getBytes(UTF_8));
        }

        Entry entry() {
            return new Entry("activity:" + id, step, 0, "研究进度 · 第 " + step + " 步", CLOCK.format(at), text, false);
        }

        @Override public String toString() { return "Note[step=" + step + "]"; }
    }

    StudioDeskActivity(Path profile, Path collection, String paperId) {
        try {
            records = new ProjectDeskRecords(profile, collection, paperId, ACTIVITY);
            saved = records.read();
            if (saved.bytes() != null) notes.addAll(decode(saved));
            written = notes.size();
            revision = written;
        } catch (IOException | OutOfMemoryError inaccessible) {
            saved = null;
            failed = true;
        }
    }

    synchronized long revision() { return revision; }
    synchronized boolean failed() { return failed; }

    synchronized Map<String, Instant> times() {
        return notes.stream().collect(Collectors.toUnmodifiableMap(note -> "activity:" + note.id, Note::at));
    }

    synchronized void add(int historySize, int step, String text) {
        if (closed || historySize < 0 || step < 0 || step > 7) return;
        Instant at = Instant.now();
        String visible = publicText(text);
        if (visible.isEmpty()) return;
        notes.add(new Note(UUID.randomUUID(), historySize, step, at, visible));
        revision++;
        if (!failed && writer == null) writer = Thread.startVirtualThread(this::flush);
    }

    private static String publicText(String text) {
        if (text == null || text.isBlank() || !UTF_8.newEncoder().canEncode(text)) return "";
        try {
            OutboundMaterial.check(text, true);
            return ResponsesClient.publicProgress(text).orElse("");
        } catch (IOException privateText) {
            return "";
        }
    }

    List<Entry> merge(List<Entry> entries) {
        List<Note> ordered;
        synchronized (this) {
            if (notes.isEmpty()) return entries;
            ordered = new ArrayList<>(notes);
        }
        ordered.sort(Comparator.comparingInt(Note::historySize).thenComparing(Note::at));
        var result = new ArrayList<Entry>(entries.size() + ordered.size());
        int index = 0, next = 0;
        for (Entry entry : entries) {
            String id = entry.id();
            if (!entry.player() && id.startsWith("activity:")) continue;
            int before = -1;
            if (entry.player()) {
                before = next++;
            } else if (id.startsWith("event:") || id.startsWith("reply:")) {
                // A reply and its event share an index. An instruction consumes one event by itself.
                before = Integer.parseInt(id.substring(6));
                if (id.startsWith("event:")) next = before + 1;
            } else if (id.equals("shelf") || id.equals("live") || id.equals("reference-choice")) {
                before = Integer.MAX_VALUE;
            }
            while (index < ordered.size() && ordered.get(index).historySize <= before) {
                result.add(ordered.get(index++).entry());
            }
            if (!entry.player() && id.equals("live") && !result.isEmpty()) {
                Entry last = result.getLast();
                if (last.id().startsWith("activity:") && last.step() == entry.step()
                        && last.text().equals(entry.text())) continue;
            }
            result.add(entry);
        }
        while (index < ordered.size()) result.add(ordered.get(index++).entry());
        return List.copyOf(result);
    }

    // Coalesce bursts on a single writer. Adding or rendering notes never waits for the file lock.
    private void flush() {
        try {
            while (true) {
                List<Note> batch;
                synchronized (this) {
                    while (snapshot) wait();
                    if (written == notes.size()) return;
                    if (!closed) wait(150);
                    batch = List.copyOf(notes.subList(written, notes.size()));
                }
                var extra = new StringBuilder();
                for (Note note : batch) extra.append(note.row()).append('\n');
                records.update((destination, current) -> {
                    byte[] previous = current.bytes();
                    // Preserve concurrent additions. Only revalidate the full log if another window changed it.
                    if (!current.source().equals(saved.source()) || !Arrays.equals(previous, saved.bytes())) {
                        if (previous == null || saved.source().project() && !current.source().project()) {
                            throw new IOException(INVALID);
                        }
                        decode(current);
                    }
                    String body = previous == null ? "" : new String(previous, HEADER, previous.length - HEADER, US_ASCII);
                    body += extra;
                    byte[] next = (destination.header(body) + body).getBytes(US_ASCII);
                    saved = new ProjectDeskRecords.Current(destination, next);
                    return next;
                });
                written += batch.size();
            }
        } catch (IOException | InterruptedException | RuntimeException | OutOfMemoryError inaccessible) {
            synchronized (this) {
                failed = true;
                revision++;
            }
        } finally {
            synchronized (this) {
                writer = null;
                notifyAll();
                if (!failed && written < notes.size()) writer = Thread.startVirtualThread(this::flush);
            }
        }
    }

    @FunctionalInterface
    interface Reader { void read() throws IOException; }

    /** Flush received progress. New UI callbacks may still append while we read the saved project. */
    void readSaved(Reader action) throws IOException, InterruptedException {
        synchronized (this) {
            notifyAll();
            while (writer != null || snapshot) wait();
            if (failed || written != notes.size()) throw new IOException(INVALID);
            snapshot = true;
        }
        try {
            action.read();
        } finally {
            synchronized (this) {
                snapshot = false;
                notifyAll();
            }
        }
    }

    @Override public synchronized void close() {
        closed = true;
        notifyAll();
        boolean interrupted = false;
        while (writer != null) {
            try {
                wait();
            } catch (InterruptedException stop) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    static byte[] rebind(ProjectDeskRecords.Target target, ProjectDeskRecords.Current original) throws IOException {
        decode(original);
        byte[] bytes = original.bytes();
        String body = new String(bytes, HEADER, bytes.length - HEADER, US_ASCII);
        return (target.header(body) + body).getBytes(US_ASCII);
    }

    private static List<Note> decode(ProjectDeskRecords.Current current) throws IOException {
        String data = new String(current.bytes(), US_ASCII);
        if (data.length() <= HEADER || !data.endsWith("\n")
                || !data.startsWith(current.source().header(data.substring(HEADER)))) {
            throw new IOException(INVALID);
        }
        var parsed = new ArrayList<Note>();
        var ids = new HashSet<UUID>();
        int start = HEADER;
        try {
            while (start < data.length()) {
                int end = data.indexOf('\n', start);
                String row = data.substring(start, end);
                String[] fields = row.split("\t", 6);
                if (fields.length != 5) throw new IOException(INVALID);
                var note = new Note(UUID.fromString(fields[0]), Integer.parseInt(fields[1]),
                        Integer.parseInt(fields[2]), Instant.parse(fields[3]),
                        new String(Base64.getDecoder().decode(fields[4]), UTF_8));
                if (!ids.add(note.id) || note.historySize < 0 || note.step < 0 || note.step > 7
                        || !StudioDeskTimes.displayable(note.at) || note.text.isEmpty()
                        || !note.text.equals(publicText(note.text)) || !row.equals(note.row())) {
                    throw new IOException(INVALID);
                }
                parsed.add(note);
                start = end + 1;
            }
        } catch (IllegalArgumentException | DateTimeException malformed) {
            throw new IOException(INVALID);
        }
        return parsed;
    }
}
