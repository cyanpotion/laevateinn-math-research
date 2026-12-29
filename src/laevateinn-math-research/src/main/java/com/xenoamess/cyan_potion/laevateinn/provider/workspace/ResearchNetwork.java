package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;

import java.io.IOException;
import java.util.List;

/** The two HTTP variables understood by curl and Git. Never copy the parent environment. */
final class ResearchNetwork {
    private ResearchNetwork() { }

    static List<String> environment(NetworkProxy proxy) throws IOException {
        synchronized (proxy) {
            if (proxy.damaged()) throw new IOException("代理设置不可用，请先核对网络设置。");
            String route = proxy.setting();
            return switch (route) {
                case "系统", "直连" -> List.of();
                default -> List.of("http_proxy=http://" + route, "https_proxy=http://" + route);
            };
        }
    }
}
