package com.xenoamess.cyan_potion.laevateinn.auth;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/** A separate desktop-protected record for each owner's explicit MCP registration. */
public final class McpSessionVault {
    private final Path directory;
    private final String url;
    private final String name;
    private final String purpose;

    public McpSessionVault(Path profile, UUID owner, UUID registration, String name, String url) {
        directory = profile.resolve("mcp").resolve(registration.toString());
        this.name = name;
        this.url = url;
        purpose = "codex-mcp-v1-" + owner;
    }

    private boolean present() throws IOException {
        return ProfileFiles.read(directory, "session", "renewal.bin", 131072)
                .filter(bytes -> bytes.length > 0).isPresent();
    }

    /** The caller wipes the returned buffer when finished. */
    public Optional<byte[]> load() throws IOException {
        if (!present()) return Optional.empty();
        try (var vault = new SessionVault(directory)) {
            return vault.load(url, name, purpose);
        }
    }

    public void save(byte[] bytes) throws IOException {
        if (!RecoveryFiles.attributes(directory.getParent()).isDirectory()) throw new IOException();
        try {
            Files.createDirectory(directory);
        } catch (FileAlreadyExistsException existing) {
            // SessionVault rechecks the entire path before acquiring its lock.
        }
        try (var vault = new SessionVault(directory)) {
            vault.save(url, name, purpose, bytes);
        }
    }

    public void clear() throws IOException {
        if (!present()) return;
        try (var vault = new SessionVault(directory)) {
            vault.clear(url, name, purpose);
        }
    }
}
