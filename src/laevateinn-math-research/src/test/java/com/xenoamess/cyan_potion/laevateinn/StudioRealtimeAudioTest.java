package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.RealtimeAccount;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Audio;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Item;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Kind;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Phase;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Role;
import com.xenoamess.cyan_potion.laevateinn.StudioRealtime.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Blocking synthetic devices, no access to Java Sound hardware. */
@Timeout(10)
class StudioRealtimeAudioTest {
    private static final byte[] CHUNK = {1, 2, 3, 4};
    private static final Audio AUDIO = new Audio(CHUNK, 24000, 1, null);

    private static final class Wire implements StudioRealtime.Channel {
        final BlockingQueue<CodexRealtime.Event> events = new LinkedBlockingQueue<>();
        final BlockingQueue<byte[]> sent = new LinkedBlockingQueue<>();
        volatile boolean ended, revoked;

        @Override public CodexRealtime.Event poll(Duration wait) throws InterruptedException {
            return events.poll(wait.toNanos(), TimeUnit.NANOSECONDS);
        }
        @Override public StudioRealtime.Sender bind(BooleanSupplier active) {
            return pcm -> {
                if (!active.getAsBoolean()) throw new IOException();
                sent.add(pcm);
            };
        }
        @Override public void end(boolean revoke) { revoked = revoke; ended = true; }
    }

    private static final class Mic implements RealtimeAudioDevices.Capture {
        final BlockingQueue<byte[]> chunks = new LinkedBlockingQueue<>();
        volatile boolean released;

        @Override public byte[] read() throws IOException {
            try {
                return chunks.take();
            } catch (InterruptedException e) {
                throw new IOException();
            }
        }
        @Override public void close() {
            released = true;
            chunks.add(new byte[]{99, 99}); // Late sample caused by closing a blocked native read.
        }
    }

    private static final class Rig implements RealtimeAudioDevices, StudioRealtime.Host, StudioRealtime.Grant {
        final AtomicInteger scans = new AtomicInteger(), sessions = new AtomicInteger(), flushes = new AtomicInteger();
        final BlockingQueue<Audio> audible = new LinkedBlockingQueue<>();
        volatile boolean desktop = true, current = true, refuseInput, refuseOutput, speakerReleased, deny;
        final CountDownLatch unblock = new CountDownLatch(1);
        volatile boolean blockPlayback;
        volatile Wire wire;
        volatile Mic mic;
        volatile String micName, speakerName;
        volatile Inventory inventory = new Inventory(List.of(new Device("input 1", null), new Device("input 2", null)),
                List.of(new Device("speaker 1", null), new Device("speaker 2", null)));

        @Override public boolean desktop() { return desktop; }
        @Override public StudioRealtime.Grant approve(RealtimeAccount account) throws IOException {
            if (deny) throw new IOException("sensitive");
            return this;
        }
        @Override public boolean current() { return current; }
        @Override public StudioRealtime.Channel open(BooleanSupplier live) {
            sessions.incrementAndGet();
            return wire = new Wire();
        }
        @Override public Inventory scan() {
            scans.incrementAndGet();
            return inventory;
        }
        @Override public Capture microphone(Device device) throws IOException {
            if (refuseInput) throw new IOException("private microphone");
            micName = device.name();
            return mic = new Mic();
        }
        @Override public Playback speaker(Device device) throws IOException {
            if (refuseOutput) throw new IOException("private speaker");
            speakerReleased = false;
            speakerName = device.name();
            return new Playback() {
                @Override public void play(Audio audio) throws IOException {
                    audible.add(audio);
                    if (blockPlayback) {
                        try { unblock.await(); }
                        catch (InterruptedException ex) { throw new IOException(); }
                    }
                }
                @Override public void flush() { flushes.incrementAndGet(); }
                @Override public void close() {
                    speakerReleased = true;
                    unblock.countDown();
                }
            };
        }
        StudioRealtime ready() throws Exception {
            var client = new StudioRealtime(this, this);
            client.refreshDevices();
            expect(client, State.IDLE);
            return client;
        }
        void start(StudioRealtime client) throws Exception {
            client.start(null); // Test host supplies a synthetic grant. Production requires a one-time voice key.
            await(() -> wire != null);
            assertNull(mic);
            assertNull(speakerName);
            wire.events.add(CodexRealtime.State.ACTIVE);
            expect(client, State.ACTIVE);
        }
    }

