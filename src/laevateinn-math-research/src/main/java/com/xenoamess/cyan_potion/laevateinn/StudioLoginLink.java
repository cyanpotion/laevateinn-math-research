package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;

import java.awt.EventQueue;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.IOException;
import java.net.URI;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/** One login attempt, including any replacement URL issued on a grant retry. */
final class StudioLoginLink implements ChatGptAuth.Browser, AutoCloseable {
    private final Clipboard clipboard;
    private final Consumer<Runnable> cleanup;
    private final ReentrantLock writes = new ReentrantLock();
    private volatile boolean closed;
    private volatile boolean ready;
    private String link;
    private Selection owned;

    // SunClipboard caches a proxy before attempting a native write. A failed write
    // must not leave a usable link in that proxy, even if the OS clipboard is busy.
    private static final class Selection extends StringSelection {
        private volatile String text;
        private Transferable view;

        Selection(String value) {
            super("");
            text = value;
        }

        @Override public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException, IOException {
            String value = text;
            return value == null ? super.getTransferData(flavor) : new StringSelection(value).getTransferData(flavor);
        }

        @Override public void lostOwnership(Clipboard clipboard, Transferable contents) {
            text = null;
        }
    }

    StudioLoginLink() { this(null); }

    StudioLoginLink(Clipboard clipboard) {
        // On Windows the cache is invalidated by a queued high-priority ownership event.
        // Give already pending losses priority over cleanup of the system clipboard.
        this(clipboard, clipboard == null ? EventQueue::invokeLater : Runnable::run);
    }

    StudioLoginLink(Clipboard clipboard, Consumer<Runnable> cleanup) {
        this.clipboard = clipboard;
        this.cleanup = cleanup;
    }

    private Clipboard target() {
        return clipboard != null ? clipboard : Toolkit.getDefaultToolkit().getSystemClipboard();
    }

    boolean available() { return ready && !closed; }

    @Override public void open(URI uri) throws IOException {
        publish(uri.toASCIIString());
    }

    void copy() throws IOException { publish(null); }

    private void publish(String replacement) throws IOException {
        if (closed) throw new IOException("登录已结束。");
        writes.lock();
        try {
            if (closed || (replacement == null && !ready)) throw new IOException("当前没有可复制的登录链接。");
            String value = replacement == null ? link : replacement;
            if (replacement != null) ready = false;
            var board = target();
            synchronized (board) {
                if (closed) throw new IOException("登录已结束。");
                var next = new Selection(value);
                try {
                    board.setContents(next, next);
                    next.view = board.getContents(null);
                    owned = next;
                } finally {
                    if (owned != next) next.text = null;
                }
            }
            link = value;
            ready = true;
            if (closed) throw new IOException("登录已结束。");
        } catch (RuntimeException unavailable) {
            // Native clipboard diagnostics can include the transferred text.
            throw new IOException("无法复制登录链接，请检查剪贴板后重试。");
        } finally {
            writes.unlock();
            // Cancellation must not wait for a stalled native clipboard write.
            if (closed) close();
        }
    }

    @Override public void close() {
        closed = true;
        if (!writes.tryLock()) return;
        try {
            Selection last = owned;
            owned = null;
            link = null;
            if (last != null) {
                try {
                    cleanup.accept(() -> clear(last));
                } catch (RuntimeException unavailable) {
                    last.text = null;
                }
            }
        } finally {
            writes.unlock();
        }
    }

    private void clear(Selection last) {
        try {
            var board = target();
            synchronized (board) {
                String text = last.text;
                if (text != null && last.view != null && board.getContents(null) == last.view
                        && text.equals(last.view.getTransferData(DataFlavor.stringFlavor))) {
                    board.setContents(new StringSelection(""), null);
                }
            }
        } catch (IOException | UnsupportedFlavorException | RuntimeException unavailable) {
            // If ownership cannot be confirmed, leave the clipboard alone.
        } finally {
            last.text = null;
        }
    }
}
