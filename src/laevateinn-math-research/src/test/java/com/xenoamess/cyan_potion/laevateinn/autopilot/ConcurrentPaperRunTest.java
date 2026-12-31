package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class ConcurrentPaperRunTest {
    /** The first reply on each paper is held until both dispatches have reached their channels. */
    private static final class Opening implements ResearchPilot.Channel {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final List<UUID> requests = new CopyOnWriteArrayList<>();
        volatile BooleanSupplier continuation;

        @Override public boolean valid() { return true; }
        @Override public void bindContinuation(BooleanSupplier allowed) { continuation = allowed; }

        @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                throws InterruptedException {
            assertEquals(1, step);
            assertTrue(search);
            assertFalse(independent);
            requests.add(request);
            if (requests.size() == 1) {
                entered.countDown();
                assertTrue(release.await(60, TimeUnit.SECONDS));
                return """
                        {"status":"INCOMPLETE","summary":"尚未核对原文。","quote":"尚未核对原文。",
                         "gaps":["需要核对原文"],"data":{}}
                        """;
            }
            assertEquals(2, requests.size());
            return """
                    {"status":"BLOCKED","summary":"缺少原始资料。","quote":"缺少原始资料。",
                     "gaps":["请补充原始资料"],"data":{"playerDecision":"PRIVATE_SCOPE"}}
                    """;
        }
    }

    @Test void pausingOnePaperLeavesTheOtherFreeToStartItsNextRound(@TempDir Path profile) throws Exception {
        var home = Path.of(".");
        var collection = profile.resolve("collection");
        var book = new Notebook(home, profile, collection);
        var first = book.start(book.topics().add("Leaves", "How many leaves can a tree have?").id(), "");
        var second = book.start(book.topics().add("Paths", "How many paths connect two vertices?").id(), "");
        var a = new Opening();
        var b = new Opening();
        try (var pilot = new ResearchPilot(book, home, profile, ResearchRun.UNLIMITED,
                Map.of(1, new OpeningStage()), ignored -> { })) {
            try {
                var left = pilot.start(book.run(first.id()).orElseThrow(), 70,
                        Stage.revisionOf(book, first.id()), a).toCompletableFuture();
                var right = pilot.start(book.run(second.id()).orElseThrow(), 70,
                        Stage.revisionOf(book, second.id()), b).toCompletableFuture();
                assertTrue(a.entered.await(30, TimeUnit.SECONDS));
                assertTrue(b.entered.await(30, TimeUnit.SECONDS));
                assertEquals(2, pilot.running());
                assertEquals(Status.PENDING, book.run(first.id()).orElseThrow().status());
                assertEquals(Status.PENDING, book.run(second.id()).orElseThrow().status());

                var paused = pilot.change(first.id(), ResearchRun::pause);
                assertEquals(Status.PAUSED, paused.status());
                assertFalse(a.continuation.getAsBoolean());
                assertTrue(b.continuation.getAsBoolean());
                b.release.countDown();
                var finished = right.get(30, TimeUnit.SECONDS);
                assertEquals(Status.BLOCKED, finished.status());
                assertEquals(2, finished.total());
                assertEquals(2, b.requests.size());
                assertFalse(left.isDone());
                assertEquals(paused, book.run(first.id()).orElseThrow());

                a.release.countDown();
                var held = left.get(30, TimeUnit.SECONDS);
                assertEquals(Status.PAUSED, held.status());
                assertNull(held.pending());
                assertEquals(1, held.total());
                assertEquals(1, a.requests.size());
                assertEquals(3, Set.of(a.requests.getFirst(), b.requests.getFirst(), b.requests.getLast()).size());
                var reopened = new Notebook(home, profile, collection);
                assertEquals(held, reopened.run(first.id()).orElseThrow());
                assertEquals(finished, reopened.run(second.id()).orElseThrow());
            } finally {
                a.release.countDown();
                b.release.countDown();
            }
        }
    }
}
