package com.xenoamess.cyan_potion.laevateinn.codex;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Map;

/** Immutable route for one native process. Never copy proxy environment variables from the host. */
public final class CodexNetwork {
    public static final CodexNetwork SYSTEM = new CodexNetwork(true, null);
    static final CodexNetwork DIRECT = new CodexNetwork(false, null);
    private static final String LOOPBACK = "localhost,localhost.,127.0.0.1,127.0.0.0/8,::1";

    final boolean system;
    private final String tunnel;

    private CodexNetwork(boolean system, String tunnel) {
        this.system = system;
        this.tunnel = tunnel;
    }

    public static CodexNetwork snapshot(NetworkProxy network) throws IOException {
        synchronized (network) {
            if (network.damaged()) throw new IOException("请先修复本档案的网络设置。");
            return parse(network.setting());
        }
    }

    static CodexNetwork parse(String setting) throws IOException {
        if ("系统".equals(setting)) return SYSTEM;
        if ("直连".equals(setting)) return DIRECT;
        // Only a normalized, credential-free authority is suitable for the HTTPS tunnel.
        try {
            var proxy = new URI("http://" + setting).parseServerAuthority();
            if (proxy.getHost() != null && proxy.getRawUserInfo() == null && proxy.getPort() > 0
                    && proxy.getPort() <= 65535 && !setting.contains("%")
                    && (proxy.getHost() + ":" + proxy.getPort()).equals(setting)) {
                return new CodexNetwork(false, proxy.toASCIIString());
            }
        } catch (URISyntaxException ignored) {
            // URI diagnostics may repeat the private address.
        }
        throw new IOException("请先检查本档案的 HTTP 代理地址。");
    }

    void configure(Map<String, String> isolated) {
        isolated.put("NO_PROXY", this == DIRECT ? "*,0.0.0.0/0,::/0" : LOOPBACK);
        if (tunnel != null) isolated.put("HTTPS_PROXY", tunnel);
    }
}
