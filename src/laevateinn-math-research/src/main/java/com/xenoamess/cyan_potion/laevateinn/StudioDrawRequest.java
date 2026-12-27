package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.DrawSources;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.DrawProblem;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.Stage;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.Stop;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Receipts identify an already authorized draw. No prompts, tokens or retry authority are stored. */
final class StudioDrawRequest implements ResponseActivity, DrawSources {
    private static final String REQUESTS = "draw-requests", STOPS = "draw-stops";
    private static final String UNKNOWN = "受理情况和终止原因未知";
    private final Path profile;
    private final Consumer<String> output;
    private final boolean codex;
    private final int count;
    private UUID id;
    private String request = "", response = "", thread = "", turn = "";
    private long sequence = -1, persisted = -1;
    private boolean finished, saveFailed, started, accepted;
    private Phase phase = Phase.CONNECTING;
    private List<String> opened, references = List.of();

    StudioDrawRequest(Path profile, Consumer<String> output, boolean codex, int count) {
        this.profile = profile;
        this.output = output;
        this.codex = codex;
        this.count = count;
    }

    void bind(UUID value) {
        if (id != null || finished) throw new IllegalStateException();
        id = Objects.requireNonNull(value);
    }

    @Override public UUID clientRequestId() { return id; }

    @Override public void accept(String text) { output.accept(text); }

    // Keep page evidence separate from the durable request identifiers and the public text stream.
    @Override public synchronized void drawSources(List<String> pages, List<String> cited) {
        if (finished || id == null || opened != null) return;
        opened = publicPages(pages);
        references = publicPages(cited).stream().filter(page -> !opened.contains(page)).toList();
    }

    private static List<String> publicPages(List<String> pages) {
        return pages.stream().flatMap(page -> ResponsesClient.publicPage(page).stream())
                .distinct().limit(128).toList();
    }

    synchronized List<String> searchSources() { return opened == null ? List.of() : opened; }

    synchronized List<String> searchReferences() { return references; }

    @Override public void activity(Phase phase) {
        observe(phase);
        if (output instanceof ResponseActivity listener) listener.activity(phase);
    }

    private synchronized void observe(Phase event) {
        if (finished || id == null) return;
        if (event == Phase.CONNECTING && !started) save();
        // A stall supplies the failure category, not a new processing stage.
        if (codex || event == Phase.HEARTBEAT || event == Phase.STALLED) return;
        // A connected socket, a server ID or a sequence number alone says nothing about admission.
        if (event == Phase.ACCEPTED) accepted = true;
        phase = event;
    }

    @Override public synchronized void receipt(Receipt value) {
        if (finished || codex || id == null || !id.equals(value.clientRequestId())
                || value.sequenceNumber() < sequence
                || !request.isEmpty() && !request.equals(value.requestId())
                || !response.isEmpty() && !response.equals(value.responseId())) return;
        boolean changed = !request.equals(value.requestId()) || !response.equals(value.responseId());
        request = value.requestId();
        response = value.responseId();
        sequence = value.sequenceNumber();
        if (!started || changed || sequence >= persisted + 128) save();
        if (output instanceof ResponseActivity listener) listener.receipt(value);
    }

    synchronized void nativeTurn(String threadId, String turnId) {
        if (finished || !codex || id == null || !thread.isEmpty()
                || !valid(threadId) || !valid(turnId)) return;
        thread = threadId;
        turn = turnId;
        save();
    }

