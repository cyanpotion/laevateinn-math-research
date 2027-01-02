package com.xenoamess.cyan_potion.laevateinn.reading;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.function.LongConsumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

/** Downloads one selected upload. Call on a worker, then pass the returned directory to ReadingShelf.downloaded. */
public final class ItchBookDownloads {
    public enum Reason { NETWORK, INVALID, TOO_LARGE, UNREADABLE, STORAGE }

    /** No server response, URL, filesystem path or underlying exception crosses the UI boundary. */
    public static final class Failure extends IOException {
        private static final long serialVersionUID = 1L;
        private final Reason reason;

        Failure(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }

    @FunctionalInterface
    public interface DownloadUrl {
        URI get() throws IOException, InterruptedException;
    }

    private static final ConcurrentHashMap<Path, CountDownLatch> ACTIVE = new ConcurrentHashMap<>();
    private final Path profile;
    private final ItchBookTransfer transfer;

    public ItchBookDownloads(Path profile, ProxySelector network) {
        this.profile = profile.toAbsolutePath();
        transfer = new ItchBookTransfer(network, ItchBookTransfer::allowed);
    }

    // Integration tests can redirect only to a loopback server, never an arbitrary host.
    ItchBookDownloads(Path profile, int port) {
        this.profile = profile.toAbsolutePath();
        transfer = new ItchBookTransfer(HttpClient.Builder.NO_PROXY, uri ->
                ("127.0.0.1:" + port).equals(uri.getRawAuthority()) && "http".equals(uri.getScheme()));
    }

    public Path download(long accountId, ItchLibrary.Book book, DownloadUrl url)
            throws IOException, InterruptedException {
        return download(accountId, book, url, bytes -> {});
    }

    /** The URL supplier runs only on a cache miss. Interrupt the calling thread to cancel. */
    public Path download(long accountId, ItchLibrary.Book book, DownloadUrl url, LongConsumer progress)
            throws IOException, InterruptedException {
        try {
            check();
            if (accountId <= 0 || book.gameId() <= 0 || book.uploadId() <= 0) throw new Failure(Reason.INVALID);
            ItchBookArchive.checkUpload(book.fileName(), book.size());
            Path root = profile.resolve("reading/downloads").resolve(Long.toString(accountId))
                    .resolve(Long.toString(book.gameId())).resolve(Long.toString(book.uploadId()));
            // Serialize the same upload across windows. A waiter retries with its own authorization
            // if the previous worker was cancelled, and never inherits that worker's signed URL.
            var done = new CountDownLatch(1);
            CountDownLatch owner;
            while ((owner = ACTIVE.putIfAbsent(root, done)) != null) owner.await();
            try {
                return prepare(root, book, url, progress);
            } finally {
                ACTIVE.remove(root, done);
                done.countDown();
            }
        } catch (InterruptedException stopped) {
            throw new InterruptedException();
        } catch (ItchLibrary.AuthorizationRequired expired) {
            throw expired;
        } catch (IOException | RuntimeException failure) {
            check();
            throw new Failure(failure instanceof Failure known ? known.reason() : Reason.STORAGE);
        }
    }

    private Path prepare(Path root, ItchLibrary.Book book, DownloadUrl url, LongConsumer progress)
            throws IOException, InterruptedException {
        check();
        ShelfStore.ensureDirectory(root);
        String metadata = book.fileName() + "\0" + book.size() + "\0" + book.updatedAt() + "\0" + book.md5();
        String version = HexFormat.of().formatHex(digest("SHA-256").digest(metadata.getBytes(UTF_8)), 0, 16) + "-";
        // Only immutable, fully published directories qualify. Keep older editions in place while
        // readers use them. An interrupted refresh or damaged copy cannot replace a working book.
        try (var editions = Files.newDirectoryStream(root, version + "*")) {
            for (var edition : editions) {
                check();
                String fingerprint = fingerprint(edition);
                if (fingerprint != null && edition.getFileName().toString().startsWith(version + fingerprint + "-")) {
                    if (book.size() > 0) progress.accept(book.size());
                    check();
                    return edition;
                }
            }
        }
        Path stage = Files.createTempDirectory(root, ".partial-");
        Object identity = RecoveryFiles.fileKey(stage);
        boolean published = false;
        try {
            Path source = stage.resolve(".upload");
            transfer.fetch(book, url, source, progress);
            ItchBookArchive.unpack(source, book.fileName());
            String fingerprint = fingerprint(stage);
            if (fingerprint == null) throw new Failure(Reason.UNREADABLE);
            check();
            String id = stage.getFileName().toString().substring(".partial-".length());
            Path result = Files.move(stage, root.resolve(version + fingerprint + "-" + id), ATOMIC_MOVE);
            published = true;
            return result;
        } finally {
            // Staging is flat. Never descend into a directory supplied by an archive.
            if (!published) {
                if (!identity.equals(RecoveryFiles.fileKey(stage))) throw new Failure(Reason.STORAGE);
                try (var files = Files.newDirectoryStream(stage)) {
                    for (var file : files) Files.delete(file);
                }
                Files.delete(stage);
            }
        }
    }

    private static String fingerprint(Path directory) throws IOException, InterruptedException {
        if (!RecoveryFiles.attributes(directory).isDirectory()) throw new Failure(Reason.STORAGE);
        var hash = digest("SHA-256");
        try (var children = Files.list(directory)) {
            var files = children.limit(ItchBookArchive.MAX_ENTRIES + 1).sorted().toList();
            if (files.isEmpty() || files.size() > ItchBookArchive.MAX_ENTRIES) return null;
            long bytes = 0;
            for (Path file : files) {
                check();
                String name = file.getFileName().toString();
                if (!BookReader.supports(name)) return null;
                var attrs = RecoveryFiles.attributes(file);
                if (!attrs.isRegularFile() || attrs.size() > ItchBookArchive.MAX_UPLOAD
                        || (bytes += attrs.size()) > ItchBookArchive.MAX_EXPANDED) return null;
                hash.update(name.getBytes(UTF_8));
                hash.update((byte) 0);
                hash.update(RecoveryFiles.digest(file).getBytes(UTF_8));
            }
        }
        return HexFormat.of().formatHex(hash.digest());
    }

    static MessageDigest digest(String name) {
        try {
            return MessageDigest.getInstance(name);
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
    }

    static void check() throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
    }
}
