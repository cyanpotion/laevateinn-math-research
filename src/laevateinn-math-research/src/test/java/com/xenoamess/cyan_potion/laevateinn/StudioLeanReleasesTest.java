package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains.Catalog;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
final class StudioLeanReleasesTest {
    private static final Catalog OLD = new Catalog(List.of("v4.10.0"), Instant.parse("2024-08-01T10:00:00Z"), true);
    private static final Catalog NEW = new Catalog(List.of("v4.11.0"), Instant.parse("2024-09-01T10:00:00Z"), true);

    @TempDir Path home;

    private static void finish(ResearchSession room) throws InterruptedException {
        while (room.leanRefresh.checking()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    @Test void slowCheckRunsOnceThroughTheRoomsProxyWithoutBlockingOrChangingPins() throws Exception {
        Path profile = Files.createDirectory(home.resolve("档案"));
        Preference.LEAN.save(profile, "v4.9.0");
        LeanToolchains.saveCache(profile, OLD);
        Path paper = Files.createDirectories(home.resolve("researches/paper"));
        LeanToolchains.lock(paper, "v4.8.0");
        var waiting = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var room = new ResearchSession(home, profile, false)) {
            assertEquals(LeanToolchains.offline(OLD), room.releases);
            var message = room.message;
            StudioLeanReleases.Query slow = proxy -> {
                calls.incrementAndGet();
                assertSame(room.network, proxy);
                waiting.countDown();
                release.await();
                return NEW;
            };
            room.startLeanReleaseCheck(slow);
            room.startLeanReleaseCheck(slow);
            assertTrue(waiting.await(5, TimeUnit.SECONDS));
            room.tick();
            assertTrue(room.progress.isEmpty());
            assertFalse(room.researchInProgress());
            assertTrue(room.leanRefresh.description(room.releases).contains("上次确认 v4.10.0"));
            assertTrue(LeanToolchains.resolve(LeanToolchains.latest(), room.releases).isEmpty());
            release.countDown();
            finish(room);
            assertEquals(1, calls.get());
            assertEquals(NEW, room.releases);
            assertEquals(message, room.message);
            assertEquals("v4.9.0", room.lean.version());
            assertEquals("v4.9.0", Preference.LEAN.read(profile).orElseThrow());
            assertEquals("leanprover/lean4:v4.8.0", LeanToolchains.readLock(paper).orElseThrow());
            assertEquals(LeanToolchains.offline(NEW), LeanToolchains.cached(profile));
        }
    }

    @Test void offlineLaunchKeepsTheLastConfirmationWithoutClaimingItIsCurrent() throws Exception {
        Path profile = Files.createDirectory(home.resolve("profile"));
        LeanToolchains.saveCache(profile, OLD);
        try (var room = new ResearchSession(home, profile, false)) {
            room.startLeanReleaseCheck(proxy -> { throw new IOException("private proxy details"); });
            finish(room);
            assertEquals(LeanToolchains.offline(OLD), room.releases);
            assertEquals(room.releases, LeanToolchains.cached(profile));
            assertTrue(LeanToolchains.resolve(room.lean, room.releases).isEmpty());
            String status = room.leanRefresh.description(room.releases);
            assertTrue(status.contains("本次未确认") && status.contains("上次确认 v4.10.0"));
            assertFalse(status.contains("private"));
        }
    }

    @Test void lateResponseAfterCloseCannotOverwriteAnotherLaunch() throws Exception {
        Path profile = Files.createDirectory(home.resolve("profile"));
        var waiting = new CountDownLatch(1);
        var worker = new AtomicReference<Thread>();
        try (var room = new ResearchSession(home, profile, false)) {
            room.startLeanReleaseCheck(proxy -> {
                worker.set(Thread.currentThread());
                waiting.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException ignored) {
                    // Simulate a transport which returns a result even after cancellation.
                }
                return OLD;
            });
            assertTrue(waiting.await(5, TimeUnit.SECONDS));
            LeanToolchains.saveCache(profile, NEW);
        }
        worker.get().join();
        assertEquals(LeanToolchains.offline(NEW), LeanToolchains.cached(profile));
    }

    @Test void malformedCacheIsIgnoredAndReplacedOnlyOnSuccess() throws Exception {
        Path profile = Files.createDirectory(home.resolve("profile"));
        var cache = Files.createDirectory(profile.resolve("studio")).resolve("lean-stable.txt");
        Files.writeString(cache, "v4.11.0-rc1\t2024-08-01T10:00:00Z");
        try (var room = new ResearchSession(home, profile, false)) {
            assertEquals(LeanToolchains.offline(), room.releases);
            room.startLeanReleaseCheck(proxy -> NEW);
            finish(room);
            assertEquals("leanprover/lean4:v4.11.0", LeanToolchains.resolve(room.lean, room.releases).orElseThrow());
            assertEquals(LeanToolchains.offline(NEW), LeanToolchains.cached(profile));
            assertTrue(Preference.LEAN.read(profile).isEmpty());
        }
    }
}
