package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons.Kind;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAgents;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAgents.View;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexCapabilities;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** The local settings sheet owns these grants. Neither captions nor row IDs contain remote identifiers. */
final class StudioExtensions implements AutoCloseable {
    enum Tab {
        AGENTS(null), SKILLS(Kind.SKILL), PLUGINS(Kind.PLUGIN), APPS(Kind.APP);
        final Kind kind;
        Tab(Kind kind) { this.kind = kind; }
    }

    enum Action {
        SPAWN, ALLOW, REVOKE, SEND, INTERRUPT, WAIT, RESUME, CLOSE,
        REFRESH, LOCAL, ONLINE, ROOT, MARKET, INSTALL, UNINSTALL, ENABLE, DISABLE, SELECT, DESELECT, AUTHORIZE, RESET
    }

    private record Request(Tab tab, Action action, Entry entry, View agent, String input, boolean online) {
        @Override public String toString() { return "Request[" + action + "]"; }
    }

    private final StudioExtensionPage page = new StudioExtensionPage();
    private final Map<Tab, List<Entry>> catalogs = new EnumMap<>(Tab.class);
    private final Map<UUID, StringBuilder> history = new HashMap<>();
    private volatile StudioExtensionScope scope;
    private List<View> agents = List.of();
    private Thread worker;
    private Action running;
    private Request preview;
    private boolean showing;
    private boolean online;
    private Tab tab = Tab.AGENTS;
    private int index;
    private String notice = "";
    private List<String> dependencies = List.of();

    boolean showing() { return showing; }
    Tab tab() { return tab; }
    int index() { return index; }
    String notice() { return notice; }
    boolean busy() { return worker != null; }
    boolean active() {
        return busy() || agents.stream().anyMatch(v -> v.actions().contains(CodexAgents.Action.WAIT));
    }
    boolean waiting() { return running == Action.WAIT; }
    boolean confirming() { return preview != null; }
    boolean hasSession() { return scope != null; }
    boolean loaded() { return tab == Tab.AGENTS || catalogs.containsKey(tab); }
    boolean online() { return online; }

    CodexCapabilities capabilities() {
        var current = scope;
        return current == null ? CodexCapabilities.NONE : current.capabilities();
    }

    CodexCapabilities capabilities(UUID owner, String paper, PaperStore store) {
        var current = scope;
        return current == null ? CodexCapabilities.NONE : current.capabilities(owner, paper, store);
    }

    void paint(StudioCanvas c, ResearchSession s) { page.paint(c, s, this); }

    static String name(Enum<?> value) { return value.name().toLowerCase(Locale.ROOT); }

    private List<Entry> entries() { return catalogs.getOrDefault(tab, List.of()); }

    int size() { return tab == Tab.AGENTS ? agents.size() : entries().size(); }

    private View agent() { return tab == Tab.AGENTS && index < agents.size() ? agents.get(index) : null; }
    private Entry entry() { return index < entries().size() ? entries().get(index) : null; }

    String title(StudioCanvas c, int row) {
        if (tab == Tab.AGENTS) return c.tr("ui.ext.agent") + " " + (row + 1);
        return entries().get(row).name();
    }

    String state(StudioCanvas c, int row) {
        if (tab == Tab.AGENTS) return c.tr("ui.ext.state." + name(agents.get(row).state()));
        var e = entries().get(row);
        String key = e.selected() ? "selected" : !e.available() ? "unavailable" : !e.installed()
                ? tab == Tab.APPS ? "disconnected" : "available" : e.enabled() ? "enabled" : "disabled";
        return c.tr("ui.ext." + key);
    }

    String heading(StudioCanvas c) {
        if (preview != null) return c.tr("ui.ext.confirm") + "  ·  " + c.tr("ui.ext." + name(preview.action()));
        return size() == 0 ? c.tr("ui.ext." + name(tab)) : title(c, index) + "  ·  " + state(c, index);
    }

    String body(StudioCanvas c, ResearchSession s) {
        if (preview != null) {
            String subject = preview.entry() != null ? preview.entry().name() + "\n" + preview.entry().id()
                    : preview.agent() == null ? "" : title(c, index);
            String scopeLabel = switch (preview.action()) {
                case SELECT, ALLOW -> "\n\n" + (s.paper == null ? c.tr("ui.ext.chatOnly")
                        : c.tr("ui.ext.withPaper") + "\n" + s.paper.title());
                default -> "";
            };
            return c.tr("ui.ext.review." + name(preview.action())) + scopeLabel + "\n\n" + subject
                    + (preview.input().isEmpty() ? "" : "\n" + preview.input());
        }
        String info = c.tr("ui.ext.info." + name(tab));
        if (tab == Tab.AGENTS) {
            var child = agent();
            if (child == null) return info;
            var transcript = history.get(child.id());
            return transcript == null ? child.answer() : transcript.toString();
        }
        String needs = dependencies.isEmpty() ? "" : c.tr("ui.ext.needs") + "\n" + String.join("\n", dependencies) + "\n\n";
        var e = entry();
        return needs + (e == null ? info : e.name() + "\n" + e.id() + "\n\n" + e.description() + "\n\n" + info);
    }

