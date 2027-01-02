package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.StudioProviders.Manuscript;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider.Request;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;

import java.io.IOException;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/** A local pointer to a completed native writer turn. Workflow and delivery receipts remain authoritative. */
final class CoordinatorCheckpoint {
    private static final String CATEGORY = "codex-coordinators";
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);

    record Detail(Binding binding, Advisor.Choice choice, boolean search) {
        Detail {
            Objects.requireNonNull(binding);
            if (choice.slug().isBlank() || choice.effort().isBlank()) throw new IllegalArgumentException();
        }
        @Override public String toString() { return "Coordinator checkpoint"; }
    }

    private final Manuscript paper;
    private final String file;
    private final Detail previous;
    private final String settings;
    private final Advisor.Choice choice;
    private final boolean search;

    private CoordinatorCheckpoint(Manuscript paper, Request request, String file, Detail previous, String settings) {
        this.paper = paper;
        this.file = file;
        this.previous = previous;
        this.settings = settings;
        choice = new Advisor.Choice(request.model(), request.effort());
        search = request.search();
    }

    static Manuscript select(ResearchSession s) throws IOException {
        if (s.paper == null || !StudioConversationDesk.editable(s) || s.researchInProgress()
                || s.automating() || s.accounts.saving() || !s.progress.isEmpty()) throw new IOException();
        var owner = StudioConsent.previewAccount(s.advisor.profiles()).id();
        var linked = s.consent.binding(s.paper.id());
        if (linked != null && !owner.equals(linked)) throw new IOException();
        return new Manuscript(s, s.notebook.store(), s.paper.id(), owner);
    }

    private static String digest(Object... values) throws IOException {
        return StudioReadTools.hash(JSON.writeValueAsBytes(values));
    }

    private static String file(Manuscript paper) throws IOException {
        var s = paper.room();
        if (s.notebook.store() != paper.store()) throw new IOException();
        var owner = s.advisor.profiles().stream().filter(p -> p.selected() && paper.owner().equals(p.id()))
                .findFirst().flatMap(p -> p.identity()).orElseThrow(IOException::new);
        return digest(s.collection.toString(), paper.id(), paper.owner(), owner.label()) + ".json";
    }

    private static Detail decode(Optional<byte[]> bytes) throws IOException {
        if (bytes.isEmpty() || bytes.get().length == 0) return null;
        var value = JSON.readValue(bytes.get(), Detail.class);
        if (value == null) throw new IOException();
        return value;
    }

    static Detail inspect(Manuscript paper) throws IOException {
        return decode(ProfileFiles.read(paper.room().profile, CATEGORY, file(paper), 16 * 1024 * 1024));
    }

    static Binding read(Manuscript paper) throws IOException {
        var detail = inspect(paper);
        return detail == null ? null : detail.binding();
    }

    /** A delayed revert or opt-out may change only the exact checkpoint seen on the desk. */
    static void replace(Manuscript paper, Binding previous, Binding next) throws IOException {
        if (previous == null || next != null && (!previous.request().equals(next.request())
                || !previous.thread().equals(next.thread()) || !previous.settings().equals(next.settings())))
            throw new IOException();
        ProfileFiles.update(paper.room().profile, CATEGORY, file(paper), bytes -> {
            var current = decode(bytes);
            if (current == null || !current.binding().equals(previous)) throw new IOException();
            return next == null ? new byte[0] : JSON.writeValueAsBytes(new Detail(next, current.choice(), current.search()));
        });
    }

    /** A fresh approval authorizes at most one import, never replay of the previous request. */
    static CoordinatorCheckpoint prepare(Manuscript paper, Request request, ResearchAgent agent, boolean borrowed) {
        try {
            var s = paper.room();
            String file = file(paper);
            var previous = inspect(paper);
            if (!agent.checkpointAllowed()) return null;
            var run = s.notebook.run(paper.id()).orElseThrow(IOException::new);
            var attempt = run.pending();
            if (attempt == null) return null;
            var first = run.history().stream().map(event -> event.attempt()).filter(Objects::nonNull)
                    .findFirst().orElse(attempt);
            var model = s.advisor.modelInfo(paper.owner(), request.model()).orElseThrow(IOException::new);
            var tools = request.tools();
            var owner = StudioConsent.previewAccount(s.advisor.profiles());
            if (!owner.id().equals(paper.owner())) return null;
            var services = new CodexMcpServices(s.profile, owner.id());
            String settings = digest(CodexAppServer.REQUIRED_VERSION, file,
                    owner.lastVerifiedAt().map(Instant::toEpochMilli).orElse(0L),
                    services.revision(), s.questions.approvalsEnabled(),
                    first.id(), attempt.revision(), attempt.rulesVersion(), s.language.english(), s.network.setting(),
                    request.model(), request.effort(), model.contextWindow(), model.autoCompactTokenLimit(),
                    request.searchMode(), tools.proofInventory(), tools.proofSubmission(), tools.definitions());
            var checkpoint = new CoordinatorCheckpoint(paper, request, file, previous, settings);
            if (!borrowed && previous != null && previous.binding().settings().equals(settings)
                    && previous.choice().equals(checkpoint.choice) && previous.search() == request.search()) {
                agent.resumeCoordinator(previous.binding(), settings);
            }
            return checkpoint;
        } catch (IOException | RuntimeException unavailable) {
            // An old profile or an unverifiable pointer cannot grant access to prior messages.
            return null;
        }
    }

    void save(ResearchAgent agent) {
        try {
            var binding = agent.coordinatorBinding(settings);
            if (binding != null && file.equals(file(paper))) {
                save(paper, previous, new Detail(binding, choice, search));
            }
        } catch (IOException | RuntimeException unavailable) {
            // A local checkpoint failure cannot reject a completed turn or authorize a repeated send.
        }
    }

    static void save(Manuscript paper, Detail detail) throws IOException {
        save(paper, null, detail);
    }

    // Keep the last completed pointer through a failed dispatch. A concurrent revert or opt-out wins.
    private static void save(Manuscript paper, Detail previous, Detail detail) throws IOException {
        ProfileFiles.update(paper.room().profile, CATEGORY, file(paper), bytes -> {
            if (!Objects.equals(previous, decode(bytes))) throw new IOException();
            return JSON.writeValueAsBytes(detail);
        });
    }
}
