package com.xenoamess.cyan_potion.laevateinn.publication;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Confirmation;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Plan;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Receipt;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Review;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Durable release checkpoints for one player's edition. A new account or changed file cannot
 * bypass an existing reservation on the same site. Opening a journal never performs a request.
 */
public final class PublicationJournal {
    /** Safe next action inferred from the last durable checkpoint. */
    public enum Recovery {
        /** No attempt or the last creation was explicitly denied. Requires a fresh confirmation. */
        CONFIRM_NEW,
        /** Unknown creation result. Locate the draft on Zenodo before proceeding. */
        LOCATE_DRAFT,
        /** Inspect the known draft and any upload that may have completed. */
        INSPECT_DRAFT,
        /** The upload was acknowledged. Inspect its files and metadata. */
        INSPECT_UPLOAD,
        /** Publication may have succeeded. Check anonymously without resending. */
        CHECK_PUBLICATION,
        /** Publication was accepted. Check only for the public record and DOI. */
        CHECK_DOI,
        /** The verified edition can be opened without a request. */
        OPEN_RECORD
    }

    /**
     * A local checkpoint.
     * @param recordedAt local observation time
     * @param receipt corresponding progress or verified record
     * @param supplementSha256 digest of this attempt's research.zip, empty for PDF-only attempts
     */
    public record Checkpoint(Instant recordedAt, Receipt receipt, String supplementSha256) {
        /** A checkpoint from a PDF-only publication. */
        public Checkpoint(Instant recordedAt, Receipt receipt) {
            this(recordedAt, receipt, "");
        }

        private void checkSupplement(String digest) throws IOException {
            if (!supplementSha256.equals(digest)) {
                throw new IOException("research.zip 与本版发布记录不符，请核对原附件，勿重复提交。");
            }
        }
    }

    // Format 2 adds only the archive digest to these fields. Never serialize a client or raw identifier.
    private record Entry(int format, long millis, String binding, Stage stage, long depositId,
                         String doi, String conceptDoi) {
    }

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .build();
    private static final String CHECK_ORIGINAL = "发布日志无法核对。请保留日志，在原账号核查草稿与公开记录，勿重复提交。";
    private static final int MAX_BYTES = 16 * 1024;
    // Even in format 2, five progress rows under 300 bytes and one verified row under 360 fit.
    private static final int RELEASE_BYTES = 2 * 1024;
    // Opening a second channel in this JVM can release the first channel's lock when closed.
    // Serialize only individual local reads and appends, never callbacks or network requests.
    private static final Object[] GUARDS = new Object[64];
    static {
        Arrays.setAll(GUARDS, ignored -> new Object());
    }
    private static final long LOCK_WAIT_NANOS = TimeUnit.SECONDS.toNanos(2);
    private final Path file;
    private final Object guard;
    private final Object directoryKey;
    private final Site site;
    private final String paperId;
    private final String version;
    private final String sha256;
    private final String pdfBinding;
    // A disappearing log is an unresolved release even if the next filesystem read reports "absent".
    private volatile boolean observed;

    /**
     * Selects an edition within an authorized, player-specific local journal directory.
     * @param directory private journal directory outside paper repositories
     * @param accountId stable local account identifier independent of the access token
     * @param site intended Zenodo site
     * @param paperId permanent local paper identifier
     * @param version local edition identifier
     * @param sha256 digest from the displayed plan
     * @throws IOException if the journal directory is unavailable
     */
    public PublicationJournal(Path directory, String accountId, Site site, String paperId, String version,
                              String sha256) throws IOException {
        this.site = Objects.requireNonNull(site);
        this.paperId = identifier(paperId);
        this.version = identifier(version);
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("需要本版 PDF 的 SHA-256 摘要。");
        }
        this.sha256 = sha256;
        String edition = hash(site.name(), this.paperId, this.version);
        pdfBinding = hash(edition, identifier(accountId), sha256);
        Path root = directory.toAbsolutePath().normalize();
        try {
            // Check existing ancestors before creating the first missing component.
            try {
                RecoveryFiles.attributes(root);
            } catch (NoSuchFileException missing) {
                Files.createDirectories(root);
            }
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
            directoryKey = RecoveryFiles.fileKey(root);
            file = root.resolve(edition + ".jsonl");
            guard = GUARDS[Math.floorMod(file.hashCode(), GUARDS.length)];
            observed = !Files.notExists(file, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | SecurityException unsafe) {
            throw new IOException("无法核对本机玩家档案目录。请检查原目录及其权限，勿重复提交。");
        }
    }

