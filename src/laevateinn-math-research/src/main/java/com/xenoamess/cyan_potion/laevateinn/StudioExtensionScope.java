package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAddons;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAgents;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexCapabilities;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A local visit can end without ending a delegation. Its grant never follows another book or account. */
final class StudioExtensionScope implements AutoCloseable {
    private final UUID account;
    private final Advisor advisor;
    private final long grant;
    private final String paper;
    private final UUID workspace;
    private final Path collection;
    private final PaperStore store;
    final Advisor.Choice model;
    private volatile boolean active = true;
    private volatile CodexAgents agents;
    private volatile CodexAddons addons;
    private volatile CodexCapabilities approved = CodexCapabilities.NONE;
    private volatile Object authorization;

    StudioExtensionScope(ResearchSession s) throws IOException {
        advisor = s.advisor;
        account = advisor.selectedAccount().orElseThrow(IOException::new);
        grant = s.advisor.selectedGrantRevision();
        collection = s.collection;
        store = s.notebook.store();
        paper = s.paper == null ? "" : s.paper.id();
        workspace = workspace(paper);
        model = choice(s);
        if (!current(s)) throw new IOException();
    }

    private static UUID workspace(String paper) {
        // Old and imported book IDs need not be UUIDs. Never merge two such visits.
        try { return UUID.fromString(paper); }
        catch (IllegalArgumentException unavailable) { return UUID.randomUUID(); }
    }

    private static Advisor.Choice choice(ResearchSession s) {
        try { return s.advisor.resolveChoice(null); }
        catch (Advisor.Notice unavailable) { return null; }
    }

    private boolean granted() {
        try {
            return active && advisor.selectedGrantRevision() == grant && advisor.selectedAccount().filter(account::equals).isPresent()
                    && advisor.planEnabled() && !advisor.usageLimited();
        } catch (Advisor.Notice expired) {
            return false;
        }
    }

    boolean current(ResearchSession s) {
        return granted() && store == s.notebook.store() && collection.equals(s.collection)
                && paper.equals(s.paper == null ? "" : s.paper.id()) && Objects.equals(model, choice(s));
    }

    /** Only called on the extension worker. No filesystem check or process startup in paint/tick. */
    synchronized CodexAddons addons(ResearchSession s) throws IOException {
        if (!granted()) throw new IOException();
        if (addons == null) {
            addons = s.advisor.addons(account, s.codex.verified(), s.profile, s.network, this::granted);
            addons.setLogin(s.deviceLogin.request(s));
        }
        return addons;
    }

    synchronized CodexAgents agents(ResearchSession s) throws IOException {
        if (!granted() || model == null) throw new IOException();
        if (agents == null) {
            var executable = s.codex.verified();
            if (!model.equals(choice(s))) throw new IOException();
            agents = s.advisor.agents(account, workspace, executable, s.profile, s.network, this::granted);
        }
        return agents;
    }

    List<CodexAgents.View> views() {
        var current = agents;
        if (!active || current == null) return List.of();
        return current.list().stream().filter(v -> v.registration().equals(account) && v.paper().equals(workspace)).toList();
    }

    CodexCapabilities capabilities() {
        return active ? approved : CodexCapabilities.NONE;
    }

    CodexCapabilities capabilities(UUID owner, String id, PaperStore books) {
        return account.equals(owner) && store == books && !paper.isEmpty() && paper.equals(id)
                ? capabilities() : CodexCapabilities.NONE;
    }

    void refreshApproval() {
        if (addons != null) authorize(approved.multiAgent(), addons.selection());
    }

    // Invalidate captured approvals even if the same selection is subsequently restored.
    void authorize(boolean multiAgent, CodexAddons.Selection selection) {
        if (!active || model == null || !multiAgent && CodexAddons.Selection.NONE.equals(selection)) {
            authorization = null;
            approved = CodexCapabilities.NONE;
            return;
        }
        var old = approved;
        if (old != CodexCapabilities.NONE && old.multiAgent() == multiAgent && old.addons().equals(selection)) return;
        Object token = new Object();
        var next = new CodexCapabilities(selection, multiAgent, null, () -> authorization == token && granted());
        authorization = token;
        approved = next;
    }

    @Override public void close() {
        active = false;
        approved = CodexCapabilities.NONE;
        Thread.startVirtualThread(() -> {
            synchronized (this) {
                if (agents != null) agents.close();
                if (addons != null) addons.clear();
            }
        });
    }
}
