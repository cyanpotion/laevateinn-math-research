package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Browser;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.TokenUse;

import java.io.IOException;
import java.net.ProxySelector;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * One desktop account picker per local state directory. A task keeps the UUID confirmed by its owner.
 * Login, token retrieval and logout may use the network and must run off the UI thread.
 */
public final class ChatGptAccounts {
    /**
     * Local UI data. The identity can contain an email address and must stay out of telemetry and MCP.
     * usageStoppedAt records when a usage stop was received locally. It has no effect on resumption.
     * restoreBusy reports a confirmed local restore lock conflict for a signed-out registration.
     */
    public record Profile(UUID id, String alias, Optional<Account> identity, Optional<Instant> lastVerifiedAt,
                          boolean selected, boolean usageLimited, Optional<Instant> usageStoppedAt,
                          Optional<UsageWindows> windows, boolean enabled, boolean restoreBusy,
                          @JsonIgnore String automaticDisplayName) {
        public Profile {
            restoreBusy = restoreBusy && identity.isEmpty();
        }

        public Profile(UUID id, String alias, Optional<Account> identity, Optional<Instant> lastVerifiedAt,
                       boolean selected, boolean usageLimited, Optional<Instant> usageStoppedAt,
                       Optional<UsageWindows> windows, boolean enabled, boolean restoreBusy) {
            this(id, alias, identity, lastVerifiedAt, selected, usageLimited, usageStoppedAt, windows, enabled,
                    restoreBusy, null);
        }

        public Profile(UUID id, String alias, Optional<Account> identity, Optional<Instant> lastVerifiedAt,
                       boolean selected, boolean usageLimited, Optional<Instant> usageStoppedAt,
                       Optional<UsageWindows> windows, boolean enabled) {
            this(id, alias, identity, lastVerifiedAt, selected, usageLimited, usageStoppedAt, windows, enabled, false);
        }

        public Profile(UUID id, String alias, Optional<Account> identity, Optional<Instant> lastVerifiedAt,
                       boolean selected, boolean usageLimited, Optional<Instant> usageStoppedAt,
                       Optional<UsageWindows> windows) {
            this(id, alias, identity, lastVerifiedAt, selected, usageLimited, usageStoppedAt, windows, true);
        }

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

        /** Older rosters can contain aliases that today's editor rejects as private. */
        public boolean hasPrivateAlias() {
            return AccountStore.hasPrivateAlias(alias);
        }

        public boolean automaticName() {
            return automaticDisplayName != null;
        }

        /** For the local account picker only. Automatic labels can contain an email address. */
        public String displayName() {
            if (automaticName()) return automaticDisplayName;
            return hasPrivateAlias() ? "" : alias;
        }

        /** Only a service-supplied meter can label a window. Usage stops remain authoritative. */
        public String usageHint() {
            if (usageLimited) return "收到用量限制，已暂停。请在「管理用量」核对后恢复。";
            return UsageWindows.hint(windows, Instant.now());
        }

        /** A manual option for a new task. This cannot authorize or transfer an existing task. */
        public boolean availableForNewTask() {
            return enabled && !usageLimited && identity.filter(Account::planEnabled).isPresent();
        }
    }

    interface Session {
        Optional<Account> account();
        Account login() throws IOException, InterruptedException;
        default Account login(Browser browser) throws IOException, InterruptedException { return login(); }
        String accessToken() throws IOException, InterruptedException;
        default String accessToken(TokenUse use) throws IOException, InterruptedException { return accessToken(); }
        default BooleanSupplier tokenValidity(String issued) { return () -> false; }
        default BooleanSupplier tokenValidity(String issued, TokenUse use) { return tokenValidity(issued); }
        boolean logout();
        default void delete(ChatGptAuth.LocalDeletion remove) throws IOException {
            remove.check();
            logout();
            remove.remove();
        }
        default boolean restore() { return false; }
        default boolean restoreBusy() { return false; }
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

