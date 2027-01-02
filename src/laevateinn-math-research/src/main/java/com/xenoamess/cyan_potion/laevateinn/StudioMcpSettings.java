package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.Status;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork;

import java.io.IOException;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;

/** A local-only panel. No service address, tool name, arguments or login state enters an automation command. */
final class StudioMcpSettings implements AutoCloseable {
    private record Session(ResearchSession room, UUID owner, long grant, CodexMcpServices services) {
        boolean current() {
            try {
                return room.advisor.selectedAccount().filter(owner::equals).isPresent()
                        && room.advisor.selectedGrantRevision() == grant;
            } catch (IOException unavailable) {
                return false;
            }
        }
    }

    interface Remote {
        Status inspect(String name, Consumer<URI> login) throws IOException;
        String call(String name, String tool, String arguments) throws IOException;
    }

    private record NativeRemote(Session session, Entry expected) implements Remote {
        @Override public Status inspect(String name, Consumer<URI> login) throws IOException {
            var exe = session.room.codex.verified();
            var route = CodexNetwork.snapshot(session.room.network);
            if (!session.current() || Thread.currentThread().isInterrupted()) throw new IOException();
            var services = session.services.expecting(expected);
            return login == null ? services.status(name, exe, route) : services.login(name, exe, route, login);
        }

        @Override public String call(String name, String tool, String arguments) throws IOException {
            var exe = session.room.codex.verified();
            var route = CodexNetwork.snapshot(session.room.network);
            if (!session.current() || Thread.currentThread().isInterrupted()) throw new IOException();
            return session.services.expecting(expected).call(name, tool, arguments, exe, route);
        }
    }

    record Confirmation(String action, String caution, String subject, Runnable accept) {
        @Override public String toString() { return "MCP confirmation"; }
    }
    @FunctionalInterface private interface Job { Runnable run(Session session) throws IOException; }
    @FunctionalInterface private interface Change { void run(CodexMcpServices services) throws IOException; }
    @FunctionalInterface interface Browser {
        Browser SYSTEM = uri -> java.awt.Desktop.getDesktop().browse(uri);
        void open(URI uri) throws IOException;
    }

    private final Remote remote;
    private final Browser browser;
    private volatile Session session;
    private volatile Thread worker;
    private URI authorization;
    private int formScope;
    List<Entry> entries = List.of();
    List<String> tools = List.of();
    int serverPage, toolPage, reviewPage, reviewPages;
    Entry selected;
    Status status;
    Confirmation confirmation;
    String notice = "";
    boolean cancelling, browsing, needsAccount;

    StudioMcpSettings() { this(null, Browser.SYSTEM); }

    StudioMcpSettings(Remote remote, Browser browser) {
        this.remote = remote;
        this.browser = browser;
    }

    void open(ResearchSession room) {
        if (showing()) return;
        try {
            var owner = room.advisor.selectedAccount().orElseThrow(IOException::new);
            long grant = room.advisor.selectedGrantRevision();
            session = new Session(room, owner, grant, new CodexMcpServices(room.profile, owner));
            load(null, null, null);
        } catch (IOException unavailable) {
            needsAccount = true;
        }
    }

    boolean showing() { return needsAccount || session != null; }
    boolean busy() { return worker != null; }
    String origin() { return authorization == null ? "" : authorization.getScheme() + "://" + authorization.getRawAuthority(); }

    boolean tick(ResearchSession room) {
        if (session == null || session.current()) return false;
        if (formScope != 0 && room.form.scope() == formScope) room.form.clear();
        close();
        room.message = room.language.texts().get("ui.mcp.account");
        room.localizeNotice("ui.mcp.account");
        return true;
    }

    @Override public void close() {
        session = null;
        needsAccount = false;
        var active = worker;
        worker = null;
        if (active != null) active.interrupt();
        resetOperation();
        entries = List.of();
        select(null);
        formScope = 0;
    }

    private void resetOperation() {
        worker = null;
        cancelling = browsing = false;
        authorization = null;
        confirmation = null;
        reviewPage = 0;
        notice = "";
    }

    private void select(Entry entry) {
        selected = entry;
        status = null;
        notice = "";
        toolPage = 0;
        updateTools();
    }

    private void updateTools() {
        var names = new TreeSet<String>();
        if (selected != null) names.addAll(selected.tools());
        if (status != null) names.addAll(status.tools());
        tools = List.copyOf(names);
        toolPage = Math.min(toolPage, Math.max(0, tools.size() - 1) / StudioMcpPage.TOOLS);
    }

