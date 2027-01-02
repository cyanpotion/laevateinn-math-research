package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRateLimits.Scope;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRateLimits.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.Pipe;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(10)
class CodexRateLimitsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ACCOUNT = """
            {"requiresOpenaiAuth":true,"userId":"synthetic-user",
             "account":{"type":"chatgpt","email":"private@example.invalid","planType":"plus","workspaceName":"Same"}}
            """;
    private static final String LIMITS = """
            {"accountId":"workspace-A","ordinaryUsageAllowed":false,
             "rateLimits":{"limitId":"codex","primary":{"usedPercent":10}},
             "rateLimitsByLimitId":{
               "codex":{"primary":{"usedPercent":75,"windowDurationMins":300,"resetsAt":4102444800},
                        "secondary":{"usedPercent":100,"windowDurationMins":10080},
                        "rateLimitReachedType":"workspace_member_usage_limit_reached"},
               "other-meter":{"limitId":"other-meter","primary":null,"spendControlReached":false}
             }}
            """;
    @TempDir Path home;

    @Test
    void readsOnlyAuthorizedNativeWindowsWithNoFallbackOrSecretTransmission() throws Exception {
        var wire = new Loopback(home);
        var result = read(wire);
        assertFalse(wire.isAlive());
        assertEquals(List.of("initialize", "initialized", "account/read", "account/rateLimits/read",
                "account/read"), wire.methods());
        assertEquals(JSON.readTree("{\"refreshToken\":false}"), wire.sent.get(2).get("params"));
        assertEquals(JSON.readTree("{\"excludeResetCreditDetails\":true}"), wire.sent.get(3).get("params"));
        assertEquals(wire.sent.get(2).get("params"), wire.sent.get(4).get("params"));
        for (String secret : List.of("synthetic-user", "workspace-A", "private@example.invalid", "other-meter")) {
            assertFalse(wire.sent.toString().contains(secret));
            assertFalse(result.toString().contains(secret));
            assertFalse(result.buckets().toString().contains(secret));
        }
        assertEquals(Status.READ, result.status());
        assertFalse(result.ordinaryUsageAllowed().orElseThrow());
        assertEquals(2, result.buckets().size());
        var codex = result.buckets().getFirst();
        assertEquals(Scope.CODEX, codex.scope());
        assertEquals("codex", codex.limitId());
        assertEquals("workspace_member_usage_limit_reached", codex.rateLimitReachedType().orElseThrow());
        assertTrue(codex.spendControlReached().isEmpty());
        var shortWindow = codex.primary().orElseThrow();
        var reset = Instant.parse("2100-01-01T00:00:00Z");
        assertEquals(reset, shortWindow.resetsAt().orElseThrow());
        assertEquals(Duration.ofHours(5), shortWindow.duration().orElseThrow());
        assertEquals(25, shortWindow.remainingPercentAt(reset.minusSeconds(1)).orElseThrow());
        assertTrue(shortWindow.remainingPercentAt(reset).isEmpty());
        assertEquals(0, codex.secondary().orElseThrow().remainingPercentAt(result.receivedAt()).orElseThrow());
        var other = result.buckets().getLast();
        assertEquals(Scope.UNCONFIRMED, other.scope());
        assertFalse(other.spendControlReached().orElseThrow());
        assertTrue(other.primary().isEmpty());
        assertTrue(result.freshAt(result.receivedAt(), Duration.ofSeconds(30)));
        assertFalse(result.freshAt(result.receivedAt().plusSeconds(30), Duration.ofSeconds(30)));
        assertFalse(result.freshAt(result.receivedAt().minusSeconds(1), Duration.ofSeconds(30)));
    }

    @Test
    void aRoundedZeroOrSpendControlDoesNotSayWhetherOrdinaryUsageIsAllowed() throws Exception {
        var wire = new Loopback(home);
        wire.data = """
                {"accountId":"workspace-A","rateLimitsByLimitId":null,
                 "rateLimits":{"primary":{"usedPercent":100,"windowDurationMins":300},
                   "secondary":{"usedPercent":4},"spendControlReached":true,
                   "credits":{"balance":"4.50","hasCredits":true,"unlimited":false}}}
                """;
        var result = read(wire);
        assertTrue(result.ordinaryUsageAllowed().isEmpty());
        var meter = result.buckets().getFirst();
        assertEquals(Scope.UNCONFIRMED, meter.scope());
        assertTrue(meter.rateLimitReachedType().isEmpty());
        assertTrue(meter.spendControlReached().orElseThrow());
        assertEquals(0, meter.primary().orElseThrow().remainingPercentAt(result.receivedAt()).orElseThrow());
        assertTrue(meter.secondary().orElseThrow().remainingPercentAt(result.receivedAt()).isEmpty());
    }

    @Test
    void noNativeLoginNoIdentityOrWrongUserNeverRequestsLimits() throws Exception {
        unknown(CodexRateLimits.read(null, null, null, null), Status.NO_CODEX_LOGIN);
        var missing = new Loopback(home);
        unknown(CodexRateLimits.read(missing, home, null, "workspace-A"), Status.IDENTITY_UNCONFIRMED);
        assertFalse(missing.isAlive());
        assertTrue(missing.sent.isEmpty());
        for (String identity : List.of("null", "{\"type\":\"apiKey\"}")) {
            var wire = new Loopback(home);
            wire.account = "{\"requiresOpenaiAuth\":true,\"account\":" + identity + "}";
            unknown(read(wire), Status.NO_CODEX_LOGIN);
            assertFalse(wire.methods().contains("account/rateLimits/read"));
        }
        var another = new Loopback(home);
        another.account = ACCOUNT.replace("synthetic-user", "different");
        unknown(read(another), Status.IDENTITY_UNCONFIRMED);
        assertFalse(another.methods().contains("account/rateLimits/read"));
    }

    @Test
    void discardsMissingOrMismatchedWorkspaceAndConcurrentIdentityChanges() throws Exception {
        for (String id : List.of("null", "\"workspace-B\"")) {
            var wire = new Loopback(home);
            wire.data = LIMITS.replace("\"workspace-A\"", id);
            unknown(read(wire), Status.IDENTITY_UNCONFIRMED);
        }
        var switched = new Loopback(home);
        switched.after = ACCOUNT.replace("synthetic-user", "changed");
        unknown(read(switched), Status.IDENTITY_UNCONFIRMED);
    }

    @Test
    void aNativeAccountChangeBetweenMatchingReadsInvalidatesAnUnattributableMeter() throws Exception {
        for (String transition : List.of(
                "\"account/updated\",\"params\":{\"authMode\":null}",
                "\"account/login/completed\",\"params\":{\"success\":true}",
                "\"account/gatewayOAuth/changed\",\"params\":{\"status\":\"succeeded\"}")) {
            var wire = new Loopback(home);
            wire.transition = "{\"method\":" + transition + "}\n";
            unknown(read(wire), Status.IDENTITY_UNCONFIRMED);
        }
        var routing = new Loopback(home);
        routing.transition = """
                {"method":"account/updated","params":{"authMode":"chatgpt","reason":"workspaceRoutingReady"}}
                """;
        assertEquals(Status.READ, read(routing).status());
    }

    @Test
    void nativeLoginRejectionDoesNotLeakErrorOrAuthorizeRetry() throws Exception {
        var wire = new Loopback(home);
        wire.data = null;
        var result = read(wire);
        unknown(result, Status.REJECTED);
        assertFalse(result.toString().contains("private"));
        assertEquals(1, wire.methods().stream().filter("account/rateLimits/read"::equals).count());
    }

    @Test
    void wrongHomeOrVersionStopsBeforeAnyAccountRequest() throws Exception {
        for (boolean otherHome : List.of(true, false)) {
            var wire = new Loopback(home);
            if (otherHome) wire.path = home.resolve("different");
            else wire.version = "0.179.0";
            assertThrows(IOException.class, () -> read(wire));
            assertEquals(List.of("initialize"), wire.methods());
            assertFalse(wire.isAlive());
        }
    }

    @Test
    void invalidWindowOrInconsistentMeterCannotMasqueradeAsRemainingUsage() throws Exception {
        for (String unsafe : List.of(LIMITS.replace("75", "100.0"), LIMITS.replace("75", "-1"),
                LIMITS.replace("75", "101"), LIMITS.replace("300", "0"),
                LIMITS.replace("4102444800", "9223372036854775807"), LIMITS.replace("false", "\"false\""),
                LIMITS.replace("\"limitId\":\"other-meter\"", "\"limitId\":\"codex\""))) {
            var wire = new Loopback(home);
            wire.data = unsafe;
            var error = assertThrows(CodexExchangeException.class, () -> read(wire));
            assertEquals(CodexExchangeException.Reason.MALFORMED, error.reason());
            assertFalse(wire.isAlive());
        }
    }

    private CodexRateLimits.Snapshot read(Loopback wire) throws IOException {
        return CodexRateLimits.read(wire, home.toRealPath(), "synthetic-user", "workspace-A");
    }

    private static void unknown(CodexRateLimits.Snapshot snapshot, Status status) {
        assertEquals(status, snapshot.status());
        assertTrue(snapshot.buckets().isEmpty());
        assertTrue(snapshot.ordinaryUsageAllowed().isEmpty());
        assertFalse(snapshot.freshAt(snapshot.receivedAt(), Duration.ofMinutes(1)));
    }

    /** Two local pipe ends and synthetic server replies. Never invoke Codex or a user login. */
    private static final class Loopback extends Process {
        private final Pipe pipe = Pipe.open();
        private final InputStream input = Channels.newInputStream(pipe.source());
        private final OutputStream replies = Channels.newOutputStream(pipe.sink());
        private final List<JsonNode> sent = new ArrayList<>();
        private Path path;
        private String version = "0.180.0";
        private String account = ACCOUNT;
        private String after = ACCOUNT;
        private String data = LIMITS;
        private String transition = "";

        Loopback(Path home) throws IOException {
            path = home.toRealPath();
        }

        private List<String> methods() {
            return sent.stream().map(frame -> frame.path("method").textValue()).toList();
        }

        private final OutputStream output = new ByteArrayOutputStream() {
            @Override public void flush() throws IOException {
                if (size() == 0) return;
                var request = JSON.readTree(toByteArray());
                reset();
                sent.add(request);
                if (!request.has("id")) return;
                var response = JSON.createObjectNode().put("id", request.path("id").asInt());
                String result = switch (request.path("method").asText()) {
                    case "initialize" -> JSON.writeValueAsString(Map.of("codexHome", path.toString(),
                            "userAgent", "Mathematical Days with Dr. Lævateinn/" + version + " (loopback)",
                            "platformFamily", "windows", "platformOs", "windows"));
                    case "account/read" -> sent.size() == 3 ? account : after;
                    case "account/rateLimits/read" -> {
                        replies.write(transition.getBytes(StandardCharsets.UTF_8));
                        yield data;
                    }
                    default -> throw new IOException("unexpected operation");
                };
                if (result == null) {
                    response.putObject("error").put("code", -32600).put("message", "private diagnostic");
                } else {
                    response.set("result", JSON.readTree(result));
                }
                replies.write((response + "\n").getBytes(StandardCharsets.UTF_8));
                replies.flush();
            }
        };

        @Override public OutputStream getOutputStream() { return output; }
        @Override public InputStream getInputStream() { return input; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return 0; }
        @Override public int exitValue() { return 0; }
        @Override public boolean isAlive() { return pipe.sink().isOpen(); }
        @Override public void destroy() {
            try {
                replies.close();
            } catch (IOException failure) {
                throw new AssertionError(failure);
            }
        }
    }
}
