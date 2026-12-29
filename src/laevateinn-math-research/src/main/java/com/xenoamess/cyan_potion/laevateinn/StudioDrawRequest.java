package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Diagnostic;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.DrawDiagnostics;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Receipts identify an already authorized draw. No prompts, tokens or retry authority are stored. */
final class StudioDrawRequest implements ResponseActivity, DrawDiagnostics {
    private static final String REQUESTS = "draw-requests", STOPS = "draw-stops";
    private static final String UNKNOWN = "受理情况和终止原因未知";
    private final Path profile;
    private final Consumer<String> output;
    private final boolean codex;
    private final int count;
    private final BooleanSupplier authorized;
    private Consumer<DrawUsage> meter;
    private UUID id;
    private String request = "", response = "", thread = "", turn = "";
    private long sequence = -1, persisted = -1;
    private boolean finished, saveFailed, started, accepted;
    private boolean retrying;
    private final List<Receipt> prior = new ArrayList<>();
    private int archived;
    private Phase phase = Phase.CONNECTING;
    private End end;
    private List<String> opened, references = List.of();

    StudioDrawRequest(Path profile, Consumer<String> output, boolean codex, int count) {
        this(profile, output, codex, count, () -> false);
    }

    StudioDrawRequest(Path profile, Consumer<String> output, boolean codex, int count, BooleanSupplier authorized) {
        this.profile = profile;
        this.output = output;
        this.codex = codex;
        this.count = count;
        this.authorized = Objects.requireNonNull(authorized);
    }

    void bind(UUID value) { bind(value, null); }

    synchronized void bind(UUID value, Consumer<DrawUsage> meter) {
        if (id != null || finished) throw new IllegalStateException();
        id = Objects.requireNonNull(value);
        this.meter = meter;
    }

    @Override public synchronized UUID clientRequestId() { return id; }

    @Override public void beforeDrawReconnect() throws IOException, InterruptedException {
        checkDirect();
        boolean valid;
        try {
            valid = authorized.getAsBoolean();
        } catch (RuntimeException unavailable) {
            valid = false;
        }
        checkDirect();
        if (!valid) throw new IOException("抽卡授权已变化或无法核对，已停止重连。");
    }

