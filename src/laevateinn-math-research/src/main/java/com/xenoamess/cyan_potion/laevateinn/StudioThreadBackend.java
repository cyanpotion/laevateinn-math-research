package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.StudioProviders.Manuscript;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Snapshot;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/** Capture the selected game conversation before leaving the game thread. Recheck before each native mutation. */
final class StudioThreadBackend implements StudioThreadOperations {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final ResearchSession room;
    private final Manuscript paper;
    private final Binding binding;
    private final Profile approved;
    private final Runnable verify;
    private final int thread;
    private final long revision;

    /** A login object and the roster revision are live checks only. An old authorization never travels on disk. */
    static String settings(ResearchSession room, Profile account, Advisor.Choice model, boolean search,
                           Instant startedAt) throws IOException {
        var capabilities = room.extensions.capabilities();
        if (capabilities.enabled() || !capabilities.valid() || startedAt == null || model == null
                || account.identity().isEmpty() || room.network.damaged()) return null;
        var limits = room.advisor.modelInfo(account.id(), model.slug()).orElse(null);
        var mcp = new CodexMcpServices(room.profile, account.id());
        return StudioReadTools.hash(JSON.writeValueAsBytes(List.of(
                CodexAppServer.REQUIRED_VERSION, startedAt.toString(), account.id(),
                account.identity().orElseThrow().label(), account.lastVerifiedAt().map(Instant::toString).orElse(""),
                model.slug(), model.effort(), limits == null ? 0L : limits.contextWindow(),
                limits == null ? 0L : limits.autoCompactTokenLimit(), room.network.setting(), search,
                room.language.english(), room.questions.approvalsEnabled(), mcp.revision())));
    }

    private StudioThreadBackend(ResearchSession room, Manuscript paper, Binding binding, Runnable verify)
            throws IOException {
        if (binding == null || paper != null && paper.room() != room) throw new IOException();
        this.room = room;
        this.paper = paper;
        this.binding = binding;
        this.verify = verify;
        thread = room.chat.dialogue.current();
        approved = StudioConsent.previewAccount(room.advisor.profiles());
        revision = room.advisor.selectedGrantRevision();
    }

    static StudioThreadBackend open(ResearchSession room, Binding binding, Runnable verify) throws IOException {
        return new StudioThreadBackend(room, null, binding, verify);
    }

    static StudioThreadBackend open(ResearchSession room, Manuscript paper, Binding binding, Runnable verify)
            throws IOException {
        return new StudioThreadBackend(room, paper, binding, verify);
    }

    private void check() throws IOException {
        verify.run();
        if (Thread.currentThread().isInterrupted() || room.accounts.saving() || !room.execution.current()
                || revision != room.advisor.selectedGrantRevision()
                || !StudioAccountActions.sameProfile(approved, StudioConsent.previewAccount(room.advisor.profiles()))
                || room.advisor.selectedAccount().filter(approved.id()::equals).isEmpty()) throw new IOException();
        if (paper != null) {
            if (!paper.owner().equals(approved.id()) || !paper.equals(CoordinatorCheckpoint.select(room))
                    || !binding.equals(CoordinatorCheckpoint.read(paper))) throw new IOException();
        } else {
            var chat = room.chat;
            var dialogue = chat.dialogue;
            if (!room.chatOpen() || !chat.viaCodex(room) || chat.busy() || !dialogue.canRestore(room)
                    || thread != dialogue.current() || !binding.equals(dialogue.binding())
                    || !binding.settings().equals(settings(room, approved, room.advisor.resolveChoice(dialogue.choice()),
                    dialogue.autoSearch(), dialogue.startedAt()))) throw new IOException();
        }
    }

    private CodexConversation controls() throws IOException {
        check();
        Path root = paper == null ? room.profile.resolve("chat") : paper.directory();
        return new CodexConversation(root.resolve(approved.id().toString()), room.codex.verified(), binding,
                this::check, StudioDialogue::safe);
    }

    @Override public Snapshot inspect() throws IOException { return controls().inspect(); }
    @Override public Snapshot add(String text) throws IOException { return controls().add(text); }
    @Override public Snapshot update(Entry entry, String text) throws IOException { return controls().update(entry, text); }
    @Override public Snapshot delete(Entry entry) throws IOException { return controls().delete(entry); }
    @Override public Snapshot take(Entry entry) throws IOException { return controls().take(entry); }
    @Override public Snapshot reorder(List<String> ids) throws IOException { return controls().reorder(ids); }

    @Override public Snapshot revert(String beforeTurnId) throws IOException {
        var result = controls().revert(beforeTurnId);
        check();
        if (paper != null) CoordinatorCheckpoint.replace(paper, binding, result.binding());
        return result;
    }
}
