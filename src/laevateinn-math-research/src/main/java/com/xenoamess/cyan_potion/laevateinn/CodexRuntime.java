package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Properties;

/** The desktop only launches the pinned, app-local native executable. */
final class CodexRuntime {
    private static final String VERSION = CodexAppServer.REQUIRED_VERSION;
    private final Path root;
    private final Path exe;
    private final String platform;

    CodexRuntime(Path game) {
        boolean windows = java.io.File.separatorChar == '\\';
        platform = windows ? "windows-x64" : "linux-x64";
        root = game.toAbsolutePath().normalize();
        exe = root.resolve("runtime/codex").resolve(VERSION).resolve(windows ? "bin/codex.exe" : "bin/codex");
    }

    boolean installed() {
        return Files.isRegularFile(exe, java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    Path verified() throws IOException {
        Properties pins = new Properties();
        try (var in = getClass().getResourceAsStream("/codex-" + VERSION + ".properties")) {
            if (in == null) throw new IOException("缺少 Codex 发行校验记录。");
            pins.load(in);
        }
        if (!installed() || !exe.toRealPath().equals(root.toRealPath().resolve(root.relativize(exe)))) {
            throw new IOException("仅使用独立安装的原版 Codex。");
        }
        try (var stream = new DigestInputStream(Files.newInputStream(exe), MessageDigest.getInstance("SHA-256"))) {
            stream.transferTo(OutputStream.nullOutputStream());
            String actual = HexFormat.of().formatHex(stream.getMessageDigest().digest());
            if (!actual.equals(pins.getProperty(platform))) throw new IOException("Codex 文件与发行记录不匹配。");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException(unavailable);
        }
        return exe;
    }
}
