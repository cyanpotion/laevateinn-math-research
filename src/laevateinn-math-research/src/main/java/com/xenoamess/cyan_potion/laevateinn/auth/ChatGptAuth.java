package com.xenoamess.cyan_potion.laevateinn.auth;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * A local ChatGPT registration. Only the renewable grant may survive an interactive desktop session.
 * Call login, accessToken and logout on worker threads.
 */
public final class ChatGptAuth {
    /**
     * Receives one sensitive authorization URL on a worker thread. A retry delivers a fresh URL.
     * Only hand it to the player's chosen local browser or clipboard. Never log or save it.
     */
    @FunctionalInterface
    public interface Browser {
        void open(URI uri) throws IOException, InterruptedException;

        /** Use only when the player explicitly chooses the system browser. */
        static Browser system() {
            return LoopbackLogin::browse;
        }
    }

    /**
     * Private local identity. The device sign-in check uses label (email when available).
     * The player's display name is never an identity check or a grant of plan access.
     */
    public record Account(@JsonIgnore String label, boolean planEnabled, @JsonIgnore String displayName) {
        public Account(String label, boolean planEnabled) {
            this(label, planEnabled, null);
        }

        public Account {
            displayName = singleLine(displayName);
            if (displayName.isEmpty()) displayName = singleLine(label);
        }

        private static String singleLine(String value) {
            return value == null ? "" : value.replaceAll("\\p{Cf}", "")
                    .replaceAll("[\\p{Cc}\\p{Cs}\\p{Z}]+", " ").strip();
        }

        @Override public String toString() { return "ChatGPT account"; }
    }

    /** A locally generated recovery hint. Never pass provider text, paths or URLs here. */
    public static sealed class LoginFailure extends IOException permits OpenAiOidc.InvalidGrant {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        LoginFailure(String message) {
            super(message);
        }

        static LoginFailure authorization(String code) {
            return authorization(code, "浏览器未授予有效权限，请核对账号及工作区。");
        }

        static LoginFailure authorization(String code, String fallback) {
            return new LoginFailure(switch (code) {
                case "access_denied" -> "已取消 ChatGPT 授权。需要时可重新登录。";
                case "subscription_sharing_user_not_eligible" ->
                        "当前账号未满足方案用量资格。请核对 ChatGPT 账号和工作区权限。";
                case "invalid_scope", "chatpass_v2_scope_not_authorized" ->
                        "本次请求的授权范围未获准。请在账号管理中核对方案权限。";
                case "invalid_client", "unauthorized_client" -> "请检查 ChatGPT 客户端的注册配置。";
                case "server_error", "temporarily_unavailable", "subscription_sharing_user_unavailable" ->
                        "ChatGPT 授权服务暂时不可用，请稍后重试。";
                case "invalid_request", "invalid_target", "unsupported_grant_type" ->
                        "授权请求格式或资源地址未获接受，请检查客户端配置。";
                case "unsupported_country_region_territory" -> "服务在当前地区不可用，请核对支持范围。";
                case "chatpass_v2_invalid_authorization_context" -> "当前授权上下文无效，请核对账号及工作区。";
                default -> fallback;
            });
        }
    }

    private record Registration(String host, String client, String subjectHash) {}

    /** Only an automatic paper stage can reserve time for a long native turn. */
    public enum TokenUse { STANDARD, RESEARCH }

