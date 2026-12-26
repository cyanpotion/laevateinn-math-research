package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;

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
        private Account current;
        private boolean enabled = true;
        private boolean confirmed = true;
        private int revocations;
        private CountDownLatch loggingIn;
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
            return current = new Account("same@example.test", enabled);
        }

        public Optional<Account> account() {
            return Optional.ofNullable(current);
        }

        public String accessToken() throws InterruptedException {
            if (refreshing != null) {
                refreshing.countDown();
                proceed.await();
            }
            return token;
        }

        public boolean logout() {
            current = null;
            revocations++;
            return confirmed;
        }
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
        assertTrue(accounts.preferredForNewTask().isEmpty());
        assertThrows(IOException.class, () -> accounts.accessToken(one));
        assertThrows(IOException.class, () -> accounts.accessToken(two));
        accounts.select(two);
        assertThrows(IllegalStateException.class, () -> accounts.resumeAfterUsageCheck(one));
        assertEquals(sessions.get(two).token, accounts.accessToken(two));
        assertFalse(accounts.markUsageLimited(one));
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
        assertEquals("剩余比例未知", reopened.profiles().getFirst().usageHint());
        assertEquals(sessions.get(one).token, reopened.accessToken(one));
        assertFalse(open().profiles().getFirst().usageLimited());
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
        first.refreshing = new CountDownLatch(1);
        first.proceed = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var token = threads.submit(() -> accounts.accessToken(one));
            try {
                first.refreshing.await();
                accounts.select(two);
                accounts.select(one);
            } finally {
                first.proceed.countDown();
            }
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, token::get).getCause());
        }
        assertTrue(accounts.logout(one));
        assertTrue(accounts.profiles().stream().noneMatch(ChatGptAccounts.Profile::selected));
        assertThrows(IOException.class, () -> accounts.accessToken(two));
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
