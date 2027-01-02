package com.xenoamess.cyan_potion.laevateinn.auth;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** Opt-in desktop credential protection, isolated from research accounts and book downloads. */
public final class ItchSessionVault implements AutoCloseable {
    private static final String HOST = "https://api.itch.io";
    private static final String PURPOSE = "itch-bookshelf-v1";
    private final String clientId;
    private final SessionVault vault;

    private static Path directory(Path profile) {
        return profile.toAbsolutePath().resolve("itch-login");
    }

    /** Probe the protected record without unlocking the desktop keyring or creating any files. */
    public static boolean present(Path profile) throws IOException {
        return ProfileFiles.read(directory(profile), "session", "renewal.bin", 131072)
                .filter(bytes -> bytes.length > 0).isPresent();
    }

    /** Hold the profile's existing session lock until logout or window close. */
    public ItchSessionVault(Path profile, String clientId) throws IOException {
        Path folder = directory(profile);
        if (!RecoveryFiles.attributes(folder.getParent()).isDirectory()) throw new IOException();
        try {
            Files.createDirectory(folder);
        } catch (FileAlreadyExistsException exists) {
            // SessionVault verifies the entire path before opening a record or its lock.
        }
        this.clientId = clientId;
        vault = new SessionVault(folder);
    }

    /** The bearer is bound to the desktop user, directory, issuer, application and purpose. */
    public String load() throws IOException {
        var saved = vault.load(HOST, clientId, PURPOSE);
        if (saved.isEmpty()) return "";
        byte[] bytes = saved.get();
        try {
            return new String(bytes, US_ASCII);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /** Never fall back to a plaintext file if user protection is unavailable. */
    public void save(String token) throws IOException {
        byte[] bytes = token.getBytes(US_ASCII);
        try {
            vault.save(HOST, clientId, PURPOSE, bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /** Remove the local grant even if the network is offline. */
    public void clear() throws IOException {
        vault.clear(HOST, clientId, PURPOSE);
    }

    @Override public void close() {
        vault.close();
    }
}
