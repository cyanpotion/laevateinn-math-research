package com.xenoamess.cyan_potion.laevateinn.budget;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamCause;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamStop;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.CRC32C;
import static com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Local policy and checkpoint. Only identifiers and counters have fields here.
 * In-flight entries are saved as UNKNOWN before dispatch. A restart never acquires their permits.
 */
public record BudgetLog(UUID revision, Limits room, Map<String, Limits> papers, List<Receipt> receipts) {
    private static final int MAGIC = 0x52425101;
    private static final int LINKED_MAGIC = 0x52425102;
    private static final int INDEXED_MAGIC = 0x52425103;
    private static final int RECONNECT = 0x80;
    static final String CATEGORY = "research-budget";
    private static final String FILE = "requests.bin";
    private static final String RESPONSES = "research-session-receipts";
    private static final int RESPONSE_LIMIT = 320;
    private static final String BAD_RESPONSE = "无法核对本轮直连回执。";
    private static final Pattern SECRET = Pattern.compile("(?i)[_-](?:sk-|gh[pousr]_|github_pat_|xox[baprs]-)");
    static final int FILE_SIZE = 16 * 1024 * 1024;
    private static final Pattern PAPER = Pattern.compile("[a-zA-Z0-9_-]{1,96}");
    private static final Pattern MODEL = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,95}");
    static final String ERROR = "本机研究预算记录无法核对。";
    private static final UUID INITIAL = new UUID(0, 0);
    public static final Limits UNLIMITED = new Limits(Integer.MAX_VALUE, Integer.MAX_VALUE,
            Duration.ofMinutes(Integer.MAX_VALUE));

    public BudgetLog {
        papers = Map.copyOf(papers);
        receipts = List.copyOf(receipts);
        if (hasLinks(receipts)) ResearchBudget.validateLinks(receipts);
    }

    private static boolean hasLinks(List<Receipt> rows) {
        return rows.stream().anyMatch(r -> r.reconnectOf() != null);
    }

    public static String paperId(String paper) {
        if (paper == null || !PAPER.matcher(paper).matches()) throw new IllegalArgumentException(ERROR);
        return paper;
    }

    /** Model slugs can originate from a remote catalogue. Drop paths, free text and token-like values. */
    public static String modelId(String model) {
        return model != null && MODEL.matcher(model).matches()
                && !model.regionMatches(true, 0, "sk-", 0, 3) ? model : "unknown";
    }

    public static Request request(UUID registration, String paper, int step, boolean independent, String model,
                                  UUID request) {
        // The current account API exposes no approved workspace. Never infer one from a display label.
        return new Request(new Owner(registration, "unreported"), paperId(paper), "automatic", request.toString(),
                step, independent ? "independent" : "coordinator", modelId(model));
    }

    public static BudgetLog load(Path profile) throws IOException {
        var data = ProfileFiles.read(profile, CATEGORY, FILE, FILE_SIZE);
        if (data.isEmpty()) {
            BudgetVolumes.requireNoArchives(profile);
            return new BudgetLog(INITIAL, UNLIMITED, Map.of(), List.of());
        }
        byte[] bytes = data.get();
        int end = bytes.length - Integer.BYTES;
        if (end < 4 || ByteBuffer.wrap(bytes).getInt(end) != checksum(bytes, end)) throw new IOException(ERROR);
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes, 0, end))) {
            int format = in.readInt();
            boolean indexed = format == INDEXED_MAGIC;
            if (format != MAGIC && format != LINKED_MAGIC && !indexed) throw new IOException(ERROR);
            UUID revision = uuid(in);
            var room = limits(in);
            var papers = new TreeMap<String, Limits>();
            BudgetVolumes.read(profile, in, indexed, row -> {
                if (papers.put(paperId(row.readUTF()), limits(row)) != null) throw new IOException(ERROR);
            });
            var receipts = new ArrayList<Receipt>();
            var seen = new HashSet<UUID>();
            BudgetVolumes.read(profile, in, indexed, row -> {
                UUID id = uuid(row);
                var request = request(uuid(row), row.readUTF(), row.readUnsignedByte(), row.readBoolean(), row.readUTF(), id);
                var start = instant(row);
                var stop = instant(row);
                int code = row.readUnsignedByte();
                boolean linked = format != MAGIC && (code & RECONNECT) != 0;
                var outcome = Outcome.values()[linked ? code ^ RECONNECT : code];
                if (!seen.add(id)) throw new IOException(ERROR);
                var usage = new Usage(outcome, row.readLong(), row.readLong());
                receipts.add(new Receipt(request, start, stop, usage, linked ? uuid(row) : null));
            });
            if (in.available() != 0 || format == LINKED_MAGIC && !hasLinks(receipts)) throw new IOException(ERROR);
            var log = new BudgetLog(revision, room, papers, receipts);
            if (indexed && !log.needsVolumes()) throw new IOException(ERROR);
            return log;
        } catch (RuntimeException | IOException invalid) {
            throw new IOException(ERROR);
        }
    }

    /** An optional local diagnostic. It cannot settle a charge, authorize a retry or resume a request. */
    public static Optional<ResponseActivity.Receipt> response(Path profile, UUID request) throws IOException {
        return responseRecord(profile, request).map(ResponseRecord::position);
    }

    /** A transport decision is not a sent request. Check the ledger's reconnectOf links for actual POSTs. */
    public static Optional<StreamStop> responseStop(Path profile, UUID request) throws IOException {
        return responseRecord(profile, request).map(ResponseRecord::stop);
    }

    private record ResponseRecord(ResponseActivity.Receipt position, StreamStop stop) { }

    private static Optional<ResponseRecord> responseRecord(Path profile, UUID request) throws IOException {
        var data = ProfileFiles.read(profile, RESPONSES, request.toString(), RESPONSE_LIMIT);
        return data.isEmpty() ? Optional.empty() : Optional.of(decodeResponse(request, data.get()));
    }

    /** Keep this record independent of requests.bin and its atomic replacement and revision checks. */
    public static void checkpointResponse(Path profile, ResponseActivity.Receipt next) throws IOException {
        checkpointResponse(profile, next, null);
    }

    public static void checkpointResponse(Path profile, ResponseActivity.Receipt next, StreamStop stop) throws IOException {
        UUID request = next.clientRequestId();
        byte[] encoded = encodeResponse(next, stop);
        ProfileFiles.update(profile, RESPONSES, request.toString(), current -> {
            if (current.isPresent()) {
                var record = decodeResponse(request, current.get());
                if (record.stop() != null && !MessageDigest.isEqual(current.get(), encoded))
                    throw new IOException(BAD_RESPONSE);
                var previous = record.position();
                if (previous == null || !previous.responseId().equals(next.responseId())
                        || previous.sequenceNumber() > next.sequenceNumber()) throw new IOException(BAD_RESPONSE);
            }
            return encoded;
        });
    }

    /** A stream may stop before its first verified position. Keep any position already on disk. */
    public static void checkpointResponseStop(Path profile, StreamStop stop) throws IOException {
        UUID request = stop.request();
        if (INITIAL.equals(request)) throw new IOException(BAD_RESPONSE);
        ProfileFiles.update(profile, RESPONSES, request.toString(), current -> {
            if (current.isEmpty()) return encodeResponse(null, stop);
            var record = decodeResponse(request, current.get());
            if (record.stop() != null && !record.stop().equals(stop)) throw new IOException(BAD_RESPONSE);
            return encodeResponse(record.position(), stop);
        });
    }

    // The v1 envelope is also recognized by the migration scanner after a file is renamed.
    // Legacy and ongoing records have a two-part cursor. Stopped streams append only fixed labels.
    private static byte[] encodeResponse(ResponseActivity.Receipt value, StreamStop stop) throws IOException {
        UUID request = value == null ? stop.request() : value.clientRequestId();
        if (INITIAL.equals(request) || stop != null && !request.equals(stop.request())) throw new IOException(BAD_RESPONSE);
        String cursor = "NO_CURSOR";
        if (value != null) {
            if (value.responseId().isEmpty() || SECRET.matcher(value.responseId()).find()) throw new IOException(BAD_RESPONSE);
            cursor = value.responseId() + ":" + value.sequenceNumber();
        }
        String suffix = stop == null ? "" : ":" + stop.cause().name() + (stop.reconnectAllowed() ? ":ELIGIBLE" : ":STOP");
        String prefix = "v1\t" + request + "\t" + cursor + suffix + "\t";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(prefix.getBytes(UTF_8));
            return (prefix + HexFormat.of().formatHex(digest)).getBytes(UTF_8);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException(BAD_RESPONSE);
        }
    }

    private static ResponseRecord decodeResponse(UUID request, byte[] bytes) throws IOException {
        if (bytes.length > RESPONSE_LIMIT) throw new IOException(BAD_RESPONSE);
        String[] fields = new String(bytes, UTF_8).split("\t", -1);
        if (fields.length != 4) throw new IOException(BAD_RESPONSE);
        String[] position = fields[2].split(":", -1);
        boolean noCursor = position.length == 3 && position[0].equals("NO_CURSOR");
        if (!noCursor && position.length != 2 && position.length != 4) throw new IOException(BAD_RESPONSE);
        try {
            var value = noCursor ? null : new ResponseActivity.Receipt(request, "", position[0], Long.parseLong(position[1]));
            StreamStop stop = position.length == 2 ? null
                    : new StreamStop(request, StreamCause.valueOf(position[position.length - 2]),
                            position[position.length - 1].equals("ELIGIBLE"));
            if (!MessageDigest.isEqual(bytes, encodeResponse(value, stop))) throw new IOException(BAD_RESPONSE);
            return new ResponseRecord(value, stop);
        } catch (IllegalArgumentException invalid) {
            throw new IOException(BAD_RESPONSE);
        }
    }

    /** A changed or deleted record cannot silently discard limits or already charged requests. */
    public void replace(Path profile, BudgetLog previous) throws IOException {
        var seen = new HashSet<UUID>();
        for (var receipt : receipts) {
            if (!seen.add(UUID.fromString(receipt.request().requestId()))) throw new IOException(ERROR);
        }
        var volumes = new BudgetVolumes(profile);
        // An older, still single-file save may already contain several volumes of history.
        boolean check = previous.empty() || previous.needsVolumes() || needsVolumes();
        byte[] head = check ? ProfileFiles.read(profile, CATEGORY, FILE, FILE_SIZE).orElse(null) : null;
        if (check && head == null) {
            if (!previous.empty()) throw new IOException(ERROR);
            BudgetVolumes.requireNoArchives(profile);
        }
        boolean indexed = head != null && head.length >= Integer.BYTES && ByteBuffer.wrap(head).getInt() == INDEXED_MAGIC;
        byte[] expected = previous.empty() ? null : previous.encode(volumes, indexed, false);
        if (check && !Arrays.equals(expected, head)) throw new IOException(ERROR);
        byte[] next = encode(volumes, needsVolumes(), true);
        ProfileFiles.update(profile, CATEGORY, FILE, current -> {
            if (!Arrays.equals(expected, current.orElse(null))) throw new IOException(ERROR);
            return next;
        });
    }

    private boolean needsVolumes() {
        return papers.size() > BudgetVolumes.ROWS || receipts.size() > BudgetVolumes.ROWS;
    }

    public boolean empty() {
        return INITIAL.equals(revision) && receipts.isEmpty() && papers.isEmpty() && room.equals(UNLIMITED);
    }

    private static int checksum(byte[] bytes, int length) {
        var crc = new CRC32C();
        crc.update(bytes, 0, length);
        return (int) crc.getValue();
    }

    private static UUID uuid(DataInputStream in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }

    private static void uuid(DataOutputStream out, UUID id) throws IOException {
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
    }

    private static Limits limits(DataInputStream in) throws IOException {
        return new Limits(in.readInt(), in.readInt(), Duration.ofMinutes(in.readInt()));
    }

    private static void limits(DataOutputStream out, Limits value) throws IOException {
        out.writeInt(value.concurrent());
        out.writeInt(value.requests());
        out.writeInt(Math.toIntExact(value.time().toMinutes()));
    }

    private static Instant instant(DataInputStream in) throws IOException {
        return Instant.ofEpochSecond(in.readLong(), in.readInt());
    }

    private static void instant(DataOutputStream out, Instant value) throws IOException {
        out.writeLong(value.getEpochSecond());
        out.writeInt(value.getNano());
    }

    private byte[] encode(BudgetVolumes volumes, boolean indexed, boolean stage) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            // Keep unlinked checkpoints byte-identical for compare-and-replace of old saves.
            // In v2 only a marked outcome byte adds a UUID at the end of that receipt.
            out.writeInt(indexed ? INDEXED_MAGIC : hasLinks(receipts) ? LINKED_MAGIC : MAGIC);
            uuid(out, revision);
            limits(out, room);
            volumes.write(out, indexed, stage, new TreeMap<>(papers).entrySet(), (row, entry) -> {
                row.writeUTF(paperId(entry.getKey()));
                limits(row, entry.getValue());
            });
            volumes.write(out, indexed, stage, receipts, (row, receipt) -> {
                var req = receipt.request();
                uuid(row, UUID.fromString(req.requestId()));
                uuid(row, req.owner().registration());
                row.writeUTF(paperId(req.paper()));
                row.writeByte(req.step());
                row.writeBoolean("independent".equals(req.role()));
                row.writeUTF(modelId(req.model()));
                instant(row, receipt.started());
                instant(row, receipt.ended());
                row.writeByte(receipt.usage().outcome().ordinal() | (receipt.reconnectOf() == null ? 0 : RECONNECT));
                row.writeLong(receipt.usage().inputTokens());
                row.writeLong(receipt.usage().outputTokens());
                if (receipt.reconnectOf() != null) uuid(row, receipt.reconnectOf());
            });
            var data = bytes.toByteArray();
            if (data.length > FILE_SIZE - 4) throw new IOException(ERROR);
            out.writeInt(checksum(data, data.length));
            return bytes.toByteArray();
        }
    }
}
