package com.xenoamess.cyan_potion.laevateinn.network;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Per-player HTTP routing. Pass this selector to each client without changing JVM-wide defaults. */
public final class NetworkProxy extends ProxySelector {
    private static final String DIRECTORY = "network";
    private static final String FILE = "proxy.tsv";
    private static final String INVALID = "请填写「系统」「直连」或无凭据的 HTTP 代理主机和端口。";
    private static final String BLOCKED = "代理设置不可用，已阻止外部连接。请核对网络设置。";
    private static final String CHANGED = "代理设置已在其他窗口更改，请重新核对。";
    private static final String UNSAFE = "无法安全保存代理设置，请检查玩家档案。";
    private static final List<Proxy> DIRECT = List.of(Proxy.NO_PROXY);
    private static final Route SYSTEM = new Route("系统", null);
    private static final Route LOCAL = new Route("直连", Proxy.NO_PROXY);

    private record Route(String label, Proxy proxy) {
        @Override public String toString() { return "NetworkProxy.Route"; }
    }
    private record Snapshot(Route route, String fingerprint) { }

    private final Path profile;
    private final ProxySelector system;
    private volatile Snapshot state;

    /**
     * Opens a local setting without creating any files. Unreadable records block external connections.
     * @param profile local player directory
     */
    public NetworkProxy(Path profile) {
        this(profile, ProxySelector.getDefault());
    }

    NetworkProxy(Path profile, ProxySelector system) {
        this.profile = directory(profile);
        this.system = system;
        state = read();
    }

