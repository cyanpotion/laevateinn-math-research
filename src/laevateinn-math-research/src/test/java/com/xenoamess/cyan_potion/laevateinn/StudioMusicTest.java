package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Constant sample values identify the in-memory fixtures. No mixer or actual speaker is used. */
final class StudioMusicTest {
    private static final String ROOT = "/laevateinn/music/";

    @Test void repeatedFramesDoNotReloadTheTrackAndTraySilenceDiscardsEvents() throws Exception {
        var sink = new Probe();
        try (var music = sink.player()) {
            music.cue("theme");
            music.scene("study", 50);
            int first = sink.blocks(1);
            assertTrue(first > 0 && first < 2000);
            for (int i = 0; i < 500; i++) music.scene("study", 50);
            assertEquals(2000, sink.blocks(7));
            music.scene("study", 200);
            assertEquals(4000, sink.blocks(8));
            music.scene("off", 100);
            int fading = sink.blocks(1);
            assertTrue(fading > 0 && fading < 4000);
            assertEquals(0, sink.blocks(12));
            sink.awaitClose();
            music.cue("gold");
            music.scene("study", 50);
            assertEquals(2000, sink.blocks(8));
            assertEquals(List.of(ROOT + "office.ogg"), sink.opened);
        }
        sink.awaitClose();
        assertEquals(0, sink.streams.get());
    }

    @Test void towerYieldsToReadingAndCannotInterruptAMilestone() throws Exception {
        var sink = new Probe();
        try (var music = sink.player()) {
            music.scene("study", 100);
            assertEquals(4000, sink.blocks(14));
            music.tower(true, true);
            assertEquals(20_000, sink.blocks(26));
            music.tower(false, false);
            assertEquals(4000, sink.blocks(26));
            music.cue("theme");
            music.tower(true, true);
            music.tower(false, false);
            assertEquals(30_000, sink.blocks(26));
            assertEquals(List.of(ROOT + "office.ogg", ROOT + "bells.wav", ROOT + "theme.wav"), sink.opened);
        }
        sink.awaitClose();
    }

    @Test void centenaryFadesAtTheFinalDialogueAndOneFullThemeResumesTheSameStudyTrack() throws Exception {
        var sink = new Probe();
        try (var music = sink.player()) {
            music.scene("study", 50);
            assertEquals(2000, sink.blocks(8));
            var centenary = StudioMusic.StoryCue.theme();
            assertFalse(music.story(centenary));
            assertEquals(15_000, sink.blocks(14));

            music.story(StudioMusic.STORY_QUIET);
            sink.finishFade();
            assertTrue(centenary.finished());
            assertEquals(ROOT + "theme.wav", sink.closedTracks.poll());
            assertEquals(1, sink.streams.get());
            music.scene("off", 0);
            music.story(StudioMusic.STORY_QUIET);
            music.scene("study", 40);
            music.story(StudioMusic.STORY_QUIET);

            var ending = StudioMusic.StoryCue.theme();
            assertFalse(music.story(ending));
            assertEquals(12_000, sink.blocks(6));
            for (int i = 0; i < 100; i++) {
                music.scene("study", 40);
                assertFalse(music.story(ending));
            }
            assertEquals(0, sink.blocks(34));
            assertEquals(1600, sink.blocks(8));
            assertTrue(music.story(ending));
            assertTrue(ending.finished());
            assertFalse(music.story(ending));
            assertEquals(List.of(ROOT + "office.ogg", ROOT + "theme.wav", ROOT + "theme.wav"), sink.opened);
        }
        sink.awaitClose();
    }

    @Test void mutedAndSkippedStoryCuesStayConsumedUntilAnExplicitReplay() throws Exception {
        var sink = new Probe();
        try (var music = sink.player()) {
            var muted = StudioMusic.StoryCue.theme();
            assertTrue(music.story(muted));
            music.scene("study", 50);
            assertFalse(music.story(muted));
            assertEquals(2000, sink.blocks(8));
            var first = StudioMusic.StoryCue.theme();
            music.story(first);
            assertEquals(15_000, sink.blocks(14));
            music.story(null);
            assertTrue(first.finished());
            assertEquals(2000, sink.blocks(14));

            var replay = StudioMusic.StoryCue.theme();
            music.story(replay);
            assertEquals(15_000, sink.blocks(14));
            music.scene("off", 0);
            assertTrue(music.story(replay));
            sink.finishFade();
            music.scene("study", 50);
            assertFalse(music.story(replay));
            assertEquals(2000, sink.blocks(8));
            assertEquals(List.of(ROOT + "office.ogg", ROOT + "theme.wav", ROOT + "theme.wav"), sink.opened);
        }
        sink.awaitClose();
    }