        @Override public String accessToken(TokenUse use) throws IOException, InterruptedException {
            return auth.accessTokenFor(use);
        }

        @Override public BooleanSupplier tokenValidity(String issued, TokenUse use) {
            return auth.tokenValidity(issued, use);
        }

        @Override public BooleanSupplier tokenValidity(String issued) {
            return auth.tokenValidity(issued);
        }

        public boolean logout() {
            return auth.logout();
        }

        @Override public void delete(ChatGptAuth.LocalDeletion remove) throws IOException {
            auth.delete(remove);
        }

        public boolean restore() {
            return auth.restore();
        }

        public boolean restoreBusy() {
            return auth.restoreBusy();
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
        long meterRevision;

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
    private final Set<Session> pending = new HashSet<>();
    private UUID selected;
    private boolean disconnected;
    // Rendering must never wait on the local roster lock, even during a slow settings write.
    private record Snapshot(List<Profile> profiles, Set<UUID> remembered, long selectedGrantRevision) {}
    private volatile Snapshot snapshot;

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
        publish();
    }

    /** Whether this registration has a saved sign-in on this device. */
    public boolean remembered(UUID id) {
        return id != null && snapshot.remembered().contains(id);
    }

    /** Creates an isolated registration directory. Opening the browser requires a separate login. */
    public synchronized UUID add(String alias) throws IOException {
        if (disconnected) throw new IOException("研究室已关闭。");
        UUID id = store.add(alias);
        slots.put(id, new Slot(factory.apply(store.directory(id)), false));
        publish();
        return id;
    }

