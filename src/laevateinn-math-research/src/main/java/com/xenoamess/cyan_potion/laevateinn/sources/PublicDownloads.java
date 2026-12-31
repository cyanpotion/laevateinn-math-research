package com.xenoamess.cyan_potion.laevateinn.sources;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ProxySelector;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** Share only in-flight public originals. Each manuscript retains its own permission and registration checks. */
final class PublicDownloads {
    private static final long POLL = TimeUnit.MILLISECONDS.toNanos(200);
    // arxiv.org/robots.txt spaces request starts across workers, including the abstract and the PDF.
    private static final long ARXIV_DELAY = TimeUnit.SECONDS.toNanos(15);
    private static final Map<String, Long> NEXT = new HashMap<>();
    private static final Map<Request, FutureTask<Optional<PublicPreprint>>> PENDING = new ConcurrentHashMap<>();

    private PublicDownloads() { }

    @FunctionalInterface
    interface Download {
        Optional<PublicPreprint> get() throws IOException, InterruptedException;
    }

    // Two different player selectors can return identical routes at one instant and diverge later.
    private record Request(String key, ProxySelector route) {
        @Override public boolean equals(Object other) {
            return other instanceof Request request && route == request.route && key.equals(request.key);
        }

        @Override public int hashCode() { return 31 * key.hashCode() + System.identityHashCode(route); }
    }

    static Optional<PublicPreprint> share(String key, ProxySelector route, BooleanSupplier active, Download action)
            throws IOException, InterruptedException {
        var request = new Request(key, route);
        var mine = new FutureTask<>(action::get);
        while (true) {
            check(active);
            var pending = PENDING.putIfAbsent(request, mine);
            if (pending == null) {
                pending = mine;
                try {
                    mine.run();
                } finally {
                    PENDING.remove(request, mine);
                }
            }
            try {
                while (true) {
                    try {
                        var file = pending.get(POLL, TimeUnit.NANOSECONDS);
                        check(active);
                        return file;
                    } catch (TimeoutException waiting) {
                        check(active);
                    }
                }
            } catch (ExecutionException failure) {
                check(active);
                var cause = failure.getCause();
                // A stopped owner cannot authorize another send. Let one still-active waiter take over.
                if (pending != mine && (cause instanceof InterruptedException
                        || cause instanceof InterruptedIOException && !(cause instanceof SocketTimeoutException))) {
                    PENDING.remove(request, pending);
                    continue;
                }
                if (cause instanceof InterruptedException stopped) throw stopped;
                if (cause instanceof IOException unavailable) throw unavailable;
                if (cause instanceof RuntimeException invalid) throw invalid;
                if (cause instanceof Error fatal) throw fatal;
                throw new AssertionError(cause);
            }
        }
    }

    private static void check(BooleanSupplier active) throws InterruptedException {
        if (Thread.currentThread().isInterrupted() || !active.getAsBoolean())
            throw new InterruptedException("已取消获取公开原文。");
    }

    private static String site(URI uri) {
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        return "www.arxiv.org".equals(host) ? "arxiv.org" : host;
    }

    static void await(URI uri, BooleanSupplier active) throws IOException, InterruptedException {
        String host = site(uri);
        while (true) {
            check(active);
            long wait;
            synchronized (NEXT) {
                long now = System.nanoTime();
                wait = NEXT.getOrDefault(host, now) - now;
                if (wait <= 0) {
                    if ("arxiv.org".equals(host)) NEXT.put(host, now + ARXIV_DELAY);
                    else NEXT.remove(host);
                    return;
                }
            }
            // Keep longer server cooldowns in force while the manuscript tries other sources.
            if (wait > ARXIV_DELAY) throw new PublicPreprint.FetchException(PublicPreprint.Failure.HTTP_STATUS);
            TimeUnit.NANOSECONDS.sleep(Math.min(wait, POLL));
        }
    }

    static void observe(URI uri, int status, HttpHeaders headers) {
        if (status != 429 && status != 503) return;
        String host = site(uri);
        long delay = retryAfter(headers);
        synchronized (NEXT) {
            long now = System.nanoTime();
            NEXT.values().removeIf(deadline -> deadline - now <= 0);
            if (delay > NEXT.getOrDefault(host, now) - now) NEXT.put(host, now + delay);
        }
    }

    private static long retryAfter(HttpHeaders headers) {
        var values = headers.allValues("Retry-After");
        if (values.size() == 1) {
            String value = values.getFirst().strip();
            try {
                if (value.matches("[0-9]+")) return TimeUnit.SECONDS.toNanos(Long.parseLong(value));
                Instant retry = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                return TimeUnit.NANOSECONDS.convert(Duration.between(Instant.now(), retry));
            } catch (NumberFormatException | DateTimeParseException invalid) {
                // Do not copy a malformed server field into a local diagnostic.
            }
        }
        return TimeUnit.MINUTES.toNanos(1);
    }
}
