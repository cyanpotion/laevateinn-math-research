package com.xenoamess.cyan_potion.laevateinn.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable journal and checkpoint for one paper or draw batch. Persist the reservation
 * before issuing the request. Only {@link Status#READY} permits a new dispatch. File writes
 * and rewards are separate idempotent operations keyed by the permanent paper ID.
 */
public record ResearchRun(String id, int limit, int step, int group, int used, Status phase, Hold hold,
                          Attempt pending, List<String> gaps, List<Event> history) {

    /** An unbounded paper still records every attempt. Step zero has a separate draw contract. */
    public static final int UNLIMITED = -1;
    public static final String REFERENCE_CHOICE = "引用核验暂时没有进展。";

    public boolean unlimited() { return groupLimit() == UNLIMITED; }

    public static String limitText(int rounds) {
        return rounds == UNLIMITED ? "不限" : Integer.toString(rounds);
    }

    public String limitText() { return limitText(limit); }

    public String groupLimitText() { return limitText(groupLimit()); }

    /** Scheduler view. A hold temporarily masks the underlying phase. */
    public enum Status { READY, PENDING, UNKNOWN, BLOCKED, PAUSED, STOPPED, LIMIT, COLLISION, SHELVED, POOL, FAILED }

    /** Only explicit player actions change the hold. */
    public enum Hold { NONE, PAUSED, STOPPED }

    /** Local reconciliation context. Never store a transport message in the workflow or its gaps. */
    public enum TransportIssue {
        TIMEOUT, CONNECTION, DISCONNECTED, PROCESS_EXIT, LOCAL_CHANNEL, INVALID_REPLY,
        SERVICE, CANCELLED, LOCAL_IO, LOCAL_FAILURE, CODEX_TURN_FAILED, CODEX_INTERRUPTED
    }

    /** Durable action names for audit and recovery. */
    public enum Action {
        DISPATCH, UNKNOWN, REJECT, INTERRUPT, INSTRUCT, QUARANTINE, RETRY, BLOCK, PASS,
        PAUSE, STOP, RESUME, RECOVER, EXTEND, SKIP, COLLISION, DERIVE, ABANDON, REAUDIT, RECHECK, REPROVE
    }

    /** Potential role calls for one reservation. Only the local budget records actual starts. */
    public record CallIds(UUID independent, UUID coordinator) {
        public CallIds {
            if (independent == null || coordinator == null || independent.equals(coordinator)) {
                throw new IllegalArgumentException("独立核对和协调请求须分别编号");
            }
        }

        public static CallIds random() {
            return new CallIds(UUID.randomUUID(), UUID.randomUUID());
        }

        @Override public String toString() { return "CallIds[local]"; }
    }

    /** Request reservation. Number is one-based within the current group. */
    public record Attempt(String id, int step, int group, int number, String revision,
                          String rulesVersion, int instructionCount,
                          @JsonInclude(JsonInclude.Include.NON_NULL) CallIds calls) {
        public Attempt(String id, int step, int group, int number, String revision,
                       String rulesVersion, int instructionCount) {
            this(id, step, group, number, revision, rulesVersion, instructionCount, null);
        }

        public Attempt {
            if (id.isBlank() || revision.isBlank() || rulesVersion.isBlank()) {
                throw new IllegalArgumentException("派发前须读取当前版本和规范");
            }
            if (calls != null && step != 5 && step != 6) {
                throw new IllegalArgumentException("本步不预留独立核对请求");
            }
        }
    }

    /** Legacy entries have no kind. They retain the original, explicit requirement semantics. */
    public enum MessageKind { CHAT, QUEUED, ANSWER, ACCEPT, DISMISS, WITHDRAW }

    public record Proposal(int basis, String quote, String before, String after, String scope) {
        public Proposal {
            if (basis < 0 || quote.isBlank() || before.isBlank() || after.isBlank()
                    || before.strip().equals(after.strip()) || scope.isBlank()) throw new IllegalArgumentException();
        }
        @Override public String toString() { return "Proposal[private]"; }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Instruction(String id, String text, MessageKind kind, String reference, Proposal proposal) {
        public Instruction(String id, String text) { this(id, text, null, null, null); }
        public static Instruction chat(String text, boolean queued) {
            return new Instruction(UUID.randomUUID().toString(), text,
                    queued ? MessageKind.QUEUED : MessageKind.CHAT, null, null);
        }
        public boolean requirement() { return kind == null || kind == MessageKind.ACCEPT; }
        public boolean message() { return kind == MessageKind.CHAT || kind == MessageKind.QUEUED; }
        @Override public String toString() { return "Instruction[private]"; }
        public Instruction {
            if (proposal != null && kind != MessageKind.ANSWER
                    || (kind == MessageKind.ANSWER || kind == MessageKind.ACCEPT
                    || kind == MessageKind.DISMISS || kind == MessageKind.WITHDRAW) != (reference != null))
                throw new IllegalArgumentException();
            if (id.isBlank() || text.isBlank()) {
                throw new IllegalArgumentException("缺少指令编号或原文");
            }
        }
    }

    /** Local coordinator evidence only. Never copy an instruction or an answer into the receipt. */
    public record InstructionReceipt(UUID coordinator, boolean answered, List<UUID> sameTurn,
                                     @JsonInclude(JsonInclude.Include.NON_NULL) UUID resumedReview) {
        public InstructionReceipt(UUID coordinator, boolean answered, List<UUID> sameTurn) {
            this(coordinator, answered, sameTurn, null);
        }

        public InstructionReceipt {
            Objects.requireNonNull(coordinator);
            sameTurn = List.copyOf(sameTurn);
        }

        @Override public String toString() { return "InstructionReceipt[local]"; }
    }

    /** Original step and group, plus the applicable request, instruction, response and gaps. */
    public record Event(Action action, int step, int group, Attempt attempt, Instruction instruction,
                        StepReport report, List<String> gaps,
                        @JsonInclude(JsonInclude.Include.NON_NULL) InstructionReceipt instructionReceipt,
                        @JsonInclude(JsonInclude.Include.NON_NULL) Integer nextLimit,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String proofRevision,
                        @JsonInclude(JsonInclude.Include.NON_NULL) TransportIssue transportIssue,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String referenceChoiceRevision) {
        public Event(Action action, int step, int group, Attempt attempt, Instruction instruction,
                     StepReport report, List<String> gaps, InstructionReceipt receipt, Integer nextLimit,
                     String proofRevision, TransportIssue transportIssue) {
            this(action, step, group, attempt, instruction, report, gaps, receipt, nextLimit, proofRevision,
                    transportIssue, null);
        }

        public Event(Action action, int step, int group, Attempt attempt, Instruction instruction,
                     StepReport report, List<String> gaps, InstructionReceipt receipt, Integer nextLimit,
                     String proofRevision) {
            this(action, step, group, attempt, instruction, report, gaps, receipt, nextLimit, proofRevision, null);
        }

        public Event(Action action, int step, int group, Attempt attempt, Instruction instruction,
                     StepReport report, List<String> gaps, InstructionReceipt receipt, Integer nextLimit) {
            this(action, step, group, attempt, instruction, report, gaps, receipt, nextLimit, null);
        }

        public Event(Action action, int step, int group, Attempt attempt, Instruction instruction,
                     StepReport report, List<String> gaps, InstructionReceipt instructionReceipt) {
            this(action, step, group, attempt, instruction, report, gaps, instructionReceipt, null);
        }

        public Event(Action action, int step, int group, Attempt attempt, Instruction instruction,
                     StepReport report, List<String> gaps) {
            this(action, step, group, attempt, instruction, report, gaps, null);
        }

        public boolean conversation() {
            return action == Action.INSTRUCT && instruction != null && !instruction.requirement();
        }

        public Event {
            Objects.requireNonNull(action);
            if (referenceChoiceRevision != null && (referenceChoiceRevision.isBlank() || step != 6 || group < 1
                    || action != Action.SKIP && action != Action.RECOVER && action != Action.EXTEND
                    || attempt != null || report != null || instruction != null || instructionReceipt != null
                    || nextLimit != null)) throw new IllegalArgumentException("引用核验选择与稿件不符");
            if (transportIssue != null && (action != Action.UNKNOWN || attempt == null
                    || attempt.step != step || attempt.group != group || instruction != null || report != null
                    || instructionReceipt != null && attempt.calls != null
                    && !attempt.calls.coordinator.equals(instructionReceipt.coordinator))) {
                throw new IllegalArgumentException("待核对原因与请求不符");
            }
            if (action == Action.REPROVE ? proofRevision == null || proofRevision.isBlank()
                    || step != 5 && step != 6 || attempt != null || report != null || instruction != null
                    || instructionReceipt != null || !List.of(REVISION_PROOF_GAP).equals(gaps)
                    : proofRevision != null) throw new IllegalArgumentException("补验事件与稿件不符");
            if (nextLimit != null && (action != Action.EXTEND || step < 1 || step > 7 || group < 1
                    || attempt != null || report != null || instruction != null || instructionReceipt != null
                    || nextLimit < 1)) {
                throw new IllegalArgumentException("只有论文续组可指定正整数轮次");
            }
            gaps = List.copyOf(gaps);
        }
    }

    /** Attach transport evidence to the new settlement before it is appended to the notebook. */
    public ResearchRun withInstructionReceipt(Attempt attempt, InstructionReceipt receipt) {
        var last = history.getLast();
        boolean declinedWriter = last.action == Action.REJECT && (attempt.step == 5 || attempt.step == 6)
                && attempt.calls != null && receipt.resumedReview != null && !receipt.answered && receipt.sameTurn.isEmpty();
        if (!attempt.equals(last.attempt) || last.instructionReceipt != null
                || last.report == null && last.action != Action.INTERRUPT && last.action != Action.UNKNOWN && !declinedWriter
                || attempt.calls != null && !attempt.calls.coordinator.equals(receipt.coordinator)) return this;
        var events = new ArrayList<>(history);
        events.set(events.size() - 1, new Event(last.action, last.step, last.group, attempt, last.instruction,
                last.report, last.gaps, receipt, last.nextLimit, last.proofRevision, last.transportIssue));
        return new ResearchRun(id, limit, step, group, used, phase, hold, pending, gaps, events);
    }

    public ResearchRun {
        Objects.requireNonNull(phase);
        Objects.requireNonNull(hold);
        gaps = List.copyOf(gaps);
        history = List.copyOf(history);
        int rounds = groupLimit(history, limit, step, group);
        boolean bounded = rounds != UNLIMITED;
        if (id.isBlank() || limit < 1 && (limit != UNLIMITED || step == 0)
                || step < 0 || step > 7 || group < 1 || used < 0 || bounded && used > rounds
                || phase == Status.PAUSED && hold == Hold.NONE || phase == Status.STOPPED
                || phase == Status.READY && bounded && used >= rounds || phase == Status.LIMIT && used != rounds
                || (phase == Status.PENDING || phase == Status.UNKNOWN) != (pending != null)
                || pending != null && (pending.step != step || pending.group != group || bounded && used >= rounds
                || pending.number != used + 1)
                || !matchesDispatch(id, phase, pending, history) || !validReservations(id, history)
                || !matchesReferenceChoice(history, step, group, used, phase, gaps)) {
            throw new IllegalArgumentException("研究进度与请求记录不符");
        }
    }

    /** The paper default is immutable. An explicit extension affects only its newly granted group. */
    public int groupLimit() {
        return groupLimit(step, group);
    }

    /** A revision can send the paper back to a prior step with its own partially spent group. */
    public int groupLimit(int forStep, int forGroup) {
        return groupLimit(history, limit, forStep, forGroup);
    }

    private static int groupLimit(List<Event> history, int fallback, int step, int group) {
        if (group <= 1 || step == 0) return fallback;
        for (var event : history.reversed()) {
            if (event.action == Action.DERIVE || step == 7 && event.action == Action.REAUDIT) break;
            if (event.action == Action.EXTEND && event.step == step && event.group == group - 1) {
                return event.nextLimit == null ? fallback : event.nextLimit;
            }
        }
        return fallback;
    }

    // Holds and settlements repeat the same attempt. Only a dispatch allocates new call IDs.
    private static boolean validReservations(String id, List<Event> history) {
        var seen = new HashSet<UUID>();
        int dispatch = -1;
        Event waiting = null;
        boolean held = false;
        for (int i = 0; i < history.size(); i++) {
            var event = history.get(i);
            if (waiting != null) {
                if (event.step != 6 || event.group != waiting.group || !event.gaps.equals(waiting.gaps)) return false;
                if (event.referenceChoiceRevision != null) {
                    if (held || !waiting.report.revision().equals(event.referenceChoiceRevision)) return false;
                    waiting = null;
                } else if (!referenceControl(event)) return false;
            } else if (event.referenceChoiceRevision != null) return false;
            switch (event.action) {
                case DISPATCH -> {
                    dispatch = i;
                    var calls = event.attempt == null ? null : event.attempt.calls;
                    if (calls != null && (!seen.add(calls.independent) || !seen.add(calls.coordinator))) return false;
                }
                case PAUSE, STOP -> held = true;
                case RESUME -> held = false;
                case INSTRUCT -> { }
                default -> {
                    // Validate attributed events even after the request has been settled.
                    if (referenceChoice(event)) waiting = event;
                    if ((event.transportIssue != null || waiting != null) && (dispatch < 0
                            || !event.attempt.equals(history.get(dispatch).attempt)
                            || !event.attempt.id.equals(id + "-attempt-" + (dispatch + 1)))) return false;
                    if (event.action != Action.UNKNOWN) dispatch = -1;
                }
            }
        }
        return true;
    }

    // A refusal releases the slot, so its retry may share every key except the dispatch ID.
    // A damaged checkpoint must not revive an old reservation or resend a live one as READY.
    private static boolean matchesDispatch(String id, Status phase, Attempt pending, List<Event> history) {
        boolean unknown = false;
        for (int i = history.size() - 1; i >= 0; i--) {
            var event = history.get(i);
            switch (event.action) {
                case PAUSE, STOP, RESUME, INSTRUCT -> { } // Do not settle an in-flight request.
                case UNKNOWN -> {
                    if (pending == null || unknown) return false;
                    unknown = true;
                }
                case DISPATCH -> {
                    return pending != null && pending.equals(event.attempt)
                            && pending.step == event.step && pending.group == event.group
                            && pending.id.equals(id + "-attempt-" + (i + 1))
                            && unknown == (phase == Status.UNKNOWN)
                            && pending.instructionCount == history.subList(0, i).stream()
                                    .filter(e -> e.action == Action.INSTRUCT && !e.conversation()).count();
                }
                default -> { return pending == null; }
            }
            if (!Objects.equals(event.attempt, pending)) return false;
        }
        return pending == null;
    }

    /** Only legacy draws have a finite default. Papers run until completion or an actual hold. */
    public static ResearchRun start(String id, int step) {
        return start(id, step, step == 0 ? 10 : UNLIMITED);
    }

    /** Step zero is a batch. Imported papers start without credit for earlier steps. */
    public static ResearchRun start(String id, int step, int limit) {
        return new ResearchRun(id, limit, step, 1, 0, Status.READY, Hold.NONE, null, List.of(), List.of());
    }

    /** Current scheduler state, including any player hold. */
    public Status status() {
        return switch (hold) {
            case NONE -> phase;
            case PAUSED -> Status.PAUSED;
            case STOPPED -> Status.STOPPED;
        };
    }

    /** Only accepted, settled main requests count. */
    public int total() {
        return (int) history.stream().filter(e -> e.report != null || e.action == Action.INTERRUPT).count();
    }

    /** The reservation binds only explicit changes. Conversation never invalidates a proof. */
    public int requirementCount() {
        return (int) history.stream().filter(e -> e.action == Action.INSTRUCT && !e.conversation()).count();
    }

    /** Compare the complete checkpoint, allowing only additional conversation on this exact run. */
    public boolean acceptsConversation(ResearchRun saved) {
        if (equals(saved)) return true;
        if (saved == null || !id.equals(saved.id) || limit != saved.limit || step != saved.step || group != saved.group
                || used != saved.used || phase != saved.phase || hold != saved.hold || !Objects.equals(pending, saved.pending)
                || !gaps.equals(saved.gaps) || saved.history.size() <= history.size()
                || !history.equals(saved.history.subList(0, history.size()))) return false;
        return saved.history.subList(history.size(), saved.history.size()).stream()
                .allMatch(e -> e.conversation() && e.step == step && e.group == group
                        && Objects.equals(e.attempt, pending) && e.gaps.equals(gaps)
                        && e.report == null && e.instructionReceipt == null);
    }

    public List<Instruction> openMessages() {
        var done = new HashSet<String>();
        var messages = new ArrayList<Instruction>();
        for (var event : history.reversed()) {
            if (event.action == Action.DERIVE) break;
            var item = event.instruction;
            if (item == null) continue;
            if (item.reference != null) done.add(item.reference);
            if (item.message() && !done.contains(item.id)
                    && (item.kind != MessageKind.QUEUED || pending == null || !pending.equals(event.attempt)))
                messages.add(item);
        }
        return List.copyOf(messages.reversed());
    }

    public Optional<Instruction> proposal() {
        var dismissed = new HashSet<String>();
        for (var event : history.reversed()) {
            if (event.action == Action.DERIVE) break;
            var item = event.instruction;
            if (item == null) continue;
            if (item.requirement()) break;
            if (item.kind == MessageKind.DISMISS) dismissed.add(item.reference);
            if (item.proposal != null && item.proposal.basis == requirementCount() && !dismissed.contains(item.id))
                return Optional.of(item);
        }
        return Optional.empty();
    }

    public Optional<Instruction> queuedMessage() {
        var withdrawn = new HashSet<String>();
        for (var event : history.reversed()) {
            if (event.action == Action.DERIVE || event.action == Action.DISPATCH) break;
            var item = event.instruction;
            if (item == null) continue;
            if (item.reference != null) withdrawn.add(item.reference);
            if (item.kind == MessageKind.QUEUED && !withdrawn.contains(item.id)) return Optional.of(item);
        }
        return Optional.empty();
    }

    public ResearchRun post(Instruction item) {
        requireOpen();
        if (item.kind == null || instructions().stream().anyMatch(old -> old.id.equals(item.id)))
            throw new IllegalArgumentException();
        switch (item.kind) {
            case CHAT, QUEUED -> { }
            case WITHDRAW -> queuedMessage().filter(q -> q.id.equals(item.reference)).orElseThrow();
            case ANSWER -> {
                if (status() != Status.PENDING) throw new IllegalStateException();
                var source = openMessages().stream().filter(q -> q.id.equals(item.reference)).findFirst().orElseThrow();
                if (item.proposal != null && (item.proposal.basis != requirementCount()
                        || !source.text.contains(item.proposal.quote))) throw new IllegalArgumentException();
            }
            case DISMISS, ACCEPT -> {
                var origin = proposal().filter(p -> p.id.equals(item.reference)).orElseThrow();
                if (item.kind == MessageKind.ACCEPT) {
                    if (!item.text.equals(changeText(origin))) throw new IllegalArgumentException();
                    return applyInstruction(item);
                }
            }
        }
        return record(Action.INSTRUCT, phase, hold, step, group, used, pending, gaps, null, item);
    }

    public static String changeText(Instruction message) {
        return "适用范围　" + message.proposal.scope + "\n研究要求　" + message.proposal.after;
    }

    /** Ordered entries, including those that arrived during a request. */
    public List<Instruction> instructions() {
        return history.stream().map(Event::instruction).filter(Objects::nonNull).toList();
    }

    /** Only skips on this target. Earlier decisions remain in the history. */
    public Set<Integer> skipped() {
        var steps = new HashSet<Integer>();
        for (Event event : history) {
            switch (event.action) {
                case DERIVE -> steps.clear();
                case REAUDIT -> steps.remove(6);
                case SKIP -> steps.add(event.step);
                default -> { }
            }
        }
        return Set.copyOf(steps);
    }

    /** Reserve a unique request even after a previous reservation was refused. */
    public ResearchRun dispatch(String revision, String rulesVersion) {
        return dispatch(revision, rulesVersion, null);
    }

    public ResearchRun dispatch(String revision, String rulesVersion, CallIds calls) {
        require(Status.READY);
        var request = new Attempt(id + "-attempt-" + (history.size() + 1), step, group, used + 1,
                revision, rulesVersion, requirementCount(), calls);
        return change(Action.DISPATCH, Status.PENDING, used, request, gaps, null);
    }

    /** Keep the reservation until a definitive transport outcome is known. */
    public ResearchRun uncertain(String attemptId) {
        return uncertain(attemptId, null);
    }

    public ResearchRun uncertain(String attemptId, TransportIssue issue) {
        if (!matches(attemptId) || phase == Status.UNKNOWN) return this;
        var events = new ArrayList<>(history);
        events.add(new Event(Action.UNKNOWN, step, group, pending, null, null, gaps, null, null, null, issue));
        return new ResearchRun(id, limit, step, group, used, Status.UNKNOWN, hold, pending, gaps, events);
    }

    /** A player hold or instruction may follow UNKNOWN while the same reservation is still pending. */
    public TransportIssue pendingIssue() {
        if (phase != Status.UNKNOWN) return null;
        for (var event : history.reversed()) {
            if (event.action == Action.UNKNOWN && pending.equals(event.attempt)) return event.transportIssue;
        }
        return null;
    }

    /** Confirmed refusal before acceptance. Release the slot and wait for the blocker. */
    public ResearchRun reject(String attemptId, String reason) {
        return matches(attemptId) ? change(Action.REJECT, Status.BLOCKED, used, null, withGap(reason), null) : this;
    }

    /** A pause can be cleared while preparation is still unwinding. Check the whole intervening journal. */
    public boolean pausedSince(ResearchRun reservation) {
        int first = reservation.history.size();
        if (phase != Status.PENDING || reservation.status() != Status.PENDING
                || !pending.equals(reservation.pending) || history.size() <= first
                || reservation.history.getLast().action != Action.DISPATCH
                || history.get(first).action != Action.PAUSE) return false;
        var replay = reservation;
        for (var event : history.subList(first, history.size())) {
            switch (event.action) {
                case PAUSE -> replay = replay.pause();
                case RESUME -> replay = replay.resume();
                default -> { return false; }
            }
        }
        return equals(replay);
    }

    /** The caller has not sent any request. Never infer that fact from an old rejection or its text. */
    public ResearchRun releaseUnsent(ResearchRun reservation, String reason) {
        if (phase != Status.PENDING || !pending.equals(reservation.pending)) return this;
        if (!pausedSince(reservation)) return reject(pending.id, reason);
        // Commit both events together. Keep the original hold, counters and unresolved work.
        return reject(pending.id, "暂停前尚未发出请求").change(Action.RECOVER, Status.READY, used, null, gaps, null);
    }

    /** Accepted but irrecoverable. Never interpret stream fragments as a response. */
    public ResearchRun interrupted(String attemptId, String reason) {
        return matches(attemptId) ? change(Action.INTERRUPT, Status.BLOCKED, used + 1, null, withGap(reason), null) : this;
    }

    /**
     * Return the original independent request to look up for this reservation. The caller must
     * separately verify the saved answer and its authorization. No new call ID is allocated here.
     */
    public Optional<UUID> interruptedReview() {
        if (status() != Status.PENDING || step != 5) return Optional.empty();
        return interruptedReview(history.size() - 1, pending);
    }

    /** A citation reader can be looked up only after the interrupted reservation was settled and recovered. */
    public Optional<UUID> interruptedBlindReview() {
        if (status() != Status.PENDING || step != 6) return Optional.empty();
        return interruptedReview(history.size() - 1, pending);
    }

    /** Recheck the same chain after the comparison has passed, including on a cold reopen. */
    public Optional<UUID> resumedBlindReview(Event passed) {
        if (passed.step != 6 || passed.action != Action.PASS || passed.attempt == null
                || passed.attempt.step != 6 || passed.attempt.calls == null) return Optional.empty();
        var receipt = passed.instructionReceipt;
        if (receipt == null || !receipt.answered || !receipt.sameTurn.isEmpty() || receipt.resumedReview == null
                || !passed.attempt.calls.coordinator.equals(receipt.coordinator)) return Optional.empty();
        int pass = history.lastIndexOf(passed);
        int sent = beforePlayerHolds(pass);
        if (sent < 0 || !validReviewHolds(sent, pass, passed.attempt)) return Optional.empty();
        return interruptedReview(sent, passed.attempt).filter(receipt.resumedReview::equals);
    }

    private Optional<UUID> interruptedReview(int dispatch, Attempt next) {
        int task = next.step;
        if (task != 5 && task != 6 || !reviewDispatch(dispatch, next)
                || next.instructionCount != history.subList(0, dispatch).stream()
                        .filter(event -> event.action == Action.INSTRUCT && !event.conversation()).count()) return Optional.empty();
        UUID origin = null;
        while (dispatch > 0) {
            // Validate player controls separately. A pause can straddle the settlement or recovery,
            // or be cleared while the request is still in flight.
            int i = beforePlayerHolds(dispatch);
            if (i < 0) return Optional.empty();
            boolean extended = history.get(i).action == Action.EXTEND;
            int priorGroup = extended ? next.group - 1 : next.group;
            if (extended) {
                if (!reviewControl(history.get(i), task, priorGroup)) return Optional.empty();
                i = beforePlayerHolds(i);
            }
            if (i < 0 || history.get(i).action != Action.RECOVER || !reviewControl(history.get(i), task, priorGroup))
                return Optional.empty();
            i = beforePlayerHolds(i);
            if (i < 1) return Optional.empty();
            var interrupted = history.get(i);
            var prior = interrupted.attempt;
            // A writer rejected after loading a sheet has consumed no new round. Only a
            // recorded reuse can bridge a rejection, never start a new chain of its own.
            boolean declinedWriter = interrupted.action == Action.REJECT;
            if (declinedWriter && (extended || interrupted.instructionReceipt == null
                    || interrupted.instructionReceipt.resumedReview == null)) return Optional.empty();
            if (interrupted.action != Action.INTERRUPT && !declinedWriter
                    || interrupted.step != task || interrupted.group != priorGroup
                    || interrupted.report != null || interrupted.instruction != null || prior == null
                    || prior.step != task || prior.group != priorGroup || !prior.revision.equals(next.revision)
                    || !prior.rulesVersion.equals(next.rulesVersion) || prior.instructionCount != next.instructionCount
                    || !interrupted.gaps.equals(history.get(dispatch).gaps)) return Optional.empty();
            if (extended ? next.number != 1 || prior.number != groupLimit(task, priorGroup)
                    : next.number != prior.number + (declinedWriter ? 0 : 1)) return Optional.empty();
            var receipt = interrupted.instructionReceipt;
            // Only citation audits checkpoint before the coordinator starts. UNKNOWN alone
            // never releases the reservation. A later explicit loss decision settles it.
            i = beforePlayerHolds(i);
            if (task == 6 && i >= 0 && history.get(i).action == Action.UNKNOWN) {
                var unknown = history.get(i);
                if (unknown.step != task || unknown.group != priorGroup || !prior.equals(unknown.attempt)
                        || unknown.instruction != null || unknown.report != null || receipt != null)
                    return Optional.empty();
                receipt = unknown.instructionReceipt;
                i = beforePlayerHolds(i);
            }
            if (!reviewDispatch(i, prior) || !validReviewHolds(i, dispatch, prior)) return Optional.empty();
            if (receipt != null && (receipt.answered || !prior.calls.coordinator.equals(receipt.coordinator)
                    || !receipt.sameTurn.isEmpty()))
                return Optional.empty();
            if (receipt == null || receipt.resumedReview == null) {
                UUID request = prior.calls.independent;
                return origin == null || origin.equals(request) ? Optional.of(request) : Optional.empty();
            }
            if (origin != null && !origin.equals(receipt.resumedReview)) return Optional.empty();
            origin = receipt.resumedReview;
            next = prior;
            dispatch = i;
        }
        return Optional.empty();
    }

    private int beforePlayerHolds(int index) {
        while (--index >= 0) {
            if (history.get(index).conversation()) continue;
            switch (history.get(index).action) {
                case PAUSE, STOP, RESUME -> { }
                default -> { return index; }
            }
        }
        return index;
    }

    // A hold never changes the attempt, group or gaps. A completed local check may settle
    // while held, but another dispatch always requires a matching player resume.
    private boolean validReviewHolds(int sent, int end, Attempt prior) {
        Hold state = Hold.NONE;
        Attempt active = prior;
        int group = prior.group;
        for (int i = sent + 1; i < end; i++) {
            var event = history.get(i);
            switch (event.action) {
                case PAUSE -> {
                    if (state != Hold.NONE) return false;
                    state = Hold.PAUSED;
                }
                case STOP -> {
                    if (state == Hold.STOPPED) return false;
                    state = Hold.STOPPED;
                }
                case RESUME -> {
                    if (state == Hold.NONE) return false;
                    state = Hold.NONE;
                }
                case INTERRUPT, REJECT -> { active = null; continue; }
                case EXTEND -> {
                    if (state != Hold.NONE) return false;
                    group++;
                    continue;
                }
                default -> { continue; }
            }
            if (event.step != prior.step || event.group != group || !Objects.equals(event.attempt, active)
                    || event.report != null || event.instruction != null || event.instructionReceipt != null
                    || !event.gaps.equals(history.get(i - 1).gaps)) return false;
        }
        return state == Hold.NONE || history.get(end).action == Action.PASS;
    }

    private boolean reviewDispatch(int index, Attempt attempt) {
        if (index < 0 || attempt.calls == null || attempt.group < 1 || attempt.number < 1
                || !attempt.id.equals(id + "-attempt-" + (index + 1))) return false;
        var sent = history.get(index);
        return sent.action == Action.DISPATCH && sent.step == attempt.step && sent.group == attempt.group
                && attempt.equals(sent.attempt) && sent.report == null && sent.instruction == null
                && sent.instructionReceipt == null;
    }

    private static boolean reviewControl(Event event, int task, int group) {
        return event.step == task && event.group == group && event.attempt == null && event.report == null
                && event.instruction == null && event.instructionReceipt == null;
    }

    /** Restored in-flight requests need reconciliation. Clear a known blocker only once resolved. */
    public ResearchRun recover() {
        if (referenceBlock() != null) return this;
        return switch (phase) {
            case PENDING -> uncertain(pending.id);
            case BLOCKED -> change(Action.RECOVER, next(used), used, null, gaps, null);
            default -> this;
        };
    }

    /** Record a changed instruction once. An older pending proposal is quarantined on return. */
    public ResearchRun instruct(String messageId, String text) {
        return applyInstruction(new Instruction(messageId, text));
    }

    private ResearchRun applyInstruction(Instruction instruction) {
        String messageId = instruction.id;
        for (Instruction earlier : instructions()) {
            if (earlier.id.equals(messageId)) {
                if (!earlier.equals(instruction)) {
                    throw new IllegalArgumentException("指令编号已使用");
                }
                return this;
            }
        }
        requireOpen();
        if (phase == Status.PAUSED) {
            return record(Action.INSTRUCT, next(used), hold, step, group, used, null,
                    withGap("已收到新指令，恢复后须重新核对"), null, instruction);
        }
        return record(Action.INSTRUCT, phase, hold, step, group, used, pending, gaps, null, instruction);
    }

    /** Settle a request on its original frozen revision. Duplicate or foreign IDs are ignored. */
    public ResearchRun finish(String attemptId, StepReport report) {
        return matches(attemptId) ? finish(attemptId, pending.revision, report) : this;
    }

    /** Settle after an authorized edit, using the independently re-read working revision. */
    public ResearchRun finish(String attemptId, String currentRevision, StepReport report) {
        if (!matches(attemptId)) {
            return this;
        }
        Objects.requireNonNull(report);
        int count = used + 1;
        if (pending.instructionCount != requirementCount() || !report.revision().equals(currentRevision)) {
            return change(Action.QUARANTINE, next(count), count, null,
                    withGap("指令或版本已变更，旧提案已隔离，须重读"), report);
        }
        if (step != 0 && report.confirmedCollision()) {
            return change(Action.COLLISION, Status.COLLISION, count, null, List.of(report.quote()), report);
        }
        var missing = new ArrayList<>(report.gaps(step));
        if (step == 1 && history.stream().anyMatch(e -> e.action == Action.DERIVE)
                && report.uniqueCurrent(StepReport.Check.DERIVATIVE) == null) {
            missing.add("请另存衍生目标并重新查重");
            if (count == groupLimit() || report.meaning() == StepReport.Meaning.BLOCKED) {
                return change(Action.COLLISION, Status.COLLISION, count, null, missing, report);
            }
        }
        if (step == 5 && !hasPreviousReview(report)) {
            missing.add("须在两次独立轮次分别提交审稿记录");
        }
        if (missing.isEmpty()) {
            // Count a late answer once, but wait for consent before advancing or shelving.
            return hold == Hold.NONE ? advance(Action.PASS, report)
                    : change(Action.PASS, Status.PAUSED, count, null, List.of(), report);
        }
        if (report.meaning() == StepReport.Meaning.BLOCKED) {
            // A settled blocked answer still spent the last request. Expose the
            // end-of-group choices immediately, without forcing a fictitious recovery.
            return change(Action.BLOCK, count == groupLimit() ? Status.LIMIT : Status.BLOCKED, count, null, missing, report);
        }
        return change(Action.RETRY, next(count), count, null, missing, report).routeRevision();
    }

    /** Only a local post-save assessment can require a new proof. A model may quote the same text. */
    public static final String REVISION_PROOF_GAP = "新版须返回第 4 步，重新核验全文证明并取得独立复核意见。";

    public static boolean requiresRevisionProof(Event event) {
        return event.action == Action.RETRY && (event.step == 5 || event.step == 6)
                && event.attempt != null && event.attempt.step == event.step && event.attempt.group == event.group
                && event.report != null && !event.attempt.revision.equals(event.report.revision())
                && event.report.localGaps().contains(REVISION_PROOF_GAP);
    }

    /** Manuscript saves outside a model round have no associated request or review score. */
    public ResearchRun reproveIfChanged(String revision) {
        if (status() != Status.READY || step != 5 && step != 6 || skipped().contains(4)) return this;
        for (var event : history.reversed()) {
            if (event.action == Action.DERIVE) break;
            if (event.step != 4 || event.action != Action.PASS) continue;
            if (event.report == null || event.attempt == null || event.report.revision().equals(revision)) break;
            var events = new ArrayList<>(history);
            events.add(new Event(Action.REPROVE, step, group, null, null, null,
                    List.of(REVISION_PROOF_GAP), null, null, revision));
            return new ResearchRun(id, limit, step, group, used, phase, hold, null, gaps, events).routeRevision();
        }
        return this;
    }

    private record Continuation(int step, int group, int used, String revision, int editStep) {}

    /** The step that changed the manuscript under verification, even after several proof retries. */
    public int proofRevisionStep() {
        if (step != 4 || status() != Status.PENDING || pending == null) return 0;
        var continuation = revisionContinuation();
        if (continuation == null || !pending.revision.equals(continuation.revision)) return 0;
        return continuation.editStep;
    }

    // Recover the editing step from its settled request, including a later decision at the limit.
    // This also works after proof retries, pauses, transport recovery and notebook reloads.
    private Continuation revisionContinuation() {
        Event decision = null;
        for (var event : history.reversed()) {
            if (decision == null) {
                if (event.action == Action.DERIVE) return null;
                if (event.step == 4) continue;
                if (event.action == Action.EXTEND || event.step == 5 && event.action == Action.SKIP) {
                    decision = event;
                    continue;
                }
            } else {
                if (event.step != decision.step || event.group != decision.group) return null;
                if (event.action == Action.PAUSE || event.action == Action.STOP
                        || event.action == Action.RESUME || event.action == Action.INSTRUCT) continue;
            }
            if (decision == null && event.action == Action.REPROVE) {
                // Recover the last settled ordinal, including interrupted calls but not pre-send rejects.
                int spent = 0;
                for (var past : history.reversed()) {
                    if (past.action == Action.DERIVE) break;
                    if (past.step != event.step || past.group != event.group || past.attempt == null) continue;
                    if (past.report != null || past.action == Action.INTERRUPT) {
                        spent = past.attempt.number;
                        break;
                    }
                }
                return new Continuation(event.step, event.group, spent, event.proofRevision, event.step);
            }
            if (!requiresRevisionProof(event)) return null;
            if (decision == null) return new Continuation(event.step, event.group, event.attempt.number, event.report.revision(), event.step);
            if (event.attempt.number != groupLimit(event.step, event.group)) return null;
            // Extending the editing step grants its next group. Skipping review still requires proof.
            return decision.action == Action.EXTEND ? new Continuation(event.step, event.group + 1, 0, event.report.revision(), event.step)
                    : new Continuation(6, 1, 0, event.report.revision(), event.step);
        }
        return null;
    }

    private ResearchRun routeRevision() {
        // An edit on the last round must settle the editing group's limit before routing to proof.
        if (phase != Status.READY || (step != 5 && step != 6)
                || revisionContinuation() == null || skipped().contains(4)) return this;
        int proofGroup = 1;
        int spent = 0;
        for (var event : history.reversed()) {
            if (event.action == Action.DERIVE) break;
            if (event.step == 4 && event.action == Action.PASS && event.attempt != null) {
                proofGroup = event.group;
                spent = event.attempt.number;
                break;
            }
        }
        var target = spent == groupLimit(4, proofGroup) ? Status.LIMIT : Status.READY;
        return new ResearchRun(id, limit, 4, proofGroup, spent, target, hold, null,
                List.of(REVISION_PROOF_GAP), history);
    }

    /** An independent search rejected before a scorecard was accepted is not an intervening review. */
    public static boolean skippedSearch(Event event, Attempt anchor) {
        var attempt = event.attempt();
        return anchor != null && (anchor.step() == 5 || anchor.step() == 6)
                && event.step() == anchor.step() && attempt != null && attempt.step() == event.step()
                && attempt.group() == event.group() && attempt.calls() != null
                && attempt.revision().equals(anchor.revision()) && attempt.rulesVersion().equals(anchor.rulesVersion())
                && attempt.instructionCount() == anchor.instructionCount() && event.action() == Action.RETRY
                && StepReport.missingReviewSource(anchor.revision()).equals(event.report());
    }

    private boolean hasPreviousReview(StepReport current) {
        for (Event event : history.reversed()) {
            if (event.step != step || event.action == Action.INSTRUCT
                    || event.action == Action.QUARANTINE || event.action == Action.INTERRUPT) {
                return false;
            }
            if (event.report != null && !skippedSearch(event, pending)) {
                var prior = event.report.review();
                var latest = current.review();
                return prior != null && latest != null && event.attempt != null
                        && event.attempt.rulesVersion.equals(pending.rulesVersion)
                        && prior.independentOf(latest);
            }
        }
        return false;
    }

    /** Stop scheduling while retaining any reserved slot. */
    public ResearchRun pause() {
        requireOpen();
        return hold == Hold.NONE ? hold(Action.PAUSE, Hold.PAUSED) : this;
    }

    /** Keep a resumable checkpoint without granting a new group. */
    public ResearchRun stop() {
        requireOpen();
        return hold == Hold.STOPPED ? this : hold(Action.STOP, Hold.STOPPED);
    }

    /** Clear only a player hold. A pending decision or transport block remains. */
    public ResearchRun resume() {
        if (phase == Status.PAUSED) {
            if (needsNewPass()) {
                return record(Action.RESUME, next(used), Hold.NONE, step, group, used, null,
                        withGap("原回执未满足现行要求，请重新核验。" + skipBlock()), null, null);
            }
            return advance(Action.RESUME, null);
        }
        return hold == Hold.NONE ? this : hold(Action.RESUME, Hold.NONE);
    }

    /** Only an unconsumed late pass needs checking. Already advanced journals stay intact. */
    public boolean needsNewPass() {
        if (phase != Status.PAUSED || skipBlock().isEmpty()) return false;
        for (var event : history.reversed()) {
            if (event.action == Action.PAUSE || event.action == Action.STOP) continue;
            return event.action != Action.PASS || event.step != step || event.group != group
                    || event.attempt == null || event.attempt.step != step || event.attempt.group != group
                    || event.attempt.number != used || !event.gaps.isEmpty() || event.report == null
                    || !event.report.gaps(step).isEmpty();
        }
        return true;
    }

    /** Explicit grant of one more group for the same step. */
    public ResearchRun extend() {
        require(Status.LIMIT);
        if (awaitingReferenceChoice()) throw new IllegalStateException("请先处理引用核验选择。");
        return record(Action.EXTEND, Status.READY, hold, step, group + 1, 0, null, gaps, null, null).routeRevision();
    }

    /** A fresh local decision after exhaustion, separate from permission to send requests. */
    public ResearchRun extend(int rounds) {
        require(Status.LIMIT);
        if (awaitingReferenceChoice()) throw new IllegalStateException("请先处理引用核验选择。");
        var events = new ArrayList<>(history);
        events.add(new Event(Action.EXTEND, step, group, null, null, null, gaps, null, rounds));
        return new ResearchRun(id, limit, step, group + 1, 0, Status.READY, hold, null, gaps, events).routeRevision();
    }

    /** Eligibility only. The caller must still hold the active delegation for this settlement. */
    public boolean canContinueVerification() {
        if (status() != Status.LIMIT || step < 4 || step > 6 || history.size() < 2) return false;
        // A later decision, interruption, unknown delivery or intervention breaks this pair.
        var retry = history.getLast();
        var sent = history.get(history.size() - 2);
        var attempt = retry.attempt;
        if (retry.action != Action.RETRY || retry.report == null || attempt == null || retry.gaps.isEmpty()
                || sent.action != Action.DISPATCH || !attempt.equals(sent.attempt)
                || sent.step != retry.step || sent.group != retry.group
                || attempt.step != retry.step || attempt.group != retry.group
                || !attempt.id.equals(id + "-attempt-" + (history.size() - 1))) return false;
        var meaning = retry.report.meaning();
        if (meaning != StepReport.Meaning.INCOMPLETE && meaning != StepReport.Meaning.COMPLETE) return false;

        var receipt = retry.instructionReceipt;
        UUID resumed = receipt == null ? null : receipt.resumedReview;
        if (resumed != null && (!receipt.answered || attempt.calls == null
                || !attempt.calls.coordinator.equals(receipt.coordinator) || !receipt.sameTurn.isEmpty()
                || interruptedReview(history.size() - 2, attempt).filter(resumed::equals).isEmpty())) return false;

        boolean revised = requiresRevisionProof(retry) && !skipped().contains(4);
        if (retry.step != step) {
            // A mid-group edit returned to a proof group whose last slot had already passed.
            return step == 4 && revised && attempt.number < groupLimit(retry.step, retry.group)
                    && gaps.equals(List.of(REVISION_PROOF_GAP));
        }
        if (retry.group != group || attempt.number != used) return false;
        if (revised) return true;
        if (!attempt.revision.equals(retry.report.revision())) return false;
        if (step != 5) return true;

        // A saved automatic review still needs its second opinion or further work on earlier issues.
        // Bind this coordinator to either its own review or the original interrupted request.
        if (attempt.calls == null || receipt == null || !receipt.answered
                || !attempt.calls.coordinator.equals(receipt.coordinator)) return false;
        var review = retry.report.uniqueCurrent(StepReport.Check.REVIEW);
        String reviewer = automaticReviewer((resumed == null ? attempt.calls.independent : resumed).toString());
        return review != null && review.source().equals(reviewer)
                && review.location().equals("research/reviews/" + reviewer + ".json")
                && (retry.report.uniqueCurrent(StepReport.Check.EQUAL_REVIEWS) == null
                || retry.report.uniqueCurrent(StepReport.Check.NO_IMPROVEMENTS) == null);
    }

    public static String automaticReviewer(String request) {
        return "auto-" + UUID.nameUUIDFromBytes(request.toLowerCase(java.util.Locale.ROOT)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** Continue mandatory verification without granting a pass, skipping a check or reserving a call. */
    public ResearchRun continueVerification() {
        if (!canContinueVerification()) throw new IllegalStateException("当前研究进度不允许自动续组。");
        // A last-slot edit first renews its own group. Its separate proof group may also be full.
        var next = extend();
        return next.step == 4 && next.status() == Status.LIMIT ? next.extend() : next;
    }

    /** A local audit hold, never a choice inferred from model-authored gaps. */
    public static boolean referenceChoice(Event event) {
        return event.action == Action.BLOCK && event.step == 6 && event.attempt != null
                && event.attempt.step == 6 && event.attempt.group == event.group
                && event.report != null && event.report.meaning() == StepReport.Meaning.BLOCKED
                && event.attempt.revision.equals(event.report.revision())
                && event.report.localGaps().stream().anyMatch(gap -> gap.startsWith(REFERENCE_CHOICE));
    }

    private static boolean referenceControl(Event event) {
        return switch (event.action) {
            case PAUSE, STOP, RESUME, INSTRUCT -> true;
            default -> false;
        };
    }

    // Holding the task or appending instructions does not answer a pending choice.
    private static Event unresolvedChoice(List<Event> history) {
        for (var event : history.reversed()) {
            if (!referenceControl(event)) return referenceChoice(event) ? event : null;
        }
        return null;
    }

    private static boolean matchesReferenceChoice(List<Event> history, int step, int group, int used,
                                                  Status phase, List<String> gaps) {
        var waiting = unresolvedChoice(history);
        return waiting == null || step == 6 && (phase == Status.BLOCKED || phase == Status.LIMIT)
                && waiting.group == group && waiting.attempt.number == used && waiting.gaps.equals(gaps);
    }

    private Event referenceBlock() {
        return step == 6 && (phase == Status.BLOCKED || phase == Status.LIMIT) ? unresolvedChoice(history) : null;
    }

    public boolean awaitingReferenceChoice() {
        return hold == Hold.NONE && referenceBlock() != null;
    }

    public Optional<String> pendingReferenceRevision() {
        var waiting = referenceBlock();
        return hold == Hold.NONE && waiting != null ? Optional.of(waiting.report.revision()) : Optional.empty();
    }

    public String referenceChoiceReason() {
        var blocked = referenceBlock();
        if (hold != Hold.NONE || blocked == null) return "";
        for (var gap : blocked.report.localGaps()) {
            if (gap.startsWith(REFERENCE_CHOICE)) return gap.substring(REFERENCE_CHOICE.length()).strip();
        }
        return "";
    }

    /** A local retry is distinct from ordinary blocker recovery and automatic group renewal. */
    public static boolean retriedReferences(Event event) {
        return event.referenceChoiceRevision != null && (event.action == Action.RECOVER || event.action == Action.EXTEND);
    }

    public ResearchRun retryReferences() {
        return decideReferences(phase == Status.LIMIT ? Action.EXTEND : Action.RECOVER);
    }

    /** Advance with the outstanding audit gaps in the journal and without a pass receipt. */
    public ResearchRun acceptUnverifiedReferences() {
        return decideReferences(Action.SKIP);
    }

    private ResearchRun decideReferences(Action action) {
        var blocked = referenceBlock();
        if (hold != Hold.NONE || blocked == null) throw new IllegalStateException("当前没有待处理的引用核验选择。");
        var events = new ArrayList<>(history);
        events.add(new Event(action, step, group, null, null, null, gaps, null, null, null, null,
                blocked.report.revision()));
        boolean skip = action == Action.SKIP;
        return new ResearchRun(id, limit, skip ? 7 : step, skip ? 1 : action == Action.EXTEND ? group + 1 : group,
                action == Action.RECOVER ? used : 0, Status.READY, Hold.NONE, null, skip ? List.of() : gaps, events);
    }

    public boolean acceptedUnverifiedReferences() {
        return acceptedReferenceRevision().isPresent();
    }

    /** Legacy manual skips deliberately carry no such edition-specific decision. */
    public Optional<String> acceptedReferenceRevision() {
        if (step != 7) return Optional.empty();
        for (var event : history.reversed()) {
            if (event.action == Action.DERIVE || event.action == Action.REAUDIT) break;
            if (event.step == 6) {
                return event.action == Action.SKIP ? Optional.ofNullable(event.referenceChoiceRevision) : Optional.empty();
            }
        }
        return Optional.empty();
    }

    /** Reason this step requires a pass even at the group limit, or empty for optional steps. */
    public String skipBlock() {
        return switch (step) {
            case 4 -> "全文结论须逐项通过 Lean 和本机 Comparator 检查，并通过独立模型复核，才能继续研究。";
            case 6 -> awaitingReferenceChoice()
                    ? "请在研究对话选择重试、保留未核项进入第 7 步，或输入其他做法。"
                    : "全篇参考文献及引用须通过初核和独立盲核，解决所有问题后才能进入第 7 步。";
            default -> "";
        };
    }

    /** Skip an optional step without declaring any missing evidence verified. */
    public ResearchRun skip() {
        require(Status.LIMIT);
        if (!skipBlock().isEmpty()) throw new IllegalStateException(skipBlock());
        return advance(Action.SKIP, null).routeRevision();
    }

    /** No extra model attempt. Keep a late pass as evidence without awarding shelf credit. */
    public ResearchRun deferForAudit() {
        if (step != 7 || phase != Status.SHELVED && phase != Status.PAUSED || history.isEmpty()
                || history.getLast().action != Action.PASS && history.getLast().action != Action.RESUME) {
            throw new IllegalStateException("当前没有待上架的经验回执");
        }
        return change(Action.RECHECK, used == groupLimit() ? Status.LIMIT : Status.BLOCKED, used, null,
                List.of("未上架。第 6 步引用核验与当前稿件或规范不符，请在「处理研究」中选择「重核引用」。"), null);
    }

    /** Persisted by the lesson verifier when the audit changes before the shelf transaction. */
    public static final String LESSON_AUDIT_GAP =
            "无法确认第 6 步核验与本版稿件和现行规范一致，请核对公共规范包并复核本版引用。";

    /** A manual skip of lessons does not revalidate a stale reference receipt. */
    public boolean auditNeedsRecheck() {
        for (var event : history.reversed()) {
            if (event.action == Action.RECHECK) return true;
            // Only the local suffix can attest to an in-flight change. The model may quote the same text.
            if (event.step == 7 && event.action == Action.BLOCK && event.report != null
                    && event.report.localGaps().contains(LESSON_AUDIT_GAP)) return true;
            if (event.action == Action.DERIVE || event.action == Action.REAUDIT
                    || event.step == 7 && event.action == Action.PASS) break;
        }
        return false;
    }

    /** Only the player may reopen a completed or explicitly skipped audit before shelving. */
    public boolean canReaudit() {
        return previousAuditGroup() > 0;
    }

    private int previousAuditGroup() {
        if (step != 7 || pending != null || hold != Hold.NONE
                || phase != Status.READY && phase != Status.BLOCKED && phase != Status.LIMIT) return 0;
        for (var event : history.reversed()) {
            if (event.action == Action.DERIVE || event.action == Action.REAUDIT) break;
            if (event.step != 6) continue;
            // A late pass may have been followed by a hold and an explicit resume.
            if (event.action == Action.PAUSE || event.action == Action.STOP || event.action == Action.RESUME) continue;
            if (event.action == Action.SKIP || event.action == Action.PASS && event.attempt != null
                    && event.report != null && event.gaps.isEmpty()) return event.group;
            break;
        }
        return 0;
    }

    /** The step-seven boundary keeps old initial and blind checks out of the fresh group. */
    public ResearchRun reaudit() {
        int previous = previousAuditGroup();
        if (previous == 0) throw new IllegalStateException("当前研究状态不能重新核验参考文献");
        return record(Action.REAUDIT, Status.READY, Hold.NONE, 6, previous + 1, 0, null, List.of(), null, null);
    }

    /** Collision option A. Keep the paper ID and require a fresh derivative goal. */
    public ResearchRun derive() {
        require(Status.COLLISION);
        return record(Action.DERIVE, Status.READY, hold, 1, 1, 0, null,
                List.of("寻找衍生问题，另存目标并重新查重"), null, null);
    }

    /** Collision option C. The original topic returns to the pool marked solved. */
    public ResearchRun abandon() {
        require(Status.COLLISION);
        return change(Action.ABANDON, Status.FAILED, used, null, gaps, null);
    }

    private ResearchRun advance(Action action, StepReport report) {
        if (step == 0 || step == 7) {
            return record(action, step == 0 ? Status.POOL : Status.SHELVED, Hold.NONE, step, group,
                    report == null ? used : used + 1, null, report == null ? gaps : List.of(), report, null);
        }
        if (step == 4) {
            var back = revisionContinuation();
            if (back != null) {
                return record(action, Status.READY, Hold.NONE, back.step, back.group, back.used, null,
                        List.of(), report, null);
            }
        }
        return record(action, Status.READY, Hold.NONE, step + 1, 1, 0, null, List.of(), report, null);
    }

    private ResearchRun hold(Action action, Hold target) {
        return record(action, phase, target, step, group, used, pending, gaps, null, null);
    }

    private ResearchRun change(Action action, Status target, int count, Attempt request,
                               List<String> missing, StepReport report) {
        return record(action, target, hold, step, group, count, request, missing, report, null);
    }

    private ResearchRun record(Action action, Status target, Hold playerHold, int newStep, int newGroup,
                               int count, Attempt request, List<String> missing, StepReport report,
                               Instruction instruction) {
        var events = new ArrayList<>(history);
        events.add(new Event(action, step, group, action == Action.DISPATCH ? request : pending, instruction,
                report, action == Action.SKIP ? gaps : missing));
        return new ResearchRun(id, limit, newStep, newGroup, count, target, playerHold, request, missing, events);
    }

    private List<String> withGap(String reason) {
        var missing = new ArrayList<>(gaps);
        if (!missing.contains(reason)) {
            missing.add(reason);
        }
        return missing;
    }

    private Status next(int count) {
        return count == groupLimit() ? Status.LIMIT : Status.READY;
    }

    private boolean matches(String attemptId) {
        return pending != null && pending.id.equals(attemptId);
    }

    private void require(Status expected) {
        if (status() != expected) {
            throw new IllegalStateException("当前研究状态不允许该操作");
        }
    }

    private void requireOpen() {
        if (phase == Status.SHELVED || phase == Status.POOL || phase == Status.FAILED) {
            throw new IllegalStateException("研究已结束");
        }
    }
}
