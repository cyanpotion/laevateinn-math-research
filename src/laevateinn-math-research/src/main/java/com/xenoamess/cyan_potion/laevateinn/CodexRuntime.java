package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Properties;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** The desktop only launches the pinned, app-local native executable. */
final class CodexRuntime {
    private static final String VERSION = CodexAppServer.REQUIRED_VERSION;
    private final Path exe;
    private final String platform;

    CodexRuntime(Path game) {
        boolean windows = java.io.File.separatorChar == '\\';
        platform = windows ? "windows-x64" : "linux-x64";
        Path root = game.toAbsolutePath().normalize();
        exe = root.resolve("runtime/codex").resolve(VERSION).resolve(windows ? "bin/codex.exe" : "bin/codex");
    }

    boolean installed() {
        return executableKey() != null;
    }

    // Apply the installer's no-redirection and single-link requirements before opening the binary.
    private Object executableKey() {
        try {
            Object key = RecoveryFiles.fileKey(exe);
            return Files.isRegularFile(exe, NOFOLLOW_LINKS) ? key : null;
        } catch (IOException unavailable) {
            return null;
        }
    }

    Path verified() throws IOException {
        Properties pins = new Properties();
        try (var in = getClass().getResourceAsStream("/codex-" + VERSION + ".properties")) {
            if (in == null) throw new IOException("缺少 Codex 发行校验记录。");
            pins.load(in);
        }
        Object key = executableKey();
        if (key == null) {
            throw new IOException("仅使用独立安装的原版 Codex。");
        }
        try (var stream = new DigestInputStream(Files.newInputStream(exe, NOFOLLOW_LINKS),
                MessageDigest.getInstance("SHA-256"))) {
            stream.transferTo(OutputStream.nullOutputStream());
            String actual = HexFormat.of().formatHex(stream.getMessageDigest().digest());
            if (!actual.equals(pins.getProperty(platform))) throw new IOException("Codex 文件与发行记录不匹配。");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException(unavailable);
        }
        if (!key.equals(executableKey())) throw new IOException("Codex 文件在检查期间已更改。");
        return exe;
    }
}
