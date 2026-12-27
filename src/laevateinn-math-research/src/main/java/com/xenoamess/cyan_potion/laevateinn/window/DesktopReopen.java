package com.xenoamess.cyan_potion.laevateinn.window;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Single-instance coordination for a default packaged desktop launch. No commands or arguments cross processes. */
final class DesktopReopen implements AutoCloseable {
    // Opening and closing a second channel in this JVM can release the first channel's OS lock.
    private static final Set<Path> HELD = new HashSet<>();
    private final FileLock lock;
    private final Path signal;
    private long nextPoll = System.nanoTime();

    private DesktopReopen(FileLock lock, Path signal) {
        this.lock = lock;
        this.signal = signal;
    }

    static synchronized DesktopReopen open(Path home, Path profile, String session) throws IOException {
        if (session == null) return new DesktopReopen(null, null);
        Path player = Files.createDirectories(profile).toRealPath();
        String key = home.toRealPath() + "\0" + session;
        String name = ".desktop-" + UUID.nameUUIDFromBytes(key.getBytes(UTF_8));
        Path signal = player.resolve(name + ".wake");
        if (HELD.contains(signal)) return notifyOwner(signal);
        // The empty lock file is persistent. Deleting it could give simultaneous starters different locks.
        var channel = FileChannel.open(player.resolve(name + ".lock"), CREATE, WRITE, NOFOLLOW_LINKS);
        boolean keep = false;
        try {
            FileLock lock;
            // Serialize stale-marker cleanup with the first request arriving during startup.
            try (var gate = channel.lock(1, 1, false)) {
                lock = channel.tryLock(0, 1, false);
                if (lock == null) return notifyOwner(signal);
                consume(signal);
            }
            HELD.add(signal);
            keep = true;
            return new DesktopReopen(lock, signal);
        } finally {
            if (!keep) channel.close();
        }
    }

    private static DesktopReopen notifyOwner(Path signal) throws IOException {
        try {
            Files.createFile(signal);
        } catch (FileAlreadyExistsException pending) {
            if (!marker(signal) && Files.exists(signal, NOFOLLOW_LINKS)) throw pending;
        }
        return new DesktopReopen(null, signal);
    }

    private static boolean marker(Path signal) throws IOException {
        try {
            var attributes = Files.readAttributes(signal, BasicFileAttributes.class, NOFOLLOW_LINKS);
            return attributes.isRegularFile() && attributes.size() == 0;
        } catch (NoSuchFileException consumed) {
            return false;
        }
    }

    private static boolean consume(Path signal) throws IOException {
        // Avoid constructing an exception on every idle poll. Never read or remove arbitrary content.
        return Files.exists(signal, NOFOLLOW_LINKS) && marker(signal) && Files.deleteIfExists(signal);
    }

    boolean secondary() { return lock == null && signal != null; }

    boolean poll() {
        if (lock == null || !lock.isValid()) return false;
        long now = System.nanoTime();
        if (now - nextPoll < 0) return false;
        nextPoll = now + TimeUnit.MILLISECONDS.toNanos(250);
        try {
            return consume(signal);
        } catch (IOException unavailable) {
            return false; // Retry transient file sharing failures without interrupting gameplay.
        }
    }

    @Override public void close() throws IOException {
        synchronized (DesktopReopen.class) {
            if (lock == null || !lock.isValid()) return;
            try (var channel = lock.channel()) {
                consume(signal);
            } finally {
                HELD.remove(signal);
            }
        }
    }
}