    private void run(String pending, String failed, Job job, Runnable retry) {
        var context = session;
        if (busy() || context == null || !context.current()) return;
        notice = pending;
        worker = Thread.ofVirtual().name("MCP settings").unstarted(() -> {
            Thread source = Thread.currentThread();
            Runnable apply;
            try {
                if (source != worker || !context.current()) return;
                apply = job.run(context);
            } catch (IOException | RuntimeException ignored) {
                // Diagnostics can contain login URLs, process arguments and service responses.
                apply = () -> {
                    notice = failed;
                    if (retry != null) retry.run();
                };
            }
            Runnable result = apply;
            context.room.accountUpdate(() -> {
                if (worker != source || context != session || !context.current()) return;
                boolean stopped = cancelling;
                resetOperation();
                if (stopped) notice = "stopped";
                else result.run();
            });
        });
        worker.start();
    }

    private void load(String name, Change change, Runnable retry) {
        var previous = selected;
        var checked = status;
        int page = toolPage;
        run(change == null ? "loading" : "saving", change == null ? "loadFailed" : "saveFailed", context -> {
            if (change != null) change.run(context.services);
            var list = context.services.list();
            return () -> {
                entries = list;
                var match = entries.stream().filter(e -> e.name().equals(name)).findFirst()
                        .orElse(entries.isEmpty() ? null : entries.getFirst());
                select(match);
                serverPage = match == null ? 0 : entries.indexOf(match) / StudioMcpPage.SERVERS;
                if (checked != null && previous != null && match != null && match.enabled()
                        && previous.name().equals(match.name()) && !previous.tools().equals(match.tools())) {
                    status = checked;
                    toolPage = page;
                    updateTools();
                }
                if (change != null) notice = "saved";
            };
        }, retry);
    }

    private void inspect(boolean login) {
        var entry = selected;
        status = null;
        updateTools();
        run(login ? "signingIn" : "checking", login ? "loginFailed" : "checkFailed", context -> {
            var source = Thread.currentThread();
            Consumer<URI> showUrl = uri -> context.room.accountUpdate(() -> {
                if (source == worker && !cancelling && context == session && context.current()) {
                    authorization = uri;
                    notice = "verifyOrigin";
                }
            });
            var result = (remote == null ? new NativeRemote(context, entry) : remote)
                    .inspect(entry.name(), login ? showUrl : null);
            return () -> {
                status = result;
                toolPage = 0;
                updateTools();
                notice = login ? ("oAuth".equals(result.authStatus()) ? "signedIn" : "checkLogin") : "checked";
            };
        }, null);
    }

    private void browse() {
        if (authorization == null || browsing || cancelling || !busy()) return;
        var context = session;
        URI uri = authorization;
        Thread source = worker;
        browsing = true;
        Thread.startVirtualThread(() -> {
            boolean opened = false;
            try {
                if (source == worker && context.current() && source.isAlive() && !source.isInterrupted()) {
                    browser.open(uri);
                    opened = true;
                }
            } catch (IOException | RuntimeException ignored) {
                // Only the origin can be rendered.
            }
            String key = opened ? "awaitLogin" : "browserFailed";
            context.room.accountUpdate(() -> {
                if (worker != source || cancelling || authorization != uri) return;
                browsing = false;
                notice = key;
            });
        });
    }

    private void form(String key, String initial, Consumer<String> accept) {
        var context = session;
        var room = context.room;
        room.form.request("MCP  ·  " + room.language.texts().get("ui.mcp." + key), initial, value -> {
            formScope = 0;
            if (context == session && context.current()) accept.accept(value);
        });
        formScope = room.form.scope();
    }

    private void edit(StudioMcpEditor editor, String rejected) {
        var language = session.room.language;
        String key = editor.stdio() ? "stdioHelp" : "httpHelp";
        form(rejected == null ? key : "invalid", rejected == null ? editor.template(language) : rejected, text -> {
            try {
                var entry = editor.parse(language, text);
                String before = editor.original() == null ? null : editor.original().name();
                load(entry.name(), services -> services.expecting(editor.original()).save(before, entry),
                        () -> edit(editor, text));
            } catch (IllegalArgumentException invalid) {
                edit(editor, text);
            }
        });
    }

