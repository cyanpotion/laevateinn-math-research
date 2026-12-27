package com.xenoamess.cyan_potion.laevateinn.career;

import com.xenoamess.cyan_potion.laevateinn.career.Evidence.FailureReview;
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
import java.util.Optional;
import java.util.UUID;

/** Only an explicit joint review of a documented overlap can produce a profile receipt. */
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
        selected.comparison(book);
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
    public record Pending(String paperId, String targetId, String revision, int dispatch, String digest) {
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
            try {
                if (!digest.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
                        || book.run(paperId).filter(run::equals).isEmpty()) throw new IOException();
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException(unavailable);
            }
            return bytes;
        }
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
                ? new Pending(run.id(), target, report.revision(), dispatch, digest) : null;
    }
}
