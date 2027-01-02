package com.xenoamess.cyan_potion.laevateinn.reading;

import com.xenoamess.cyan_potion.laevateinn.reading.ItchBookDownloads.DownloadUrl;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchBookDownloads.Failure;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchBookDownloads.Reason;

import java.io.IOException;
import java.io.InputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.function.Predicate;

import static com.xenoamess.cyan_potion.laevateinn.reading.ItchBookDownloads.check;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Each hop gets a new unsigned GET. The only credential the CDN sees is its own temporary URL. */
record ItchBookTransfer(ProxySelector network, Predicate<URI> destination) {
    private static final Duration IDLE = Duration.ofSeconds(60);

    static boolean allowed(URI url) {
        if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null || url.getUserInfo() != null
                || url.getFragment() != null || url.getPort() != -1 && url.getPort() != 443) return false;
        String host = url.getHost().toLowerCase(Locale.ROOT);
        return host.equals("itch.io") || host.endsWith(".itch.io") || host.endsWith(".itch.zone")
                || host.endsWith(".r2.cloudflarestorage.com");
    }

    void fetch(ItchLibrary.Book book, DownloadUrl url, Path file, LongConsumer progress)
            throws IOException, InterruptedException {
        try (var client = HttpClient.newBuilder().proxy(network).connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            check();
            URI target = url.get();
            for (int hop = 0; hop <= 5; hop++) {
                check();
                if (!destination.test(target)) throw new Failure(Reason.INVALID);
                var request = HttpRequest.newBuilder(target).timeout(IDLE).GET().build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                try (var body = response.body()) {
                    switch (response.statusCode()) {
                        case 301, 302, 303, 307, 308 -> target =
                                target.resolve(response.headers().firstValue("Location").orElseThrow());
                        case 200 -> {
                            String type = response.headers().firstValue("Content-Type").orElse("")
                                    .split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
                            if (type.equals("text/html") || type.equals("application/json")) {
                                throw new Failure(Reason.INVALID);
                            }
                            long length = response.headers().firstValueAsLong("Content-Length").orElse(-1);
                            long limit = ItchBookArchive.byteBudget(book.fileName());
                            if (length > limit) throw new Failure(Reason.TOO_LARGE);
                            if (length >= 0 && book.size() > 0 && length != book.size()) {
                                throw new Failure(Reason.INVALID);
                            }
                            receive(body, book, file, progress, limit);
                            return;
                        }
                        default -> throw new Failure(Reason.NETWORK);
                    }
                }
            }
            throw new Failure(Reason.INVALID);
        } catch (Failure | ItchLibrary.AuthorizationRequired failure) {
            throw failure;
        } catch (IOException | RuntimeException unavailable) {
            check();
            throw new Failure(Reason.NETWORK);
        }
    }

    private static void receive(InputStream body, ItchLibrary.Book book, Path file, LongConsumer progress, long limit)
            throws IOException, InterruptedException {
        // The API's optional MD5 is a transfer checksum. Installed editions use SHA-256.
        var md5 = ItchBookDownloads.digest("MD5");
        long bytes = 0;
        var activity = new AtomicLong(System.nanoTime());
        Thread timer = Thread.startVirtualThread(() -> watch(body, activity));
        try (var out = Files.newOutputStream(file, CREATE_NEW)) {
            var block = new byte[65536];
            while (true) {
                check();
                int count;
                try {
                    count = body.read(block);
                } catch (IOException interrupted) {
                    check();
                    throw new Failure(Reason.NETWORK);
                }
                if (count < 0) break;
                activity.set(System.nanoTime());
                bytes += count;
                if (bytes > limit) throw new Failure(Reason.TOO_LARGE);
                if (book.size() > 0 && bytes > book.size()) throw new Failure(Reason.INVALID);
                md5.update(block, 0, count);
                out.write(block, 0, count);
                progress.accept(bytes);
            }
        } catch (Failure failure) {
            throw failure;
        } catch (IOException unwritable) {
            throw new Failure(Reason.STORAGE);
        } finally {
            timer.interrupt();
        }
        check();
        if (bytes == 0 || book.size() > 0 && bytes != book.size()) throw new Failure(Reason.INVALID);
        String expected = book.md5();
        if (expected != null && !expected.isBlank()) {
            byte[] sum = md5.digest();
            if (!expected.equalsIgnoreCase(HexFormat.of().formatHex(sum))
                    && !expected.equals(Base64.getEncoder().encodeToString(sum))) throw new Failure(Reason.INVALID);
        }
    }

    // The request timeout covers the headers. A stalled response body must not hold a window open.
    private static void watch(InputStream body, AtomicLong activity) {
        try {
            for (;;) {
                long remaining = IDLE.toNanos() - (System.nanoTime() - activity.get());
                if (remaining <= 0) {
                    body.close();
                    return;
                }
                Thread.sleep(Duration.ofNanos(remaining));
            }
        } catch (InterruptedException | IOException finished) {
            // The transfer worker owns the response and reports any interruption.
        }
    }
}
