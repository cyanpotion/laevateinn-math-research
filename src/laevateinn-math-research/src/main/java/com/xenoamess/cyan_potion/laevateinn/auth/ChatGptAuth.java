package com.xenoamess.cyan_potion.laevateinn.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A local ChatGPT registration. Tokens live only in this process.
 * Call login, accessToken and logout on worker threads.
 */
public final class ChatGptAuth {
    /** Verified identity for display and the independently granted permission to use the plan. */
    public record Account(String label, boolean planEnabled) {}

    private record Registration(String host, String client, String subjectHash) {}

    private record Session(Account account, String client, String access, String refresh, Instant expiry) {
        @Override
        public String toString() {
            return "ChatGPT session";
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path registration;
    private final LoopbackLogin.Browser browser;
    private final OpenAiOidc oidc;
    private volatile Session session;
    private Thread pending;

    /** Use a private local state directory outside the research library. No I/O until login. */
    public ChatGptAuth(Path stateDirectory) {
        this(stateDirectory, LoopbackLogin::browse, URI.create(OpenAiOidc.ISSUER));
    }

    ChatGptAuth(Path directory, LoopbackLogin.Browser browser, URI server) {
        registration = directory.toAbsolutePath().resolve("chatgpt-registration.json");
        this.browser = browser;
        oidc = new OpenAiOidc(server);
    }

    /** Reads the current sign-in state without blocking the UI on a network request. */
    public Optional<Account> account() {
        return Optional.ofNullable(session).map(Session::account);
    }

    /** Start a fresh browser flow. Interrupt the caller to cancel a pending login. */
    public Account login() throws IOException, InterruptedException {
        synchronized (this) {
            if (pending != null) {
                throw new IOException("正在等待 ChatGPT 登录。");
            }
            pending = Thread.currentThread();
        }
        try {
            Registration saved = load();
            String client = saved.client();
            boolean consent = account().map(a -> !a.planEnabled()).orElse(false);
            for (int attempt = 0; ; attempt++) {
                var flow = new LoopbackLogin();
                var grant = flow.authorize(browser, saved.host(), client, consent);
                client = grant.get("client_id");
                JsonNode tokens;
                try {
                    tokens = oidc.token(grant);
                } catch (OpenAiOidc.InvalidGrant e) {
                    if (attempt == 0) {
                        continue; // Fresh PKCE and code, preserving the issued client.
                    }
                    throw e;
                }
                var identity = oidc.verify(required(tokens, "id_token"), client, flow.nonce);
                String hash = LoopbackLogin.digest(saved.host() + ":" + identity.subject());
                if (saved.client() != null && !hash.equals(saved.subjectHash())) {
                    throw new IOException("ChatGPT 账号与原注册不一致。");
                }
                String email = identity.email();
                String label = email == null || email.isBlank() ? "ChatGPT " + hash.substring(0, 8) : email;
                var next = readSession(tokens, label, client, null);
                synchronized (this) {
                    if (pending != Thread.currentThread() || Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException();
                    }
                    if (saved.client() == null) {
                        save(new Registration(saved.host(), client, hash));
                    }
                    session = next;
                    return next.account();
                }
            }
        } finally {
            synchronized (this) {
                if (pending == Thread.currentThread()) {
                    pending = null;
                }
            }
        }
    }

    /** Returns a bearer token only for a plan-enabled account. Never log or persist it. */
    public synchronized String accessToken() throws IOException, InterruptedException {
        if (session == null || !session.account().planEnabled()) {
            throw new IOException("请先登录并授权使用 ChatGPT 方案。");
        }
        if (session.expiry().isBefore(Instant.now().plusSeconds(60))) {
            if (session.refresh() == null) {
                if (session.expiry().isAfter(Instant.now())) {
                    return session.access();
                }
                session = null;
                throw new OpenAiOidc.InvalidGrant();
            }
            try {
                var response = oidc.token(Map.of("grant_type", "refresh_token", "client_id", session.client(),
                        "resource", OpenAiOidc.RESOURCE, "refresh_token", session.refresh()));
                session = readSession(response, session.account().label(), session.client(), session);
            } catch (OpenAiOidc.InvalidGrant e) {
                session = null;
                throw e;
            }
            if (!session.account().planEnabled()) {
                throw new IOException("ChatGPT 方案权限已停用。");
            }
        }
        return session.access();
    }

    /** Cancels pending login and clears local tokens. False means remote revocation is unconfirmed. */
    public synchronized boolean logout() {
        if (pending != null) {
            pending.interrupt();
        }
        Session previous = session;
        session = null;
        if (previous == null || previous.refresh() == null) {
            return true;
        }
        try {
            return oidc.revoke(previous.client(), previous.refresh());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static Session readSession(JsonNode data, String label, String client, Session previous) throws IOException {
        long lifetime = data.path("expires_in").asLong();
        if (!"Bearer".equalsIgnoreCase(required(data, "token_type")) || lifetime <= 0 || lifetime > Integer.MAX_VALUE) {
            throw new IOException("ChatGPT 令牌类型或有效期不正确。");
        }
        boolean enabled = data.has("scope")
                ? Arrays.asList(data.path("scope").asText("").split("\\s+")).contains("chatgpt.tokens.use.direct")
                : previous != null && previous.account().planEnabled();
        String refresh = data.has("refresh_token") ? required(data, "refresh_token")
                : previous == null ? null : previous.refresh();
        return new Session(new Account(label, enabled), client, required(data, "access_token"),
                refresh, Instant.now().plusSeconds(lifetime));
    }

    private static String required(JsonNode data, String field) throws IOException {
        String value = data.path(field).textValue();
        if (value == null || value.isBlank()) {
            throw new IOException("ChatGPT 令牌响应不完整。");
        }
        return value;
    }

    private Registration load() throws IOException {
        if (Files.notExists(registration)) {
            var fresh = new Registration("urn:uuid:" + UUID.randomUUID(), null, null);
            save(fresh);
            return fresh;
        }
        Registration saved = JSON.readValue(registration.toFile(), Registration.class);
        if (saved == null || saved.host() == null || !saved.host().startsWith("urn:uuid:")
                || (saved.client() == null) != (saved.subjectHash() == null)
                || "dynamic_agent_client".equals(saved.client())) {
            throw new IOException("ChatGPT 本机注册记录损坏。");
        }
        return saved;
    }

    private void save(Registration value) throws IOException {
        Files.createDirectories(registration.getParent());
        Path staged = Files.createTempFile(registration.getParent(), ".registration-", ".tmp");
        try {
            JSON.writeValue(staged.toFile(), value);
            Files.move(staged, registration, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
