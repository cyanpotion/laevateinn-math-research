package com.xenoamess.cyan_potion.laevateinn.submission;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assumptions.abort;

/** Test-only bridge to the private, loopback-only headless launch mode. */
public final class LoopbackPortal {
    private LoopbackPortal() {}

    public static PortalBrowser open(Path home, URI destination) throws IOException {
        Path executable;
        String override = System.getProperty("laevateinn.test.browser");
        try {
            executable = override == null ? PortalBrowser.executable() : Path.of(override);
        } catch (IOException unavailable) {
            return abort("回环投稿测试需要 Chrome 或 Edge。");
        }
        return PortalBrowser.open(home, destination, executable, true);
    }
}
