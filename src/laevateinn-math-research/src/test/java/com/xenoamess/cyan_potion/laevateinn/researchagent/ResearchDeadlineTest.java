package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.Completion;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.FailureKind;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.Delivery;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.RoundFailure;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class ResearchDeadlineTest {
    private static final Message MESSAGE = new Message("synthetic role", "synthetic input");
    @TempDir Path home;

    private enum Block { TOKEN, PROCESS, THREAD, FINAL_GRANT, TURN, WAIT, PREVIEW }

    @TestFactory
    List<DynamicTest> aSingleDeadlineStopsEveryPhaseWithoutDispatchingAnotherRequest() {
        return java.util.Arrays.stream(Block.values())
                .map(block -> DynamicTest.dynamicTest(block.name(), () -> verifyDeadline(block))).toList();
    }

    private void verifyDeadline(Block block) {
        var session = new SyntheticSession(block);
        var preview = new StringBuilder();
        try (var agent = bind(session)) {
            var failure = assertThrows(RoundFailure.class,
                    () -> agent.executeMeteredRound(MESSAGE, Duration.ofMillis(400), preview::append));
            var expected = switch (block) {
                case TOKEN, PROCESS, THREAD, FINAL_GRANT -> Delivery.REJECTED;
                case TURN, WAIT -> Delivery.UNKNOWN;
                case PREVIEW -> Delivery.ACCEPTED;
            };
            assertEquals(expected, failure.delivery());
            assertFalse(failure.usageLimited());
            assertTrue(session.interrupted, "the deadline must wake the stalled operation");
            assertFalse(Thread.currentThread().isInterrupted(), "internal timeout interrupted the caller");
            assertFalse(agent.running());
            assertEquals(block == Block.PREVIEW ? "early" : "", preview.toString());
            assertEquals(List.of(Block.values()).subList(0, block.ordinal() + 1), session.calls);
            assertEquals(block == Block.TOKEN ? 0 : 1, session.closed.get());
            assertEquals(1, session.released.get());
            assertThrows(IOException.class, () -> agent.steer("late"));
        }
    }

    @Test void startupAndDispatchConsumeTheSameBudgetAsCompletionAndPreserveUsage() throws Exception {
        var session = new SyntheticSession(null);
        var limit = Duration.ofSeconds(15);
        try (var agent = bind(session)) {
            var answer = agent.executeMeteredRound(MESSAGE, limit, ignored -> { });
            assertEquals(new ResearchAgent.MeteredRound("final", 23, 17), answer);
            assertTrue(session.waitLimit.isPositive());
            assertTrue(session.waitLimit.compareTo(limit.minusNanos(session.setupCost)) <= 0);
            assertEquals(1, session.closed.get());
            assertEquals(1, session.released.get());
        }
    }

    @Test void unrelatedInterruptDuringAuthorizationIsPreserved() {
        var session = new SyntheticSession(null);
        try (var agent = new ResearchAgent(home, UUID.randomUUID(), new RuleLoader(home), "test", "high",
                () -> { throw new InterruptedException("private details"); }, unused -> session.released.incrementAndGet())) {
            var failure = assertThrows(RoundFailure.class,
                    () -> agent.executeMeteredRound(MESSAGE, Duration.ofSeconds(10), ignored -> fail()));
            assertTrue(Thread.interrupted());
            assertEquals(Delivery.REJECTED, failure.delivery());
            assertFalse(failure.getMessage().contains("private details"));
            assertEquals(1, session.released.get());
        } finally {
            Thread.interrupted();
        }
    }

    private ResearchAgent bind(SyntheticSession session) {
        return new ResearchAgent(home, UUID.randomUUID(), new RuleLoader(home), "test", "high",
                () -> {
                    session.started = System.nanoTime();
                    session.touch(Block.TOKEN);
                    return directory -> {
                        session.touch(Block.PROCESS);
                        return session;
                    };
                }, unused -> session.released.incrementAndGet());
    }

    private static final class SyntheticSession implements ResearchSession {
        final Block block;
        final List<Block> calls = new ArrayList<>();
        final AtomicInteger closed = new AtomicInteger();
        final AtomicInteger released = new AtomicInteger();
        boolean interrupted;
        int grants;
        long started;
        long setupCost;
        Duration waitLimit;

        SyntheticSession(Block block) { this.block = block; }

        void touch(Block step) {
            calls.add(step);
            if (step == block) {
                try {
                    new CountDownLatch(1).await(5, TimeUnit.SECONDS);
                    fail("deadline did not wake " + step);
                } catch (InterruptedException expected) {
                    // Deliberately swallow it and return normally, like a late server reply.
                    interrupted = true;
                }
            }
        }

        @Override public boolean authorized() {
            if (++grants == 2) touch(Block.FINAL_GRANT);
            return true;
        }
        @Override public void startThread(String model) { fail(); }
        @Override public void startRoundThread(String model, String instructions) { touch(Block.THREAD); }
        @Override public void startTurn(String text, String effort) {
            touch(Block.TURN);
            setupCost = System.nanoTime() - started;
        }
        @Override public Completion awaitCompletion(Duration timeout, Consumer<String> delta) throws IOException {
            waitLimit = timeout;
            touch(Block.WAIT);
            if (block == Block.WAIT) throw new IOException("private");
            delta.accept("early");
            touch(Block.PREVIEW);
            delta.accept("late");
            return new Completion("completed", "final", FailureKind.NONE, 0, 23, 17);
        }
        @Override public void steer(String text) { fail("unexpected steer"); }
        @Override public void interrupt() { fail("no RPC should be sent after expiry"); }
        @Override public void close() { closed.incrementAndGet(); }
    }
}
