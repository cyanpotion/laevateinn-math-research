package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/** Local, stage-specific interpretation of an untrusted model proposal. */
public interface Stage {
    record Context(Notebook notebook, Path home, Path profile, ResearchRun run, int edition,
                   int targetPercent, String revision) {
        public String id() { return run.id(); }

        public String currentRevision() throws IOException {
            return revisionOf(notebook, id());
        }

        private static IOException changed() {
            return new IOException("稿件或研究记录已变更，请重新核对。");
        }

        static final class Paused extends IOException {
            private static final long serialVersionUID = 1L;
            private Paused() { super("本轮准备期间已暂停。"); }
        }

        private ResearchRun checkedRun() throws IOException {
            var snapshot = notebook.researchSnapshot(id());
            if (edition != snapshot.edition() || !revision.equals(snapshot.revision())) throw changed();
            return snapshot.run().orElseThrow(Context::changed);
        }

        public void ensureCurrent() throws IOException {
            var saved = checkedRun();
            if (run.acceptsConversation(saved)) return;
            if (saved.pausedSince(run)) throw new Paused();
            throw changed();
        }

        /** Only for recording a received conclusion. Sending and applying still require ensureCurrent. */
        boolean heldReplyOnly() throws IOException {
            var saved = checkedRun();
            if (run.acceptsConversation(saved)) return false;
            int start = run.history().size();
            if (run.pending() == null || !run.pending().equals(saved.pending()) || saved.history().size() <= start) {
                throw changed();
            }
            // A rapid pause/resume withdraws permission even if the current hold is already clear.
            var replay = run;
            for (var event : saved.history().subList(start, saved.history().size())) {
                if (event.conversation()) {
                    replay = replay.post(event.instruction());
                    continue;
                }
                replay = switch (event.action()) {
                    case PAUSE -> replay.pause();
                    case STOP -> replay.stop();
                    case RESUME -> replay.resume();
                    default -> throw changed();
                };
            }
            if (!replay.equals(saved)) throw changed();
            return true;
        }

        @Override public String toString() { return "Stage.Context[step=" + run.step() + "]"; }
    }

    static String revisionOf(Notebook notebook, String id) throws IOException {
        return notebook.store().open(id).versions().isEmpty() ? "opening-" + id
                : LessonBook.revision(notebook.store(), id);
    }

    /** The transport certifies a completed search and allocates a fresh local request ID. */
    record Answer(JsonNode data, String requestId, boolean searched, Instant started, Instant submitted,
                  boolean blindReadOnly, StepReport.Meaning meaning, List<String> searchSources, ProofSources sources,
                  String reviewDigest, boolean coordinatorApproved) {
        public Answer(JsonNode data, String requestId, boolean searched, Instant started, Instant submitted,
                      boolean blindReadOnly, StepReport.Meaning meaning, List<String> searchSources, ProofSources sources,
                      String reviewDigest) {
            this(data, requestId, searched, started, submitted, blindReadOnly, meaning, searchSources, sources,
                    reviewDigest, false);
        }

        public Answer(JsonNode data, String requestId, boolean searched, Instant started, Instant submitted,
                      boolean blindReadOnly, StepReport.Meaning meaning, List<String> searchSources, ProofSources sources) {
            this(data, requestId, searched, started, submitted, blindReadOnly, meaning, searchSources, sources, null);
        }

        public Answer(JsonNode data, String requestId, boolean searched, Instant started, Instant submitted,
                      boolean blindReadOnly, StepReport.Meaning meaning, List<String> searchSources) {
            this(data, requestId, searched, started, submitted, blindReadOnly, meaning, searchSources, null);
        }

        public Answer {
            if (blindReadOnly && sources != null) throw new IllegalArgumentException("Independent review is read-only");
            if (coordinatorApproved && (blindReadOnly || meaning != StepReport.Meaning.COMPLETE
                    && (meaning != StepReport.Meaning.INCOMPLETE || !"continue".equals(data.path("stop").textValue()))))
                throw new IllegalArgumentException("只有协调者可确认本步交付或明确继续的阶段修订。");
            searchSources = searched ? List.copyOf(searchSources) : List.of();
        }

        public Answer(JsonNode data, String requestId, boolean searched, Instant started, Instant submitted,
                      boolean blindReadOnly, StepReport.Meaning meaning) {
            this(data, requestId, searched, started, submitted, blindReadOnly, meaning, List.of());
        }

        public Answer(JsonNode data, String requestId, boolean searched) {
            this(data, requestId, searched, Instant.now(), Instant.now(), false, StepReport.Meaning.COMPLETE);
        }
        @Override public String toString() { return "Stage.Answer[searched=" + searched + "]"; }
    }

    /** Only checks actually read back locally are included. Never deserialize this from a model reply. */
    record Evidence(String revision, List<StepReport.Receipt> receipts, List<String> gaps, boolean requiresPlayer) {
        public Evidence(String revision, List<StepReport.Receipt> receipts, List<String> gaps) {
            this(revision, receipts, gaps, false);
        }

        /** Repeating the same request cannot supply a local prerequisite or human decision. */
        public static Evidence awaiting(Context context, String reason) {
            return new Evidence(context.revision(), List.of(), List.of(reason), true);
        }

        public Evidence {
            if (requiresPlayer && gaps.isEmpty()) throw new IllegalArgumentException("等待玩家操作时须说明原因。");
            receipts = List.copyOf(receipts);
            gaps = List.copyOf(gaps);
        }

        public static Evidence missing(Context context, String reason) {
            return new Evidence(context.revision(), List.of(), List.of(reason));
        }
    }

    /** A JSON schema description of the data object, with no manuscript or private context. */
    String format(boolean independent);

    /** Some revisions require a different procedure before the current stage can continue. */
    default String format(Context context, boolean independent) throws IOException {
        return format(independent);
    }

    /** Resolve the locally approved problem after a switch to a derivative research question. */
    default String question(Context context, String original) throws IOException { return original; }

    /** Additional authorized context for the main agent only, re-read before each request. */
    default String context(Context context) throws IOException { return ""; }

    /** Per-role excerpt of the authorized, anonymous manuscript. Never include another reviewer's notes. */
    default String material(Context context, boolean independent) throws IOException { return ""; }

    /** An initial citation audit may need to be frozen before opening the blind review. */
    default boolean needsIndependent(Context context) throws IOException { return true; }

    /** Interpret only the material fields. The caller separately checks text, intent and transport. */
    Evidence apply(Context context, Answer coordinator, Answer independent) throws IOException, InterruptedException;
}
