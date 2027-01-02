package com.xenoamess.cyan_potion.laevateinn.auth;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;

/**
 * One renewable registration belongs to one running client at a time. Holding this lock across
 * refresh and replacement prevents a second process from consuming an already rotated token.
 * The lock holds no data and the OS releases it on process exit. Account order is independent.
 */
final class SessionVault implements AutoCloseable {
    static final class Busy extends IOException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        Busy() {
            super("此账号正由另一个游戏窗口使用，请先关闭该窗口再重试。");
        }
    }

    private static final String CATEGORY = "session";
    private static final String FILE = "renewal.bin";
    private static final int LIMIT = 65536;
    private static final byte[] EMPTY = new byte[0];
    // A pending keyring removal must never match the 32-byte marker required by load().
    private static final byte[] CLEAR_PENDING = {1};
    private final Path directory;
    private final Path bindingDirectory;
    private final FileChannel channel;
    private final FileLock lock;
    private final boolean windows = System.getProperty("os.name", "").startsWith("Windows");
    private final boolean linux = System.getProperty("os.name", "").startsWith("Linux");

    SessionVault(Path directory) throws IOException {
        this.directory = directory.toAbsolutePath().normalize();
        // Use the same path validation as the protected records before opening the advisory lock.
        if (!RecoveryFiles.attributes(this.directory).isDirectory()) throw unavailable();
        // Windows paths compare case-insensitively. Use the spelling on disk for saved logins.
        bindingDirectory = windows ? this.directory.toRealPath(LinkOption.NOFOLLOW_LINKS) : this.directory;
        if (!this.directory.equals(bindingDirectory)) throw unavailable();
        readRecord();
        Path guard = this.directory.resolve(".renewal.lock");
        channel = FileChannel.open(guard, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
        try {
            if (channel.size() != 0) throw unavailable();
            lock = tryLock(channel);
            if (lock == null) throw new Busy();
        } catch (IOException failure) {
            channel.close();
            throw failure;
        }
    }

    private static FileLock tryLock(FileChannel channel) throws IOException {
        try {
            return channel.tryLock();
        } catch (OverlappingFileLockException occupied) {
            return null; // Another window of this JVM holds the same registration.
        }
    }

    private static IOException unavailable() {
        return new IOException("此账号的登录存储不可用。");
    }

    private Optional<byte[]> readRecord() throws IOException {
        return ProfileFiles.read(directory, CATEGORY, FILE, LIMIT * 2).filter(bytes -> bytes.length > 0);
    }

    private byte[] binding(Path path, String host, String client, String subject) throws IOException {
        if (!lock.isValid() || host == null || client == null || subject == null) throw unavailable();
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            for (String field : new String[]{"laevateinn-session-v1", path.toString(), host, client, subject}) {
                hash.update(field.getBytes(StandardCharsets.UTF_8));
                hash.update((byte) 0);
            }
            return hash.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw unavailable();
        }
    }

    Optional<byte[]> load(String host, String client, String subject) throws IOException {
        var entry = readRecord();
        if (entry.isEmpty()) return Optional.empty();
        byte[] entropy = binding(bindingDirectory, host, client, subject);
        byte[] data;
        if (windows) {
            try {
                data = WindowsUserProtection.unprotect(entry.get(), entropy);
            } catch (IOException failure) {
                // Older clients bound the record to the exact path supplied at launch.
                if (directory.toString().equals(bindingDirectory.toString())) throw failure;
                data = WindowsUserProtection.unprotect(entry.get(), binding(directory, host, client, subject));
            }
        } else if (linux && Arrays.equals(entry.get(), entropy)) {
            data = LinuxSessionKeyring.load(HexFormat.of().formatHex(entropy)).orElseThrow(SessionVault::unavailable);
        } else {
            throw unavailable();
        }
        if (data.length == 0 || data.length > LIMIT) {
            Arrays.fill(data, (byte) 0);
            throw unavailable();
        }
        return Optional.of(data);
    }

    void save(String host, String client, String subject, byte[] data) throws IOException {
        if (data.length == 0 || data.length > LIMIT) throw unavailable();
        byte[] entropy = binding(bindingDirectory, host, client, subject);
        if (windows) {
            ProfileFiles.write(directory, CATEGORY, FILE, WindowsUserProtection.protect(data, entropy));
        } else if (linux) {
            String key = HexFormat.of().formatHex(entropy);
            LinuxSessionKeyring.store(key, data);
            try {
                ProfileFiles.write(directory, CATEGORY, FILE, entropy);
            } catch (IOException failure) {
                LinuxSessionKeyring.clear(key);
                throw failure;
            }
        } else {
            throw unavailable();
        }
    }

    void clear(String host, String client, String subject) throws IOException {
        clear(host, client, subject, linux ? LinuxSessionKeyring::clear : null);
    }

    @FunctionalInterface
    interface KeyringRemoval {
        void clear(String key) throws IOException;
    }

    void clear(String host, String client, String subject, KeyringRemoval keyring) throws IOException {
        byte[] entropy = binding(bindingDirectory, host, client, subject);
        if (readRecord().isEmpty()) return;
        if (keyring != null) {
            // Invalidate local restoration first. A locked desktop or interrupted clear must leave
            // enough information for another deletion attempt, even after the game restarts.
            ProfileFiles.write(directory, CATEGORY, FILE, CLEAR_PENDING);
            keyring.clear(HexFormat.of().formatHex(entropy));
        }
        ProfileFiles.write(directory, CATEGORY, FILE, EMPTY);
    }

    @Override public void close() {
        try {
            channel.close();
        } catch (IOException ignored) {
            // The handle, if still open, will be released when the process exits.
        }
    }
}
