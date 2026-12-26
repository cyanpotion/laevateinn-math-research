package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
    private boolean offline;
    private boolean delayModels;
    private UUID replacedCatalog;
    private Consumer<String> buffered;
    private UUID delayedLogin;
    private final CompletableFuture<Void> startLogin = new CompletableFuture<>();
    private final CountDownLatch preview = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    private Advisor open() throws IOException {
        accounts = SyntheticAccounts.open(home);
        return new Advisor(home, accounts, Offline::new);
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
            assertEquals("剩余比例未知", advisor.usageHint());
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

    @Test void usageStopDuringRefreshDiscardsTheDelayedDirectoryUntilExplicitResume() throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var advisor = open()) {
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
        @Override public boolean logout() { return owner == null || accounts.logout(owner); }
        @Override public void close() { }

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