    private static boolean valid(String text) {
        if (text == null || text.length() != 36) return false;
        try {
            return UUID.fromString(text).toString().equalsIgnoreCase(text);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    void finish() { finish(null); }

    synchronized String finish(Stop stop) {
        if (finished) return "";
        finished = true;
        if (!started) return "";
        // A cancelled worker is already interrupted. Let its final local writes finish and
        // restore cancellation before returning to the caller.
        boolean interrupted = Thread.interrupted();
        try {
            if (saveFailed || persisted != sequence) save();
            if (codex || stop == null || (stop.stage() != Stage.SEARCH && stop.stage() != Stage.REVIEW)) return "";
            var end = new Terminal(accepted, phase, stop);
            if (!saveFailed) {
                try {
                    ProfileFiles.write(profile, STOPS, id.toString(), end.encode(id, row()));
                } catch (IOException | RuntimeException unavailable) {
                    saveFailed = true;
                }
            }
            return end.summary(sequence);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    synchronized boolean saveFailed() { return saveFailed; }

    private byte[] row() {
        return String.join("\t", id.toString(), codex ? "CODEX" : "DIRECT", Integer.toString(count),
                request, response, Long.toString(sequence), thread, turn).getBytes(UTF_8);
    }

    private void save() {
        started = true;
        try {
            ProfileFiles.write(profile, REQUESTS, id.toString(), row());
            persisted = sequence;
            saveFailed = false;
        } catch (IOException | RuntimeException unavailable) {
            saveFailed = true; // A diagnostic failure must not discard a valid answer.
        }
    }

    /** Local display only. Require both records and the exact, unchanged eight-column receipt. */
    static String previous(Path profile, UUID id, int count) {
        try {
            byte[] receipt = ProfileFiles.read(profile, REQUESTS, id.toString(), 512).orElseThrow();
            String[] fields = new String(receipt, UTF_8).split("\t", -1);
            if (fields.length != 8 || !fields[0].equals(id.toString()) || !fields[1].equals("DIRECT")
                    || !fields[2].equals(Integer.toString(count)) || !fields[6].isEmpty() || !fields[7].isEmpty()) {
                return UNKNOWN;
            }
            byte[] bytes = ProfileFiles.read(profile, STOPS, id.toString(), 256).orElseThrow();
            String[] info = new String(bytes, UTF_8).split("\t", -1);
            if (info.length != 4) return UNKNOWN;
            String[] codes = info[2].split(":", -1);
            if (codes.length != 4) return UNKNOWN;
            var stop = new Stop(Stage.valueOf(codes[2]), DrawProblem.valueOf(codes[3]));
            var terminal = new Terminal(codes[0].equals("ACCEPTED"), Phase.valueOf(codes[1]), stop);
            if (!MessageDigest.isEqual(bytes, terminal.encode(id, receipt))) return UNKNOWN;
            long sequence = Long.parseLong(fields[5]);
            if (sequence < -1 || !Long.toString(sequence).equals(fields[5])) return UNKNOWN;
            return terminal.summary(sequence);
        } catch (IOException | RuntimeException unavailable) {
            return UNKNOWN;
        }
    }

    private record Terminal(boolean accepted, Phase phase, Stop stop) {
        // The existing v1 profile-record envelope also keeps a renamed copy out of migrations.
        byte[] encode(UUID id, byte[] receipt) {
            String prefix = "v1\t" + id + "\t" + (accepted ? "ACCEPTED" : "UNKNOWN") + ":" + phase
                    + ":" + stop.stage() + ":" + stop.problem() + "\t";
            try {
                var digest = MessageDigest.getInstance("SHA-256");
                digest.update(prefix.getBytes(UTF_8));
                return (prefix + HexFormat.of().formatHex(digest.digest(receipt))).getBytes(UTF_8);
            } catch (NoSuchAlgorithmException impossible) {
                throw new AssertionError(impossible);
            }
        }

        String summary(long sequence) {
            String where = stop.stage() == Stage.REVIEW ? "本机审核" : switch (phase) {
                case CONNECTING -> "连接服务";
                case CONNECTED -> "等待受理";
                case SEARCHING -> "检索网页";
                case SEARCHED -> "完成一次网页检索";
                case GENERATING -> "接收正文";
                case COMPLETED -> "接收完毕";
                default -> "等待检索回复";
            };
            // The saved cursor is the last recorded position, never the offending event's payload.
            String cursor = switch (stop.problem()) {
                case SEQUENCE_MISSING, SEQUENCE_INVALID, SEQUENCE_REPEATED, SEQUENCE_REVERSED, SEQUENCE_GAP ->
                        sequence >= 0 ? "，最后记录的事件序号为 " + sequence : "";
                default -> "";
            };
            return (accepted ? "服务已受理" : "受理情况未知") + "，" + where + "时停止。"
                    + stop.problem().description() + cursor;
        }
    }
}
