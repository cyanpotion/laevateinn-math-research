package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;

import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.IOException;
import java.net.URI;
import java.util.concurrent.locks.ReentrantLock;

/** One login attempt, including any replacement URL issued on a grant retry. */
final class StudioLoginLink implements ChatGptAuth.Browser, AutoCloseable {
    private final Clipboard clipboard;
    private final ReentrantLock writes = new ReentrantLock();
    private volatile boolean closed;
    private volatile boolean ready;
    private String link;
    private Transferable owned;

    StudioLoginLink() { this(null); }

    StudioLoginLink(Clipboard clipboard) { this.clipboard = clipboard; }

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
                board.setContents(new StringSelection(value), null);
                // AWT may wrap a local selection. Keep the actual view to recognize this exact write.
                owned = board.getContents(null);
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
            if (owned == null) return;
            var board = target();
            synchronized (board) {
                if (board.getContents(null) == owned && link != null
                        && link.equals(owned.getTransferData(DataFlavor.stringFlavor))) {
                    board.setContents(new StringSelection(""), null);
                }
            }
        } catch (IOException | UnsupportedFlavorException | RuntimeException unavailable) {
            // If ownership cannot be confirmed, leave the clipboard alone.
        } finally {
            owned = null;
            link = null;
            writes.unlock();
        }
    }
}
