package com.xenoamess.cyan_potion.laevateinn.storage;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/**
 * Read-only verification for interrupted saves and explicit checks of committed evidence.
 * The desk disables auto-GC. If objects have since been packed, report an uncertain result.
 * Reading the shelf must never invoke Git or update its index.
 */
final class PaperCommit {
    private static final HexFormat HEX = HexFormat.of();
    private static final int METADATA_BUDGET = 8 << 20;
    private static final int BLOCK = 64 * 1024;
    private final Path root;
    private final String tip, current, previous;
    private final Map<String, byte[]> trees = new HashMap<>();
    private int remaining = METADATA_BUDGET;

    PaperCommit(Path root, String subject) throws IOException {
        this.root = root;
        tip = head();
        String commit = new String(object(tip, "commit"), UTF_8);
        String[] parts = commit.split("\n", 5);
        require(parts.length == 5 && parts[0].matches("tree [0-9a-f]{40}"));
        current = parts[0].substring(5);
        if (subject == null) {
            previous = null; // Only the current tree is needed to confirm a still-published prior state.
            return;
        }
        require(parts[1].matches("parent [0-9a-f]{40}")
                && parts[2].startsWith("author Research Desk <desk@example.invalid> ")
                && parts[3].startsWith("committer Research Desk <desk@example.invalid> ")
                && parts[4].equals("\n" + subject + "\n"));
        String parent = new String(object(parts[1].substring(7), "commit"), UTF_8);
        require(parent.startsWith("tree ") && parent.indexOf('\n') == 45);
        previous = parent.substring(5, 45);
        require(previous.matches("[0-9a-f]{40}"));
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("无法核对该文件与本地 Git 提交");
    }

    private String head() throws IOException {
        require(RecoveryFiles.attributes(root).isDirectory());
        for (String marker : new String[]{"refs/heads/master.lock", "HEAD.lock", "index.lock", "packed-refs.lock",
                "commondir", "objects/info/alternates", "MERGE_HEAD", "CHERRY_PICK_HEAD", "REVERT_HEAD",
                "rebase-apply", "rebase-merge", "sequencer"}) {
            require(Files.notExists(PaperStore.inside(root, ".git/" + marker), NOFOLLOW_LINKS));
        }
        require(PaperGit.CONFIG.equals(new String(RecoveryFiles.read(root.resolve(".git/config"), 1024), UTF_8)));
        require("ref: refs/heads/master\n".equals(new String(RecoveryFiles.read(root.resolve(".git/HEAD"), 64), UTF_8)));
        String ref = new String(RecoveryFiles.read(root.resolve(".git/refs/heads/master"), 64), UTF_8);
        require(ref.matches("[0-9a-f]{40}\n"));
        return ref.substring(0, 40);
    }

    void finish() throws IOException {
        require(tip.equals(head()));
    }

    /** The desk writes linear history. Once a workflow appears it must never disappear. */
    void history(String path, byte[] expected, PaperStore.WorkflowHistory check) throws IOException {
        String revision = tip;
        String anchor = tip;
        String previousTree = null;
        String previousBlob = null;
        boolean beforeOpening = false;
        for (long depth = 0; ; depth++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            // Brent's cycle check retains one ID instead of a set of every commit visited.
            if (depth != 0) {
                require(!revision.equals(anchor));
                if (Long.bitCount(depth) == 1) anchor = revision;
            }
            // Account only for the current commit and its tree path. Never retain older trees.
            remaining = METADATA_BUDGET;
            String[] lines = new String(object(revision, "commit"), UTF_8).split("\n", 4);
            require(lines.length == 4 && lines[0].matches("tree [0-9a-f]{40}"));
            String tree = lines[0].substring(5);
            if (!tree.equals(previousTree)) trees.clear();
            previousTree = tree;
            String checkpoint = blob(tree, path);
            if (checkpoint == null) {
                require(depth != 0 || expected == null);
                beforeOpening = true;
            } else {
                require(!beforeOpening);
                if (depth == 0) {
                    require(expected != null);
                    readCheckpoint(checkpoint, expected);
                } else if (!checkpoint.equals(previousBlob)) {
                    check.earlier(readCheckpoint(checkpoint, null));
                }
                previousBlob = checkpoint;
            }
            if (lines[1].startsWith("author ")) {
                require(beforeOpening); // The original workspace commit predates the workflow.
                return;
            }
            require(lines[1].matches("parent [0-9a-f]{40}") && lines[2].startsWith("author "));
            revision = lines[1].substring(7);
        }
    }

