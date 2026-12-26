package com.xenoamess.cyan_potion.laevateinn.codex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Opt-in native handshake and schema regression test. No account, model requests or user files. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class CodexAppServerProbeTest {
    @Test
    void validatesLocalServerAndPublishedProtocol(@TempDir Path root) throws Exception {
        Path executable = Path.of(System.getProperty("laevateinn.codex.executable"));
        String agent = CodexAppServer.probe(executable, root);
        assertTrue(agent.contains("/" + CodexAppServer.REQUIRED_VERSION + " "));

        Path schema = root.resolve("schema");
        var server = CodexProcess.prepare(executable, root, "unused-schema-probe");
        var command = CodexProcess.diagnosticCommand(server, "app-server", "generate-json-schema",
                "--out", schema.toString());
        Process process = command.redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(process.waitFor(Duration.ofSeconds(30)));
            assertEquals(0, process.exitValue());
        } finally {
            process.destroyForcibly();
        }
        assertEquals("71641d03f8c648d0138a37f45dd4874ca2949c9c5afa607e83b0f916966b49fd",
                sha256(schema.resolve("codex_app_server_protocol.schemas.json")));
        assertEquals("68b720a428fddd590266098214a1c7708ffdab8c9ca26e57c4af2e118e03ad57",
                sha256(schema.resolve("codex_app_server_protocol.v2.schemas.json")));
    }

    private static String sha256(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}