    private record Session(Account account, String client, Set<String> scopes, String access, String refresh,
                           Instant expiry, long researchLeadSeconds, Object generation) {
        Session(Account account, String client, Set<String> scopes, String access, String refresh,
                Instant issued, long lifetime) {
            // The native process keeps its launch environment for the whole turn. Reserve up to
            // 45 minutes, leaving the first 15 minutes of a fresh grant alone where possible.
            this(account, client, scopes, access, refresh, issued.plusSeconds(lifetime),
                    Math.clamp(lifetime - 15 * 60L, 60L, 45 * 60L), new Object());
        }

        boolean needsRenewal(Instant now, TokenUse use) {
            if (refresh == null) return !expiry.isAfter(now);
            long lead = use == TokenUse.RESEARCH ? researchLeadSeconds : 60;
            return expiry.isBefore(now.plusSeconds(lead));
        }

        @Override
        public String toString() {
            return "ChatGPT session";
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path registration;
    private final Browser injectedBrowser;
    private final OpenAiOidc oidc;
    private final InstantSource clock;
    /** No bearer token, ID token or browser data is serialized. */
    private record Renewal(int version, Registration binding, String label, Set<String> scopes, String refresh,
                           String displayName) {
        @Override public String toString() { return "ChatGPT renewal"; }
    }

    private final boolean remember;
    private SessionVault vault;
    private Registration binding;
    private boolean disconnected;
    private volatile boolean restoreBusy;
    private volatile boolean stored;
    private volatile Session session;
    private Thread pending;
    private LoopbackLogin pendingFlow;

    /** Use a private local state directory outside the research library. No I/O until login. */
    public ChatGptAuth(Path stateDirectory) {
        this(stateDirectory, null);
    }

    /** Routes OIDC requests through the session selector. The browser and loopback listener remain separate. */
    public ChatGptAuth(Path stateDirectory, ProxySelector proxy) {
        this(stateDirectory, proxy, false);
    }

    ChatGptAuth(Path directory, Browser browser, URI server) {
        this(directory, browser, server, null);
    }

    /** Opt in to protected storage only on a player's own desktop, never for automation. */
    public ChatGptAuth(Path directory, ProxySelector proxy, boolean remember) {
        this(directory, null, URI.create(OpenAiOidc.ISSUER), proxy, remember);
    }

    ChatGptAuth(Path directory, Browser browser, URI server, ProxySelector proxy) {
        this(directory, browser, server, proxy, false);
    }

    ChatGptAuth(Path directory, Browser browser, URI server, ProxySelector proxy, boolean remember) {
        this(directory, browser, server, proxy, remember, InstantSource.system());
    }

    ChatGptAuth(Path directory, Browser browser, URI server, ProxySelector proxy, boolean remember, InstantSource clock) {
        this.clock = java.util.Objects.requireNonNull(clock);
        this.remember = remember;
        registration = directory.toAbsolutePath().normalize().resolve("chatgpt-registration.json");
        injectedBrowser = browser;
        oidc = proxy == null ? new OpenAiOidc(server) : new OpenAiOidc(server, proxy);
    }

    /** Reads the current sign-in state without blocking the UI on a network request. */
    public Optional<Account> account() {
        return Optional.ofNullable(session).map(Session::account);
    }

    /** Last local lock conflict. Reading the hint neither probes the vault nor waits for a refresh. */
    public boolean restoreBusy() {
        return restoreBusy;
    }

    private SessionVault openVault() throws IOException {
        try {
            return new SessionVault(registration.getParent());
        } catch (SessionVault.Busy occupied) {
            restoreBusy = true;
            throw new LoginFailure(occupied.getMessage());
        } catch (IOException | RuntimeException unavailable) {
            throw new LoginFailure("此账号的登录存储不可用。");
        }
    }

    /** No network traffic. Selection and all permission to send research must be given afresh. */
    public synchronized boolean restore() {
        if (disconnected || !remember || pending != null || session != null) return false;
        restoreBusy = false;
        if (!Files.isRegularFile(registration, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
        try {
            Registration saved = readRegistration();
            if (saved.client() == null) return false;
            vault = openVault();
            var renewal = vault.load(saved.host(), saved.client(), saved.subjectHash());
            if (renewal.isEmpty()) return false;
            byte[] encoded = renewal.get();
            try {
                Renewal data = JSON.readValue(encoded, Renewal.class);
                if (data == null || data.version() != 1 || !saved.equals(data.binding())
                        || data.label() == null || data.label().isBlank()
                        || data.refresh() == null || data.refresh().isBlank()) return false;
                Set<String> scopes = Set.copyOf(data.scopes());
                binding = saved;
                // Earlier protected renewals contain only the label.
                Account identity = new Account(data.label(), scopes.contains("chatgpt.tokens.use.direct"),
                        data.displayName());
                session = new Session(identity, saved.client(), scopes, null, data.refresh(), Instant.EPOCH, 0);
                stored = true;
                return true;
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        } catch (IOException | RuntimeException unavailable) {
            // Damage, a different OS user, or a locked keyring must never imply a signed-in user.
            return false;
        } finally {
            if (session == null) releaseVault();
        }
    }

    /** Whether the current grant can be recovered after this window closes. No I/O on the paint path. */
    public boolean remembered() {
        return stored && session != null;
    }

    private void releaseVault() {
        if (vault != null) vault.close();
        vault = null;
        binding = null;
        stored = false;
    }

    private boolean eraseRenewal() {
        stored = false;
        if (vault == null || binding == null) return true;
        try {
            vault.clear(binding.host(), binding.client(), binding.subjectHash());
            return true;
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    private void keepRenewal(Session next) {
        if (vault == null || binding == null) return;
        if (next.refresh() == null) {
            eraseRenewal();
            return;
        }
        try {
            byte[] encoded = JSON.writeValueAsBytes(new Renewal(1, binding, next.account().label(),
                    next.scopes(), next.refresh(), next.account().displayName()));
            try {
                vault.save(binding.host(), binding.client(), binding.subjectHash(), encoded);
                stored = true;
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        } catch (IOException | RuntimeException unavailable) {
            // Never retry a superseded refresh token, or fall back to storing plaintext.
            eraseRenewal();
        }
    }

    /** Only for a preconfigured browser. Desktop callers must choose a handler for each login. */
    public Account login() throws IOException, InterruptedException {
        return loginWith(injectedBrowser);
    }

    /** Use this handler for this sign-in only. Interrupt the caller to cancel a pending login. */
    public Account loginWith(Browser browser) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (browser == null) throw new LoginFailure("请先选择 ChatGPT 登录方式。");
        LoopbackLogin flow;
        synchronized (this) {
            if (disconnected) throw new InterruptedException();
            if (pending != null) {
                throw new IOException("正在等待 ChatGPT 登录。");
            }
            restoreBusy = false;
            pendingFlow = flow = new LoopbackLogin();
            pending = Thread.currentThread();
        }
        try {
            Registration saved = load();
            synchronized (this) {
                flow.checkActive();
                if (remember && vault == null) {
                    vault = openVault();
                    if (!saved.equals(readRegistration())) throw new LoginFailure("本机账号已变更，请重新登录。");
                }
            }
            String client = saved.client();
            boolean consent = account().map(a -> !a.planEnabled()).orElse(false);
            for (int attempt = 0; ; attempt++) {
                var grant = flow.authorize(browser, saved.host(), client, consent);
                flow.checkActive();
                client = grant.get("client_id");
                JsonNode tokens;
                try {
                    tokens = oidc.token(grant);
                } catch (OpenAiOidc.InvalidGrant e) {
                    if (attempt == 0) {
                        synchronized (this) {
                            flow.checkActive();
                            pendingFlow = flow = new LoopbackLogin();
                        }
                        continue; // Fresh PKCE and code, preserving the issued client.
                    }
                    throw e;
                }
                flow.checkActive();
                var identity = oidc.verify(required(tokens, "id_token"), client, flow.nonce);
                String hash = LoopbackLogin.digest(saved.host() + ":" + identity.subject());
                if (saved.client() != null && !hash.equals(saved.subjectHash())) {
                    throw new LoginFailure("登录账号与原注册不一致。请在浏览器中选择原账号，或在账号管理中添加新账号。");
                }
                String email = identity.email();
                // Do not turn a malformed address into a match for another device login.
                boolean hasEmail = email != null && !email.isBlank() && email.equals(Account.singleLine(email));
                String label = hasEmail ? email : "ChatGPT " + hash.substring(0, 8);
                String name = Account.singleLine(identity.name());
                if (name.isEmpty()) name = hasEmail ? email : identity.subject();
                var next = readSession(tokens, label, name, client, null);
                synchronized (this) {
                    flow.checkActive();
                    var verified = new Registration(saved.host(), client, hash);
                    if (saved.client() == null) save(verified);
                    binding = verified;
                    keepRenewal(next);
                    session = next;
                    return next.account();
                }
            }
        } finally {
            synchronized (this) {
                if (pending == Thread.currentThread()) {
                    pending = null;
                    pendingFlow = null;
                    if (session == null) releaseVault();
                }
            }
        }
    }

    /**
     * An idle native process cannot replace its launch environment. The check keeps only
     * a generation marker, never the issued token or its refresh grant. No I/O or renewal.
     */
    public BooleanSupplier tokenValidity(String issued) {
        return tokenValidity(issued, TokenUse.STANDARD);
    }

    public BooleanSupplier tokenValidity(String issued, TokenUse use) {
        var original = session;
        if (original == null || issued == null || !issued.equals(original.access()) || !original.account().planEnabled())
            return () -> false;
        Object generation = original.generation();
        return () -> {
            var live = session;
            return live != null && live.generation() == generation && !live.needsRenewal(clock.instant(), use);
        };
    }

    /** Returns a bearer token only for a plan-enabled account. Never log or persist it. */
    public String accessToken() throws IOException, InterruptedException {
        return accessTokenFor(TokenUse.STANDARD);
    }

    public synchronized String accessTokenFor(TokenUse use) throws IOException, InterruptedException {
        if (session == null || !session.account().planEnabled()) {
            throw new IOException("请先登录并授权使用 ChatGPT 方案。");
        }
        if (session.needsRenewal(clock.instant(), use)) {
            if (session.refresh() == null) {
                session = null;
                releaseVault();
                throw new OpenAiOidc.InvalidGrant();
            }
            try {
                var response = oidc.token(Map.of("grant_type", "refresh_token", "client_id", session.client(),
                        "resource", OpenAiOidc.RESOURCE, "refresh_token", session.refresh()));
                session = readSession(response, session.account().label(), session.account().displayName(),
                        session.client(), session);
                keepRenewal(session);
            } catch (OpenAiOidc.InvalidGrant e) {
                session = null;
                eraseRenewal();
                releaseVault();
                throw e;
            }
            if (!session.account().planEnabled()) {
                throw new LoginFailure("已登录，但方案权限已停用。请在账号管理中点击「授权方案」。");
            }
        }
        return session.access();
    }

    private void cancelLogin() {
        if (pending != null) {
            pendingFlow.cancel();
            pending.interrupt();
        }
    }

    /** Closing the desktop discards the in-memory access token without revoking a remembered grant. */
    public synchronized void disconnect() {
        disconnected = true;
        restoreBusy = false;
        cancelLogin();
        session = null;
        releaseVault();
    }

    /** Explicit sign-out revokes this registration only, then removes its local renewal. */
    public synchronized boolean logout() {
        restoreBusy = false;
        cancelLogin();
        Session previous = session;
        session = null;
        boolean remote;
        boolean local;
        try {
            remote = revoke(previous);
        } finally {
            // Interruptible I/O would otherwise skip local deletion on an interrupted revocation.
            boolean interrupted = Thread.interrupted();
            try {
                local = eraseRenewal();
                releaseVault();
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
        return remote && local;
    }

    private boolean revoke(Session previous) {
        if (previous == null) return true;
        try {
            return previous.refresh() != null && oidc.revoke(previous.client(), previous.refresh());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @FunctionalInterface
    public interface LocalDeletion {
        /** Recheck the reviewed roster after acquiring the registration lock. */
        default void check() throws IOException {}
        void remove() throws IOException;
    }

    /**
     * Clear this registration's renewal even if this window did not opt into restoration.
     * Keep the registration locked through the roster change. Revoke a live grant afterwards
     * on a best-effort basis, without reading or refreshing any dormant credentials.
     */
    public synchronized void delete(LocalDeletion remove) throws IOException {
        if (pending != null) throw new LoginFailure("正在等待 ChatGPT 登录。");
        restoreBusy = false;
        Session previous = null;
        try (var temporary = vault == null ? openVault() : null) {
            remove.check();
            Registration saved = readRegistration();
            if (binding != null && !binding.equals(saved)) {
                throw new LoginFailure("本机账号已变更，请重新登录。");
            }
            if (saved.client() != null) {
                var locked = vault == null ? temporary : vault;
                try {
                    locked.clear(saved.host(), saved.client(), saved.subjectHash());
                } catch (IOException | RuntimeException unavailable) {
                    throw new LoginFailure("无法清除此账号的本机登录记录，请重试。");
                }
            }
            previous = session;
            session = null;
            stored = false;
            try {
                remove.remove();
            } finally {
                releaseVault();
            }
        } finally {
            revoke(previous);
        }
    }

    private Session readSession(JsonNode data, String label, String displayName, String client, Session previous)
            throws IOException {
        long lifetime = data.path("expires_in").asLong();
        if (!"Bearer".equalsIgnoreCase(required(data, "token_type")) || lifetime <= 0 || lifetime > Integer.MAX_VALUE) {
            throw new IOException("ChatGPT 令牌类型或有效期不正确。");
        }
        Set<String> scopes = data.has("scope")
                ? Set.copyOf(Arrays.asList(data.path("scope").asText("").strip().split("\\s+")))
                : previous == null ? Set.of() : previous.scopes();
        // Desktop approvals pin this instance. Only an unchanged refresh of the same grant keeps it.
        // Every browser login supplies null, even for the same registration and display name.
        Account grant = previous != null && previous.client().equals(client)
                && previous.account().label().equals(label) && previous.scopes().equals(scopes)
                ? previous.account() : new Account(label, scopes.contains("chatgpt.tokens.use.direct"), displayName);
        String refresh = data.has("refresh_token") ? required(data, "refresh_token")
                : previous == null ? null : previous.refresh();
        return new Session(grant, client, scopes, required(data, "access_token"),
                refresh, clock.instant(), lifetime);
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
        return readRegistration();
    }

    private Registration readRegistration() throws IOException {
        Registration saved;
        try (var input = Files.newInputStream(registration, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            saved = JSON.readValue(input, Registration.class);
        } catch (IOException | SecurityException e) {
            throw new LoginFailure("无法读取 ChatGPT 本机注册记录。请检查记录和目录权限后重新登录。");
        }
        if (saved == null || saved.host() == null || !saved.host().startsWith("urn:uuid:")
                || (saved.client() == null) != (saved.subjectHash() == null)
                || (saved.client() != null && (saved.client().isBlank() || "dynamic_agent_client".equals(saved.client())
                    || saved.subjectHash().isBlank()))) {
            throw new LoginFailure("ChatGPT 本机注册记录损坏。请检查本机记录后重新登录。");
        }
        return saved;
    }

    private void save(Registration value) throws IOException {
        try {
            Files.createDirectories(registration.getParent());
            Path staged = Files.createTempFile(registration.getParent(), ".registration-", ".tmp");
            try {
                JSON.writeValue(staged.toFile(), value);
                Files.move(staged, registration, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(staged);
            }
        } catch (IOException | SecurityException e) {
            throw new LoginFailure("无法保存 ChatGPT 本机注册记录。请检查目录权限和磁盘空间后重新登录。");
        }
    }
}
