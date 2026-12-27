package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.ClipboardOwner;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** All clipboard traffic stays in this test's in-memory clipboard. */
@Timeout(10)
class StudioLoginLinkTest {
    private static final URI FIRST = URI.create("https://example.test/authorize?state=fixture-one&name=a%2Bb");
    private static final URI SECOND = URI.create("https://example.test/authorize?state=fixture-two");
    private final Clipboard board = new Clipboard("isolated");

    @Test void repeatAndGrantRetryOnlyCopyTheCurrentLinkUntilClose() throws Exception {
        var login = new StudioLoginLink(board);
        assertFalse(login.available());
        assertThrows(IOException.class, login::copy);
        login.open(FIRST);
        assertTrue(login.available());
        assertFalse(login.toString().contains("fixture"));
        assertEquals(FIRST.toString(), board.getData(DataFlavor.stringFlavor));
        board.setContents(new StringSelection("草稿"), null);
        login.copy();
        assertEquals(FIRST.toString(), board.getData(DataFlavor.stringFlavor));
        login.open(SECOND);
        assertEquals(SECOND.toString(), board.getData(DataFlavor.stringFlavor));
        board.setContents(new StringSelection("草稿"), null);
        login.copy();
        assertEquals(SECOND.toString(), board.getData(DataFlavor.stringFlavor));
        login.close();
        assertFalse(login.available());
        assertEquals("", board.getData(DataFlavor.stringFlavor));
        assertThrows(IOException.class, login::copy);
        assertThrows(IOException.class, () -> login.open(FIRST));
        assertEquals("", board.getData(DataFlavor.stringFlavor));
    }

    @Test void closeNeverReplacesAnotherCopyEvenWhenTheTextMatches() throws Exception {
        for (String other : new String[]{"草稿", FIRST.toString()}) {
            var login = new StudioLoginLink(board);
            login.open(FIRST);
            var selection = new StringSelection(other);
            board.setContents(selection, null);
            login.close();
            login.close();
            assertSame(selection, board.getContents(null));
        }
    }

    @Test void busyClipboardHidesDetailsAndAFailedRetryRetiresThePreviousLink() throws Exception {
        var busy = new Clipboard("isolated") {
            boolean unavailable;
            @Override public void setContents(Transferable contents, ClipboardOwner owner) {
                if (unavailable) throw new IllegalStateException("private " + FIRST);
                super.setContents(contents, owner);
            }
        };
        var login = new StudioLoginLink(busy);
        login.open(FIRST);
        busy.unavailable = true;
        var failure = assertThrows(IOException.class, login::copy);
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("private"));
        assertFalse(failure.getMessage().contains("fixture"));
        assertTrue(login.available());
        assertThrows(IOException.class, () -> login.open(SECOND));
        assertFalse(login.available());
        busy.unavailable = false;
        assertThrows(IOException.class, login::copy);
        login.close();
        assertEquals("", busy.getData(DataFlavor.stringFlavor));
    }

    @Test void losingClipboardAccessDuringCloseStillDiscardsTheLink() throws Exception {
        var locked = new Clipboard("isolated") {
            boolean unavailable;
            @Override public Transferable getContents(Object requestor) {
                if (unavailable) throw new IllegalStateException();
                return super.getContents(requestor);
            }
        };
        var login = new StudioLoginLink(locked);
        login.open(FIRST);
        locked.unavailable = true;
        assertDoesNotThrow(login::close);
        assertFalse(login.available());
        assertThrows(IOException.class, login::copy);
    }

    @Test void failedNativeWriteCannotLeaveTheLinkInTheJvmClipboardCache() throws Exception {
        var busy = new Clipboard("isolated") {
            @Override public void setContents(Transferable contents, ClipboardOwner owner) {
                // SunClipboard installs its Java view before WClipboard attempts the native write.
                super.setContents(contents, owner);
                throw new IllegalStateException("native clipboard unavailable");
            }
        };
        try (var login = new StudioLoginLink(busy)) {
            assertThrows(IOException.class, () -> login.open(FIRST));
            assertFalse(login.available());
            assertTrue("".equals(busy.getData(DataFlavor.stringFlavor)));
        }
    }

    @Test void queuedNativeOwnershipLossPrecedesCleanupOfTheCachedJavaView() throws Exception {
        var events = new ArrayDeque<Runnable>();
        var delayed = new Clipboard("isolated") {
            int writes;
            @Override public void setContents(Transferable value, ClipboardOwner next) {
                super.setContents(value, next);
                writes++;
            }
            void copiedInAnotherApp() {
                // WClipboard still returns its own cached view until the queued AWT event runs.
                events.addFirst(() -> {
                    var old = owner;
                    var view = contents;
                    owner = null;
                    contents = null;
                    old.lostOwnership(this, view);
                });
            }
        };
        var login = new StudioLoginLink(delayed, events::addLast);
        login.open(FIRST);
        delayed.copiedInAnotherApp();
        assertEquals(FIRST.toString(), delayed.getData(DataFlavor.stringFlavor));
        login.close();
        assertFalse(login.available());
        assertEquals(1, delayed.writes);
        assertEquals(2, events.size());
        while (!events.isEmpty()) events.removeFirst().run();
        assertEquals(1, delayed.writes);
    }

    @Test void deferredCleanupNeverErasesASecondLoginAndClearsItsOwnCopy() throws Exception {
        var events = new ArrayDeque<Runnable>();
        var first = new StudioLoginLink(board, events::addLast);
        first.open(FIRST);
        first.close();
        var second = new StudioLoginLink(board, events::addLast);
        second.open(SECOND);
        events.removeFirst().run();
        assertEquals(SECOND.toString(), board.getData(DataFlavor.stringFlavor));
        second.close();
        events.removeFirst().run();
        assertEquals("", board.getData(DataFlavor.stringFlavor));
    }

    @Test void cancellationDoesNotWaitForAStalledWriterAndItsLateResultIsCleared() throws Exception {
        var writing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var stalled = new Clipboard("isolated") {
            @Override public void setContents(Transferable contents, ClipboardOwner owner) {
                writing.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                super.setContents(contents, owner);
            }
        };
        var login = new StudioLoginLink(stalled);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var writer = workers.submit(() -> { login.open(FIRST); return null; });
            try {
                assertTrue(writing.await(3, TimeUnit.SECONDS));
                workers.submit(login::close).get(3, TimeUnit.SECONDS);
                assertFalse(login.available());
                workers.submit(() -> assertThrows(IOException.class, login::copy)).get(3, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            var error = assertThrows(ExecutionException.class, () -> writer.get(3, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, error.getCause());
        }
        assertFalse(login.available());
        assertEquals("", stalled.getData(DataFlavor.stringFlavor));
    }
}
