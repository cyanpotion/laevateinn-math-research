package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ResearchNetworkTest {
    @TempDir Path profile;

    @Test void snapshotOnlyExposesTheExplicitCredentialFreeProxy() throws IOException {
        var proxy = new NetworkProxy(profile);
        assertTrue(ResearchNetwork.environment(proxy).isEmpty());
        proxy.save("http://[::1]:8080");
        var snapshot = ResearchNetwork.environment(proxy);
        proxy.save("直连");
        assertEquals(List.of("http_proxy=http://[::1]:8080", "https_proxy=http://[::1]:8080"), snapshot);
        assertTrue(ResearchNetwork.environment(proxy).isEmpty());
    }

    @Test void invalidSettingsCannotTurnIntoDirectConnections() throws IOException {
        var proxy = new NetworkProxy(profile);
        proxy.save("localhost:8111");
        Files.writeString(profile.resolve("network/proxy.tsv"), "invalid");
        assertThrows(IOException.class, () -> ResearchNetwork.environment(new NetworkProxy(profile)));
    }
}
