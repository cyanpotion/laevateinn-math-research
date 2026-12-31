package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProjectSessions;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProjectWorkspace;
import com.xenoamess.cyan_potion.laevateinn.recovery.CollectionRecovery;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** A short-lived read lease over the existing, per-paper game locks. Never create a source lock. */
final class CollectionFiles implements AutoCloseable {
    private static final Pattern INVALID = Pattern.compile("[\\p{C}<>:\"/\\\\|?*]|[. ]$");
    private static final Pattern DEVICE = Pattern.compile(
            "(?i)con|prn|aux|nul|clock\\$|conin\\$|conout\\$|(?:com|lpt)[0-9¹²³]");
    private static final Pattern EXCLUDED = Pattern.compile(
            "(?i)(?:^|[._ -])(?:accounts?|auth|oauth|profiles?|tokens?|credentials?|secrets?|passwords?|"
                    + "identity|sessions?|api[_-]?key|id_rsa|id_ed25519|laevateinn|codex|ssh|env|zenodo-contributions)"
                    + "(?:[._ -]|$)|\\.(?:pem|key|p12|pfx|kdbx)$");
    private static final Set<String> LOCKS = Set.of("writer.lock", "edition.lock", "texdesk.lock");
    private static final Path PRIVATE_DIR = Path.of("private");
    private static final Path CONVERSATION = PRIVATE_DIR.resolve("conversation");
    private static final Path HANDOFF = PRIVATE_DIR.resolve("handoff");
    private static final Path WORKSPACE_LOCK = Path.of("private/workspace/.workspace-state/.paper.lock");
    private static final Set<Path> DESK_RECORDS = Set.of(Path.of("private/desk/desk-times"),
            Path.of("private/desk/desk-activity"));
    private static final boolean POSIX = java.io.File.separatorChar == '/';
    private static final Set<CollectionRecovery.Issue> ALLOWED = Set.of(CollectionRecovery.Issue.WORKING_COPY,
            CollectionRecovery.Issue.MATCHING_ARCHIVE, CollectionRecovery.Issue.READ_ONLY);
    private final Path root;
    private final Object rootKey;
    private final List<FileChannel> handles = new ArrayList<>();
    private final Map<Path, Object> locks = new HashMap<>();
    private final List<Path> papers = new ArrayList<>();

    CollectionFiles(Path root) throws IOException {
        this.root = root;
        rootKey = RecoveryFiles.fileKey(root);
        try {
            lock(root.resolve(".opening.lock"));
            for (var paper : children(root)) {
                if (locks.containsKey(paper)) continue;
                require(RecoveryFiles.attributes(paper).isDirectory()
                        && RecoveryFiles.attributes(paper.resolve("paper.json")).isRegularFile(), UNSAFE);
                require(!paper.getFileName().toString().startsWith(".creating-"), BUSY);
                papers.add(paper);
                for (String file : LOCKS) lock(paper.resolve(".local").resolve(file));
                for (Path records : DESK_RECORDS) lock(paper.resolve(records).resolve(".profile.lock"));
                // PaperDirectory coordinates same-JVM access. A second descriptor can drop a POSIX writer lock.
                Path file = paper.resolve(WORKSPACE_LOCK);
                Object key = lockKey(file);
                if (key != null) locks.put(file, key);
            }
            require(!papers.isEmpty(), "当前目录没有可迁移的游戏论文，请先检查论文库。");
        } catch (IOException | RuntimeException failed) {
            close();
            throw failed;
        }
    }

    private static Object lockKey(Path file) throws IOException {
        try {
            var entry = RecoveryFiles.inspect(file);
            require(entry.attributes().isRegularFile() && entry.attributes().size() == 0, UNSAFE);
            return entry.key();
        } catch (NoSuchFileException absent) {
            return null;
        }
    }

    private void lock(Path file) throws IOException {
        Object key = lockKey(file);
        if (key == null) return;
        var channel = FileChannel.open(file, READ, NOFOLLOW_LINKS);
        handles.add(channel);
        try {
            require(channel.tryLock(0, Long.MAX_VALUE, true) != null, BUSY);
            require(key.equals(RecoveryFiles.fileKey(file)), CHANGED);
            locks.put(file, key);
        } catch (OverlappingFileLockException busy) {
            throw new Problem(BUSY);
        }
    }

    private void checkWriters() throws IOException {
        for (var paper : papers) {
            try {
                ProjectWorkspace.checkIdle(paper);
            } catch (IOException unavailable) {
                throw new Problem(BUSY);
            }
            Path workspace = paper.resolve(WORKSPACE_LOCK);
            require(Objects.equals(locks.get(workspace), lockKey(workspace)), CHANGED);
            for (Path records : DESK_RECORDS) {
                Path file = paper.resolve(records).resolve(".profile.lock");
                require(Objects.equals(locks.get(file), lockKey(file)), CHANGED);
            }
        }
    }

