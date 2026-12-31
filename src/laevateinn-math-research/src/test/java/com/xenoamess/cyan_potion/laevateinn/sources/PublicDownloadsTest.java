package com.xenoamess.cyan_potion.laevateinn.sources;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Overlap synthetic downloads without opening a socket or sharing manuscript state. */
@Timeout(10)
final class PublicDownloadsTest {
    private static final BooleanSupplier ACTIVE = () -> true;
    private static final PublicDownloads.Download DUPLICATE = () -> fail("Duplicate download");

    private static Future<Optional<PublicPreprint>> start(ExecutorService workers, String key,
            CountDownLatch release, PublicDownloads.Download action) throws InterruptedException {
        var started = new CountDownLatch(1);
        var owner = workers.submit(() -> PublicDownloads.share(key, null, ACTIVE, () -> {
            started.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return action.get();
        }));
        assertTrue(started.await(5, TimeUnit.SECONDS));
        return owner;
    }

    // The first permission check precedes joining. A later poll proves that a waiter is attached.
    private static BooleanSupplier releaseWhileWaiting(CountDownLatch release) {
        var checked = new AtomicBoolean();
        return () -> {
            if (checked.getAndSet(true)) release.countDown();
            return true;
        };
    }

    @Test void sameRevisionSharesOneVerifiedFileWhileOtherKeysAndRoutesProceed() throws Exception {
        String key = "arXiv:2401.12345v2";
        var file = PublicPreprint.verify(key, PublicPreprintTest.stamped("2401.12345v2", "Counting trees"));
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var release = new CountDownLatch(1);
            var owner = start(workers, key, release, () -> Optional.of(file));
            assertTrue(PublicDownloads.share("arXiv:2401.12345v1", null, ACTIVE, Optional::empty).isEmpty());
            assertTrue(PublicDownloads.share(key, ProxySelector.of(null), ACTIVE, Optional::empty).isEmpty());
            assertFalse(owner.isDone());
            var second = PublicDownloads.share(key, null, releaseWhileWaiting(release), DUPLICATE);
            assertSame(file, second.orElseThrow());
            assertSame(file, owner.get().orElseThrow());
            assertTrue(PublicDownloads.share(key, null, ACTIVE, Optional::empty).isEmpty());
        }
    }

    @Test void cancellingOneWaiterLeavesTheOwnerAndOtherWaitersRunning() throws Exception {
        String key = "cancel-one";
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var release = new CountDownLatch(1);
            var owner = start(workers, key, release, Optional::empty);
            var active = new AtomicBoolean(true);
            assertThrows(InterruptedException.class, () ->
                    PublicDownloads.share(key, null, () -> active.getAndSet(false), DUPLICATE));
            assertFalse(owner.isDone());
            assertTrue(PublicDownloads.share(key, null, releaseWhileWaiting(release), DUPLICATE).isEmpty());
            assertTrue(owner.get().isEmpty());
        }
    }

    @Test void activeManuscriptCanTakeOverAfterTheOwnerStops() throws Exception {
        String key = "cancel-owner";
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var release = new CountDownLatch(1);
            var owner = start(workers, key, release, () -> { throw new InterruptedException(); });
            assertTrue(PublicDownloads.share(key, null, releaseWhileWaiting(release), Optional::empty).isEmpty());
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, owner::get).getCause());
        }
    }

    @Test void sharedFailureKeepsItsClassificationAndDoesNotPoisonALaterAttempt() throws Exception {
        String key = "timeout";
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var release = new CountDownLatch(1);
            var timeout = new PublicPreprint.FetchException(PublicPreprint.Failure.TIMEOUT);
            var owner = start(workers, key, release, () -> { throw timeout; });
            var failure = assertThrows(PublicPreprint.FetchException.class, () ->
                    PublicDownloads.share(key, null, releaseWhileWaiting(release), DUPLICATE));
            assertEquals(PublicPreprint.Failure.TIMEOUT, failure.failure());
            assertSame(timeout, assertThrows(ExecutionException.class, owner::get).getCause());
            assertTrue(PublicDownloads.share(key, null, ACTIVE, Optional::empty).isEmpty());
        }
    }

    @Test void revocationPreventsBothStartingAndReceivingACompletedDownload() {
        var active = new AtomicBoolean(false);
        assertThrows(InterruptedException.class, () -> PublicDownloads.share("revoked", null, active::get, DUPLICATE));
        active.set(true);
        assertThrows(InterruptedException.class, () -> PublicDownloads.share("revoked", null, active::get, () -> {
            active.set(false);
            return Optional.empty();
        }));
    }

    private static HttpHeaders retry(String... values) {
        return HttpHeaders.of(Map.of("Retry-After", List.of(values)), (_, _) -> true);
    }

    @Test void onlyArxivSpacesOrdinaryRequestsAndWaitingCanBeCancelled() throws Exception {
        PublicDownloads.await(URI.create("https://arxiv.org/pdf/2401.12345"), ACTIVE);
        var active = new AtomicBoolean(true);
        assertThrows(InterruptedException.class, () -> PublicDownloads.await(
                URI.create("https://ARXIV.org/abs/2401.67890"), () -> active.getAndSet(false)));
        var journal = URI.create("https://unthrottled.invalid/paper");
        PublicDownloads.await(journal, ACTIVE);
        PublicDownloads.await(journal, ACTIVE);
    }

    @Test void retryAfterCoversOneHostAcrossPathsAndShorterRepliesCannotLiftIt() throws Exception {
        var first = URI.create("https://JOURNAL.invalid./one");
        var second = URI.create("https://journal.invalid/two");
        PublicDownloads.observe(first, 429, retry("180"));
        PublicDownloads.observe(first, 503, retry("0"));
        var error = assertThrows(PublicPreprint.FetchException.class, () -> PublicDownloads.await(second, ACTIVE));
        assertEquals(PublicPreprint.Failure.HTTP_STATUS, error.failure());
        PublicDownloads.await(URI.create("https://another.invalid/two"), ACTIVE);
    }

    @Test void acceptsHttpDatesAndIgnoresUnrelatedStatuses() throws Exception {
        var uri = URI.create("https://dates.invalid/a");
        var now = ZonedDateTime.now(java.time.ZoneOffset.UTC);
        var future = retry(now.plusHours(1).format(DateTimeFormatter.RFC_1123_DATE_TIME));
        PublicDownloads.observe(uri, 200, future);
        PublicDownloads.observe(uri, 503, retry(now.minusHours(1).format(DateTimeFormatter.RFC_1123_DATE_TIME)));
        PublicDownloads.await(uri, ACTIVE);
        PublicDownloads.observe(uri, 503, future);
        assertThrows(PublicPreprint.FetchException.class, () -> PublicDownloads.await(uri, ACTIVE));
    }

    @Test void shortServerWaitCanBeRevokedAndMalformedDelaysHaveASafeFallback() {
        var uri = URI.create("https://slow.invalid/paper");
        PublicDownloads.observe(uri, 429, retry("5"));
        var active = new AtomicBoolean(true);
        assertThrows(InterruptedException.class, () -> PublicDownloads.await(uri, () -> active.getAndSet(false)));
        PublicDownloads.observe(uri, 429, retry("invalid-private-value"));
        var failure = assertThrows(PublicPreprint.FetchException.class, () -> PublicDownloads.await(uri, ACTIVE));
        assertFalse(failure.getMessage().contains("private"));
    }
}
