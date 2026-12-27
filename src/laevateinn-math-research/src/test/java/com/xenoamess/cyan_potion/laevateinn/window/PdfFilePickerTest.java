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
    private Path choose(Supplier<File[]> selection, boolean failClose) throws Exception {
        var events = new ArrayList<String>();
        var result = new CompletableFuture<Path>();
        EventQueue.invokeAndWait(() -> {
            PdfFilePicker.choose(path -> {
                events.add("callback");
                result.complete(path);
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
        var path = result.get(5, TimeUnit.SECONDS);
        EventQueue.invokeAndWait(() -> assertEquals(List.of("open", "select", "dispose", "callback"), events));
        return path;
    }

    @Test void onlyOnePdfIsReturnedAndThePathIsAbsoluteAndNormalized() throws Exception {
        var path = choose(() -> new File[]{new File("drafts/../论文 1.PdF")}, false);
        assertEquals(Path.of("论文 1.PdF").toAbsolutePath(), path);
        assertNull(choose(() -> new File[]{new File("paper.pdf.txt")}, false));
        assertNull(choose(() -> new File[]{new File("one.pdf"), new File("two.pdf")}, false));
    }

    @Test void cancellationAndNativeFailuresAlwaysFinishAfterDisposal() throws Exception {
        assertNull(choose(() -> new File[0], false));
        assertNull(choose(() -> { throw new AWTError("unavailable"); }, false));
        assertNull(choose(() -> new File[]{new File("one.pdf")}, true));
    }

    @Test void unavailableDialogCompletesOnlyOnceEvenIfTheCallbackThrows() throws Exception {
        var calls = new AtomicInteger();
        var result = new CompletableFuture<Path>();
        PdfFilePicker.choose(path -> {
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
