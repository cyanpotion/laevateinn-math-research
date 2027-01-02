package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.*;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

/** The pinned native app-server speaks to a single in-process, loopback-only WebSocket. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class CodexRealtimeProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test @Timeout(60)
    void nativePcmAndTranscriptRoundTrip(@TempDir Path root) throws Exception {
        String credential = "sk-test-" + UUID.randomUUID();
        try (var socket = new ServerSocket(0, 1, InetAddress.ofLiteral("127.0.0.1"))) {
            socket.setSoTimeout(10_000);
            var executable = Path.of(System.getProperty("laevateinn.codex.executable"));
            var process = CodexProcess.prepare(executable, root, credential, CodexNetwork.DIRECT);
            assertFalse(process.command().stream().anyMatch(arg -> arg.contains(credential)));
            assertFalse(process.environment().containsKey("LAEVATEINN_REALTIME_API_KEY"));
            String endpoint = "http://127.0.0.1:" + socket.getLocalPort() + "/v1";
            String key = "model_providers." + CodexProcess.PROVIDER + ".base_url=";
            int index = process.command().indexOf(key + "'https://api.openai.com/v1'");
            assertTrue(index >= 0);
            process.command().set(index, key + "'" + endpoint + "'");
            assertTrue(process.command().stream().noneMatch(arg -> arg.contains("api.openai.com")));
            CodexProcess.checkVersion(process);
            var rpc = new CodexStdio(process.start());
            try (var server = new CodexAppServer(rpc, process, false)) {
                var client = Map.of("name", CodexAppServer.REALTIME_NAME, "title", "Mathematical Days with Dr. Lævateinn",
                        "version", "test");
                var init = rpc.request("initialize", Map.of("clientInfo", client, "capabilities", Map.of("experimentalApi", true)));
                CodexAppServer.verifyUserAgent(init.path("userAgent").asText(), CodexAppServer.REALTIME_NAME);
                rpc.send(Map.of("method", "initialized"));
                var config = rpc.request("config/read", Map.of("includeLayers", false)).path("config");
                assertEquals(endpoint, config.path("model_providers").path(CodexProcess.PROVIDER).path("base_url").textValue());
                assertFalse(config.at("/features/remote_control").asBoolean(true));
                server.startChatThread("gpt-5.4", "Local synthetic audio.", 0, 0);
                var session = server.startRealtime(new Start(Version.V2, Transport.WEBSOCKET, Output.AUDIO, null), () -> true);
                while (true) try (var clientSocket = socket.accept()) {
                    clientSocket.setSoTimeout(10_000);
                    var in = new DataInputStream(clientSocket.getInputStream());
                    var out = new DataOutputStream(clientSocket.getOutputStream());
                    if (!handshake(in, out, credential)) continue;
                    assertEquals("session.update", receive(in).path("type").asText());
                    send(out, "{\"type\":\"session.updated\",\"session\":{\"id\":\"fixture\",\"instructions\":\"test\"}}");
                    // The native timeline begins before live input is accepted.
                    var began = assertInstanceOf(Item.class, session.poll(Duration.ofSeconds(5)));
                    assertEquals(Kind.SESSION_STARTED, began.kind());
                    assertEquals(Phase.STARTED, began.phase());
                    assertEquals(Phase.COMPLETED, assertInstanceOf(Item.class, session.poll(Duration.ofSeconds(5))).phase());
                    assertEquals(State.ACTIVE, session.poll(Duration.ofSeconds(5)));
                    byte[] samples = {1, 2, 3, 4};
                    try (var input = session.bindInput(() -> true)) {
                        input.appendAudio(samples, 24000, 1);
                    }
                    var request = receive(in);
                    assertEquals("input_audio_buffer.append", request.path("type").asText());
                    assertEquals("AQIDBA==", request.path("audio").asText());
                    send(out, """
                            {"type":"response.output_audio.delta","delta":"AQIDBA==","sample_rate":24000,"channels":1,"samples_per_channel":2}
                            """);
                    send(out, "{\"type\":\"response.output_text.delta\",\"delta\":\"hi\"}");
                    send(out, "{\"type\":\"response.output_text.done\",\"text\":\"hi there\"}");
                    boolean audio = false;
                    while (true) {
                        Event event = session.poll(Duration.ofSeconds(5));
                        assertNotNull(event);
                        if (event instanceof Audio result) {
                            assertArrayEquals(samples, result.pcm());
                            audio = true;
                        } else if (event instanceof Item item && item.kind() == Kind.TRANSCRIPT && item.phase() == Phase.COMPLETED) {
                            assertEquals(Role.ASSISTANT, item.role());
                            assertEquals("hi there", item.text());
                            break;
                        } else assertFalse(event instanceof State, String.valueOf(event));
                    }
                    assertTrue(audio);
                    session.stop();
                    boolean sealed = false;
                    while (true) {
                        Event event = session.poll(Duration.ofSeconds(5));
                        assertNotNull(event);
                        if (event instanceof Item item && item.kind() == Kind.SESSION_CLOSED
                                && item.phase() == Phase.COMPLETED) sealed = true;
                        else if (event instanceof State) {
                            assertEquals(State.CLOSED, event);
                            break;
                        }
                    }
                    assertTrue(sealed);
                    break;
                }
            }
        }
        try (var paths = Files.walk(root)) {
            for (var file : paths.filter(Files::isRegularFile).toList()) {
                assertFalse(new String(Files.readAllBytes(file), US_ASCII).contains(credential),
                        "A native state file retained the one-time credential");
            }
        }
    }

    private static boolean handshake(DataInputStream in, DataOutputStream out, String credential) throws Exception {
        var bytes = new StringBuilder();
        while (!bytes.toString().endsWith("\r\n\r\n")) {
            int b = in.read();
            if (b < 0 && bytes.isEmpty()) return false;
            if (b < 0) fail("truncated handshake");
            if (bytes.isEmpty()) assertEquals((int)'G', b);
            bytes.append((char)b);
        }
        assertTrue(bytes.toString().startsWith("GET /v1/realtime?"));
        assertTrue(bytes.toString().lines().anyMatch(line -> line.regionMatches(true, 0, "Authorization: ", 0, 15)
                && line.substring(15).equals("Bearer " + credential)));
        String key = bytes.toString().lines().filter(line -> line.regionMatches(true, 0, "Sec-WebSocket-Key:", 0, 18))
                .findFirst().orElseThrow().substring(18).strip();
        byte[] digest = MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(US_ASCII));
        out.write(("HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Accept: "
                + Base64.getEncoder().encodeToString(digest) + "\r\n\r\n").getBytes(US_ASCII));
        return true;
    }

    private static JsonNode receive(DataInputStream in) throws Exception {
        assertEquals(0x81, in.readUnsignedByte());
        int header = in.readUnsignedByte();
        assertTrue((header & 128) != 0);
        int length = header & 127;
        if (length == 126) length = in.readUnsignedShort();
        else assertNotEquals(127, length);
        byte[] mask = in.readNBytes(4);
        byte[] data = in.readNBytes(length);
        for (int i = 0; i < data.length; i++) data[i] ^= mask[i % 4];
        return JSON.readTree(data);
    }

    private static void send(DataOutputStream out, String text) throws Exception {
        out.writeByte(0x81);
        assertTrue(text.length() < 126);
        out.writeByte(text.length());
        out.write(text.getBytes(US_ASCII));
    }
}
