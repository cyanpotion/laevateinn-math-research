package com.xenoamess.cyan_potion.laevateinn.accounts;

import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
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
    /** Local UI data. The identity can contain an email address and must stay out of telemetry and MCP. */
    public record Profile(UUID id, String alias, Optional<Account> identity, Optional<Instant> lastVerifiedAt,
                          boolean selected, boolean usageLimited) {
        @Override
        public String toString() {
            return "Profile[" + id + "]";
        }

        /** Direct inference provides no remaining percentage. */
        public String usageHint() {
            return usageLimited ? "已达用量上限，已暂停此账号。请在「管理用量」核对后恢复。" : "剩余比例未知";
        }
    }

    interface Session {
        Optional<Account> account();
        Account login() throws IOException, InterruptedException;
        String accessToken() throws IOException, InterruptedException;
        boolean logout();
    }

    private record OAuth(ChatGptAuth auth) implements Session {
        public Optional<Account> account() {
            return auth.account();
        }

        public Account login() throws IOException, InterruptedException {
            return auth.login();
        }

        public String accessToken() throws IOException, InterruptedException {
            return auth.accessToken();
        }

        public boolean logout() {
            return auth.logout();
        }
    }

    private static final class Slot {
        final Session session;
        boolean signingIn;
        boolean signingOut;
        boolean loginCancelled;
        boolean limited;
        long revision;

        Slot(Session session, boolean limited) {
            this.session = session;
            this.limited = limited;
        }

        boolean authorized() {
            return !signingIn && !signingOut && session.account().map(Account::planEnabled).orElse(false);
        }
    }

    private final AccountStore store;
    private final Function<Path, Session> factory;
    private final Map<UUID, Slot> slots = new HashMap<>();
    private UUID selected;

    /** Uses the original ChatGptAuth state directory, importing a previous registration if present. */
    public ChatGptAccounts(Path stateDirectory) throws IOException {
        this(stateDirectory, path -> new OAuth(new ChatGptAuth(path)));
    }

    ChatGptAccounts(Path directory, Function<Path, Session> factory) throws IOException {
        this.factory = factory;
        store = new AccountStore(directory);
        for (var entry : store.entries()) {
            slots.put(entry.id(), new Slot(factory.apply(store.directory(entry.id())), entry.limited()));
        }
    }

    /** Creates an isolated registration directory. Opening the browser requires a separate login. */
    public synchronized UUID add(String alias) throws IOException {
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
            Optional<Account> identity = slot.signingIn || slot.signingOut ? Optional.empty() : slot.session.account();
            return new Profile(entry.id(), entry.alias(), identity, verified,
                    entry.id().equals(selected), slot.limited);
        }).toList();
    }

    /** Suggests an account for explicit confirmation. A usage stop never suggests a replacement. */
    public synchronized Optional<UUID> preferredForNewTask() {
        if (selected != null && slots.get(selected).limited) {
            return Optional.empty();
        }
        return store.entries().stream().map(AccountStore.Entry::id)
                .filter(id -> slots.get(id).authorized() && !slots.get(id).limited).findFirst();
    }

    /** Authenticates one registration. Successful login alone never changes the active account. */
    public Account login(UUID id) throws IOException, InterruptedException {
        Slot slot;
        synchronized (this) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            slot = slot(id);
            if (slot.signingIn || slot.signingOut) {
                throw new IOException("此账号正在登录或退出。");
            }
            store.check(id);
            slot.signingIn = true;
            slot.loginCancelled = false;
            slot.revision++;
        }
        try {
            Account account = slot.session.login();
            try {
                synchronized (this) {
                    if (slot.loginCancelled) {
                        throw new InterruptedException();
                    }
                    store.verified(id);
                }
                return account;
            } catch (IOException | InterruptedException e) {
                slot.session.logout();
                throw e;
            }
        } finally {
            synchronized (this) {
                slot.signingIn = false;
            }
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
            slot = slot(taskOwner);
            if (!taskOwner.equals(selected) || !slot.authorized() || slot.limited) {
                throw new IOException("请确认任务绑定的账号已选中、已授权且未暂停。");
            }
            revision = slot.revision;
        }
        String token = slot.session.accessToken();
        synchronized (this) {
            if (slot.revision != revision || !taskOwner.equals(selected) || !slot.authorized() || slot.limited) {
                throw new IOException("账号状态已变更，请重新确认任务。");
            }
            return token;
        }
    }

    /** Call for the requesting registration on subscription_sharing_usage_limit_exceeded. True once per stop. */
    public synchronized boolean markUsageLimited(UUID id) throws IOException {
        Slot slot = slot(id);
        boolean first = !slot.limited;
        slot.limited = true; // Stop dispatch even if the disk is unavailable.
        if (!store.entry(id).limited()) {
            slot.revision++;
            store.limit(id, true);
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
            if (slot.signingOut) {
                throw new IllegalStateException("此账号正在退出。");
            }
            slot.signingOut = true;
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

    private Slot slot(UUID id) {
        Slot slot = slots.get(id);
        if (slot == null) {
            throw new IllegalArgumentException("找不到该 ChatGPT 注册。");
        }
        return slot;
    }
}