    private static MessageDigest hash(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private Path objectPath(String id) {
        return root.resolve(".git/objects").resolve(id.substring(0, 2)).resolve(id.substring(2));
    }

    private byte[] object(String id, String type) throws IOException {
        Path file = objectPath(id);
        int max = Math.min(remaining, type.equals("commit") ? 16384 : 2 << 20);
        var data = RecoveryFiles.read(file, max + 4096);
        try (var input = new InflaterInputStream(new ByteArrayInputStream(data))) {
            byte[] raw = input.readNBytes(max + 1);
            require(raw.length <= max && HEX.formatHex(hash("SHA-1").digest(raw)).equals(id));
            remaining -= raw.length;
            int split = end(raw, 0, 0);
            require(new String(raw, 0, split, UTF_8).equals(type + " " + (raw.length - split - 1)));
            return Arrays.copyOfRange(raw, split + 1, raw.length);
        }
    }

    // Parse the canonical Git blob header without allocating from an untrusted declaration.
    private static int blobSize(InputStream input) throws IOException {
        require(Arrays.equals("blob ".getBytes(UTF_8), input.readNBytes(5)));
        int digit = input.read();
        require(digit >= '0' && digit <= '9');
        long size = digit - '0';
        while ((digit = input.read()) != 0) {
            require(size != 0 && digit >= '0' && digit <= '9');
            size = size * 10 + digit - '0';
            require(size <= Integer.MAX_VALUE);
        }
        return (int) size;
    }

    // Match the tip in blocks. For a large historical blob, verify the expanded size and hash
    // before allocating a single result array. Verify the second pass too, before exposing bytes.
    private byte[] readCheckpoint(String id, byte[] expected) throws IOException {
        Path file = objectPath(id);
        var before = RecoveryFiles.inspect(file);
        require(before.attributes().isRegularFile());
        byte[] bytes = expected;
        while (true) {
            var digest = hash("SHA-1");
            try (var inflater = new Inflater();
                 var raw = Files.newInputStream(file, NOFOLLOW_LINKS);
                 var input = new DigestInputStream(new InflaterInputStream(raw, inflater, BLOCK), digest)) {
                int length = blobSize(input);
                require(before.attributes().size() <= length + Math.max(1L << 20, length >>> 6));
                if (bytes != null) require(length == bytes.length);
                if (bytes == null && length <= BLOCK) bytes = new byte[length];
                if (expected == null && bytes != null) {
                    require(input.readNBytes(bytes, 0, length) == length);
                } else {
                    require(length <= Runtime.getRuntime().maxMemory());
                    byte[] block = new byte[Math.min(length, BLOCK)];
                    for (int at = 0; at < length;) {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                        int n = input.read(block, 0, Math.min(length - at, block.length));
                        require(n > 0 && (expected == null || Arrays.equals(expected, at, at + n, block, 0, n)));
                        at += n;
                    }
                }
                require(input.read() == -1 && inflater.finished() && inflater.getBytesRead() == before.attributes().size()
                        && HEX.formatHex(digest.digest()).equals(id));
                var after = RecoveryFiles.inspect(file);
                require(before.key().equals(after.key()) && before.attributes().size() == after.attributes().size()
                        && before.attributes().lastModifiedTime().equals(after.attributes().lastModifiedTime()));
                if (bytes != null) return bytes;
                bytes = new byte[length];
            } catch (OutOfMemoryError unavailable) {
                throw new IOException("本机内存不足，无法完整核对历史研究记录。", unavailable);
            }
        }
    }

    private static int end(byte[] bytes, int start, int delimiter) throws IOException {
        for (int i = start; i < bytes.length; i++) if (bytes[i] == delimiter) return i;
        throw new IOException("本地历史结构不完整");
    }

    // Let only the caller's validated target components select entries. Git names never become paths.
    private String blob(String tree, String relative) throws IOException {
        String[] parts = relative.split("/");
        require(parts.length <= 64);
        for (int n = 0; n < parts.length; n++) {
            byte[] entries = trees.get(tree);
            if (entries == null) {
                entries = object(tree, "tree");
                trees.put(tree, entries);
            }
            String found = null;
            byte[] name = parts[n].getBytes(UTF_8);
            for (int at = 0; at < entries.length;) {
                int space = end(entries, at, ' ');
                int zero = end(entries, space + 1, 0);
                require(zero + 21 <= entries.length);
                if (Arrays.equals(name, 0, name.length, entries, space + 1, zero)) {
                    String mode = new String(entries, at, space - at, UTF_8);
                    require(found == null && mode.equals(n == parts.length - 1 ? "100644" : "40000"));
                    found = HEX.formatHex(entries, zero + 1, zero + 21);
                }
                at = zero + 21;
            }
            if (found == null) return null;
            tree = found;
        }
        return tree;
    }

    void before(String relative, Path file, String expected) throws IOException {
        require(previous != null);
        String object = blob(previous, relative);
        if (file == null) require(object == null);
        else check(relative, file, object, expected);
    }

    void stillPublished(String relative, Path prior, String expected) throws IOException {
        String object = blob(current, relative);
        if (prior == null) require(object == null);
        else check(relative, prior, object, expected);
    }

    String after(String relative, String expected) throws IOException {
        return check(relative, PaperStore.inside(root, relative), blob(current, relative), expected);
    }

    // Match the exact bytes both to the Git blob referenced by its tree and to the game manifest.
    private String check(String relative, Path file, String blob, String expected) throws IOException {
        require(blob != null);
        Path object = objectPath(blob);
        Object objectKey = RecoveryFiles.fileKey(object);
        Object key = RecoveryFiles.fileKey(file);
        long length = Files.size(file);
        // Bound compressed input by the actual file plus room for the Git header and zlib
        // overhead. Compare the expanded bytes in blocks, never inflate a second full copy.
        require(length <= PaperStore.committedLimit(relative)
                && Files.size(object) <= length + Math.max(1L << 20, length >>> 6));
        var git = hash("SHA-1");
        var digest = hash("SHA-256");
        byte[] header = ("blob " + length + "\0").getBytes(UTF_8);
        git.update(header);
        long count = 0;
        try (var stored = new InflaterInputStream(new BufferedInputStream(
                     Files.newInputStream(object, NOFOLLOW_LINKS), 64 * 1024));
             var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            require(Arrays.equals(header, stored.readNBytes(header.length)));
            byte[] block = new byte[16384];
            byte[] copy = new byte[block.length];
            for (int n; (n = in.read(block)) >= 0;) {
                count += n;
                require(count <= length && stored.readNBytes(copy, 0, n) == n
                        && Arrays.equals(block, 0, n, copy, 0, n));
                git.update(block, 0, n);
                digest.update(block, 0, n);
            }
            require(stored.read() == -1 && objectKey.equals(RecoveryFiles.fileKey(object)));
        }
        String actual = HEX.formatHex(digest.digest());
        require(count == length && key.equals(RecoveryFiles.fileKey(file))
                && HEX.formatHex(git.digest()).equals(blob) && (expected == null || actual.equals(expected)));
        return actual;
    }
}
