package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoCredentialFixture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.ZenodoCredentialDialog.Choice.*;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.*;
import static org.junit.jupiter.api.Assertions.*;

class ZenodoCredentialRaceTest {
    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch resume = new CountDownLatch(1);

    private ZenodoCredentials credentials() {
        return new ZenodoCredentials((site, input) -> ZenodoCredentialFixture.create(site, input, () -> {
            started.countDown();
            try {
                assertTrue(resume.await(10, TimeUnit.SECONDS));
                return 200;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
        }));
    }

    @Test void clearingAReplacementWhileTheInitialProbeRunsCannotRestoreTheTestedToken() throws Exception {
        try (var vault = credentials(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            char[] input = {'t', '1'};
            var result = workers.submit(() -> vault.apply(SANDBOX, "alpha", 0, TEST, input));
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS));
                vault.apply(SANDBOX, "alpha", 0, SAVE, new char[]{'t', '2'});
                long replacement = vault.revision(SANDBOX, "alpha");
                try (var session = vault.open(SANDBOX, "alpha", replacement)) {
                    vault.apply(SANDBOX, "alpha", replacement, CLEAR, null);
                    assertThrows(IOException.class, session::testConnection);
                }
                assertThrows(IOException.class, () -> vault.open(SANDBOX, "alpha", replacement));
                assertThrows(IOException.class,
                        () -> vault.apply(PRODUCTION, "alpha", 0, SAVE, new char[]{'t', '1'}));
            } finally {
                resume.countDown();
            }
            var failure = assertThrows(ExecutionException.class, () -> result.get(10, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, failure.getCause());
            assertArrayEquals(new char[2], input);
            assertEquals(0, vault.revision(SANDBOX, "alpha"));
            vault.apply(PRODUCTION, "alpha", 0, SAVE, new char[]{'t', '1'});
        }
    }

    @Test void clearingOtherAccountsOrSitesDoesNotCancelThePendingProbe() throws Exception {
        try (var vault = credentials(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = workers.submit(() -> vault.apply(SANDBOX, "alpha", 0, TEST, new char[]{'t', '1'}));
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS));
                vault.apply(SANDBOX, "beta", 0, SAVE, new char[]{'t', '2'});
                vault.apply(SANDBOX, "beta", vault.revision(SANDBOX, "beta"), CLEAR, null);
                vault.apply(PRODUCTION, "alpha", 0, SAVE, new char[]{'t', '3'});
                vault.apply(PRODUCTION, "alpha", vault.revision(PRODUCTION, "alpha"), CLEAR, null);
            } finally {
                resume.countDown();
            }
            assertTrue(result.get(10, TimeUnit.SECONDS).contains("草稿列表可读"));
            assertTrue(vault.revision(SANDBOX, "alpha") > 0);
            assertEquals(0, vault.revision(SANDBOX, "beta"));
            assertEquals(0, vault.revision(PRODUCTION, "alpha"));
        }
    }
}
