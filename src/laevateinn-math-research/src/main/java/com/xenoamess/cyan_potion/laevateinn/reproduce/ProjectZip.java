package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.WRITE;

/** Stream an approved project into a new local ZIP without opening or running any of its contents. */
public final class ProjectZip {
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern INVALID = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}<>:\"\\\\|?*]|[. ]$");
    private static final Pattern DEVICE = Pattern.compile(
            "(?i)con|prn|aux|nul|clock\\$|conin\\$|conout\\$|(?:com|lpt)[0-9¹²³]");
    private static final String EMPTY = HexFormat.of().formatHex(SnapshotZip.sha256().digest());

    private ProjectZip() {}

    /** Write one file's bytes during this call. Directories have no content callback. */
    @FunctionalInterface
    public interface Content {
        void write(String name, OutputStream out) throws IOException;
    }

    private record Member(String name, String digest) {}
    private record Part(String spelling, Map<String, Part> children) {}

    /** Preserve manifest order, including explicit directories ending in '/' with the empty digest. */
    public static void write(Path target, Map<String, String> expected, Content source) throws IOException {
        checkCancelled();
        if (target == null || !target.isAbsolute() || target.getParent() == null || source == null) {
            throw new IOException("请选择本机目录下的新 ZIP 文件。");
        }
        var members = manifest(expected);
        Path parent = target.getParent();
        var directory = RecoveryFiles.inspect(parent);
        if (!directory.attributes().isDirectory()) throw new IOException("请选择已有的本机目录。");
        ReproductionBundle.checkArchiveName(target);
        Path staged = Files.createTempFile(parent, ".project-", ".tmp");
        var owned = RecoveryFiles.inspect(staged);
        boolean linked = false;
        try {
            byte[] archive = generate(staged, members, source);
            var before = RecoveryFiles.inspect(staged);
            if (!owned.key().equals(before.key())) throw new IOException();
            verify(staged, members, archive);
            if (!directory.key().equals(RecoveryFiles.fileKey(parent))) throw new IOException();
            ReproductionBundle.checkArchiveName(target);
            var after = RecoveryFiles.inspect(staged);
            if (!owned.key().equals(after.key()) || before.attributes().size() != after.attributes().size()
                    || !before.attributes().lastModifiedTime().equals(after.attributes().lastModifiedTime())) {
                throw new IOException("工程 ZIP 在核对时发生变化。");
            }
            checkCancelled();
            // ATOMIC_MOVE may replace an existing file. Windows' same-directory move refuses
            // replacement. On POSIX, create the new name atomically without a check/rename race.
            if (File.separatorChar == '\\') Files.move(staged, target);
            else {
                Files.createLink(target, staged);
                linked = true;
            }
        } finally {
            // After a successful POSIX link the inode has two names until we remove our own.
            if (directory.key().equals(RecoveryFiles.fileKey(parent)) && Files.exists(staged, NOFOLLOW_LINKS)
                    && (linked ? owned.attributes().fileKey().equals(RecoveryFiles.attributes(staged).fileKey())
                    : owned.key().equals(RecoveryFiles.fileKey(staged)))) Files.delete(staged);
        }
    }

    private static List<Member> manifest(Map<String, String> expected) throws IOException {
        if (expected == null || expected.isEmpty()) throw new IOException("工程清单为空。");
        var members = new ArrayList<Member>();
        var root = new TreeMap<String, Part>(String.CASE_INSENSITIVE_ORDER);
        for (var item : expected.entrySet()) {
            String name = item.getKey(), digest = item.getValue();
            // A ZIP central directory record also needs its 46-byte fixed header.
            if (name == null || name.getBytes(UTF_8).length > 65535 - 46 || digest == null
                    || !HASH.matcher(digest).matches() || name.endsWith("/") && !EMPTY.equals(digest)) {
                throw new IOException("工程清单中的路径或摘要无效。");
            }
            Map<String, Part> folder = root;
            String[] parts = name.split("/", -1);
            int count = parts.length - (name.endsWith("/") ? 1 : 0);
            for (int i = 0; i < count; i++) {
                String part = parts[i];
                int dot = part.indexOf('.');
                if (part.isBlank() || part.getBytes(UTF_8).length > 255 || INVALID.matcher(part).find()
                        || DEVICE.matcher((dot < 0 ? part : part.substring(0, dot)).stripTrailing()).matches()) {
                    throw new IOException("工程文件名不能安全地跨平台使用。");
                }
                // Check shared ancestors too. A directory may be declared after its first child.
                boolean directory = i < parts.length - 1;
                String key = Normalizer.normalize(part, Normalizer.Form.NFC);
                Part prior = folder.get(key);
                if (prior == null) {
                    prior = new Part(part, directory ? new TreeMap<>(String.CASE_INSENSITIVE_ORDER) : null);
                    folder.put(key, prior);
                } else if (!directory || prior.children == null || !prior.spelling.equals(part)) {
                    throw new IOException("工程内存在重名路径或文件与目录冲突。");
                }
                folder = prior.children;
            }
            members.add(new Member(name, digest));
        }
        return members;
    }

    private static byte[] generate(Path path, List<Member> members, Content source) throws IOException {
        var archive = SnapshotZip.sha256();
        try (var out = new BufferedOutputStream(Files.newOutputStream(path, WRITE, NOFOLLOW_LINKS));
             var zip = new ZipOutputStream(new DigestOutputStream(out, archive), UTF_8)) {
            for (var member : members) {
                checkCancelled();
                var entry = new ZipEntry(member.name);
                entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
                if (entry.isDirectory()) {
                    entry.setMethod(ZipEntry.STORED);
                    entry.setSize(0);
                    entry.setCrc(0);
                }
                zip.putNextEntry(entry);
                if (!entry.isDirectory()) {
                    var digest = SnapshotZip.sha256();
                    try (var content = new EntryStream(new DigestOutputStream(zip, digest))) {
                        source.write(member.name, content);
                    }
                    checkCancelled();
                    if (!member.digest.equals(HexFormat.of().formatHex(digest.digest()))) {
                        throw new IOException("工程材料与核对时的摘要不符，请重新核对。");
                    }
                }
                zip.closeEntry();
            }
        }
        return archive.digest();
    }

    // A callback can close its own stream, but cannot close the archive or write into the next entry.
    private static final class EntryStream extends OutputStream {
        private OutputStream entry;

        EntryStream(OutputStream entry) { this.entry = entry; }

        private OutputStream active() throws IOException {
            checkCancelled();
            if (entry == null) throw new IOException("本条工程文件已写完。");
            return entry;
        }

        @Override public void write(int value) throws IOException { active().write(value); }
        @Override public void write(byte[] data, int from, int length) throws IOException {
            active().write(data, from, length);
        }
        @Override public void flush() throws IOException { active().flush(); }
        @Override public void close() { entry = null; }
    }

    private static void verify(Path path, List<Member> members, byte[] generated) throws IOException {
        var archive = SnapshotZip.sha256();
        byte[] buffer = new byte[64 * 1024];
        try (var in = new DigestInputStream(Files.newInputStream(path, NOFOLLOW_LINKS), archive);
             var zip = new ZipInputStream(in, UTF_8)) {
            for (var member : members) {
                checkCancelled();
                var entry = zip.getNextEntry();
                if (entry == null || !entry.getName().equals(member.name)) throw new IOException("工程 ZIP 清单不符。");
                var digest = SnapshotZip.sha256();
                for (int n; (n = zip.read(buffer)) >= 0;) {
                    checkCancelled();
                    digest.update(buffer, 0, n);
                }
                if (!member.digest.equals(HexFormat.of().formatHex(digest.digest()))) {
                    throw new IOException("工程材料与核对时的摘要不符，请重新核对。");
                }
            }
            if (zip.getNextEntry() != null) throw new IOException("工程 ZIP 中存在清单外文件。");
            // Bytes buffered by ZipInputStream have already crossed the digest stream.
            // Consume the remaining central directory and any unexpected trailing bytes too.
            while (in.read(buffer) >= 0) checkCancelled();
        }
        if (!java.util.Arrays.equals(generated, archive.digest())) throw new IOException("工程 ZIP 在核对时发生变化。");
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消导出工程。");
    }
}
