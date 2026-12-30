package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.StudioDeskResume.pathKey;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Local first receipt times only. Older workflow events without an observation stay undated. */
final class StudioDeskTimes {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private static final ZoneId LOCAL = ZoneId.systemDefault();
    private static final String INVALID = "插话时间记录损坏或与本篇不符，已保留原件。";

    private StudioDeskTimes() { }

    static Map<String, Instant> read(Path profile, Path collection, String paperId) throws IOException {
        Path player = absolute(profile);
        String scope = scope(player, collection, paperId, "desk-times");
        return Collections.unmodifiableMap(decode(scope, ProfileFiles.readDeskTimes(player, scope)));
    }

    static void record(Path profile, Path collection, String paperId, String instructionId, Instant at)
            throws IOException {
        if (instructionId == null || !ID.matcher(instructionId).matches() || !displayable(at)) {
            throw new IOException("请核对插话编号和记录时间。");
        }
        Path player = absolute(profile);
        String scope = scope(player, collection, paperId, "desk-times");
        try {
            ProfileFiles.updateDeskTimes(player, scope, current -> {
                var times = decode(scope, current);
                if (times.putIfAbsent(instructionId, at) != null) throw new AlreadyRecorded();
                return encode(scope, times);
            });
        } catch (AlreadyRecorded ignored) {
            // Abort the locked edit so even the file's modification time survives a retry.
        }
    }

    private static final class AlreadyRecorded extends IOException { }

    // The outermost instants supported by Instant cannot be converted to a local calendar date.
    static boolean displayable(Instant at) {
        if (at == null) return false;
        try {
            at.atZone(LOCAL);
            return true;
        } catch (DateTimeException outsideCalendar) {
            return false;
        }
    }

    static Path absolute(Path path) throws IOException {
        if (path == null) throw new IOException("请选择玩家档案和论文集合。");
        for (Path part : path) {
            if (part.toString().equals("..")) throw new IOException("请核对档案与论文集合目录。");
        }
        return path.toAbsolutePath().normalize();
    }

    static String scope(Path player, Path collection, String paperId, String directory) throws IOException {
        if (paperId == null || !ID.matcher(paperId).matches()) throw new IOException("请核对论文编号。");
        Path root = absolute(collection);
        if (!RecoveryFiles.attributes(root).isDirectory() || player.startsWith(root)
                || root.startsWith(player.resolve(directory))) {
            throw new IOException("请核对玩家档案和论文集合目录。");
        }
        String binding = directory + "\0" + pathKey(player) + "\0" + pathKey(root.toRealPath()) + "\0" + paperId;
        return StudioReadTools.hash(binding.getBytes(UTF_8));
    }

    private static byte[] encode(String scope, Map<String, Instant> times) {
        var body = new StringBuilder();
        times.forEach((id, time) -> body.append(id).append('\t').append(time).append('\n'));
        String checksum = StudioReadTools.hash((scope + "\n" + body).getBytes(US_ASCII));
        return ("v1\t" + checksum + "\n" + body).getBytes(US_ASCII);
    }

    private static Map<String, Instant> decode(String scope, Optional<byte[]> current) throws IOException {
        var times = new LinkedHashMap<String, Instant>();
        if (current.isEmpty()) return times;
        byte[] bytes = current.get();
        var rows = new String(bytes, US_ASCII).lines().skip(1).iterator();
        try {
            while (rows.hasNext()) {
                String[] fields = rows.next().split("\t", 3);
                if (fields.length != 2 || !ID.matcher(fields[0]).matches()) throw new IOException(INVALID);
                Instant at = Instant.parse(fields[1]);
                if (!displayable(at) || times.put(fields[0], at) != null) throw new IOException(INVALID);
            }
        } catch (DateTimeException malformed) {
            throw new IOException(INVALID);
        }
        // Re-encoding verifies the scope, version, canonical timestamps and complete final newline.
        if (times.isEmpty() || !Arrays.equals(bytes, encode(scope, times))) throw new IOException(INVALID);
        return times;
    }
}
