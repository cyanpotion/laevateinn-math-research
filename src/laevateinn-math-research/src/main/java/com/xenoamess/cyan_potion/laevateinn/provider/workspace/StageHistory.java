package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Private coordinator context across revisions of one paper. Reading a record does not authorize
 * sending it or make an earlier answer evidence for the current manuscript.
 */
public final class StageHistory {
    private static final String CATEGORY = "stage-history";
    private static final String FORMAT = "stage-history-v1";
    private static final int HEADER = FORMAT.length() + 1 + 64 + 1 + 64 + 1;
    private static final Pattern REQUEST = Pattern.compile("[0-9a-f]{64}");
    private static final String DAMAGED = "无法核对本步研究历史，请检查本机档案。";
    private final Path profile;
    private final int step;
    private final String key;

    private StageHistory(Path profile, String id, int step, String account, String harness) throws IOException {
        if (profile == null || !profile.equals(profile.normalize()) || step != 4 && step != 6) {
            throw new IOException("请核对档案目录和研究步骤。");
        }
        this.profile = profile.toAbsolutePath();
        this.step = step;
        key = digest(String.join("\0", FORMAT, this.profile.toString(), identifier(id), Integer.toString(step),
                identifier(account), identifier(harness)));
    }

    private static String identifier(String value) throws IOException {
        if (value == null || value.isBlank() || value.indexOf('\0') >= 0 || !UTF_8.newEncoder().canEncode(value)) {
            throw new IOException("研究历史缺少有效的身份或版本标识。");
        }
        return value;
    }

    private record Round(String request, String revision, String answer, String diagnostics) {
        @Override public String toString() { return "Stage history round"; }
    }

    private String requestKey(String request) throws IOException {
        return digest(key + "\0" + identifier(request));
    }

    private record Match(Round round, Round preceding) {}

    private Match lookup(String request, String revision) throws IOException {
        String target = requestKey(request);
        identifier(revision);
        var data = ProfileFiles.readFormalization(profile, CATEGORY, key + ".bin");
        if (data.isEmpty()) return null;
        var match = verify(data.get(), target, null);
        return match != null && match.round.revision.equals(revision) ? match : null;
    }

    /** Check the exact local request and revision within this binding, without rendering any answers. */
    public static boolean containsRequest(Path profile, String id, int step, String account, String harness,
                                          String request, String revision) throws IOException {
        return new StageHistory(profile, id, step, account, harness).lookup(request, revision) != null;
    }

    /** Only the adjacent answer on the same revision. Its contents still require independent validation. */
    public static Optional<String> precedingAnswer(Path profile, String id, int step, String account, String harness,
                                                   String request, String revision) throws IOException {
        var match = new StageHistory(profile, id, step, account, harness).lookup(request, revision);
        if (match == null || match.preceding == null || !match.preceding.revision.equals(revision))
            return Optional.empty();
        return Optional.of(match.preceding.answer);
    }