    @Test void goldCanReplaceDrawAndReturnToTheLatestSceneWithoutMixingBothVoices() throws Exception {
        var sink = new Probe();
        try (var music = sink.player()) {
            music.scene("study", 100);
            assertEquals(4000, sink.blocks(14));
            music.cue("draw");
            assertEquals(16_000, sink.blocks(25));
            music.cue("gold");
            music.scene("question", 100);
            assertEquals(24_000, sink.blocks(23));
            music.cue("../study");
            assertEquals(12_000, sink.blocks(44));
            assertEquals(List.of(ROOT + "office.ogg", ROOT + "draw.wav", ROOT + "gold.wav",
                    ROOT + "question.wav"), sink.opened);
            assertEquals(2, sink.streams.get()); // Intro is playing. The room is parked.
        }
        sink.awaitClose();
        assertEquals(0, sink.streams.get());
    }

    @Test void studyRestReleasesTheLineAndOnlyAnExplicitCueOrSceneChangeBreaksSilence() throws Exception {
        var sink = new Probe();
        sink.studyBlocks = 40;
        try (var music = sink.player()) {
            music.scene("study", 100);
            assertEquals(0, sink.blocks(40));
            sink.awaitClose();
            for (int i = 0; i < 100; i++) music.scene("study", 100);
            music.cue("theme");
            assertEquals(30_000, sink.blocks(12));
            assertEquals(0, sink.blocks(28));
            sink.awaitClose();
            music.scene("question", 100);
            assertEquals(12_000, sink.blocks(14));
            assertEquals(List.of(ROOT + "office.ogg", ROOT + "theme.wav", ROOT + "question.wav"), sink.opened);
        }
        sink.awaitClose();
    }

    @Test void theQuietIntervalEndsWithoutAnotherUiCall() throws Exception {
        var sink = new Probe();
        sink.studyBlocks = 40;
        try (var music = new StudioMusic(sink::open, sink::line, 250)) {
            music.scene("study", 100);
            assertEquals(0, sink.blocks(40));
            sink.awaitClose();
            assertEquals(4000, sink.blocks(11));
            assertEquals(List.of(ROOT + "office.ogg", ROOT + "morning.ogg"), sink.opened);
        }
        sink.awaitClose();
    }

    @Test void malformedFilesAndAnUnavailableDeviceDoNotCauseFrameByFrameRetries() throws Exception {
        var sink = new Probe();
        var malformed = new CountDownLatch(1);
        var unavailable = new CountDownLatch(1);
        var attempts = new AtomicInteger();
        try (var music = new StudioMusic(path -> {
            if (path.endsWith("office.ogg")) {
                malformed.countDown();
                return StudioMusic.wav(new ByteArrayInputStream(new byte[5]));
            }
            return sink.open(path);
        }, format -> {
            attempts.incrementAndGet();
            unavailable.countDown();
            throw new LineUnavailableException();
        }, 45_000)) {
            music.scene("study", 50);
            assertTrue(malformed.await(3, TimeUnit.SECONDS));
            music.scene("question", 50);
            assertTrue(unavailable.await(3, TimeUnit.SECONDS));
            for (int i = 0; i < 500; i++) music.scene("question", 50);
            music.scene("question", -1);
            music.cue("draw");
            assertEquals(1, attempts.get());
            assertEquals(List.of(ROOT + "question.wav"), sink.opened);
        }
    }

    @Test void mutingWhileAcquiringOrOpeningTheDeviceCancelsStartupAndPreservesTheTrack() throws Exception {
        var sink = new Probe();
        try (var music = sink.player()) {
            sink.onLookup = () -> music.scene("off", 0);
            music.scene("study", 50);
            sink.awaitClose();
            assertTrue(sink.deviceCalls.isEmpty());

            sink.onLookup = () -> {};
            sink.onOpen = () -> music.scene("study", 0);
            music.scene("study", 50);
            sink.awaitClose();
            assertEquals(List.of("open"), sink.deviceCalls);
            assertTrue(sink.packets.isEmpty());

            sink.onOpen = () -> {};
            music.cue("gold");
            music.scene("study", 50);
            assertEquals(2_000, sink.blocks(8));
            assertEquals(List.of("open", "open", "start"), sink.deviceCalls);
            assertEquals(List.of(ROOT + "office.ogg"), sink.opened);
        }
        sink.awaitClose();
        assertEquals(0, sink.streams.get());
    }

