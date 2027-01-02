package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class RealtimeAccountTest {
    @Test void voiceNeverFallsBackToLoginOrOtherApiKeys() {
        assertNull(RealtimeAccount.fromEnvironment(name ->
                name.equals("LAEVATEINN_REALTIME_API_KEY") ? null : "sk-unauthorized"));
        try (var approval = RealtimeAccount.fromEnvironment(name -> {
            assertEquals("LAEVATEINN_REALTIME_API_KEY", name);
            return "sk-placeholder";
        })) {
            assertTrue(approval.current());
            assertEquals("gpt-5.4", approval.model());
            assertFalse(approval.toString().contains("placeholder"));
        }
        assertNull(RealtimeAccount.capture(null));
        for (String invalid : new String[]{"", " ", "sk-", "eyJ.mock.login", "sk-with space", "sk-control\n", "sk-密钥"})
            assertNull(RealtimeAccount.capture(invalid));
    }

    @Test void cancelledOrUsedCredentialCannotStartAnotherSession(@TempDir Path root) throws Exception {
        var value = "sk-ephemeral".toCharArray();
        var approval = RealtimeAccount.captureChars(value);
        Arrays.fill(value, '\0');
        assertTrue(approval.current());
        var error = assertThrows(IOException.class, () -> approval.open(root.resolve("missing"), root,
                CodexNetwork.SYSTEM, false, () -> false));
        assertFalse(error.toString().contains("ephemeral"));
        assertFalse(approval.current());
        approval.close();
        assertThrows(IOException.class, () -> approval.open(root.resolve("missing"), root,
                CodexNetwork.SYSTEM, false, () -> true));
        assertFalse(Files.exists(root.resolve("realtime")));
    }

    @Test void unavailableExecutableAlsoConsumesTheOneTimeKey(@TempDir Path root) {
        var approval = RealtimeAccount.capture("sk-placeholder");
        var error = assertThrows(IOException.class, () -> approval.open(root.resolve("missing"), root,
                CodexNetwork.SYSTEM, false, () -> true));
        assertFalse(error.toString().contains("placeholder"));
        assertFalse(approval.current());
        assertFalse(Files.exists(root.resolve("realtime")));
    }
}