    // Called after skipping only the locks whose identity was checked when acquiring the lease.
    private static void checkProjectWrite(Path relative) throws IOException {
        Path parent = relative.getParent();
        String name = relative.getFileName().toString();
        require(!relative.equals(WORKSPACE_LOCK), BUSY);
        if (parent == null) return;
        if (parent.equals(PRIVATE_DIR)) require(!name.startsWith(".workspace-import-"), BUSY);
        if (parent.equals(CONVERSATION)) require(!(name.startsWith(".turn-") && name.endsWith(".tmp")), BUSY);
        if (parent.equals(HANDOFF)) require(!(name.startsWith(".stages-") && name.endsWith(".tmp")), BUSY);
        if (DESK_RECORDS.contains(parent)) {
            require(!name.equals(".profile.lock") && !(name.startsWith(".profile-") && name.endsWith(".tmp")), BUSY);
        }
    }

    @Override public void close() throws IOException {
        boolean failed = false;
        for (var channel : handles.reversed()) {
            try { channel.close(); } catch (IOException ignored) { failed = true; }
        }
        require(!failed, BUSY);
    }

    // A Windows device stem remains reserved before spaces and one or more extensions.
    static boolean deviceName(String name) {
        int dot = name.indexOf('.');
        String stem = dot < 0 ? name : name.substring(0, dot);
        return DEVICE.matcher(stem.stripTrailing()).matches();
    }

    static void name(String name) throws IOException {
        require(!name.isBlank() && !INVALID.matcher(name).find() && !deviceName(name), UNSAFE);
    }