    private void tool(String name, boolean trial) {
        var entry = selected;
        boolean allowed = entry.tools().contains(name);
        boolean available = status != null && status.tools().contains(name);
        if (!allowed && !(entry.enabled() && available)) return;
        if (trial) {
            if (!entry.enabled() || !allowed || !available) return;
            form("arguments", "{}", text -> confirmation = new Confirmation("run", "trialWarning", name + "\n" + text, () ->
                    run("running", "callFailed", context -> {
                        var result = (remote == null ? new NativeRemote(context, entry) : remote)
                                .call(entry.name(), name, text);
                        return () -> {
                            if (result.isBlank()) notice = "noResult";
                            else form("result", result, ignored -> {});
                        };
                    }, null)));
            return;
        }
        var granted = new HashSet<>(entry.tools());
        if (allowed) granted.remove(name);
        else granted.add(name);
        var changed = new Entry(entry.name(), entry.url(), entry.enabled(), granted,
                entry.urlHosts(), entry.command(), entry.args());
        Runnable save = () -> load(entry.name(), services -> services.expecting(entry).save(entry.name(), changed), null);
        if (allowed) save.run();
        else confirmation = new Confirmation("allow", "grantWarning", name, save);
    }

    void press(ResearchSession room, String id) {
        if (!showing() || tick(room) || room.form.showing()) return;
        if (id.equals("mcp_back")) { close(); return; }
        if (needsAccount) return;
        if (id.equals("mcp_review_prev")) { reviewPage = Math.max(0, reviewPage - 1); return; }
        if (id.equals("mcp_review_next")) { if (reviewPage + 1 < reviewPages) reviewPage++; return; }
        if (busy()) {
            if (id.equals("mcp_open_browser")) browse();
            if (id.equals("mcp_stop") && !cancelling) {
                cancelling = true;
                authorization = null;
                notice = "stopping";
                worker.interrupt();
            }
            return;
        }
        if (confirmation != null) {
            var request = confirmation;
            confirmation = null;
            reviewPage = 0;
            if (id.equals("mcp_confirm")) request.accept.run();
            return;
        }
        var entry = selected;
        switch (id) {
            case "mcp_add_http" -> edit(new StudioMcpEditor(false, null), null);
            case "mcp_add_stdio" -> edit(new StudioMcpEditor(true, null), null);
            case "mcp_reload" -> load(entry == null ? null : entry.name(), null, null);
            case "mcp_server_prev" -> serverPage = Math.max(0, serverPage - 1);
            case "mcp_server_next" -> { if ((serverPage + 1) * StudioMcpPage.SERVERS < entries.size()) serverPage++; }
            case "mcp_tool_prev" -> toolPage = Math.max(0, toolPage - 1);
            case "mcp_tool_next" -> { if ((toolPage + 1) * StudioMcpPage.TOOLS < tools.size()) toolPage++; }
            case "mcp_edit" -> edit(new StudioMcpEditor(entry.url().isEmpty(), entry), null);
            case "mcp_toggle" -> {
                if (entry.enabled()) load(entry.name(), services -> services.expecting(entry).enable(entry.name(), false), null);
                else confirmation = new Confirmation("enable", entry.url().isEmpty() ? "stdioWarning" : "httpWarning",
                        entry.url().isEmpty() ? entry.command() + "\n" + String.join("\n", entry.args()) : entry.url(),
                        () -> load(entry.name(), services -> services.expecting(entry).enable(entry.name(), true), null));
            }
            case "mcp_remove" -> confirmation = new Confirmation("remove", "removeWarning", entry.name(),
                    () -> load(null, services -> services.expecting(entry).remove(entry.name()), null));
            case "mcp_logout" -> confirmation = new Confirmation("logout", "logoutWarning", entry.name(),
                    () -> load(entry.name(), services -> services.expecting(entry).logout(entry.name()), null));
            case "mcp_login" -> { if (entry.enabled() && !entry.url().isEmpty()) inspect(true); }
            case "mcp_refresh" -> { if (entry.enabled()) inspect(false); }
            default -> {
                if (id.startsWith("mcp_select_")) select(entries.get(Integer.parseInt(id.substring(11))));
                else if (id.startsWith("mcp_allow_") || id.startsWith("mcp_trial_"))
                    tool(tools.get(Integer.parseInt(id.substring(10))), id.startsWith("mcp_trial_"));
            }
        }
    }

    void paint(StudioCanvas canvas) { StudioMcpPage.paint(canvas, this); }
}
