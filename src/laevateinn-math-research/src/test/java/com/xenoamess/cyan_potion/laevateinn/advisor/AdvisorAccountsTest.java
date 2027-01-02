package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts.Refresh;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class AdvisorAccountsTest {
    private static final Consumer<String> IGNORE = text -> { };
    @TempDir Path home;
    private ChatGptAccounts accounts;
    private int requests;
    private int logoutCalls;
    private int closes;
    private boolean offline;
    private boolean delayModels;
    private UUID replacedCatalog;
    private Consumer<String> buffered;
    private UUID delayedLogin;
    private final CompletableFuture<Void> startLogin = new CompletableFuture<>();
    private final CompletableFuture<Void> deliverLimit = new CompletableFuture<>();
    private final CountDownLatch preview = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    private Advisor open() throws IOException {
        accounts = SyntheticAccounts.open(home);
        return new Advisor(home, accounts, Offline::new);
    }

    @Test void rememberedStartupDoesNotSelectARegistrationOrFetchModels() throws Exception {
        UUID owner;
        try (var advisor = open()) {
            owner = advisor.addAccount("A");
            advisor.login(owner);
            advisor.selectAccount(owner);
            advisor.select(owner.toString(), "high");
        }
        var offline = new java.net.ProxySelector() {
            @Override public List<java.net.Proxy> select(java.net.URI uri) {
                throw new AssertionError("Opening a profile must not request a network route");
            }
            @Override public void connectFailed(java.net.URI uri, java.net.SocketAddress address, IOException failure) {
                fail("Unexpected connection attempt");
            }
        };
        try (var reopened = Advisor.withAccounts(home, home, offline, true)) {
            assertEquals(owner, reopened.profiles().getFirst().id());
            assertFalse(reopened.remembered(owner), "A registration alone cannot restore a session");
            assertFalse(reopened.planEnabled());
            assertTrue(reopened.selectedAccount().isEmpty());
            assertTrue(reopened.listModels().isEmpty());
            assertEquals("xhigh", reopened.effort());
            assertThrows(Advisor.Notice.class, () -> reopened.chat(owner, "old approval", IGNORE));
        }
    }

    @Test void expiredFirstRefreshDropsTheSelectionAndRequiresExplicitReauthorization() throws Exception {
        UUID a;
        UUID b;
        try (var first = open()) {
            a = first.addAccount("A");
            b = first.addAccount("B");
            first.login(a);
            first.login(b);
        }
        var refresh = new HashMap<UUID, Refresh>();
        refresh.put(a, Refresh.EXPIRED);
        accounts = SyntheticAccounts.restore(home, id -> refresh.getOrDefault(id, Refresh.OK));
        try (var advisor = new Advisor(home, accounts, Offline::new, true)) {
            assertTrue(advisor.remembered(a));
            var notice = assertThrows(Advisor.Notice.class, () -> advisor.selectAccount(a));
            assertFalse(notice.getMessage().contains("SENSITIVE"));
            assertFalse(advisor.remembered(a));
            assertFalse(advisor.signedIn());
            assertFalse(advisor.planEnabled());
            assertTrue(advisor.selectedAccount().isEmpty());
            assertTrue(advisor.listModels().isEmpty());
            assertTrue(advisor.remembered(b));
            assertThrows(Advisor.Notice.class, advisor::login, "Multiple accounts require a new choice");
            advisor.selectAccount(b);
            assertEquals(b, advisor.selectedAccount().orElseThrow());
            refresh.remove(a);
            advisor.login(a);
            assertEquals(b, advisor.selectedAccount().orElseThrow());
            advisor.selectAccount(a);
            assertEquals(a.toString(), advisor.listModels().getFirst().slug());
        }
    }

    @Test void offlineFirstRefreshCanRetryButAnIndependentExpiredRefreshHidesTheOldPin() throws Exception {
        UUID owner;
        try (var first = open()) {
            owner = first.addAccount("A");
            first.login(owner);
        }
        var refresh = new java.util.concurrent.atomic.AtomicReference<>(Refresh.OFFLINE);
        accounts = SyntheticAccounts.restore(home, id -> refresh.get());
        try (var advisor = new Advisor(home, accounts, Offline::new, true)) {
            var notice = assertThrows(Advisor.Notice.class, () -> advisor.selectAccount(owner));
            assertTrue(notice.getMessage().contains("网络"));
            assertFalse(notice.getMessage().contains("SENSITIVE"));
            assertTrue(advisor.remembered(owner));
            assertTrue(advisor.planEnabled());
            assertEquals(owner, advisor.selectedAccount().orElseThrow());
            assertTrue(advisor.listModels().isEmpty());
            refresh.set(Refresh.OK);
            assertEquals(owner.toString(), advisor.refreshModels().getFirst().slug());
            advisor.select(owner.toString(), "high");
            // Codex also retrieves a token directly from the roster, outside Advisor.run().
            refresh.set(Refresh.EXPIRED);
            assertThrows(IOException.class, () -> accounts.accessToken(owner));
            assertEquals("最新 Astra", advisor.model());
            assertEquals("xhigh", advisor.effort());
            assertTrue(advisor.selectedAccount().isEmpty());
            assertTrue(advisor.listModels().isEmpty());
            assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, "stale", IGNORE));
            assertEquals(0, requests);
        }
    }

    @Test void rememberedExitCancelsWorkAndDropsTheSelectionWithoutAnExplicitLogout() throws Exception {
        accounts = SyntheticAccounts.open(home);
        var advisor = new Advisor(home, accounts, Offline::new, true);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); advisor) {
            UUID owner = advisor.addAccount("A");
            advisor.login(owner);
            advisor.selectAccount(owner);
            advisor.select(owner.toString(), "high");
            assertFalse(advisor.remembered(owner), "A login is not evidence that a session was saved");
            var pending = pool.submit(() -> advisor.chat(owner, "pause", IGNORE));
            try {
                assertTrue(preview.await(5, TimeUnit.SECONDS));
                advisor.close();
                var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
                assertInstanceOf(InterruptedException.class, failure.getCause());
            } finally {
                release.countDown();
            }
            assertFalse(advisor.remembered(owner));
            assertTrue(advisor.selectedAccount().isEmpty());
            assertTrue(advisor.listModels().isEmpty());
            assertFalse(advisor.planEnabled());
            assertEquals("xhigh", advisor.effort());
            assertTrue(accounts.profiles().stream().noneMatch(ChatGptAccounts.Profile::selected));
            assertThrows(IOException.class, () -> accounts.add("closed"));
            assertThrows(Advisor.Notice.class, () -> advisor.refreshModels());
        }
        assertEquals(0, logoutCalls);
        assertEquals(1, closes);
        assertEquals(1, requests);
    }

    @Test void explicitLogoutStillSignsOutAndTheLegacyConstructorStillLogsOutOnClose() throws Exception {
        accounts = SyntheticAccounts.open(home);
        try (var advisor = new Advisor(home, accounts, Offline::new, true)) {
            UUID id = advisor.addAccount("A");
            advisor.login(id);
            advisor.selectAccount(id);
            assertTrue(advisor.logout(id));
            assertEquals(1, logoutCalls);
            assertTrue(advisor.selectedAccount().isEmpty());
        }
        assertEquals(1, logoutCalls);
        try (var advisor = open()) {
            UUID id = advisor.profiles().getFirst().id();
            advisor.login(id);
            advisor.selectAccount(id);
        }
        assertEquals(2, logoutCalls);
        assertEquals(2, closes);
    }

    @Test void importsLegacyRegistrationAndKeepsPrioritySeparateFromSelection() throws Exception {
        Path legacy = home.resolve("chatgpt-registration.json");
        String original = """
                {"host":"urn:uuid:test","client":"legacy","subjectHash":"sample"}
                """;
        Files.writeString(legacy, original);
        UUID first;
        UUID second;
        try (var advisor = Advisor.withAccounts(home, home)) {
            first = advisor.profiles().getFirst().id();
            second = advisor.addAccount("实验室");
            advisor.renameAccount(first, "个人");
            advisor.moveAccount(second, 0);
            assertTrue(advisor.selectedAccount().isEmpty());
            assertThrows(Advisor.Notice.class, () -> advisor.selectAccount(second));
        }
        try (var advisor = open()) {
            assertEquals(List.of(second, first), advisor.profiles().stream().map(ChatGptAccounts.Profile::id).toList());
            assertThrows(Advisor.Notice.class, advisor::login);
            advisor.login(first);
            advisor.login(second);
            assertTrue(advisor.selectedAccount().isEmpty());
            assertTrue(advisor.listModels().isEmpty());
            advisor.selectAccount(first);
            assertEquals(first, advisor.selectedAccount().orElseThrow());
            advisor.select(first.toString(), "high");
            assertEquals(first.toString(), advisor.chat(first, "approved", IGNORE));
            advisor.moveAccount(first, 0);
            assertEquals(first, advisor.selectedAccount().orElseThrow());
            assertEquals(original, Files.readString(legacy));
        }
    }

    @Test void oldQueuedTasksAndOldModelCatalogCannotFollowASelectionChange() throws Exception {
        try (var advisor = open()) {
            UUID a = advisor.addAccount("A");
            UUID b = advisor.addAccount("B");
            advisor.login(a);
            advisor.selectAccount(a);
            advisor.select(a.toString(), "high");
            advisor.login(b);
            assertEquals(a.toString(), advisor.model());
            advisor.selectAccount(b);
            assertEquals("xhigh", advisor.effort());
            assertEquals(b.toString(), advisor.listModels().getFirst().slug());
            assertThrows(Advisor.Notice.class, () -> advisor.chat(a, "old chat", IGNORE));
            assertThrows(Advisor.Notice.class, () -> advisor.draw(a, "old topics", IGNORE));
            assertThrows(Advisor.Notice.class, () -> advisor.research(a, 1, "old paper", IGNORE));
            assertThrows(Advisor.Notice.class, () -> advisor.codex(a, home, home, UUID.randomUUID()));
            assertEquals(0, requests);
            advisor.select(b.toString(), "high");
            assertEquals(b.toString(), advisor.chat(b, "approved", IGNORE));
            offline = true;
            assertThrows(Advisor.Notice.class, () -> advisor.selectAccount(a));
            assertTrue(advisor.listModels().isEmpty());
            assertEquals(a, advisor.selectedAccount().orElseThrow());
            assertThrows(Advisor.Notice.class, () -> advisor.chat(a, "no catalog", IGNORE));
            assertEquals(1, requests);
        }
    }

    @Test void newSignInAndDeletionRespectActiveWorkAndDoNotTransferItsOwner() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var advisor = open()) {
            var owner = advisor.loginNewAccount(uri -> fail());
            assertTrue(advisor.selectedAccount().isEmpty());
            advisor.selectAccount(owner);
            advisor.select(owner.toString(), "high");
            var other = advisor.loginNewAccount(uri -> fail());
            var pending = pool.submit(() -> advisor.chat(owner, "pause", IGNORE));
            try {
                assertTrue(preview.await(5, TimeUnit.SECONDS));
                assertThrows(Advisor.Notice.class, () -> advisor.deleteAccount(owner));
                assertThrows(Advisor.Notice.class, () -> advisor.loginNewAccount(uri -> fail()));
                advisor.deleteAccount(other);
                assertEquals(owner, advisor.selectedAccount().orElseThrow());
            } finally {
                release.countDown();
            }
            assertEquals(owner.toString(), pending.get(5, TimeUnit.SECONDS));
            try (var agent = advisor.codex(owner, home.resolve("unused"), home, UUID.randomUUID())) {
                assertFalse(agent.running());
                assertThrows(Advisor.Notice.class, () -> advisor.deleteAccount(owner));
            }
            advisor.deleteAccount(owner);
            assertTrue(advisor.profiles().isEmpty());
            assertTrue(advisor.listModels().isEmpty());
            var replacement = advisor.loginNewAccount(uri -> fail());
            assertNotEquals(owner, replacement);
            assertTrue(advisor.selectedAccount().isEmpty());
            advisor.selectAccount(replacement);
            assertEquals("xhigh", advisor.effort());
            assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, "old approval", IGNORE));
            assertEquals(1, requests);
        }
    }

    @Test void accountCannotChangeDuringAStreamOrAnOutstandingCodexHandle() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var advisor = open()) {
            UUID a = advisor.addAccount("A");
            UUID b = advisor.addAccount("B");
            advisor.login(a);
            advisor.login(b);
            advisor.selectAccount(a);
            advisor.select(a.toString(), "high");
            var pending = pool.submit(() -> advisor.chat(a, "pause", IGNORE));
            try {
                assertTrue(preview.await(5, TimeUnit.SECONDS));
                assertThrows(Advisor.Notice.class, () -> advisor.selectAccount(b));
                assertThrows(Advisor.Notice.class, () -> advisor.login(a));
                assertEquals(a, advisor.selectedAccount().orElseThrow());
            } finally {
                release.countDown();
            }
            assertEquals(a.toString(), pending.get(5, TimeUnit.SECONDS));
            try (var agent = advisor.codex(a, home.resolve("unused"), home, UUID.randomUUID())) {
                assertFalse(agent.running());
                assertThrows(Advisor.Notice.class, () -> advisor.selectAccount(b));
            }
            advisor.selectAccount(b);
            assertTrue(advisor.logout(a));
            assertTrue(advisor.planEnabled());
            assertEquals(b, advisor.selectedAccount().orElseThrow());
        }
    }

    @Test void returningToARegistrationRestoresItsPinWithoutBorrowingAnotherCatalog() throws Exception {
        try (var advisor = open()) {
            UUID first = advisor.addAccount("A");
            UUID second = advisor.addAccount("B");
            advisor.login(first);
            advisor.login(second);
            advisor.selectAccount(first);
            advisor.select(first.toString(), "high");
            advisor.selectAccount(second);
            assertEquals("xhigh", advisor.effort());
            advisor.select(second.toString(), "high");
            advisor.moveAccount(second, 0);
            advisor.renameAccount(first, "Lab");

            // Even when a newer Astra is now available, never silently change an ongoing paper's model.
            replacedCatalog = first;
            advisor.selectAccount(first);
            assertEquals("gpt-7-astra", advisor.listModels().getFirst().slug());
            assertEquals(first.toString(), advisor.model());
            assertEquals("high", advisor.effort());
            assertThrows(Advisor.Notice.class, () -> advisor.chat(first, "unapproved model", IGNORE));
            assertThrows(Advisor.Notice.class, () -> advisor.codex(first, home, home, UUID.randomUUID()));
            assertEquals(0, requests);
            advisor.select("", "xhigh");
            assertEquals(first.toString(), advisor.chat(first, "approved", IGNORE));

            advisor.selectAccount(second);
            assertEquals(second.toString(), advisor.model());
            assertEquals("high", advisor.effort());
            assertEquals(second.toString(), advisor.chat(second, "approved", IGNORE));
            advisor.selectAccount(first);
            assertEquals("gpt-7-astra", advisor.model());
            assertEquals("xhigh", advisor.effort());
        }
    }

    @Test void logoutOfSelectedAccountLeavesOtherLoginAlone() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var advisor = open()) {
            UUID a = advisor.addAccount("A");
            UUID b = advisor.addAccount("B");
            advisor.login(a);
            advisor.selectAccount(a);
            delayedLogin = b;
            var login = pool.submit(() -> { advisor.login(b); return null; });
            try {
                assertTrue(preview.await(5, TimeUnit.SECONDS));
                assertTrue(advisor.logout(a));
            } finally {
                startLogin.complete(null);
            }
            login.get(5, TimeUnit.SECONDS);
            assertTrue(advisor.selectedAccount().isEmpty());
            assertTrue(advisor.profiles().getFirst().identity().isEmpty());
            advisor.selectAccount(b);
            assertEquals(b, advisor.selectedAccount().orElseThrow());
        }
    }

    @Test void logoutRejectsAQueuedLoginForThatRegistrationOnly() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var advisor = open()) {
            UUID a = advisor.addAccount("A");
            UUID b = advisor.addAccount("B");
            advisor.login(a);
            advisor.selectAccount(a);
            delayedLogin = b;
            var login = pool.submit(() -> { advisor.login(b); return null; });
            try {
                assertTrue(preview.await(5, TimeUnit.SECONDS));
                assertTrue(advisor.logout(b));
            } finally {
                startLogin.complete(null);
            }
            var failure = assertThrows(ExecutionException.class, () -> login.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertTrue(advisor.profiles().getLast().identity().isEmpty());
            assertEquals(a, advisor.selectedAccount().orElseThrow());
            assertEquals(a.toString(), advisor.listModels().getFirst().slug());
        }
    }

    @Test void stoppedPlanStaysBoundUntilExplicitResumeEvenAfterReopening() throws Exception {
        UUID a;
        try (var advisor = open()) {
            a = advisor.addAccount("A");
            UUID b = advisor.addAccount("B");
            advisor.login(a);
            advisor.login(b);
            advisor.selectAccount(a);
            accounts.markUsageLimited(a);
            assertTrue(advisor.usageLimited());
            assertTrue(advisor.usageHint().contains("暂停"));
            assertTrue(advisor.listModels().isEmpty());
            assertThrows(IllegalArgumentException.class, () -> advisor.select(a.toString(), "high"));
            assertThrows(Advisor.Notice.class, () -> advisor.chat(a, "blocked", IGNORE));
            assertThrows(Advisor.Notice.class, () -> advisor.codex(a, home, home, UUID.randomUUID()));
            assertThrows(Advisor.Notice.class, () -> advisor.resumeAfterUsageCheck(b));
            assertEquals(a, advisor.selectedAccount().orElseThrow());
            assertEquals(0, requests);
        }
        try (var advisor = open()) {
            advisor.login(a);
            advisor.selectAccount(a);
            assertTrue(advisor.usageLimited());
            assertTrue(advisor.listModels().isEmpty());
            advisor.resumeAfterUsageCheck(a);
            assertEquals("服务未返回用量", advisor.usageHint());
            assertFalse(advisor.listModels().isEmpty());
            assertFalse(advisor.usageLimited());
        }
    }

    @Test void lateDeltaCannotBorrowTheNextTurnOnTheSameThread() throws Exception {
        try (var advisor = open()) {
            UUID a = advisor.addAccount("A");
            UUID b = advisor.addAccount("B");
            advisor.login(a);
            advisor.login(b);
            advisor.selectAccount(a);
            advisor.select(a.toString(), "high");
            var preview = new StringBuilder();
            assertEquals(a.toString(), advisor.chat(a, "buffer", preview::append));
            advisor.selectAccount(b);
            advisor.select(b.toString(), "high");
            var current = new StringBuilder();
            assertEquals(b.toString(), advisor.chat(b, "flush", current::append));
            assertEquals("A", preview.toString());
            assertEquals("B", current.toString());
        }
    }

    @Test void interruptedLimitIsPersistedWithoutDeliveringLateTextOrPausingAnotherAccount() throws Exception {
        UUID original;
        try (var advisor = open()) {
            original = advisor.addAccount("A");
            UUID other = advisor.addAccount("B");
            advisor.login(original);
            advisor.login(other);
            advisor.selectAccount(original);
            advisor.select(original.toString(), "high");
            var oldText = new StringBuilder();
            boolean interrupted;
            try {
                assertThrows(InterruptedException.class, () -> advisor.chat(original, "limit", oldText::append));
            } finally {
                interrupted = Thread.interrupted();
            }
            assertTrue(interrupted);
            assertTrue(advisor.usageLimited());
            assertTrue(advisor.listModels().isEmpty());
            assertThrows(Advisor.Notice.class, () -> advisor.chat(original, "retry", IGNORE));
            advisor.selectAccount(other);
            assertFalse(advisor.usageLimited());
            advisor.select(other.toString(), "high");
            assertEquals(other.toString(), advisor.chat(other, "flush", IGNORE));
            assertEquals("", oldText.toString());
            assertEquals(2, requests);
        }
        try (var reopened = open()) {
            assertEquals(List.of(original), reopened.profiles().stream().filter(ChatGptAccounts.Profile::usageLimited)
                    .map(ChatGptAccounts.Profile::id).toList());
        }
    }

    @Test void bufferedLimitAfterLogoutDoesNotClearTheReplacementCatalog() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var advisor = open()) {
            UUID a = advisor.addAccount("A"), b = advisor.addAccount("B");
            advisor.login(a);
            advisor.login(b);
            advisor.selectAccount(a);
            advisor.select(a.toString(), "high");
            var stale = pool.submit(() -> advisor.chat(a, "delayed limit", IGNORE));
            try {
                assertTrue(preview.await(5, TimeUnit.SECONDS));
                advisor.logout(a);
                advisor.selectAccount(b);
                advisor.select(b.toString(), "high");
            } finally {
                deliverLimit.complete(null);
            }
            var failed = assertThrows(ExecutionException.class, () -> stale.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failed.getCause());
            assertEquals(List.of(a), advisor.profiles().stream().filter(ChatGptAccounts.Profile::usageLimited)
                    .map(ChatGptAccounts.Profile::id).toList());
            assertEquals(b.toString(), advisor.listModels().getFirst().slug());
            assertEquals(b.toString(), advisor.chat(b, "next", IGNORE));
        }
    }

    private static Failure usageStop() {
        // Build the same typed failure as the Responses decoder without creating a network client.
        try {
            var constructor = Failure.class.getDeclaredConstructor(Kind.class, String.class);
            constructor.setAccessible(true);
            return constructor.newInstance(Kind.USAGE_LIMIT, "subscription_sharing_usage_limit_exceeded");
        } catch (ReflectiveOperationException unavailable) {
            throw new AssertionError(unavailable);
        }
    }

    @Test void lateCatalogCannotOverwriteANewerRefresh() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var advisor = open()) {
            UUID owner = advisor.addAccount("A");
            advisor.login(owner);
            advisor.selectAccount(owner);
            delayModels = true;
            var prior = pool.submit(advisor::refreshModels);
            try {
                assertTrue(preview.await(5, TimeUnit.SECONDS));
                assertEquals(owner.toString(), advisor.refreshModels().getFirst().slug());
            } finally {
                release.countDown();
            }
            var failure = assertThrows(ExecutionException.class, () -> prior.get(5, TimeUnit.SECONDS));
            assertInstanceOf(Advisor.Notice.class, failure.getCause());
            assertEquals(owner.toString(), advisor.listModels().getFirst().slug());
        }
    }

    @Test void aRevokedSelectionCannotDeliverAnOlderManuscriptResponse() throws Exception {
        Path root = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"3":["revise.md"]}}
                """);
        Files.writeString(root.resolve("common.md"), "PUBLIC_RULE");
        Files.writeString(root.resolve("revise.md"), "REVISION_RULE");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var advisor = open()) {
            UUID a = advisor.addAccount("A");
            UUID b = advisor.addAccount("B");
            advisor.login(a);
            advisor.login(b);
            advisor.selectAccount(a);
            advisor.select(a.toString(), "high");
            var pending = pool.submit(() -> advisor.research(a, 3, "pause", IGNORE));
            try {
                assertTrue(preview.await(5, TimeUnit.SECONDS));
                // Simulate lost authorization independently of Advisor.logout and a new selection.
                accounts.logout(a);
                accounts.login(a);
                accounts.select(b);
                assertFalse(advisor.planEnabled());
            } finally {
                release.countDown();
            }
            var failure = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(Advisor.Notice.class, failure.getCause());
            assertTrue(advisor.listModels().isEmpty());
            advisor.selectAccount(b);
            advisor.select(b.toString(), "high");
            assertTrue(advisor.research(b, 3, "new manuscript", IGNORE).endsWith(b.toString()));
        }
    }

    @Test void usageStopDuringRefreshDiscardsTheDelayedDirectoryUntilExplicitResume() throws Exception {
        // Keep the delayed refresh independent of other tests saturating the virtual thread scheduler.
        try (var pool = Executors.newSingleThreadExecutor(); var advisor = open()) {
            UUID owner = advisor.addAccount("A");
            advisor.login(owner);
            advisor.selectAccount(owner);
            delayModels = true;
            var prior = pool.submit(advisor::refreshModels);
            try {
                assertTrue(preview.await(5, TimeUnit.SECONDS));
                accounts.markUsageLimited(owner);
            } finally {
                release.countDown();
            }
            var failure = assertThrows(ExecutionException.class, () -> prior.get(5, TimeUnit.SECONDS));
            assertInstanceOf(Advisor.Notice.class, failure.getCause());
            assertTrue(advisor.listModels().isEmpty());
            advisor.resumeAfterUsageCheck(owner);
            assertEquals(owner.toString(), advisor.listModels().getFirst().slug());
        }
    }

    private final class Offline implements AdvisorService {
        private final UUID owner;
        Offline(UUID owner) { this.owner = owner; }

        @Override public Optional<Account> account() {
            return accounts.profiles().stream().filter(p -> p.id().equals(owner)).findFirst()
                    .flatMap(ChatGptAccounts.Profile::identity);
        }

        @Override public void login() throws IOException, InterruptedException {
            if (owner.equals(delayedLogin)) {
                preview.countDown();
                // A pause just before entering the roster. join preserves cancellation on the thread.
                startLogin.join();
            }
            accounts.login(owner);
        }
        @Override public boolean logout() {
            logoutCalls++;
            return owner == null || accounts.logout(owner);
        }
        @Override public void close() { closes++; }

        @Override public List<Model> models() throws IOException, InterruptedException {
            if (offline) {
                throw new IOException("SENSITIVE");
            }
            assertEquals("synthetic-" + owner, accounts.accessToken(owner));
            if (owner.equals(replacedCatalog)) return List.of(new Model("gpt-7-astra", "Astra", List.of("xhigh")));
            if (delayModels) {
                delayModels = false;
                preview.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return List.of(new Model("stale", "Stale", List.of("high")));
            }
            return List.of(new Model(owner.toString(), "Offline", List.of("high")));
        }

        @Override public String reply(String slug, String effort, String instructions, String input,
                                      boolean search, Consumer<String> delta) throws IOException, InterruptedException {
            requests++;
            assertEquals("synthetic-" + owner, accounts.accessToken(owner));
            assertFalse(instructions.contains("same@example.test"));
            if ("limit".equals(input) || "delayed limit".equals(input)) {
                var stop = usageStop();
                buffered = delta;
                if ("delayed limit".equals(input)) {
                    preview.countDown();
                    deliverLimit.join();
                }
                Thread.currentThread().interrupt();
                delta.accept("cancelled text");
                throw stop;
            }
            if ("buffer".equals(input)) {
                buffered = delta;
                delta.accept("A");
            } else if ("flush".equals(input)) {
                buffered.accept("late");
                delta.accept("B");
            }
            if ("pause".equals(input)) {
                preview.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
            }
            return owner.toString();
        }
    }
}
