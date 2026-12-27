package com.xenoamess.cyan_potion.laevateinn.auth;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Desktop Secret Service only. The opaque account key is public metadata, the session is not. */
final class LinuxSessionKeyring {
    private static final int LIMIT = 64 * 1024;
    private static final int ENCODED_LIMIT = 4 * ((LIMIT + 2) / 3);
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String FAILURE = "Linux 桌面密钥环不可用，无法确认登录凭据。";

    private LinuxSessionKeyring() {}

    static void store(String key, byte[] data) throws IOException {
        run(Action.STORE, key, data, LinuxSessionKeyring::start, TIMEOUT);
    }

    static Optional<byte[]> load(String key) throws IOException {
        return run(Action.LOOKUP, key, null, LinuxSessionKeyring::start, TIMEOUT);
    }

    static void clear(String key) throws IOException {
        run(Action.CLEAR, key, null, LinuxSessionKeyring::start, TIMEOUT);
    }

    enum Action { STORE, LOOKUP, CLEAR }

    @FunctionalInterface
    interface Launcher {
        Process start(ProcessBuilder request) throws IOException;
    }

    private static Process start(ProcessBuilder request) throws IOException {
        if (!"Linux".equals(System.getProperty("os.name"))) throw new IOException(FAILURE);
        String bus = request.environment().get("DBUS_SESSION_BUS_ADDRESS");
        if (bus != null && Arrays.stream(bus.split(";", -1)).anyMatch(s -> !s.startsWith("unix:"))) {
            throw new IOException(FAILURE);
        }
        return request.start();
    }

    // A per-call launcher lets offline tests inspect the exact request without a real desktop session.
    static Optional<byte[]> run(Action action, String key, byte[] data, Launcher launcher, Duration timeout)
            throws IOException {
        if (action == null || key == null || !key.matches("[0-9a-fA-F]{64}") || Thread.currentThread().isInterrupted()
                || (action == Action.STORE ? data == null || data.length == 0 || data.length > LIMIT : data != null)) {
            throw new IOException(FAILURE);
        }
        var command = new ArrayList<>(List.of("/usr/bin/secret-tool", action.name().toLowerCase(Locale.ROOT)));
        if (action == Action.STORE) command.add("--label=Laevateinn Math Research");
        command.addAll(List.of("application", "laevateinn-math-research", "key", key));
        byte[] input = data == null ? new byte[0] : Base64.getEncoder().encode(data);
        byte[] output = new byte[action == Action.LOOKUP ? ENCODED_LIMIT + 2 : 1];
        try {
            var request = new ProcessBuilder(command);
            // Keep only local session discovery, never proxy credentials, debug or loader overrides.
            request.environment().keySet().retainAll(Set.of("HOME", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS"));
            // One deadline covers launch, blocked pipes and a locked desktop. A process that
            // appears after cancellation must never receive even part of the session.
            var launched = new CompletableFuture<Process>();
            var task = new FutureTask<>(() -> {
                Process process = launcher.start(request);
                if (!launched.complete(process)) {
                    process.destroyForcibly();
                    throw new IOException(FAILURE);
                }
                return exchange(process, action, input, output);
            });
            try {
                Thread.startVirtualThread(task);
                int length = task.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (length < 0 || action != Action.LOOKUP) return Optional.empty();
                return Optional.of(decode(output, length));
            } finally {
                launched.complete(null);
                task.cancel(true);
                Process process = launched.getNow(null);
                if (process != null && process.isAlive()) process.destroyForcibly();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | ExecutionException | RuntimeException | TimeoutException unavailable) {
            // Neither the child diagnostics nor a cause containing command arguments may escape.
        } finally {
            Arrays.fill(input, (byte) 0);
            Arrays.fill(output, (byte) 0);
        }
        throw new IOException(FAILURE);
    }

    private static int exchange(Process process, Action action, byte[] input, byte[] output)
            throws IOException, InterruptedException {
        try (var stdout = process.getInputStream(); var stderr = process.getErrorStream()) {
            try (var stdin = process.getOutputStream()) {
                stdin.write(input);
            }
            int length = stdout.readNBytes(output, 0, output.length);
            if (length == output.length || stderr.read() != -1) throw new IOException(FAILURE);
            int exit = process.waitFor();
            if (action == Action.LOOKUP && exit == 1 && length == 0) return -1;
            if (exit != 0) throw new IOException(FAILURE);
            return length;
        }
    }

    private static byte[] decode(byte[] output, int length) throws IOException {
        if (length > 0 && output[length - 1] == '\n') length--;
        if (length == 0 || length > ENCODED_LIMIT || length % 4 != 0) throw new IOException(FAILURE);
        byte[] encoded = Arrays.copyOf(output, length);
        try {
            byte[] bytes = Base64.getDecoder().decode(encoded);
            // The JDK decoder also accepts nonzero unused bits in the last padded group.
            byte[] canonical = Base64.getEncoder().encode(bytes);
            boolean valid = bytes.length <= LIMIT && Arrays.equals(encoded, canonical);
            Arrays.fill(canonical, (byte) 0);
            if (valid) return bytes;
            Arrays.fill(bytes, (byte) 0);
            throw new IOException(FAILURE);
        } finally {
            Arrays.fill(encoded, (byte) 0);
        }
    }
}
