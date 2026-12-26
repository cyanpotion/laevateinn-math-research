package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.SYNC;
import static java.nio.file.StandardOpenOption.WRITE;

/** Last local reading position. The paper ID never becomes a path or a title. */
final class StudioLibraryMark {
    private static final String FILE = "last-reading.tsv";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,96}");

    /** Editions start at one, pages at zero. The caller checks actual availability when reopening. */
    record Mark(String paperId, int edition, int page) {}

    private record Saved(Mark mark, String collection) { }

    private StudioLibraryMark() { }

    // V1 listed no collection. Preserve it for inspection, but only resume a verified shelf.
    static synchronized Optional<Mark> load(Path profile, Path collection) throws IOException {
        Optional<Saved> previous = read(profile);
        if (previous.isEmpty()) return Optional.empty();
        if (!previous.get().collection().equals(scope(collection))) {
            throw new IOException("上次阅读位置与本论文集合不匹配，请从书架重新打开。");
        }
        return Optional.of(previous.get().mark());
    }

    private static String scope(Path collection) throws IOException {
        try {
            Path root = collection.toAbsolutePath().normalize();
            if (!RecoveryFiles.attributes(root).isDirectory()) throw new IOException("请核对论文集合。");
            byte[] path = root.toRealPath().toString().getBytes(UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(path));
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
    }

    static synchronized Optional<Mark> load(Path profile) throws IOException {
        return read(profile).map(Saved::mark);
    }

    private static Optional<Saved> read(Path profile) throws IOException {
        Path file = profile.toAbsolutePath().normalize().resolve(FILE);
        String data;
        try {
            data = new String(RecoveryFiles.read(file, 192), US_ASCII);
        } catch (NoSuchFileException missing) {
            return Optional.empty();
        }
        String[] fields = data.stripTrailing().split("\t", -1);
        if (fields.length == 4 || fields.length == 5 && fields[4].matches("[0-9a-f]{64}")) {
            try {
                Mark mark = new Mark(fields[1], Integer.parseInt(fields[2]), Integer.parseInt(fields[3]));
                Saved saved = new Saved(mark, fields.length == 4 ? "" : fields[4]);
                if (data.equals(encode(saved))) return Optional.of(saved);
            } catch (NumberFormatException ignored) {
                // Do not include untrusted content in the error.
            }
        }
        throw new IOException("上次阅读位置记录损坏，请检查本机档案。");
    }

    static synchronized void save(Path profile, String paperId, int edition, int page) throws IOException {
        write(profile, new Saved(new Mark(paperId, edition, page), ""));
    }

    static synchronized void save(Path profile, Path collection, String paperId, int edition, int page) throws IOException {
        write(profile, new Saved(new Mark(paperId, edition, page), scope(collection)));
    }

    private static void write(Path profile, Saved saved) throws IOException {
        String data = encode(saved);
        Path root = profile.toAbsolutePath().normalize();
        if (read(root).filter(saved::equals).isPresent()) return;
        // read checks each existing path component, including when the profile is still absent.
        Files.createDirectories(root);
        Object directory = RecoveryFiles.fileKey(root);
        Path temp = Files.createTempFile(root, "reading-", ".tmp");
        try {
            Files.writeString(temp, data, US_ASCII, WRITE, SYNC, NOFOLLOW_LINKS);
            if (!directory.equals(RecoveryFiles.fileKey(root))) throw new IOException("玩家档案目录已变化。");
            Files.move(temp, root.resolve(FILE), ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String encode(Saved saved) throws IOException {
        Mark mark = saved.mark();
        if (mark.paperId == null || !ID.matcher(mark.paperId).matches() || mark.edition <= 0 || mark.page < 0) {
            throw new IOException("请核对阅读位置的论文编号、版本和页码。");
        }
        String fields = mark.paperId + "\t" + mark.edition + "\t" + mark.page;
        return saved.collection.isEmpty() ? "v1\t" + fields + "\n" : "v2\t" + fields + "\t" + saved.collection + "\n";
    }
}
