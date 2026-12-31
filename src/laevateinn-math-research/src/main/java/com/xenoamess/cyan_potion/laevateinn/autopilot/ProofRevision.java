package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.AutomaticLeanTrial;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inventory;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofReuse;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStageInventory.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Only a freshly inventoried automatic submission may refer to a previous edition's local runs. */
final class ProofRevision {
    private static final Pattern LINK = Pattern.compile("^(\\[[1-9][0-9]*] .+ )https://\\S+$");

    private ProofRevision() {}

    static Optional<LocalProofVerifier.Outcome> reuse(Context c, Path root, String policy, ClaimDesk.Review review,
                                                     Inventory inventory, AutomaticLeanTrial.Prepared prepared)
            throws InterruptedException {
        if (c.edition() < 2 || c.run().proofRevisionStep() == 0 || !ClaimDesk.automatic(review)) return Optional.empty();
        try {
            var book = c.notebook();
            var store = book.store();
            int prior = c.edition() - 1;
            String revision = LessonBook.archivedRevision(store, c.id(), prior);
            var report = previous(c);
            if (report == null || !revision.equals(report.revision()) || !report.gaps(4).isEmpty()
                    || !sameBody(book.draft(c.id(), prior).orElseThrow(IOException::new).body(),
                            book.draft(c.id(), c.edition()).orElseThrow(IOException::new).body(), review.rows()))
                return Optional.empty();

            var profile = c.profile().toAbsolutePath().normalize();
            var file = ProfileFiles.read(profile, "proof-checks", key(c.id(), revision) + ".json", 4096);
            if (file.isEmpty()) return Optional.empty();
            var pin = JSON.readValue(file.get(), ProofStage.Pin.class);
            if (pin == null || !policy.equals(pin.policy()) || !report.receipts().containsAll(List.of(
                    new StepReport.Receipt(StepReport.Check.INVENTORY, revision, pin.session(), "sha256:" + pin.inventory()),
                    new StepReport.Receipt(StepReport.Check.LOCAL_PROOFS, revision, pin.session(), "sha256:" + pin.replay()))))
                return Optional.empty();

            var bytes = ProofStage.load(c, pin.inventory(), true);
            var old = JSON.readValue(bytes, Inventory.class);
            if (old == null || !revision.equals(old.revision()) || !pin.session().equals(old.session()))
                return Optional.empty();
            var proposal = store.readCommittedEvidence(c.id(), "research/proofs/candidates/v" + prior + ".json")
                    .orElseThrow(IOException::new);
            var projected = project(review, c.edition(), hash(proposal), old);
            if (!pin.review().equals(hash(JSON.writeValueAsBytes(projected)))
                    || !generated(c.id(), prior, hash(store.readVersion(c.id(), prior).getBytes(UTF_8)), projected, old)
                    || !generated(c.id(), c.edition(), hash(store.readVersion(c.id(), c.edition()).getBytes(UTF_8)),
                            review, inventory)) return Optional.empty();
            return ProofReuse.check(profile, root, inventory, prepared, bytes, ProofStage.load(c, pin.replay(), true));
        } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
            if (Thread.interrupted()) throw new InterruptedException();
            return Optional.empty();
        }
    }

    private static StepReport previous(Context c) {
        for (var event : c.run().history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (event.step() == 4 && event.action() == ResearchRun.Action.PASS) return event.report();
        }
        return null;
    }

    // Automatic IDs follow the submitted list, which can differ from Challenge order.
    // Restore each target's actual previous ID before comparing the full review and dependency pins.
    private static ClaimDesk.Review project(ClaimDesk.Review current, int edition, String candidate, Inventory old)
            throws IOException {
        if (old.claims().size() != current.rows().size()) throw new IOException();
        var currentIds = new HashSet<String>();
        var previousIds = new HashSet<String>();
        for (int i = 1; i <= current.rows().size(); i++) {
            currentIds.add("V" + edition + "C" + i);
            previousIds.add("V" + (edition - 1) + "C" + i);
        }
        var ids = new HashMap<String, String>();
        for (int i = 0; i < current.rows().size(); i++) {
            var row = current.rows().get(i);
            var before = old.claims().get(i);
            if (before == null || !row.target().equals(before.target())
                    || !currentIds.remove(row.id()) || !previousIds.remove(before.id())) throw new IOException();
            ids.put(row.id(), before.id());
        }
        var rows = new ArrayList<ClaimDesk.Row>();
        for (var row : current.rows()) {
            if (!ids.keySet().containsAll(row.dependencies())) throw new IOException();
            rows.add(new ClaimDesk.Row(ids.get(row.id()), row.lines(), row.statement(), row.premises(), row.evidence(),
                    row.target(), row.dependencies().stream().map(ids::get).toList()));
        }
        return new ClaimDesk.Review(current.challengeSha256(), rows, List.of(), "", "auto:" + candidate);
    }

    // The manuscript does not delimit the end of every proof. Keep all prose, including
    // continuations and appendices. Only a bibliography entry's final URL may differ.
    static boolean sameBody(String before, String after, List<ClaimDesk.Row> rows) {
        if (before.equals(after)) return true;
        var old = before.lines().toList();
        var next = after.lines().toList();
        if (old.size() != next.size()) return false;
        boolean bibliography = false;
        for (int i = 0; i < old.size(); i++) {
            String line = old.get(i);
            if (line.equals(next.get(i))) {
                if (line.startsWith("# ")) bibliography = line.equals("# References");
                continue;
            }
            var a = LINK.matcher(line);
            var b = LINK.matcher(next.get(i));
            if (!bibliography || !a.matches() || !b.matches() || !a.group(1).equals(b.group(1))) return false;
            int n = i + 1;
            if (rows.stream().anyMatch(row -> row.lines().contains(n) || row.evidence().equals("正文第 " + n + " 行")))
                return false;
        }
        return true;
    }
}