    /** Register only after browser authorization succeeds. Existing grants and selection stay untouched. */
    public UUID loginNew(Browser browser) throws IOException, InterruptedException {
        UUID id;
        Session session;
        synchronized (this) {
            if (disconnected || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            id = store.prepareLogin();
            try {
                session = factory.apply(store.directory(id));
            } catch (RuntimeException failure) {
                store.discardLogin(id);
                store.removeEmptyDirectory(id);
                throw failure;
            }
            pending.add(session);
        }
        try {
            if (browser == null) session.login();
            else session.login(browser);
            synchronized (this) {
                if (disconnected || Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (session.account().isEmpty()) throw new IOException("ChatGPT 登录未完成。");
                store.addVerified(id);
                Slot slot = new Slot(session, false);
                slot.verified = true;
                slots.put(id, slot);
                pending.remove(session);
                publish();
                return id;
            }
        } catch (IOException | InterruptedException | RuntimeException failure) {
            synchronized (this) {
                if (!pending.remove(session)) throw failure;
            }
            boolean interrupted = Thread.interrupted();
            try {
                session.delete(() -> store.discardLogin(id));
                store.removeEmptyDirectory(id);
            } catch (IOException | RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
                session.disconnect();
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
            throw failure;
        }
    }

    /** Sets a distinct local display name. */
    public synchronized void rename(UUID id, String alias) throws IOException {
        store.rename(id, alias);
        publish();
    }

    /** Moves an entry to a zero-based position without changing selection or task ownership. */
    public synchronized void move(UUID id, int position) throws IOException {
        store.move(id, position);
        publish();
    }

    /** Change eligibility for future work without touching a bound task, its grant or a usage stop. */
    public synchronized void setEnabled(UUID id, boolean enabled) throws IOException {
        if (disconnected) throw new IOException("研究室已关闭。");
        Slot slot = slot(id);
        if (slot.signingIn || slot.signingOut) throw new IOException("此账号正在登录或退出。");
        store.setEnabled(id, enabled);
        slot.meterRevision++;
        publish();
    }

    /** Returns a snapshot in priority order. */
    public List<Profile> profiles() {
        return snapshot.profiles();
    }

    /** Pair with the selected UUID and login. A usage stop retires the old grant even after resume. */
    public long selectedGrantRevision() {
        return snapshot.selectedGrantRevision();
    }

    private void publish() {
        var remembered = new HashSet<UUID>();
        var names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (var entry : store.entries()) {
            if (!entry.automaticName()) names.add(AccountStore.displayName(entry.alias()));
        }
        var profiles = store.entries().stream().map(entry -> {
            Slot slot = slots.get(entry.id());
            var identity = slot.identity();
            if (slot.verified && slot.session.remembered()) remembered.add(entry.id());
            Optional<Instant> verified = entry.verifiedAt() == 0
                    ? Optional.empty() : Optional.of(Instant.ofEpochMilli(entry.verifiedAt()));
            Optional<Instant> stopped = slot.limited && entry.stoppedAt() > 0
                    ? Optional.of(Instant.ofEpochMilli(entry.stoppedAt())) : Optional.empty();
            // Login, logout and disconnect publish before the session clears an earlier conflict.
            boolean busy = identity.isEmpty() && !disconnected && !slot.signingIn && !slot.signingOut
                    && slot.session.restoreBusy();
            return new Profile(entry.id(), entry.alias(), identity, verified,
                    entry.id().equals(selected), slot.limited, stopped,
                    slot.observedLogin != null && slot.observedLogin == identity.orElse(null)
                            ? Optional.ofNullable(slot.windows) : Optional.empty(), entry.enabled(), busy,
                    entry.automaticName() ? AccountStore.uniqueName(names,
                            identity.map(Account::displayName).filter(name -> !name.isBlank()).orElse(entry.alias())) : null);
        }).toList();
        snapshot = new Snapshot(profiles, Set.copyOf(remembered), selected == null ? -1 : slots.get(selected).revision);
    }

    /** A background meter can report only for its own still-enabled browser grant. */
    public synchronized void observeWindows(UUID owner, Account identity, UsageWindows windows) {
        Slot slot = slots.get(owner);
        if (slot == null || !store.entry(owner).enabled() || identity == null || !identity.planEnabled()
                || slot.identity().orElse(null) != identity || windows == null) return;
        if (slot.observedLogin == identity && slot.windows != null) {
            windows = slot.windows.merge(windows, Instant.now());
            if (windows == slot.windows) return;
        }
        slot.observedLogin = identity;
        slot.windows = windows;
        publish();
    }

    /** A priority suggestion for new work never transfers ownership of a running task. */
    public Optional<UUID> preferredForNewTask() {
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
            publish();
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
                publish();
            }
        }
    }

    // A failed refresh may have revoked the grant. Re-login then needs a fresh explicit selection.
    private void clearExpiredSelection(UUID id, Slot slot) {
        if (!slot.signingIn && !slot.signingOut && id.equals(selected) && !slot.authorized()) {
            clearSelection();
        }
    }

    /** Activate a verified plan for its own tasks after the caller has paused old work. */
    public synchronized void select(UUID id) {
        if (!slot(id).authorized() || !store.entry(id).enabled()) {
            throw new IllegalStateException("请先登录并启用此账号的 ChatGPT 方案。");
        }
        if (selected != null && !selected.equals(id)) {
            slots.get(selected).revision++;
        }
        selected = id;
        publish();
    }

    /** Called by the idle scheduler when no registration remains eligible. */
    public synchronized void clearSelection() {
        if (selected == null) return;
        slots.get(selected).revision++;
        selected = null;
        publish();
    }

    /** Only dispatch for the explicitly selected task owner. Recheck after a possible token refresh. */
    public String accessToken(UUID taskOwner) throws IOException, InterruptedException {
        return accessToken(taskOwner, TokenUse.STANDARD);
    }

    public String accessToken(UUID taskOwner, TokenUse use) throws IOException, InterruptedException {
        return token(taskOwner, null, use);
    }

    /** Local lifetime check for an idle Codex process. It does not authorize a task. */
    public BooleanSupplier tokenValidity(UUID owner, String issued) {
        return tokenValidity(owner, issued, TokenUse.STANDARD);
    }

    public synchronized BooleanSupplier tokenValidity(UUID owner, String issued, TokenUse use) {
        Slot slot = slots.get(owner);
        return slot == null || slot.signingOut ? () -> false : slot.session.tokenValidity(issued, use);
    }

    /** A read-only catalog/meter preflight uses a specific grant without selecting it for tasks. */
    public String meterToken(UUID id, Account expected) throws IOException, InterruptedException {
        if (expected == null) throw new IOException("请先登录并授权此账号。");
        return token(id, expected, TokenUse.STANDARD);
    }

    @FunctionalInterface
    public interface MeterCheck {
        void check() throws IOException, InterruptedException;
    }

    /** Revalidate an information-only GET without selecting the registration or refreshing its token. */
    public synchronized MeterCheck meterCheck(UUID id, Account expected) throws IOException {
        if (expected == null) throw new IOException("请先登录并授权此账号。");
        Slot slot = requestSlot(id);
        var request = new Request(store.entry(id), slot, slot.revision, expected);
        validate(request);
        return () -> {
            checkStatus(request);
            synchronized (this) {
                if (slot.revision != request.revision()) throw new IOException("账号状态已变更，无法查询用量。");
            }
        };
    }

    private record Request(AccountStore.Entry entry, Slot slot, long revision, Account meter, long meterRevision) {
        Request(AccountStore.Entry entry, Slot slot, long revision, Account meter) {
            this(entry, slot, revision, meter, slot.meterRevision);
        }
    }

    private String token(UUID owner, Account meter, TokenUse use) throws IOException, InterruptedException {
        Request request;
        synchronized (this) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            Slot slot = requestSlot(owner);
            if (meter == null) clearExpiredSelection(owner, slot);
            request = new Request(store.entry(owner), slot, slot.revision, meter);
            validate(request);
        }
        checkStatus(request);
        String token;
        try {
            token = request.slot().session.accessToken(use);
        } finally {
            synchronized (this) {
                if (meter == null && request.slot().revision == request.revision()) {
                    clearExpiredSelection(owner, request.slot());
                }
                publish();
            }
        }
        checkStatus(request);
        return token;
    }

