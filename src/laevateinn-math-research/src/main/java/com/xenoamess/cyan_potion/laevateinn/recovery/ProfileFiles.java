package com.xenoamess.cyan_potion.laevateinn.recovery;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * Atomic, local records below a player profile. Use developer-selected categories and opaque IDs,
 * never titles, model text, or credentials. Cooperating writers lock one category at a time.
 */
public final class ProfileFiles {
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final Set<String> FORMALIZATION = Set.of(
            "claims", "claim-findings", "claim-candidates", "proof-batches", "proof-scratch", "stage-history",
            "manuscript-scratch", "review-checkpoints");
    private static final Pattern CATEGORY = Pattern.compile("[a-zA-Z0-9_-]{1,64}");
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_-]+(?:\\.[a-zA-Z0-9_-]+)*");
    private static final Pattern DEVICE = Pattern.compile("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?");
    private static final Object[] GUARDS = new Object[64];

    static {
        Arrays.setAll(GUARDS, ignored -> new Object());
    }

    private ProfileFiles() {}

    /** The two original desktop settings live directly in the player directory. */
    public enum Preference {
        /** Folder containing local paper repositories. */
        COLLECTION("collection.txt"),
        /** Default Lean version for new papers. */
        LEAN("lean.txt"),
        /** Explicit UI language for this player, independent of the paper collection. */
        LANGUAGE("language.txt");

        private final String name;

        Preference(String name) { this.name = name; }

        private Path path(Path profile) throws IOException {
            if (profile == null || !profile.isAbsolute() || !profile.equals(profile.normalize())) {
                throw new IOException("请核对玩家档案目录。");
            }
            return profile.resolve(name);
        }

        /**
         * Read the original UTF-8 setting without following links or creating an absent profile.
         * @param profile absolute player directory
         * @return stripped value when the preference exists
         * @throws IOException on malformed data or a redirected setting
         */
        public Optional<String> read(Path profile) throws IOException {
            return decode(load(path(profile), MAX_BYTES));
        }

        private static Optional<String> decode(Optional<byte[]> value) throws IOException {
            if (value.isEmpty()) return Optional.empty();
            var text = java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(value.get()));
            return Optional.of(text.toString().strip());
        }

        /**
         * Replace the complete preference without writing through an existing file handle.
         * @param profile absolute player directory
         * @param value selected folder or version
         * @throws IOException if the setting cannot be safely replaced
         */
        public void save(Path profile, String value) throws IOException {
            updateFile(path(profile), ignored -> value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }

        /** A short, read-only check. Throw to reject the replacement. Never write another profile record here. */
        @FunctionalInterface
        public interface Check {
            void verify(Optional<String> current) throws IOException;
        }

        /** Check the current preference and any external preconditions after acquiring the profile lock. */
        public void saveChecked(Path profile, String value, Check check) throws IOException {
            updateFile(path(profile), current -> {
                check.verify(decode(current));
                return value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            });
        }
    }

    /** A short, synchronous transformation. Do not perform network or nested storage operations. */
    @FunctionalInterface
    public interface Edit {
        /**
         * Produce the next complete record from the current value.
         *
         * @param current a private copy, empty only for an absent record
         * @return all bytes to save, including any application-specific version or checksums
         * @throws IOException to abort without replacing the old file
         */
        byte[] apply(Optional<byte[]> current) throws IOException;
    }

    /**
     * Read a record without creating directories or a lock file.
     *
     * @param profile trusted, absolute normalized player directory
     * @param category exact ASCII directory name of at most 64 letters, digits, underscores or hyphens
     * @param id exact ASCII filename, including any extension, up to 128 characters
     * @param limit maximum bytes to read, at most 16 MiB
     * @return a private copy, empty only for an absent record
     * @throws IOException for unsafe paths, a concurrent external change, or a size violation
     */
    public static Optional<byte[]> read(Path profile, String category, String id, int limit) throws IOException {
        Path target = file(profile, category, id);
        if (limit < 0 || limit > MAX_BYTES) throw new IOException("档案读取上限无效");
        synchronized (guard(target)) {
            return load(target, limit);
        }
    }

    /** Read a complete research record by its verified size. The caller validates its encoding and schema. */
    public static Optional<byte[]> readFormalization(Path profile, String category, String id) throws IOException {
        return readComplete(formalizationFile(profile, category, id));
    }

    /** Apply the same locked, atomic edit to a complete research record, without a profile byte quota. */
    public static void updateFormalization(Path profile, String category, String id, Edit edit) throws IOException {
        updateFile(formalizationFile(profile, category, id), edit, true);
    }

    private static Path formalizationFile(Path profile, String category, String id) throws IOException {
        Path target = file(profile, category, id);
        if (!FORMALIZATION.contains(category)) throw new IOException("请核对形式化记录的类别。");
        return target;
    }

    /** Read all explicitly started research for this profile and collection. */
    public static Optional<byte[]> readDeskResume(Path profile, String scope) throws IOException {
        return readComplete(deskFile(profile, "desk-resume", scope));
    }

    /** Merge starts, pauses and completions under the same profile lock. */
    public static void updateDeskResume(Path profile, String scope, Edit edit) throws IOException {
        updateFile(deskFile(profile, "desk-resume", scope), edit, true);
    }

    /** Read first receipt times for a paper's instructions. */
    public static Optional<byte[]> readDeskTimes(Path profile, String scope) throws IOException {
        return readComplete(deskFile(profile, "desk-times", scope));
    }

    /** Atomically merge newly observed receipt times. */
    public static void updateDeskTimes(Path profile, String scope, Edit edit) throws IOException {
        updateFile(deskFile(profile, "desk-times", scope), edit, true);
    }

    /** Read the complete history of public tool events for one paper. */
    public static Optional<byte[]> readDeskActivity(Path profile, String scope) throws IOException {
        return readComplete(deskFile(profile, "desk-activity", scope));
    }

    /** Atomically update the paper's activity without truncating earlier events. */
    public static void updateDeskActivity(Path profile, String scope, Edit edit) throws IOException {
        updateFile(deskFile(profile, "desk-activity", scope), edit, true);
    }

    private static Path deskFile(Path profile, String category, String scope) throws IOException {
        if (scope == null || !scope.matches("[0-9a-f]{64}")) throw new IOException("研究桌档案标识无效。");
        return file(profile, category, scope + ".tsv");
    }

    /** Read the existing profile/collection queue by its verified size, without a per-profile byte quota. */
    public static Optional<byte[]> readTopicQueue(Path profile, String scope) throws IOException {
        return readComplete(topicQueueFile(profile, scope));
    }

    /** Update the same queue under its original category lock. */
    public static void updateTopicQueue(Path profile, String scope, Edit edit) throws IOException {
        updateFile(topicQueueFile(profile, scope), edit, true);
    }

    private static Path topicQueueFile(Path profile, String scope) throws IOException {
        if (scope == null || !scope.matches("[0-9a-f]{64}")) throw new IOException("研究队列标识无效。");
        return file(profile, "topic-queues", "queue-" + scope + ".txt");
    }

    /** Read the existing topic history in full, leaving an absent profile untouched. */
    public static Optional<byte[]> readPastShelves(Path profile) throws IOException {
        return readComplete(pastShelvesFile(profile));
    }

    /** Keep all previous topic fingerprints under the original category lock. */
    public static void updatePastShelves(Path profile, Edit edit) throws IOException {
        updateFile(pastShelvesFile(profile), edit, true);
    }

    private static Path pastShelvesFile(Path profile) throws IOException {
        return file(profile, "topic-history", "known-v1.sha256");
    }

    /** Read one edition's private lesson draft. Its codec verifies the binding and all five answers. */
    public static Optional<byte[]> readLessonDraft(Path profile, String filename) throws IOException {
        return readComplete(lessonDraftFile(profile, filename));
    }

    /** Apply a version-checked draft edit under the existing lock with atomic replacement. */
    public static void updateLessonDraft(Path profile, String filename, Edit edit) throws IOException {
        updateFile(lessonDraftFile(profile, filename), edit, true);
    }

    private static Path lessonDraftFile(Path profile, String filename) throws IOException {
        if (filename == null || !filename.matches("[0-9a-f]{64}\\.txt")) throw new IOException("经验草稿标识无效。");
        return file(profile, "lesson-drafts", filename);
    }

    /** Read an entire revision candidate. The editor checks the base, checksum and manuscript. */
    public static Optional<byte[]> readRevisionCandidate(Path profile, String filename) throws IOException {
        return readComplete(revisionFile(profile, filename));
    }

    /** Atomically replace a candidate under the original revision-recovery lock. */
    public static void updateRevisionCandidate(Path profile, String filename, Edit edit) throws IOException {
        updateFile(revisionFile(profile, filename), edit, true);
    }

    private static Path revisionFile(Path profile, String filename) throws IOException {
        if (filename == null || !filename.matches("[0-9a-f]{64}\\.bin")) throw new IOException("修订候选标识无效。");
        return file(profile, "revision-recovery", filename);
    }

    /** Exact approved public bytes, retained for read-only recovery even if the dataset moves. */
    public static byte[] publicationZip(Path profile, String sha256) throws IOException {
        return readComplete(publicationFile(profile, sha256)).orElseThrow(() -> new IOException("缺少已授权的附件副本。"));
    }

    public static void savePublicationZip(Path profile, String sha256, byte[] bytes) throws IOException {
        updateFile(publicationFile(profile, sha256), current -> {
            if (current.isPresent() && !Arrays.equals(current.get(), bytes)) throw new IOException("本机附件已变化。");
            return bytes;
        }, true);
    }

    private static Path publicationFile(Path profile, String sha256) throws IOException {
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) throw new IOException("预印本附件摘要无效。");
        return file(profile, "zenodo-supplements", sha256 + ".zip");
    }

    /** Read a complete private cover letter bound to one archived edition. */
    public static Optional<byte[]> readCoverLetter(Path profile, String filename) throws IOException {
        return readComplete(coverLetterFile(profile, filename));
    }

    /** Check for stale edits and replace a letter under the existing category lock. */
    public static void updateCoverLetter(Path profile, String filename, Edit edit) throws IOException {
        updateFile(coverLetterFile(profile, filename), edit, true);
    }

    private static Path coverLetterFile(Path profile, String filename) throws IOException {
        if (filename == null || !filename.matches("v[1-9][0-9]{0,9}-[0-9a-f]{64}\\.txt")
                || Long.parseLong(filename, 1, filename.indexOf('-'), 10) > Integer.MAX_VALUE) {
            throw new IOException("投稿附信标识无效。");
        }
        return file(profile, "letters", filename);
    }

    /** Read the complete private chat archive without creating a directory or lock in an older profile. */
    public static Optional<byte[]> readChats(Path profile) throws IOException {
        return readComplete(chatFile(profile));
    }

    /** Edit the complete archive under its own category lock. The chat codec owns its format and checksum. */
    public static void updateChats(Path profile, Edit edit) throws IOException {
        updateFile(chatFile(profile), edit, true);
    }

    private static Path chatFile(Path profile) throws IOException {
        return file(profile, "chat-history", "conversations.bin");
    }

    /** Pending paper questions stay in this player's profile, separate from the manuscript repository. */
    public static Optional<byte[]> readQuestions(Path profile, String scope) throws IOException {
        return readComplete(questionFile(profile, scope));
    }

    public static void updateQuestions(Path profile, String scope, Edit edit) throws IOException {
        updateFile(questionFile(profile, scope), edit, true);
    }

    private static Path questionFile(Path profile, String scope) throws IOException {
        if (scope == null || !scope.matches("[0-9a-f]{64}")) throw new IOException("Invalid question scope");
        return file(profile, "pending-questions", scope + ".txt");
    }

    /** Read this PDF snapshot's translations. The separate reading position keeps its small fixed schema. */
    public static Optional<byte[]> readReadingArchive(Path profile, String key) throws IOException {
        return readComplete(readingFile(profile, key));
    }

    /** Merge translations under the existing reading archive lock without changing ordinary profile limits. */
    public static void updateReadingArchive(Path profile, String key, Edit edit) throws IOException {
        updateFile(readingFile(profile, key), edit, true);
    }

    private static Path readingFile(Path profile, String key) throws IOException {
        if (key == null || !key.matches("[0-9a-f]{64}")) throw new IOException("伴读档案标识无效。");
        return file(profile, "reading-archive", key + ".tsv");
    }

    /** Read all of one edition's citation notes. The ledger verifies the original header and checksum. */
    public static Optional<byte[]> readReferenceDesk(Path profile, String filename) throws IOException {
        return readComplete(referenceFile(profile, filename));
    }

    /** Keep the existing category lock and atomic replacement for large citation tables. */
    public static void updateReferenceDesk(Path profile, String filename, Edit edit) throws IOException {
        updateFile(referenceFile(profile, filename), edit, true);
    }

    private static Path referenceFile(Path profile, String filename) throws IOException {
        if (filename == null || !filename.matches("[0-9a-f]{64}\\.txt")) throw new IOException("引用记录标识无效。");
        return file(profile, "reference-desk", filename);
    }

    private static Optional<byte[]> readComplete(Path target) throws IOException {
        synchronized (guard(target)) {
            return loadComplete(target);
        }
    }

    /**
     * Replace one record atomically. A subsequent successful write replaces the whole value.
     *
     * @param profile trusted, absolute normalized player directory
     * @param category fixed category matching the rules of {@link #read}
     * @param id complete filename matching the rules of {@link #read}
     * @param data complete value, at most 16 MiB
     * @throws IOException if validation, locking or atomic replacement fails
     */
    public static void write(Path profile, String category, String id, byte[] data) throws IOException {
        byte[] copy = copy(data, false);
        update(profile, category, id, ignored -> copy);
    }

    /**
     * Serialize read-modify-write operations across threads and cooperating processes.
     *
     * @param profile trusted, absolute normalized player directory
     * @param category fixed category matching the rules of {@link #read}
     * @param id complete filename matching the rules of {@link #read}
     * @param edit transformation run once under the category lock
     * @throws IOException if an edit fails, the original changed or replacement cannot be made safely
     */
    public static void update(Path profile, String category, String id, Edit edit) throws IOException {
        updateFile(file(profile, category, id), edit);
    }

    private static void updateFile(Path target, Edit edit) throws IOException {
        updateFile(target, edit, false);
    }

    private static void updateFile(Path target, Edit edit, boolean complete) throws IOException {
        Path directory = target.getParent();
        synchronized (guard(target)) {
            createDirectories(directory);
            Object key = RecoveryFiles.directoryKey(directory);
            requireExactName(directory);
            Path lock = directory.resolve(".profile.lock");
            try {
                Files.createFile(lock);
            } catch (FileAlreadyExistsException existing) {
                // A persistent empty lock coordinates processes even when the record does not exist yet.
            }
            RecoveryFiles.ordinary(lock, 0);
            try (var channel = FileChannel.open(lock, WRITE, NOFOLLOW_LINKS);
                 var held = RecoveryFiles.awaitLock(channel)) {
                if (!held.isValid()) throw new IOException("档案锁不可用");
                requireDirectory(directory, key);
                var current = complete ? loadComplete(target) : load(target, MAX_BYTES);
                Optional<byte[]> editable = current.isEmpty() ? Optional.empty()
                        : Optional.of(copy(current.get(), complete));
                byte[] next = copy(edit.apply(editable), complete);
                requireDirectory(directory, key);
                replace(target, current, next, key);
            } catch (OverlappingFileLockException nested) {
                throw new IOException("请勿嵌套写入同一档案", nested);
            }
        }
    }

    private static byte[] copy(byte[] bytes, boolean complete) throws IOException {
        if (bytes == null || !complete && bytes.length > MAX_BYTES) {
            throw new IOException(complete ? "档案缺失" : "档案缺失或超过 16 MiB");
        }
        byte[] copy = RecoveryFiles.allocate(bytes.length);
        System.arraycopy(bytes, 0, copy, 0, bytes.length);
        return copy;
    }

    private static Object guard(Path file) {
        return GUARDS[Math.floorMod(file.getParent().hashCode(), GUARDS.length)];
    }

    private static Path file(Path profile, String category, String id) throws IOException {
        if (profile == null || !profile.isAbsolute() || !profile.equals(profile.normalize())
                || profile.getParent() == null || category == null || !CATEGORY.matcher(category).matches()
                || DEVICE.matcher(category).matches() || id == null || id.length() > 128
                || !ID.matcher(id).matches() || DEVICE.matcher(id).matches()) {
            throw new IOException("档案目录、类别或文件名无效");
        }
        return profile.resolve(category).resolve(id);
    }

    // Path.equals ignores case on Windows. Only compare the managed names, never the
    // player's spelling of the trusted profile root. Check links before resolving names.
    private static void requireExactName(Path path) throws IOException {
        if (!path.getFileName().toString().equals(path.toRealPath(NOFOLLOW_LINKS).getFileName().toString())) {
            throw new IOException("档案类别或文件名大小写不符，请核对原记录");
        }
    }

    private static Optional<byte[]> load(Path file, int limit) throws IOException {
        return present(file) ? Optional.of(RecoveryFiles.read(file, limit)) : Optional.empty();
    }

    private static Optional<byte[]> loadComplete(Path file) throws IOException {
        return present(file) ? Optional.of(RecoveryFiles.read(file)) : Optional.empty();
    }

    private static boolean present(Path file) throws IOException {
        try {
            RecoveryFiles.attributes(file.getParent());
            requireExactName(file.getParent());
            RecoveryFiles.attributes(file);
            requireExactName(file);
            return true;
        } catch (NoSuchFileException absent) {
            return false;
        }
    }

    private static void createDirectories(Path directory) throws IOException {
        if (RecoveryFiles.present(directory)) return;
        Path cursor = directory.getRoot();
        for (Path part : directory) {
            cursor = cursor.resolve(part);
            if (!RecoveryFiles.present(cursor)) {
                try {
                    Files.createDirectory(cursor);
                } catch (FileAlreadyExistsException race) {
                    // A different category may have created a shared profile component.
                }
            }
            if (!RecoveryFiles.attributes(cursor).isDirectory()) throw new IOException("档案路径包含普通文件");
        }
    }

    private static void requireDirectory(Path directory, Object key) throws IOException {
        if (!Objects.equals(key, RecoveryFiles.directoryKey(directory))) throw new IOException("档案目录已变更");
    }

    private static void replace(Path file, Optional<byte[]> current, byte[] next, Object key) throws IOException {
        Path directory = file.getParent();
        Path temporary = Files.createTempFile(directory, ".profile-", ".tmp");
        boolean moved = false;
        try {
            RecoveryFiles.ordinary(temporary, 0);
            restrict(temporary);
            try (var channel = FileChannel.open(temporary, WRITE, NOFOLLOW_LINKS)) {
                // FileChannel stages a heap buffer in native memory. Bound each transfer, not the record.
                for (int offset = 0; offset < next.length;) {
                    var block = ByteBuffer.wrap(next, offset, Math.min(RecoveryFiles.BLOCK, next.length - offset));
                    while (block.hasRemaining()) channel.write(block);
                    offset = block.position();
                }
                channel.force(true);
            }
            if (present(file) != current.isPresent()
                    || current.isPresent() && !RecoveryFiles.matches(file, current.get())) {
                throw new IOException("档案已在外部修改，请重新读取");
            }
            requireDirectory(directory, key);
            RecoveryFiles.ordinary(temporary, next.length);
            Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING);
            moved = true;
        } finally {
            if (!moved) {
                requireDirectory(directory, key);
                Files.deleteIfExists(temporary);
            }
        }
    }

    // Restrict only a new, empty file. Existing directories keep the player's own permissions.
    private static void restrict(Path path) throws IOException {
        if (Files.getFileAttributeView(path, PosixFileAttributeView.class, NOFOLLOW_LINKS) != null) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
            return;
        }
        var acl = Files.getFileAttributeView(path, AclFileAttributeView.class, NOFOLLOW_LINKS);
        if (acl == null) throw new IOException("该位置不支持私有档案");
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
    }
}
