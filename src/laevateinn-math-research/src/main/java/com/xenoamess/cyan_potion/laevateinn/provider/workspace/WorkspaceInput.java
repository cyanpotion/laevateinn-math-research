package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import java.io.IOException;
import java.util.ArrayDeque;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Single-writer stdin queue. The bytes held by a blocked OS write still count against the limit. */
final class WorkspaceInput {
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private final int limit;
    private int pending;
    private boolean eof;

    WorkspaceInput() { this(ResearchTools.REPLY_BUFFER); }

    WorkspaceInput(int limit) {
        if (limit < 0 || limit > ResearchTools.REPLY_BUFFER) throw new IllegalArgumentException();
        this.limit = limit;
    }

    synchronized void write(String text) throws IOException {
        if (eof || text == null) throw new IOException();
        if (text.isEmpty()) return;
        int available = limit - pending;
        if (text.length() > available || !UTF_8.newEncoder().canEncode(text)) throw new IOException();
        byte[] bytes = text.getBytes(UTF_8);
        if (bytes.length > available) throw new IOException();
        queue.addLast(bytes);
        pending += bytes.length;
        notifyAll();
    }

    synchronized byte[] take() throws InterruptedException {
        while (queue.isEmpty() && !eof) wait();
        return queue.peekFirst();
    }

    synchronized void done(byte[] sent) {
        if (queue.isEmpty() && eof) return; // Cancelled while writing.
        if (queue.isEmpty() || queue.getFirst() != sent) throw new IllegalStateException();
        pending -= queue.removeFirst().length;
    }

    synchronized void endInput() {
        eof = true;
        notifyAll();
    }

    synchronized void clear() {
        queue.clear();
        pending = 0;
        endInput();
    }
}
