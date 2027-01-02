package com.xenoamess.cyan_potion.laevateinn.codex;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServerTest.FakeProcess;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.*;
import static org.junit.jupiter.api.Assertions.*;

/** Native stdio, synthetic frames. No audio device, real credential, peer or model. */
class CodexRealtimeTest {
    private static final Duration WAIT = Duration.ofSeconds(3);
    private static final Start AUDIO = new Start(Version.V2, Transport.WEBSOCKET, Output.AUDIO, null);
    private static final String STARTED = """
            {"method":"thread/realtime/started","params":{"threadId":"T","realtimeSessionId":"S","version":"v2"}}
            """;
    private static final String SAMPLE = """
            {"method":"thread/realtime/outputAudio/delta","params":{"threadId":"T","audio":{"data":"AQIDBA==","sampleRate":24000,"numChannels":1,"samplesPerChannel":2,"itemId":"sensitive"}}}
            """;
    @TempDir Path directory;

    private CodexAppServer chat(FakeProcess pipe) throws IOException {
        var server = new CodexAppServer(new CodexStdio(pipe, WAIT), directory);
        pipe.thread(directory, "readOnly");
        server.startChatThread("chosen", "test", 0, 0);
        return server;
    }

    private static String ok(int id) { return "{\"id\":" + id + ",\"result\":{}}\n"; }

    private static CodexRealtime active(FakeProcess pipe, CodexAppServer server) throws Exception {
        pipe.send(ok(2) + STARTED);
        var session = server.startRealtime(AUDIO, () -> true);
        assertEquals(State.ACTIVE, session.poll(WAIT));
        return session;
    }

    @Test void freshExplicitGrantAndStartedAreRequired() throws Exception {
        var pipe = new FakeProcess();
        try (var server = chat(pipe)) {
            pipe.send(ok(2));
            var session = server.startRealtime(AUDIO, () -> true);
            assertEquals(State.STARTING, session.state());
            assertThrows(IllegalStateException.class, () -> session.appendText("private"));
            assertThrows(IllegalStateException.class, () -> server.startTurn("no", "high"));
            assertThrows(IllegalStateException.class, () -> server.startRealtime(AUDIO, () -> true));
            assertThrows(IllegalStateException.class, () -> server.injectChatHistory(java.util.List.of()));
            var params = pipe.sent(1).path("params");
            assertEquals("thread/realtime/start", pipe.sent(1).path("method").asText());
            assertEquals("websocket", params.at("/transport/type").asText());
            assertEquals("audio", params.path("outputModality").asText());
            assertEquals("v2", params.path("version").asText());
            assertTrue(params.path("clientManagedHandoffs").asBoolean());
            assertFalse(params.path("includeStartupContext").asBoolean(true));
            assertFalse(params.has("initialItems"));
            pipe.send(STARTED.replace("\"T\"", "\"other\"") + SAMPLE + STARTED);
            assertEquals(State.ACTIVE, session.poll(WAIT));
            assertNull(session.poll(Duration.ZERO));
            pipe.send(ok(3) + """
                    {"method":"thread/realtime/closed","params":{"threadId":"T","reason":"requested"}}
                    """ + STARTED + SAMPLE);
            session.stop();
            session.stop();
            assertEquals("thread/realtime/stop", pipe.sent(2).path("method").asText());
            assertEquals(State.CLOSED, session.poll(WAIT));
            assertNull(session.poll(WAIT));
            assertThrows(IllegalStateException.class, () -> session.appendText("late"));
            session.close();
            assertFalse(server.connected());
        }
    }