    @Test void aLostOutputDuringTrayFadeDoesNotReopenTheDeviceToFinishTheCue() throws Exception {
        var sink = new Probe();
        try (var music = sink.player()) {
            music.scene("study", 50);
            assertEquals(2_000, sink.blocks(8));
            music.cue("draw");
            assertEquals(8_000, sink.blocks(14));
            sink.onWrite = () -> {
                music.scene("off", 0);
                sink.reportedFormat = new AudioFormat(16_000, 16, 2, true, false);
                sink.onLookup = () -> {
                    sink.deviceCalls.add("retry");
                    throw new IllegalStateException("Output disconnected");
                };
            };
            assertEquals(8_000, sink.blocks(1));
            sink.awaitClose();
            assertEquals(ROOT + "draw.wav", sink.closedTracks.poll(3, TimeUnit.SECONDS));
            assertEquals(List.of("open", "start"), sink.deviceCalls);

            sink.onWrite = sink.onLookup = () -> {};
            sink.reportedFormat = null;
            music.scene("study", 50);
            assertEquals(2_000, sink.blocks(8));
            assertEquals(List.of(ROOT + "office.ogg", ROOT + "draw.wav"), sink.opened);
        }
        sink.awaitClose();
    }

    @Test void blockedDeviceOpenNeverOwnsTheUiLockAndShutdownIsFinal() throws Exception {
        var sink = new Probe();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var music = new StudioMusic(sink::open, format -> {
            entered.countDown();
            try {
                if (!release.await(4, TimeUnit.SECONDS)) throw new LineUnavailableException();
            } catch (InterruptedException interrupted) {
                throw new LineUnavailableException();
            }
            return sink.line(format);
        }, 45_000);
        try {
            music.scene("study", 60);
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            music.cue("theme");
            music.scene("question", 30);
            music.close();
            music.close();
            music.scene("study", 90);
        } finally {
            release.countDown();
        }
        sink.awaitClose();
        assertEquals(0, sink.streams.get());
        assertTrue(sink.packets.isEmpty());
        assertEquals(List.of(ROOT + "office.ogg"), sink.opened);
    }

    @Test void readingParksTheRoomAndSwitchingBackResumesWithoutAnotherOpen() throws Exception {
        var sink = new Probe();
        sink.studyBlocks = 80;
        try (var music = sink.player()) {
            music.scene("study", 100);
            assertEquals(4000, sink.blocks(20));
            music.scene("focus", 100);
            assertEquals(6000, sink.blocks(26));
            music.scene("study", 100);
            assertEquals(4000, sink.blocks(26));
            assertEquals(List.of(ROOT + "office.ogg", ROOT + "reading.ogg"), sink.opened);
            // 20 played + 13 fading out + 13 after returning, leaving exactly 34.
            assertEquals(0, sink.blocks(34));
            sink.awaitClose();
            music.scene("focus", 100);
            assertEquals(6000, sink.blocks(14));
            assertEquals(2, sink.opened.size());
        }
        sink.awaitClose();
        assertEquals(0, sink.streams.get());
    }

    @Test void bothProgrammesCycleIndependentlyAndDoNotLoopTheFirstTrack() throws Exception {
        for (String scene : List.of("study", "focus")) {
            var sink = new Probe();
            sink.studyBlocks = 40;
            try (var music = new StudioMusic(sink::open, sink::line, 40)) {
                music.scene(scene, 100);
                for (int i = 0; i < 4; i++) {
                    assertEquals(0, sink.blocks(40));
                    sink.awaitClose();
                }
                assertTrue(sink.blocks(12) > 0);
                var expected = scene.equals("study") ? List.of("office", "morning", "shelf", "tea", "office")
                        : List.of("reading", "margin", "proof", "lamp", "reading");
                assertEquals(expected.stream().map(name -> ROOT + name + ".ogg").toList(), sink.opened);
            }
            sink.awaitClose();
        }
    }

    @Test void prologueAsksOnlyOnceUntilWeLeave() throws Exception {
        var sink = new Probe();
        try (var music = sink.player()) {
            music.scene("question", 100);
            assertEquals(0, sink.blocks(200));
            sink.awaitClose();
            music.scene("question", 50);
            music.scene("study", 50);
            assertEquals(2000, sink.blocks(8));
            music.scene("question", 50);
            assertEquals(6000, sink.blocks(16));
            assertEquals(List.of(ROOT + "question.wav", ROOT + "office.ogg", ROOT + "question.wav"), sink.opened);
        }
        sink.awaitClose();
    }

    @Test void conversationAndProofReadingLeaveSpaceWithoutChangingTheSavedLevel() {
        assertEquals("focus", ResearchSession.musicScene(ResearchSession.Screen.DESK));
        assertEquals("focus", ResearchSession.musicScene(ResearchSession.Screen.READER));
        assertEquals("study", ResearchSession.musicScene(ResearchSession.Screen.CHAT));
        assertEquals(28, ResearchSession.musicVolume(ResearchSession.Screen.ROOM, 28));
        assertEquals(16, ResearchSession.musicVolume(ResearchSession.Screen.CHAT, 28));
        assertEquals(18, ResearchSession.musicVolume(ResearchSession.Screen.READER, 28));
        assertEquals(0, ResearchSession.musicVolume(ResearchSession.Screen.REPLY, 0));
    }