    // The user can move or restore a profile while a remote request is in flight. A path alone
    // cannot identify its owner. A second hard link would also expose any appended checkpoint.
    private void checkStorage(boolean existingFile) throws IOException {
        try {
            if (!directoryKey.equals(RecoveryFiles.fileKey(file.getParent()))) throw new IOException();
            if (existingFile) RecoveryFiles.fileKey(file);
        } catch (IOException | SecurityException unsafe) {
            throw new IOException(CHECK_ORIGINAL);
        }
    }

    /**
     * Determines the next action without resuming a write.
     * @return safe recovery action
     * @throws IOException if prior attempts cannot be safely established
     */
    public Recovery recovery() throws IOException {
        return recovery(history());
    }

    /**
     * Reads the active reservation or published edition without contacting Zenodo.
     * @return the reviewed research.zip SHA-256, empty for PDF-only or no active attempt
     * @throws IOException if the journal cannot be validated
     */
    public String supplementSha256() throws IOException {
        var records = history();
        return recovery(records) == Recovery.CONFIRM_NEW ? "" : records.getLast().supplementSha256;
    }

    private static Recovery recovery(List<Checkpoint> records) {
        if (records.isEmpty()) {
            return Recovery.CONFIRM_NEW;
        }
        return switch (records.getLast().receipt.stage()) {
            case CREATE_REJECTED -> Recovery.CONFIRM_NEW;
            case CREATING -> Recovery.LOCATE_DRAFT;
            case DRAFT -> Recovery.INSPECT_DRAFT;
            case UPLOADED -> Recovery.INSPECT_UPLOAD;
            case PUBLISHING -> Recovery.CHECK_PUBLICATION;
            case PENDING -> Recovery.CHECK_DOI;
            case VERIFIED -> Recovery.OPEN_RECORD;
        };
    }

    /**
     * Replays and validates all persisted checkpoints. An empty or torn file blocks a new release.
     * @return immutable history in write order, empty only if no attempt exists
     * @throws IOException if the journal is unavailable, inconsistent or bound to another account or PDF
     */
    public List<Checkpoint> history() throws IOException {
        synchronized (guard) {
            return readHistory();
        }
    }

