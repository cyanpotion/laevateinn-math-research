package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoCredentialFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import javax.accessibility.AccessibleText;
import javax.swing.JButton;
import javax.swing.JOptionPane;
import java.awt.EventQueue;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static com.xenoamess.cyan_potion.laevateinn.ZenodoCredentialDialog.Choice.*;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site.*;
import static org.junit.jupiter.api.Assertions.*;

class ZenodoCredentialsTest {
    private static void assertCleared(char[] buffer) {
        assertNotNull(buffer);
        for (char c : buffer) assertTrue(c == 0, "Native input was not cleared");
    }

    @Test void testingAndAnAlreadyOpenedSessionBothFollowTheLivePlayerProxy(@TempDir Path profile)
            throws Exception {
        var network = new NetworkProxy(profile);
        try (var vault = new ZenodoCredentials(network)) {
            vault.apply(SANDBOX, "local", 0, SAVE, "mock-only".toCharArray());
            long previous = vault.revision(SANDBOX, "local");
            try (var client = vault.open(SANDBOX, "local", previous)) {
                rejectLocalTunnel(network, () -> vault.apply(SANDBOX, "local", previous, TEST,
                        "mock-replacement".toCharArray()));
                assertEquals(previous, vault.revision(SANDBOX, "local"));
                rejectLocalTunnel(network, client::testConnection);
                rejectLocalTunnel(network, client::testConnection);
            }
        }
    }

