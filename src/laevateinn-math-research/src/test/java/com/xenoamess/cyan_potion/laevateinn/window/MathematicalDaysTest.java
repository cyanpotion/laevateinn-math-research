package com.xenoamess.cyan_potion.laevateinn.window;

import java.awt.image.BufferedImage;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

final class MathematicalDaysTest {
    @Test void missingEngineOutputDoesNotBlockTheRoomOrHideOtherStartupFailures() {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        MathematicalDays.startOptionalAudio(() -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("Failed to open the default device.");
        });
        assertEquals(1, attempts.get());
        MathematicalDays.startOptionalAudio(attempts::incrementAndGet);
        assertEquals(2, attempts.get());
        assertThrows(IllegalArgumentException.class, () -> MathematicalDays.startOptionalAudio(() -> {
            throw new IllegalArgumentException("invalid configuration");
        }));
    }

    @Test void steamCloudUsesSeparatePlatformRootsAndRejectsAutomation(@org.junit.jupiter.api.io.TempDir Path home) {
        assertEquals(home.resolve("AppData/Local/CyanPotion/Laevateinn"),
                DesktopPaths.steamProfile(home.resolve("AppData/Local").toString(), home, true));
        assertEquals(home.resolve(".local/share/CyanPotion/Laevateinn"),
                DesktopPaths.steamProfile(null, home, false));
        var steam = MathematicalDays.Options.parse("--home", ".", "--steam-cloud");
        assertTrue(steam.steamCloud());
        assertEquals(DesktopPaths.steamProfile(), steam.profile());
        assertNotEquals(DesktopPaths.defaultProfile(), steam.profile());
        assertThrows(IllegalArgumentException.class, () ->
                MathematicalDays.Options.parse("--profile", "profiles", "--steam-cloud"));
        assertThrows(IllegalArgumentException.class, () ->
                MathematicalDays.Options.parse("--steam-cloud", "--session", "session.json"));
    }

    @Test void localLaunchRequiresNoAutomationEndpoint() {
        var options = MathematicalDays.Options.parse();
        assertFalse(options.headless());
        assertNull(options.session());
        assertEquals(Path.of(System.getProperty("user.home"), ".laevateinn"), options.profile());
        assertEquals(Path.of("src/laevateinn-math-research"), options.home());
    }

    @Test void headlessLaunchPreservesUnicodeAndRejectsAmbiguousPaths() {
        var options = MathematicalDays.Options.parse("--headless", "--profile", "测试 目录/个人 档案", "--home", "测试 目录/Lævateinn",
                "--session", "测试 目录/session.json");
        assertTrue(options.headless());
        assertEquals(Path.of("测试 目录/个人 档案"), options.profile());
        assertEquals(Path.of("测试 目录/Lævateinn"), options.home());
        assertEquals(Path.of("测试 目录/session.json"), options.session());
        assertThrows(IllegalArgumentException.class, () -> MathematicalDays.Options.parse("--headless"));
        assertThrows(IllegalArgumentException.class, () -> MathematicalDays.Options.parse("--profile", "--headless"));
        assertThrows(IllegalArgumentException.class, () -> MathematicalDays.Options.parse("--session", " "));
        assertThrows(IllegalArgumentException.class,
                () -> MathematicalDays.Options.parse("--home", "game", "--profile", "test", "--session", "dir/../test"));
        assertThrows(IllegalArgumentException.class, () -> MathematicalDays.Options.parse("--unknown"));
    }

    @Test void encodedPathsRoundTripWithoutOptingIntoAutomationImplicitly() {
        String home = "中文 æ/博士 Lævateinn [A]";
        String profile = "中文 æ/试验档案/𝑥";
        String session = "中文 æ/会话.json";
        var desktop = MathematicalDays.Options.parse("--home-base64", encoded(home),
                "--profile-base64", encoded(profile));
        assertEquals(Path.of(home), desktop.home());
        assertEquals(Path.of(profile), desktop.profile());
        assertNull(desktop.session());
        var headless = MathematicalDays.Options.parse("--headless", "--home", home, "--profile-base64",
                encoded(profile), "--session-base64", encoded(session));
        assertEquals(MathematicalDays.Options.parse("--headless", "--home", home, "--profile", profile,
                "--session", session), headless);
    }

    @Test void badBase64AndMalformedUtf8NeverBecomePaths() {
        for (String invalid : new String[]{"%", "/w==", "wyg=", encoded("  "), encoded("bad\0path")}) {
            assertThrows(IllegalArgumentException.class,
                    () -> MathematicalDays.Options.parse("--home", "game", "--profile", "profile", "--session-base64", invalid));
        }
        assertThrows(IllegalArgumentException.class,
                () -> MathematicalDays.Options.parse("--home", "game", "--profile", "profile", "--session-base64", encoded("profile")));
        assertThrows(IllegalArgumentException.class, () -> MathematicalDays.Options.parse("--home-base64"));
        assertThrows(IllegalArgumentException.class, () -> MathematicalDays.Options.parse("--headless-base64"));
    }

    private static String encoded(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test void shortcutsDoNotDispatchTextKeysOrUnrelatedChords() {
        assertEquals("ENTER", ResearchScene.shortcut(GLFW_KEY_KP_ENTER, 0));
        assertEquals("ESCAPE", ResearchScene.shortcut(GLFW_KEY_ESCAPE, 0));
        assertEquals("CTRL+V", ResearchScene.shortcut(GLFW_KEY_V, GLFW_MOD_CONTROL));
        for (int i = 1; i <= 4; i++) {
            assertEquals("ALT+" + i, ResearchScene.shortcut(GLFW_KEY_0 + i, GLFW_MOD_ALT | GLFW_MOD_NUM_LOCK));
        }
        assertNull(ResearchScene.shortcut(GLFW_KEY_1, 0));
        assertNull(ResearchScene.shortcut(GLFW_KEY_ENTER, GLFW_MOD_ALT));
        assertNull(ResearchScene.shortcut(GLFW_KEY_V, GLFW_MOD_CONTROL | GLFW_MOD_ALT));
    }

    @Test void frameUploadHonorsArgbAndCroppedImages() {
        var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        int[] colors = {0x806633ff, 0x7f11ad01, 0xc0f9f0bb, 0xff596064};
        image.setRGB(0, 0, 2, 2, colors, 0, 2);
        var pixels = IntBuffer.allocate(4);
        ResearchScene.copyArgb(image, pixels);
        int[] uploaded = new int[4];
        pixels.get(uploaded);
        assertArrayEquals(colors, uploaded);
        ResearchScene.copyArgb(image.getSubimage(1, 0, 1, 2), pixels);
        assertEquals(2, pixels.remaining());
        assertEquals(colors[1], pixels.get());
        assertEquals(colors[3], pixels.get());
    }
}
