package com.xenoamess.cyan_potion.laevateinn.window;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Supply synthetic dialog results only. No real files, native windows or account are needed. */
@Timeout(15)
final class ChatFilePickerTest {
    private record Result(List<Path> paths, String warning) {}

    private static Result choose(Supplier<File[]> dialog) throws Exception {
        var result = new CompletableFuture<Result>();
        ChatFilePicker.choose((paths, warning) -> result.complete(new Result(paths, warning)), dialog);
        return result.get(5, TimeUnit.SECONDS);
    }

    @Test void mixedSelectionIsDeferredAndPreservesEveryPathInDialogOrder() throws Exception {
        var selected = new ArrayList<File>();
        selected.add(new File("论文/附录/../论文 1（甲）.PDF"));
        selected.add(new File("记录/笔记.txt"));
        selected.add(new File("图片/图 1.png"));
        selected.add(new File("另一篇/图 1.png"));
        selected.add(Path.of("很长的文件夹/".repeat(45), "𝑥 的证明.tex").toFile());
        for (int i = 0; i < 1000; i++) selected.add(new File("章节/" + i + ".md"));
        var events = new ArrayList<String>();
        var result = new CompletableFuture<Result>();
        EventQueue.invokeAndWait(() -> {
            ChatFilePicker.choose((paths, warning) -> {
                events.add("reply");
                result.complete(new Result(paths, warning));
            }, () -> {
                events.add(EventQueue.isDispatchThread() ? "dialog" : "wrong thread");
                return selected.toArray(File[]::new);
            });
            assertTrue(events.isEmpty());
        });
        var reply = result.get(5, TimeUnit.SECONDS);
        assertEquals(List.of("dialog", "reply"), events);
        assertEquals("", reply.warning());
        assertEquals(selected.size(), reply.paths().size());
        assertEquals(Path.of("论文", "论文 1（甲）.PDF").toAbsolutePath(), reply.paths().getFirst());
        for (int i = 1; i < selected.size(); i++) {
            assertEquals(selected.get(i).toPath().toAbsolutePath(), reply.paths().get(i));
        }
        assertThrows(UnsupportedOperationException.class, () -> reply.paths().clear());
    }

    private static void assertFailure(Result result) {
        assertTrue(result.paths().isEmpty());
        assertFalse(result.warning().isBlank());
        assertFalse(result.warning().contains("private"));
    }

    @Test void cancellationIsSilentButInvalidSelectionsNeverReturnAPartialBatch() throws Exception {
        assertEquals(new Result(List.of(), ""), choose(() -> new File[0]));
        assertFailure(choose(() -> null));
        assertFailure(choose(() -> new File[]{new File("private.pdf"), null}));
        assertFailure(choose(() -> new File[]{new File("private.txt"), new File("")}));
        assertFailure(choose(() -> { throw new UnsatisfiedLinkError("private"); }));
        assertFailure(choose(() -> { throw new SecurityException("private"); }));
    }

    @Test void aSecondDraftCannotQueueADialogWhileTheFirstIsOpen() throws Exception {
        var opened = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = new CompletableFuture<Result>();
        ChatFilePicker.choose((paths, warning) -> first.complete(new Result(paths, warning)), () -> {
            opened.incrementAndGet();
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException();
            }
            return new File[0];
        });
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertFailure(choose(() -> {
                opened.incrementAndGet();
                return new File[]{new File("private.png")};
            }));
            assertFalse(first.isDone());
        } finally {
            release.countDown();
        }
        assertEquals(new Result(List.of(), ""), first.get(5, TimeUnit.SECONDS));
        assertEquals(1, choose(() -> new File[]{new File("retry.pdf")}).paths().size());
        assertEquals(1, opened.get());
    }

    @Test void aClosedGameThrowingFromTheCallbackCannotTriggerASecondReplyOrLockThePicker() throws Exception {
        var calls = new AtomicInteger();
        ChatFilePicker.choose((paths, warning) -> {
            calls.incrementAndGet();
            throw new IllegalStateException("game closed");
        }, () -> new File[]{new File("private.jpg")});
        EventQueue.invokeAndWait(() -> assertEquals(1, calls.get()));
        assertEquals(new Result(List.of(), ""), choose(() -> new File[0]));
        assertEquals(1, calls.get());
    }

    @Test void headlessStartupReportsFailureWithoutOpeningADialog() throws Exception {
        assumeTrue(GraphicsEnvironment.isHeadless());
        var result = new CompletableFuture<Result>();
        ChatFilePicker.choose((paths, warning) -> result.complete(new Result(paths, warning)));
        assertFailure(result.get(5, TimeUnit.SECONDS));
    }
}
