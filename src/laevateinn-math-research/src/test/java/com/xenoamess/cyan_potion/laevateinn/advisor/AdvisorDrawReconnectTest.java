package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Force grant changes at either side of the draw listener without sleeping or making requests. */
class AdvisorDrawReconnectTest {
    @FunctionalInterface
    private interface Action {
        void run() throws IOException, InterruptedException;
    }

    @TempDir Path home;
    private ChatGptAccounts accounts;
    private Advisor advisor;
    private UUID owner, other;
    private Action afterBackoff = () -> {};
    private Action onReconnect = () -> {};
    private ResponseActivity previous;
    private final UUID requestId = UUID.randomUUID();
    private int callbacks, resends;

    private final class Trace implements ResponseActivity, DrawSources {
        @Override public void beforeDrawReconnect() throws IOException, InterruptedException {
            callbacks++;
            onReconnect.run();
        }
        @Override public void accept(String text) {}
        @Override public void activity(Phase phase) {}
        @Override public void drawSources(List<String> opened, List<String> references) {}
    }

    private final class Offline implements AdvisorService {
        private final UUID id;
        Offline(UUID id) { this.id = id; }
        @Override public Optional<Account> account() {
            return accounts.profiles().stream().filter(p -> p.id().equals(id)).findFirst()
                    .flatMap(ChatGptAccounts.Profile::identity);
        }
        @Override public void login() throws IOException, InterruptedException { accounts.login(id); }
        @Override public boolean logout() { return id == null || accounts.logout(id); }
        @Override public void close() {}
        @Override public List<Model> models() { return List.of(new Model("draw", "Draw", List.of("high"))); }
        @Override public String reply(String slug, String effort, String instructions, String input,
                                      boolean search, Consumer<String> delta) throws IOException, InterruptedException {
            assertEquals(owner, id);
            assertEquals("synthetic-" + owner, accounts.accessToken(owner));
            if (previous != null)
                assertThrows(InterruptedException.class, () -> previous.beforeReconnect(requestId, true));
            previous = assertInstanceOf(ResponseActivity.class, delta);
            afterBackoff.run();
            assertEquals(requestId, previous.beforeReconnect(requestId, true));
            resends++;
            return "answer";
        }
    }

    @BeforeEach void start() throws Exception {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md"]}}
                """);
        Files.writeString(rules.resolve("draw.md"), "One synthetic topic only.");
        accounts = SyntheticAccounts.open(home);
        advisor = new Advisor(home, accounts, Offline::new);
        owner = advisor.addAccount("A");
        other = advisor.addAccount("B");
        advisor.login(owner);
        advisor.login(other);
        advisor.selectAccount(owner);
        advisor.select("draw", "high");
    }

    @AfterEach void close() {
        Thread.interrupted();
        advisor.close();
    }

    @Test void previousTurnCannotAuthorizeAReconnectOnTheSameWorker() throws Exception {
        assertEquals("answer", advisor.draw(owner, "first", new Trace()));
        onReconnect = () -> advisor.logout(other);
        assertEquals("answer", advisor.draw(owner, "second", new Trace()));
        assertEquals(2, callbacks);
        assertEquals(2, resends);
    }

    @Test void chatUsesTheGeneralHookAndStillRejectsTheLegacyDrawEntry() throws Exception {
        afterBackoff = () -> assertThrows(InterruptedException.class, previous::beforeDrawReconnect);
        assertEquals("answer", advisor.chat(owner, "chat", new Trace()));
        assertEquals(1, callbacks);
        assertEquals(1, resends);
    }

    @Test void plainChatConsumerCannotReconnectAcrossAChangeOfLogin() {
        afterBackoff = () -> accounts.login(owner);
        assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, "chat", ignored -> {}));
        assertEquals(0, resends);
    }

    @Test void chatCannotReconnectIfTheCallbackPausesItsAccount() {
        onReconnect = () -> accounts.markUsageLimited(owner);
        assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, "chat", new Trace()));
        assertEquals(1, callbacks);
        assertEquals(0, resends);
    }

    @Test void anotherWindowCanPauseTheOwnerDuringBackoff() {
        afterBackoff = () -> SyntheticAccounts.open(home).markUsageLimited(owner);
        assertThrows(Advisor.Notice.class, () -> advisor.draw(owner, "draw", new Trace()));
        assertTrue(advisor.usageLimited());
        assertEquals(0, callbacks);
        assertEquals(0, resends);
    }

    @Test void drawWithoutAnActivityListenerStillChecksTheOriginalGrant() {
        class Sources implements Consumer<String>, DrawSources {
            @Override public void accept(String text) {}
            @Override public void drawSources(List<String> opened, List<String> references) { fail(); }
        }
        afterBackoff = () -> accounts.login(owner);
        assertThrows(Advisor.Notice.class, () -> advisor.draw(owner, "draw", new Sources()));
        assertEquals(0, resends);
    }

    @ParameterizedTest
    @ValueSource(strings = {"switchBack", "login", "resume", "disable", "otherWindow", "withdraw"})
    void originalGrantMustStillBeActiveAfterTheListener(String event) {
        onReconnect = () -> {
            switch (event) {
                case "switchBack" -> { accounts.select(other); accounts.select(owner); }
                case "login" -> accounts.login(owner);
                case "resume" -> { accounts.markUsageLimited(owner); accounts.resumeAfterUsageCheck(owner); }
                case "disable" -> accounts.setEnabled(owner, false);
                case "otherWindow" -> SyntheticAccounts.open(home).markUsageLimited(owner);
                case "withdraw" -> throw new IOException("synthetic refusal");
                default -> fail();
            }
        };
        assertThrows(Advisor.Notice.class, () -> advisor.draw(owner, "draw", new Trace()));
        assertEquals(1, callbacks);
        assertEquals(0, resends);
    }

    @ParameterizedTest
    @ValueSource(strings = {"interrupt", "logout", "close"})
    void cancelledRequestCannotReconnectEvenIfLogoutInterruptIsConsumed(String event) {
        onReconnect = () -> {
            if (event.equals("interrupt")) Thread.currentThread().interrupt();
            else {
                if (event.equals("logout")) advisor.logout(owner);
                else advisor.close();
                assertTrue(Thread.interrupted());
            }
        };
        assertThrows(InterruptedException.class, () -> advisor.draw(owner, "draw", new Trace()));
        assertEquals(1, callbacks);
        assertEquals(0, resends);
    }
}