    private static void await(BooleanSupplier done) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (!done.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue(done.getAsBoolean());
    }
    private static void expect(StudioRealtime client, State state) throws Exception {
        await(() -> client.view().state() == state);
    }

    @Test void neverEnumeratesOrCapturesFromAutomationOrBeforeConsent() throws Exception {
        var rig = new Rig();
        try (var client = new StudioRealtime(rig, rig)) {
            assertEquals(State.IDLE, client.view().state());
            rig.desktop = false;
            client.refreshDevices();
            client.start(null);
            assertEquals(State.UNSUPPORTED, client.view().state());
            assertEquals(0, rig.scans.get());
            rig.desktop = true;
            rig.deny = true;
            client.refreshDevices();
            expect(client, State.IDLE);
            client.start(null);
            assertEquals(State.ACCOUNT_REQUIRED, client.view().state());
            assertEquals(0, rig.sessions.get());
            assertNull(rig.mic);
        }
    }

    @Test void pauseReleasesDevicesAndResumeUsesNewSelectionWithoutReconnecting() throws Exception {
        var rig = new Rig();
        try (var client = rig.ready()) {
            rig.start(client);
            var first = rig.mic;
            first.chunks.add(CHUNK);
            assertArrayEquals(CHUNK, rig.wire.sent.poll(2, TimeUnit.SECONDS));
            rig.wire.events.add(AUDIO);
            assertSame(AUDIO, rig.audible.poll(2, TimeUnit.SECONDS));
            rig.wire.events.add(CodexRealtime.Signal.SPEECH_STARTED);
            await(() -> rig.flushes.get() == 1);
            client.pause();
            await(() -> first.released && rig.speakerReleased);
            assertFalse(rig.wire.ended);
            client.refreshDevices();
            expect(client, State.PAUSED);
            client.selectInput(1);
            client.selectOutput(1);
            rig.wire.events.add(AUDIO);
            rig.wire.events.add(new Item(Kind.TRANSCRIPT, Phase.COMPLETED, null, Role.USER, "done"));
            await(() -> !client.view().captions().isEmpty());
            assertTrue(rig.audible.isEmpty());
            client.resume();
            expect(client, State.ACTIVE);
            assertEquals(1, rig.sessions.get());
            assertEquals("input 2", rig.micName);
            assertEquals("speaker 2", rig.speakerName);
            rig.mic.chunks.add(CHUNK);
            assertArrayEquals(CHUNK, rig.wire.sent.poll(2, TimeUnit.SECONDS));
            client.stop();
            expect(client, State.CLOSED);
            assertTrue(rig.mic.released && rig.speakerReleased && rig.wire.ended);
            assertFalse(rig.wire.revoked);
            assertTrue(rig.wire.sent.isEmpty());
        }
    }

    @Test void unpluggedSelectionCannotSilentlyTransferToAnUnapprovedDevice() throws Exception {
        var rig = new Rig();
        try (var client = rig.ready()) {
            rig.start(client);
            client.pause();
            rig.inventory = new RealtimeAudioDevices.Inventory(rig.inventory.inputs().subList(1, 2), rig.inventory.outputs());
            client.refreshDevices();
            expect(client, State.PAUSED);
            assertEquals(-1, client.view().input());
            client.resume();
            assertEquals(State.PAUSED, client.view().state());
            client.selectInput(0);
            client.resume();
            expect(client, State.ACTIVE);
            assertEquals("input 2", rig.micName);
        }
        await(() -> rig.mic.released && rig.speakerReleased);
    }

