package com.xenoamess.cyan_potion.laevateinn.network;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class NetworkProxyTest {
    private static final URI EXTERNAL = URI.create("https://target.example.invalid/path");
    private static final Proxy SAMPLE = new Proxy(Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved("proxy.example.invalid", 4321));
    @TempDir Path home;

    private static final class SystemRoute extends ProxySelector {
        int calls, failures;
        List<Proxy> result = List.of(SAMPLE);
        @Override public List<Proxy> select(URI uri) {
            calls++;
            return result;
        }
        @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {
            failures++;
        }
    }

    private Path file() {
        return home.resolve("network/proxy.tsv");
    }

    @Test void systemAndDirectRoutesStayLocalToTheSelectedProfile() throws Exception {
        ProxySelector original = ProxySelector.getDefault();
        var delegate = new SystemRoute();
        var selected = new NetworkProxy(home, delegate);
        assertFalse(selected.damaged());
        assertEquals("系统", selected.setting());
        assertEquals(List.of(SAMPLE), selected.select(EXTERNAL));
        selected.connectFailed(EXTERNAL, SAMPLE.address(), new IOException());
        assertEquals(1, delegate.failures);
        assertFalse(Files.exists(file().getParent()));
        selected.save("直连");
        assertEquals(List.of(Proxy.NO_PROXY), selected.select(EXTERNAL));
        selected.connectFailed(EXTERNAL, SAMPLE.address(), new IOException());
        assertEquals(1, delegate.calls);
        assertEquals(1, delegate.failures);
        assertEquals("直连", new NetworkProxy(home).setting());
        var other = new NetworkProxy(home.resolve("other"));
        assertEquals("系统", other.setting());
        assertFalse(Files.exists(home.resolve("other")));
        selected.save("系统");
        assertEquals(List.of(SAMPLE), selected.select(EXTERNAL));
        assertEquals(2, delegate.calls);
        assertSame(original, ProxySelector.getDefault());
    }

    @Test void onlyOneCredentialFreeHttpProxyIsReturnedWithoutResolvingHostnames() throws Exception {
        var delegate = new SystemRoute();
        var policy = new NetworkProxy(home, delegate);
        for (String[] row : List.of(
                new String[]{"127.0.0.1:10808", "127.0.0.1:10808", "127.0.0.1", "10808"},
                new String[]{"HTTP://Relay-2.Example.Invalid:8888", "relay-2.example.invalid:8888",
                        "relay-2.example.invalid", "8888"},
                new String[]{"relay:1", "relay:1", "relay", "1"},
                new String[]{"[::1]:65535", "[::1]:65535", "::1", "65535"},
                new String[]{"http://[2001:0DB8:0:0:0:0:0:2]:443", "[2001:db8::2]:443", "2001:db8::2", "443"})) {
            policy.save(row[0]);
            assertEquals(row[1], policy.setting());
            assertEquals(row[1], new NetworkProxy(home).setting());
            List<Proxy> selected = policy.select(EXTERNAL);
            assertEquals(1, selected.size());
            var proxy = selected.getFirst();
            assertEquals(Proxy.Type.HTTP, proxy.type());
            var socket = (InetSocketAddress) proxy.address();
            assertTrue(socket.isUnresolved());
            assertEquals(row[2], socket.getHostString());
            assertEquals(Integer.parseInt(row[3]), socket.getPort());
            assertFalse(policy.toString().contains(row[2]));
            policy.connectFailed(EXTERNAL, socket, new IOException());
            assertEquals(selected, policy.select(EXTERNAL));
        }
        assertEquals(0, delegate.calls);
        assertEquals(0, delegate.failures);
    }

    @Test void ambiguousOrSecretInputNeverReachesTheFileOrErrorText() throws Exception {
        var proxy = new NetworkProxy(home);
        proxy.save("127.0.0.1:10808");
        byte[] previous = Files.readAllBytes(file());
        for (String bad : List.of("", " ", "https://proxy:8080", "socks5://proxy:8080", "http://login:secret@host:80",
                "user@host:1", "host:80/", "host:80?secret", "host:80#secret", "host:80\n", "\thost:80",
                "host:80:80", "host", "host:-1", "host:+1", "host:0001", "host:65536", "host:0", ":123",
                "a..b:8", "name.123:80", "_host:80", "a-:80", "-b:80", "x".repeat(64) + ":80", "host%40relay:80",
                "1.2.3.999:80", "0127.0.0.1:80", "127.1:80", "2130706433:80", "0x7f.0.0.1:80", "0x7f000001:80",
                "2001:db8::1:80", "[::1%25zone]:8080", "[::x]:80", "[1:2:3]:80", "[127.0.0.1]:80", "例子:80")) {
            var error = assertThrows(IOException.class, () -> proxy.save(bad));
            assertNull(error.getCause());
            assertFalse(error.getMessage().contains("secret"));
        }
        assertThrows(IOException.class, () -> proxy.save(null));
        assertArrayEquals(previous, Files.readAllBytes(file()));
        assertEquals("127.0.0.1:10808", proxy.setting());
    }

    @Test void localCallbacksAlwaysBypassProxiesButLookalikeNamesNeverDo() throws Exception {
        var delegate = new SystemRoute();
        var proxy = new NetworkProxy(home, delegate);
        for (String name : List.of("LOCALHOST", "localhost.", "127.0.0.1", "127.20.30.40", "[::1]",
                "[0:0:0:0:0:0:0:1]", "[::ffff:127.0.0.1]")) {
            URI target = URI.create("http://" + name + ":8192/callback");
            assertEquals(List.of(Proxy.NO_PROXY), proxy.select(target), name);
            proxy.connectFailed(target, SAMPLE.address(), new IOException());
        }
        assertEquals(0, delegate.calls);
        assertEquals(0, delegate.failures);
        for (String name : List.of("localhost.example.invalid", "127.0.0.1.example.invalid", "[2001:db8::1]")) {
            assertEquals(List.of(SAMPLE), proxy.select(URI.create("http://" + name)));
        }
        proxy.save("127.0.0.1:10808");
        assertEquals(List.of(Proxy.NO_PROXY), proxy.select(URI.create("http://[::1]:88/callback")));
        assertThrows(IllegalArgumentException.class, () -> proxy.select(null));
    }

    @Test void damagedFilesBlockExternalTrafficUntilExplicitRepairAndLinkedFilesRemainIntact() throws Exception {
        var initial = new NetworkProxy(home);
        initial.save("private-proxy:7890");
        var current = Files.readString(file());
        for (String damage : List.of("", current.replace("private-proxy", "other"), current.repeat(2),
                "http://user:secret@evil:1", "x".repeat(65536))) {
            Files.writeString(file(), damage);
            var proxy = new NetworkProxy(home);
            assertTrue(proxy.damaged());
            assertEquals("系统", proxy.setting());
            var blocked = assertThrows(IllegalStateException.class, () -> proxy.select(EXTERNAL));
            assertFalse(blocked.getMessage().contains("secret"));
            assertEquals(List.of(Proxy.NO_PROXY), proxy.select(URI.create("http://localhost:9876")));
            assertEquals(damage, Files.readString(file()));
            proxy.save("直连");
            assertFalse(proxy.damaged());
            assertEquals(List.of(Proxy.NO_PROXY), proxy.select(EXTERNAL));
            assertEquals("直连", new NetworkProxy(home).setting());
        }
        Path keep = Files.createLink(home.resolve("shared"), file());
        var linked = new NetworkProxy(home);
        assertTrue(linked.damaged());
        byte[] before = Files.readAllBytes(keep);
        assertThrows(IOException.class, () -> linked.save("系统"));
        assertThrows(IllegalStateException.class, () -> linked.select(EXTERNAL));
        assertArrayEquals(before, Files.readAllBytes(keep));
    }

    @Test void staleEditsCannotOverwriteRepairsOrAnInterveningChangeBackToTheSameValue() throws Exception {
        var first = new NetworkProxy(home);
        first.save("直连");
        var old = new NetworkProxy(home);
        first.save("系统");
        first.save("直连");
        assertThrows(IOException.class, () -> old.save("relay:7777"));
        assertEquals("直连", new NetworkProxy(home).setting());
        Files.writeString(file(), "broken");
        var repair = new NetworkProxy(home);
        var staleRepair = new NetworkProxy(home);
        repair.save("relay:7777");
        assertThrows(IOException.class, () -> staleRepair.save("直连"));
        assertFalse(staleRepair.damaged());
        assertEquals("relay:7777", staleRepair.setting());
        assertEquals("relay:7777", new NetworkProxy(home).setting());
    }

    @Test void simultaneousFirstEditsHaveOneWinner() throws Exception {
        var first = new NetworkProxy(home);
        var second = new NetworkProxy(home);
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var writers = List.of(first, second).stream().map(proxy -> pool.submit(() -> {
                gate.await();
                try {
                    proxy.save(proxy == first ? "直连" : "relay:1234");
                    return true;
                } catch (IOException conflict) {
                    return false;
                }
            })).toList();
            gate.countDown();
            assertNotEquals(writers.getFirst().get(10, TimeUnit.SECONDS), writers.getLast().get(10, TimeUnit.SECONDS));
            assertEquals(first.setting(), second.setting());
            assertEquals(first.setting(), new NetworkProxy(home).setting());
        }
    }

    @Test void losingAnExistingFileWhileEditingNeverEnablesAnImplicitSystemFallback() throws Exception {
        var delegate = new SystemRoute();
        var proxy = new NetworkProxy(home.resolve("."), delegate);
        proxy.save("127.0.0.1:8080");
        Files.move(file(), home.resolve("moved"));
        assertThrows(IOException.class, () -> proxy.save("直连"));
        assertTrue(proxy.damaged());
        assertThrows(IllegalStateException.class, () -> proxy.select(EXTERNAL));
        assertEquals(0, delegate.calls);
        proxy.save("系统");
        assertEquals(List.of(SAMPLE), proxy.select(EXTERNAL));
    }

    @Test void unusableSystemProxyCannotBypassTheRouteOrPreventAnExplicitDirectChoice() throws Exception {
        var system = new SystemRoute();
        var proxy = new NetworkProxy(home, system);
        for (var address : List.of(InetSocketAddress.createUnresolved("proxy.example.invalid", 0),
                InetSocketAddress.createUnresolved("", 8080), InetSocketAddress.createUnresolved("  ", 8080))) {
            system.result = List.of(new Proxy(Proxy.Type.HTTP, address), Proxy.NO_PROXY);
            assertThrows(IllegalStateException.class, () -> proxy.select(EXTERNAL));
            assertEquals(List.of(Proxy.NO_PROXY), proxy.select(URI.create("http://[::1]/callback")));
        }
        proxy.save("直连");
        assertEquals(List.of(Proxy.NO_PROXY), proxy.select(EXTERNAL));
        assertEquals(List.of(Proxy.NO_PROXY), new NetworkProxy(home, system).select(EXTERNAL));
        assertEquals(3, system.calls);
    }

    @Test void unsupportedSystemRoutesDoNotFallBackToADirectConnection() {
        var system = new SystemRoute();
        var proxy = new NetworkProxy(home, system);
        system.result = List.of(new Proxy(Proxy.Type.SOCKS, SAMPLE.address()), Proxy.NO_PROXY);
        assertThrows(IllegalStateException.class, () -> proxy.select(EXTERNAL));
        system.result = List.of();
        assertThrows(IllegalStateException.class, () -> proxy.select(EXTERNAL));
        system.result = null;
        assertThrows(IllegalStateException.class, () -> proxy.select(EXTERNAL));
        assertThrows(IllegalStateException.class, () -> new NetworkProxy(home, null).select(EXTERNAL));
    }

    @Test void httpClientUsesTheNewLocalProxyForAnHttpsConnectTunnel() throws Exception {
        var policy = new NetworkProxy(home);
        try (var server = new ServerSocket(0, 4, InetAddress.ofLiteral("127.0.0.1"));
             var client = HttpClient.newBuilder().proxy(policy).connectTimeout(Duration.ofSeconds(3)).build();
             var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setSoTimeout(5000);
            policy.save("127.0.0.1:" + server.getLocalPort());
            var request = worker.submit(() -> {
                try (var connection = server.accept()) {
                    connection.setSoTimeout(5000);
                    var in = new BufferedReader(new InputStreamReader(connection.getInputStream(), US_ASCII));
                    String line = in.readLine();
                    while (!in.readLine().isEmpty()) { }
                    connection.getOutputStream().write(
                            "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(US_ASCII));
                    return line;
                }
            });
            var probe = HttpRequest.newBuilder(EXTERNAL).timeout(Duration.ofSeconds(5)).build();
            assertThrows(IOException.class, () -> client.send(probe, HttpResponse.BodyHandlers.discarding()));
            assertEquals("CONNECT target.example.invalid:443 HTTP/1.1", request.get(10, TimeUnit.SECONDS));
        }
    }
}
