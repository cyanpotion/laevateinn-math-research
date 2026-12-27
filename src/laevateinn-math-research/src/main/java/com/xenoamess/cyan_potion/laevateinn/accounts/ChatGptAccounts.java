package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Browser;

import java.io.IOException;
import java.net.ProxySelector;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * One desktop account picker per local state directory. A task keeps the UUID confirmed by its owner.
 * Login, token retrieval and logout may use the network and must run off the UI thread.
 */
public final class ChatGptAccounts {
    /**
     * Local UI data. The identity can contain an email address and must stay out of telemetry and MCP.
     * usageStoppedAt records when a usage stop was received locally. It has no effect on resumption.
     */
    public record Profile(UUID id, String alias, Optional<Account> identity, Optional<Instant> lastVerifiedAt,
                          boolean selected, boolean usageLimited, Optional<Instant> usageStoppedAt,
                          Optional<UsageWindows> windows) {
        public Profile(UUID id, String alias, Optional<Account> identity, Optional<Instant> lastVerifiedAt,
                       boolean selected, boolean usageLimited, Optional<Instant> usageStoppedAt) {
            this(id, alias, identity, lastVerifiedAt, selected, usageLimited, usageStoppedAt, Optional.empty());
        }

        /** A profile without a known local usage stop time. */
        public Profile(UUID id, String alias, Optional<Account> identity, Optional<Instant> lastVerifiedAt,
                       boolean selected, boolean usageLimited) {
            this(id, alias, identity, lastVerifiedAt, selected, usageLimited, Optional.empty());
        }

        @Override
        public String toString() {
            return "Profile[" + id + "]";
        }

        /** Only a service-supplied meter can label a window. Usage stops remain authoritative. */
        public String usageHint() {
            if (usageLimited) return "收到用量限制，已暂停。请在「管理用量」核对后恢复。";
            return windows.flatMap(meter -> meter.summary(Instant.now())).orElse("请在「管理用量」查看额度");
        }

        /** A manual option for a new task. This cannot authorize or transfer an existing task. */
        public boolean availableForNewTask() {
            return !usageLimited && identity.filter(Account::planEnabled).isPresent();
        }
    }

    interface Session {
        Optional<Account> account();
        Account login() throws IOException, InterruptedException;
        default Account login(Browser browser) throws IOException, InterruptedException { return login(); }
        String accessToken() throws IOException, InterruptedException;
        boolean logout();
        default boolean restore() { return false; }
        default boolean remembered() { return false; }
        default void disconnect() { logout(); }
    }

    private record OAuth(ChatGptAuth auth) implements Session {
        public Optional<Account> account() {
            return auth.account();
        }

        public Account login() throws IOException, InterruptedException {
            return auth.login();
        }

        @Override public Account login(Browser browser) throws IOException, InterruptedException {
            return auth.loginWith(browser);
        }

        public String accessToken() throws IOException, InterruptedException {
            return auth.accessToken();
        }

        public boolean logout() {
            return auth.logout();
        }

        public boolean restore() {
            return auth.restore();
        }

        public boolean remembered() {
            return auth.remembered();
        }

        public void disconnect() {
            auth.disconnect();
        }
    }

    private static final class Slot {
        final Session session;
        // Requires a matching registration and a successful login or local restore.
        boolean verified;
        boolean signingIn;
        boolean signingOut;
        boolean loginCancelled;
        boolean limited;
        UsageWindows windows;
        Account observedLogin;
        long revision;

        Slot(Session session, boolean limited) {
            this.session = session;
            this.limited = limited;
        }

        Optional<Account> identity() {
            return !verified || signingIn || signingOut ? Optional.empty() : session.account();
        }

        boolean authorized() {
            return identity().map(Account::planEnabled).orElse(false);
        }
    }

    private final AccountStore store;
    private final Function<Path, Session> factory;
    private final Map<UUID, Slot> slots = new HashMap<>();
    private UUID selected;
    private boolean disconnected;

    /** Uses the original ChatGptAuth state directory, importing a previous registration if present. */
    public ChatGptAccounts(Path stateDirectory) throws IOException {
        this(stateDirectory, (ProxySelector) null);
    }

    /** Use this session's proxy selector for both restored and newly added registrations. */
    public ChatGptAccounts(Path stateDirectory, ProxySelector proxy) throws IOException {
        this(stateDirectory, proxy, false);
    }

    /** Local restoration never selects an account or requests a token. */
    public ChatGptAccounts(Path stateDirectory, ProxySelector proxy, boolean remember) throws IOException {
        this(stateDirectory, remember, path -> new OAuth(new ChatGptAuth(path, proxy, remember)));
    }

    ChatGptAccounts(Path directory, Function<Path, Session> factory) throws IOException {
        this(directory, false, factory);
    }