    private List<Checkpoint> readHistory() throws IOException {
        checkStorage(false);
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
             var ignored = acquire(channel, true)) {
            return read(channel);
        } catch (NoSuchFileException absent) {
            checkStorage(false);
            if (observed) {
                throw new IOException(CHECK_ORIGINAL);
            }
            return List.of();
        } catch (IOException failed) {
            // Never expose parser excerpts, private paths or guessed remote identifiers.
            throw new IOException(CHECK_ORIGINAL);
        }
    }

    // Windows refuses a read during another process's exclusive checkpoint. A competing
    // reservation can briefly hold that lock even when it will be rejected as stale.
    private FileLock acquire(FileChannel channel, boolean shared) throws IOException {
        observed = true;
        Object key = RecoveryFiles.fileKey(file);
        long start = System.nanoTime();
        do {
            if (Thread.currentThread().isInterrupted()) throw new IOException(CHECK_ORIGINAL);
            try {
                FileLock lock = channel.tryLock(0, Long.MAX_VALUE, shared);
                if (lock != null) {
                    checkStorage(false);
                    if (!key.equals(RecoveryFiles.fileKey(file))) throw new IOException(CHECK_ORIGINAL);
                    return lock;
                }
            } catch (OverlappingFileLockException busy) {
                // A different local file user holds the lock. Wait just as for a peer JVM.
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new IOException(CHECK_ORIGINAL);
            }
        } while (System.nanoTime() - start < LOCK_WAIT_NANOS);
        throw new IOException(CHECK_ORIGINAL);
    }

    /**
     * Performs an initial release without a prior attempt. A fresh confirmation after access denial
     * must include the reviewed journal history. Checkpoints are forced to disk before control returns
     * to the client, including the reservations before both non-repeatable requests.
     * @param client session for the selected account and site
     * @param plan reviewed preview
     * @param review local evidence for that version
     * @param confirmation explicit public release action
     * @return publication receipt
     * @throws IOException if an earlier attempt is unresolved or published, persistence fails or the client stops
     */
    public Receipt publish(ZenodoClient client, Plan plan, Review review, Confirmation confirmation) throws IOException {
        return publish(client, plan, review, confirmation, List.of());
    }

    /**
     * A fresh confirmation following explicit denial can select a new archive. Its history must
     * still include the exact files of every previously denied attempt.
     * @param client session for the selected account and site
     * @param plan reviewed preview
     * @param review evidence for the confirmed edition
     * @param confirmation explicit public release action
     * @param confirmedHistory journal as observed when displaying the confirmation form
     * @return publication receipt
     * @throws IOException if the authorization is stale or publication does not complete
     */
    public Receipt publish(ZenodoClient client, Plan plan, Review review, Confirmation confirmation,
                           List<Checkpoint> confirmedHistory) throws IOException {
        client.checkPreview(plan, site, paperId, version);
        return publish(plan.sha256(), plan.supplementSha256(), save -> client.publish(plan, review, confirmation, save),
                List.copyOf(confirmedHistory));
    }

    @FunctionalInterface
    interface Release {
        Receipt send(Consumer<Receipt> save) throws IOException;
    }

    Receipt publish(String planDigest, Release release) throws IOException {
        return publish(planDigest, "", release, null);
    }

    private Receipt publish(String planDigest, String supplement, Release release, List<Checkpoint> confirmed)
            throws IOException {
        var observedHistory = new ArrayList<>(history());
        var action = recovery(observedHistory);
        if (action != Recovery.CONFIRM_NEW) observedHistory.getLast().checkSupplement(supplement);
        switch (action) {
            case LOCATE_DRAFT -> throw new IOException("创建结果未知。请在原账号查找草稿，勿重复创建。");
            case INSPECT_DRAFT, INSPECT_UPLOAD -> throw new IOException("本版已有原草稿。请核对草稿编号、文件及元数据。");
            case CHECK_PUBLICATION -> throw new IOException("发布结果未知。请只查询原编号的公开记录，勿重复发布。");
            case CHECK_DOI -> throw new IOException("发布请求已受理。请只查询原记录的 DOI，勿重复发布。");
            case OPEN_RECORD -> throw new IOException("本版已核验，请打开原 DOI 记录。");
            case CONFIRM_NEW -> {
                if (confirmed != null && !confirmed.equals(observedHistory)) {
                    throw new IOException("发布记录已有变化，请重新核对。");
                }
                if (!sha256.equals(planDigest)) throw new IOException("PDF 已变化，请重新核对发布预览。");
            }
        }
        try {
            Receipt result = release.send(receipt -> {
                try {
                    Checkpoint saved = checkpoint(receipt, supplement, observedHistory);
                    if (observedHistory.isEmpty() || !saved.equals(observedHistory.getLast())) {
                        observedHistory.add(saved);
                    }
                } catch (IOException failed) {
                    throw new UncheckedIOException(failed);
                }
            });
            validate(result);
            Receipt latest = latestSince(observedHistory, history());
            // Another reader may finish verification while the publisher waits for DOI indexing.
            if (result.equals(latest) || alreadyVerified(result, latest)) {
                return latest;
            }
            throw new IOException(CHECK_ORIGINAL);
        } catch (UncheckedIOException failed) {
            throw failed.getCause();
        }
    }

    private static boolean alreadyVerified(Receipt response, Receipt latest) {
        return response.stage() == Stage.PENDING && latest.stage() == Stage.VERIFIED
                && response.depositId() == latest.depositId();
    }

    /**
     * Only queries the known public record. A missing result cannot prove that a previous
     * write succeeded or failed. Keep the previous checkpoint until verification succeeds.
     * @param client session used for anonymous reads
     * @param plan preview reconstructed from the saved edition
     * @return latest durable state, including a cached verified result
     * @throws IOException if the ID is unknown, the binding differs or verification fails
     */
    public Receipt verifyPublic(ZenodoClient client, Plan plan) throws IOException {
        return verifyPublic(client, plan, history());
    }

    /**
     * Reads only the deposit shown in the recovery preview.
     * @param client session used for anonymous reads
     * @param plan preview reconstructed from the saved edition
     * @param confirmedHistory checkpoints shown when the player confirmed the query
     * @return the latest durable state for that deposit
     * @throws IOException if the history changed or the record cannot be checked
     */
    public Receipt verifyPublic(ZenodoClient client, Plan plan, List<Checkpoint> confirmedHistory) throws IOException {
        client.checkPreview(plan, site, paperId, version);
        var confirmed = List.copyOf(confirmedHistory);
        if (!confirmed.equals(history())) throw new IOException("发布记录已有变化，请重新核对。");
        Receipt receipt = verifyPublic(plan.sha256(), plan.supplementSha256(), id -> client.verifyPublic(plan, id),
                confirmed);
        // A cached VERIFIED receipt bypasses the client's public lookup after a restart.
        client.rememberDeposit(plan, receipt.depositId());
        return receipt;
    }

    @FunctionalInterface
    interface PublicLookup {
        Receipt verify(long id) throws IOException;
    }

    Receipt verifyPublic(String planDigest, PublicLookup lookup) throws IOException {
        return verifyPublic(planDigest, "", lookup, history());
    }

    private Receipt verifyPublic(String planDigest, String supplement, PublicLookup lookup, List<Checkpoint> records)
            throws IOException {
        if (!sha256.equals(planDigest) || records.isEmpty() || records.getLast().receipt.depositId() == 0) {
            throw new IOException("请先确认稿件版本和原 Zenodo 记录编号。");
        }
        records.getLast().checkSupplement(supplement);
        Receipt prior = records.getLast().receipt;
        if (prior.stage() == Stage.VERIFIED) {
            return prior;
        }
        Receipt result = lookup.verify(prior.depositId());
        validate(result);
        if (result.depositId() != prior.depositId()
                || (result.stage() != Stage.PENDING && result.stage() != Stage.VERIFIED)) {
            throw new IOException("远端回执与原记录不符。");
        }
        if (result.stage() == Stage.PENDING) {
            return latestSince(records, history());
        }
        checkpoint(result, supplement, records);
        return result;
    }

    // Remote reads race with other checks and profile restores. Accept later observations
    // only if the reservation that started this read still belongs to the same history.
    private static Receipt latestSince(List<Checkpoint> prior, List<Checkpoint> current) throws IOException {
        if (current.isEmpty() || current.size() < prior.size()
                || !current.subList(0, prior.size()).equals(prior)) {
            throw new IOException(CHECK_ORIGINAL);
        }
        return current.getLast().receipt;
    }

    void checkpoint(Receipt receipt) throws IOException {
        checkpoint(receipt, "", List.of());
    }

    private Checkpoint checkpoint(Receipt receipt, String supplement, List<Checkpoint> prior) throws IOException {
        synchronized (guard) {
            return append(receipt, supplement, prior);
        }
    }

    private Checkpoint append(Receipt receipt, String supplement, List<Checkpoint> prior) throws IOException {
        validate(receipt);
        String attemptBinding = binding(supplement);
        boolean first = receipt.stage() == Stage.CREATING && prior.isEmpty();
        if (first && observed) throw new IOException(CHECK_ORIGINAL);
        checkStorage(!first);
        // CREATE_NEW reserves a fresh edition. A retry after an explicit denial can only append
        // to the same complete history observed at confirmation, under the same exclusive lock.
        try (FileChannel channel = first
                ? FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
                : FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var ignored = acquire(channel, false)) {
            if (!first) {
                List<Checkpoint> saved = read(channel);
                if ((receipt.stage() == Stage.CREATING || receipt.stage() == Stage.CREATE_REJECTED)
                        && !saved.equals(prior)) throw new IOException(CHECK_ORIGINAL);
                Receipt last = latestSince(prior, saved);
                if (receipt.stage() != Stage.CREATING) saved.getLast().checkSupplement(supplement);
                // The public record can be visible to a reader before the POST acknowledgement arrives.
                if (receipt.stage() == Stage.VERIFIED && receipt.equals(last)
                        || !prior.isEmpty() && prior.getLast().receipt.stage() == Stage.PUBLISHING
                        && alreadyVerified(receipt, last)) {
                    return saved.getLast();
                }
                transition(last, receipt);
            }
            Entry entry = new Entry(supplement.isEmpty() ? 1 : 2, System.currentTimeMillis(), attemptBinding,
                    receipt.stage(), receipt.depositId(), receipt.doi(), receipt.conceptDoi());
            ObjectNode row = JSON.valueToTree(entry);
            if (!supplement.isEmpty()) row.put("supplementSha256", supplement);
            ByteBuffer line = StandardCharsets.UTF_8.encode(JSON.writeValueAsString(row) + "\n");
            long size = channel.size();
            // A reservation that cannot be replayed must never authorize the next network write.
            if (receipt.stage() == Stage.CREATING && size > MAX_BYTES - RELEASE_BYTES) {
                throw new IOException(CHECK_ORIGINAL);
            }
            if (size > MAX_BYTES - line.remaining()) throw new IOException(CHECK_ORIGINAL);
            channel.position(size);
            while (line.hasRemaining()) {
                channel.write(line);
            }
            channel.force(true);
            checkStorage(true);
            return new Checkpoint(Instant.ofEpochMilli(entry.millis), receipt, supplement);
        } catch (FileAlreadyExistsException conflict) {
            throw new IOException("本版发布操作已登记或正在执行。请先核对原记录。");
        } catch (IOException | SecurityException failed) {
            throw new IOException(CHECK_ORIGINAL);
        }
    }

    private List<Checkpoint> read(FileChannel channel) throws IOException {
        long size = channel.size();
        if (size <= 0 || size > MAX_BYTES) {
            throw new IOException("发布日志大小异常。请核查原记录。");
        }
        ByteBuffer data = ByteBuffer.allocate((int) size);
        while (data.hasRemaining()) {
            if (channel.read(data) < 0) {
                throw new IOException("读取发布日志时文件已更改。");
            }
        }
        String text = StandardCharsets.UTF_8.decode(data.flip()).toString();
        if (!text.endsWith("\n")) {
            throw new IOException("发布日志不完整。请核查原记录。");
        }
        List<Checkpoint> records = new ArrayList<>();
        for (String line : text.substring(0, text.length() - 1).split("\n", -1)) {
            Entry entry;
            String supplement;
            try {
                if (!(JSON.readTree(line) instanceof ObjectNode row)) throw new IOException();
                var digest = row.remove("supplementSha256");
                entry = JSON.treeToValue(row, Entry.class);
                if (entry.format == 1 && digest == null) supplement = "";
                else if (entry.format == 2 && digest != null && digest.isTextual() && !digest.textValue().isEmpty()) {
                    supplement = digest.textValue();
                } else throw new IOException();
            } catch (IOException | RuntimeException failed) {
                throw new IOException("无法识别发布日志。请核查原记录。");
            }
            if (!binding(supplement).equals(entry.binding) || entry.millis <= 0) {
                throw new IOException("发布日志与账号、站点、论文版本或文件摘要不符。");
            }
            Receipt receipt = new Receipt(site, paperId, version, sha256, entry.stage, entry.depositId,
                    entry.doi, entry.conceptDoi);
            validate(receipt);
            transition(records.isEmpty() ? null : records.getLast().receipt, receipt);
            if (receipt.stage() != Stage.CREATING) records.getLast().checkSupplement(supplement);
            records.add(new Checkpoint(Instant.ofEpochMilli(entry.millis), receipt, supplement));
        }
        return List.copyOf(records);
    }

    private String binding(String supplement) throws IOException {
        if (supplement.isEmpty()) return pdfBinding;
        if (!supplement.matches("[0-9a-f]{64}")) throw new IOException(CHECK_ORIGINAL);
        return hash(pdfBinding, supplement);
    }

    private void validate(Receipt receipt) throws IOException {
        if (receipt == null || site != receipt.site() || !paperId.equals(receipt.paperId())
                || !version.equals(receipt.version()) || !sha256.equals(receipt.sha256()) || receipt.stage() == null
                || receipt.doi() == null || receipt.conceptDoi() == null) {
            throw new IOException("发布回执与本次操作不符。");
        }
        boolean noDraft = receipt.stage() == Stage.CREATING || receipt.stage() == Stage.CREATE_REJECTED;
        boolean validId = noDraft ? receipt.depositId() == 0 : receipt.depositId() > 0;
        boolean validDoi = receipt.stage() == Stage.VERIFIED
                ? receipt.hasValidIdentifiers()
                : receipt.doi().isEmpty() && receipt.conceptDoi().isEmpty();
        if (!validId || !validDoi) {
            throw new IOException("记录编号或 DOI 与发布阶段不符。");
        }
    }

    private static void transition(Receipt prior, Receipt next) throws IOException {
        boolean allowed = switch (next.stage()) {
            case CREATING -> prior == null || prior.stage() == Stage.CREATE_REJECTED;
            case CREATE_REJECTED, DRAFT -> prior != null && prior.stage() == Stage.CREATING;
            case UPLOADED -> prior != null && prior.stage() == Stage.DRAFT;
            case PUBLISHING -> prior != null && prior.stage() == Stage.UPLOADED;
            case PENDING -> prior != null && prior.stage() == Stage.PUBLISHING;
            case VERIFIED -> prior != null && prior.depositId() > 0 && prior.stage() != Stage.VERIFIED;
        };
        if (!allowed || (prior != null && prior.depositId() > 0 && prior.depositId() != next.depositId())) {
            throw new IOException("发布阶段顺序或远端编号冲突。");
        }
    }

    private static String identifier(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("账号、论文与版本标识不能为空。");
        }
        return value.strip();
    }

    private static String hash(String... parts) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(parts)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
