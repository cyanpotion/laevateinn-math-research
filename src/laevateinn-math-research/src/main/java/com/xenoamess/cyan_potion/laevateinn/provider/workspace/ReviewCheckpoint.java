package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** One private, unadopted independent answer for step five. A match grants no authority to use it. */
public final class ReviewCheckpoint {
    private static final String CATEGORY = "review-checkpoints";
    private static final String FORMAT = "review-checkpoint-v1";
    private static final int HEADER = FORMAT.length() + 1 + 64 + 1 + 64 + 1;
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final String DAMAGED = "无法核对本机暂存的独立审稿记录，请检查本机档案。";

    public record Sheet(UUID request, String text, List<String> sources, Instant started, Instant ended) {
        public Sheet {
            sources = List.copyOf(sources);
        }

        @Override public String toString() { return "ReviewCheckpoint.Sheet[private]"; }
    }

    private final Path profile;
    private final String key;
    private final String binding;
    private final UUID request;

    private ReviewCheckpoint(Path profile, String id, String account, String harness, int step, String basis, UUID request)
            throws IOException {
        if (step != 5 && step != 6 || !profile.equals(profile.normalize()) || !UUID.fromString(account).toString().equals(account)
                || !HASH.matcher(basis).matches() || request == null) throw new IOException(DAMAGED);
        this.profile = profile.toAbsolutePath();
        for (var field : List.of(this.profile.toString(), id, harness)) {
            if (field.isBlank() || field.indexOf('\0') >= 0 || !UTF_8.newEncoder().canEncode(field))
                throw new IOException(DAMAGED);
        }
        key = digest(String.join("\0", FORMAT, this.profile.toString(), id, Integer.toString(step), account, harness));
        binding = digest(String.join("\0", key, basis, request.toString()));
        this.request = request;
    }

    /** Replace a complete slot under its profile lock, preserving a damaged or misplaced original. */
    public static void save(Path profile, String id, String account, String harness, String basis, Sheet sheet)
            throws IOException {
        save(profile, id, account, harness, 5, basis, sheet);
    }

    public static void save(Path profile, String id, String account, String harness, int step, String basis, Sheet sheet)
            throws IOException {
        try {
            var slot = new ReviewCheckpoint(profile, id, account, harness, step, basis, sheet.request());
            var bytes = slot.encode(sheet);
            ProfileFiles.updateFormalization(slot.profile, CATEGORY, slot.key + ".bin", current -> {
                if (current.isPresent()) slot.decode(current.get());
                return bytes;
            });
        } catch (IOException | RuntimeException failure) {
            // Paths, parser excerpts and binding fields must not appear in a cause or suppressed exceptions.
            throw new IOException(DAMAGED);
        }
    }

    /** Read without creating a profile. A different request or review basis has no matching answer. */
    public static Optional<Sheet> load(Path profile, String id, String account, String harness, String basis, UUID request)
            throws IOException {
        return load(profile, id, account, harness, 5, basis, request);
    }

    public static Optional<Sheet> load(Path profile, String id, String account, String harness, int step, String basis,
                                       UUID request) throws IOException {
        try {
            var slot = new ReviewCheckpoint(profile, id, account, harness, step, basis, request);
            var data = ProfileFiles.readFormalization(slot.profile, CATEGORY, slot.key + ".bin");
            return data.isEmpty() ? Optional.empty() : slot.decode(data.get());
        } catch (IOException | RuntimeException failure) {
            throw new IOException(DAMAGED);
        }
    }

    private static final class Miss extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;
    }

    /** Erase only the requested sheet. The atomic replacement keeps just the bound empty header. */
    public static boolean clear(Path profile, String id, String account, String harness, String basis, UUID request)
            throws IOException {
        return clear(profile, id, account, harness, 5, basis, request);
    }

    public static boolean clear(Path profile, String id, String account, String harness, int step, String basis,
                                UUID request) throws IOException {
        try {
            var slot = new ReviewCheckpoint(profile, id, account, harness, step, basis, request);
            ProfileFiles.updateFormalization(slot.profile, CATEGORY, slot.key + ".bin", current -> {
                if (current.isEmpty() || slot.decode(current.get()).isEmpty()) throw new Miss();
                return slot.header(new byte[HEADER]);
            });
            return true;
        } catch (Miss missing) {
            if (missing.getSuppressed().length > 0) throw new IOException(DAMAGED);
            return false;
        } catch (IOException | RuntimeException failure) {
            throw new IOException(DAMAGED);
        }
    }

    // A field per source preserves duplicates, order and arbitrary Unicode without delimiter ambiguity.
    private byte[] encode(Sheet sheet) throws IOException {
        if (sheet.ended().isBefore(sheet.started())) throw new IOException(DAMAGED);
        var fields = new ArrayList<byte[]>();
        fields.add(binding.getBytes(UTF_8));
        fields.add(sheet.started().toString().getBytes(UTF_8));
        fields.add(sheet.ended().toString().getBytes(UTF_8));
        fields.add(bytes(sheet.text()));
        for (String source : sheet.sources()) fields.add(bytes(source));
        long size = HEADER;
        for (byte[] field : fields) size += Integer.BYTES + (long) field.length;
        var output = ByteBuffer.allocate(Math.toIntExact(size)).position(HEADER);
        for (byte[] field : fields) output.putInt(field.length).put(field);
        output.position(0).put(header(output.array()));
        return output.array();
    }

    private static byte[] bytes(String text) throws IOException {
        if (!UTF_8.newEncoder().canEncode(text)) throw new IOException(DAMAGED);
        return text.getBytes(UTF_8);
    }

    private Optional<Sheet> decode(byte[] data) throws IOException {
        if (data.length < HEADER || !Arrays.equals(data, 0, HEADER, header(data), 0, HEADER))
            throw new IOException(DAMAGED);
        if (data.length == HEADER) return Optional.empty();
        var input = ByteBuffer.wrap(data).position(HEADER);
        String stored = field(input);
        Instant started = Instant.parse(field(input));
        Instant ended = Instant.parse(field(input));
        if (!HASH.matcher(stored).matches() || ended.isBefore(started)) throw new IOException(DAMAGED);
        String text = field(input);
        var sources = new ArrayList<String>();
        while (input.hasRemaining()) sources.add(field(input));
        return binding.equals(stored) ? Optional.of(new Sheet(request, text, sources, started, ended)) : Optional.empty();
    }

    private static String field(ByteBuffer input) throws IOException {
        if (input.remaining() < Integer.BYTES) throw new IOException(DAMAGED);
        int size = input.getInt();
        if (size < 0 || size > input.remaining()) throw new IOException(DAMAGED);
        String text = UTF_8.newDecoder().decode(input.slice(input.position(), size)).toString();
        input.position(input.position() + size);
        return text;
    }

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
