package com.xenoamess.cyan_potion.laevateinn.dispatch;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Keeps the latest Codex discussion receipt per registration and paper. No manuscript or credentials
 * are stored here. A lost connection leaves the receipt pending across application restarts.
 */
public final class DiscussionLedger {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS);
    private static final Pattern PAPER_ID = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private static final Object WRITERS = new Object();
    private final Path root;

    private enum Status { PENDING, RESOLVED }
    private record Receipt(UUID owner, String paperId, UUID requestId, Status status) {}

    /** Uses the private desktop profile. Construction does not write any files. */
    public DiscussionLedger(Path profile) {
        root = profile.toAbsolutePath().normalize().resolve("dispatch");
    }

    /** Returns the request awaiting reconciliation for this registration and paper, if any. */
    public Optional<UUID> pending(UUID owner, String paperId) throws IOException {
        Receipt receipt = read(path(owner, paperId), owner, paperId);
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

    private static Receipt read(Path file, UUID owner, String paperId) throws IOException {
        if (Files.notExists(file)) return null;
        Receipt current = JSON.readValue(Files.readAllBytes(file), Receipt.class);
        if (current == null || !owner.equals(current.owner) || !paperId.equals(current.paperId)
                || current.requestId == null || current.status == null) {
            throw new IOException("讨论记录不完整或归属不匹配，请核对原始记录。");
        }
        return current;
    }

    private void update(Receipt next) throws IOException {
        Path file = path(next.owner, next.paperId);
        // File locks exclude other processes, but overlapping locks in the same JVM would throw.
        synchronized (WRITERS) {
            Files.createDirectories(file.getParent());
            try (var channel = FileChannel.open(root.resolve("discussions.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var _ = channel.lock()) {
                Receipt current = read(file, next.owner, next.paperId);
                if (next.status == Status.PENDING) {
                    if (current != null && current.status == Status.PENDING) {
                        throw new IOException("此账号在本篇还有待核对的讨论，未重复发送。");
                    }
                } else if (current == null || !current.requestId.equals(next.requestId)) {
                    throw new IOException("讨论请求编号不匹配，未更改当前记录。");
                } else if (current.status == Status.RESOLVED) {
                    return;
                }
                Path temp = Files.createTempFile(file.getParent(), "receipt-", ".tmp");
                try {
                    Files.write(temp, JSON.writeValueAsBytes(next), StandardOpenOption.WRITE, StandardOpenOption.SYNC);
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
        }
    }
}
