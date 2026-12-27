package com.xenoamess.cyan_potion.laevateinn.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.xenoamess.cyan_potion.laevateinn.auth.LinuxSessionKeyring.Action.*;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class LinuxSessionKeyringTest {
    private static final String KEY = "ab12".repeat(16);
    private static final Duration WAIT = Duration.ofSeconds(2);
    private static final byte[] DATA = {0, 13, 10, 42, -1};

    private static final class Child extends Process implements LinuxSessionKeyring.Launcher {
        final ByteArrayOutputStream stdin = new ByteArrayOutputStream();
        OutputStream target = stdin;
        final InputStream stdout;
        final int exit;
        InputStream stderr = InputStream.nullInputStream();
        ProcessBuilder request;
        volatile boolean alive = true;
        final CountDownLatch killed = new CountDownLatch(1);

        Child(int exit, String reply) {
            this(exit, new ByteArrayInputStream(reply.getBytes(US_ASCII)));
        }

        Child(int exit, InputStream reply) {
            this.exit = exit;
            stdout = reply;
        }

        @Override public Process start(ProcessBuilder builder) {
            request = builder;
            return this;
        }
        @Override public OutputStream getOutputStream() { return target; }
        @Override public InputStream getInputStream() { return stdout; }
        @Override public InputStream getErrorStream() { return stderr; }
        @Override public int waitFor() { alive = false; return exit; }
        @Override public int exitValue() { return exit; }
        @Override public boolean isAlive() { return alive; }
        @Override public void destroy() { alive = false; killed.countDown(); }
    }

    @Test void onlyPipesCarryTheEncodedSessionAndEveryOperationUsesTheSameOpaqueAttributes() throws IOException {
        var store = new Child(0, "");
        LinuxSessionKeyring.run(STORE, KEY, DATA, store, WAIT);
        String encoded = Base64.getEncoder().encodeToString(DATA);
        assertEquals(encoded, store.stdin.toString(US_ASCII));
        assertEquals(List.of("/usr/bin/secret-tool", "store", "--label=Laevateinn Math Research",
                "application", "laevateinn-math-research", "key", KEY), store.request.command());
        assertTrue(Set.of("HOME", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS")
                .containsAll(store.request.environment().keySet()));
        assertEquals(ProcessBuilder.Redirect.PIPE, store.request.redirectInput());
        assertEquals(ProcessBuilder.Redirect.PIPE, store.request.redirectOutput());
        assertFalse(store.request.redirectErrorStream());

        for (String ending : List.of("", "\n")) {
            var lookup = new Child(0, encoded + ending);
            assertArrayEquals(DATA, LinuxSessionKeyring.run(LOOKUP, KEY, null, lookup, WAIT).orElseThrow());
            assertEquals(List.of("/usr/bin/secret-tool", "lookup", "application", "laevateinn-math-research",
                    "key", KEY), lookup.request.command());
            assertEquals(0, lookup.stdin.size());
        }
        var clear = new Child(0, "");
        LinuxSessionKeyring.run(CLEAR, KEY, null, clear, WAIT);
        assertEquals(List.of("/usr/bin/secret-tool", "clear", "application", "laevateinn-math-research", "key", KEY),
                clear.request.command());
        assertEquals(0, clear.stdin.size());
    }

    @Test void onlyAnUnambiguousMissingEntryIsEmpty() throws IOException {
        assertTrue(LinuxSessionKeyring.run(LOOKUP, KEY, null, new Child(1, ""), WAIT).isEmpty());
        var denied = new Child(1, "");
        denied.stderr = new ByteArrayInputStream("private diagnostics".getBytes(US_ASCII));
        for (var child : List.of(denied, new Child(2, ""), new Child(1, "YQ=="), new Child(0, ""),
                new Child(0, "YQ==\n\n"), new Child(0, "YR=="), new Child(0, "YQ"), new Child(0, "private!"))) {
            var failure = assertThrows(IOException.class, () -> LinuxSessionKeyring.run(LOOKUP, KEY, null, child, WAIT));
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("private"));
        }
        var missing = assertThrows(IOException.class, () -> LinuxSessionKeyring.run(STORE, KEY, DATA,
                request -> { throw new IOException("private " + request.command()); }, WAIT));
        assertFalse(missing.toString().contains(KEY) || missing.toString().contains("private"));
        assertNull(missing.getCause());
        assertThrows(IOException.class, () -> LinuxSessionKeyring.run(STORE, KEY, DATA, new Child(1, ""), WAIT));
        assertThrows(IOException.class, () -> LinuxSessionKeyring.run(CLEAR, KEY, null, new Child(1, ""), WAIT));
        assertThrows(IOException.class, () -> LinuxSessionKeyring.run(CLEAR, KEY, null, new Child(0, "private"), WAIT));
    }

    @Test void bothDirectionsAreBoundedAndInvalidRequestsNeverLaunch() throws IOException {
        var unused = new Child(0, "");
        for (String key : List.of("", "--option", KEY + "\n", "g".repeat(64))) {
            assertThrows(IOException.class, () -> LinuxSessionKeyring.run(CLEAR, key, null, unused, WAIT));
        }
        assertThrows(IOException.class, () -> LinuxSessionKeyring.run(STORE, KEY, null, unused, WAIT));
        assertThrows(IOException.class, () -> LinuxSessionKeyring.run(STORE, KEY, new byte[0], unused, WAIT));
        int limit = 64 * 1024;
        assertThrows(IOException.class, () -> LinuxSessionKeyring.run(STORE, KEY, new byte[limit + 1], unused, WAIT));
        assertNull(unused.request);
        byte[] maximum = new byte[limit];
        Arrays.fill(maximum, (byte) 123);
        var store = new Child(0, "");
        LinuxSessionKeyring.run(STORE, KEY, maximum, store, WAIT);
        var lookup = new Child(0, store.stdin.toString(US_ASCII) + "\n");
        assertArrayEquals(maximum, LinuxSessionKeyring.run(LOOKUP, KEY, null, lookup, WAIT).orElseThrow());
        for (int size : List.of(limit + 1, limit + 8)) {
            var large = new Child(0, Base64.getEncoder().encodeToString(new byte[size]));
            assertThrows(IOException.class, () -> LinuxSessionKeyring.run(LOOKUP, KEY, null, large, WAIT));
        }
    }

    @Test void blockedReadAndWritePipesTimeOutAndTheChildIsDestroyed() {
        var reader = new Child(0, blocked(new CountDownLatch(1)));
        assertThrows(IOException.class, () ->
                LinuxSessionKeyring.run(LOOKUP, KEY, null, reader, Duration.ofMillis(200)));
        assertEquals(0, reader.killed.getCount());
        var writer = new Child(0, "");
        writer.target = new OutputStream() {
            @Override public void write(int b) throws IOException {
                blocked(new CountDownLatch(1)).read();
            }
        };
        assertThrows(IOException.class, () ->
                LinuxSessionKeyring.run(STORE, KEY, DATA, writer, Duration.ofMillis(200)));
        assertEquals(0, writer.killed.getCount());
    }

    @Test void aLateLaunchCannotReceiveACancelledWrite() throws InterruptedException {
        var child = new Child(0, "");
        var release = new CountDownLatch(1);
        LinuxSessionKeyring.Launcher delayed = request -> {
            try {
                release.await();
            } catch (InterruptedException cancelled) {
                // Simulate a native launch completing despite the timeout.
            }
            return child;
        };
        try {
            assertThrows(IOException.class, () ->
                    LinuxSessionKeyring.run(STORE, KEY, DATA, delayed, Duration.ofMillis(300)));
        } finally {
            release.countDown();
        }
        assertTrue(child.killed.await(2, TimeUnit.SECONDS));
        assertEquals(0, child.stdin.size());
    }

    @Test void interruptionStopsTheChildAndPreservesTheCallerInterrupt() throws InterruptedException {
        var started = new CountDownLatch(1);
        var child = new Child(0, blocked(started));
        var interrupted = new AtomicReference<Boolean>();
        Thread caller = Thread.startVirtualThread(() -> {
            try {
                LinuxSessionKeyring.run(LOOKUP, KEY, null, child, WAIT);
            } catch (IOException expected) {
                interrupted.set(Thread.currentThread().isInterrupted());
            }
        });
        started.await();
        caller.interrupt();
        caller.join();
        assertEquals(Boolean.TRUE, interrupted.get());
        assertEquals(0, child.killed.getCount());
    }

    private static InputStream blocked(CountDownLatch started) {
        return new InputStream() {
            @Override public int read() throws IOException {
                started.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException stopped) {
                    throw new IOException();
                }
                return -1;
            }
        };
    }

    @Test @DisabledOnOs(OS.LINUX)
    void nonLinuxPlatformsNeverLaunchTheTool() {
        assertThrows(IOException.class, () -> LinuxSessionKeyring.store(KEY, DATA));
        assertThrows(IOException.class, () -> LinuxSessionKeyring.load(KEY));
        assertThrows(IOException.class, () -> LinuxSessionKeyring.clear(KEY));
    }
}
