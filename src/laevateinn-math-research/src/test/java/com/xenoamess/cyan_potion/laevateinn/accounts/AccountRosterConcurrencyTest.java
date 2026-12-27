package com.xenoamess.cyan_potion.laevateinn.accounts;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountRosterConcurrencyTest {
    @TempDir Path home;

    @Test void staleEditsCannotRemoveARegistrationOrRevertPriority() throws Exception {
        var first = SyntheticAccounts.open(home);
        var a = first.add("个人研究");
        var b = first.add("实验室");
        var stale = SyntheticAccounts.open(home);
        first.move(b, 0);
        var c = first.add("合作组");

        assertThrows(IOException.class, () -> stale.rename(a, "旧窗口"));
        assertThrows(IOException.class, () -> stale.move(a, 0));
        assertThrows(IOException.class, () -> stale.add("旧注册"));
        try (var paths = Files.list(home.resolve("accounts"))) {
            assertEquals(3, paths.filter(Files::isDirectory).count());
        }
        assertEquals(List.of(b, a, c), SyntheticAccounts.open(home).profiles().stream()
                .map(ChatGptAccounts.Profile::id).toList());
    }

    @Test void aLateUsageStopPreservesConcurrentChangesAndPreventsDispatchAcrossWindows() throws Exception {
        var running = SyntheticAccounts.open(home);
        var a = running.add("个人研究");
        running.login(a);
        running.select(a);
        var settings = SyntheticAccounts.open(home);
        settings.login(a);
        settings.select(a);
        settings.rename(a, "已改名");
        var b = settings.add("新注册");
        settings.move(b, 0);

        assertTrue(running.markUsageLimited(a));
        var received = running.profiles().getFirst().usageStoppedAt().orElseThrow();
        assertThrows(IOException.class, () -> settings.accessToken(a));
        assertTrue(settings.profiles().getLast().usageLimited());
        assertEquals(received, settings.profiles().getLast().usageStoppedAt().orElseThrow());
        assertTrue(settings.preferredForNewTask().isEmpty());
        var onDisk = SyntheticAccounts.open(home).profiles();
        assertEquals(List.of("新注册", "已改名"), onDisk.stream().map(ChatGptAccounts.Profile::alias).toList());
        assertTrue(onDisk.getLast().usageLimited());
        settings.resumeAfterUsageCheck(a);
        assertEquals("synthetic-" + a, settings.accessToken(a));
    }

    @Test void lateStopFromAnAlreadyPausedWindowStillRepausesTheResumedRegistration() throws Exception {
        var running = SyntheticAccounts.open(home);
        var a = running.add("个人研究");
        running.login(a);
        running.select(a);
        var other = SyntheticAccounts.open(home);
        other.markUsageLimited(a);
        assertThrows(IOException.class, () -> running.accessToken(a));
        running.resumeAfterUsageCheck(a);

        // A second in-flight request reports a stop after the player's earlier check.
        other.markUsageLimited(a);
        assertThrows(IOException.class, () -> running.accessToken(a));
        assertTrue(SyntheticAccounts.open(home).profiles().getFirst().usageLimited());
    }

    @Test void stopDeliveredToCancelledWorkerPersistsOnlyForTheOriginalRegistration() throws Exception {
        var running = SyntheticAccounts.open(home);
        var a = running.add("个人研究");
        var b = running.add("实验室");
        running.login(a);
        running.login(b);
        running.select(b);

        boolean interrupted;
        Thread.currentThread().interrupt();
        try {
            assertTrue(running.markUsageLimited(a));
        } finally {
            interrupted = Thread.interrupted();
        }
        assertTrue(interrupted);
        assertEquals("synthetic-" + b, running.accessToken(b));
        var reopened = SyntheticAccounts.open(home);
        assertEquals(List.of(a), reopened.profiles().stream().filter(ChatGptAccounts.Profile::usageLimited)
                .map(ChatGptAccounts.Profile::id).toList());
        reopened.login(a);
        reopened.select(a);
        assertThrows(IOException.class, () -> reopened.accessToken(a));
        reopened.resumeAfterUsageCheck(a);
        assertEquals("synthetic-" + a, reopened.accessToken(a));
    }

    @Test void confirmationForAnOlderStopCannotClearANewerStop() throws Exception {
        var running = SyntheticAccounts.open(home);
        var a = running.add("个人研究");
        running.login(a);
        running.select(a);
        var other = SyntheticAccounts.open(home);
        running.markUsageLimited(a);
        other.markUsageLimited(a);

        assertThrows(IOException.class, () -> running.resumeAfterUsageCheck(a));
        assertThrows(IOException.class, () -> running.accessToken(a));
        assertTrue(SyntheticAccounts.open(home).profiles().getFirst().usageLimited());
    }

    @Test void staleRenameCannotClearAnotherWindowsPause() throws Exception {
        var current = SyntheticAccounts.open(home);
        var a = current.add("个人研究");
        var stale = SyntheticAccounts.open(home);
        current.markUsageLimited(a);
        assertThrows(IOException.class, () -> stale.rename(a, "实验室"));
        assertTrue(SyntheticAccounts.open(home).profiles().getFirst().usageLimited());
    }
}
