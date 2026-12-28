package com.xenoamess.cyan_potion.laevateinn.window;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.awt.AWTError;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Simulate a modal dialog without creating a desktop window or reading any document. */
@Timeout(15)
class PdfFilePickerTest {
    private record Result(Path path, String warning) {}

    private Result choose(Supplier<File[]> selection, boolean failClose) throws Exception {
        var events = new ArrayList<String>();
        var result = new CompletableFuture<Result>();
        EventQueue.invokeAndWait(() -> {
            PdfFilePicker.choose((path, warning) -> {
                events.add("callback");
                result.complete(new Result(path, warning));
            }, () -> {
                events.add(EventQueue.isDispatchThread() ? "open" : "wrong thread");
                return new PdfFilePicker.Dialog() {
                    @Override public File[] select() {
                        events.add(EventQueue.isDispatchThread() ? "select" : "wrong thread");
                        return selection.get();
                    }

                    @Override public void close() {
                        events.add(EventQueue.isDispatchThread() ? "dispose" : "wrong thread");
                        if (failClose) throw new IllegalStateException("disposal failed");
                    }
                };
            });
            assertTrue(events.isEmpty(), "Choosing must defer the modal operation even on the EDT");
        });
        var reply = result.get(5, TimeUnit.SECONDS);
        EventQueue.invokeAndWait(() -> assertEquals(List.of("open", "select", "dispose", "callback"), events));
        return reply;
    }

    @Test void onlyOnePdfIsReturnedAndThePathIsAbsoluteAndNormalized() throws Exception {
        var path = choose(() -> new File[]{new File("drafts/../论文 1.PdF")}, false);
        assertEquals(new Result(Path.of("论文 1.PdF").toAbsolutePath(), ""), path);
        Path deep = Path.of("很长的文件夹/".repeat(45), "同名 文件.PDF").toAbsolutePath();
        assertTrue(deep.toString().length() > 260);
        assertEquals(new Result(deep, ""), choose(() -> new File[]{deep.toFile()}, false));
    }

    private static void assertWarning(Result reply) {
        assertNull(reply.path());
        assertFalse(reply.warning().isBlank());
        assertFalse(reply.warning().contains("private"));
    }

    @Test void invalidSelectionsAreNotReportedAsCancellations() throws Exception {
        assertWarning(choose(() -> new File[]{new File("private.pdf.txt")}, false));
        assertWarning(choose(() -> new File[]{new File("one.pdf"), new File("two.pdf")}, false));
        assertWarning(choose(() -> new File[]{new File("bad")}, false));
    }

    @Test void cancellationAndNativeFailuresAlwaysFinishAfterDisposal() throws Exception {
        assertEquals(new Result(null, ""), choose(() -> new File[0], false));
        assertWarning(choose(() -> { throw new AWTError("unavailable"); }, false));
        assertWarning(choose(() -> { throw new UnsatisfiedLinkError(); }, false));
        assertWarning(choose(() -> new File[]{new File("one.pdf")}, true));
    }

    @Test void unavailableDialogCompletesOnlyOnceEvenIfTheCallbackThrows() throws Exception {
        var calls = new AtomicInteger();
        var result = new CompletableFuture<Path>();
        PdfFilePicker.choose((path, warning) -> {
            calls.incrementAndGet();
            result.complete(path);
            throw new IllegalStateException("game already closed");
        }, () -> { throw new SecurityException("unavailable"); });
        assertNull(result.get(5, TimeUnit.SECONDS));
        EventQueue.invokeAndWait(() -> assertEquals(1, calls.get()));
    }

    @Test void publicEntryPointHandlesAHeadlessDesktop() throws Exception {
        assumeTrue(GraphicsEnvironment.isHeadless());
        var result = new CompletableFuture<Path>();
        PdfFilePicker.choose(result::complete);
        assertNull(result.get(5, TimeUnit.SECONDS));
    }
}