    @Test void canonicalFinalReplacesDeltasAndNoCaptionLeaksAfterExit() throws Exception {
        var rig = new Rig();
        var client = rig.ready();
        try (client) {
            rig.start(client);
            rig.wire.events.add(new Item(Kind.FRAME, Phase.STARTED, "id", Role.ASSISTANT, ""));
            rig.wire.events.add(new Item(Kind.FRAME, Phase.DELTA, "id", Role.ASSISTANT, "x"));
            rig.wire.events.add(new Item(Kind.TRANSCRIPT, Phase.DELTA, null, Role.ASSISTANT, "x"));
            rig.wire.events.add(new Item(Kind.FRAME, Phase.COMPLETED, "id", Role.ASSISTANT, "private answer"));
            rig.wire.events.add(new Item(Kind.TRANSCRIPT, Phase.COMPLETED, null, Role.ASSISTANT, "private answer"));
            rig.wire.events.add(new Item(Kind.SEGMENT, Phase.COMPLETED, "id2", Role.USER, "private question"));
            await(() -> client.view().captions().size() == 2);
            var view = client.view();
            assertEquals(List.of(new StudioRealtime.Caption(false, "private answer", true),
                    new StudioRealtime.Caption(true, "private question", true)), view.captions());
            assertFalse(view.toString().contains("private"));
            assertFalse(view.captions().toString().contains("private"));
        }
        client.close();
        assertTrue(client.view().captions().isEmpty());
        await(() -> rig.wire.ended && rig.mic.released && rig.speakerReleased);
        assertTrue(rig.wire.revoked);
        assertTrue(rig.wire.sent.isEmpty());
    }

    @Test void flatAndKeyedCaptionsCanCoexistForDifferentSpeakers() throws Exception {
        var rig = new Rig();
        try (var client = rig.ready()) {
            rig.start(client);
            rig.wire.events.add(new Item(Kind.SEGMENT, Phase.COMPLETED, "input", Role.USER, "question"));
            rig.wire.events.add(new Item(Kind.TRANSCRIPT, Phase.DELTA, null, Role.ASSISTANT, "part"));
            rig.wire.events.add(new Item(Kind.TRANSCRIPT, Phase.COMPLETED, null, Role.ASSISTANT, "answer"));
            await(() -> client.view().captions().size() == 2 && client.view().captions().getLast().complete());
            assertEquals(List.of(new StudioRealtime.Caption(true, "question", true),
                    new StudioRealtime.Caption(false, "answer", true)), client.view().captions());
        }
    }

    @Test void noReconnectOrAudioReplayUntilExplicitApproval() throws Exception {
        var rig = new Rig();
        try (var client = rig.ready()) {
            rig.start(client);
            Wire previous = rig.wire;
            rig.mic.chunks.add(CHUNK);
            assertArrayEquals(CHUNK, previous.sent.poll(2, TimeUnit.SECONDS));
            previous.events.add(CodexRealtime.State.DISCONNECTED);
            expect(client, State.DISCONNECTED);
            assertTrue(previous.ended);
            assertEquals(1, rig.sessions.get());
            client.reconnect(null);
            await(() -> rig.wire != previous);
            rig.wire.events.add(CodexRealtime.State.ACTIVE);
            expect(client, State.ACTIVE);
            assertEquals(2, rig.sessions.get());
            assertTrue(rig.wire.sent.isEmpty());
            rig.current = false;
            expect(client, State.REVOKED);
            assertTrue(rig.wire.revoked && rig.mic.released && rig.speakerReleased);
            client.reconnect(null);
            assertEquals(2, rig.sessions.get());
        }
    }

    @Test void inputAndOutputRefusalReleaseAllAcquiredResources() throws Exception {
        for (boolean input : new boolean[]{true, false}) {
            var rig = new Rig();
            rig.refuseInput = input;
            rig.refuseOutput = !input;
            try (var client = rig.ready()) {
                client.start(null);
                await(() -> rig.wire != null);
                rig.wire.events.add(CodexRealtime.State.ACTIVE);
                expect(client, input ? State.INPUT_ERROR : State.OUTPUT_ERROR);
                assertNull(rig.mic);
                assertTrue(rig.wire.revoked);
                assertEquals(input, rig.speakerReleased);
            }
        }
    }

