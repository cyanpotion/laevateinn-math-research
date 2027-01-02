package com.xenoamess.cyan_potion.laevateinn.codex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodexSteerReceiptTest {
    private static final String ACK = """
            {"id":4,"result":{"turnId":"A"}}
            """;
    private static final String ANSWER = """
            {"method":"item/completed","params":{"threadId":"T","turnId":"A","item":{"type":"agentMessage","id":"n","phase":"final_answer","text":"revised"}}}
            {"method":"turn/completed","params":{"threadId":"T","turn":{"id":"A","status":"completed","items":[]}}}
            """;

    @Test
    void wireOrderDeterminesWhetherTheSteerReachedThisTurn(@TempDir Path root) throws Exception {
        verify(root, ACK + ANSWER, null);
        verify(root, ANSWER + ACK, CodexExchangeException.Reason.MISMATCH);
        verify(root, ACK.replace("\"A\"", "\"B\"") + ANSWER, CodexExchangeException.Reason.MISMATCH);
        verify(root, """
                {"id":4,"result":{"turnId":"A"},"error":{"code":-1,"message":"invalid"}}
                """ + ANSWER, CodexExchangeException.Reason.MALFORMED);
    }

    @Test void refusalBeforeTheTerminalLeavesTheOriginalTurnIntactEvenWhileFlushIsBlocked(@TempDir Path root)
            throws Exception {
        var wire = new DelayedWriter();
        try (var server = wire.openTurn(root)) {
            var steer = new FutureTask<>(() -> assertThrows(CodexExchangeException.class,
                    () -> server.steer("not accepted")));
            wire.delay = true;
            Thread.startVirtualThread(steer);
            try {
                assertTrue(wire.sent.await(5, TimeUnit.SECONDS));
                wire.send("""
                        {"id":4,"error":{"code":-32600,"message":"cannot steer a compact turn"}}
                        """ + ANSWER);
                assertEquals("revised", server.awaitCompletion(Duration.ofSeconds(5), ignored -> {}).text());
            } finally {
                wire.resume.countDown();
            }
            assertEquals(CodexRpcError.COMPACT, steer.get(5, TimeUnit.SECONDS).rpcError());
        }
    }

    private static void verify(Path root, String frames, CodexExchangeException.Reason rejection) throws Exception {
        var wire = new DelayedWriter();
        try (var server = wire.openTurn(root)) {
            var steer = new FutureTask<Void>(() -> {
                server.steer("correction");
                return null;
            });
            wire.delay = true;
            Thread.startVirtualThread(steer);
            CodexAppServer.Completion result;
            try {
                assertTrue(wire.sent.await(5, TimeUnit.SECONDS));
                wire.send(frames);
                result = server.awaitCompletion(Duration.ofSeconds(5), ignored -> {});
            } finally {
                wire.resume.countDown();
            }
            if (rejection == null) {
                assertEquals("revised", result.text());
                steer.get(5, TimeUnit.SECONDS);
            } else {
                assertEquals(CodexAppServer.FailureKind.NO_FINAL_ANSWER, result.failureKind());
                var failure = assertThrows(ExecutionException.class, () -> steer.get(5, TimeUnit.SECONDS));
                assertEquals(rejection, assertInstanceOf(CodexExchangeException.class, failure.getCause()).reason());
            }
        }
    }

    // The peer has the entire line, but the sending thread has not yet returned from flush.
    private static final class DelayedWriter extends CodexAppServerTest.FakeProcess {
        volatile boolean delay;
        final CountDownLatch sent = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);

        DelayedWriter() throws IOException {}

        @Override public OutputStream getOutputStream() {
            return new FilterOutputStream(super.getOutputStream()) {
                @Override public void flush() throws IOException {
                    super.flush();
                    if (!delay) return;
                    sent.countDown();
                    try {
                        if (!resume.await(10, TimeUnit.SECONDS)) throw new IOException("Missing terminal");
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new IOException(stopped);
                    }
                }
            };
        }
    }
}
