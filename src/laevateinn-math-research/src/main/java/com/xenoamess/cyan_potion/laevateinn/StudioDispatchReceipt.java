package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Bind the first admitted POST of a reservation to this local delegation. Only the budget settles it. */
record StudioDispatchReceipt(Path profile, Path collection, StudioDeskResume.Entry grant) {
    private static final String DIRECTORY = "desk-dispatch";
    private static final int SIZE = 36 + 1 + 64 + 1;

    private String scope() throws IOException {
        return StudioDeskTimes.scope(profile, collection, grant.paperId(), DIRECTORY);
    }

    // One replaceable pointer per paper. No manuscript text, model data or account details on disk.
    private byte[] encode(String scope, ResearchRun.Attempt attempt, UUID request) {
        var calls = attempt.calls();
        String binding = scope + "\0" + grant.owner() + "\0" + grant.started() + "\0" + grant.mode()
                + "\0" + grant.goal() + "\0" + attempt.id() + "\0" + attempt.step() + "\0" + attempt.group()
                + "\0" + attempt.number() + "\0" + attempt.instructionCount() + "\0" + attempt.revision()
                + "\0" + attempt.rulesVersion() + "\0" + (calls == null ? "" : calls.independent() + "\0" + calls.coordinator())
                + "\0" + request;
        return (request + "\t" + StudioReadTools.hash(binding.getBytes(UTF_8)) + "\n").getBytes(US_ASCII);
    }

    void observe(Notebook source, UUID request, boolean independent) {
        try {
            var run = source.run(grant.paperId()).orElseThrow(IOException::new);
            if (run.status() != ResearchRun.Status.PENDING
                    || run.history().getLast().action() != ResearchRun.Action.DISPATCH) return;
            var pending = run.pending();
            var calls = pending.calls();
            if (calls == null ? independent || StudioReview.mayHaveTwoRequests(run)
                    : !request.equals(independent ? calls.independent() : calls.coordinator())) return;
            // A resumed writer may already have consumed a paid independent sheet. Keep its
            // recovery chain intact until the pilot has committed the reuse receipt.
            if (!independent && (run.step() == 5 || run.interruptedBlindReview().isPresent())) return;
            String scope = scope();
            ProfileFiles.update(profile, DIRECTORY, scope, ignored -> encode(scope, pending, request));
        } catch (IOException | RuntimeException unavailable) {
            // The budget reservation already exists. No pointer means no automatic release.
        }
    }

    Optional<UUID> first(ResearchRun run) throws IOException {
        if (!grant.paperId().equals(run.id()) || !StudioReview.awaitingReceipt(run)) return Optional.empty();
        var last = run.history().getLast();
        int index = run.history().size() - 1;
        if (last.action() == ResearchRun.Action.UNKNOWN && last.instructionReceipt() == null) index--;
        if (index < 0 || run.history().get(index).action() != ResearchRun.Action.DISPATCH) return Optional.empty();
        String scope = scope();
        var bytes = ProfileFiles.read(profile, DIRECTORY, scope, SIZE).orElse(null);
        if (bytes == null || bytes.length != SIZE) return Optional.empty();
        try {
            var request = UUID.fromString(new String(bytes, 0, 36, US_ASCII));
            return Arrays.equals(bytes, encode(scope, run.pending(), request))
                    ? Optional.of(request) : Optional.empty();
        } catch (IllegalArgumentException corrupt) {
            return Optional.empty();
        }
    }

    // A refused first POST cannot have initiated a tool, a repair or a second role. A reconnect
    // or a second reserved ID anywhere in the ledger contradicts that evidence, so stop there.
    boolean rejected(BudgetLog log, ResearchRun run, UUID first) {
        var calls = run.pending().calls();
        boolean independent = calls != null && first.equals(calls.independent());
        String other = calls == null ? "" : (independent ? calls.coordinator() : calls.independent()).toString();
        String root = first.toString();
        boolean refused = false;
        for (var row : log.receipts()) {
            var request = row.request();
            if (first.equals(row.reconnectOf()) || request.requestId().equals(other)) return false;
            if (!request.requestId().equals(root)) continue;
            if (refused || row.reconnectOf() != null || row.usage().outcome() != Outcome.REJECTED
                    || !request.equals(BudgetLog.request(grant.owner(), run.id(), run.step(),
                    independent, request.model(), first))) return false;
            refused = true;
        }
        return refused;
    }
}