    @Test void theBundledDecoderReadsAllEightScoresToTheLastStereoFrame() throws Exception {
        for (String track : List.of("office", "morning", "shelf", "tea", "reading", "margin", "proof", "lamp")) {
            try (var stream = StudioMusic.open(ROOT + track + ".ogg")) {
                assertEquals(32000, stream.getFormat().getSampleRate());
                assertEquals(4, stream.getFormat().getFrameSize());
                assertTrue(stream.getFrameLength() >= 240L * 32000, track);
                long bytes = stream.transferTo(java.io.OutputStream.nullOutputStream());
                assertEquals(4L * stream.getFrameLength(), bytes, track);
            }
        }
        assertThrows(IOException.class, () -> StudioVorbis.open(new ByteArrayInputStream(new byte[20])));
    }

    private static final class Probe {
        final List<String> opened = new CopyOnWriteArrayList<>();
        final List<String> deviceCalls = new CopyOnWriteArrayList<>();
        Runnable onLookup = () -> {};
        Runnable onOpen = () -> {};
        Runnable onWrite = () -> {};
        AudioFormat reportedFormat;
        final LinkedBlockingQueue<String> closedTracks = new LinkedBlockingQueue<>();
        final AtomicInteger streams = new AtomicInteger();
        final Semaphore permits = new Semaphore(0);
        final LinkedBlockingQueue<byte[]> packets = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<Boolean> closures = new LinkedBlockingQueue<>();
        int studyBlocks = 200;

        StudioMusic player() { return new StudioMusic(this::open, this::line, 45_000); }

        AudioInputStream open(String path) throws IOException {
            opened.add(path);
            int amplitude = switch (path) {
                case ROOT + "office.ogg", ROOT + "morning.ogg", ROOT + "shelf.ogg", ROOT + "tea.ogg" -> 4000;
                case ROOT + "reading.ogg", ROOT + "margin.ogg", ROOT + "proof.ogg", ROOT + "lamp.ogg" -> 6000;
                case ROOT + "question.wav" -> 12_000;
                case ROOT + "draw.wav" -> 16_000;
                case ROOT + "gold.wav" -> 24_000;
                case ROOT + "theme.wav" -> 30_000;
                case ROOT + "bells.wav" -> 20_000;
                default -> throw new IOException();
            };
            int frames = 80 * (amplitude <= 6000 ? studyBlocks : amplitude == 12_000 ? 200 : 40);
            var data = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN);
            while (data.hasRemaining()) data.putShort((short) amplitude).putShort((short) -amplitude);
            var wave = new ByteArrayOutputStream();
            var format = new AudioFormat(8000, 16, 2, true, false);
            try (var stream = new AudioInputStream(new ByteArrayInputStream(data.array()), format, frames)) {
                AudioSystem.write(stream, AudioFileFormat.Type.WAVE, wave);
            }
            streams.incrementAndGet();
            return StudioMusic.wav(new ByteArrayInputStream(wave.toByteArray()) {
                @Override public void close() { streams.decrementAndGet(); closedTracks.add(path); }
            });
        }

        SourceDataLine line(AudioFormat format) {
            onLookup.run();
            return (SourceDataLine) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{SourceDataLine.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "open" -> { deviceCalls.add("open"); onOpen.run(); yield null; }
                        case "start" -> { deviceCalls.add("start"); yield null; }
                        case "getFormat" -> reportedFormat == null ? format : reportedFormat;
                        case "available" -> permits.availablePermits() > 0 ? 320 : 0;
                        case "getBufferSize" -> 320;
                        case "write" -> {
                            if (!permits.tryAcquire()) throw new AssertionError("write on full line");
                            onWrite.run();
                            packets.add(((byte[]) args[0]).clone());
                            yield args[2];
                        }
                        case "close" -> { closures.add(true); yield null; }
                        default -> throw new AssertionError(method.getName());
                    });
        }

        int blocks(int count) throws Exception {
            permits.release(count);
            short value = 0;
            for (int i = 0; i < count; i++) {
                byte[] packet = packets.poll(3, TimeUnit.SECONDS);
                assertNotNull(packet, () -> "No audio from " + opened);
                var data = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
                value = data.getShort(packet.length - 4);
                assertEquals(-value, data.getShort(packet.length - 2), 1);
            }
            return value;
        }

        void awaitClose() throws InterruptedException {
            assertEquals(Boolean.TRUE, closures.poll(3, TimeUnit.SECONDS));
        }

        void finishFade() throws InterruptedException {
            permits.release(14);
            awaitClose();
            permits.drainPermits();
            packets.clear();
        }
    }
}