    private static List<Path> children(Path directory) throws IOException {
        var children = new ArrayList<Path>();
        var names = new HashSet<String>();
        Object key = RecoveryFiles.fileKey(directory);
        try (var paths = Files.newDirectoryStream(directory)) {
            for (var child : paths) {
                String name = child.getFileName().toString();
                name(name);
                require(names.add(Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)), UNSAFE);
                require(children.size() < 100_000, UNSAFE);
                children.add(child);
            }
        }
        require(key.equals(RecoveryFiles.fileKey(directory)), CHANGED);
        return children;
    }

    // Windows Path keys compare case-insensitively. Git needs the exact spelling of each component.
    record Item(String name, boolean directory, long size, String digest, boolean executable) {}

    record Snapshot(Object rootKey, Map<Path, Object> keys, Map<Path, Item> entries, Map<String, Integer> versions,
                    long bytes, int privateFiles) {
        boolean sameContent(Snapshot other) {
            return entries.equals(other.entries) && versions.equals(other.versions);
        }

        String describe() {
            return versions.size() + " 篇，" + versions.values().stream().mapToLong(Integer::longValue).sum() + " 版，"
                    + entries.values().stream().filter(e -> !e.directory).count() + " 个文件，" + bytes + " 字节。";
        }

        @Override public String toString() { return describe(); }
    }

    Snapshot inspect() throws IOException {
        require(rootKey.equals(RecoveryFiles.fileKey(root)), CHANGED);
        checkWriters();
        var keys = new HashMap<Path, Object>();
        var entries = new HashMap<Path, Item>();
        for (Path lock : locks.keySet()) {
            var entry = RecoveryFiles.inspect(lock);
            require(entry.key().equals(locks.get(lock)) && entry.attributes().size() == 0, CHANGED);
            keys.put(root.relativize(lock), entry.key());
        }
        visit(root, keys, entries, false);
        require(entries.keySet().stream().filter(p -> p.getNameCount() == 1).count() == papers.size(), CHANGED);
        var report = CollectionRecovery.inspect(root);
        for (var f : report.findings()) {
            if (f.issue() == CollectionRecovery.Issue.PENDING) throw new Problem(BUSY);
            require(ALLOWED.contains(f.issue()), "论文库需要先自检。" + f.issue().advice());
        }
        var versions = new HashMap<String, Integer>();
        for (var paper : new PaperStore(root).list()) {
            require(versions.putIfAbsent(paper.id(), paper.versions().size()) == null, UNSAFE);
        }
        require(report.recognized() == papers.size() && versions.size() == papers.size()
                && report.intactEditions() == versions.values().stream().mapToInt(Integer::intValue).sum(), UNSAFE);
        long bytes = 0;
        int local = 0;
        for (var entry : entries.entrySet()) {
            if (entry.getValue().directory) continue;
            bytes = Math.addExact(bytes, entry.getValue().size);
            var path = entry.getKey();
            if (path.getNameCount() >= 3 && Set.of("private", ".local").contains(path.getName(1).toString())) local++;
        }
        checkWriters();
        require(rootKey.equals(RecoveryFiles.fileKey(root)), CHANGED);
        return new Snapshot(rootKey, Map.copyOf(keys), Map.copyOf(entries), Map.copyOf(versions), bytes, local);
    }

    private void visit(Path directory, Map<Path, Object> keys, Map<Path, Item> entries, boolean skip) throws IOException {
        for (Path file : children(directory)) {
            if (locks.containsKey(file)) continue;
            Path relative = root.relativize(file);
            int depth = relative.getNameCount();
            require(depth <= 64 && keys.size() < 250_000, UNSAFE);
            var entry = RecoveryFiles.inspect(file);
            var attributes = entry.attributes();
            Object key = entry.key();
            String name = file.getFileName().toString();
            boolean ignored = skip;
            String projectPath = depth > 1 ? relative.subpath(1, depth).toString().replace('\\', '/') : "";
            if (depth == 1) {
                require(papers.contains(file), CHANGED);
            } else if (relative.getName(1).toString().equals(".git")) {
                CollectionHistory.allow(projectPath, attributes.isDirectory());
            } else if (ProjectSessions.RUNTIME.equalsIgnoreCase(projectPath)) {
                // The portable transcripts were synced before preview. Never traverse live process state.
                require(attributes.isDirectory(), UNSAFE);
                keys.put(relative, key); // Still detect a replacement or an unexpected runtime in the new copy.
                continue;
            } else if (ProjectSessions.underRoot(projectPath)) {
                // Keep the general ban on account and session directories everywhere else.
                require(ProjectSessions.include(projectPath, attributes.isDirectory()), PRIVATE);
            } else {
                if (depth >= 3 && depth <= 5) checkProjectWrite(relative.subpath(1, depth));
                require(!EXCLUDED.matcher(name).find() && !ProfileRecords.named(file)
                        && !Set.of("pool.json", "author_profile.md",
                        "publications", "preprint-drafts", "paper_lessons_learned").contains(name.toLowerCase(Locale.ROOT)), PRIVATE);
                require(!name.equalsIgnoreCase(".git") && !name.equalsIgnoreCase(".gitmodules")
                        && (depth == 2 || !name.equalsIgnoreCase("paper.json")), UNSAFE);
                require(depth != 3 || !relative.getName(1).toString().equals(".local") || !name.endsWith(".lock"), BUSY);
                ignored |= attributes.isDirectory() && (name.equals("__pycache__")
                        || name.equals("build") && directory.getFileName().toString().equals(".lake"));
            }
            keys.put(relative, key);
            if (attributes.isDirectory()) {
                if (!ignored) entries.put(relative, new Item(name, true, 0, "", false));
                visit(file, keys, entries, ignored);
            } else if (!ignored) {
                String digest = transfer(file, attributes.size(), OutputStream.nullOutputStream());
                boolean executable = POSIX && Files.getPosixFilePermissions(file, NOFOLLOW_LINKS)
                        .contains(PosixFilePermission.OWNER_EXECUTE);
                entries.put(relative, new Item(name, false, attributes.size(), digest, executable));
            }
            require(key.equals(RecoveryFiles.fileKey(file)), CHANGED);
        }
    }

    int checkHistory() throws IOException {
        int count = 0;
        for (var paper : papers) count = Math.addExact(count, CollectionHistory.check(paper));
        return count;
    }

    private static String transfer(Path file, long expected, OutputStream destination) throws IOException {
        try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            var digest = MessageDigest.getInstance("SHA-256");
            var scanner = new CollectionHistory.CredentialCheck();
            byte[] buffer = new byte[64 * 1024];
            long size = 0;
            for (int n; (n = in.read(buffer)) != -1;) {
                size += n;
                require(size <= expected, CHANGED);
                scanner.accept(buffer, n);
                digest.update(buffer, 0, n);
                destination.write(buffer, 0, n);
            }
            require(size == expected, CHANGED);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    void copy(Snapshot original, Path target) throws IOException {
        checkWriters();
        var created = new HashMap<Path, Object>();
        created.put(target, RecoveryFiles.fileKey(target));
        // Write paper.json last. An interrupted file copy cannot silently appear as a complete shelf.
        var order = Comparator.comparingInt((Path p) -> p.getFileName().toString().equals("paper.json")
                ? Integer.MAX_VALUE : p.getNameCount()).thenComparing(Comparator.naturalOrder());
        for (Path relative : original.entries.keySet().stream().sorted(order).toList()) {
            var item = original.entries.get(relative);
            var source = root.resolve(relative);
            var dest = target.resolve(relative);
            require(original.keys.get(relative).equals(RecoveryFiles.fileKey(source))
                    && created.get(dest.getParent()).equals(RecoveryFiles.fileKey(dest.getParent())), CHANGED);
            if (item.directory) {
                Files.createDirectory(dest);
                created.put(dest, RecoveryFiles.fileKey(dest));
            } else {
                try (var out = Files.newOutputStream(dest, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
                    Object key = RecoveryFiles.fileKey(dest);
                    require(item.digest.equals(transfer(source, item.size, out)), CHANGED);
                    require(key.equals(RecoveryFiles.fileKey(dest)), CHANGED);
                }
                if (item.executable) {
                    var permissions = Files.getPosixFilePermissions(dest, NOFOLLOW_LINKS);
                    permissions.add(PosixFilePermission.OWNER_EXECUTE);
                    Files.getFileAttributeView(dest, PosixFileAttributeView.class, NOFOLLOW_LINKS).setPermissions(permissions);
                }
            }
        }
        checkWriters();
        require(created.get(target).equals(RecoveryFiles.fileKey(target)), CHANGED);
    }
}