    static List<Action> actions(Entry entry) {
        var result = new ArrayList<Action>();
        if (entry.selected()) result.add(Action.DESELECT);
        if (entry.installed()) {
            if (entry.enabled() && entry.available() && !entry.selected()) result.add(Action.SELECT);
            if (entry.enabled() || entry.available()) result.add(entry.enabled() ? Action.DISABLE : Action.ENABLE);
            if (entry.kind() == Kind.PLUGIN) result.add(Action.UNINSTALL);
        } else if (entry.available() && entry.kind() == Kind.PLUGIN) result.add(Action.INSTALL);
        if (entry.kind() == Kind.APP && entry.canAuthorize()) result.add(Action.AUTHORIZE);
        return result;
    }

    List<Action> actions() {
        var result = new ArrayList<Action>();
        if (tab == Tab.AGENTS) {
            result.add(Action.SPAWN);
            result.add(capabilities().multiAgent() ? Action.REVOKE : Action.ALLOW);
            var child = agent();
            if (child != null) {
                for (CodexAgents.Action a : CodexAgents.Action.values()) {
                    if (child.actions().contains(a)) result.add(Action.valueOf(a.name()));
                }
            }
        } else {
            result.add(tab == Tab.PLUGINS ? Action.LOCAL : Action.REFRESH);
            if (tab == Tab.SKILLS) result.add(Action.ROOT);
            if (tab == Tab.PLUGINS) {
                result.add(Action.ONLINE);
                result.add(Action.MARKET);
            }
            if (entry() != null) result.addAll(actions(entry()));
        }
        return result;
    }

    private void select(int row) {
        index = Math.clamp(row, 0, Math.max(0, size() - 1));
        page.reset();
    }

    void key(ResearchSession s, String key) {
        if (!showing) return;
        switch (key) {
            case "ESCAPE" -> press(s, confirming() ? "ext_cancel" : "ext_back");
            case "LEFT" -> page.turn(-1);
            case "RIGHT" -> page.turn(1);
            case "UP", "DOWN", "PAGE_UP", "PAGE_DOWN" -> {
                if (!confirming() && !busy()) {
                    int delta = key.startsWith("PAGE_") ? StudioExtensionPage.ROWS : 1;
                    select(index + (key.endsWith("UP") ? -delta : delta));
                }
            }
            default -> { }
        }
    }

    void press(ResearchSession s, String id) {
        if ("ext_open".equals(id)) {
            showing = true;
            tick(s);
            return;
        }
        if (!showing) return;
        if (id.equals("ext_prev")) { page.turn(-1); return; }
        if (id.equals("ext_next")) { page.turn(1); return; }
        if (preview != null) {
            if (id.equals("ext_cancel")) cancelPreview();
            else if (id.equals("ext_confirm") && page.ready()) {
                var request = preview;
                var approved = scope;
                cancelPreview();
                if (request.action() == Action.SPAWN || request.action() == Action.SEND) {
                    s.approval.usage(() -> submit(s, approved, request));
                } else submit(s, approved, request);
            }
            return;
        }
        if (id.equals("ext_back")) {
            showing = false;
            page.reset();
            return;
        }
        if (id.equals("ext_stop_wait") && waiting()) {
            worker.interrupt();
            return;
        }
        if (busy()) return;
        for (Tab next : Tab.values()) {
            if (id.equals("ext_tab_" + name(next))) {
                tab = next;
                notice = "";
                select(0);
                return;
            }
        }
        if (id.equals("ext_before")) { select(index - StudioExtensionPage.ROWS); return; }
        if (id.equals("ext_after")) { select(index + StudioExtensionPage.ROWS); return; }
        if (id.startsWith("ext_row_")) {
            int row = Integer.parseInt(id.substring("ext_row_".length()));
            if (row >= 0 && row < size()) select(row);
            return;
        }
        if (id.equals("ext_reset") && scope != null) request(s, Action.RESET);
        else for (var action : actions()) {
            if (id.equals("ext_" + name(action))) {
                request(s, action);
                return;
            }
        }
    }

