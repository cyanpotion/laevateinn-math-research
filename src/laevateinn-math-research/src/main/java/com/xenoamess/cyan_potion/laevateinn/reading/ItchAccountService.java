package com.xenoamess.cyan_potion.laevateinn.reading;

import com.xenoamess.cyan_potion.laevateinn.auth.ItchSessionVault;

import java.awt.Desktop;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

import static java.nio.charset.StandardCharsets.UTF_8;

/** One player's itch.io connection. Call connect and disconnect on a worker, cancel from the UI. */
public final class ItchAccountService implements AutoCloseable {
    public enum Reason { UNCONFIGURED, BROWSER, CALLBACK, DENIED, TIMEOUT, AUTHORIZATION, PROFILE, STORAGE, REVOKE }

    /** A localized UI can use the stage without inspecting any third-party diagnostic. */
    public static final class Failure extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;
        private final Reason reason;

        Failure(Reason reason) {
            super("itch.io " + reason);
            this.reason = reason;
        }

        public Reason reason() { return reason; }
    }

    private final ItchOAuth oauth;
    private final ItchLogin.Browser browser;
    private final Duration timeout;
    private final Path profile;
    private volatile ItchOAuth.Session session;
    private volatile Thread pending;
    private volatile boolean remembered;
    private volatile boolean cancelled;
    private boolean closed;
    private boolean disconnecting;
    private ItchSessionVault vault;

    /** Memory-only connection for a client without a private desktop profile. */
    public ItchAccountService() {
        this(null, ProxySelector.getDefault());
    }

    /** A profile enables optional protected storage. Construction never unlocks it or contacts itch.io. */
    public ItchAccountService(Path profile, ProxySelector network) {
        this(profile, network, clientId(), ItchOAuth.API, link -> Desktop.getDesktop().browse(link), Duration.ofMinutes(10));
    }

    ItchAccountService(Path profile, ProxySelector network, String clientId, URI api,
                       ItchLogin.Browser browser, Duration timeout) {
        this.profile = profile;
        this.oauth = new ItchOAuth(clientId, network, api);
        this.browser = browser;
        this.timeout = timeout;
        remembered = hasRecord();
    }

    private static String clientId() {
        String client = System.getenv("LAEVATEINN_ITCH_CLIENT_ID");
        if (client != null && !client.isBlank()) return client.strip();
        try (var in = ItchAccountService.class.getResourceAsStream("/itch-oauth-client-id.txt")) {
            return in == null ? "" : new String(in.readAllBytes(), UTF_8).strip();
        } catch (IOException unavailable) {
            return "";
        }
    }

    private boolean hasRecord() {
        try {
            return profile != null && ItchSessionVault.present(profile);
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    public boolean configured() { return oauth.clientId.matches("[A-Za-z0-9._~-]+"); }
    public boolean connected() { return session != null; }
    public boolean connecting() { return pending != null; }
    public boolean remembered() { return remembered; }

    public String username() {
        var current = session;
        return current == null ? "" : current.username();
    }

    public long accountId() {
        var current = session;
        return current == null ? 0 : current.id();
    }

    /** Only pass this value to the itch.io API. Never include it in logs or UI state. */
    public String accessToken() {
        var current = session;
        if (current == null) throw new IllegalStateException("itch.io");
        return current.token();
    }

    public void connect() throws Failure, InterruptedException {
        connect(false);
    }

    /** Recheck a previously saved login first. Only an explicit opt-in saves a new grant. */
    public void connect(boolean remember) throws Failure, InterruptedException {
        synchronized (this) {
            if (closed || disconnecting || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (!configured()) throw new Failure(Reason.UNCONFIGURED);
            if (session != null) return;
            if (pending != null) throw new Failure(Reason.AUTHORIZATION);
            pending = Thread.currentThread();
            cancelled = false;
        }
        boolean uncommittedSave = false;
        try {
            var next = restore();
            if (next == null) {
                checkActive();
                String grant = new ItchLogin().authorize(oauth.clientId, browser, timeout);
                checkActive();
                String token = oauth.exchange(grant);
                checkActive();
                next = oauth.profile(token);
                if (next == null) throw new Failure(Reason.PROFILE);
                checkActive();
                if (remember && profile != null) uncommittedSave = save(token);
            }
            synchronized (this) {
                checkActive();
                session = next;
                uncommittedSave = false;
            }
        } catch (Failure failure) {
            checkActive();
            throw failure;
        } catch (IOException | RuntimeException unavailable) {
            checkActive();
            throw new Failure(Reason.STORAGE);
        } finally {
            if (uncommittedSave) {
                // A cancellation may race with unlocking the desktop keyring.
                Thread.interrupted();
                try {
                    vault.clear();
                } catch (IOException | RuntimeException unavailable) {
                    // Probe the actual marker so a failed erasure remains visible to the player.
                }
                remembered = hasRecord();
            }
            synchronized (this) {
                pending = null;
                if (session == null) release();
                notifyAll();
            }
        }
    }

    private ItchOAuth.Session restore() throws IOException, InterruptedException {
        remembered = profile != null && ItchSessionVault.present(profile);
        if (!remembered) return null;
        vault = new ItchSessionVault(profile, oauth.clientId);
        String token = vault.load();
        checkActive();
        if (!token.isEmpty()) {
            var restored = oauth.profile(token);
            if (restored != null) return restored;
            vault.clear();
        }
        release();
        remembered = false;
        return null;
    }

    private boolean save(String token) throws IOException {
        if (vault == null) vault = new ItchSessionVault(profile, oauth.clientId);
        // A different window might have saved another account during the browser round trip.
        if (ItchSessionVault.present(profile)) throw new Failure(Reason.STORAGE);
        try {
            vault.save(token);
            remembered = true;
            return true;
        } catch (IOException | RuntimeException unavailable) {
            // No plaintext fallback. The UI distinguishes a one-time session from a saved one.
            release();
            return false;
        }
    }

    private void checkActive() throws InterruptedException {
        if (cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    /** Interrupt browser waiting or a network request. A late callback cannot install a session. */
    public synchronized void cancel() {
        if (pending != null && session == null) {
            cancelled = true;
            pending.interrupt();
        }
    }

    /** Forget locally before the revocation request, even for a remembered login that was never restored. */
    public void disconnect() throws Failure, InterruptedException {
        synchronized (this) {
            if (closed || disconnecting) return;
            disconnecting = true;
            cancel();
        }
        try {
            String token;
            synchronized (this) {
                while (pending != null) wait();
                token = session == null ? "" : session.token();
                session = null;
            }
            boolean storageFailure = false;
            if (remembered) {
                try {
                    if (vault == null) vault = new ItchSessionVault(profile, oauth.clientId);
                    if (token.isEmpty()) {
                        try {
                            token = vault.load();
                        } catch (IOException | RuntimeException unreadable) {
                            storageFailure = true;
                        }
                    }
                    vault.clear();
                } catch (IOException | RuntimeException unavailable) {
                    storageFailure = true;
                } finally {
                    remembered = hasRecord();
                }
            }
            if (ItchOAuth.valid(token)) oauth.revoke(token);
            if (storageFailure) throw new Failure(Reason.STORAGE);
        } finally {
            synchronized (this) {
                if (pending == null) release();
                disconnecting = false;
            }
        }
    }

    private void release() {
        if (vault != null) vault.close();
        vault = null;
    }

    /** Window close keeps explicitly remembered access. Only disconnect revokes it. */
    @Override public synchronized void close() {
        closed = true;
        if (!disconnecting) session = null;
        cancel();
        if (pending == null && !disconnecting) release();
    }
}
