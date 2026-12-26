package com.xenoamess.cyan_potion.laevateinn.dispatch;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Keeps the latest Codex discussion receipt per registration and paper. No manuscript or credentials
 * are stored here. A lost connection leaves the receipt pending across application restarts.
 */
public final class DiscussionLedger {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern PAPER_ID = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private static final int MAX_RECEIPT_BYTES = 4096;
    private static final long LOCK_WAIT_NANOS = TimeUnit.SECONDS.toNanos(2);
    private final Path root;

    private enum Status { PENDING, RESOLVED }
    private record Receipt(UUID owner, String paperId, UUID requestId, Status status) {}
    private record Snapshot(Receipt primary, Receipt pending) {
        Receipt current() {
            return pending != null ? pending : primary;
        }
    }

    /** Uses the private desktop profile. Construction does not write any files. */
    public DiscussionLedger(Path profile) {
        root = profile.toAbsolutePath().normalize().resolve("dispatch");
    }

    /** Returns the request awaiting reconciliation for this registration and paper, if any. */
    public Optional<UUID> pending(UUID owner, String paperId) throws IOException {
        Receipt receipt = snapshot(path(owner, paperId), owner, paperId).current();
        return receipt != null && receipt.status == Status.PENDING
                ? Optional.of(receipt.requestId) : Optional.empty();
    }

    /** Persist before dispatch. Pass the returned ID to Codex and never resend a pending request. */
    public UUID begin(UUID owner, String paperId) throws IOException {
        UUID requestId = UUID.randomUUID();
        update(new Receipt(owner, paperId, requestId, Status.PENDING));
        return requestId;
    }

    /** Call only on a confirmed outcome or explicit player reconciliation. Stale receipts are rejected. */
    public void resolve(UUID owner, String paperId, UUID requestId) throws IOException {
        if (requestId == null) throw new IOException("缺少讨论请求编号。");
        update(new Receipt(owner, paperId, requestId, Status.RESOLVED));
    }

    private Path path(UUID owner, String paperId) throws IOException {
        if (owner == null || paperId == null || !PAPER_ID.matcher(paperId).matches()) {
            throw new IOException("请核对讨论所属账号和论文编号。");
        }
        return root.resolve(owner.toString()).resolve("paper-" + paperId + ".json");
    }

    // A partial restore of the latest JSON must not turn a still-unconfirmed delivery into a
    // fresh send. Keep a second claim only while pending. Old, single-file profiles remain valid.
    private static Path claim(Path file) {
        return file.resolveSibling(file.getFileName() + ".pending");
    }

    private static Snapshot snapshot(Path file, UUID owner, String paperId) throws IOException {
        Receipt primary = read(file, owner, paperId);
        Receipt pending = read(claim(file), owner, paperId);
        if (pending != null && (pending.status != Status.PENDING
                || primary != null && primary.status == Status.PENDING && !primary.equals(pending))) {
            throw new IOException("同一篇的讨论记录不一致，请核对各次请求编号。");
        }
        return new Snapshot(primary, pending);
    }

    private static Receipt read(Path file, UUID owner, String paperId) throws IOException {
        try {
            // Only an initially absent record permits a new dispatch. A failed read must block it.
            try {
                RecoveryFiles.attributes(file);
            } catch (NoSuchFileException absent) {
                return null;
            }
            var node = JSON.readTree(RecoveryFiles.read(file, MAX_RECEIPT_BYTES));
            if (node != null && node.isObject() && node.size() == 4 && owner.toString().equals(node.path("owner").textValue())
                    && paperId.equals(node.path("paperId").textValue())) {
                String raw = node.path("requestId").asText("");
                UUID id = UUID.fromString(raw);
                if (id.toString().equals(raw)) {
                    return new Receipt(owner, paperId, id, Status.valueOf(node.path("status").asText("")));
                }
            }
        } catch (IOException | IllegalArgumentException invalid) {
            // A parser diagnostic can contain private text from a damaged or substituted file.
        }
        throw new IOException("讨论记录损坏、不可读取或归属不匹配，请核对原始记录。");
    }

    private static Object folder(Path directory) throws IOException {
        try {
            if (!RecoveryFiles.attributes(directory).isDirectory()) throw new IOException("讨论目录无效。");
        } catch (NoSuchFileException absent) {
            // attributes checked all existing ancestors before any directories are created.
            Files.createDirectories(directory);
        }
        return RecoveryFiles.fileKey(directory);
    }

    private static void checkKey(Path path, Object expected) throws IOException {
        if (!expected.equals(RecoveryFiles.fileKey(path))) throw new IOException("讨论记录位置已变化，操作中止。");
    }

    private static IOException busy() {
        return new IOException("讨论记录正被其他窗口使用，请稍后核对。");
    }

