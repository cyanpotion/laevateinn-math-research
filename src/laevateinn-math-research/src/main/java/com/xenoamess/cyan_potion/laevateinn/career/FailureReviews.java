package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.career.Evidence.FailureReview;
import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook;
import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook.Counterexample;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Only an explicit joint review of a documented overlap or refutation can produce a profile receipt. */
public final class FailureReviews {
    private static final String FILE = "failure-reviews.json";
    private final Path profile;

    FailureReviews(Path profile) {
        this.profile = profile.toAbsolutePath().normalize();
    }

    private record Entries(int schema, List<FailureReview> reviews) {}

    private static List<FailureReview> decode(Optional<byte[]> bytes) throws IOException {
        if (bytes.isEmpty()) return List.of();
        try {
            var entries = ShelfLedger.JSON.readValue(bytes.get(), Entries.class);
            var seen = new HashSet<String>();
            if (entries.schema() != 1) throw new IOException();
            for (var entry : entries.reviews()) {
                if (!seen.add(entry.targetId()) || !entry.targetId().matches("[a-zA-Z0-9_-]{1,128}")
                        || !entry.studyEvidenceId().matches("[0-9a-f]{64}")
                        || !UUID.fromString(entry.reviewId()).toString().equals(entry.reviewId())) throw new IOException();
            }
            return List.copyOf(entries.reviews());
        } catch (RuntimeException | IOException invalid) {
            throw new IOException("请核对生涯档案中的失败复盘记录。");
        }
    }

    List<FailureReview> read() throws IOException {
        return decode(ProfileFiles.read(profile, "career", FILE, 16 << 20));
    }

    void confirm(Notebook book, Pending selected) throws IOException {
        // A stale button must not apply to another paper, a replacement receipt or a different goal.
        switch (selected) {
            case Overlap overlap -> overlap.comparison(book);
            case Refutation refutation -> inspect(book, refutation);
        }
        ProfileFiles.update(profile, "career", FILE, saved -> {
            var reviews = new ArrayList<>(decode(saved));
            for (var review : reviews) {
                if (review.targetId().equals(selected.targetId())) return saved.orElseThrow();
            }
            reviews.add(new FailureReview(selected.targetId(), selected.digest(), UUID.randomUUID().toString()));
            return ShelfLedger.JSON.writeValueAsBytes(new Entries(1, reviews));
        });
    }

    /** Stable selection only. Never retain the manuscript, reply, title or player text in the ledger. */
    public sealed interface Pending permits Overlap, Refutation {
        String paperId();
        String targetId();
        String digest();
    }

