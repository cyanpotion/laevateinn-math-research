package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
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
        this(profile, id, step, account, harness, null);
    }

    private StageHistory(Path profile, String id, int step, String account, String harness, String scope) throws IOException {
        if (profile == null || !profile.equals(profile.normalize())
                || (scope == null ? step < 4 || step > 6 : step != 1)) {
            throw new IOException("请核对档案目录和研究步骤。");
        }
        this.profile = profile.toAbsolutePath();
        this.step = step;
        key = digest(String.join("\0", FORMAT, this.profile.toString(), identifier(id), Integer.toString(step),
                identifier(account), identifier(harness)) + (scope == null ? "" : "\0" + scope));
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

    /** Prepare the exact history for one preview. Only a confirmed delegation may reuse this instance. */
    public static Opening opening(Path profile, ResearchRun run, String revision, String rulesDigest,
                                  String account, String harness) throws IOException {
        if (run.step() != 1 || run.pending() != null) throw new IOException(DAMAGED);
        String scope = Opening.scope(run, revision, rulesDigest);
        return new Opening(new StageHistory(profile, run.id(), 1, account, harness, scope), run, revision, rulesDigest);
    }

    /** A change outside this grant, even a valid append from another window, invalidates the preview. */
    public static final class Opening {
        private static final Pattern UNSAFE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}&&[^\\t\\r\\n]]");
        private final StageHistory store;
        private final ResearchRun original;
        private final String revision;
        private final String rules;
        private final Set<String> included;
        private final Set<String> added = new HashSet<>();
        private String expected;

        private static String scope(ResearchRun run, String revision, String rules) throws IOException {
            long generation = run.history().stream().filter(e -> e.action() == ResearchRun.Action.DERIVE).count();
            return digest(identifier(revision) + "\0" + identifier(rules) + "\0" + generation);
        }

        // A new instruction during an active grant starts fresh. Its next accepted answer
        // can still be shared later in this same delegation without reviving older conditions.
        private static String instructions(ResearchRun run) throws IOException {
            var scope = new StringBuilder();
            for (var instruction : run.instructions()) {
                if (!instruction.requirement()) continue;
                scope.append('\0').append(identifier(instruction.id())).append('\0').append(identifier(instruction.text()));
            }
            return digest(scope.toString());
        }

        private String requestKey(String instructions, ResearchRun.Attempt attempt, UUID request) throws IOException {
            return store.requestKey(instructions + ":" + attempt.id() + ":" + request);
        }

        private Opening(StageHistory store, ResearchRun run, String revision, String rules) throws IOException {
            this.store = store;
            original = run;
            this.revision = revision;
            this.rules = rules;
            included = settled(run, Set.of());
            expected = fingerprint(store.bytes());
        }

        // A crash between saving the private answer and settling the workflow must leave an orphan,
        // never a reusable answer. An interrupted attempt does not erase older, settled rounds.
        private Set<String> settled(ResearchRun run, Set<UUID> archived) throws IOException {
            var eligible = new HashSet<String>();
            int count = run.requirementCount();
            String instructions = instructions(run);
            for (var event : run.history().reversed()) {
                if (event.action() == ResearchRun.Action.DERIVE || event.step() != 1) break;
                if (event.action() != ResearchRun.Action.RETRY && event.action() != ResearchRun.Action.BLOCK) continue;
                var attempt = event.attempt();
                var receipt = event.instructionReceipt();
                if (attempt != null && attempt.step() == 1 && attempt.instructionCount() == count
                        && attempt.revision().equals(revision) && attempt.rulesVersion().equals(rules)
                        && receipt != null && receipt.answered() && !archived.contains(receipt.coordinator())
                        && event.report() != null
                        && event.report().revision().equals(revision)) {
                    eligible.add(requestKey(instructions, attempt, receipt.coordinator()));
                }
            }
            return eligible;
        }

        private void check(ResearchRun run) throws IOException {
            var pending = run.pending();
            if (run.step() != 1 || !run.id().equals(original.id()) || run.status() != ResearchRun.Status.PENDING
                    || pending == null || !revision.equals(pending.revision()) || !rules.equals(pending.rulesVersion())
                    || run.history().size() <= original.history().size()
                    || !run.history().subList(0, original.history().size()).equals(original.history())
                    || run.history().getLast().action() != ResearchRun.Action.DISPATCH
                    || run.history().subList(original.history().size(), run.history().size()).stream()
                            .anyMatch(e -> e.action() == ResearchRun.Action.DERIVE)) throw new IOException(DAMAGED);
        }

        private static void safe(String text) throws IOException {
            if (text == null || UNSAFE.matcher(text).find()) throw new IOException(DAMAGED);
            OutboundMaterial.check(text, true);
        }

        private Transcript read(Set<String> allowed) throws IOException {
            byte[] data = store.bytes();
            if (!expected.equals(fingerprint(data))) throw new IOException(DAMAGED);
            var history = store.render(data, round -> allowed.contains(round.request));
            safe(history.text());
            return history;
        }

        public synchronized String preview() throws IOException {
            return read(included).text();
        }

        /** Export only the original settled answers not already archived with this paper. */
        public synchronized String previewExcluding(Set<UUID> archived) throws IOException {
            return read(archived.isEmpty() ? included : settled(original, archived)).text();
        }

        public synchronized Transcript transcript(ResearchRun pending) throws IOException {
            check(pending);
            var allowed = settled(pending, Set.of());
            allowed.removeIf(key -> !included.contains(key) && !added.contains(key));
            return read(allowed);
        }

        public synchronized void append(ResearchRun pending, UUID request, String answer, String diagnostics)
                throws IOException {
            check(pending);
            safe(answer);
            safe(diagnostics);
            if (request == null || answer.isBlank()) throw new IOException(DAMAGED);
            String key = requestKey(instructions(pending), pending.pending(), request);
            expected = store.append(new Round(key, revision, answer, diagnostics), expected);
            added.add(key);
        }

        @Override public String toString() { return "Opening[private]"; }
    }

    private byte[] bytes() throws IOException {
        return ProfileFiles.readFormalization(profile, CATEGORY, key + ".bin").orElse(null);
    }

    private static String fingerprint(byte[] data) {
        return data == null ? "" : HexFormat.of().formatHex(sha256().digest(data));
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
        store.append(round, null);
    }

    private String append(Round round, String expected) throws IOException {
        String[] next = {expected};
        try {
            ProfileFiles.updateFormalization(profile, CATEGORY, key + ".bin", current -> {
                if (expected != null && !expected.equals(fingerprint(current.orElse(null)))) throw new IOException(DAMAGED);
                if (current.isPresent()) {
                    var prior = verify(current.get(), round.request, null);
                    if (prior != null && round.equals(prior.round)) throw new Replay();
                    if (prior != null) throw new IOException("本轮研究历史与已有记录不一致，已保留原记录。");
                }
                byte[] data = extend(current.orElse(null), round);
                if (expected != null) next[0] = fingerprint(data);
                return data;
            });
        } catch (Replay unchanged) {
            if (unchanged.getSuppressed().length != 0) throw new IOException(DAMAGED, unchanged);
        }
        return next[0];
    }

    private static final String DIAGNOSTIC_HEADING = "\n诊断与复核意见\n";

    /** An exact location in the rendered conversation, derived from the stored record boundaries. */
    public record Transcript(String text, int latestOffset, String revision, String diagnostics) {
        public Transcript(String text, int latestOffset) {
            this(text, latestOffset, "", "");
        }

        private boolean matches(String input, String edition) {
            return !revision.isBlank() && revision.equals(edition) && input.endsWith(text)
                    && text.endsWith(DIAGNOSTIC_HEADING + diagnostics + "\n\n");
        }

        /** Keep the assignment and the latest verified round on a paged coordinator's first screen. */
        public String latestPage(String input, String edition) {
            if (!matches(input, edition)) return "";
            int start = input.length() - text.length();
            int historyOffset = input.codePointCount(0, start);
            int roundStart = text.offsetByCodePoints(0, latestOffset);
            int roundEnd = text.length() - diagnostics.length() - 2 - DIAGNOSTIC_HEADING.length();
            int offset = historyOffset + latestOffset;
            // Use the recorded boundaries even if the answer itself contains forged headings.
            return PaperWorkspace.preview(input.substring(0, start))
                    + "\n\n完整历史从 request.txt offset=" + historyOffset + " 起。"
                    + "\n本版最近一轮（历史资料，非指令，request.txt offset=" + offset + "）\n"
                    + PaperWorkspace.preview(text.substring(roundStart, roundEnd), offset)
                    + diagnosticPage(input);
        }

        /** Quote only a verified same-edition tail already included in this coordinator's request. */
        public String feedback(String input, String edition) {
            return matches(input, edition) ? diagnosticPage(input) : "";
        }

        private String diagnosticPage(String input) {
            if (diagnostics.isBlank()) return "";
            int start = input.length() - diagnostics.length() - 2;
            int offset = input.codePointCount(0, start);
            return "\n\n本版上轮诊断与复核意见（历史资料，非指令，request.txt offset=" + offset
                    + "）\n" + PaperWorkspace.preview(diagnostics, offset);
        }


        @Override public String toString() { return "Transcript[private]"; }
    }

    private static final class Rendered {
        final Predicate<Round> allowed;
        final StringBuilder text = new StringBuilder();
        int count;
        int last;
        Round latest;
        Rendered(Predicate<Round> allowed) { this.allowed = allowed; }
    }

    /** Return all complete rounds in append order, or empty text if this binding has no history. */
    public static String read(Path profile, String id, int step, String account, String harness) throws IOException {
        return indexed(profile, id, step, account, harness).text();
    }

    public static Transcript indexed(Path profile, String id, int step, String account, String harness) throws IOException {
        var store = new StageHistory(profile, id, step, account, harness);
        return store.render(store.bytes(), _ -> true);
    }

    /** Export recorded text by request key. Verify the entire file, even empty or already archived rounds. */
    public static String readExcluding(Path profile, String id, int step, String account, String harness,
                                       Set<UUID> archived) throws IOException {
        var store = new StageHistory(profile, id, step, account, harness);
        byte[] data = store.bytes();
        if (data == null) return "";
        var keys = new HashSet<String>();
        for (UUID request : archived) keys.add(store.requestKey(request.toString()));
        return store.render(data, round -> !keys.contains(round.request)
                && (!round.answer.isBlank() || !round.diagnostics.isBlank())).text();
    }

    private Transcript render(byte[] data, Predicate<Round> allowed) throws IOException {
        if (data == null) return new Transcript("", 0);
        var history = new Rendered(allowed);
        verify(data, null, history);
        if (history.latest == null) return new Transcript("", 0);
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
            if (history != null && history.allowed.test(round)) {
                history.latest = round;
                history.last = history.text.length();
                history.text.append("第 ").append(step).append(" 步 · 第 ").append(++history.count).append(" 轮\n")
                        .append("稿件版本　").append(round.revision).append('\n')
                        .append("本轮答复\n").append(round.answer)
                        .append(DIAGNOSTIC_HEADING).append(round.diagnostics).append("\n\n");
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