    ChatGptAccounts(Path directory, boolean remember, Function<Path, Session> factory) throws IOException {
        this.factory = factory;
        store = new AccountStore(directory);
        for (var entry : store.entries()) {
            var slot = new Slot(factory.apply(store.directory(entry.id())), entry.limited());
            slots.put(entry.id(), slot);
            if (remember && entry.verifiedAt() > 0 && entry.client() != null && !entry.client().isBlank()
                    && entry.subjectHash() != null && !entry.subjectHash().isBlank()) {
                try {
                    store.check(entry.id());
                    slot.verified = slot.session.restore();
                } catch (IOException ignored) {
                    // A damaged registration stays signed out without blocking the other accounts.
                }
            }
        }
    }

    /** Whether this registration has a saved sign-in on this device. */
    public synchronized boolean remembered(UUID id) {
        Slot slot = slots.get(id);
        return slot != null && slot.verified && slot.session.remembered();
    }

    /** Creates an isolated registration directory. Opening the browser requires a separate login. */
    public synchronized UUID add(String alias) throws IOException {
        if (disconnected) throw new IOException("研究室已关闭。");
        UUID id = store.add(alias);
        slots.put(id, new Slot(factory.apply(store.directory(id)), false));
        return id;
    }

    /** Sets a distinct local display name. */
    public synchronized void rename(UUID id, String alias) throws IOException {
        store.rename(id, alias);
    }

    /** Moves an entry to a zero-based position without changing selection or task ownership. */
    public synchronized void move(UUID id, int position) throws IOException {
        store.move(id, position);
    }

    /** Returns a snapshot in priority order. */
    public synchronized List<Profile> profiles() {
        return store.entries().stream().map(entry -> {
            Slot slot = slots.get(entry.id());
            Optional<Instant> verified = entry.verifiedAt() == 0
                    ? Optional.empty() : Optional.of(Instant.ofEpochMilli(entry.verifiedAt()));
            Optional<Instant> stopped = slot.limited && entry.stoppedAt() > 0
                    ? Optional.of(Instant.ofEpochMilli(entry.stoppedAt())) : Optional.empty();
            return new Profile(entry.id(), entry.alias(), slot.identity(), verified,
                    entry.id().equals(selected), slot.limited, stopped,
                    slot.observedLogin != null && slot.observedLogin == slot.identity().orElse(null)
                            ? Optional.ofNullable(slot.windows) : Optional.empty());
        }).toList();
    }

    /** Attach a measurement only to the selected, still-identical browser grant that initiated it. */
    public synchronized void observeWindows(UUID owner, Account identity, UsageWindows windows) {
        Slot slot = slots.get(owner);
        if (slot == null || !owner.equals(selected) || identity == null || !identity.planEnabled()
                || slot.identity().orElse(null) != identity || windows == null) return;
        if (slot.observedLogin == identity && slot.windows != null) {
            // After a clock correction a sample in the future is unusable and must not block a fresh one.
            Instant previous = slot.windows.observedAt();
            if (!windows.observedAt().isAfter(previous) && !previous.isAfter(Instant.now())) return;
        }
        slot.observedLogin = identity;
        slot.windows = windows;
    }

    /** Suggests an account for explicit confirmation. A usage stop never suggests a replacement. */
    public synchronized Optional<UUID> preferredForNewTask() {
        if (selected != null && slots.get(selected).limited) {
            return Optional.empty();
        }
        return profiles().stream().filter(Profile::availableForNewTask).map(Profile::id).findFirst();
    }

    /** For sessions with their own login handler. */
    public Account login(UUID id) throws IOException, InterruptedException {
        return login(id, null);
    }