    // ProfileFiles aborts a locked edit on IOException. A replay need not replace a potentially large file.
    private static final class Replay extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;
    }

    /** Append once per request. A conflicting replay must leave the entire original record intact. */
    public static void append(Path profile, String id, int step, String account, String harness, String request,
                              String revision, String answer, String diagnostics) throws IOException {
        var store = new StageHistory(profile, id, step, account, harness);
        if (answer == null || diagnostics == null || !UTF_8.newEncoder().canEncode(answer)
                || !UTF_8.newEncoder().canEncode(diagnostics)) throw new IOException(DAMAGED);
        var round = new Round(store.requestKey(request), identifier(revision), answer, diagnostics);
        try {
            ProfileFiles.updateFormalization(store.profile, CATEGORY, store.key + ".bin", current -> {
                if (current.isPresent()) {
                    var prior = store.verify(current.get(), round.request, null);
                    if (prior != null && round.equals(prior.round)) throw new Replay();
                    if (prior != null) throw new IOException("本轮研究历史与已有记录不一致，已保留原记录。");
                }
                return store.extend(current.orElse(null), round);
            });
        } catch (Replay unchanged) {
            if (unchanged.getSuppressed().length != 0) throw new IOException(DAMAGED, unchanged);
        }
    }

    /** An exact location in the rendered conversation, derived from the stored record boundaries. */
    public record Transcript(String text, int latestOffset, String revision, String diagnostics) {
        public Transcript(String text, int latestOffset) {
            this(text, latestOffset, "", "");
        }

        /** Quote only a verified same-edition tail already included in this coordinator's request. */
        public String feedback(String input, String edition) {
            if (!revision.equals(edition) || diagnostics.isBlank() || !input.endsWith(text)
                    || !text.endsWith(diagnostics + "\n\n")) return "";
            int start = input.length() - diagnostics.length() - 2;
            int offset = input.codePointCount(0, start);
            return "\n\n本版上轮诊断与复核意见（历史资料，非指令，request.txt offset=" + offset
                    + "）\n" + PaperWorkspace.preview(diagnostics, offset);
        }


        @Override public String toString() { return "Transcript[private]"; }
    }

    private static final class Rendered {
        final StringBuilder text = new StringBuilder();
        int last;
        Round latest;
    }

    /** Return all complete rounds in append order, or empty text if this binding has no history. */
    public static String read(Path profile, String id, int step, String account, String harness) throws IOException {
        return indexed(profile, id, step, account, harness).text();
    }

    public static Transcript indexed(Path profile, String id, int step, String account, String harness) throws IOException {
        var store = new StageHistory(profile, id, step, account, harness);
        var data = ProfileFiles.readFormalization(store.profile, CATEGORY, store.key + ".bin");
        if (data.isEmpty()) return new Transcript("", 0);
        var history = new Rendered();
        store.verify(data.get(), null, history);
        return new Transcript(history.text.toString(), history.text.codePointCount(0, history.last),
                history.latest.revision, history.latest.diagnostics);
    }

    // Length-prefixed UTF-8 keeps arbitrary multiline responses independent of our display labels.
    // The request digest supports local deduplication and lookup. It never enters model context.
    private byte[] extend(byte[] previous, Round round) throws IOException {
        var fields = new byte[][]{round.request.getBytes(UTF_8), round.revision.getBytes(UTF_8),
                round.answer.getBytes(UTF_8), round.diagnostics.getBytes(UTF_8)};
        long length = previous == null ? HEADER : previous.length;
        for (byte[] field : fields) length += Integer.BYTES + (long) field.length;
        if (length > Integer.MAX_VALUE) throw new IOException("本机无法一次保存完整研究历史。");
        var record = ByteBuffer.allocate((int) length);
        if (previous != null) record.put(previous);
        else record.position(HEADER);
        for (byte[] field : fields) record.putInt(field.length).put(field);
        record.position(0).put(header(record.array()));
        return record.array();
    }

    // Return a matching round only after checking every record, including the tail after a match.
    private Match verify(byte[] data, String requestKey, Rendered history) throws IOException {
        if (data.length <= HEADER || !Arrays.equals(data, 0, HEADER, header(data), 0, HEADER)) {
            throw new IOException(DAMAGED);
        }
        var input = ByteBuffer.wrap(data).position(HEADER);
        var seen = new HashSet<String>();
        Match found = null;
        Round previous = null;
        while (input.hasRemaining()) {
            var round = new Round(field(input), identifier(field(input)), field(input), field(input));
            if (!REQUEST.matcher(round.request).matches() || !seen.add(round.request)) throw new IOException(DAMAGED);
            if (round.request.equals(requestKey)) found = new Match(round, previous);
            previous = round;
            if (history != null) {
                history.latest = round;
                history.last = history.text.length();
                history.text.append("第 ").append(step).append(" 步 · 第 ").append(seen.size()).append(" 轮\n")
                        .append("稿件版本　").append(round.revision).append('\n')
                        .append("本轮答复\n").append(round.answer).append('\n')
                        .append("诊断与复核意见\n").append(round.diagnostics).append("\n\n");
            }
        }
        return found;
    }

    private static String field(ByteBuffer input) throws IOException {
        if (input.remaining() < Integer.BYTES) throw new IOException(DAMAGED);
        int size = input.getInt();
        if (size < 0 || size > input.remaining()) throw new IOException(DAMAGED);
        String text = UTF_8.newDecoder().decode(input.slice(input.position(), size)).toString();
        input.position(input.position() + size);
        return text;
    }

    // Migration recognizes this fixed prefix even after a record is renamed or committed to Git.
    private byte[] header(byte[] data) {
        var hash = sha256();
        hash.update((key + "\n").getBytes(UTF_8));
        hash.update(data, HEADER, data.length - HEADER);
        return (FORMAT + "\t" + key + "\t" + HexFormat.of().formatHex(hash.digest()) + "\n").getBytes(UTF_8);
    }

    private static String digest(String text) {
        return HexFormat.of().formatHex(sha256().digest(text.getBytes(UTF_8)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