    @Test void stopDuringStartupDoesNotOpenDevicesWhenLateStartedArrives() throws Exception {
        var rig = new Rig();
        try (var client = rig.ready()) {
            client.start(null);
            await(() -> rig.wire != null);
            client.stop();
            rig.wire.events.add(CodexRealtime.State.ACTIVE);
            expect(client, State.CLOSED);
            assertNull(rig.mic);
            assertNull(rig.speakerName);
            assertTrue(rig.wire.ended);
        }
    }

    @Test void leavingWhileNativePlaybackIsBlockedReleasesCaptureAndStopsSending() throws Exception {
        var rig = new Rig();
        rig.blockPlayback = true;
        try (var client = rig.ready()) {
            rig.start(client);
            rig.wire.events.add(AUDIO);
            assertSame(AUDIO, rig.audible.poll(2, TimeUnit.SECONDS));
            rig.wire.events.add(AUDIO);
            rig.wire.events.add(AUDIO); // Event worker has to wait on the speaker.
            await(() -> rig.wire.events.isEmpty());
        }
        await(() -> rig.mic.released && rig.speakerReleased && rig.wire.ended);
        assertTrue(rig.wire.sent.isEmpty());
        assertTrue(rig.audible.isEmpty());
    }

    @Test void controllerConsumesHandedOffKeyEvenWhenTheCallIsDeclined() throws Exception {
        var rig = new Rig();
        try (var client = rig.ready()) {
            var rejected = RealtimeAccount.capture("sk-rejected");
            rig.deny = true;
            client.start(rejected);
            assertFalse(rejected.current());
            assertNull(rig.wire);
            rig.deny = false;
            var accepted = RealtimeAccount.capture("sk-accepted");
            client.start(accepted);
            await(() -> !accepted.current() && rig.wire != null);
            var duplicate = RealtimeAccount.capture("sk-duplicate");
            client.start(duplicate);
            assertFalse(duplicate.current());
            assertEquals(1, rig.sessions.get());
        }
        await(() -> rig.wire.ended);
    }

    @Test void downsamplingAveragesFastAlternationEvenAcrossReads() throws Exception {
        var pcm = new JavaSoundRealtime.Pcm(24000, 1);
        assertArrayEquals(new byte[0], pcm.convert(new byte[]{-1, 127}, 48000, 1));
        assertArrayEquals(new byte[]{0, 0}, pcm.convert(new byte[]{1, -128}, 48000, 1));
        assertArrayEquals(new byte[]{0, -128}, pcm.convert(new byte[]{0, -128, 0, -128}, 48000, 1));
    }

    @Test void rateConversionIsContinuousAcrossChunkBoundariesAndPreservesSignedSamples() throws Exception {
        var input = new JavaSoundRealtime.Pcm(24000, 1);
        assertArrayEquals(new byte[]{0, 0, -1, -1},
                input.convert(new byte[]{1, 0, -1, -1, -1, -1, -1, -1}, 24000, 2));
        var data = new byte[44100 * 2];
        new java.util.Random(17).nextBytes(data);
        var whole = new JavaSoundRealtime.Pcm(24000, 1).convert(data, 44100, 1);
        assertEquals(48000, whole.length);
        var split = new JavaSoundRealtime.Pcm(24000, 1);
        var collected = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < data.length; i += 1024)
            collected.writeBytes(split.convert(Arrays.copyOfRange(data, i, Math.min(i + 1024, data.length)), 44100, 1));
        assertArrayEquals(whole, collected.toByteArray());
        var stereo = new JavaSoundRealtime.Pcm(48000, 2).convert(whole, 24000, 1);
        assertEquals(48000 * 4, stereo.length);
        for (int i = 0; i < stereo.length; i += 4) {
            assertEquals(stereo[i], stereo[i + 2]);
            assertEquals(stereo[i + 1], stereo[i + 3]);
        }
        assertThrows(IOException.class, () -> input.convert(new byte[3], 24000, 1));
    }
}
