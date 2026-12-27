package com.xenoamess.cyan_potion.laevateinn.budget;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.CRC32C;
import static com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.*;

/**
 * Bounded local policy and checkpoint. Only identifiers and counters have fields here.
 * In-flight entries are saved as UNKNOWN before dispatch. A restart never acquires their permits.
 */
public record BudgetLog(UUID revision, Limits room, Map<String, Limits> papers, List<Receipt> receipts) {
    private static final int MAGIC = 0x52425101;
    private static final String CATEGORY = "research-budget", FILE = "requests.bin";
    private static final int SIZE = 16 * 1024 * 1024;
    private static final Pattern PAPER = Pattern.compile("[a-zA-Z0-9_-]{1,96}");
    private static final Pattern MODEL = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,95}");
    private static final String ERROR = "本机研究预算记录无法核对。";
    private static final UUID INITIAL = new UUID(0, 0);
    public static final Limits UNLIMITED = new Limits(Integer.MAX_VALUE, Integer.MAX_VALUE,
            Duration.ofMinutes(Integer.MAX_VALUE));

    public BudgetLog {
        papers = Map.copyOf(papers);
        receipts = List.copyOf(receipts);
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
        var data = ProfileFiles.read(profile, CATEGORY, FILE, SIZE);
        if (data.isEmpty()) return new BudgetLog(INITIAL, UNLIMITED, Map.of(), List.of());
        byte[] bytes = data.get();
        int end = bytes.length - Integer.BYTES;
        if (end < 4 || ByteBuffer.wrap(bytes).getInt(end) != checksum(bytes, end)) throw new IOException(ERROR);
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes, 0, end))) {
            if (in.readInt() != MAGIC) throw new IOException(ERROR);
            UUID revision = uuid(in);
            var room = limits(in);
            int count = count(in);
            var papers = new TreeMap<String, Limits>();
            for (int i = 0; i < count; i++) {
                if (papers.put(paperId(in.readUTF()), limits(in)) != null) throw new IOException(ERROR);
            }
            int records = count(in);
            var receipts = new ArrayList<Receipt>();
            var seen = new HashSet<UUID>();
            for (int i = 0; i < records; i++) {
                UUID id = uuid(in);
                var request = request(uuid(in), in.readUTF(), in.readUnsignedByte(), in.readBoolean(), in.readUTF(), id);
                var start = instant(in);
                var stop = instant(in);
                var outcome = Outcome.values()[in.readUnsignedByte()];
                if (!seen.add(id)) throw new IOException(ERROR);
                receipts.add(new Receipt(request, start, stop, new Usage(outcome, in.readLong(), in.readLong())));
            }
            if (in.available() != 0) throw new IOException(ERROR);
            return new BudgetLog(revision, room, papers, receipts);
        } catch (RuntimeException | IOException invalid) {
            throw new IOException(ERROR);
        }
    }

    /** A changed or deleted record cannot silently discard limits or already charged requests. */
    public void replace(Path profile, BudgetLog previous) throws IOException {
        byte[] expected = previous.empty() ? null : previous.encode();
        byte[] next = encode();
        ProfileFiles.update(profile, CATEGORY, FILE, current -> {
            if (!Arrays.equals(expected, current.orElse(null))) throw new IOException(ERROR);
            return next;
        });
    }

    public boolean empty() {
        return INITIAL.equals(revision) && receipts.isEmpty() && papers.isEmpty() && room.equals(UNLIMITED);
    }

    private static int checksum(byte[] bytes, int length) {
        var crc = new CRC32C();
        crc.update(bytes, 0, length);
        return (int) crc.getValue();
    }

    private static int count(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > in.available() / 12) throw new IOException(ERROR);
        return n;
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

    private byte[] encode() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            uuid(out, revision);
            limits(out, room);
            out.writeInt(papers.size());
            for (var entry : new TreeMap<>(papers).entrySet()) {
                out.writeUTF(paperId(entry.getKey()));
                limits(out, entry.getValue());
            }
            out.writeInt(receipts.size());
            for (var receipt : receipts) {
                var req = receipt.request();
                uuid(out, UUID.fromString(req.requestId()));
                uuid(out, req.owner().registration());
                out.writeUTF(paperId(req.paper()));
                out.writeByte(req.step());
                out.writeBoolean("independent".equals(req.role()));
                out.writeUTF(modelId(req.model()));
                instant(out, receipt.started());
                instant(out, receipt.ended());
                out.writeByte(receipt.usage().outcome().ordinal());
                out.writeLong(receipt.usage().inputTokens());
                out.writeLong(receipt.usage().outputTokens());
            }
            var data = bytes.toByteArray();
            if (data.length > SIZE - 4) throw new IOException(ERROR);
            out.writeInt(checksum(data, data.length));
            return bytes.toByteArray();
        }
    }
}