    private static Path directory(Path profile) {
        if (profile == null) return null;
        try {
            for (Path part : profile) if (part.toString().equals("..")) return null;
            return profile.toAbsolutePath().normalize();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** @return whether the stored setting must be repaired before requesting external resources */
    public synchronized boolean damaged() {
        return state.route == null;
    }

    /** @return the private editor value, or a proposed system setting for an explicitly confirmed repair */
    public synchronized String setting() {
        return damaged() ? SYSTEM.label : state.route.label;
    }

    /**
     * Atomically saves and activates a user-confirmed setting. Another window's changes must be reviewed.
     * @param value system mode, direct mode, or an HTTP proxy authority without credentials
     * @throws IOException if the input is invalid, the original changed, or storage is unsafe
     */
    public void save(String value) throws IOException {
        Snapshot expected = state;
        Route next = parse(value);
        byte[] bytes = encode(next, UUID.randomUUID().toString());
        synchronized (this) {
            if (state != expected) throw new IOException(CHANGED);
            try {
                ProfileFiles.update(profile, DIRECTORY, FILE, previous -> {
                    if (!fingerprint(previous).equals(expected.fingerprint)) throw new IOException(CHANGED);
                    return bytes;
                });
                state = new Snapshot(next, hash(bytes));
            } catch (IOException | RuntimeException failure) {
                Snapshot latest = read();
                // A disappeared setting is a conflict, not permission to bypass the previous policy.
                state = latest.fingerprint.isEmpty() && (!expected.fingerprint.isEmpty() || expected.route == null)
                        ? new Snapshot(null, "") : latest;
                throw new IOException(CHANGED.equals(failure.getMessage()) ? CHANGED : UNSAFE);
            }
        }
    }

    private Snapshot read() {
        String original = "";
        try {
            // A damaged regular file can still be replaced after explicit confirmation. Keep only
            // its digest for the compare-and-swap, never the malformed text or a parser exception.
            var stored = ProfileFiles.read(profile, DIRECTORY, FILE, 16 * 1024 * 1024);
            if (stored.isEmpty()) return new Snapshot(SYSTEM, original);
            original = fingerprint(stored);
            byte[] data = stored.get();
            if (data.length <= 512) {
                String[] fields = new String(data, UTF_8).split("\t", -1);
                if (fields.length == 4) {
                    Route parsed = parse(fields[2]);
                    String revision = UUID.fromString(fields[1]).toString();
                    if (Arrays.equals(data, encode(parsed, revision))) return new Snapshot(parsed, original);
                }
            }
        } catch (IOException | RuntimeException invalid) {
            // Keep the external route closed until an explicit, safe update succeeds.
        }
        return new Snapshot(null, original);
    }

    private static String fingerprint(Optional<byte[]> bytes) {
        return bytes.map(NetworkProxy::hash).orElse("");
    }

    private static byte[] encode(Route route, String revision) {
        String body = "v1\t" + revision + "\t" + route.label;
        return (body + "\t" + hash(body.getBytes(UTF_8)) + "\n").getBytes(UTF_8);
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
    }

    private static Route parse(String value) throws IOException {
        if (value == null || value.length() > 320 || value.chars().anyMatch(Character::isISOControl)) {
            throw new IOException(INVALID);
        }
        String entry = value.trim();
        if (SYSTEM.label.equals(entry)) return SYSTEM;
        if (LOCAL.label.equals(entry)) return LOCAL;
        if (!entry.matches("[!-~]+")) throw new IOException(INVALID);
        entry = entry.toLowerCase(Locale.ROOT);
        if (entry.startsWith("http://")) entry = entry.substring(7);
        int colon = entry.lastIndexOf(':');
        if (colon < 1 || !entry.substring(colon + 1).matches("[1-9][0-9]{0,4}")) throw new IOException(INVALID);
        int port = Integer.parseInt(entry.substring(colon + 1));
        if (port > 65535) throw new IOException(INVALID);
        String host = entry.substring(0, colon);
        try {
            if (host.matches("\\[[0-9a-f:]+\\]")) {
                var literal = Inet6Address.ofLiteral(host.substring(1, host.length() - 1));
                if (!(literal instanceof Inet6Address)) throw new IOException(INVALID);
                host = compact(literal);
            } else if (host.matches("[0-9.]+")) {
                if (!host.equals(Inet4Address.ofLiteral(host).getHostAddress())) throw new IOException(INVALID);
            } else {
                if (host.length() > 253 || host.matches("(?:0x[0-9a-f]+|[0-9]+)(?:\\.(?:0x[0-9a-f]+|[0-9]+))*")) {
                    throw new IOException(INVALID);
                }
                for (String part : host.split("\\.", -1)) {
                    if (!part.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) throw new IOException(INVALID);
                }
            }
            String label = (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
            // Native child clients must be able to consume the same canonical HTTP authority.
            URI authority = URI.create("http://" + label);
            if (authority.getHost() == null || !label.equals(authority.getHost() + ":" + authority.getPort())) {
                throw new IOException(INVALID);
            }
            return new Route(label, new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port)));
        } catch (IllegalArgumentException malformed) {
            throw new IOException(INVALID);
        }
    }

    private static String compact(InetAddress literal) {
        String[] parts = literal.getHostAddress().split(":");
        int first = -1, longest = 1;
        for (int i = 0; i < parts.length; i++) {
            int end = i;
            while (end < parts.length && parts[end].equals("0")) end++;
            if (end - i > longest) {
                first = i;
                longest = end - i;
            }
            i = Math.max(i, end - 1);
        }
        if (first < 0) return literal.getHostAddress();
        return String.join(":", Arrays.copyOfRange(parts, 0, first)) + "::"
                + String.join(":", Arrays.copyOfRange(parts, first + longest, parts.length));
    }

    private static boolean loopback(URI uri) {
        if (uri == null || uri.getHost() == null) throw new IllegalArgumentException("缺少网络请求主机。");
        String host = uri.getHost();
        if ("localhost".equalsIgnoreCase(host) || "localhost.".equalsIgnoreCase(host)) return true;
        if (!host.startsWith("[") && !host.matches("[0-9.]+")) return false;
        try {
            // Never resolve an arbitrary destination via local DNS to make a bypass decision.
            return InetAddress.ofLiteral(host).isLoopbackAddress();
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    @Override public List<Proxy> select(URI uri) {
        if (loopback(uri)) return DIRECT;
        Route route = state.route;
        if (route == null) throw new IllegalStateException(BLOCKED);
        if (route != SYSTEM) return List.of(route.proxy);
        if (system == null) throw new IllegalStateException(BLOCKED);
        try {
            List<Proxy> selected = List.copyOf(system.select(uri));
            // HttpClient would silently bypass a SOCKS proxy or empty selection.
            if (!selected.isEmpty()) {
                Proxy first = selected.getFirst();
                if (first == Proxy.NO_PROXY) return selected;
                if (first.type() == Proxy.Type.HTTP && first.address() instanceof InetSocketAddress address
                        && address.getPort() > 0 && !address.getHostString().isBlank()) return selected;
            }
        } catch (RuntimeException unavailable) {
            // A system error can include the proxy address or request URL.
        }
        throw new IllegalStateException(BLOCKED);
    }

    @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {
        if (address == null || failure == null) throw new IllegalArgumentException("缺少连接失败信息。");
        if (!loopback(uri) && state.route == SYSTEM && system != null) {
            try {
                system.connectFailed(uri, address, failure);
            } catch (RuntimeException unavailable) {
                throw new IllegalStateException(BLOCKED);
            }
        }
    }
}