    private synchronized void checkDirect() throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (codex || id == null || finished) throw new IOException("当前请求不能重连。");
    }

    @Override public void accept(String text) { output.accept(text); }

    @Override public synchronized void searchQuery(String text) {
        if (active() && output instanceof ResponseActivity listener) listener.searchQuery(text);
    }

    @Override public synchronized void openedPage(String url) {
        if (active() && output instanceof ResponseActivity listener) listener.openedPage(url);
    }

    @Override public synchronized void drawCommentary(String text) {
        if (active() && output instanceof ResponseActivity listener) listener.drawCommentary(text);
    }

    @Override public synchronized void drawSummary(String text) {
        if (active() && output instanceof ResponseActivity listener) listener.drawSummary(text);
    }

    // One reservation can span several transport attempts. Only its terminal count is local usage.
    @Override public synchronized void drawUsage(DrawUsage usage) {
        if (!active() || meter == null) return;
        var once = meter;
        meter = null;
        once.accept(usage);
    }

    private boolean active() { return !finished && id != null && !retrying; }

    // Keep page evidence separate from the durable request identifiers and the public text stream.
    @Override public synchronized void drawSources(List<String> pages, List<String> cited) {
        if (finished || id == null || opened != null) return;
        opened = publicPages(pages);
        var seen = new HashSet<>(opened);
        references = publicPages(cited).stream().filter(page -> !seen.contains(page)).toList();
    }

    private static List<String> publicPages(List<String> pages) {
        return pages.stream().flatMap(page -> ResponsesClient.publicPage(page).stream())
                .distinct().toList();
    }

    synchronized List<String> searchSources() { return opened == null ? List.of() : opened; }

    synchronized List<String> searchReferences() { return references; }

    /** The initial POST and a retry cancelled during backoff do not count as reconnects. */
    synchronized int reconnects() { return prior.size(); }

    @Override public void activity(Phase phase) {
        observe(phase);
        if (output instanceof ResponseActivity listener) listener.activity(phase);
    }

    private synchronized void observe(Phase event) {
        if (finished || id == null) return;
        if (event == Phase.CONNECTING && !started) save();
        // A stall supplies the failure category, not a new processing stage.
        if (codex || event == Phase.HEARTBEAT || event == Phase.STALLED) return;
        if (event == Phase.RETRYING) {
            retrying = started;
            return;
        }
        // A connected socket, a server ID or a sequence number alone says nothing about admission.
        if (event == Phase.ACCEPTED) accepted = true;
        phase = event;
    }

    @Override public synchronized void receipt(Receipt value) {
        if (finished || codex || id == null || !id.equals(value.clientRequestId())) return;
        // RETRYING precedes backoff and renewed authorization. Only the next POST's
        // empty receipt can retire the old server identifiers and restart the cursor.
        if (retrying) {
            if (value.sequenceNumber() != -1 || !value.requestId().isEmpty() || !value.responseId().isEmpty()) return;
            prior.add(new Receipt(id, request, response, sequence));
            archive();
            retrying = false;
            accepted = false;
            end = null;
            phase = Phase.CONNECTING;
            opened = null;
            references = List.of();
            request = response = "";
            sequence = persisted = -1;
            save();
        }
        if (value.sequenceNumber() < sequence
                || !request.isEmpty() && !request.equals(value.requestId())
                || !response.isEmpty() && !response.equals(value.responseId())) return;
        if (request.isEmpty() || response.isEmpty()) {
            for (var old : prior) {
                if (!value.requestId().isEmpty() && old.requestId().equals(value.requestId())
                        || !value.responseId().isEmpty() && old.responseId().equals(value.responseId())) return;
            }
        }
        boolean changed = !request.equals(value.requestId()) || !response.equals(value.responseId());
        request = value.requestId();
        response = value.responseId();
        sequence = value.sequenceNumber();
        if (!started || changed || sequence >= persisted + 128) save();
        if (output instanceof ResponseActivity listener) listener.receipt(value);
    }

    @Override public synchronized void drawInterrupted(Diagnostic diagnostic) {
        if (finished || codex || !started || end != null) return;
        end = switch (diagnostic) {
            case RESET_AFTER_COMPLETION, INTERRUPTED_AFTER_COMPLETION -> End.COMPLETED;
            case RESET_AFTER_DONE, INTERRUPTED_AFTER_DONE -> End.COMPLETED_DONE;
            case RESET_DONE_ONLY, INTERRUPTED_DONE_ONLY -> End.DONE_ONLY;
            case STREAM_EOF_TIMEOUT -> End.EOF_TIMEOUT;
            case TRUNCATED_EVENT -> End.TRUNCATED_EVENT;
            case TRAILING_EVENT -> End.TRAILING_EVENT;
            default -> null;
        };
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
        meter = null;
        if (!started) return "";
        // A cancelled worker is already interrupted. Let its final local writes finish and
        // restore cancellation before returning to the caller.
        boolean interrupted = Thread.interrupted();
        try {
            archive();
            if (saveFailed || persisted != sequence) save();
            if (codex || stop == null || (stop.stage() != Stage.SEARCH && stop.stage() != Stage.REVIEW)) return "";
            var terminal = new Terminal(accepted, phase, stop, end, reconnects());
            if (!saveFailed) {
                try {
                    ProfileFiles.write(profile, STOPS, id.toString(), terminal.encode(id, row()));
                } catch (IOException | RuntimeException unavailable) {
                    saveFailed = true;
                }
            }
            return terminal.summary(sequence);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    synchronized boolean saveFailed() { return saveFailed || archived < prior.size(); }

    private byte[] row() {
        return row(request, response, sequence);
    }

    private byte[] row(String request, String response, long sequence) {
        return String.join("\t", id.toString(), codex ? "CODEX" : "DIRECT", Integer.toString(count),
                request, response, Long.toString(sequence), thread, turn).getBytes(UTF_8);
    }

    // Keep the original eight columns and excluded profile category, including for renamed copies.
    // The unnumbered record always tracks the latest POST, even if an earlier snapshot failed.
    private void archive() {
        while (archived < prior.size()) {
            var old = prior.get(archived);
            try {
                ProfileFiles.write(profile, REQUESTS, id + ".http-" + (archived + 1),
                        row(old.requestId(), old.responseId(), old.sequenceNumber()));
                archived++;
            } catch (IOException | RuntimeException unavailable) {
                return; // Retry just the local write on the next rotation or finish.
            }
        }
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
            int length = codes.length;
            int reconnects = 0;
            if (length > 4 && codes[length - 1].startsWith("RETRIES_")) {
                reconnects = Integer.parseInt(codes[length - 1].substring("RETRIES_".length()));
                if (reconnects <= 0) return UNKNOWN;
                length--;
            }
            if (length != 4 && length != 5) return UNKNOWN;
            var stop = new Stop(Stage.valueOf(codes[2]), DrawProblem.valueOf(codes[3]));
            var terminal = new Terminal(codes[0].equals("ACCEPTED"), Phase.valueOf(codes[1]), stop,
                    length == 5 ? End.valueOf(codes[4]) : null, reconnects);
            if (!MessageDigest.isEqual(bytes, terminal.encode(id, receipt))) return UNKNOWN;
            long sequence = Long.parseLong(fields[5]);
            if (sequence < -1 || !Long.toString(sequence).equals(fields[5])) return UNKNOWN;
            return (reconnects == 0 ? "" : "同一轮已重连 " + reconnects + " 次。") + terminal.summary(sequence);
        } catch (IOException | RuntimeException unavailable) {
            return UNKNOWN;
        }
    }

    private enum End {
        COMPLETED, COMPLETED_DONE, DONE_ONLY, EOF_TIMEOUT, TRUNCATED_EVENT, TRAILING_EVENT;

        boolean matches(DrawProblem problem) {
            return switch (this) {
                case COMPLETED, COMPLETED_DONE, DONE_ONLY -> switch (problem) {
                    case SOCKET_RESET, SOCKET_CLOSED, SOCKET_INTERRUPTED, TRUNCATED_BODY, INTERRUPTED_STREAM, TIMEOUT -> true;
                    default -> false;
                };
                case EOF_TIMEOUT -> problem == DrawProblem.TIMEOUT;
                case TRUNCATED_EVENT, TRAILING_EVENT -> problem == DrawProblem.MISSING_COMPLETION;
            };
        }
    }

    private record Terminal(boolean accepted, Phase phase, Stop stop, End end, int reconnects) {
        Terminal {
            // A cancellation or changed grant can supersede a concurrent transport failure.
            if (end != null && (stop.stage() != Stage.SEARCH || !end.matches(stop.problem()))) end = null;
        }

        // The existing v1 profile-record envelope also keeps a renamed copy out of migrations.
        byte[] encode(UUID id, byte[] receipt) {
            String prefix = "v1\t" + id + "\t" + (accepted ? "ACCEPTED" : "UNKNOWN") + ":" + phase
                    + ":" + stop.stage() + ":" + stop.problem() + (end == null ? "" : ":" + end)
                    + (reconnects == 0 ? "" : ":RETRIES_" + reconnects) + "\t";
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
            String reason = switch (end) {
                case COMPLETED -> "已收到完成事件，随后" + stop.problem().description();
                case COMPLETED_DONE -> "已收到完成事件和结束标记，随后" + stop.problem().description();
                case DONE_ONLY -> "仅收到结束标记，未收到完成事件，随后" + stop.problem().description();
                case EOF_TIMEOUT -> "已收到流末标记，等待传输结束超时";
                case TRUNCATED_EVENT -> "检索回复在事件中途结束，未收到完成事件";
                case TRAILING_EVENT -> "已收到完成事件，但后续事件残缺";
                case null -> stop.problem().description();
            };
            // The saved cursor is the last recorded position, never the offending event's payload.
            String cursor = switch (stop.problem()) {
                case SEQUENCE_MISSING, SEQUENCE_INVALID, SEQUENCE_REPEATED, SEQUENCE_REVERSED, SEQUENCE_GAP,
                        SOCKET_RESET, SOCKET_CLOSED, SOCKET_INTERRUPTED, TRUNCATED_BODY, INTERRUPTED_STREAM,
                        TIMEOUT, MISSING_COMPLETION ->
                        stop.stage() == Stage.SEARCH && sequence >= 0 ? "，最后记录的事件序号为 " + sequence : "";
                default -> "";
            };
            String admission = accepted ? "服务已受理" : "受理情况未知";
            if (reconnects > 0) admission = accepted ? "服务已受理最后一次请求" : "最后一次请求的受理情况未知";
            return admission + "，" + where + "时停止。" + reason + cursor;
        }
    }
}
