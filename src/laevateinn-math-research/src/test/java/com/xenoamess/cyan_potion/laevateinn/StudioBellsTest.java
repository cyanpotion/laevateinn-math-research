package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.sampled.AudioSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class StudioBellsTest {
    private static final LocalDateTime SIX = LocalDateTime.of(2026, 12, 27, 18, 0);
    @TempDir Path profile;

    @Test void onlyWhenTheRoomIsAudibleAndAlreadyOpenAtSix() {
        var clock = new StudioBells();
        assertFalse(clock.crossing(SIX, true));
        assertFalse(clock.crossing(SIX.minusSeconds(5), true));
        assertFalse(clock.crossing(SIX.plusNanos(1_000_000), true));
        assertFalse(clock.crossing(SIX.minusSeconds(1), false));
        assertFalse(clock.crossing(SIX, true));
        assertFalse(clock.crossing(SIX.minusSeconds(1), true));
        assertFalse(clock.crossing(SIX, false));
        assertFalse(clock.crossing(SIX.plusSeconds(1), true));
        assertFalse(clock.crossing(SIX.plusDays(1).minusNanos(1), true));
        assertTrue(clock.crossing(SIX.plusDays(1), true));
        assertFalse(clock.crossing(SIX.plusDays(1).plusNanos(1), true));
    }

    @Test void losingFocusAtSixDoesNotClaimTheBellOrCatchUpOnReturn() throws Exception {
        // Exercise eligibility without running the audio loop.
        try (var room = new ResearchSession(profile.resolve("game"), profile.resolve("player"), true)) {
            var clock = new StudioBells();
            room.audioVisible(true, true);
            assertTrue(room.hearTower(SIX.minusSeconds(1)));
            assertFalse(clock.crossing(SIX.minusSeconds(1), room.hearTower(SIX.minusSeconds(1))));
            room.audioVisible(true, false);
            assertFalse(room.hearTower(SIX));
            assertFalse(clock.crossing(SIX, room.hearTower(SIX)));
            room.audioVisible(true, true);
            assertTrue(room.hearTower(SIX.plusSeconds(1)));
            assertFalse(clock.crossing(SIX.plusSeconds(1), room.hearTower(SIX.plusSeconds(1))));

            room.audioVisible(false, true);
            assertFalse(room.hearTower(SIX));
            room.audioVisible(true, true);
            var tomorrow = SIX.plusDays(1);
            assertFalse(clock.crossing(tomorrow.minusSeconds(1), room.hearTower(tomorrow.minusSeconds(1))));
            assertTrue(clock.crossing(tomorrow, room.hearTower(tomorrow)));
        }
    }

    @Test void onlyOneWindowMayClaimTheDateAndUnreadableHistoryStaysIntact() throws Exception {
        var day = SIX.toLocalDate();
        try (var tasks = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts = IntStream.range(0, 8).mapToObj(i -> tasks.submit(() -> StudioBells.claim(profile, day))).toList();
            int winners = 0;
            for (var attempt : attempts) if (attempt.get()) winners++;
            assertEquals(1, winners);
        }
        assertFalse(StudioBells.claim(profile, day.minusDays(1)));
        assertTrue(StudioBells.claim(profile, day.plusDays(1)));
        var file = profile.resolve("studio/last-bells.txt");
        Files.writeString(file, "unexpected");
        assertFalse(StudioBells.claim(profile, day.plusDays(2)));
        assertEquals("unexpected", Files.readString(file));
    }

    @Test void sixSpacedAttacksThenTheLastStrikeFades() throws Exception {
        try (var input = AudioSystem.getAudioInputStream(getClass().getResource("/laevateinn/music/bells.wav"))) {
            assertEquals(32_000, (int) input.getFormat().getSampleRate());
            assertEquals(4, input.getFormat().getFrameSize());
            var data = input.readAllBytes();
            int blocks = 0;
            int lastAttack = -1000;
            // One 50 ms block per reading, ignore the reverberation after each strike.
            for (int start = 0; start + 6400 <= data.length; start += 6400) {
                int peak = 0;
                for (int i = start; i < start + 6400; i += 2) {
                    peak = Math.max(peak, Math.abs((data[i] & 255) | (data[i + 1] << 8)));
                }
                int block = start / 6400;
                if (peak > 1800 && block - lastAttack > 30) {
                    if (blocks > 0) assertTrue(block - lastAttack >= 39 && block - lastAttack <= 44);
                    lastAttack = block;
                    blocks++;
                }
                if (start > data.length - 64000) assertTrue(peak < 80);
            }
            assertEquals(6, blocks);
        }
    }
}
