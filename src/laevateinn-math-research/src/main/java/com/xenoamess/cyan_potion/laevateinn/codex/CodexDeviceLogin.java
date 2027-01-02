package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * A single approved operation in a fresh, ephemeral Codex process. Codex owns the
 * credentials and their renewal. The subscription bearer never participates in this flow.
 */
public final class CodexDeviceLogin {
    private static final String DEVICE = "chatgptDeviceCode";
    private static final String VERIFICATION_URL = "https://auth.openai.com/codex/device";
    private static final Pattern USER_CODE = Pattern.compile("[A-Z0-9]{3,8}-[A-Z0-9]{3,8}");
    private static final Pattern EMAIL = Pattern.compile(
            "([a-zA-Z0-9])[a-zA-Z0-9.!#$%&'*+/=?^_\u0060{|}~-]{0,63}@([a-zA-Z0-9])[a-zA-Z0-9.-]{0,251}");
    private static final Set<String> PLANS = Set.of("free", "go", "plus", "pro", "prolite", "promax", "team",
            "self_serve_business_prolite", "self_serve_business_usage_based", "business", "ent26", "hc_consumption",
            "law", "finserv", "enterprise_cbp_automation", "enterprise_cbp_usage_based", "enterprise", "edu",
            "edu_plus", "edu_pro", "sci", "sci_plus");
    private final Consumer<Code> show;
    private final Predicate<Account> confirm;

    /** Display privately on the desktop only. Clear on receiving null, even after failure. */
    public record Code(String verificationUrl, String userCode) {
        @Override public String toString() { return "Codex device login"; }
    }

    /** No unfiltered server strings, login links, workspace names or identifiers reach the UI. */
    public record Account(String maskedEmail, String planType) {
        @Override public String toString() { return "Codex account"; }
    }

    public CodexDeviceLogin(Consumer<Code> show, Predicate<Account> confirm) {
        this.show = Objects.requireNonNull(show);
        this.confirm = Objects.requireNonNull(confirm);
    }

    /** Call on the operation's worker thread. Approval is checked before and after user interaction. */
    void login(CodexStdio rpc, BooleanSupplier authorized) throws IOException {
        login(rpc, authorized, null, false);
    }

    /** For existing conversation context, also require the previously verified subscription email. */
    void login(CodexStdio rpc, BooleanSupplier authorized, String expectedEmail) throws IOException {
        login(rpc, authorized, expectedEmail, true);
    }

    private void login(CodexStdio rpc, BooleanSupplier authorized, String expectedEmail, boolean bound)
            throws IOException {
        Pending pending = rpc.deviceLogin;
        String id = null;
        boolean accepted = false;
        try {
            requireActive(rpc, authorized);
            if (bound && (expectedEmail == null || !EMAIL.matcher(expectedEmail).matches())) throw failed();
            if (!read(rpc).isNull()) throw failed();
            requireActive(rpc, authorized);
            pending.begin();
            JsonNode reply = rpc.request("account/login/start", Map.of("type", DEVICE));
            String loginId = reply.path("loginId").asText("");
            if (!DEVICE.equals(reply.path("type").textValue()) || loginId.length() != 36
                    || !UUID.fromString(loginId).toString().equals(loginId)) throw failed();
            id = loginId;
            String value = reply.path("userCode").asText("");
            if (!VERIFICATION_URL.equals(reply.path("verificationUrl").textValue())
                    || !USER_CODE.matcher(value).matches()) throw failed();
            requireActive(rpc, authorized);
            try {
                show.accept(new Code(VERIFICATION_URL, value));
                pending.await(rpc, id, authorized);
            } finally {
                show.accept(null);
            }
            id = null;
            requireActive(rpc, authorized);
            JsonNode account = read(rpc);
            if (!"chatgpt".equals(account.path("type").textValue())) throw failed();
            String address = account.path("email").asText("");
            var email = EMAIL.matcher(address);
            if (!email.matches() || expectedEmail != null && !expectedEmail.equalsIgnoreCase(address)) throw failed();
            String plan = account.path("planType").asText("");
            var display = new Account(email.group(1) + "***@" + email.group(2) + "***",
                    PLANS.contains(plan) ? plan : "unknown");
            requireActive(rpc, authorized);
            if (!confirm.test(display)) throw failed();
            requireActive(rpc, authorized);
            accepted = true;
        } catch (RuntimeException invalid) {
            throw failed();
        } finally {
            if (!accepted) {
                try {
                    if (id != null && rpc.connected() && !Thread.currentThread().isInterrupted()) {
                        rpc.request("account/login/cancel", Map.of("loginId", id));
                    }
                } catch (IOException | RuntimeException ignored) {
                    // Closing the owned process also terminates its device-code poll.
                } finally {
                    rpc.close();
                }
            }
        }
    }

    private static JsonNode read(CodexStdio rpc) throws IOException {
        JsonNode result = rpc.request("account/read", Map.of("refreshToken", false));
        if (!result.path("requiresOpenaiAuth").booleanValue()) throw failed();
        return result.path("account");
    }

    private static IOException failed() {
        return new IOException("Codex device authorization unavailable");
    }

    private static void requireActive(CodexStdio rpc, BooleanSupplier authorized) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        if (!rpc.connected() || rpc.nativeAccountChanged() || !authorized.getAsBoolean()) throw failed();
    }

    /** Keep login notifications out of turn queues. A native account switch retires this connection. */
    static final class Pending {
        private boolean active, ready, closed;
        private String completed;

        synchronized void begin() throws IOException {
            if (active || closed) throw failed();
            active = true;
        }

        synchronized boolean handle(String method, JsonNode params) throws IOException {
            if (!active) return false;
            if ("account/login/completed".equals(method)) {
                if (completed != null || !params.path("success").booleanValue() || params.hasNonNull("error")
                        || !params.path("loginId").isTextual()) throw failed();
                completed = params.get("loginId").textValue();
            } else if ("account/updated".equals(method)) {
                if (!"chatgpt".equals(params.path("authMode").textValue())) throw failed();
                if ("workspaceRoutingReady".equals(params.path("reason").textValue())) return true;
                if (ready || completed == null || params.hasNonNull("reason")) throw failed();
                ready = true;
            } else {
                if (CodexServiceActivity.identityChanged(method, params)) throw failed();
                return false;
            }
            notifyAll();
            return true;
        }

        void await(CodexStdio rpc, String id, BooleanSupplier authorized) throws IOException {
            long deadline = System.nanoTime() + Duration.ofMinutes(15).toNanos();
            while (System.nanoTime() - deadline < 0) {
                requireActive(rpc, authorized);
                synchronized (this) {
                    if (closed || completed != null && !id.equals(completed)) throw failed();
                    if (ready) return;
                    try {
                        wait(200);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException();
                    }
                }
            }
            throw failed();
        }

        synchronized void close() {
            closed = true;
            completed = null;
            notifyAll();
        }
    }
}
