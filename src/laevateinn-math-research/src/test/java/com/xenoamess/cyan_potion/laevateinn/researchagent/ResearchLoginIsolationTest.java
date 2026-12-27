package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.Completion;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class ResearchLoginIsolationTest {
    @TempDir Path home;

    @Test void papersApprovedBeforeReloginCannotUseTheReplacementLoginOrLaunchWithItsPredecessor()
            throws Exception {
        var accounts = SyntheticAccounts.open(home);
        var owner = accounts.add("研究室");
        var first = accounts.login(owner);
        accounts.select(owner);
        Path executable = home.resolve("missing-codex");
        var queued = ResearchSession.authorized(accounts, owner, executable);
        var ready = ResearchSession.authorized(accounts, owner, executable).apply(CodexNetwork.SYSTEM).authorize();

        var second = accounts.login(owner);
        assertEquals(first, second);
        assertNotSame(first, second);
        assertThrows(IOException.class, () -> queued.apply(CodexNetwork.SYSTEM).authorize());
        var failure = assertThrows(IOException.class, () -> ready.open(home.resolve("paper")));
        assertTrue(failure.getMessage().contains("授权"));
        assertNotNull(ResearchSession.authorized(accounts, owner, executable).apply(CodexNetwork.SYSTEM).authorize());
    }

    @Test void lateInstructionsFromAnOldLoginAndACancelledSenderStayOutOfTheActivePaper() throws Exception {
        var login = new AtomicReference<>(Optional.of(new Account("same", true)));
        var first = new Paper(ResearchSession.grant(login::get));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor(); var old = first.bind()) {
            var stale = pool.submit(() -> first.run(old, "A"));
            assertTrue(first.ready.await(5, TimeUnit.SECONDS));
            login.set(Optional.of(new Account("same", true)));
            var second = new Paper(ResearchSession.grant(login::get));
            try (var active = second.bind()) {
                var result = pool.submit(() -> second.run(active, "B"));
                assertTrue(second.ready.await(5, TimeUnit.SECONDS));
                assertThrows(IOException.class, () -> old.steer("old instruction"));
                var failed = assertThrows(ExecutionException.class, () -> stale.get(5, TimeUnit.SECONDS));
                assertInstanceOf(ResearchAgent.RoundFailure.class, failed.getCause());
                assertTrue(first.instructions.isEmpty());

                // A queued sender can be interrupted while waiting for the roster lock.
                var sender = pool.submit(() -> {
                    second.onGrant = Thread.currentThread()::interrupt;
                    try {
                        assertThrows(IOException.class, () -> active.steer("cancelled instruction"));
                        assertTrue(Thread.currentThread().isInterrupted());
                    } finally {
                        second.onGrant = () -> {};
                    }
                });
                sender.get(5, TimeUnit.SECONDS);
                active.steer("current instruction");
                second.finish.countDown();
                assertEquals("B", result.get(5, TimeUnit.SECONDS));
                assertEquals(List.of("current instruction"), second.instructions);
            }
        }
    }

    @Test void anExternalUsageStopBlocksAnInstructionEvenWhileTheOriginalPaperIsStillStreaming() throws Exception {
        var accounts = SyntheticAccounts.open(home);
        var owner = accounts.add("研究室");
        var identity = accounts.login(owner);
        accounts.select(owner);
        var paper = new Paper(() -> accounts.profiles().stream().anyMatch(p -> p.selected()
                && !p.usageLimited() && p.identity().orElse(null) == identity));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
             var agent = new ResearchAgent(home, UUID.randomUUID(), new RuleLoader(home), "test", "high",
                     unused -> {}, network -> () -> directory -> paper, accounts)) {
            var result = pool.submit(() -> paper.run(agent, "A"));
            assertTrue(paper.ready.await(5, TimeUnit.SECONDS));
            agent.steer("before pause");
            SyntheticAccounts.open(home).markUsageLimited(owner);
            assertTrue(paper.authorized()); // The running window has not re-read the pause yet.
            assertThrows(IOException.class, () -> agent.steer("after pause"));
            assertEquals(List.of("before pause"), paper.instructions);
            assertFalse(paper.authorized());
            assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
        }
    }

    @Test void aPauseBetweenThreadStartupAndDispatchPreventsTheInitialManuscriptFromBeingSent() throws Exception {
        var accounts = SyntheticAccounts.open(home);
        var owner = accounts.add("研究室");
        accounts.login(owner);
        accounts.select(owner);
        var other = SyntheticAccounts.open(home);
        var paper = new Paper(() -> true);
        paper.onGrant = () -> {
            paper.onGrant = () -> {};
            assertDoesNotThrow(() -> other.markUsageLimited(owner));
        };
        paper.finish.countDown();
        try (var agent = new ResearchAgent(home, UUID.randomUUID(), new RuleLoader(home), "test", "high",
                unused -> {}, network -> () -> directory -> paper, accounts)) {
            var failure = assertThrows(ResearchAgent.RoundFailure.class, () -> paper.run(agent, "A"));
            assertEquals(ResearchAgent.Delivery.REJECTED, failure.delivery());
            assertNull(paper.input);
        }
    }

    private final class Paper implements ResearchSession {
        private final BooleanSupplier grant;
        private final CountDownLatch ready = new CountDownLatch(1);
        private final CountDownLatch finish = new CountDownLatch(1);
        private final List<String> instructions = new ArrayList<>();
        private volatile Runnable onGrant = () -> {};
        private String input;

        Paper(BooleanSupplier grant) { this.grant = grant; }

        ResearchAgent bind() {
            return new ResearchAgent(home, UUID.randomUUID(), new RuleLoader(home), "test", "high",
                    directory -> this, unused -> {});
        }

        String run(ResearchAgent agent, String text) throws Exception {
            return agent.executeRound(new Message("role", text), Duration.ofSeconds(30), unused -> {});
        }

        @Override public boolean authorized() { onGrant.run(); return grant.getAsBoolean(); }
        @Override public void startThread(String model) { fail(); }
        @Override public void startRoundThread(String model, String instructions) {}
        @Override public void startTurn(String text, String effort) { input = text; }
        @Override public Completion awaitCompletion(Duration timeout, Consumer<String> delta) throws IOException {
            ready.countDown();
            try {
                assertTrue(finish.await(15, TimeUnit.SECONDS));
            } catch (InterruptedException stopped) {
                throw new IOException(stopped);
            }
            return new Completion("completed", input);
        }
        @Override public void steer(String text) { instructions.add(text); }
        @Override public void interrupt() { fail(); }
        @Override public void close() { finish.countDown(); }
    }
}
