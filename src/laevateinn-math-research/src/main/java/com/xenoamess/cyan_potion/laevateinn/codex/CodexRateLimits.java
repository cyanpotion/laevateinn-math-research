package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Reason;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException.Stage;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Read-only Codex 0.180.0 account meter. Never inspect desktop login files, discover
 * sessions by scanning processes/ports or treat a Responses env_key as a Codex login.
 * These measurements carry no authority to resume or migrate application work.
 */
public final class CodexRateLimits {
    private static final String CLIENT = "Mathematical Days with Dr. Lævateinn";
    private static final Pattern LIMIT_ID = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_.:-]{0,127}");
    private static final Set<String> REACHED = Set.of("rate_limit_reached",
            "workspace_owner_credits_depleted", "workspace_member_credits_depleted",
            "workspace_owner_usage_limit_reached", "workspace_member_usage_limit_reached");

    private CodexRateLimits() {}

    /** Only READ has an identity-checked response. REJECTED does not imply exhaustion. */
    public enum Status { READ, NO_CODEX_LOGIN, IDENTITY_UNCONFIRMED, REJECTED }

    /** The protocol does not assert a mapping from these meters to the game's OAuth registration. */
    public enum Scope { CODEX, UNCONFIRMED }

    /** The time is when this client received the data. Missing metadata is never filled in locally. */
    public record Snapshot(Status status, Instant receivedAt, Optional<Boolean> ordinaryUsageAllowed,
                           List<Bucket> buckets) {
        public Snapshot {
            buckets = List.copyOf(buckets);
        }

        /** A caller supplies its refresh policy. Neither a timer nor a percentage implies recovery. */
        public boolean freshAt(Instant now, Duration maximumAge) {
            return status == Status.READ && !now.isBefore(receivedAt)
                    && Duration.between(receivedAt, now).compareTo(maximumAge) < 0;
        }

        @Override public String toString() {
            return "Codex limits " + status + " (" + buckets.size() + " meters)";
        }
    }

    /** An empty limitId denotes the unlabelled historical single-bucket view only. */
    public record Bucket(String limitId, Optional<Window> primary, Optional<Window> secondary,
                         Optional<String> rateLimitReachedType, Optional<Boolean> spendControlReached) {
        public Scope scope() {
            return "codex".equals(limitId) ? Scope.CODEX : Scope.UNCONFIRMED;
        }

        @Override public String toString() { return "Codex meter " + scope(); }
    }

    /** Only a measured, named period can be presented as a remaining percentage. */
    public record Window(int usedPercent, Optional<Duration> duration, Optional<Instant> resetsAt) {
        /** Call on a fresh snapshot only. The number is approximate, including a reported zero. */
        public OptionalInt remainingPercentAt(Instant now) {
            if (duration.isEmpty() || resetsAt.filter(time -> !now.isBefore(time)).isPresent()) {
                return OptionalInt.empty();
            }
            return OptionalInt.of(100 - usedPercent);
        }
    }

    /**
     * Takes ownership of a fresh stdio process, already launched from the pinned binary with
     * a dedicated, player-authorized native profile. The caller must supply the expected
     * ChatGPT user and account/workspace IDs from a trusted registration, never local aliases.
     * Neither ID is sent to the process. The child is closed after this one read.
     */
    public static Snapshot read(Process freshAuthorizedServer, Path expectedCodexHome,
                                String expectedUserId, String expectedAccountId) throws IOException {
        if (freshAuthorizedServer == null) return unknown(Status.NO_CODEX_LOGIN);
        try (var rpc = new CodexStdio(freshAuthorizedServer)) {
            if (!identified(expectedUserId, expectedAccountId)) return unknown(Status.IDENTITY_UNCONFIRMED);
            if (expectedCodexHome == null || !expectedCodexHome.isAbsolute()
                    || !expectedCodexHome.equals(expectedCodexHome.toRealPath())) {
                throw new IOException("Expected a dedicated Codex home");
            }
            String version = Objects.requireNonNullElse(CodexRateLimits.class.getPackage().getImplementationVersion(),
                    "development");
            JsonNode hello = rpc.request("initialize", Map.of("clientInfo",
                    Map.of("name", CLIENT, "title", CLIENT, "version", version)));
            CodexAppServer.verifyUserAgent(hello.path("userAgent").asText(""));
            try {
                if (!expectedCodexHome.equals(Path.of(hello.path("codexHome").asText("")))) {
                    throw new IOException("Codex used a different home");
                }
            } catch (InvalidPathException invalid) {
                throw malformed();
            }
            rpc.send(Map.of("method", "initialized"));
            return read(rpc, expectedUserId, expectedAccountId);
        }
    }

    /** Also usable on an already initialized, trusted, dedicated local channel. */
    static Snapshot read(CodexStdio rpc, String expectedUserId, String expectedAccountId) throws IOException {
        if (!identified(expectedUserId, expectedAccountId)) return unknown(Status.IDENTITY_UNCONFIRMED);
        synchronized (rpc) {
            try {
                Status before = identity(rpc, expectedUserId);
                if (before != Status.READ) return unknown(before);
                if (rpc.nativeAccountChanged()) return unknown(Status.IDENTITY_UNCONFIRMED);
                JsonNode data = rpc.request("account/rateLimits/read", Map.of("excludeResetCreditDetails", true));
                Instant receivedAt = Instant.now();
                if (!expectedAccountId.equals(data.path("accountId").textValue())
                        || identity(rpc, expectedUserId) != Status.READ || rpc.nativeAccountChanged()) {
                    return unknown(Status.IDENTITY_UNCONFIRMED);
                }
                return new Snapshot(Status.READ, receivedAt, flag(data, "ordinaryUsageAllowed"), buckets(data));
            } catch (CodexExchangeException failure) {
                if (failure.reason() == Reason.REJECTED) return unknown(Status.REJECTED);
                throw failure;
            }
        }
    }

    private static boolean identified(String userId, String accountId) {
        return userId != null && !userId.isBlank() && accountId != null && !accountId.isBlank();
    }

    private static Snapshot unknown(Status status) {
        return new Snapshot(status, Instant.now(), Optional.empty(), List.of());
    }

    private static Status identity(CodexStdio rpc, String expectedUserId) throws IOException {
        JsonNode result = rpc.request("account/read", Map.of("refreshToken", false));
        if (!"chatgpt".equals(result.path("account").path("type").textValue())) return Status.NO_CODEX_LOGIN;
        return expectedUserId.equals(result.path("userId").textValue()) ? Status.READ : Status.IDENTITY_UNCONFIRMED;
    }

    private static List<Bucket> buckets(JsonNode data) throws IOException {
        JsonNode legacy = data.path("rateLimits");
        if (!legacy.isObject()) throw malformed();
        if (!data.hasNonNull("rateLimitsByLimitId")) {
            String id = legacy.hasNonNull("limitId") ? checkedId(legacy.get("limitId").textValue()) : "";
            return List.of(bucket(id, legacy));
        }
        JsonNode meters = data.get("rateLimitsByLimitId");
        if (!meters.isObject()) throw malformed();
        var result = new ArrayList<Bucket>();
        for (var entry : meters.properties()) {
            result.add(bucket(checkedId(entry.getKey()), entry.getValue()));
        }
        return result;
    }

    private static String checkedId(String id) throws IOException {
        if (id == null || !LIMIT_ID.matcher(id).matches()) throw malformed();
        return id;
    }

    private static Bucket bucket(String id, JsonNode meter) throws IOException {
        if (!meter.isObject() || (meter.hasNonNull("limitId") && !id.equals(meter.get("limitId").textValue()))) {
            throw malformed();
        }
        var reached = Optional.ofNullable(meter.path("rateLimitReachedType").textValue()).filter(REACHED::contains);
        return new Bucket(id, window(meter, "primary"), window(meter, "secondary"), reached,
                flag(meter, "spendControlReached"));
    }

    private static Optional<Boolean> flag(JsonNode node, String key) throws IOException {
        if (!node.hasNonNull(key)) return Optional.empty();
        if (!node.get(key).isBoolean()) throw malformed();
        return Optional.of(node.get(key).booleanValue());
    }

    private static Optional<Window> window(JsonNode meter, String name) throws IOException {
        if (!meter.hasNonNull(name)) return Optional.empty();
        JsonNode window = meter.get(name);
        long used = number(window.path("usedPercent"));
        if (used < 0 || used > 100) throw malformed();
        try {
            var period = window.hasNonNull("windowDurationMins")
                    ? Optional.of(Duration.ofMinutes(number(window.get("windowDurationMins"))))
                    : Optional.<Duration>empty();
            if (period.isPresent() && !period.get().isPositive()) throw malformed();
            var reset = window.hasNonNull("resetsAt")
                    ? Optional.of(Instant.ofEpochSecond(number(window.get("resetsAt"))))
                    : Optional.<Instant>empty();
            return Optional.of(new Window((int) used, period, reset));
        } catch (ArithmeticException | DateTimeException invalid) {
            throw malformed();
        }
    }

    private static long number(JsonNode node) throws IOException {
        if (!node.isIntegralNumber() || !node.canConvertToLong()) throw malformed();
        return node.longValue();
    }

    private static CodexExchangeException malformed() {
        return new CodexExchangeException(Stage.REPLY, Reason.MALFORMED);
    }
}