    // This loopback proxy never opens an upstream socket or accepts a TLS tunnel.
    private static void rejectLocalTunnel(NetworkProxy network, Executable request) throws Exception {
        try (var proxy = new ServerSocket()) {
            proxy.bind(new InetSocketAddress("127.0.0.1", 0));
            proxy.setSoTimeout(5_000);
            int port = proxy.getLocalPort();
            network.save("127.0.0.1:" + port);
            var result = new java.util.concurrent.FutureTask<>(() -> {
                try (var socket = proxy.accept()) {
                    socket.setSoTimeout(5_000);
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), US_ASCII));
                    var headers = new StringBuilder();
                    for (String line; (line = reader.readLine()) != null && !line.isEmpty();) {
                        headers.append(line).append('\n');
                    }
                    socket.getOutputStream().write(("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n"
                            + "Connection: close\r\n\r\n").getBytes(US_ASCII));
                    return headers.toString();
                }
            });
            Thread.startVirtualThread(result);
            var failed = assertThrows(IOException.class, request);
            assertFalse(failed.getMessage().contains("127.0.0.1") || failed.getMessage().contains("mock-"));
            var headers = result.get(6, TimeUnit.SECONDS);
            assertTrue(headers.startsWith("CONNECT sandbox.zenodo.org:443 HTTP/1.1"));
            assertFalse(headers.contains("mock-") || headers.contains("Authorization"));
        }
    }

    @Test void replacingOrClearingRevokesOnlyTheMatchingSiteAndAccount() throws IOException {
        var requests = new AtomicInteger();
        var copy = new AtomicReference<char[]>();
        try (var vault = new ZenodoCredentials((site, value) -> {
            copy.set(value);
            return ZenodoCredentialFixture.create(site, value, () -> {
                requests.incrementAndGet();
                return 200;
            });
        })) {
            char[] typed = {'m', '1'};
            assertTrue(vault.apply(SANDBOX, "alpha", 0, SAVE, typed).contains("未联网"));
            assertCleared(typed);
            assertNull(copy.get());
            long revision = vault.revision(SANDBOX, "alpha");
            assertTrue(revision > 0);
            assertEquals(0, vault.revision(PRODUCTION, "alpha"));
            assertEquals(0, vault.revision(SANDBOX, "beta"));
            vault.apply(PRODUCTION, "alpha", 0, SAVE, new char[]{'m', '2'});
            vault.apply(SANDBOX, "beta", 0, SAVE, new char[]{'m', '3'});
            assertThrows(IOException.class, () -> vault.open(PRODUCTION, "alpha", revision));
            assertThrows(IOException.class, () -> vault.open(SANDBOX, "beta", revision));
            assertThrows(IOException.class, () -> vault.open(SANDBOX, "alpha", 0));
            try (var first = vault.open(SANDBOX, "alpha", revision);
                 var second = vault.open(SANDBOX, "alpha", revision);
                 var other = vault.open(PRODUCTION, "alpha", vault.revision(PRODUCTION, "alpha"))) {
                assertCleared(copy.get());
                vault.apply(SANDBOX, "alpha", revision, SAVE, new char[]{'m', '4'});
                assertThrows(IOException.class, first::testConnection);
                assertThrows(IOException.class, second::testConnection);
                assertThrows(IOException.class, () -> vault.open(SANDBOX, "alpha", revision));
                long current = vault.revision(SANDBOX, "alpha");
                assertNotEquals(revision, current);
                try (var active = vault.open(SANDBOX, "alpha", current)) {
                    vault.apply(SANDBOX, "alpha", current, CLEAR, null);
                    assertEquals(0, vault.revision(SANDBOX, "alpha"));
                    assertThrows(IOException.class, active::testConnection);
                }
                assertEquals(0, requests.get());
                other.testConnection();
                assertEquals(1, requests.get());
            }
        }
    }

    @Test void duplicateAcrossSitesIsRejectedBeforeClientCreationEvenIfTheAliasDiffers() throws IOException {
        for (var source : List.of(PRODUCTION, SANDBOX)) {
            var target = source == SANDBOX ? PRODUCTION : SANDBOX;
            var opened = new AtomicInteger();
            try (var vault = new ZenodoCredentials((site, value) -> {
                opened.incrementAndGet();
                return ZenodoCredentialFixture.create(site, value, () -> 200);
            })) {
                vault.apply(source, "original", 0, SAVE, new char[]{'x', '7'});
                long original = vault.revision(source, "original");
                vault.apply(target, "local", 0, SAVE, new char[]{'x', '8'});
                long current = vault.revision(target, "local");
                for (var action : List.of(SAVE, TEST)) {
                    for (String alias : List.of("original", "local")) {
                        char[] duplicate = {'x', '7'};
                        long expected = vault.revision(target, alias);
                        var error = assertThrows(IOException.class,
                                () -> vault.apply(target, alias, expected, action, duplicate));
                        assertEquals("沙盒和正式站须使用不同的令牌。请核对站点，未发送或保存。", error.getMessage());
                        assertNull(error.getCause());
                        assertCleared(duplicate);
                    }
                }
                assertEquals(0, opened.get());
                assertEquals(original, vault.revision(source, "original"));
                assertEquals(0, vault.revision(target, "original"));
                assertEquals(current, vault.revision(target, "local"));
                try (var unchanged = vault.open(target, "local", current)) { unchanged.testConnection(); }
            }
        }
    }

    @Test void siteCheckFollowsRotationAndOnlyForgetsTheLastClearedCopy() throws IOException {
        try (var vault = new ZenodoCredentials((site, value) ->
                ZenodoCredentialFixture.create(site, value, () -> 200))) {
            vault.apply(SANDBOX, "a", 0, SAVE, new char[]{'a', '3'});
            long before = vault.revision(SANDBOX, "a");
            vault.apply(SANDBOX, "a", before, TEST, new char[]{'a', '3'});
            long refreshed = vault.revision(SANDBOX, "a");
            assertNotEquals(before, refreshed);
            vault.apply(SANDBOX, "b", 0, SAVE, new char[]{'a', '3'});
            vault.apply(SANDBOX, "a", refreshed, SAVE, new char[]{'a', '4'});
            assertThrows(IOException.class, () -> vault.apply(PRODUCTION, "c", 0, SAVE, new char[]{'a', '3'}));
            vault.apply(SANDBOX, "b", vault.revision(SANDBOX, "b"), CLEAR, null);
            vault.apply(PRODUCTION, "c", 0, TEST, new char[]{'a', '3'});
            long current = vault.revision(PRODUCTION, "c");
            assertTrue(current > 0);
            assertThrows(IOException.class, () -> vault.apply(PRODUCTION, "c", current, TEST, new char[]{'a', '4'}));
            assertEquals(current, vault.revision(PRODUCTION, "c"));
        }
    }

    @Test void pendingProbeReservesOnlyItsTokenUntilTheConnectionResultIsKnown() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var vault = new ZenodoCredentials((site, value) -> ZenodoCredentialFixture.create(site, value, () -> {
            started.countDown();
            try {
                return release.await(10, TimeUnit.SECONDS) ? 200 : 500;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return 500;
            }
        })); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            char[] input = {'g', '3'};
            var pending = workers.submit(() -> vault.apply(SANDBOX, "a", 0, TEST, input));
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS));
                char[] duplicate = {'g', '3'};
                assertThrows(IOException.class, () -> vault.apply(PRODUCTION, "b", 0, SAVE, duplicate));
                assertCleared(duplicate);
                vault.apply(PRODUCTION, "b", 0, SAVE, new char[]{'g', '4'});
                assertTrue(vault.revision(PRODUCTION, "b") > 0);
            } finally {
                release.countDown();
            }
            assertTrue(pending.get(10, TimeUnit.SECONDS).contains("草稿列表可读"));
            assertCleared(input);
            assertTrue(vault.revision(SANDBOX, "a") > 0);
        }
    }

    @Test void onlyExplicitProbeUsesTheNetworkAndFailureDoesNotReplaceAnExistingSecret() throws IOException {
        var status = new AtomicInteger(200);
        var probes = new AtomicInteger();
        try (var vault = new ZenodoCredentials((site, value) -> ZenodoCredentialFixture.create(site, value, () -> {
            probes.incrementAndGet();
            return status.get();
        }))) {
            char[] test = {'t', '1'};
            String message = vault.apply(SANDBOX, "sample", 0, TEST, test);
            assertTrue(message.contains("草稿列表可读") && message.contains("尚未核实"));
            assertCleared(test);
            long revision = vault.revision(SANDBOX, "sample");
            status.set(401);
            char[] replacement = {'t', '2'};
            var denied = assertThrows(IOException.class,
                    () -> vault.apply(SANDBOX, "sample", revision, TEST, replacement));
            assertCleared(replacement);
            assertNull(denied.getCause());
            assertFalse(denied.getMessage().contains("sample"));
            assertEquals(revision, vault.revision(SANDBOX, "sample"));
            vault.apply(PRODUCTION, "sample", 0, SAVE, new char[]{'t', '2'});
            assertEquals(2, probes.get());
            char[] cancelled = {'x'};
            vault.apply(SANDBOX, "sample", revision, CANCEL, cancelled);
            assertCleared(cancelled);
            for (char[] invalid : new char[][]{new char[0], {'t', ' '}, {'\n'}, {'\u00e9'}, new char[4097]}) {
                assertThrows(IOException.class, () -> vault.apply(SANDBOX, "sample", revision, TEST, invalid));
                assertCleared(invalid);
            }
            char[] stale = {'t', '3'};
            assertThrows(IOException.class, () -> vault.apply(SANDBOX, "sample", 0, TEST, stale));
            assertCleared(stale);
            assertThrows(IOException.class, () -> vault.apply(SANDBOX, "sample", 0, CLEAR, null));
            assertEquals(revision, vault.revision(SANDBOX, "sample"));
            assertEquals(2, probes.get());
        }
    }

    @Test void closingASessionRevokesLiveClientsAndCannotBeUndoneByALateProbe() throws Exception {
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var vault = new ZenodoCredentials((site, value) -> ZenodoCredentialFixture.create(site, value, () -> {
            started.countDown();
            try {
                return resume.await(10, TimeUnit.SECONDS) ? 200 : 500;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return 500;
            }
        }));
        vault.apply(SANDBOX, "local", 0, SAVE, new char[]{'m'});
        long before = vault.revision(SANDBOX, "local");
        var error = new AtomicReference<IOException>();
        char[] pending = {'n'};
        try (var client = vault.open(SANDBOX, "local", before)) {
            var worker = Thread.ofVirtual().start(() -> {
                try {
                    vault.apply(SANDBOX, "local", before, TEST, pending);
                } catch (IOException expected) {
                    error.set(expected);
                }
            });
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS));
                vault.close();
            } finally {
                resume.countDown();
            }
            worker.join(10_000);
            assertFalse(worker.isAlive());
            assertNotNull(error.get());
            assertCleared(pending);
            assertThrows(IOException.class, client::testConnection);
            assertThrows(IOException.class, () -> vault.open(SANDBOX, "local", before));
        } finally {
            vault.close();
        }
        try (var fresh = new ZenodoCredentials()) {
            assertEquals(0, fresh.revision(SANDBOX, "local"));
        }
    }

    @Test void inputIsMaskedAndCannotFallBackToAnOrdinaryEditor() throws Exception {
        try (var vault = new ZenodoCredentials()) {
            for (String invalid : new String[]{"", " sample", "a/b", "a@example.invalid", "sk-invalid"}) {
                assertThrows(IOException.class, () -> vault.revision(SANDBOX, invalid));
            }
            EventQueue.invokeAndWait(() -> {
                var field = ZenodoCredentialDialog.input();
                assertTrue(field.echoCharIsSet());
                assertFalse(field.getDragEnabled());
                assertEquals(0, field.getDocument().getLength());
                var prompt = ZenodoCredentialDialog.prompt(field, SANDBOX, "local", false);
                field.setText("mock");
                assertTrue(field.getAccessibleContext().getAccessibleText()
                        .getAtIndex(AccessibleText.CHARACTER, 0).equals(String.valueOf(field.getEchoChar())));
                field.postActionEvent();
                assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
                assertFalse(((JButton) prompt.getOptions()[2]).isEnabled());
                ((JButton) prompt.getOptions()[0]).doClick(0);
                assertSame(SAVE, prompt.getValue());
                field.setText("");
                assertThrows(IOException.class, () -> vault.manage(SANDBOX, "local"));
            });
            assertEquals(0, vault.revision(SANDBOX, "local"));
        }
    }

    @Test void destinationAndOperationAreExplicitEvenWhenASecretIsAlreadySet() throws Exception {
        EventQueue.invokeAndWait(() -> {
            var actions = new ZenodoCredentialDialog.Choice[]{SAVE, TEST, CLEAR, CANCEL};
            for (int i = 0; i < actions.length; i++) {
                var field = ZenodoCredentialDialog.input();
                var pane = ZenodoCredentialDialog.prompt(field, PRODUCTION, "local", true);
                String heading = (String) ((Object[]) pane.getMessage())[0];
                assertTrue(heading.contains("正式站") && heading.contains("local") && !heading.contains("sandbox"));
                assertEquals(0, field.getDocument().getLength());
                ((JButton) pane.getOptions()[i]).doClick(0);
                assertSame(actions[i], pane.getValue());
            }
        });
    }
}
