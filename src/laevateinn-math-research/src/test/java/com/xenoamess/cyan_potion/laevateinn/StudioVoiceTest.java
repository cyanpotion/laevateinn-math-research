package com.xenoamess.cyan_potion.laevateinn;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class StudioVoiceTest {
    @Test void voiceIsOptInAndConfigurationSurvivesRestart(@TempDir Path profile) throws Exception {
        try (var voice = new StudioVoice(profile)) {
            assertFalse(voice.enabled());
            assertFalse(voice.installing());
        }
        assertFalse(Files.exists(KokoroPack.home(profile)));
        var saved = new StudioVoice.Options(true, 48, 106, false, true);
        String config = "# Optional speech\n" + saved.settings();
        assertEquals(saved, StudioVoice.Options.parse(config));
        assertThrows(IllegalArgumentException.class, () -> StudioVoice.Options.parse(config + "volume=70"));
        assertThrows(IllegalArgumentException.class, () -> StudioVoice.Options.parse(config.replace("106", "0")));
        assertThrows(IllegalArgumentException.class, () -> StudioVoice.Options.parse(config.replace("true", "yes")));
        com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.write(profile,
                "studio", "voice.txt", config.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(saved, StudioVoice.Options.read(profile));
    }

    @Test void skipMathLinksAndCode() {
        assertEquals(List.of("可以。", "Read this.", "然后继续！"), StudioVoice.phrases(
                "可以。 $a+b$ \\(x\\) $$sum$$ \\[abc\\] Read this. `rm -r` ```tex\nabc\n``` [12] https://example.com/ 然后继续！"));
        assertTrue(StudioVoice.phrases("```\nunfinished").isEmpty());
        assertEquals(List.of("Pi is 3.14.", "Next!"), StudioVoice.phrases("Pi is 3.14. Next!"));
        String longText = "𠀀".repeat(200);
        var split = StudioVoice.phrases(longText);
        assertTrue(split.size() > 1);
        assertEquals(longText, String.join("", split));
    }

    @Test void localWorkerWhenPackProvided() throws Exception {
        String pack = System.getProperty("laevateinn.voice.testPack");
        if (pack == null) return;
        var prefs = new StudioVoice.Options(true, 70, 100, true, true);
        try (var voice = new StudioVoice(Path.of(pack), prefs)) {
            voice.start();
            for (String text : List.of("每棵树，都恰好有两片叶子吗？", "Can we try a different proof?")) {
                byte[] pcm = voice.synthesize(text, prefs);
                assertTrue(pcm.length > 24000);
                assertFalse(java.util.Arrays.equals(new byte[pcm.length], pcm));
                assertEquals(0, pcm.length % 2);
            }
        }
    }

    @Test void refuseChangedRuntime(@TempDir Path tmp) throws Exception {
        Path fake = Files.writeString(tmp.resolve(KokoroPack.JVM), "changed");
        assertThrows(IOException.class, () -> KokoroPack.verify(tmp));
        assertEquals("changed", Files.readString(fake));
    }
}
