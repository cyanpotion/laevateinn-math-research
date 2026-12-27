package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;

import java.io.IOException;
import java.net.ProxySelector;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

/** Owned by one player session. Neither the editor nor the publication journal receives a token. */
final class ZenodoCredentials implements AutoCloseable {
    static final int MAX_LENGTH = 4096;
    static boolean tokenChar(char c) { return c >= 33 && c <= 126; }

    private static final AtomicLong NEXT = new AtomicLong();
    private static final String CHANGED = "Zenodo 令牌已变更或未设置，请重新核对本站账号和发布预览。";
    private static final String WRONG_SITE = "沙盒和正式站须使用不同的令牌。请核对站点，未发送或保存。";

    private record Account(Site site, String label) {
        static Account of(Site site, String label) throws IOException {
            if (site == null || label == null || label.startsWith("sk-")
                    || !label.matches("[\\p{L}0-9_-]{1,24}|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
                throw new IOException("请先填写 Zenodo 站点与本机账号标识。请勿把令牌当作账号标识。");
            }
            return new Account(site, label);
        }

        @Override public String toString() { return "Zenodo[" + site + "]"; }
    }

    private static final class Secret implements AutoCloseable {
        final long revision = NEXT.incrementAndGet();
        final char[] token;
        // Callers close their clients independently. Retain the ability to revoke outstanding previews.
        final Set<ZenodoClient> clients = Collections.newSetFromMap(new WeakHashMap<>());

        Secret(char[] value) { token = value.clone(); }

        @Override public void close() {
            Arrays.fill(token, '\0');
            clients.forEach(ZenodoClient::close);
            clients.clear();
        }
    }

    // Borrow the native input until apply() finishes. Never persist a token fingerprint.
    private static final class Probe {
        final Account account;
        final char[] token;
        final ZenodoClient client;
        boolean cleared;

        Probe(Account account, char[] token, ZenodoClient client) {
            this.account = account;
            this.token = token;
            this.client = client;
        }
    }

    private final Map<Account, Secret> secrets = new HashMap<>();
    private final BiFunction<Site, char[], ZenodoClient> factory;
    private volatile ZenodoCredentialDialog prompt;
    private Probe testing;
    private boolean closed;

    ZenodoCredentials() { this(ZenodoClient::new); }

    ZenodoCredentials(ProxySelector network) {
        this((site, token) -> new ZenodoClient(site, token, network));
    }

    ZenodoCredentials(BiFunction<Site, char[], ZenodoClient> factory) { this.factory = factory; }

    synchronized long revision(Site site, String account) throws IOException {
        if (closed) throw new IOException("Zenodo 会话已关闭。");
        var current = secrets.get(Account.of(site, account));
        return current == null ? 0 : current.revision;
    }

    synchronized ZenodoClient open(Site site, String account, long expectedRevision) throws IOException {
        if (expectedRevision <= 0 || revision(site, account) != expectedRevision) throw new IOException(CHANGED);
        var secret = secrets.get(Account.of(site, account));
        ZenodoClient client = client(site, secret.token);
        secret.clients.add(client);
        return client;
    }

    private ZenodoClient client(Site site, char[] token) throws IOException {
        char[] temporary = token.clone();
        try {
            return factory.apply(site, temporary);
        } catch (RuntimeException failure) {
            throw new IOException("无法打开 Zenodo 会话，请核对令牌和本机网络设置。");
        } finally {
            Arrays.fill(temporary, '\0');
        }
    }

    // The game thread never has to acquire the vault lock to draw or service the prompt.
    boolean showing() { return scope() != 0; }

    int scope() {
        var current = prompt;
        return current == null ? 0 : current.scope();
    }

    void paint(StudioCanvas canvas) {
        var current = prompt;
        if (current != null) current.paint(canvas);
    }

    void key(int key, int mods) {
        var current = prompt;
        if (current != null) current.key(key, mods);
    }

    void type(String committed) {
        var current = prompt;
        if (current != null) current.type(committed);
    }

    void press(String id) {
        var current = prompt;
        if (current != null) current.press(id);
    }

    /** Run on the desktop worker. Only a local password panel action can request a connection test. */
    String manage(Site site, String account) throws IOException {
        return manage(site, account, () -> {});
    }

    @FunctionalInterface
    interface Guard {
        void check() throws IOException;
    }