    private void request(ResearchSession s, Action action) {
        if (scope != null && !scope.current(s)) { expire(); return; }
        try {
            if (scope == null) scope = new StudioExtensionScope(s);
        } catch (IOException unavailable) {
            notice = "account";
            return;
        }
        if (scope.model == null && (action == Action.ALLOW || action == Action.SPAWN || action == Action.SELECT)) {
            notice = "model";
            return;
        }
        notice = "";
        var approved = scope;
        var target = tab;
        var selected = switch (action) {
            case ENABLE, DISABLE, SELECT, DESELECT, INSTALL, UNINSTALL, AUTHORIZE -> entry();
            default -> null;
        };
        var child = switch (action) {
            case SEND, WAIT, INTERRUPT, RESUME, CLOSE -> agent();
            default -> null;
        };
        ResearchSession.Edit prepare = input -> {
            if (approved != scope || !showing || tab != target || busy() || preview != null
                    || selected != null && !selected.equals(entry()) || child != null && !child.equals(agent())) {
                notice = "changed";
                return;
            }
            if ((action == Action.SPAWN || action == Action.SEND) && !StudioDialogue.safe(input)) {
                notice = "private";
                return;
            }
            if ((action == Action.ROOT || action == Action.MARKET) && input.isBlank()) {
                notice = "source";
                return;
            }
            boolean remote = action == Action.ONLINE || target == Tab.PLUGINS && online && action != Action.LOCAL;
            var request = new Request(target, action, selected, child, input, remote);
            switch (action) {
                case LOCAL, WAIT, INTERRUPT, RESUME, REVOKE, DESELECT -> submit(s, approved, request);
                default -> { preview = request; page.reset(); }
            }
        };
        switch (action) {
            case SPAWN, SEND, MARKET -> s.edit(s.language.texts().get("ui.ext.input." + name(action)), "", prepare);
            case ROOT -> s.editDirectory(s.language.texts().get("ui.ext.input.root"), "", false, prepare);
            default -> {
                try { prepare.accept(""); }
                catch (IOException invalid) { notice = "error"; }
            }
        }
    }

    private void cancelPreview() {
        preview = null;
        page.reset();
    }

    private void submit(ResearchSession s, StudioExtensionScope approved, Request r) {
        if (approved == null || approved != scope || !approved.current(s)) {
            expire();
            return;
        }
        if (busy() || r.tab() != tab || r.agent() != null && !r.agent().equals(agent())
                || r.entry() != null && !r.entry().equals(entry())) {
            notice = "changed";
            return;
        }
        switch (r.action()) {
            case RESET -> {
                expire();
                notice = "cleared";
                return;
            }
            case ALLOW, REVOKE -> {
                approved.authorize(r.action() == Action.ALLOW, capabilities().addons());
                notice = r.action() == Action.ALLOW ? "allowed" : "revoked";
                return;
            }
            default -> { }
        }
        running = r.action();
        worker = Thread.ofVirtual().name("codex-extensions").start(() -> {
            Runnable result;
            try {
                result = r.tab() == Tab.AGENTS ? agentRequest(s, approved, r) : addonRequest(s, approved, r);
            } catch (InterruptedException interrupted) {
                result = () -> notice = r.action() == Action.WAIT ? "stopped" : "error";
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException | LinkageError failure) {
                // Server diagnostics and local paths stay out of the shared room message and logs.
                String failureKey = s.codex.installed() ? "error" : "codex";
                result = () -> {
                    if (r.tab() != Tab.AGENTS) {
                        // A rejected config write can already have invalidated the old catalog handle.
                        catalogs.remove(r.tab());
                        if (r.tab() == Tab.PLUGINS) catalogs.remove(Tab.SKILLS);
                        approved.refreshApproval();
                        select(0);
                    }
                    notice = failureKey;
                };
            }
            Runnable done = result;
            s.accountUpdate(() -> {
                if (scope != approved) return;
                worker = null;
                running = null;
                if (!approved.current(s)) { expire(); return; }
                done.run();
                tick(s);
                page.reset();
            });
        });
    }

    private Runnable agentRequest(ResearchSession s, StudioExtensionScope approved, Request r)
            throws IOException, InterruptedException {
        if ((r.action() == Action.SPAWN || r.action() == Action.SEND) && s.advisor.refreshUsagePause())
            throw new IOException();
        var service = approved.agents(s);
        var id = r.agent() == null ? null : r.agent().id();
        var selected = switch (r.action()) {
            case SPAWN -> service.spawn(r.input());
            case SEND -> { service.send(r.agent(), r.input()); yield id; }
            case INTERRUPT -> { service.interrupt(id); yield id; }
            case RESUME -> { service.resume(id); yield id; }
            case CLOSE -> { service.close(id); yield id; }
            case WAIT -> { service.await(id); yield id; }
            default -> throw new IllegalStateException();
        };
        return () -> {
            if (!r.input().isEmpty()) append(selected, s.language.texts().get("ui.ext.you"), r.input());
            syncAgents(s);
            for (int i = 0; i < agents.size(); i++) if (agents.get(i).id().equals(selected)) select(i);
            notice = "done";
        };
    }

