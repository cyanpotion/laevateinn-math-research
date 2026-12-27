package com.xenoamess.cyan_potion.laevateinn.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.function.Executable;

import java.io.IOException;
import java.util.Arrays;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class WindowsUserProtectionTest {
    private final byte[] sample = "synthetic-login\0合成样本".getBytes(UTF_8);
    private final byte[] entropy = "synthetic-profile".getBytes(UTF_8);

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void roundTripPreservesCallerBuffers() throws IOException {
        byte[] original = sample.clone();
        byte[] binding = entropy.clone();
        byte[] protectedBytes = WindowsUserProtection.protect(sample, entropy);
        assertFalse(Arrays.equals(original, protectedBytes));
        byte[] stored = protectedBytes.clone();
        assertArrayEquals(original, WindowsUserProtection.unprotect(protectedBytes, entropy));
        assertArrayEquals(original, sample);
        assertArrayEquals(binding, entropy);
        assertArrayEquals(stored, protectedBytes);
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void wrongEntropyAndDamagedRecordsFailWithoutExposingDetails() throws IOException {
        byte[] protectedBytes = WindowsUserProtection.protect(sample, entropy);
        byte[] wrong = entropy.clone();
        wrong[0] ^= 1;
        rejected(() -> WindowsUserProtection.unprotect(protectedBytes, wrong));
        rejected(() -> WindowsUserProtection.unprotect(Arrays.copyOf(protectedBytes, 8), entropy));
        protectedBytes[0] ^= 1;
        rejected(() -> WindowsUserProtection.unprotect(protectedBytes, entropy));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void acceptsBoundaries() throws IOException {
        byte[] largest = new byte[1024 * 1024];
        byte[] binding = new byte[64 * 1024];
        largest[largest.length - 1] = -1;
        var stored = WindowsUserProtection.protect(largest, binding);
        assertArrayEquals(largest, WindowsUserProtection.unprotect(stored, binding));
        byte[] single = {0};
        assertArrayEquals(single, WindowsUserProtection.unprotect(WindowsUserProtection.protect(single, single), single));
    }

    @Test
    void rejectsInvalidSizesBeforeCallingNativeCode() {
        for (byte[] invalid : new byte[][]{null, new byte[0], new byte[64 * 1024 + 1]}) {
            rejected(() -> WindowsUserProtection.protect(sample, invalid));
            rejected(() -> WindowsUserProtection.unprotect(sample, invalid));
        }
        for (byte[] invalid : new byte[][]{null, new byte[0]}) {
            rejected(() -> WindowsUserProtection.protect(invalid, entropy));
            rejected(() -> WindowsUserProtection.unprotect(invalid, entropy));
        }
        rejected(() -> WindowsUserProtection.protect(new byte[1024 * 1024 + 1], entropy));
        rejected(() -> WindowsUserProtection.unprotect(new byte[1088 * 1024 + 1], entropy));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void unsupportedPlatformRefusesPlaintextFallback() {
        rejected(() -> WindowsUserProtection.protect(sample, entropy));
        rejected(() -> WindowsUserProtection.unprotect(sample, entropy));
    }

    private static void rejected(Executable action) {
        var failure = assertThrows(IOException.class, action);
        assertEquals("Windows 当前用户无法保护或读取登录数据。", failure.getMessage());
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
    }
}