    /** Authenticates one registration with a one-time browser choice. Never changes the active account. */
    public Account login(UUID id, Browser browser) throws IOException, InterruptedException {
        Slot slot;
        synchronized (this) {
            if (disconnected || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            slot = slot(id);
            if (slot.signingIn || slot.signingOut) {
                throw new IOException("此账号正在登录或退出。");
            }
            store.check(id);
            clearExpiredSelection(id, slot);
            slot.observedLogin = null;
            slot.windows = null;
            slot.signingIn = true;
            slot.loginCancelled = false;
            slot.revision++;
        }
        try {
            Account account = browser == null ? slot.session.login() : slot.session.login(browser);
            boolean closeOnly = false;
            try {
                synchronized (this) {
                    // The provider may have installed a new session just as the desktop cancelled.
                    // A previous login cannot authorize that session before this check and the local write.
                    slot.verified = false;
                    // A previously requested sign-out must still discard a late browser grant.
                    closeOnly = disconnected && !slot.loginCancelled;
                    if (disconnected || slot.loginCancelled || Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException();
                    }
                    store.verified(id);
                    slot.verified = true;
                }
                return account;
            } catch (IOException | InterruptedException e) {
                if (closeOnly) slot.session.disconnect();
                else slot.session.logout();
                throw e;
            }
        } finally {
            synchronized (this) {
                slot.signingIn = false;
                clearExpiredSelection(id, slot);
            }
        }
    }

    // A failed refresh may have revoked the grant. Re-login then needs a fresh explicit selection.
    private void clearExpiredSelection(UUID id, Slot slot) {
        if (!slot.signingIn && !slot.signingOut && id.equals(selected) && !slot.authorized()) {
            selected = null;
            slot.revision++;
        }
    }

    /** Activate a verified plan for its own tasks after the caller has paused old work. */
    public synchronized void select(UUID id) {
        if (!slot(id).authorized()) {
            throw new IllegalStateException("请先登录并启用此账号的 ChatGPT 方案。");
        }
        if (selected != null && !selected.equals(id)) {
            slots.get(selected).revision++;
        }
        selected = id;
    }

    /** Only dispatch for the explicitly selected task owner. Recheck after a possible token refresh. */
    public String accessToken(UUID taskOwner) throws IOException, InterruptedException {
        Slot slot;
        long revision;
        synchronized (this) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            slot = slot(taskOwner);
            clearExpiredSelection(taskOwner, slot);
            if (!taskOwner.equals(selected) || !slot.authorized() || slot.limited) {
                throw new IOException("请确认任务绑定的账号已选中、已授权且未暂停。");
            }
            checkUsageStop(taskOwner, slot);
            revision = slot.revision;
        }
        String token;
        try {
            token = slot.session.accessToken();
        } finally {
            synchronized (this) {
                if (slot.revision == revision) clearExpiredSelection(taskOwner, slot);
            }
        }
        synchronized (this) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (slot.revision != revision || !taskOwner.equals(selected) || !slot.authorized() || slot.limited) {
                throw new IOException("账号状态已变更，请重新确认任务。");
            }
            checkUsageStop(taskOwner, slot);
            return token;
        }
    }

    /** Check for another window's usage stop on explicit approval, never during UI rendering. */
    public synchronized boolean refreshUsagePause() throws IOException {
        return selected != null && refreshUsagePause(selected, slot(selected));
    }

    private boolean refreshUsagePause(UUID owner, Slot slot) throws IOException {
        // A failed local write must still block dispatch. Only explicit recovery clears this flag.
        if (!slot.limited && store.pausedOnDisk(owner)) {
            slot.limited = true;
            slot.revision++;
        }
        return slot.limited;
    }

    // Another window may receive a usage stop while this one is refreshing its token.
    private void checkUsageStop(UUID owner, Slot slot) throws IOException {
        if (refreshUsagePause(owner, slot)) {
            throw new IOException("已达用量上限，已暂停此账号。请在「管理用量」核对后恢复。");
        }
    }

    /** Only for explicit Responses or Codex usage stops on the requesting registration. True once per stop. */
    public synchronized boolean markUsageLimited(UUID id) throws IOException {
        Slot slot = slot(id);
        boolean first = !slot.limited;
        slot.limited = true; // Stop dispatch even if the disk is unavailable.
        // A different window may already have resumed the registration since the previous stop.
        slot.revision++;
        // A cancelled worker can still receive a confirmed stop. Avoid interrupting the
        // roster lock before it opens and preserve cancellation for the caller.
        boolean interrupted = Thread.interrupted();
        try {
            store.limit(id, true);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
        return first;
    }

    /** Resume only the selected registration after confirmation that its usage is available. */
    public synchronized void resumeAfterUsageCheck(UUID id) throws IOException {
        Slot slot = slot(id);
        if (!id.equals(selected) || !slot.authorized()) {
            throw new IllegalStateException("请先选择已授权的原账号。");
        }
        if (slot.limited) {
            store.limit(id, false);
            slot.limited = false;
        }
    }

    /** Stop dispatch and revoke only this session. False means remote revocation was not confirmed. */
    public boolean logout(UUID id) {
        Slot slot;
        synchronized (this) {
            slot = slot(id);
            if (disconnected) return false;
            if (slot.signingOut) {
                throw new IllegalStateException("此账号正在退出。");
            }
            slot.observedLogin = null;
            slot.windows = null;
            slot.signingOut = true;
            slot.verified = false;
            slot.loginCancelled = true;
            slot.revision++;
            if (id.equals(selected)) {
                selected = null;
            }
        }
        try {
            return slot.session.logout();
        } finally {
            synchronized (this) {
                slot.signingOut = false;
            }
        }
    }

    /** Close this picker without revoking saved sign-ins. Invalidate every task before releasing any session. */
    public void disconnect() {
        var sessions = new ArrayList<Session>();
        synchronized (this) {
            if (disconnected) return;
            disconnected = true;
            selected = null;
            for (Slot slot : slots.values()) {
                slot.verified = false;
                slot.observedLogin = null;
                slot.windows = null;
                slot.revision++;
                if (!slot.signingOut) sessions.add(slot.session);
            }
        }
        sessions.forEach(Session::disconnect);
    }

    private Slot slot(UUID id) {
        Slot slot = slots.get(id);
        if (slot == null) {
            throw new IllegalArgumentException("找不到该 ChatGPT 注册。");
        }
        return slot;
    }
}