    // All versions use discussions.lock. An older whole-file lock still excludes every
    // writer. Collisions between slots only serialize unrelated writers. Use a common
    // slot for paper IDs differing in case on Windows.
    static long slot(UUID owner, String paperId) {
        return Integer.toUnsignedLong((owner + "/" + paperId.toLowerCase(Locale.ROOT)).hashCode());
    }

    // On some platforms closing *any* channel on the same file releases the process's
    // other range locks. Share one channel until the last active or waiting writer exits.
    private static final class LockFile implements AutoCloseable {
        private static final Map<Object, LockFile> ACTIVE = new HashMap<>();
        private final Object key;
        private final FileChannel channel;
        private int writers;

        private LockFile(Path file, Object key) throws IOException {
            this.key = key;
            channel = FileChannel.open(file, LinkOption.NOFOLLOW_LINKS, StandardOpenOption.WRITE);
        }

        static synchronized LockFile open(Path file, Object key) throws IOException {
            LockFile shared = ACTIVE.get(key);
            if (shared == null) {
                shared = new LockFile(file, key);
                ACTIVE.put(key, shared);
            }
            shared.writers++;
            return shared;
        }

        @Override public void close() throws IOException {
            synchronized (LockFile.class) {
                if (--writers == 0) {
                    ACTIVE.remove(key);
                    channel.close();
                }
            }
        }
    }

    private static InterruptedIOException cancelled() {
        Thread.currentThread().interrupt();
        return new InterruptedIOException("已取消等待讨论记录。");
    }

    // Reconciliation runs on the game thread. A suspended peer can hold its file lock indefinitely.
    private static FileLock acquire(FileChannel channel, long position) throws IOException {
        long start = System.nanoTime();
        try {
            do {
                if (Thread.currentThread().isInterrupted()) throw cancelled();
                try {
                    FileLock lock = channel.tryLock(position, 1, false);
                    if (lock != null) return lock;
                } catch (OverlappingFileLockException overlap) {
                    // A writer in this JVM holds this slot. Use the same bounded wait.
                }
                Thread.sleep(20);
            } while (System.nanoTime() - start < LOCK_WAIT_NANOS);
        } catch (InterruptedException interrupted) {
            throw cancelled();
        }
        throw busy();
    }

    private void update(Receipt next) throws IOException {
        Path file = path(next.owner, next.paperId);
        if (Thread.currentThread().isInterrupted()) throw cancelled();
        Path directory = file.getParent();
        Object directoryKey = folder(directory);
        Path lock = root.resolve("discussions.lock");
        try {
            Files.createFile(lock);
        } catch (java.nio.file.FileAlreadyExistsException existing) {
            // Other processes use this persistent lock. Validate its identity before opening.
        }
        Object lockKey = RecoveryFiles.fileKey(lock);
        try (var shared = LockFile.open(lock, lockKey);
             var _ = acquire(shared.channel, slot(next.owner, next.paperId))) {
            checkKey(lock, lockKey);
            checkKey(directory, directoryKey);
            Snapshot before = snapshot(file, next.owner, next.paperId);
            Receipt current = before.current();
            if (next.status == Status.PENDING) {
                if (current != null && current.status == Status.PENDING) {
                    throw new IOException("此账号在本篇还有待核对的讨论，未重复发送。");
                }
                // A crash between these two writes leaves the request ID available for review.
                replace(claim(file), null, next, directoryKey, lock, lockKey);
            } else if (current == null || !current.requestId.equals(next.requestId)) {
                throw new IOException("讨论请求编号不匹配，未更改当前记录。");
            } else if (current.status == Status.RESOLVED) {
                return;
            }
            replace(file, before.primary, next, directoryKey, lock, lockKey);
            if (next.status == Status.RESOLVED && before.pending != null) {
                // Retain the claim until the confirmed outcome is durable. Never clear a later ID.
                checkKey(directory, directoryKey);
                checkKey(lock, lockKey);
                if (!new Snapshot(next, before.pending).equals(snapshot(file, next.owner, next.paperId))) {
                    throw new IOException("讨论记录已在外部改变，请重新核对。");
                }
                Files.delete(claim(file));
            }
        }
    }

    private static void replace(Path file, Receipt current, Receipt next, Object directoryKey,
                                Path lock, Object lockKey) throws IOException {
        Path directory = file.getParent();
        checkKey(directory, directoryKey);
        Path temp = Files.createTempFile(directory, "receipt-", ".tmp");
        boolean moved = false;
        try {
            Object tempKey = RecoveryFiles.fileKey(temp);
            Files.write(temp, JSON.writeValueAsBytes(next), LinkOption.NOFOLLOW_LINKS,
                    StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            if (!Objects.equals(current, read(file, next.owner, next.paperId))) {
                throw new IOException("讨论记录已在外部改变，请重新核对。");
            }
            checkKey(directory, directoryKey);
            checkKey(lock, lockKey);
            checkKey(temp, tempKey);
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            moved = true;
        } finally {
            if (!moved) {
                checkKey(directory, directoryKey);
                Files.deleteIfExists(temp);
            }
        }
    }
}