    String manage(Site site, String account, Guard guard) throws IOException {
        long previous;
        ZenodoCredentialDialog dialog;
        synchronized (this) {
            guard.check();
            if (prompt != null) throw new IOException("请先完成当前的 Zenodo 令牌设置。");
            previous = revision(site, account);
            prompt = dialog = new ZenodoCredentialDialog(site, account, previous != 0);
        }
        try (dialog) {
            var choice = dialog.ask();
            return apply(site, account, previous, choice, dialog.takePassword(), guard);
        } finally {
            synchronized (this) { prompt = null; }
        }
    }

    /** Takes ownership of the short-lived native input, including on cancellation or test failure. */
    String apply(Site site, String account, long previous, ZenodoCredentialDialog.Choice choice,
                 char[] value) throws IOException {
        return apply(site, account, previous, choice, value, () -> {});
    }

    String apply(Site site, String account, long previous, ZenodoCredentialDialog.Choice choice,
                 char[] value, Guard guard) throws IOException {
        Probe probe = null;
        try {
            if (choice == ZenodoCredentialDialog.Choice.CANCEL) return "已取消，未更改 Zenodo 令牌。";
            var key = Account.of(site, account);
            boolean test = choice == ZenodoCredentialDialog.Choice.TEST;
            synchronized (this) {
                guard.check();
                check(key, previous);
                if (choice == ZenodoCredentialDialog.Choice.CLEAR) {
                    // An initial test and a cleared account both have revision zero.
                    // Reject late success but keep the cross-site reservation until the test ends.
                    if (testing != null && testing.account.equals(key)) testing.cleared = true;
                    var prior = secrets.remove(key);
                    if (prior != null) prior.close();
                    return "已清除此账号在本站的本机令牌。需要撤销令牌时，请到 Zenodo 操作。";
                }
                if (!test && choice != ZenodoCredentialDialog.Choice.SAVE) throw new IOException(CHANGED);
                if (value == null || value.length == 0 || value.length > MAX_LENGTH) {
                    throw new IOException("请填写有效的 Zenodo 个人访问令牌。");
                }
                for (char c : value) {
                    if (!tokenChar(c)) throw new IOException("令牌含空格或无效字符，未保存。");
                }
                if (test) {
                    if (testing != null) throw new IOException("正在测试 Zenodo 连接。");
                    checkSite(site, value);
                    check(key, previous);
                    testing = probe = new Probe(key, value, client(site, value));
                }
            }
            if (probe != null) testConnection(probe.client);
            synchronized (this) {
                guard.check();
                check(key, previous);
                if (probe != null && probe.cleared) throw new IOException(CHANGED);
                checkSite(site, value);
                var prior = secrets.put(key, new Secret(value));
                if (prior != null) prior.close();
            }
            return "令牌仅保留在本次游戏会话中。" + (test ? "草稿列表可读，写入和发布权限尚未核实。" : "未联网测试。");
        } finally {
            if (probe != null) {
                synchronized (this) { testing = null; }
            }
            if (value != null) Arrays.fill(value, '\0');
        }
    }

    private void check(Account key, long previous) throws IOException {
        if (Thread.currentThread().isInterrupted() || revision(key.site, key.label) != previous) {
            throw new IOException(CHANGED);
        }
    }

    // Called under the vault lock both before sending a probe and when committing a save.
    private void checkSite(Site site, char[] value) throws IOException {
        if (testing != null && testing.account.site != site && Arrays.equals(testing.token, value)) {
            throw new IOException(WRONG_SITE);
        }
        for (var entry : secrets.entrySet()) {
            if (entry.getKey().site != site && Arrays.equals(entry.getValue().token, value)) {
                throw new IOException(WRONG_SITE);
            }
        }
    }

    private static void testConnection(ZenodoClient probe) throws IOException {
        try (probe) {
            probe.testConnection();
        } catch (ZenodoClient.RouteUnavailable blocked) {
            throw new IOException(blocked.getMessage() + "未更改令牌。");
        } catch (IOException | RuntimeException failure) {
            throw new IOException("读取草稿列表失败，未更改令牌。请核对站点、令牌权限及网络。");
        }
    }

    @Override public synchronized void close() {
        closed = true;
        if (prompt != null) prompt.close();
        if (testing != null) {
            Arrays.fill(testing.token, '\0');
            testing.client.close();
        }
        secrets.values().forEach(Secret::close);
        secrets.clear();
    }
}
