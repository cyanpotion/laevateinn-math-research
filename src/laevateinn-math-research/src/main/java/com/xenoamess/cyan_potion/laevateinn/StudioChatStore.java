package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioChatArchive.Entry;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;

/** One writer per open profile. Only the newest pending immutable snapshot needs encoding. */
final class StudioChatStore implements AutoCloseable {
    private final Path profile;
    private byte[] expected;
    private volatile String notice = "";
    private List<Entry> pending;
    private boolean writing, readOnly;

    StudioChatStore(Path profile) { this.profile = profile; }

    List<Entry> load() {
        try {
            var existing = ProfileFiles.readChats(profile);
            if (existing.isEmpty()) return List.of();
            var recovery = StudioChatArchive.recover(existing.get());
            if (recovery.isolated() != 0) {
                readOnly = true;
                notice = "已隔离异常记录，原件只读保留。游戏历史暂停保存";
            } else {
                expected = fingerprint(existing.get());
            }
            return recovery.entries();
        } catch (IOException | RuntimeException | OutOfMemoryError invalid) {
            notice = "游戏历史读取失败，未覆盖原记录";
            readOnly = true;
            return List.of();
        }
    }

    String notice() { return notice; }

    synchronized boolean writable() { return !readOnly; }

    /** A native dequeue must wait until its replacement draft has actually reached the local archive. */
    synchronized boolean saved() throws InterruptedException {
        while (writing) wait();
        return !readOnly && notice.isEmpty();
    }

    synchronized void save(List<Entry> entries) {
        if (readOnly) return;
        pending = entries;
        if (writing) return;
        writing = true;
        notice = "正在保存游戏历史";
        try {
            Thread.ofVirtual().name("chat-archive").start(this::flush);
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            stopWriter("无法保存游戏历史，请检查系统资源");
        }
    }

    private synchronized void stopWriter(String result) {
        pending = null;
        notice = result;
        writing = false;
        notifyAll();
    }

    private void flush() {
        try {
            writeSnapshots();
        } catch (OutOfMemoryError exhausted) {
            stopWriter("内存不足，游戏历史未保存");
        } catch (Error fatal) {
            // close() must still be able to finish if the background writer dies.
            stopWriter("游戏历史保存中断");
            throw fatal;
        }
    }

    private void writeSnapshots() {
        boolean changed = false;
        while (true) {
            List<Entry> snapshot;
            synchronized (this) {
                snapshot = pending;
                pending = null;
            }
            String result = "";
            try {
                byte[] bytes = StudioChatArchive.encode(snapshot);
                byte[] stamp = fingerprint(bytes);
                ProfileFiles.updateChats(profile, previous -> {
                    // A second window must never resurrect a deleted conversation.
                    if (!Arrays.equals(expected, previous.map(StudioChatStore::fingerprint).orElse(null))) {
                        throw new StaleArchive();
                    }
                    return bytes;
                });
                expected = stamp;
            } catch (StaleArchive conflict) {
                changed = true;
                result = "游戏历史已变化，未保存，请重开核对";
            } catch (IOException | RuntimeException failure) {
                result = "游戏历史保存失败，请检查档案";
            }
            synchronized (this) {
                if (!changed && pending != null) continue;
                readOnly = changed;
                stopWriter(result);
                return;
            }
        }
    }

    private static final class StaleArchive extends IOException { }

    private static byte[] fingerprint(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @Override public synchronized void close() {
        boolean interrupted = false;
        while (writing) {
            try {
                wait();
            } catch (InterruptedException deferred) {
                interrupted = true;
            }
        }
        readOnly = true;
        if (interrupted) Thread.currentThread().interrupt();
    }
}
