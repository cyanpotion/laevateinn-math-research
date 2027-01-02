package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.TokenUse;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ChatGptAccountsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String FILE = "chatgpt-registration.json";
    @TempDir Path directory;
    private final Map<UUID, Fake> sessions = new HashMap<>();

    private ChatGptAccounts open() throws IOException {
        return new ChatGptAccounts(directory, path -> {
            Fake fake = new Fake(path.resolve(FILE));
            sessions.put(UUID.fromString(path.getFileName().toString()), fake);
            return fake;
        });
    }

    /** No browser, network or real credentials. Both workspaces show the same email address. */
    private static final class Fake implements ChatGptAccounts.Session {
        private final Path file;
        private final String token = "synthetic-token-" + UUID.randomUUID();
        private final String researchToken = "synthetic-token-research-" + UUID.randomUUID();
        private Account current;
        private String displayName;
        private boolean enabled = true;
        private boolean confirmed = true;
        private boolean expired;
        private boolean cancelOnLoginReturn;
        private boolean cancelOnTokenReturn;
        private int revocations;
        private CountDownLatch loggingIn;
        private CountDownLatch checking;
        private CountDownLatch refreshing;
        private CountDownLatch proceed;

        Fake(Path file) {
            this.file = file;
        }

        ObjectNode binding() throws IOException {
            return (ObjectNode) JSON.readTree(file.toFile());
        }

        public Account login() throws IOException, InterruptedException {
            if (loggingIn != null) {
                loggingIn.countDown();
                proceed.await();
            }
            ObjectNode record = binding();
            if (!record.hasNonNull("client")) {
                record.put("client", "oaiapp_" + file.getParent().getFileName());
                record.put("subjectHash", "same-subject");
                JSON.writeValue(file.toFile(), record);
            }
            current = new Account("same@example.test", enabled, displayName);
            // The UI can interrupt after the provider's last cancellation check.
            if (cancelOnLoginReturn) Thread.currentThread().interrupt();
            return current;
        }

        public Optional<Account> account() {
            if (checking != null) checking.countDown();
            return Optional.ofNullable(current);
        }

        public String accessToken() throws InterruptedException, IOException {
            return accessToken(TokenUse.STANDARD);
        }

        @Override public String accessToken(TokenUse use) throws InterruptedException, IOException {
            if (expired) {
                current = null;
                throw new IOException("expired");
            }
            if (refreshing != null) {
                refreshing.countDown();
                proceed.await();
            }
            if (cancelOnTokenReturn) Thread.currentThread().interrupt();
            return tokenFor(use);
        }

        @Override public BooleanSupplier tokenValidity(String issued) {
            return tokenValidity(issued, TokenUse.STANDARD);
        }

        @Override public BooleanSupplier tokenValidity(String issued, TokenUse use) {
            return () -> current != null && !expired && tokenFor(use).equals(issued);
        }

        private String tokenFor(TokenUse use) {
            return switch (use) {
                case STANDARD -> token;
                case RESEARCH -> researchToken;
            };
        }

        public boolean logout() {
            current = null;
            revocations++;
            return confirmed;
        }
    }

    @Test
    void automaticNamesStayLocalAndAPlayerAliasWinsAcrossLoginsAndRestarts() throws Exception {
        var accounts = new ChatGptAccounts(directory, path -> {
            var session = new Fake(path.resolve(FILE));
            session.displayName = "  研究\u202e员\n甲  ";
            return session;
        });
        var first = accounts.loginNew(null);
        var second = accounts.loginNew(null);
        var row = accounts.profiles().getFirst();
        assertTrue(row.automaticName());
        assertEquals("研究员 甲", row.displayName());
        assertEquals("研究员 甲 (2)", accounts.profiles().getLast().displayName());
        assertFalse(row.alias().contains("研究员"));
        assertFalse(row.toString().contains("研究员"));
        assertFalse(new ObjectMapper().findAndRegisterModules().writeValueAsString(row).contains("研究员"));
        var roster = Files.readString(directory.resolve("accounts/roster.json"));
        assertFalse(roster.contains("研究员"));
        assertFalse(roster.contains("same@example.test"));
        accounts.rename(second, "组内");
        accounts.logout(first);
        assertEquals(row.alias(), accounts.profiles().getFirst().displayName());
        var reopened = SyntheticAccounts.restore(directory, id -> SyntheticAccounts.Refresh.OK);
        assertEquals("same@example.test", reopened.profiles().getFirst().displayName());
        reopened.login(second);
        assertEquals("组内", reopened.profiles().getLast().displayName());
        assertFalse(reopened.profiles().getLast().automaticName());
    }

    @Test
    void failedOrCancelledNewLoginCreatesNoRowOrDirectory() throws Exception {
        var accounts = new ChatGptAccounts(directory);
        var root = directory.resolve("accounts");
        var roster = Files.readAllBytes(root.resolve("roster.json"));
        assertThrows(ChatGptAuth.LoginFailure.class, () -> accounts.loginNew(uri -> {
            assertTrue(accounts.profiles().isEmpty());
            throw new IOException("clipboard error");
        }));
        assertThrows(InterruptedException.class, () -> accounts.loginNew(uri -> {
            throw new CancellationException();
        }));
        var late = new ChatGptAccounts(directory, path -> {
            var session = new Fake(path.resolve(FILE));
            session.cancelOnLoginReturn = true;
            return session;
        });
        try {
            assertThrows(InterruptedException.class, () -> late.loginNew(null));
        } finally {
            Thread.interrupted();
        }
        assertTrue(late.profiles().isEmpty());
        assertArrayEquals(roster, Files.readAllBytes(root.resolve("roster.json")));
        try (var children = Files.list(root)) {
            assertEquals(List.of(), children.filter(Files::isDirectory).toList());
        }
    }

    @Test
    void aStaleNewLoginIsDiscardedWithoutRewritingTheOtherWindowsRoster() throws Exception {
        var other = open();
        var pending = SyntheticAccounts.open(directory, (owner, browser) -> other.add("另一窗口"));
        assertThrows(IOException.class, () -> pending.loginNew(uri -> fail()));
        assertTrue(pending.profiles().isEmpty());
        assertEquals(other.profiles(), open().profiles());
        try (var children = Files.list(directory.resolve("accounts"))) {
            assertEquals(1, children.filter(Files::isDirectory).count());
        }
    }

    @Test
    void aDuplicateClientIsRejectedWithoutTouchingTheExistingRegistration() throws Exception {
        var first = open().loginNew(null);
        var original = sessions.get(first).file;
        var accounts = SyntheticAccounts.open(directory, (owner, browser) -> {
            if (!owner.equals(first)) {
                Path pending = directory.resolve("accounts").resolve(owner.toString()).resolve(FILE);
                Files.write(pending, Files.readAllBytes(original));
            }
        });
        accounts.login(first);
        accounts.select(first);
        assertThrows(IOException.class, () -> accounts.loginNew(uri -> fail()));
        assertEquals("synthetic-" + first, accounts.accessToken(first));
        assertEquals(List.of(first), open().profiles().stream().map(ChatGptAccounts.Profile::id).toList());
        try (var children = Files.list(directory.resolve("accounts"))) {
            assertEquals(1, children.filter(Files::isDirectory).count());
        }
    }

    @Test
    void disconnectDuringNewLoginDiscardsALateGrant() throws Exception {
        var start = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var accounts = SyntheticAccounts.open(directory, (owner, browser) -> {
            start.countDown();
            proceed.await();
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = pool.submit(() -> accounts.loginNew(uri -> fail()));
            try {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                assertTrue(accounts.profiles().isEmpty());
                assertTrue(open().profiles().isEmpty());
                accounts.disconnect();
            } finally {
                proceed.countDown();
            }
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, pending::get).getCause());
        }
        assertTrue(open().profiles().isEmpty());
        try (var children = Files.list(directory.resolve("accounts"))) {
            assertEquals(0, children.filter(Files::isDirectory).count());
        }
    }

    @Test
    void deletionCannotRaceAnInteractiveLoginOrReleaseAnInFlightMeterToken() throws Exception {
        var accounts = open();
        var id = accounts.add("待登录");
        var session = sessions.get(id);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            session.loggingIn = new CountDownLatch(1);
            session.proceed = new CountDownLatch(1);
            var login = pool.submit(() -> accounts.login(id));
            try {
                assertTrue(session.loggingIn.await(5, TimeUnit.SECONDS));
                assertThrows(IOException.class, () -> accounts.delete(id));
            } finally {
                session.proceed.countDown();
            }
            var identity = login.get();
            session.refreshing = new CountDownLatch(1);
            session.proceed = new CountDownLatch(1);
            var meter = pool.submit(() -> accounts.meterToken(id, identity));
            try {
                assertTrue(session.refreshing.await(5, TimeUnit.SECONDS));
                accounts.delete(id);
            } finally {
                session.proceed.countDown();
            }
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, meter::get).getCause());
        }
        assertTrue(open().profiles().isEmpty());
    }

    @Test
    void deletingOneLoginNeverTouchesHistoryOrSelectsTheNextAccount() throws Exception {
        var accounts = open();
        var id = accounts.loginNew(null);
        var other = accounts.loginNew(null);
        var session = sessions.get(id);
        var file = Files.writeString(session.file.resolveSibling("unrelated.txt"), "keep");
        var history = Files.writeString(directory.resolve("send-accounts.json"), id.toString());
        accounts.select(id);
        var check = accounts.meterCheck(id, session.current);
        var login = session.current;
        var valid = accounts.tokenValidity(id, accounts.accessToken(id));
        accounts.delete(id);
        assertFalse(valid.getAsBoolean());
        assertFalse(accounts.tokenValidity(id, session.token).getAsBoolean());
        assertThrows(IOException.class, () -> accounts.accessToken(id));
        assertThrows(IOException.class, () -> accounts.meterToken(id, login));
        assertThrows(IOException.class, () -> accounts.meterCheck(id, login));
        assertThrows(IOException.class, () -> accounts.markUsageLimited(id));
        assertThrows(IOException.class, check::check);
        assertFalse(Files.exists(session.file));
        assertEquals("keep", Files.readString(file));
        assertEquals(id.toString(), Files.readString(history));
        assertEquals(1, session.revocations);
        assertEquals(0, sessions.get(other).revocations);
        assertEquals(other, accounts.preferredForNewTask().orElseThrow());
        assertFalse(accounts.profiles().getFirst().selected());
        assertThrows(IOException.class, () -> accounts.accessToken(other));
        assertEquals(List.of(other), open().profiles().stream().map(ChatGptAccounts.Profile::id).toList());
    }

    @Test
    void deletingAnUnusedLocalRegistrationRespectsTheVaultAndOtherWindows() throws Exception {
        var accounts = new ChatGptAccounts(directory);
        var id = accounts.add("未登录");
        var path = directory.resolve("accounts").resolve(id.toString());
        try (var channel = java.nio.channels.FileChannel.open(path.resolve(".renewal.lock"),
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
             var held = channel.lock()) {
            assertTrue(held.isValid());
            assertThrows(IOException.class, () -> accounts.delete(id));
            assertTrue(Files.exists(path.resolve(FILE)));
        }
        var other = new ChatGptAccounts(directory);
        other.rename(id, "另一窗口");
        assertThrows(IOException.class, () -> accounts.delete(id));
        assertTrue(Files.exists(path.resolve(FILE)));
        other.delete(id);
        assertFalse(Files.exists(path));
        assertTrue(new ChatGptAccounts(directory).profiles().isEmpty());
    }

    @Test
    void sensitiveAliasIsRejectedBeforeEitherRegistrationOrRenameWritesToDisk() throws IOException {
        var accounts = open();
        UUID id = accounts.add("Lævateinn · 自用🔵");
        Path root = directory.resolve("accounts");
        Path roster = root.resolve("roster.json");
        byte[] original = Files.readAllBytes(roster);
        for (String privateValue : List.of("lab+test@example.test", "同事 <研究员＠example.test>",
                "Authorization: bEaReR mock-token", "sk-proj-" + "sample".repeat(5),
                "Ｂｅａｒｅｒ\u00a0mock.token", "s\u200bk-" + "test".repeat(6), "密码＝示例")) {
            var create = assertThrows(IllegalArgumentException.class, () -> accounts.add(privateValue));
            var rename = assertThrows(IllegalArgumentException.class, () -> accounts.rename(id, privateValue));
            assertFalse(create.getMessage().contains(privateValue));
            assertFalse(rename.getMessage().contains(privateValue));
            assertArrayEquals(original, Files.readAllBytes(roster));
        }
        try (var entries = Files.list(root)) {
            assertEquals(List.of(id.toString()), entries.filter(Files::isDirectory)
                    .map(p -> p.getFileName().toString()).toList());
        }
        accounts.rename(id, "task-research-group");
        accounts.add("sk-lab");
        assertEquals(List.of("task-research-group", "sk-lab"), open().profiles().stream()
                .map(ChatGptAccounts.Profile::alias).toList());
    }

    @Test
    void legacySensitiveAliasCanBeCorrectedWithoutChangingTheRegistration() throws IOException {
        var id = open().add("temporary");
        Path roster = directory.resolve("accounts/roster.json");
        var old = JSON.readTree(Files.readAllBytes(roster));
        ((ObjectNode) old.path("entries").get(0)).put("alias", "sample@example.test");
        Files.write(roster, JSON.writeValueAsBytes(old));
        var legacy = open();
        assertTrue(legacy.profiles().getFirst().hasPrivateAlias());
        legacy.rename(id, "研究组");
        assertFalse(Files.readString(roster).contains("sample@example.test"));
        var profile = open().profiles().getFirst();
        assertFalse(profile.hasPrivateAlias());
        assertEquals(id, profile.id());
        assertEquals("研究组", profile.alias());
    }

    @Test
    void failedOrCancelledLinkHandoffNeitherLeaksTheUrlNorChangesTheRoster() throws IOException {
        var accounts = new ChatGptAccounts(directory);
        var owner = accounts.add("本机账号");
        var profiles = accounts.profiles();
        var roster = directory.resolve("accounts/roster.json");
        var binding = directory.resolve("accounts").resolve(owner.toString()).resolve(FILE);
        var originalRoster = Files.readAllBytes(roster);
        var originalBinding = Files.readAllBytes(binding);
        var failure = assertThrows(ChatGptAuth.LoginFailure.class, () -> accounts.login(owner, uri -> {
            assertEquals("auth.openai.com", uri.getHost());
            throw new IOException("private clipboard error " + uri);
        }));
        assertTrue(failure.getMessage().contains("复制"));
        assertFalse(failure.getMessage().contains("private"));
        assertFalse(failure.getMessage().contains("state="));
        assertNull(failure.getCause());
        var cancellation = assertThrows(InterruptedException.class, () -> accounts.login(owner, uri -> {
            throw new CancellationException(uri.toString());
        }));
        assertNull(cancellation.getMessage());
        assertNull(cancellation.getCause());
        assertEquals(profiles, accounts.profiles());
        assertArrayEquals(originalRoster, Files.readAllBytes(roster));
        assertArrayEquals(originalBinding, Files.readAllBytes(binding));
    }

    @Test
    void registrationDirectoriesShareHostButKeepTheirClientsSeparate() throws Exception {
        var accounts = open();
        UUID one = accounts.add("个人研究");
        UUID two = accounts.add("实验室");
        assertThrows(IllegalArgumentException.class, () -> accounts.add("  实验室  "));
        assertThrows(IllegalArgumentException.class, () -> accounts.rename(two, " "));
        assertThrows(IllegalStateException.class, () -> accounts.select(two));
        assertEquals(accounts.login(one), accounts.login(two));
        var personal = sessions.get(one);
        var lab = sessions.get(two);
        assertNotEquals(personal.file, lab.file);
        assertEquals(personal.binding().get("host"), lab.binding().get("host"));
        assertNotEquals(personal.binding().get("client"), lab.binding().get("client"));
        assertThrows(IOException.class, () -> accounts.accessToken(one));
        accounts.select(one);
        accounts.rename(two, "研究组");
        accounts.move(two, 0);
        assertEquals(two, accounts.preferredForNewTask().orElseThrow());
        assertEquals(personal.token, accounts.accessToken(one));
        assertThrows(IOException.class, () -> accounts.accessToken(two));
        accounts.select(two);
        assertEquals(lab.token, accounts.accessToken(two));
        assertThrows(IOException.class, () -> accounts.accessToken(one));

        var reopened = open();
        assertEquals(List.of("研究组", "个人研究"), reopened.profiles().stream()
                .map(ChatGptAccounts.Profile::alias).toList());
        assertTrue(reopened.profiles().stream().allMatch(p ->
                p.lastVerifiedAt().isPresent() && p.identity().isEmpty() && !p.selected()));
        assertTrue(reopened.preferredForNewTask().isEmpty());
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                String text = Files.readString(path);
                assertFalse(text.contains("synthetic-token-"));
                assertFalse(text.contains("same@example.test"));
            }
        }
    }

    @Test
    void limitPausesOneRegistrationAndSurvivesRestartWithoutAutomaticFailover() throws Exception {
        var accounts = open();
        UUID one = accounts.add("A");
        UUID two = accounts.add("B");
        accounts.login(one);
        accounts.login(two);
        accounts.select(one);
        assertTrue(accounts.markUsageLimited(one));
        assertFalse(accounts.markUsageLimited(one));
        assertTrue(accounts.profiles().getFirst().selected());
        assertTrue(accounts.profiles().getFirst().usageHint().contains("暂停"));
        assertEquals(two, accounts.preferredForNewTask().orElseThrow());
        assertThrows(IOException.class, () -> accounts.accessToken(one));
        assertThrows(IOException.class, () -> accounts.accessToken(two));
        accounts.select(two);
        accounts.resumeAfterUsageCheck(one);
        assertFalse(accounts.profiles().getFirst().usageLimited());
        assertTrue(accounts.profiles().getLast().selected());
        assertThrows(IOException.class, () -> accounts.accessToken(one));
        assertEquals(sessions.get(two).token, accounts.accessToken(two));
        assertTrue(accounts.markUsageLimited(one));
        sessions.get(one).confirmed = false;
        assertFalse(accounts.logout(one));
        assertEquals(1, sessions.get(one).revocations);
        assertEquals(0, sessions.get(two).revocations);
        assertEquals(sessions.get(two).token, accounts.accessToken(two));

        var reopened = open();
        reopened.login(one);
        reopened.select(one);
        assertThrows(IOException.class, () -> reopened.accessToken(one));
        reopened.resumeAfterUsageCheck(one);
        assertEquals("服务未返回用量", reopened.profiles().getFirst().usageHint());
        assertEquals(sessions.get(one).token, reopened.accessToken(one));
        assertFalse(open().profiles().getFirst().usageLimited());
    }

    @Test
    void aDisabledLoginSurvivesRestoreAndOnlyExplicitLoginEnablesItWithoutLiftingAStop() throws Exception {
        var first = SyntheticAccounts.open(directory);
        var owner = first.add("旧账号");
        first.login(owner);
        var path = directory.resolve("accounts/roster.json").toFile();
        var data = JSON.readTree(path);
        ((ObjectNode) data.path("entries").get(0)).remove("enabled");
        JSON.writeValue(path, data);

        var legacy = SyntheticAccounts.restore(directory, id -> SyntheticAccounts.Refresh.OK);
        assertTrue(legacy.profiles().getFirst().availableForNewTask());
        legacy.setEnabled(owner, false);
        legacy.rename(owner, "自用");
        legacy.markUsageLimited(owner);
        var stopped = legacy.profiles().getFirst().usageStoppedAt().orElseThrow();
        var restored = SyntheticAccounts.restore(directory, id -> fail("Restoration must not request a token"));
        assertTrue(restored.remembered(owner));
        assertFalse(restored.profiles().getFirst().enabled());
        assertEquals(stopped, restored.profiles().getFirst().usageStoppedAt().orElseThrow());
        assertThrows(IllegalStateException.class, () -> restored.select(owner));
        restored.resumeAfterUsageCheck(owner);
        assertFalse(restored.profiles().getFirst().availableForNewTask());
        assertFalse(restored.profiles().getFirst().enabled());
        assertTrue(restored.preferredForNewTask().isEmpty());
        restored.markUsageLimited(owner);
        var latest = restored.profiles().getFirst().usageStoppedAt();
        restored.login(owner);
        var loggedIn = restored.profiles().getFirst();
        assertTrue(loggedIn.enabled());
        assertFalse(loggedIn.availableForNewTask());
        assertEquals(latest, loggedIn.usageStoppedAt());
        assertTrue(SyntheticAccounts.open(directory).profiles().getFirst().enabled());
    }

    @Test
    void renamingDuringTheInitialCatalogLookupKeepsTheGrantButTogglingDoesNot() throws Exception {
        var accounts = open();
        var id = accounts.loginNew(null);
        var login = sessions.get(id).current;
        var check = accounts.meterCheck(id, login);
        accounts.rename(id, "实验室");
        check.check();
        accounts.setEnabled(id, false);
        accounts.setEnabled(id, true);
        assertThrows(IOException.class, check::check);
        accounts.meterCheck(id, login).check();
    }

    @Test
    void disablingDuringRefreshRejectsTheMeterButKeepsTheBoundTaskAndLogin() throws Exception {
        var accounts = open();
        var owner = accounts.add("本篇");
        var other = accounts.add("下一篇");
        var login = accounts.login(owner);
        accounts.login(other);
        accounts.select(owner);
        var session = sessions.get(owner);
        session.refreshing = new CountDownLatch(2);
        session.proceed = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var task = workers.submit(() -> accounts.accessToken(owner));
            var meter = workers.submit(() -> accounts.meterToken(owner, login));
            try {
                session.refreshing.await();
                accounts.setEnabled(owner, false);
                assertEquals(other, accounts.preferredForNewTask().orElseThrow());
                var current = accounts.profiles().getFirst();
                assertTrue(current.selected());
                assertSame(login, current.identity().orElseThrow());
                assertFalse(current.availableForNewTask());
            } finally {
                session.proceed.countDown();
            }
            assertEquals(session.token, task.get());
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, meter::get).getCause());
        }
        assertThrows(IOException.class, () -> accounts.meterToken(owner, login));
        assertEquals(session.token, accounts.accessToken(owner));
        accounts.clearSelection();
        assertThrows(IOException.class, () -> accounts.accessToken(owner));
        accounts.setEnabled(owner, true);
        assertEquals(owner, accounts.preferredForNewTask().orElseThrow());
        assertEquals(session.token, accounts.meterToken(owner, login));
        assertTrue(accounts.profiles().stream().noneMatch(ChatGptAccounts.Profile::selected));
        assertEquals(0, session.revocations);
    }

    @Test
    void anotherWindowCanDisableMeteringWithoutRevokingTheBoundTask() throws Exception {
        var running = open();
        var id = running.add("A");
        var login = running.login(id);
        running.select(id);
        var settings = SyntheticAccounts.open(directory);
        settings.setEnabled(id, false);
        assertThrows(IOException.class, () -> running.meterToken(id, login));
        assertFalse(running.profiles().getFirst().enabled());
        assertTrue(running.preferredForNewTask().isEmpty());
        assertEquals(sessions.get(id).token, running.accessToken(id));
        running.markUsageLimited(id);
        assertThrows(IOException.class, () -> settings.setEnabled(id, true));
        var saved = SyntheticAccounts.open(directory).profiles().getFirst();
        assertFalse(saved.enabled());
        assertTrue(saved.usageLimited());
    }

    @Test
    void onlyTheSameEnabledAuthorizedAndUnpausedGrantCanCompleteAMeterRefresh() throws Exception {
        var accounts = open();
        var task = accounts.add("A");
        var owner = accounts.add("B");
        var selected = accounts.login(task);
        var expected = accounts.login(owner);
        accounts.select(task);
        assertThrows(IOException.class, () -> accounts.meterToken(owner, selected));
        assertThrows(IOException.class, () -> accounts.meterToken(owner, null));
        var session = sessions.get(owner);
        session.refreshing = new CountDownLatch(1);
        session.proceed = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var token = workers.submit(() -> accounts.meterToken(owner, expected));
            try {
                session.refreshing.await();
                assertEquals(expected, accounts.login(owner));
            } finally {
                session.proceed.countDown();
            }
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, token::get).getCause());
        }
        var replacement = accounts.profiles().getLast().identity().orElseThrow();
        assertNotSame(expected, replacement);
        assertEquals(session.token, accounts.meterToken(owner, replacement));
        SyntheticAccounts.open(directory).markUsageLimited(owner);
        assertThrows(IOException.class, () -> accounts.meterToken(owner, replacement));
        assertTrue(accounts.profiles().getLast().usageLimited());
        assertEquals(sessions.get(task).token, accounts.accessToken(task));
        accounts.resumeAfterUsageCheck(owner);
        session.enabled = false;
        var denied = accounts.login(owner);
        assertThrows(IOException.class, () -> accounts.meterToken(owner, denied));
        assertTrue(accounts.profiles().getFirst().selected());
    }

    @Test
    void slowRosterReadCannotBlockRenderingOrDeliverATokenAfterSelectionWasCleared() throws Exception {
        var accounts = open();
        var id = accounts.add("A");
        accounts.login(id);
        accounts.select(id);
        var session = sessions.get(id);
        session.checking = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var token = new FutureTask<>(() -> accounts.accessToken(id));
            ProfileFiles.update(directory, "accounts", "roster.json", current -> {
                workers.execute(token);
                try {
                    assertTrue(session.checking.await(3, TimeUnit.SECONDS));
                    var render = workers.submit(() -> {
                        assertTrue(accounts.profiles().getFirst().selected());
                        accounts.clearSelection();
                        return accounts.profiles().getFirst().selected();
                    });
                    assertFalse(render.get(3, TimeUnit.SECONDS));
                    assertFalse(token.isDone());
                } catch (Exception failure) {
                    throw new IOException(failure);
                }
                return current.orElseThrow();
            });
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, token::get).getCause());
            assertTrue(accounts.profiles().getFirst().identity().isPresent());
        }
    }

    @Test
    void researchUsesTheOwnersSessionForIssuanceAndValidityWithoutChangingDefaultOrMeterRequests() throws Exception {
        var accounts = open();
        var owner = accounts.add("研究");
        var other = accounts.add("另一注册");
        var login = accounts.login(owner);
        var otherLogin = accounts.login(other);
        accounts.select(owner);
        var session = sessions.get(owner);

        var issued = accounts.accessToken(owner, TokenUse.RESEARCH);
        assertEquals(session.researchToken, issued);
        var valid = accounts.tokenValidity(owner, issued, TokenUse.RESEARCH);
        assertTrue(valid.getAsBoolean());
        assertFalse(accounts.tokenValidity(owner, session.token, TokenUse.RESEARCH).getAsBoolean());
        assertFalse(accounts.tokenValidity(owner, issued).getAsBoolean());
        assertFalse(accounts.tokenValidity(other, issued, TokenUse.RESEARCH).getAsBoolean());

        assertEquals(session.token, accounts.accessToken(owner));
        assertTrue(accounts.tokenValidity(owner, session.token).getAsBoolean());
        assertEquals(session.token, accounts.meterToken(owner, login));
        assertEquals(sessions.get(other).token, accounts.meterToken(other, otherLogin));
        assertThrows(IOException.class, () -> accounts.accessToken(other, TokenUse.RESEARCH));
        assertEquals(issued, accounts.accessToken(owner, TokenUse.RESEARCH));
        session.expired = true;
        assertFalse(valid.getAsBoolean());
    }

    @Test
    void followsTheExplicitSelectionAndDiscardsARefreshAcrossSwitches() throws Exception {
        var accounts = open();
        UUID one = accounts.add("A");
        UUID two = accounts.add("B");
        Fake first = sessions.get(one);
        first.enabled = false;
        assertFalse(accounts.login(one).planEnabled());
        assertThrows(IllegalStateException.class, () -> accounts.select(one));
        assertTrue(accounts.preferredForNewTask().isEmpty());
        first.enabled = true;
        accounts.login(one);
        accounts.login(two);
        accounts.select(one);
        first.refreshing = new CountDownLatch(2);
        first.proceed = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var token = threads.submit(() -> accounts.accessToken(one));
            var research = threads.submit(() -> accounts.accessToken(one, TokenUse.RESEARCH));
            try {
                first.refreshing.await();
                accounts.select(two);
                accounts.select(one);
            } finally {
                first.proceed.countDown();
            }
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, token::get).getCause());
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, research::get).getCause());
        }
        assertTrue(accounts.logout(one));
        assertTrue(accounts.profiles().stream().noneMatch(ChatGptAccounts.Profile::selected));
        assertThrows(IOException.class, () -> accounts.accessToken(two));
    }

    @Test
    void aTokenRefreshCannotOutliveAPauseAndResumeInAnotherWindow() throws Exception {
        var running = open();
        UUID id = running.add("A");
        running.login(id);
        running.select(id);
        var session = sessions.get(id);
        var other = SyntheticAccounts.open(directory);
        other.login(id);
        other.select(id);
        session.refreshing = new CountDownLatch(1);
        session.proceed = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var token = threads.submit(() -> running.accessToken(id));
            try {
                session.refreshing.await();
                other.markUsageLimited(id);
                other.resumeAfterUsageCheck(id);
            } finally {
                session.proceed.countDown();
            }
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, token::get).getCause());
        }
        assertEquals("synthetic-" + id, other.accessToken(id));
    }

    @Test
    void anotherWindowCanPauseARegistrationDuringTokenRefresh() throws Exception {
        var running = open();
        UUID id = running.add("A");
        running.login(id);
        running.select(id);
        var session = sessions.get(id);
        var other = SyntheticAccounts.open(directory);
        session.refreshing = new CountDownLatch(2);
        session.proceed = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var token = threads.submit(() -> running.accessToken(id));
            var research = threads.submit(() -> running.accessToken(id, TokenUse.RESEARCH));
            try {
                session.refreshing.await();
                other.markUsageLimited(id);
            } finally {
                session.proceed.countDown();
            }
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, token::get).getCause());
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, research::get).getCause());
        }
        assertTrue(running.profiles().getFirst().usageLimited());
        assertThrows(IOException.class, () -> running.accessToken(id, TokenUse.RESEARCH));
        running.resumeAfterUsageCheck(id);
        assertEquals(session.token, running.accessToken(id));
        assertEquals(session.researchToken, running.accessToken(id, TokenUse.RESEARCH));
    }

    @Test
    void lateUsageStopsDoNotCancelLoginButLogoutDoes() throws Exception {
        var accounts = open();
        UUID id = accounts.add("A");
        var fake = sessions.get(id);
        accounts.login(id);
        accounts.select(id);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            fake.loggingIn = new CountDownLatch(1);
            fake.proceed = new CountDownLatch(1);
            var first = threads.submit(() -> accounts.login(id));
            try {
                fake.loggingIn.await();
                accounts.markUsageLimited(id);
            } finally {
                fake.proceed.countDown();
            }
            assertTrue(first.get().planEnabled());
            assertThrows(IOException.class, () -> accounts.accessToken(id));
            accounts.resumeAfterUsageCheck(id);

            fake.loggingIn = new CountDownLatch(1);
            fake.proceed = new CountDownLatch(1);
            var second = threads.submit(() -> accounts.login(id));
            try {
                fake.loggingIn.await();
                accounts.logout(id);
            } finally {
                fake.proceed.countDown();
            }
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, second::get).getCause());
            assertTrue(accounts.profiles().getFirst().identity().isEmpty());
            assertThrows(IOException.class, () -> accounts.accessToken(id));
        }
    }

    @Test
    void interruptedLoginCannotPublishALateSessionOrRecordVerification() throws Exception {
        var accounts = open();
        UUID active = accounts.add("A");
        UUID pending = accounts.add("B");
        accounts.login(active);
        accounts.select(active);
        var fake = sessions.get(pending);
        fake.cancelOnLoginReturn = true;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = workers.submit(() -> accounts.login(pending));
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, result::get).getCause());
        }
        assertEquals(1, fake.revocations);
        assertTrue(fake.account().isEmpty());
        assertTrue(accounts.profiles().getLast().identity().isEmpty());
        assertTrue(accounts.profiles().getLast().lastVerifiedAt().isEmpty());
        assertThrows(IllegalStateException.class, () -> accounts.select(pending));
        assertEquals(sessions.get(active).token, accounts.accessToken(active));
        var restarted = open();
        assertTrue(restarted.profiles().getLast().lastVerifiedAt().isEmpty());
        assertTrue(restarted.login(pending).planEnabled());
    }

    @Test
    void interruptedTokenRequestDoesNotHandOffAuthorizationOrSignOutThePlayer() throws Exception {
        var accounts = open();
        UUID id = accounts.add("A");
        accounts.login(id);
        accounts.select(id);
        var fake = sessions.get(id);
        fake.cancelOnTokenReturn = true;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = workers.submit(() -> accounts.accessToken(id));
            assertInstanceOf(InterruptedException.class, assertThrows(ExecutionException.class, result::get).getCause());
        }
        fake.cancelOnTokenReturn = false;
        assertEquals(fake.token, accounts.accessToken(id));
        assertEquals(0, fake.revocations);
    }

    @Test
    void expirationAndRevocationCannotAuthorizeAnotherRegistrationOrRestoreASelection() throws Exception {
        var accounts = open();
        UUID personal = accounts.add("personal");
        UUID lab = accounts.add("lab");
        accounts.login(personal);
        accounts.login(lab);
        accounts.select(personal);
        var first = sessions.get(personal);
        first.expired = true;
        assertThrows(IOException.class, () -> accounts.accessToken(personal));
        assertTrue(accounts.profiles().stream().noneMatch(ChatGptAccounts.Profile::selected));
        assertThrows(IOException.class, () -> accounts.accessToken(lab));
        first.expired = false;
        accounts.login(personal);
        assertThrows(IOException.class, () -> accounts.accessToken(personal));
        accounts.select(personal);
        first.enabled = false;
        assertFalse(accounts.login(personal).planEnabled());
        assertTrue(accounts.profiles().stream().noneMatch(ChatGptAccounts.Profile::selected));
        assertTrue(accounts.logout(personal));
        // Even a session factory that retained the other account cannot skip this process's login.
        var restarted = new ChatGptAccounts(directory,
                path -> sessions.get(UUID.fromString(path.getFileName().toString())));
        assertTrue(restarted.preferredForNewTask().isEmpty());
        assertThrows(IllegalStateException.class, () -> restarted.select(lab));
        restarted.login(lab);
        assertThrows(IOException.class, () -> restarted.accessToken(lab));
        restarted.select(lab);
        assertEquals(sessions.get(lab).token, restarted.accessToken(lab));
    }

    @Test
    void sameClientWithReplacedSubjectAfterRestartCannotBorrowTheAlias() throws Exception {
        var accounts = open();
        UUID first = accounts.add("personal");
        UUID second = accounts.add("lab");
        accounts.login(first);
        accounts.login(second);
        accounts.logout(first);
        var personal = sessions.get(first);
        JSON.writeValue(personal.file.toFile(), personal.binding().put("subjectHash", "other-person"));
        var restarted = open();
        assertThrows(IOException.class, () -> restarted.login(first));
        assertThrows(IllegalStateException.class, () -> restarted.select(first));
        assertTrue(restarted.login(second).planEnabled());
        restarted.select(second);
        assertEquals(sessions.get(second).token, restarted.accessToken(second));
    }

    @Test
    void usageStopKeepsItsOwnLocalReceiptTimeThroughRestartAndReauthorization() throws Exception {
        var accounts = open();
        var owner = accounts.add("个人");
        accounts.add("另一注册");
        accounts.login(owner);
        accounts.select(owner);
        long start = System.currentTimeMillis();
        accounts.markUsageLimited(owner);
        var received = accounts.profiles().getFirst().usageStoppedAt().orElseThrow();
        assertTrue(received.toEpochMilli() >= start && received.toEpochMilli() <= System.currentTimeMillis());
        assertTrue(accounts.profiles().getLast().usageStoppedAt().isEmpty());

        var reopened = open();
        reopened.rename(owner, "本机");
        reopened.login(owner);
        reopened.select(owner);
        var stopped = reopened.profiles().getFirst();
        assertEquals(received, stopped.usageStoppedAt().orElseThrow());
        assertTrue(stopped.usageHint().contains("管理用量"));
        assertThrows(IOException.class, () -> reopened.accessToken(owner));
        reopened.resumeAfterUsageCheck(owner);
        assertTrue(reopened.profiles().getFirst().usageStoppedAt().isEmpty());
        assertTrue(open().profiles().getFirst().usageStoppedAt().isEmpty());
    }

    @Test
    void aLegacyPauseWithoutAReceiptTimeCannotBorrowTheLoginTimeOrResumeOnItsOwn() throws Exception {
        var accounts = open();
        var owner = accounts.add("旧注册");
        accounts.login(owner);
        accounts.markUsageLimited(owner);
        var path = directory.resolve("accounts/roster.json").toFile();
        var roster = JSON.readTree(path);
        ((ObjectNode) roster.path("entries").get(0)).remove("stoppedAt");
        JSON.writeValue(path, roster);

        var reopened = open();
        reopened.login(owner);
        reopened.select(owner);
        var stopped = reopened.profiles().getFirst();
        assertTrue(stopped.lastVerifiedAt().isPresent());
        assertTrue(stopped.usageLimited());
        assertTrue(stopped.usageStoppedAt().isEmpty());
        assertThrows(IOException.class, () -> reopened.accessToken(owner));
        reopened.resumeAfterUsageCheck(owner);
        assertFalse(reopened.profiles().getFirst().usageLimited());
    }

    @Test
    void aRosterFromAnEarlierVersionAcquiresItsBindingAfterSignIn() throws Exception {
        var accounts = open();
        UUID id = accounts.add("personal");
        accounts.login(id);
        var path = directory.resolve("accounts/roster.json").toFile();
        var roster = JSON.readTree(path);
        ((ObjectNode) roster.path("entries").get(0)).remove("subjectHash");
        JSON.writeValue(path, roster);
        var restarted = open();
        assertTrue(restarted.preferredForNewTask().isEmpty());
        assertTrue(restarted.login(id).planEnabled());
        var first = sessions.get(id);
        JSON.writeValue(first.file.toFile(), first.binding().put("subjectHash", "changed"));
        assertThrows(IOException.class, () -> open().login(id));
    }

    @Test
    void importsThePreviousRegistrationOnceAndRejectsSwappedBindings() throws Exception {
        String host = "urn:uuid:" + UUID.randomUUID();
        Path legacy = directory.resolve(FILE);
        JSON.writeValue(legacy.toFile(), Map.of("host", host, "client", "oaiapp_old", "subjectHash", "original"));
        String original = Files.readString(legacy);
        var accounts = open();
        UUID old = accounts.profiles().getFirst().id();
        UUID next = accounts.add("新账号");
        accounts.login(old);
        accounts.login(next);
        assertEquals("oaiapp_old", sessions.get(old).binding().get("client").asText());
        assertEquals(host, sessions.get(next).binding().get("host").asText());
        assertEquals(original, Files.readString(legacy));
        var reopened = open();
        assertEquals(2, reopened.profiles().size());
        Files.writeString(sessions.get(next).file, original);
        var changed = open();
        assertThrows(IOException.class, () -> changed.login(next));
        assertTrue(changed.login(old).planEnabled());
    }
}
