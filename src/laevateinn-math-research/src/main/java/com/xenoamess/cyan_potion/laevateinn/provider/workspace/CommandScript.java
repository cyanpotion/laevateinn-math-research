package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Temporary scripts are owned by one command. Never delete a replaced file on cleanup. */
record CommandScript(String invocation, Path path, Object key) implements AutoCloseable {
    private static final Pattern PYTHON = Pattern.compile("(?is)(python(?:3)?|py)(\\.exe)?\\s+-c\\s+\"([^\"]+)\"");
    private static final Pattern ECHO = Pattern.compile("(?i)echo ([^\\r\\n&|<>%^]+)");

    static CommandScript windows(Path root, String command) throws IOException {
        if (command == null || command.isBlank() || command.indexOf('\0') >= 0) throw new IOException();
        if (command.length() <= 8000) return new CommandScript(command, null, null);
        // A batch script lifts the limit on the whole command, but cmd still bounds each logical line.
        var python = PYTHON.matcher(command);
        if (python.matches()) return create(root, ".py", python.group(3),
                command.substring(0, python.end(2) < 0 ? python.end(1) : python.end(2)) + " ");
        var echo = ECHO.matcher(command);
        if (echo.matches()) return create(root, ".txt", echo.group(1) + "\r\n", "type ");
        if (command.lines().anyMatch(line -> line.length() > 8191))
            throw new IOException("Windows 批处理单行过长，请把程序正文放在单独的源文件中。");
        return create(root, ".cmd", "@echo off\r\n" + command.replace("\r\n", "\n").replace("\n", "\r\n")
                + "\r\n", "");
    }

    static CommandScript linux(Path root, String command) throws IOException {
        if (command.getBytes(UTF_8).length < 128 * 1024) return new CommandScript(command, null, null);
        return create(root, ".sh", command, "exec /bin/sh ");
    }

    private static CommandScript create(Path root, String suffix, String text, String prefix) throws IOException {
        String name = ".research-" + UUID.randomUUID() + suffix;
        Path temporary = root.resolve(".author-tmp");
        Path path;
        try {
            if (!RecoveryFiles.attributes(temporary).isDirectory()) throw new IOException();
            path = temporary.resolve(name);
        } catch (NoSuchFileException missing) {
            // Disposable shells and low-level callers need no persistent author directory.
            path = root.resolve(name);
        }
        Files.writeString(path, text, UTF_8, CREATE_NEW, NOFOLLOW_LINKS);
        return new CommandScript(prefix + root.relativize(path), path, RecoveryFiles.fileKey(path));
    }

    @Override public void close() throws IOException {
        if (path == null) return;
        try {
            if (key.equals(RecoveryFiles.fileKey(path))) Files.delete(path);
        } catch (NoSuchFileException removed) {
            // The child may have removed its own script.
        }
    }

    @Override public String toString() { return "Workspace command script"; }
}