    /** A collision settled by the player's explicit C decision. */
    public record Overlap(String paperId, String targetId, String revision, int dispatch, String digest)
            implements Pending {
        /** Read only the exact, committed comparison. The studio redacts it before display. */
        public byte[] comparison(Notebook book) throws IOException {
            var store = book.store();
            var run = book.run(paperId).orElseThrow(IOException::new);
            var origin = book.origin(paperId).orElseThrow(IOException::new);
            if (book.topics().cards().stream().noneMatch(card -> card.id().equals(origin.id())
                    && paperId.equals(card.paperId())) || !equals(pending(run, origin.id()))
                    || store.readCommittedEvidence(paperId, "research/workflow/state.json", 64 << 20).isEmpty()) {
                throw new IOException("待复盘的目标或本机记录已改变。");
            }
            if (!revision.equals("opening-" + paperId)) {
                if (!revision.matches("v[1-9][0-9]{0,8}-[0-9a-f]{64}")) throw new IOException();
                int edition = Integer.parseInt(revision.substring(1, revision.indexOf('-')));
                if (edition > store.open(paperId).versions().size()
                        || !revision.equals(LessonBook.archivedRevision(store, paperId, edition))) throw new IOException();
            }
            var bytes = store.readCommittedEvidence(paperId, path(dispatch), 4 << 20).orElseThrow(IOException::new);
            if (!digest.equals(sha256(bytes)) || book.run(paperId).filter(run::equals).isEmpty()) throw new IOException();
            return bytes;
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    /** A verified counterexample still needs the player's decision about the whole research goal. */
    public record Refutation(String paperId, String targetId, int edition, UUID pageId, UUID evidenceId, String digest)
            implements Pending {}

    record Held(String target, int edition) {}

    static boolean canReview(ResearchRun run) {
        if (run.hold() == ResearchRun.Hold.NONE || run.pending() != null || run.step() == 0) return false;
        // Until the derivative has a new manuscript, its saved edition still belongs to the old goal.
        if (run.step() == 1 && run.history().stream().anyMatch(e -> e.action() == Action.DERIVE)) return false;
        return switch (run.phase()) {
            case READY, BLOCKED, LIMIT -> true;
            default -> false;
        };
    }

    private static boolean matches(Counterexample example, Held held) {
        return held != null && example.source().edition() == held.edition();
    }

    // Inspect only explicit links to this player's paused papers, never the whole paper collection.
    List<Refutation> refutations(Notebook book, Map<String, Held> held) throws IOException {
        if (held.isEmpty()) return List.of();
        var ideas = new ConjectureBook(profile, book.store());
        var result = new ArrayList<Refutation>();
        for (var page : ideas.pages()) {
            if (page.history().stream().noneMatch(item -> item.change() instanceof Counterexample example
                    && example.source() != null && matches(example, held.get(example.source().paperId())))) continue;
            var view = ideas.inspect(page.id());
            if (view.status() != ConjectureBook.Status.REFUTED) continue;
            for (var item : view.accepted()) {
                if (!(item.change() instanceof Counterexample example) || example.source() == null) continue;
                var source = example.source();
                var owner = held.get(source.paperId());
                if (!matches(example, owner) || view.needsReview().contains(source)) continue;
                result.add(selection(view, item, owner.target()));
            }
        }
        return result;
    }

    // Bind both the precise statement and the complete review history, including a later re-acceptance.
    private static Refutation selection(ConjectureBook.View view, ConjectureBook.Item item, String target)
            throws IOException {
        var source = ((Counterexample) item.change()).source();
        String digest = sha256(ShelfLedger.JSON.writeValueAsBytes(List.of(view.page(), item.id())));
        return new Refutation(source.paperId(), target, source.edition(), view.page().id(), item.id(), digest);
    }

    List<String> inspect(Notebook book, Refutation chosen) throws IOException {
        var id = chosen.paperId();
        var run = book.run(id).orElseThrow(IOException::new);
        var origin = book.origin(id).orElseThrow(IOException::new);
        if (!canReview(run) || !chosen.targetId().equals(Career.targetId(origin.id(), run))
                || book.topics().cards().stream().noneMatch(card -> card.id().equals(origin.id()) && id.equals(card.paperId()))
                || book.store().readCommittedEvidence(id, "research/workflow/state.json", 64 << 20).isEmpty()) {
            throw new IOException("研究状态已变化，请刷新档案。");
        }
        var view = new ConjectureBook(profile, book.store()).inspect(chosen.pageId());
        var item = view.accepted().stream().filter(i -> i.id().equals(chosen.evidenceId())).findFirst()
                .orElseThrow(IOException::new);
        if (view.status() != ConjectureBook.Status.REFUTED || !(item.change() instanceof Counterexample example)
                || example.source() == null || view.needsReview().contains(example.source())
                || !chosen.equals(selection(view, item, chosen.targetId()))
                || book.store().open(id).versions().size() != chosen.edition()
                || book.run(id).filter(run::equals).isEmpty()) throw new IOException("反例或稿件已变化，请重新复核。");
        var statement = view.page().statement();
        return List.of(statement.precise(), statement.conditions(), example.object(), example.hypothesesChecked(),
                example.violation(), example.replay());
    }

    private static String path(int dispatch) {
        return "research/opening/attempt-" + dispatch + "-prior.txt";
    }

    /** The C decision alone is insufficient. A failed derivative search can also reach that decision. */
    static Pending pending(ResearchRun run, String cardId) {
        var history = run.history();
        if (run.status() != ResearchRun.Status.FAILED || run.step() != 1 || history.size() < 3
                || history.getLast().action() != Action.ABANDON || !run.skipped().isEmpty()) return null;
        int index = history.size() - 2;
        while (index > 0 && switch (history.get(index).action()) {
            case PAUSE, RESUME, STOP -> true;
            default -> false;
        }) index--;
        var collision = history.get(index);
        var attempt = collision.attempt();
        var report = collision.report();
        if (collision.action() != Action.COLLISION || collision.step() != 1 || collision.group() != run.group()
                || report == null || report.meaning() != StepReport.Meaning.COLLISION || report.quote().isBlank()
                || !report.reply().contains(report.quote()) || !collision.gaps().equals(List.of(report.quote()))
                || attempt == null || attempt.step() != 1 || attempt.group() != collision.group()
                || !attempt.revision().equals(report.revision()) || report.receipts().size() != 1) return null;
        int dispatch = index;
        while (dispatch > 0 && history.get(dispatch - 1).action() != Action.DISPATCH) {
            var event = history.get(--dispatch);
            if (event.report() != null || !attempt.equals(event.attempt())) return null;
        }
        if (dispatch == 0 || !attempt.equals(history.get(dispatch - 1).attempt())
                || !attempt.id().equals(run.id() + "-attempt-" + dispatch)) return null;
        var receipt = report.receipts().getFirst();
        String prefix = path(dispatch) + "#";
        if (receipt.check() != StepReport.Check.OVERLAP || !receipt.revision().equals(report.revision())
                || !receipt.location().startsWith(prefix)) return null;
        var digest = receipt.location().substring(prefix.length());
        String target = Career.targetId(cardId, run);
        return digest.matches("[0-9a-f]{64}") && target.matches("[a-zA-Z0-9_-]{1,128}")
                ? new Overlap(run.id(), target, report.revision(), dispatch, digest) : null;
    }
}