    private Runnable addonRequest(ResearchSession s, StudioExtensionScope approved, Request r) throws IOException {
        var service = approved.addons(s);
        var entry = r.entry();
        List<String> required = List.of();
        switch (r.action()) {
            case REFRESH, LOCAL, ONLINE -> { }
            case ROOT -> service.addSkillRoot(Path.of(r.input()));
            case MARKET -> service.addMarketplace(r.input().strip());
            case SELECT, DESELECT -> {
                boolean use = r.action() == Action.SELECT;
                service.select(entry, use);
                var selection = service.selection();
                return () -> {
                    approved.authorize(capabilities().multiAgent(), selection);
                    var replacement = new Entry(entry.kind(), entry.id(), entry.name(), entry.description(),
                            entry.installed(), entry.enabled(), use, entry.available(), entry.canAuthorize());
                    catalogs.put(r.tab(), entries().stream().map(e -> e.equals(entry) ? replacement : e).toList());
                    notice = "done";
                };
            }
            case ENABLE, DISABLE -> service.enable(entry, r.action() == Action.ENABLE);
            case INSTALL -> required = List.copyOf(service.install(entry));
            case UNINSTALL -> service.uninstall(entry);
            case AUTHORIZE -> {
                URI url = service.authorization(entry);
                if (!"https".equalsIgnoreCase(url.getScheme()) || !"chatgpt.com".equalsIgnoreCase(url.getHost())
                        || url.getRawUserInfo() != null || !approved.current(s)) throw new IOException();
                Desktop.getDesktop().browse(url);
                return () -> notice = "browser";
            }
            default -> throw new IllegalStateException();
        }
        var needs = required;
        List<Entry> updated;
        try {
            updated = List.copyOf(r.online() ? service.listRemotePlugins() : service.list(r.tab().kind));
        } catch (IOException | RuntimeException failed) {
            if (r.action() == Action.REFRESH || r.action() == Action.LOCAL || r.action() == Action.ONLINE) throw failed;
            var selection = service.selection();
            return () -> {
                approved.authorize(capabilities().multiAgent(), selection);
                if (r.tab() == Tab.PLUGINS) {
                    dependencies = needs;
                    catalogs.remove(Tab.SKILLS);
                }
                catalogs.remove(r.tab());
                select(0);
                notice = "reload";
            };
        }
        var selection = service.selection();
        return () -> {
            approved.authorize(capabilities().multiAgent(), selection);
            if (r.tab() == Tab.PLUGINS) {
                online = r.online();
                dependencies = needs;
                catalogs.remove(Tab.SKILLS);
            }
            catalogs.put(r.tab(), updated);
            int row = 0;
            if (entry != null) {
                for (int i = 0; i < updated.size(); i++) if (entry.id().equals(updated.get(i).id())) row = i;
            }
            select(row);
            notice = needs.isEmpty() ? "done" : "installed";
        };
    }

    private void append(UUID id, String sender, String message) {
        var transcript = history.computeIfAbsent(id, ignored -> new StringBuilder());
        if (!transcript.isEmpty()) transcript.append("\n\n");
        transcript.append(sender).append('\n').append(message);
    }

    private boolean syncAgents(ResearchSession s) {
        var updated = scope.views();
        if (agents.equals(updated)) return false;
        var previous = agent();
        var old = new HashMap<UUID, View>();
        for (var child : agents) old.put(child.id(), child);
        for (var child : updated) {
            var before = old.get(child.id());
            if (!child.answer().isBlank() && (before == null || before.revision() != child.revision()
                    || !child.answer().equals(before.answer()))) {
                append(child.id(), s.language.texts().get("ui.ext.agent"), child.answer());
            }
        }
        agents = updated;
        if (tab == Tab.AGENTS) {
            if (previous != null) {
                for (int i = 0; i < agents.size(); i++) if (previous.id().equals(agents.get(i).id())) index = i;
            }
            if (index >= agents.size()) select(0);
            if (!confirming() && !java.util.Objects.equals(previous, agent())) page.reset();
        }
        return true;
    }

    boolean tick(ResearchSession s) {
        if (scope == null) return false;
        if (!scope.current(s)) {
            expire();
            return true;
        }
        // Publish the original question before a fast completion can append its answer.
        return running != Action.SPAWN && running != Action.SEND && syncAgents(s) && showing;
    }

    private void expire() {
        if (scope != null) scope.close();
        scope = null;
        if (worker != null) worker.interrupt();
        worker = null;
        running = null;
        agents = List.of();
        online = false;
        dependencies = List.of();
        catalogs.clear();
        history.clear();
        cancelPreview();
        index = 0;
        notice = "changed";
    }

    @Override public void close() {
        showing = false;
        expire();
    }
}
