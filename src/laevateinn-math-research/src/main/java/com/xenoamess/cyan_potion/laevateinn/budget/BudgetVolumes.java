package com.xenoamess.cyan_potion.laevateinn.budget;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog.*;

/**
 * V3 stores paper policies and receipts separately, each as a count, a SHA-256 reference per
 * archived volume and the current volume inline. Only requests.bin commits a new snapshot. An
 * interrupted writer can leave unreferenced volumes, which a retry may reuse. Readers with an
 * open snapshot still see the original bytes after a late settlement or policy edit.
 */
final class BudgetVolumes {
    // A policy takes at most 110 bytes and a receipt 287. Even at the maximum Java collection
    // sizes both tails plus both digest indexes fit in a single 16 MiB profile record.
    static final int ROWS = 16 * 1024;
    private static final int DIGEST = 32;
    private static final String PREFIX = "requests-volume-";
    private final Path profile;
    private final Set<String> verified = new HashSet<>();

    BudgetVolumes(Path profile) {
        this.profile = profile;
    }

    /** Called after ProfileFiles has checked the path. A lost index must never reset the budget. */
    static void requireNoArchives(Path profile) throws IOException {
        try (var entries = Files.newDirectoryStream(profile.resolve(CATEGORY), PREFIX + "*.bin")) {
            if (entries.iterator().hasNext()) throw new IOException(ERROR);
        } catch (NoSuchFileException absent) {
            // A new profile has no budget directory.
        }
    }

    @FunctionalInterface
    interface Reader {
        void read(DataInputStream row) throws IOException;
    }

    // Close a full volume on the next append so that settling its final POST normally
    // only updates the head and never writes an obsolete archive of the pre-send checkpoint.
    private static int archived(int count, boolean indexed) {
        return indexed && count > 0 ? (count - 1) / ROWS : 0;
    }

    static void read(Path profile, DataInputStream head, boolean indexed, Reader reader) throws IOException {
        int count = head.readInt();
        int full = archived(count, indexed);
        int tail = count - full * ROWS;
        if (count < 0 || full * DIGEST + 12L * tail > head.available()) throw new IOException(ERROR);
        for (int volume = 0; volume < full; volume++) {
            byte[] digest = head.readNBytes(DIGEST);
            byte[] data = ProfileFiles.read(profile, CATEGORY, name(digest), FILE_SIZE)
                    .orElseThrow(() -> new IOException(ERROR));
            if (!MessageDigest.isEqual(digest, digest(data))) throw new IOException(ERROR);
            try (var in = new DataInputStream(new ByteArrayInputStream(data))) {
                for (int i = 0; i < ROWS; i++) reader.read(in);
                if (in.available() != 0) throw new IOException(ERROR);
            }
        }
        for (int i = 0; i < tail; i++) reader.read(head);
    }

    @FunctionalInterface
    interface Writer<T> {
        void write(DataOutputStream row, T value) throws IOException;
    }

    <T> void write(DataOutputStream head, boolean indexed, boolean stage, Collection<T> rows,
                   Writer<T> writer) throws IOException {
        head.writeInt(rows.size());
        var values = rows.iterator();
        int full = archived(rows.size(), indexed);
        for (int volume = 0; volume < full; volume++) {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                for (int i = 0; i < ROWS; i++) writer.write(out, values.next());
            }
            head.write(archive(bytes.toByteArray(), stage));
        }
        while (values.hasNext()) writer.write(head, values.next());
    }

    private byte[] archive(byte[] data, boolean stage) throws IOException {
        byte[] digest = digest(data);
        String file = name(digest);
        if (verified.add(file)) {
            var existing = ProfileFiles.read(profile, CATEGORY, file, FILE_SIZE);
            if (existing.isPresent()) {
                if (!Arrays.equals(existing.get(), data)) throw new IOException(ERROR);
            } else {
                // Never reconstruct an absent committed volume from the caller's in-memory copy.
                if (!stage) throw new IOException(ERROR);
                ProfileFiles.update(profile, CATEGORY, file, current -> {
                    if (current.isPresent() && !Arrays.equals(current.get(), data)) throw new IOException(ERROR);
                    return data;
                });
            }
        }
        return digest;
    }

    private static String name(byte[] digest) {
        return PREFIX + HexFormat.of().formatHex(digest) + ".bin";
    }

    private static byte[] digest(byte[] data) throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException(ERROR);
        }
    }
}