    @Test void noStartOnResearchOrMissingConsent() throws Exception {
        var research = new FakeProcess();
        try (var server = new CodexAppServer(new CodexStdio(research, WAIT), directory)) {
            research.thread(directory, "readOnly");
            server.startRoundThread("chosen", "research");
            assertThrows(IllegalStateException.class, () -> server.startRealtime(AUDIO, () -> true));
            assertThrows(IndexOutOfBoundsException.class, () -> research.sent(1));
        }
        var pipe = new FakeProcess();
        try (var server = chat(pipe)) {
            assertThrows(IllegalStateException.class, () -> server.startRealtime(AUDIO, () -> false));
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(1));
        }
    }

    @Test void audioDataOnlyOnBoundGrantAndLateDeviceFramesRefused() throws Exception {
        var pipe = new FakeProcess();
        var mic = new AtomicBoolean(true);
        try (var server = chat(pipe)) {
            var session = active(pipe, server);
            var bytes = new byte[]{1, 2, 3, 4};
            assertThrows(IllegalStateException.class, () -> session.bindInput(() -> false));
            var previous = session.bindInput(() -> true);
            var current = session.bindInput(mic::get);
            assertThrows(IllegalStateException.class, () -> previous.appendAudio(bytes, 24000, 1));
            previous.close();
            assertThrows(IllegalArgumentException.class, () -> current.appendAudio(new byte[3], 24000, 1));
            pipe.send(ok(3) + SAMPLE);
            current.appendAudio(bytes, 24000, 1);
            assertEquals("thread/realtime/appendAudio", pipe.sent(2).path("method").asText());
            var audio = pipe.sent(2).at("/params/audio");
            assertEquals("AQIDBA==", audio.path("data").asText());
            assertEquals(2, audio.path("samplesPerChannel").asInt());
            assertEquals(1, audio.path("numChannels").asInt());
            assertEquals(24000, audio.path("sampleRate").asInt());
            assertFalse(audio.hasNonNull("itemId"));
            var output = assertInstanceOf(Audio.class, session.poll(WAIT));
            assertArrayEquals(bytes, output.pcm());
            assertFalse(output.toString().contains("sensitive"));
            mic.set(false);
            assertThrows(IllegalStateException.class, () -> current.appendAudio(bytes, 24000, 1));
            mic.set(true);
            assertThrows(IllegalStateException.class, () -> current.appendAudio(bytes, 24000, 1));
            pipe.send(ok(4) + ok(5));
            session.appendText("hello");
            session.appendSpeech("read aloud");
            assertEquals("thread/realtime/appendText", pipe.sent(3).path("method").asText());
            assertEquals("user", pipe.sent(3).at("/params/role").asText());
            assertEquals("thread/realtime/appendSpeech", pipe.sent(4).path("method").asText());
            assertFalse(pipe.sent(4).path("params").has("role"));
            session.revoke();
            assertEquals(State.REVOKED, session.state());
            assertFalse(server.connected());
        }
    }

    @Test void accountRevocationClearsBufferedAudioAndNeverOpensAReplacement() throws Exception {
        var pipe = new FakeProcess();
        var allowed = new AtomicBoolean(true);
        try (var server = chat(pipe)) {
            pipe.send(ok(2) + STARTED + SAMPLE);
            var session = server.startRealtime(AUDIO, allowed::get);
            assertEquals(State.ACTIVE, session.poll(WAIT));
            allowed.set(false);
            assertEquals(State.REVOKED, session.poll(WAIT));
            assertNull(session.poll(Duration.ZERO));
            assertThrows(IllegalStateException.class, () -> session.appendText("private"));
            assertFalse(server.connected());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
        }
    }

    @Test void bothTranscriptStreamsStayDistinctAndMetadataNeverEscapes() throws Exception {
        var pipe = new FakeProcess();
        try (var server = chat(pipe)) {
            var session = active(pipe, server);
            pipe.send("""
                    {"method":"thread/realtime/itemAdded","params":{"threadId":"T","item":{"type":"handoff_request","input_transcript":"sensitive"}}}
                    {"method":"thread/realtime/itemAdded","params":{"threadId":"T","item":{"type":"input_audio_buffer.speech_started"}}}
                    {"method":"thread/realtime/itemAdded","params":{"threadId":"T","item":{"type":"response.cancelled"}}}
                    {"method":"thread/realtime/item/started","params":{"threadId":"T","item":{"id":"wrong","realtimeSessionId":"OTHER","type":"transcriptSegment","role":"assistant","text":"sensitive"}}}
                    {"method":"thread/realtime/item/transcript/delta","params":{"threadId":"T","itemId":"wrong","delta":"sensitive"}}
                    {"method":"thread/realtime/item/started","params":{"threadId":"T","item":{"id":"sensitive","realtimeSessionId":"S","type":"frame","channels":{"voice_transcript":{"role":"assistant","text":""}}}}}
                    {"method":"thread/realtime/item/transcript/delta","params":{"threadId":"T","itemId":"sensitive","delta":"a"}}
                    {"method":"thread/realtime/item/completed","params":{"threadId":"T","item":{"id":"sensitive","realtimeSessionId":"S","type":"frame","channels":{"voice_transcript":{"role":"assistant","text":"ab"}}}}}
                    {"method":"thread/realtime/item/transcript/delta","params":{"threadId":"T","itemId":"sensitive","delta":"late"}}
                    {"method":"thread/realtime/item/completed","params":{"threadId":"T","item":{"id":"sensitive","realtimeSessionId":"S","type":"frame","channels":{"voice_transcript":{"role":"assistant","text":"duplicate"}}}}}
                    {"method":"thread/realtime/item/completed","params":{"threadId":"T","item":{"id":"input","realtimeSessionId":"S","type":"transcriptSegment","role":"user","text":"question"}}}
                    {"method":"thread/realtime/transcript/delta","params":{"threadId":"T","role":"developer","delta":"sensitive"}}
                    {"method":"thread/realtime/transcript/delta","params":{"threadId":"T","role":"user","delta":"q"}}
                    {"method":"thread/realtime/transcript/done","params":{"threadId":"T","role":"user","text":"question"}}
                    {"method":"thread/realtime/item/completed","params":{"threadId":"T","item":{"id":"save","realtimeSessionId":"S","type":"sessionInputSaved","input":"sensitive"}}}
                    {"method":"thread/realtime/error","params":{"threadId":"T","message":"sensitive"}}
                    {"method":"thread/realtime/closed","params":{"threadId":"T","reason":"sensitive"}}
                    """);
            assertEquals(Signal.HANDOFF_REQUEST, session.poll(WAIT));
            assertEquals(Signal.SPEECH_STARTED, session.poll(WAIT));
            assertEquals(Signal.RESPONSE_CANCELLED, session.poll(WAIT));
            assertEquals(new Item(Kind.FRAME, Phase.STARTED, "sensitive", Role.ASSISTANT, ""), session.poll(WAIT));
            assertEquals(new Item(Kind.FRAME, Phase.DELTA, "sensitive", Role.ASSISTANT, "a"), session.poll(WAIT));
            var done = session.poll(WAIT);
            assertEquals(new Item(Kind.FRAME, Phase.COMPLETED, "sensitive", Role.ASSISTANT, "ab"), done);
            assertFalse(done.toString().contains("sensitive"));
            assertEquals(new Item(Kind.SEGMENT, Phase.COMPLETED, "input", Role.USER, "question"), session.poll(WAIT));
            assertEquals(new Item(Kind.TRANSCRIPT, Phase.DELTA, null, Role.USER, "q"), session.poll(WAIT));
            assertEquals(new Item(Kind.TRANSCRIPT, Phase.COMPLETED, null, Role.USER, "question"), session.poll(WAIT));
            assertEquals(new Item(Kind.INPUT_SAVED, Phase.COMPLETED, "save", null, null), session.poll(WAIT));
            assertEquals(State.FAILED, session.poll(WAIT));
            assertTrue(server.pendingTurn().isEmpty());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
        }
    }

    @Test void audioTransportAndVersionMustMatchPinnedImplementation() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new Start(Version.V1, Transport.WEBSOCKET, Output.TEXT, null));
        assertThrows(IllegalArgumentException.class, () -> new Start(Version.V2, Transport.WEBRTC, Output.AUDIO, "sdp"));
        assertThrows(IllegalArgumentException.class, () -> new Start(Version.V3, Transport.EXISTING_CALL, Output.AUDIO, ""));
        assertThrows(IllegalArgumentException.class, () -> new Start(Version.V3, Transport.WEBSOCKET, Output.AUDIO, "call"));
        var pipe = new FakeProcess();
        try (var server = chat(pipe)) {
            pipe.send(ok(2) + STARTED.replace("v2", "v3") + """
                    {"method":"thread/realtime/sdp","params":{"threadId":"T","sdp":"sensitive answer"}}
                    {"method":"thread/realtime/sdp","params":{"threadId":"T","sdp":"duplicate"}}
                    {"method":"thread/realtime/closed","params":{"threadId":"T","reason":"transport_closed"}}
                    """);
            var start = new Start(Version.V3, Transport.WEBRTC, Output.AUDIO, "sensitive offer");
            var session = server.startRealtime(start, () -> true);
            assertFalse(start.toString().contains("sensitive"));
            assertEquals("webrtc", pipe.sent(1).at("/params/transport/type").asText());
            assertEquals("sensitive offer", pipe.sent(1).at("/params/transport/sdp").asText());
            assertEquals(State.ACTIVE, session.poll(WAIT));
            var answer = assertInstanceOf(Sdp.class, session.poll(WAIT));
            assertEquals("sensitive answer", answer.answer());
            assertFalse(answer.toString().contains("sensitive"));
            assertEquals(State.DISCONNECTED, session.poll(WAIT));
        }
    }

    @Test void existingCallHasNoSessionOverridesOrAudioOnSideband() throws Exception {
        var pipe = new FakeProcess();
        try (var server = chat(pipe)) {
            pipe.send(ok(2) + STARTED.replace("v2", "v1") + SAMPLE);
            var session = server.startRealtime(new Start(Version.V1, Transport.EXISTING_CALL, Output.AUDIO, "id"), () -> true);
            assertEquals(State.ACTIVE, session.poll(WAIT));
            assertEquals("existingCall", pipe.sent(1).at("/params/transport/type").asText());
            assertEquals("id", pipe.sent(1).at("/params/transport/callId").asText());
            assertFalse(pipe.sent(1).path("params").has("model"));
            assertFalse(pipe.sent(1).path("params").has("prompt"));
            assertThrows(IllegalStateException.class, () -> session.bindInput(() -> true));
            pipe.destroy();
            assertEquals(State.DISCONNECTED, session.poll(WAIT));
            assertThrows(IllegalStateException.class, () -> session.appendText("late"));
        }
    }

    @Test void malformedAudioFailsClosedAndDoesNotReplay() throws Exception {
        var pipe = new FakeProcess();
        try (var server = chat(pipe)) {
            var session = active(pipe, server);
            pipe.send(SAMPLE.replace("AQIDBA==", "sensitive!"));
            assertEquals(State.FAILED, session.poll(WAIT));
            assertThrows(IllegalStateException.class, () -> session.appendText("late"));
        }
    }

    @Test void accountGrantIsCheckedBeforeAnyLaunch() {
        assertThrows(IllegalStateException.class, () -> CodexAppServer.openRealtime(
                directory.resolve("missing"), directory, "unused", CodexNetwork.DIRECT,
                "chosen", "test", AUDIO, () -> false));
    }

    @Test void nativeStartRejectionOrAsynchronousFailureNeverEnablesMedia() throws Exception {
        var pipe = new FakeProcess();
        try (var server = chat(pipe)) {
            pipe.send("""
                    {"id":2,"error":{"code":-32601,"message":"sensitive"}}
                    """);
            var rejected = assertThrows(IOException.class, () -> server.startRealtime(AUDIO, () -> true));
            assertFalse(rejected.getMessage().contains("sensitive"));
            assertFalse(server.connected());
        }

        var asynchronous = new FakeProcess();
        try (var server = chat(asynchronous)) {
            asynchronous.send(ok(2) + """
                    {"method":"error","params":{"threadId":"T","turnId":"i","willRetry":false,"error":{"message":"sensitive","codexErrorInfo":"other"}}}
                    """ + STARTED);
            var session = server.startRealtime(AUDIO, () -> true);
            assertEquals(State.FAILED, session.poll(WAIT));
            assertThrows(IllegalStateException.class, () -> session.bindInput(() -> true));
        }
    }

    @Test void textDoesNotPlayUnexpectedAudioAndPublishesHistoryFailure() throws Exception {
        var pipe = new FakeProcess();
        try (var server = chat(pipe)) {
            pipe.send(ok(2) + STARTED + SAMPLE);
            var start = new Start(Version.V2, Transport.WEBSOCKET, Output.TEXT, null);
            var session = server.startRealtime(start, () -> true);
            assertEquals(State.ACTIVE, session.poll(WAIT));
            assertThrows(IllegalStateException.class, () -> session.appendSpeech("voice"));
            pipe.send("""
                    {"method":"thread/realtime/closed","params":{"threadId":"T","reason":"history_recovery_required"}}
                    """);
            assertEquals(State.RECOVERY_REQUIRED, session.poll(WAIT));
        }
    }

    @Test void unsupportedMethodsDoNotPretendToBeEnabled() throws Exception {
        var pipe = new FakeProcess();
        try (var rpc = new CodexStdio(pipe, WAIT)) {
            pipe.send("""
                    {"id":1,"error":{"code":-32601,"message":"sensitive"}}
                    {"id":2,"error":{"code":-32601,"message":"sensitive"}}
                    """);
            assertEquals(new Capabilities(false, Remote.UNKNOWN), rpc.remote.probe(rpc));
            assertEquals("thread/realtime/listVoices", pipe.sent(0).path("method").asText());
            assertEquals("remoteControl/status/read", pipe.sent(1).path("method").asText());
            assertFalse(pipe.sent(1).has("params"));
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
        }
    }

    @ParameterizedTest
    @CsvSource({"disabled,DISABLED", "connecting,CONNECTING", "connected,CONNECTED", "errored,ERRORED", "new,UNKNOWN"})
    void remoteNotificationsAreReadOnlyAndIndependentOfChat(String status, Remote expected) throws Exception {
        var pipe = new FakeProcess();
        try (var server = chat(pipe)) {
            pipe.send("""
                    {"method":"remoteControl/status/changed","params":{"status":"%s","serverName":"sensitive","environmentId":"sensitive","installationId":"sensitive"}}
                    {"method":"thread/realtime/started","params":{"threadId":"T","version":"v2"}}
                    {"id":2,"result":{"turn":{"id":"A"}}}
                    """.formatted(status));
            server.startTurn("hello", "high");
            assertEquals(expected, server.remoteControlStatus());
            assertEquals("turn/start", pipe.sent(1).path("method").asText());
            assertThrows(IndexOutOfBoundsException.class, () -> pipe.sent(2));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void nativeLocalReadOnlyDiagnostics() throws Exception {
        var network = new NetworkProxy(directory);
        network.save("127.0.0.1:1");
        var result = CodexAppServer.probeRealtime(Path.of(System.getProperty("laevateinn.codex.executable")),
                directory.resolve("probe"), network);
        assertEquals(new Capabilities(true, Remote.DISABLED), result);
    }
}
