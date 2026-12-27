package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class RememberedAccountsTest {
    @TempDir Path directory;
    private final Map<UUID, LocalSession> sessions = new HashMap<>();

    private LocalSession session(Path path) {
        return sessions.computeIfAbsent(UUID.fromString(path.getFileName().toString()), id -> new LocalSession());
    }

    private static final class LocalSession implements ChatGptAccounts.Session {
        private Account current;
        private boolean saved = true;
        private boolean busy;
        private int restores;
        private int requests;
        private int disconnects;
        private int logouts;
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch proceed = new CountDownLatch(1);

        public boolean restore() {
            restores++;
            if (busy) return false;
            current = new Account("same@example.test", true);
            return saved;
        }

        public boolean restoreBusy() { return busy; }
        public boolean remembered() { return saved; }
        public Optional<Account> account() { return Optional.ofNullable(current); }

        public Account login() throws InterruptedException {
            started.countDown();
            proceed.await();
            saved = true;
            return current = new Account("same@example.test", true);
        }

        public String accessToken() throws InterruptedException {
            requests++;
            started.countDown();
            proceed.await();
            return "synthetic";
        }

        public boolean logout() {
            logouts++;
            saved = false;
            current = null;
            return true;
        }

        public void disconnect() {
            disconnects++;
            current = null;
        }
    }

    private UUID register(ChatGptAccounts accounts, String alias) throws Exception {
        UUID id = accounts.add(alias);
        accounts.login(id);
        return id;
    }

    @Test
    void syntheticRegistrationReportsALockedVaultButNotAnEmptyLockFile() throws Exception {
        var first = SyntheticAccounts.open(directory);
        var id = register(first, "模拟占用");
        first.disconnect();
        Path guard = directory.resolve("accounts").resolve(id.toString()).resolve(".renewal.lock");
        try (var channel = FileChannel.open(guard, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
             var held = channel.lock()) {
            var waiting = new ChatGptAccounts(directory, null, true);
            assertTrue(waiting.profiles().getFirst().restoreBusy());
            assertTrue(waiting.profiles().getFirst().identity().isEmpty());
            waiting.disconnect();
            assertFalse(waiting.profiles().getFirst().restoreBusy());
            assertTrue(held.isValid());
        }
        var unlocked = new ChatGptAccounts(directory, null, true);
        assertFalse(unlocked.profiles().getFirst().restoreBusy());
        assertTrue(unlocked.profiles().getFirst().identity().isEmpty());
        unlocked.disconnect();
    }

    @Test
    void onlyConfirmedRestoreContentionAppearsAndNeverChangesSelectionOrPriority() throws Exception {
        var first = SyntheticAccounts.open(directory);
        var busy = register(first, "正占用");
        var missing = register(first, "未保存");
        var ready = register(first, "可用");
        first.disconnect();
        Path roster = directory.resolve("accounts/roster.json");
        byte[] before = Files.readAllBytes(roster);
        sessions.put(busy, new LocalSession());
        sessions.get(busy).busy = true;
        sessions.put(missing, new LocalSession());
        sessions.get(missing).saved = false;

        var reopened = new ChatGptAccounts(directory, true, this::session);
        var profiles = reopened.profiles();
        var blocked = profiles.getFirst();
        assertEquals(busy, blocked.id());
        assertTrue(blocked.restoreBusy());
        assertTrue(blocked.identity().isEmpty());
        assertFalse(blocked.availableForNewTask());
        assertFalse(reopened.remembered(busy));
        assertEquals("Profile[" + busy + "]", blocked.toString());
        assertFalse(profiles.get(1).restoreBusy());
        assertTrue(profiles.get(1).identity().isEmpty());
        assertFalse(profiles.getLast().restoreBusy());
        assertTrue(profiles.stream().noneMatch(ChatGptAccounts.Profile::selected));
        assertThrows(IllegalStateException.class, () -> reopened.select(busy));
        assertEquals(ready, reopened.preferredForNewTask().orElseThrow());
        assertTrue(sessions.values().stream().allMatch(s -> s.restores == 1 && s.requests == 0));
        assertArrayEquals(before, Files.readAllBytes(roster));

        reopened.select(ready);
        sessions.get(busy).proceed.countDown();
        reopened.login(busy);
        // Even a stale restore flag cannot accompany a newly verified identity.
        assertTrue(reopened.profiles().getFirst().identity().isPresent());
        assertFalse(reopened.profiles().getFirst().restoreBusy());
        assertTrue(reopened.profiles().getLast().selected());
        assertEquals(busy, reopened.preferredForNewTask().orElseThrow());
    }

    @Test
    void rememberedAccountsRemainUnselectedAndPausedUntilExplicitlyResumed() throws Exception {
        var first = SyntheticAccounts.open(directory);
        var paused = register(first, "实验室");
        var other = register(first, "个人");
        first.select(paused);
        first.markUsageLimited(paused);
        var original = first.profiles().getFirst();
        first.disconnect();

        var ordinary = new ChatGptAccounts(directory, this::session);
        assertTrue(ordinary.profiles().stream().allMatch(p -> p.identity().isEmpty()));
        assertTrue(sessions.values().stream().allMatch(s -> s.restores == 0));
        var reopened = new ChatGptAccounts(directory, true, this::session);
        assertTrue(reopened.profiles().stream().allMatch(p -> !p.selected() && p.identity().isPresent()));
        assertTrue(reopened.remembered(paused));
        assertTrue(reopened.remembered(other));
        assertFalse(reopened.remembered(null));
        assertFalse(reopened.remembered(UUID.randomUUID()));
        var restored = reopened.profiles().getFirst();
        assertEquals(original.lastVerifiedAt(), restored.lastVerifiedAt());
        assertEquals(original.usageStoppedAt(), restored.usageStoppedAt());
        assertTrue(restored.usageLimited());
        assertThrows(IOException.class, () -> reopened.accessToken(other));
        reopened.select(paused);
        assertThrows(IOException.class, () -> reopened.accessToken(paused));
        assertEquals(other, reopened.preferredForNewTask().orElseThrow());
        assertTrue(sessions.values().stream().allMatch(s -> s.restores == 1 && s.requests == 0));

        reopened.resumeAfterUsageCheck(paused);
        sessions.get(paused).proceed.countDown();
        assertEquals("synthetic", reopened.accessToken(paused));
        assertTrue(reopened.logout(other));
        assertFalse(reopened.remembered(other));
        reopened.disconnect();
        reopened.disconnect();
        assertFalse(reopened.remembered(paused));
        assertTrue(reopened.profiles().stream().allMatch(p -> !p.selected() && p.identity().isEmpty()));
        assertEquals(0, sessions.get(paused).logouts);
        assertEquals(1, sessions.get(paused).disconnects);
        assertEquals(1, sessions.get(other).logouts);
        var next = new ChatGptAccounts(directory, true, this::session);
        next.select(paused);
        assertThrows(IllegalStateException.class, () -> next.select(other));
    }

    @Test
    void unverifiedIncompleteAndReplacedBindingsNeverReachLocalRestoration() throws Exception {
        var first = SyntheticAccounts.open(directory);
        var unverified = register(first, "旧版导入");
        var incomplete = register(first, "缺主体");
        var noClient = register(first, "缺客户端");
        var replaced = register(first, "已替换");
        var healthy = register(first, "可用");
        first.disconnect();
        var json = new ObjectMapper();
        Path roster = directory.resolve("accounts/roster.json");
        var root = json.readTree(roster.toFile());
        var entries = root.path("entries");
        ((ObjectNode) entries.get(0)).put("verifiedAt", 0);
        ((ObjectNode) entries.get(1)).remove("subjectHash");
        ((ObjectNode) entries.get(2)).remove("client");
        json.writeValue(roster.toFile(), root);
        var binding = roster.resolveSibling(replaced.toString()).resolve("chatgpt-registration.json").toFile();
        var swapped = (ObjectNode) json.readTree(binding);
        json.writeValue(binding, swapped.put("subjectHash", "different"));
        byte[] before = Files.readAllBytes(roster);

        var reopened = new ChatGptAccounts(directory, true, this::session);
        for (var id : new UUID[]{ unverified, incomplete, noClient, replaced }) {
            assertEquals(0, sessions.get(id).restores);
            assertFalse(reopened.remembered(id));
            assertThrows(IllegalStateException.class, () -> reopened.select(id));
        }
        assertEquals(1, sessions.get(healthy).restores);
        reopened.select(healthy);
        assertArrayEquals(before, Files.readAllBytes(roster));
    }

    @Test
    void closingCannotUndoAnExplicitSignOutDuringBrowserLogin() throws Exception {
        var first = SyntheticAccounts.open(directory);
        var id = register(first, "已选退出");
        first.disconnect();
        var accounts = new ChatGptAccounts(directory, true, this::session);
        var session = sessions.get(id);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var login = workers.submit(() -> accounts.login(id));
            try {
                session.started.await();
                assertTrue(accounts.logout(id));
                accounts.disconnect();
            } finally {
                session.proceed.countDown();
            }
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, login::get).getCause());
        }
        assertFalse(session.saved);
        assertTrue(session.account().isEmpty());
    }

    @Test
    void closingDuringLoginAndRefreshRejectsBothLateResultsWithoutRevocation() throws Exception {
        var first = SyntheticAccounts.open(directory);
        var active = register(first, "当前");
        var pending = register(first, "正在重新登录");
        first.disconnect();
        var accounts = new ChatGptAccounts(directory, true, this::session);
        accounts.select(active);
        var before = accounts.profiles().getLast().lastVerifiedAt();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var login = workers.submit(() -> accounts.login(pending));
            var token = workers.submit(() -> accounts.accessToken(active));
            try {
                sessions.get(pending).started.await();
                sessions.get(active).started.await();
                accounts.disconnect();
                assertThrows(InterruptedException.class, () -> accounts.login(active));
                assertThrows(IllegalStateException.class, () -> accounts.select(pending));
                assertFalse(accounts.logout(active));
            } finally {
                sessions.values().forEach(s -> s.proceed.countDown());
            }
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, login::get).getCause());
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, token::get).getCause());
        }
        assertEquals(before, accounts.profiles().getLast().lastVerifiedAt());
        assertTrue(sessions.values().stream().allMatch(s -> s.account().isEmpty() && s.logouts == 0));
        assertTrue(accounts.profiles().stream().allMatch(p -> !p.selected() && p.identity().isEmpty()));
    }
}
