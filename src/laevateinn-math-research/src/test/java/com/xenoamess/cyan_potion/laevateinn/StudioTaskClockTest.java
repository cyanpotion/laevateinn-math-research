package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StudioTaskClockTest {
    @Test void distinguishesTotalRuntimeFromProviderSilenceAcrossLanguagesAndRounds() {
        var clock = new StudioTaskClock();
        var language = new StudioLanguage();
        long second = 1_000_000_000L;
        assertEquals("", clock.show(language, second));
        clock.start(2 * second);
        clock.event(63 * second);
        assertEquals("本轮 1:06  ·  距上次更新 0:05", clock.show(language, 68 * second));
        language.texts().setLanguage("en");
        assertEquals("Elapsed 1:01:02  ·  Last update 1:00:01 ago", clock.show(language, 3664 * second));
        clock.start(4000 * second);
        assertEquals("Elapsed 0:00  ·  Last update 0:00 ago", clock.show(language, 4000 * second));
    }
}