    private void validate(Request request) throws IOException {
        Slot slot = request.slot();
        UUID owner = request.entry().id();
        if (slots.get(owner) != slot) throw new IOException("账号状态已变更，请重新核对。");
        if (request.meter() == null) {
            if (slot.revision != request.revision() || !owner.equals(selected) || !slot.authorized()) {
                throw new IOException("请确认任务绑定的账号已选中、已授权且未暂停。");
            }
        // A rename replaces the roster entry while the initial catalog GET can still be in flight.
        // Eligibility changes must invalidate that GET even if the player immediately re-enables it.
        } else if (!request.entry().enabled() || !store.entry(owner).enabled()
                || request.meterRevision() != slot.meterRevision
                || !request.meter().planEnabled() || request.meter() != slot.identity().orElse(null)) {
            throw new IOException("账号状态已变更，无法查询用量。");
        }
        if (slot.limited) throw new IOException("已达用量上限，已暂停此账号。请在「管理用量」核对后恢复。");
    }

    // Check outside the picker lock before and after refresh. A late disk read must never
    // authorize a different task, or undo a newer pause observed by this picker.
    private void checkStatus(Request request) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        var current = store.statusOnDisk(request.entry());
        synchronized (this) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            validate(request);
            if (current.limited() || !current.enabled() && request.entry().enabled()) {
                observeStatus(request, current);
                validate(request);
                if (request.meter() != null && !current.enabled())
                    throw new IOException("账号状态已变更，无法查询用量。");
            }
        }
    }

    /** Check for another window's usage stop on explicit approval, never during UI rendering. */
    public boolean refreshUsagePause() throws IOException {
        Request request;
        synchronized (this) {
            if (selected == null) return false;
            Slot slot = slot(selected);
            if (slot.limited) return true;
            request = new Request(store.entry(selected), slot, slot.revision, null);
        }
        var current = store.statusOnDisk(request.entry());
        synchronized (this) {
            if (!request.entry().id().equals(selected) || request.slot().revision != request.revision()) {
                throw new IOException("账号状态已变更，请重新确认任务。");
            }
            observeStatus(request, current);
            return request.slot().limited;
        }
    }

    private void observeStatus(Request request, AccountStore.Entry current) {
        store.observeStatus(request.entry(), current);
        if (current.limited()) {
            request.slot().limited = true;
            request.slot().revision++;
        }
        publish();
    }

    /** Only for explicit Responses or Codex usage stops on the requesting registration. True once per stop. */
    public synchronized boolean markUsageLimited(UUID id) throws IOException {
        Slot slot = requestSlot(id);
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
            // A failed write must still pause dispatch. During the write, do not invite the
            // game thread to select a replacement while this operation holds the picker lock.
            publish();
        }
        return first;
    }

    /** Resume this registration without selecting or enabling it. */
    public synchronized void resumeAfterUsageCheck(UUID id) throws IOException {
        Slot slot = slot(id);
        if (!slot.authorized()) {
            throw new IllegalStateException("请先登录并授权原账号。");
        }
        if (slot.limited) {
            store.limit(id, false);
            slot.limited = false;
            publish();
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
            slot.loginCancelled = true;
            retireGrant(id, slot);
        }
        try {
            return slot.session.logout();
        } finally {
            synchronized (this) {
                slot.signingOut = false;
            }
        }
    }

    private void retireGrant(UUID id, Slot slot) {
        slot.observedLogin = null;
        slot.windows = null;
        slot.signingOut = true;
        slot.verified = false;
        slot.revision++;
        if (id.equals(selected)) selected = null;
        publish();
    }

    /** Remove one local registration. No other account inherits its grants or task bindings. */
    public void delete(UUID id) throws IOException {
        Slot slot;
        boolean verified;
        synchronized (this) {
            slot = slot(id);
            if (disconnected || slot.signingIn || slot.signingOut) throw new IOException("账号操作尚未结束。");
            store.check(id);
            verified = slot.verified;
            retireGrant(id, slot);
        }
        try {
            slot.session.delete(new ChatGptAuth.LocalDeletion() {
                @Override public void check() throws IOException {
                    // A different window could have completed a sign-in before we acquired the vault.
                    synchronized (ChatGptAccounts.this) {
                        store.check(id);
                    }
                }

                @Override public void remove() throws IOException {
                    synchronized (ChatGptAccounts.this) {
                        store.delete(id);
                        slots.remove(id);
                        publish();
                    }
                }
            });
            store.removeEmptyDirectory(id);
        } finally {
            boolean release;
            synchronized (this) {
                slot.signingOut = false;
                release = disconnected && slots.containsKey(id);
                if (slots.containsKey(id)) {
                    slot.verified = !disconnected && verified && slot.session.account().isPresent();
                    publish();
                }
            }
            if (release) slot.session.disconnect();
        }
    }

    /** Close this picker without revoking saved sign-ins. Invalidate every task before releasing any session. */
    public void disconnect() {
        var sessions = new ArrayList<Session>();
        synchronized (this) {
            if (disconnected) return;
            disconnected = true;
            selected = null;
            sessions.addAll(pending);
            for (Slot slot : slots.values()) {
                slot.verified = false;
                slot.observedLogin = null;
                slot.windows = null;
                slot.revision++;
                if (!slot.signingOut) sessions.add(slot.session);
            }
            publish();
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

    // A background preflight or a late response can outlive its registration.
    private Slot requestSlot(UUID id) throws IOException {
        Slot slot = slots.get(id);
        if (slot == null) throw new IOException("账号状态已变更，请重新核对。");
        return slot;
    }
}
