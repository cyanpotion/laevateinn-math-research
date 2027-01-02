package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioChatActivity.Event;
import com.xenoamess.cyan_potion.laevateinn.StudioDialogue.Sources;
import com.xenoamess.cyan_potion.laevateinn.StudioDialogue.TurnTimes;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Local conversations in creation order. Recovery text is never a completed turn or an authorization. */
final class StudioChatArchive {
    private static final String V1 = "chat-history-v1\t", V2 = "chat-history-v2\t";
    private static final String V3 = "chat-history-v3\t", V4 = "chat-history-v4\t";
    private static final String V5 = "chat-history-v5\t", V6 = "chat-history-v6\t";
    private static final String V7 = "chat-history-v7\t", V8 = "chat-history-v8\t";
    private static final String V9 = "chat-history-v9\t";
    private static final int HEADER = V1.length() + 64 + 1;
    private static final String INVALID = "聊天历史格式或内容不完整，请核对本地记录。";
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N}._:+/-]*");
    // Instant has a wider range than the local dates rendered by the history picker.
    private static final Instant EARLIEST = LocalDateTime.MIN.toInstant(ZoneOffset.MIN);
    private static final Instant LATEST = LocalDateTime.MAX.toInstant(ZoneOffset.MAX);

    private StudioChatArchive() { }

    record Entry(Instant startedAt, Instant updatedAt, Choice choice, boolean includeHistory, boolean autoSearch,
                 List<Turn> turns, List<Sources> sources, List<TurnTimes> times, Set<Integer> gaps,
                 List<List<Event>> activities, String recipient, String draft, Binding binding,
                 List<StudioQuestionRecord> pending) {
        Entry(Instant startedAt, Instant updatedAt, Choice choice, boolean includeHistory, boolean autoSearch,
              List<Turn> turns, List<Sources> sources, List<TurnTimes> times, Set<Integer> gaps,
              List<List<Event>> activities, String recipient, String draft, Binding binding) {
            this(startedAt, updatedAt, choice, includeHistory, autoSearch, turns, sources, times, gaps, activities,
                    recipient, draft, binding, List.of());
        }

        Entry(Instant startedAt, Instant updatedAt, Choice choice, boolean includeHistory, boolean autoSearch,
              List<Turn> turns, List<Sources> sources, List<TurnTimes> times, Set<Integer> gaps,
              List<List<Event>> activities, String recipient, String draft) {
            this(startedAt, updatedAt, choice, includeHistory, autoSearch, turns, sources, times, gaps, activities,
                    recipient, draft, null);
        }

        Entry(Instant startedAt, Instant updatedAt, Choice choice, boolean includeHistory, boolean autoSearch,
              List<Turn> turns, List<Sources> sources, List<TurnTimes> times, Set<Integer> gaps,
              List<List<Event>> activities, String recipient) {
            this(startedAt, updatedAt, choice, includeHistory, autoSearch, turns, sources, times, gaps, activities, recipient, "");
        }

        Entry(Instant startedAt, Instant updatedAt, Choice choice, boolean includeHistory, boolean autoSearch,
              List<Turn> turns, List<Sources> sources, List<TurnTimes> times, Set<Integer> gaps,
              List<List<Event>> activities) {
            this(startedAt, updatedAt, choice, includeHistory, autoSearch, turns, sources, times, gaps, activities, null);
        }

        Entry(Instant startedAt, Instant updatedAt, Choice choice, boolean includeHistory, boolean autoSearch,
              List<Turn> turns, List<Sources> sources, List<TurnTimes> times) {
            this(startedAt, updatedAt, choice, includeHistory, autoSearch, turns, sources, times, Set.of(),
                    Collections.nCopies(turns.size(), List.of()));
        }

        Entry(Instant startedAt, Instant updatedAt, Choice choice, boolean includeHistory, boolean autoSearch,
              List<Turn> turns, List<Sources> sources) {
            this(startedAt, updatedAt, choice, includeHistory, autoSearch, turns, sources,
                    Collections.nCopies(turns.size(), TurnTimes.UNKNOWN));
        }

        Entry {
            turns = List.copyOf(turns);
            sources = List.copyOf(sources);
            times = List.copyOf(times);
            gaps = Set.copyOf(gaps);
            activities = activities.stream().map(List::copyOf).toList();
            pending = List.copyOf(pending);
        }

        @Override public String toString() { return "Entry[private chat]"; }
    }

    static byte[] encode(List<Entry> entries) throws IOException {
        try {
            // Upgrade only when a record uses a newer field.
            boolean questions = entries.stream().anyMatch(entry -> !entry.pending().isEmpty());
            boolean bindings = questions || entries.stream().anyMatch(entry -> entry.binding() != null);
            boolean drafts = bindings || entries.stream().anyMatch(entry -> !entry.draft().isEmpty());
            boolean recipients = drafts || entries.stream().anyMatch(entry -> entry.recipient() != null);
            boolean activity = recipients || entries.stream().flatMap(entry -> entry.activities().stream())
                    .anyMatch(log -> !log.isEmpty());
            boolean segmented = activity || entries.stream().anyMatch(entry -> !entry.gaps().isEmpty());
            boolean timed = segmented || entries.stream().flatMap(entry -> entry.times().stream())
                    .anyMatch(times -> !times.equals(TurnTimes.UNKNOWN));
            boolean evidence = timed || entries.stream().flatMap(entry -> entry.sources().stream())
                    .anyMatch(s -> !s.opened().isEmpty());
            var bytes = new ByteArrayOutputStream();
            bytes.writeBytes(new byte[HEADER]);
            try (var out = new DataOutputStream(bytes)) {
                out.writeInt(entries.size());
                for (Entry entry : entries) {
                    validate(entry);
                    instant(out, entry.startedAt());
                    instant(out, entry.updatedAt());
                    out.writeBoolean(entry.choice() != null);
                    if (entry.choice() != null) {
                        text(out, entry.choice().slug());
                        text(out, entry.choice().effort());
                    }
                    out.writeBoolean(entry.includeHistory());
                    out.writeBoolean(entry.autoSearch());
                    if (recipients) {
                        out.writeBoolean(entry.recipient() != null);
                        if (entry.recipient() != null) out.write(HexFormat.of().parseHex(entry.recipient()));
                    }
                    if (drafts) text(out, entry.draft());
                    if (bindings) {
                        var binding = entry.binding();
                        out.writeBoolean(binding != null);
                        if (binding != null) {
                            for (var id : List.of(binding.request(), binding.thread())) {
                                out.writeLong(id.getMostSignificantBits());
                                out.writeLong(id.getLeastSignificantBits());
                            }
                            out.write(HexFormat.of().parseHex(binding.digest()));
                            out.write(HexFormat.of().parseHex(binding.settings()));
                        }
                    }
                    if (questions) text(out, StudioQuestionRecord.encode(entry.pending()));
                    out.writeInt(entry.turns().size());
                    // Gap k follows k retained pairs, including the leading and trailing positions.
                    if (segmented) out.writeBoolean(entry.gaps().contains(0));
                    // Each source list travels with its own pair, even for repeated questions.
                    for (int i = 0; i < entry.turns().size(); i++) {
                        Turn turn = entry.turns().get(i);
                        text(out, turn.question());
                        text(out, turn.answer());
                        Sources sources = entry.sources().get(i);
                        out.writeBoolean(sources.searched());
                        out.writeInt(sources.pages().size());
                        for (String page : sources.pages()) {
                            text(out, page);
                            if (evidence) out.writeBoolean(sources.opened().contains(page));
                        }
                        if (timed) {
                            TurnTimes times = entry.times().get(i);
                            optionalInstant(out, times.askedAt());
                            optionalInstant(out, times.answeredAt());
                        }
                        if (segmented) out.writeBoolean(entry.gaps().contains(i + 1));
                        if (activity) {
                            var log = entry.activities().get(i);
                            out.writeInt(log.size());
                            for (var event : log) {
                                if (!event.archivable()) throw new IOException(INVALID);
                                text(out, event.time());
                                text(out, event.action());
                                text(out, event.detail());
                            }
                        }
                    }
                }
            }
            byte[] result = bytes.toByteArray();
            String version = questions ? V9 : bindings ? V8 : drafts ? V7 : recipients ? V6
                    : activity ? V5 : segmented ? V4 : timed ? V3 : evidence ? V2 : V1;
            System.arraycopy(header(result, version), 0, result, 0, HEADER);
            return result;
        } catch (IOException | RuntimeException invalid) {
            // Parser and encoder diagnostics must never include a message, model name or address.
            throw new IOException(INVALID);
        }
    }

    record Recovery(List<Entry> entries, int isolated) { }

    static List<Entry> decode(byte[] bytes) throws IOException {
        return decode(bytes, false).entries();
    }

    /** Keep the whole-file digest and framing checks even when individual pairs are quarantined. */
    static Recovery recover(byte[] bytes) throws IOException {
        return decode(bytes, true);
    }

    private static Recovery decode(byte[] bytes, boolean recover) throws IOException {
        try {
            if (bytes.length < HEADER) throw new IOException(INVALID);
            String version = new String(bytes, 0, V1.length(), US_ASCII);
            boolean questions = V9.equals(version);
            boolean bindings = questions || V8.equals(version);
            boolean drafts = bindings || V7.equals(version);
            boolean recipients = drafts || V6.equals(version);
            boolean activity = recipients || V5.equals(version);
            boolean segmented = activity || V4.equals(version);
            boolean timed = segmented || V3.equals(version);
            boolean evidence = timed || V2.equals(version);
            if (!evidence && !V1.equals(version)
                    || !Arrays.equals(bytes, 0, HEADER, header(bytes, version), 0, HEADER)) {
                throw new IOException(INVALID);
            }
            var in = ByteBuffer.wrap(bytes, HEADER, bytes.length - HEADER);
            var entries = new ArrayList<Entry>();
            int isolated = 0;
            for (int n = length(in); n > 0; n--) {
                var metadata = new Fields(in);
                Instant started = metadata.timestamp();
                Instant updated = metadata.timestamp();
                Choice choice = flag(in) ? preference(new Choice(metadata.text(), metadata.text())) : null;
                boolean history = metadata.scalar();
                boolean search = metadata.scalar();
                String recipient = null;
                if (recipients && flag(in)) recipient = digest(in);
                String draft = drafts ? metadata.text() : "";
                Binding binding = bindings && flag(in) ? new Binding(
                        new UUID(in.getLong(), in.getLong()), new UUID(in.getLong(), in.getLong()),
                        digest(in), digest(in)) : null;
                List<StudioQuestionRecord> pending = List.of();
                if (questions) {
                    try {
                        pending = StudioQuestionRecord.decode(metadata.text(), true);
                    } catch (IOException invalid) {
                        if (!recover) throw invalid;
                        isolated++;
                        binding = null;
                    }
                }
                if (draft == null || !draft.isEmpty() && !StudioDialogue.safe(draft)) {
                    if (!recover) throw new IOException(INVALID);
                    isolated++;
                    draft = "";
                    binding = null;
                }
                var turns = new ArrayList<Turn>();
                var sources = new ArrayList<Sources>();
                var times = new ArrayList<TurnTimes>();
                var activities = new ArrayList<List<Event>>();
                int count = length(in);
                var gaps = new HashSet<Integer>();
                if (segmented && flag(in)) gaps.add(0);
                boolean usable = metadata.valid && displayable(started) && displayable(updated)
                        && !updated.isBefore(started);
                if (count == 0 && (draft.isEmpty() && pending.isEmpty() || !usable || !gaps.isEmpty())) {
                    if (!recover) throw new IOException(INVALID);
                    isolated++;
                    continue;
                }
                int before = isolated;
                for (int t = count; t > 0; t--) {
                    var pair = new Fields(in);
                    String question = pair.text(), answer = pair.text();
                    boolean searched = pair.scalar();
                    var pages = new ArrayList<String>();
                    var opened = new HashSet<String>();
                    for (int p = length(in); p > 0; p--) {
                        String page = pair.text();
                        pages.add(page);
                        if (evidence && pair.scalar()) opened.add(page);
                    }
                    var source = new Sources(pages, searched, opened);
                    var time = timed ? new TurnTimes(pair.time(), pair.time()) : TurnTimes.UNKNOWN;
                    boolean gap = segmented && flag(in);
                    var log = new ArrayList<Event>();
                    for (int e = activity ? length(in) : 0; e > 0; e--) {
                        var fields = new Fields(in);
                        var event = new Event(fields.text(), fields.text(), fields.text());
                        if (fields.valid && event.archivable()) {
                            log.add(event);
                        } else {
                            // A rejected activity never changes the text or its citation evidence.
                            if (!recover) throw new IOException(INVALID);
                            isolated++;
                        }
                    }
                    if (!usable || !pair.valid || !valid(source, time) || recover
                            && (!StudioDialogue.safe(question) || !StudioDialogue.safe(answer))) {
                        if (!recover) throw new IOException(INVALID);
                        // An omitted turn is a hard replay boundary. Never join the two sides,
                        // even when the player later enables history for a recovered fragment.
                        isolated++;
                        if (!turns.isEmpty()) {
                            entries.add(new Entry(started, updated, choice, false, search,
                                    turns, sources, times, gaps, activities));
                            turns.clear();
                            sources.clear();
                            times.clear();
                            activities.clear();
                        }
                        gaps.clear();
                        if (gap) gaps.add(0);
                        continue;
                    }
                    turns.add(new Turn(question, answer));
                    sources.add(source);
                    times.add(time);
                    activities.add(log);
                    if (gap) gaps.add(turns.size());
                }
                if (!turns.isEmpty() || count == 0) {
                    entries.add(new Entry(started, updated, choice, history && before == isolated, search,
                            turns, sources, times, gaps, activities, before == isolated ? recipient : null,
                            before == isolated ? draft : "", before == isolated && (!turns.isEmpty() || !draft.isEmpty())
                            && recipient != null && gaps.isEmpty() && choice != null ? binding : null,
                            before == isolated && gaps.isEmpty() ? pending : List.of()));
                }
            }
            if (in.hasRemaining()) throw new IOException(INVALID);
            return new Recovery(List.copyOf(entries), isolated);
        } catch (IOException | RuntimeException invalid) {
            throw new IOException(INVALID);
        }
    }

    private static String digest(ByteBuffer in) {
        var bytes = new byte[32];
        in.get(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    // Only an invalid scalar with a known end can be skipped. Counts, sizes, presence flags
    // and short reads still go through the strict parser. There are no sync markers to scan for.
    private static final class Fields {
        final ByteBuffer in;
        boolean valid = true;

        Fields(ByteBuffer in) { this.in = in; }

        String text() throws IOException {
            try {
                return StudioChatArchive.text(in);
            } catch (CharacterCodingException malformed) {
                valid = false;
                return "";
            }
        }

        boolean scalar() {
            byte value = in.get();
            if (value != 0 && value != 1) valid = false;
            return value == 1;
        }

        Instant time() throws IOException {
            return flag(in) ? timestamp() : null;
        }

        Instant timestamp() {
            try {
                return instant(in);
            } catch (DateTimeException | IOException malformed) {
                valid = false;
                return null;
            }
        }
    }

    // Only this optional preference can be omitted. Never discard the conversation
    // or block another conversation's deletion because of a catalog identifier.
    static Choice preference(Choice choice) {
        if (choice == null || choice.equals(new Choice("", "xhigh"))) return choice;
        return identifier(choice.slug()) && identifier(choice.effort()) ? choice : null;
    }

    private static boolean identifier(String value) {
        return value != null && NAME.matcher(value).matches() && StudioDialogue.safe(value);
    }

    private static void validate(Entry entry) throws IOException {
        if (entry.binding() != null && (entry.turns().isEmpty() && entry.draft().isEmpty()
                || !entry.gaps().isEmpty() || entry.recipient() == null
                || entry.choice() == null || !entry.binding().digest().matches("[0-9a-f]{64}")
                || !entry.binding().settings().matches("[0-9a-f]{64}"))) throw new IOException(INVALID);
        if (entry.recipient() != null && entry.recipient().length() != 64) throw new IOException(INVALID);
        if (entry.startedAt().isBefore(EARLIEST) || entry.updatedAt().isAfter(LATEST)
                || entry.updatedAt().isBefore(entry.startedAt())
                || entry.turns().isEmpty() && (entry.draft().isEmpty() && entry.pending().isEmpty() || !entry.gaps().isEmpty())
                || !entry.pending().isEmpty() && (!entry.gaps().isEmpty()
                || entry.pending().stream().anyMatch(q -> q.scope() != StudioQuestionScope.CHAT))
                || !entry.draft().isEmpty() && !StudioDialogue.safe(entry.draft())
                || entry.turns().size() != entry.sources().size()
                || entry.turns().size() != entry.activities().size()
                || entry.turns().size() != entry.times().size()) throw new IOException(INVALID);
        if (entry.choice() != null && preference(entry.choice()) == null) throw new IOException(INVALID);
        for (int gap : entry.gaps()) if (gap < 0 || gap > entry.turns().size()) throw new IOException(INVALID);
        for (int i = 0; i < entry.turns().size(); i++) {
            if (!valid(entry.sources().get(i), entry.times().get(i))) throw new IOException(INVALID);
        }
    }

    private static boolean valid(Sources sources, TurnTimes times) {
        // Wall time can move backwards when a player corrects the system clock.
        if (!displayable(times.askedAt()) || !displayable(times.answeredAt())) return false;
        if (!sources.searched() && !sources.pages().isEmpty()) return false;
        if (!sources.opened().isEmpty() && !new HashSet<>(sources.pages()).containsAll(sources.opened())) return false;
        for (String page : sources.pages()) {
            if (ResponsesClient.publicPage(page).filter(page::equals).isEmpty()) return false;
        }
        return true;
    }

    private static boolean displayable(Instant time) {
        return time == null || !time.isBefore(EARLIEST) && !time.isAfter(LATEST);
    }

    private static void optionalInstant(DataOutputStream out, Instant time) throws IOException {
        out.writeBoolean(time != null);
        if (time != null) instant(out, time);
    }

    private static void instant(DataOutputStream out, Instant instant) throws IOException {
        out.writeLong(instant.getEpochSecond());
        out.writeInt(instant.getNano());
    }

    private static Instant instant(ByteBuffer in) throws IOException {
        long seconds = in.getLong();
        int nanos = in.getInt();
        if (nanos < 0 || nanos >= 1_000_000_000) throw new IOException(INVALID);
        return Instant.ofEpochSecond(seconds, nanos);
    }

    private static boolean flag(ByteBuffer in) throws IOException {
        int value = in.get();
        if (value != 0 && value != 1) throw new IOException(INVALID);
        return value == 1;
    }

    // Every item consumes at least a byte. Never use an untrusted count to preallocate a collection.
    private static int length(ByteBuffer in) throws IOException {
        int size = in.getInt();
        if (size < 0 || size > in.remaining()) throw new IOException(INVALID);
        return size;
    }

    private static void text(DataOutputStream out, String text) throws IOException {
        var encoded = UTF_8.newEncoder().encode(CharBuffer.wrap(text));
        out.writeInt(encoded.remaining());
        out.write(encoded.array(), encoded.arrayOffset() + encoded.position(), encoded.remaining());
    }

    private static String text(ByteBuffer in) throws IOException {
        int size = length(in);
        var encoded = in.slice(in.position(), size);
        in.position(in.position() + size);
        return UTF_8.newDecoder().decode(encoded).toString();
    }

    /** The local registration is bound to one provider subject. Never archive its UUID or display name. */
    static String recipient(UUID registration) {
        return HexFormat.of().formatHex(sha256().digest(("chat-recipient/" + registration).getBytes(US_ASCII)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static byte[] header(byte[] bytes, String version) {
        var digest = sha256();
        digest.update(bytes, HEADER, bytes.length - HEADER);
        return (version + HexFormat.of().formatHex(digest.digest()) + "\n").getBytes(US_ASCII);
    }
}
