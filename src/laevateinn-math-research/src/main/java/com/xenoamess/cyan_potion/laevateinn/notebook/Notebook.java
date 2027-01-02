package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.ProjectConversation;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStage;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyCopy;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.TopicArchive;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Local desk operations shared by the client and automation. No model, TeX or Lean invocation. */
public final class Notebook {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .build();
    /** Exact source placeholder for a standalone, read-only PDF import. */
    public static final String PDF_IMPORT_SOURCE = "% Read-only PDF import. No manuscript source was provided.\n";

    private static final String STATE = "research/workflow/state.json";
    private static final ConcurrentHashMap<Path, Object> OPENINGS = new ConcurrentHashMap<>();
    private static final Object UNAVAILABLE = new Object();
    private final Path collection;
    private Object collectionKey;
    private final PaperStore store;
    private final TopicPool topics;
    private volatile java.util.function.Consumer<String> researchSaved = _ -> {};

    /** Observe durable research changes in this notebook. Reads and imports do not trigger this callback. */
    public void onResearchSaved(java.util.function.Consumer<String> listener) {
        researchSaved = listener;
    }
    private final RuleLoader rules;
    private final LessonBook lessons;
    private final LinkedHashMap<String, String> verifiedTitles = new LinkedHashMap<>();
    private final ConcurrentHashMap<String, Harness> verifiedHarnesses = new ConcurrentHashMap<>();

    /** Notes remain on the desk until the actual workflow shelves the paper. */
    public enum Kind { NOTES, IMPORTED, COMPLETED }

    /** Execution channel fixed for the lifetime of one research paper. */
    public enum Harness { DIRECT, CODEX }

    /** Original plain text of one manual edition, separate from the topic's display title. */
    public record Draft(String title, String body) {
        /** Local comparison excerpt only. Never substitute the manuscript's opening prose for an abstract. */
        public String abstractText() { return DraftSource.abstractText(body); }
    }

    /** Local overlap-search fields only. Absent values are empty, unreadable material is flagged. */
    public record LocalTopic(String id, String title, String question, String manuscriptTitle, boolean incomplete,
                             String abstractText) {
        /** Callers without an archived abstract still contribute their existing comparison fields. */
        public LocalTopic(String id, String title, String question, String manuscriptTitle, boolean incomplete) {
            this(id, title, question, manuscriptTitle, incomplete, "");
        }

        @Override public String toString() { return "LocalTopic[incomplete=" + incomplete + "]"; }
    }

    private record State(String id, boolean imported, Card origin, ResearchRun run,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Harness harness) {
        private State {
            if (imported ? origin != null || run != null || harness != null
                    : origin == null || origin.id() == null || origin.id().isBlank()
                    || origin.paperId() == null || origin.started() || !paperId(origin).equals(id)
                    || run == null || !run.id().equals(id) || !paperPhase(run)) {
                throw new IllegalArgumentException("开题记录与研究任务不符");
            }
        }

        State withRun(ResearchRun next) {
            return new State(id, imported, origin, next, harness);
        }

        // A phase field alone must never turn a restored notebook into an immutable shelf item.
        static boolean paperPhase(ResearchRun run) {
            if (run.step() == 0 || run.phase() == ResearchRun.Status.POOL || !validGroups(run)) return false;
            if (run.phase() != ResearchRun.Status.SHELVED) return true;
            if (run.step() != 7 || run.hold() != ResearchRun.Hold.NONE || run.history().isEmpty()) return false;
            var last = run.history().getLast();
            if (last.step() != 7 || last.group() != run.group()) return false;
            if (last.action() == ResearchRun.Action.SKIP) return run.used() == run.groupLimit();
            // A successful reply can arrive during a pause and take effect only after resume.
            if (last.action() != ResearchRun.Action.PASS && last.action() != ResearchRun.Action.RESUME) return false;
            return finalPass(run) != null;
        }

        // Count reservations once, even if a pause or transport recovery repeats the attempt.
        // Checking only the final counters would let a fabricated EXTEND enlarge a live grant.
        private static final class Group {
            int number = 1;
            int limit;
            int used;

            Group(int limit) { this.limit = limit; }

            boolean hasRoom() { return limit == ResearchRun.UNLIMITED || used < limit; }

            void extend(int rounds) {
                number++;
                limit = rounds;
                used = 0;
            }
        }

        private static boolean validGroups(ResearchRun run) {
            var history = run.history();
            if (history.isEmpty()) return run.group() == 1 && run.used() == 0;
            // Legacy single-group checkpoints can predate full replay. Unlimited runs always
            // carry their complete history, including the count when an edit returns to proof.
            if (run.limit() != ResearchRun.UNLIMITED && run.group() == 1 && run.phase() != ResearchRun.Status.SHELVED
                    && history.stream().noneMatch(e -> e.group() != 1 || e.action() == Action.EXTEND
                    || e.action() == Action.REPROVE || e.referenceChoiceRevision() != null)) return true;
            // A standalone checkpoint can begin at any paper step. Track grants, not the old
            // semantic pass rules, which may have changed since these answers were received.
            Group[] groups = new Group[8];
            Arrays.setAll(groups, i -> new Group(run.limit()));
            int step = history.getFirst().step();
            int returnTo = 0;
            boolean held = false, late = false, blocked = false;
            boolean proofSkipped = false, needsProof = false;
            String proved = null;
            ResearchRun.Attempt pending = null;
            for (var event : history) {
                if (step < 1 || step > 7 || event.step() != step) return false;
                Group current = groups[step];
                if (event.group() != current.number) return false;
                var action = event.action();
                boolean answered = switch (action) {
                    case RETRY, BLOCK, QUARANTINE, COLLISION, PASS -> true;
                    default -> false;
                };
                if (answered != (event.report() != null)) return false;
                if (action == Action.DISPATCH) {
                    if (pending != null || held || late || blocked || !current.hasRoom()) return false;
                    pending = event.attempt();
                    if (pending == null || pending.step() != step || pending.group() != current.number
                            || pending.number() != current.used + 1) return false;
                    continue;
                }
                if (!Objects.equals(pending, event.attempt())) return false;
                if (answered || action == Action.INTERRUPT || action == Action.REJECT) {
                    if (pending == null) return false;
                    pending = null;
                    if (action != Action.REJECT) current.used++;
                }
                boolean advance = false;
                switch (action) {
                    case PAUSE, STOP -> held = true;
                    case RESUME -> {
                        held = false;
                        advance = late && event.gaps().isEmpty();
                        late = false;
                    }
                    case INSTRUCT -> { if (!event.conversation()) late = false; }
                    case REJECT, INTERRUPT, COLLISION -> blocked = true;
                    case RECOVER -> {
                        if (event.referenceChoiceRevision() != null && (!blocked || !current.hasRoom())) return false;
                        blocked = false;
                    }
                    case BLOCK -> blocked = current.hasRoom();
                    case RECHECK -> { late = false; blocked = current.hasRoom(); }
                    case PASS -> {
                        late = held;
                        advance = !held;
                        if (step == 4) proved = event.report().revision();
                    }
                    case REPROVE -> {
                        if (proved == null || proved.equals(event.proofRevision()) || proofSkipped
                                || pending != null || held || late || blocked || !current.hasRoom()) return false;
                        needsProof = true;
                    }
                    case RETRY -> needsProof = !proofSkipped && ResearchRun.requiresRevisionProof(event);
                    case EXTEND, SKIP -> {
                        if (pending != null || held || late) return false;
                        // Only the explicit choice bound to a local step-six hold can skip with slots left.
                        if (action == Action.SKIP && event.referenceChoiceRevision() != null) {
                            if (blocked != current.hasRoom()) return false;
                            blocked = false;
                        } else if (blocked || current.hasRoom()) return false;
                        if (action == Action.EXTEND) {
                            current.extend(event.nextLimit() == null ? run.limit() : event.nextLimit());
                        } else {
                            advance = true;
                            if (step == 4) proofSkipped = true;
                        }
                    }
                    case DERIVE -> {
                        Arrays.setAll(groups, i -> new Group(run.limit()));
                        step = 1;
                        returnTo = 0;
                        blocked = proofSkipped = needsProof = false;
                        proved = null;
                    }
                    case REAUDIT -> {
                        if (step != 7) return false;
                        groups[7] = new Group(run.limit());
                        groups[6].extend(run.limit());
                        step = 6;
                        blocked = false;
                    }
                    default -> { }
                }
                if (advance) {
                    if (step == 7) blocked = true; // Only RECHECK can reopen a late shelf decision.
                    else step = step == 4 && returnTo != 0 ? returnTo : step + 1;
                    returnTo = 0;
                }
                // At the last editing slot the player must extend or skip before re-proving.
                // The earlier proof group can be full even when its final answer passed.
                if (needsProof && (advance || current.hasRoom())) {
                    returnTo = step;
                    step = 4;
                    needsProof = false;
                }
            }
            var active = groups[step];
            return step == run.step() && active.number == run.group() && active.limit == run.groupLimit()
                    && active.used == run.used() && Objects.equals(pending, run.pending());
        }

        static ResearchRun.Event finalPass(ResearchRun run) {
            for (var event : run.history().reversed()) {
                if (event.step() != 7 || event.group() != run.group()) return null;
                switch (event.action()) {
                    case PAUSE, STOP, RESUME -> { }
                    default -> {
                        return event.action() == ResearchRun.Action.PASS && event.report() != null ? event : null;
                    }
                }
            }
            return null;
        }

        Kind kind() {
            if (imported) {
                return Kind.IMPORTED;
            }
            return run.status() == ResearchRun.Status.SHELVED ? Kind.COMPLETED : Kind.NOTES;
        }
    }

    /** Open the default shelf under the installation directory. */
    public Notebook(Path gameHome, Path profile) throws IOException {
        this(gameHome, profile, gameHome.resolve("researches"));
    }

    /** Use a chosen collection while keeping cards in the player's profile. */
    public Notebook(Path gameHome, Path profile, Path collection) throws IOException {
        this.collection = collection.toAbsolutePath().normalize();
        collectionKey = collectionIdentity();
        if (collectionKey == null && !allowNewCollection(profile)) collectionKey = UNAVAILABLE;
        store = new PaperStore(this.collection);
        rules = RuleLoader.selected(gameHome, profile);
        lessons = new LessonBook(gameHome);
        topics = new TopicPool(profile, gameHome.resolve("math_research_public"), rules);
    }

    /** Local papers and archived editions. */
    public PaperStore store() {
        return store;
    }

    /** The selected local shelf, also before its first paper is created. */
    public Path collection() {
        return collection;
    }

    /** An unstarted queue entry has neither a matching paper nor an occupied destination. */
    public boolean exists(String id) throws IOException {
        return store.exists(id);
    }

    /** Profile-local cards and draw batches. */
    public TopicPool topics() {
        return topics;
    }

    /** Profile-selected rules shared by topic draws and the paper workflow. */
    public RuleLoader rules() {
        return rules;
    }

    /** Only titles of papers opened for research enter a request. Imported aliases stay local. */
    public TopicDraw.Shelf topicShelf() {
        return new TopicDraw.Shelf() {
            @Override public List<String> titles() throws IOException {
                var titles = new ArrayList<String>();
                for (var paper : store.topicArchives()) {
                    var state = topicWorkflow(paper);
                    if (state != null && !state.imported()) titles.add(paper.title());
                }
                return List.copyOf(titles);
            }

            @Override public Set<String> localExclusions() throws IOException {
                return localTopicsForDeduplication(store.topicArchives());
            }
        };
    }

    /** Extract local comparison fields in directory order, using only each paper's latest verified archive. */
    public List<LocalTopic> localTopics(int limit) throws IOException {
        return store.readShelf(limit, Notebook::localTopic);
    }

    private static LocalTopic localTopic(PaperStore.ShelfItem item) {
        boolean incomplete = item.incomplete();
        String question = "";
        try {
            var state = decode(item.id(), item.workflow());
            if (state.isPresent() && state.get().imported()) {
                return new LocalTopic(item.id(), item.title(), "", "", incomplete);
            }
            question = state.map(State::origin).map(Card::question).orElse("");
        } catch (IOException invalidWorkflow) {
            incomplete = true;
        }
        var draft = item.source().flatMap(DraftSource::read);
        return new LocalTopic(item.id(), item.title(), question, draft.map(Draft::title).orElse(""),
                incomplete, draft.map(Draft::abstractText).orElse(""));
    }

    /** New papers have no round limit by default. Reopening keeps the original paper's setting. */
    public synchronized Paper start(String cardId, String leanVersion) throws IOException {
        return start(cardId, leanVersion, ResearchRun.UNLIMITED);
    }

    /** The group limit belongs to the first saved run, even if linking the card was interrupted. */
    public synchronized Paper start(String cardId, String leanVersion, int limit) throws IOException {
        return startManual(cardId, null, leanVersion, limit, Harness.CODEX);
    }

    /** The player must see the updated card before it can authorize a new paper. */
    public static final class TopicChanged extends IOException {
        private static final long serialVersionUID = 1L;
        private TopicChanged() {
            super("题卡已变化，请核对最新内容后再开题。");
        }
    }

    /** Open the card as reviewed on screen, or return to the same paper if already linked. */
    public synchronized Paper startReviewed(Card expected, String leanVersion, int limit) throws IOException {
        return startReviewed(expected, leanVersion, limit, Harness.CODEX);
    }

    /** The selected channel applies only when writing the paper's first checkpoint. */
    public synchronized Paper startReviewed(Card expected, String leanVersion, int limit, Harness harness)
            throws IOException {
        if (expected == null || expected.id() == null || expected.paperId() == null) throw new TopicChanged();
        return startManual(expected.id(), expected, leanVersion, limit, harness);
    }

    private static void checkLimit(int limit) {
        if (limit != ResearchRun.UNLIMITED && limit < 1) throw new IllegalArgumentException("单步轮次须为正整数或不限");
    }

    private Paper startManual(String cardId, Card expected, String leanVersion, int limit, Harness harness)
            throws IOException {
        Objects.requireNonNull(harness);
        checkLimit(limit);
        Card card = openingCard(cardId, expected);
        if (card.started()) return openCard(card, leanVersion, limit, false, harness);
        return withOpeningLock(() -> {
            Card locked = openingCard(cardId, expected);
            try {
                return openCard(locked, leanVersion, limit, false, harness);
            } catch (IOException failure) {
                // A draw can still update the pool during the archive scan. openAndLink checks
                // under the pool lock. Distinguish that rejection from a storage failure.
                if (expected != null && !locked.started() && !topics.cards().contains(expected)) {
                    throw new TopicChanged();
                }
                throw failure;
            }
        });
    }

    /** The original stable workspace ID, including any previously established link. */
    public static String paperId(Card card) {
        return card.started() ? card.paperId()
                : UUID.nameUUIDFromBytes(("paper:" + card.id()).getBytes(UTF_8)).toString();
    }

    private String unopenedId(Card expected) throws IOException {
        if (expected == null || expected.id() == null || expected.paperId() == null) throw new IOException("缺少待开题的题卡");
        if ("F".equals(expected.grade())) throw new IOException("捞回的 F 档废牌只能手动开题，请先核对风险。");
        String id = paperId(expected);
        topics.checkUnopened(expected, id);
        return id;
    }

    /** Preview only. Do not open a repository or acquire the collection's writable opening lock. */
    public synchronized void checkQueued(Card expected) throws IOException {
        checkDuplicate(unopenedId(expected), expected, true);
    }

    /** Preview a batch without rescanning all registered editions and the pool for each card. */
    public synchronized Set<Card> previewQueued(List<Card> cards) throws IOException {
        var papers = store.topicArchives();
        var existing = new HashSet<String>();
        for (var paper : papers) existing.add(paper.id());
        var candidates = new LinkedHashMap<Card, String>();
        for (var card : cards) {
            String id = paperId(card);
            if (!existing.contains(id) && store.newPaperPathAvailable(id)) candidates.put(card, id);
        }
        return topics.previewUnopened(candidates, localTopicsForDeduplication(papers));
    }

    /** The queue grants permission to create this exact new paper once, never to resume one. */
    public synchronized Paper startQueued(Card expected, String leanVersion, int limit) throws IOException {
        return startQueued(expected, leanVersion, limit, Harness.CODEX);
    }

    /** Start the authorized queued card with its selected execution channel. */
    public synchronized Paper startQueued(Card expected, String leanVersion, int limit, Harness harness)
            throws IOException {
        Objects.requireNonNull(harness);
        checkLimit(limit);
        unopenedId(expected);
        return withOpeningLock(() -> openCard(expected, leanVersion, limit, true, harness));
    }

    // Only an initially absent shelf permits lazy creation. A shelf that cannot be
    // identified can still be browsed or switched away from without granting writes.
    private Object collectionIdentity() {
        try {
            return RecoveryFiles.fileKey(collection);
        } catch (NoSuchFileException missing) {
            return null;
        } catch (IOException unavailable) {
            return UNAVAILABLE;
        }
    }

    // The desktop remembers only existing shelves. If one was offline on startup,
    // reopen it after reconnecting so this session never adopts an unverified replacement.
    private boolean allowNewCollection(Path profile) {
        try {
            return Preference.COLLECTION.read(profile.toAbsolutePath().normalize())
                    .map(Path::of).map(Path::normalize).filter(collection::equals).isEmpty();
        } catch (IOException | InvalidPathException unavailable) {
            return false;
        }
    }

    private synchronized void checkCollection() throws IOException {
        var current = collectionIdentity();
        if (current == null || current == UNAVAILABLE || collectionKey != null && !collectionKey.equals(current)) {
            throw new IOException("论文集合不可用或已变化，请重新连接原库，核对论文目录后重新打开。");
        }
        collectionKey = current;
    }

    private synchronized <T> T withOpeningLock(EditionWrite<T> opening) throws IOException {
        // Serialize the final duplicate check through the first committed workflow, across profiles
        // and processes. Reopening an already linked paper needs no writable collection lock.
        if (collectionKey == null) Files.createDirectories(collection);
        synchronized (OPENINGS.computeIfAbsent(collection, _ -> new Object())) {
            checkCollection();
            try (var channel = FileChannel.open(collection.resolve(".opening.lock"), StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS); var lock = channel.lock()) {
                if (!lock.isValid()) throw new IOException("论文集合已变化，请重新打开后再试");
                checkCollection();
                return opening.apply();
            } catch (OverlappingFileLockException busy) {
                throw new IOException("论文集合正在使用，请稍后再试。", busy);
            }
        }
    }

    private Card openingCard(String cardId, Card expected) throws IOException {
        Card card = topics.cards().stream().filter(c -> c.id().equals(cardId)).findFirst().orElse(null);
        if (expected != null && !expected.equals(card)) {
            // Another window may have opened exactly this card while it was still on screen.
            if (card == null || expected.started() || !card.started()
                    || !expected.equals(origin(card.paperId()).orElse(null))) throw new TopicChanged();
        }
        if (card == null) throw new IOException("找不到题卡");
        if (card.trashed() || "冻结".equals(card.grade())) {
            throw new IOException("已丢弃或冻结的题卡不能开题");
        }
        return card;
    }

    private Paper openCard(Card card, String leanVersion, int limit, boolean newOnly, Harness harness)
            throws IOException {
        String id = paperId(card);
        var choice = card.started() || leanVersion == null || leanVersion.isBlank()
                ? LeanToolchains.latest() : LeanToolchains.choose(leanVersion);
        if (card.started()) return initialize(card, id, choice, limit, false, harness);
        checkDuplicate(id, card, newOnly);
        // Lock order is collection, then pool, then paper. Recheck the exact card after the
        // potentially long archive scan and prevent reappraisal until the link is durable.
        var opened = topics.openAndLink(card, id, () -> initialize(card, id, choice, limit, newOnly, harness));
        researchSaved.accept(id);
        return opened;
    }

    private Paper initialize(Card card, String id, LeanToolchains.Selection choice, int limit, boolean newOnly,
                             Harness harness) throws IOException {
        if (!card.started()) checkCollection();
        Paper paper = card.started() ? store.open(id)
                : newOnly ? store.createNew(id, card.title()) : store.create(id, card.title());
        var expected = store.readEvidence(id, STATE);
        var prior = decode(id, expected);
        if (prior.isPresent()) {
            if (newOnly || prior.get().imported() || !card.id().equals(prior.get().origin().id())) {
                throw new IOException("论文已关联其他来源");
            }
            verifyHarness(id, expected, prior.get());
        } else {
            if (card.started() || !paper.versions().isEmpty() || !paper.title().equals(card.title())) {
                throw new IOException("缺少开题记录，请先核对现有论文");
            }
            var offline = LeanToolchains.offline();
            if (LeanToolchains.readLock(paper.directory()).isEmpty()
                    && LeanToolchains.resolve(choice, offline).isPresent()) {
                // Reject a deleted workflow before even writing a new Lean pin on recovery.
                checkHistory(id, Optional.empty(), null);
                LeanToolchains.pinPending(store, id, choice, offline);
            }
            writeBinding(new State(id, false, card, ResearchRun.start(id, 1, limit), harness), Optional.empty());
        }
        return paper;
    }

    /** Localized duplicate notice that never includes a title, path or question. */
    public static final class DuplicateTopic extends IOException {
        private static final long serialVersionUID = 1L;
        private DuplicateTopic(boolean past) {
            super(past ? "先前的论文集合中有重复题名或问题，请切回原集合核对。"
                    : "当前论文集合中已有重复题名或问题，请先在书架核对原稿。");
        }
    }

    private void checkDuplicate(String id, Card card, boolean newOnly) throws IOException {
        var papers = newOnly ? store.topicArchivesForNewPaper(id) : store.topicArchives();
        // A manual opening can recover a lost profile link. A queued opening must never do so.
        if (!newOnly && papers.stream().anyMatch(paper -> paper.id().equals(id))) return;
        if (topics.knownOnPastShelf(card)) throw new DuplicateTopic(true);
        if (topics.knownOnShelf(card, localTopicsForDeduplication(papers))) throw new DuplicateTopic(false);
    }

    // A PDF filename can already be on the shelf before the import checkpoint is written.
    // Unknown or damaged records still block local duplicates but cannot authorize disclosure.
    private static State topicWorkflow(TopicArchive paper) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("已取消本机选题核对。");
        try {
            return decode(paper.id(), paper.workflow()).orElse(null);
        } catch (IOException unreadable) {
            return null;
        }
    }

    /** One pass over the current collection for both draw admission and the final opening lock. */
    private Set<String> localTopicsForDeduplication(List<TopicArchive> papers) throws IOException {
        var exclusions = new HashSet<String>();
        for (var paper : papers) {
            exclusions.add(paper.title());
            State existing = topicWorkflow(paper);
            if (existing != null) {
                if (existing.imported()) continue;
                exclusions.add(existing.origin().title());
                exclusions.add(existing.origin().question());
                boolean derived = false;
                for (var event : existing.run().history()) {
                    if (event.action() == ResearchRun.Action.DERIVE) derived = true;
                    if (!derived || event.step() != 1 || event.action() != ResearchRun.Action.PASS) continue;
                    try {
                        OpeningGoal.read(paper, event).ifPresent(exclusions::add);
                    } catch (IOException unavailable) {
                        // Never treat a stray, replaced or missing goal as an accepted question.
                    }
                }
            }
            for (int version = 1; version <= paper.versions(); version++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("已取消本机选题核对。");
                try {
                    var title = archivedTitle(paper, version);
                    if (!title.isBlank()) exclusions.add(title);
                } catch (IOException unreadable) {
                    // A damaged edition must not hide other registered titles or the original card.
                }
            }
        }
        return exclusions;
    }

    // Only verified archival bytes can populate this per-collection cache. Never retain bodies or read PDFs.
    private String archivedTitle(TopicArchive paper, int version) throws IOException {
        String digest = paper.sourceDigest(version);
        synchronized (verifiedTitles) {
            String cached = verifiedTitles.get(digest);
            if (cached != null) return cached;
        }
        String title = DraftSource.read(paper.source(version)).map(Draft::title).orElse("");
        if (title.length() <= 8192) {
            synchronized (verifiedTitles) {
                verifiedTitles.put(digest, title);
                if (verifiedTitles.size() > 4096) verifiedTitles.pollFirstEntry();
            }
        }
        return title;
    }

    /** Frozen card as it appeared before the profile link was added. */
    public Optional<Card> origin(String paperId) throws IOException {
        return state(paperId).map(State::origin);
    }

    /** Read the checkpoint verbatim without dispatching or settling requests. */
    public Optional<ResearchRun> run(String paperId) throws IOException {
        return state(paperId).map(State::run);
    }

    /** The edition, source comparison and workflow all belong to one checked read, never a cached authorization. */
    public record ResearchSnapshot(int edition, String revision, Optional<ResearchRun> run) { }

    public ResearchSnapshot researchSnapshot(String id) throws IOException {
        return store.readWorkflow(id, (entry, bytes) -> {
            var run = decode(id, bytes).map(State::run);
            int edition = entry.paper().versions().size();
            String revision = edition == 0 ? "opening-" + id : LessonBook.revision(entry);
            return new ResearchSnapshot(edition, revision, run);
        });
    }

    /** Read without binding older papers or imported documents to the current preference. */
    public synchronized Optional<Harness> harness(String id) throws IOException {
        // Share saveRun's monitor. A live command checking its grant must not hold the checkpoint
        // open during atomic replacement on Windows or read the recovery marker as it is removed.
        var expected = store.readEvidence(id, STATE);
        var current = decode(id, expected).orElseThrow(() -> new IOException("缺少开题记录"));
        if (current.imported()) return Optional.empty();
        verifyHarness(id, expected, current);
        return Optional.ofNullable(current.harness());
    }

    private void verifyHarness(String id, Optional<byte[]> expected, State current) throws IOException {
        // Re-read the active checkpoint for consent checks, but verify its immutable choice
        // against history only on first use. A deletion or change revokes the cached choice.
        var known = verifiedHarnesses.get(id);
        if (known == null) {
            checkHistory(id, expected, current.harness());
            if (current.harness() != null) known = verifiedHarnesses.putIfAbsent(id, current.harness());
        }
        if (known != null && known != current.harness()) throw changedHarness();
    }

    /** Bind a pre-channel checkpoint once. Concurrent windows use the first committed choice. */
    public synchronized Harness bindHarness(String id, Harness preferred) throws IOException {
        Objects.requireNonNull(preferred);
        var before = store.readEvidence(id, STATE);
        var prior = decode(id, before);
        if (prior.map(State::harness).isPresent()) {
            verifyHarness(id, before, prior.get());
            return prior.get().harness();
        }
        return withOpeningLock(() -> {
            // Serialize competing bindings across processes. Compare the original bytes under
            // the paper writer lock as well, since a concurrent saveRun can advance the run.
            var expected = store.readEvidence(id, STATE);
            var current = decode(id, expected);
            if (current.map(State::harness).isPresent()) {
                verifyHarness(id, expected, current.get());
                return current.get().harness();
            }
            State state = editable(current);
            writeBinding(new State(id, false, state.origin(), state.run(), preferred), expected);
            return preferred;
        });
    }

    private static IOException changedHarness() {
        return new IOException("本篇执行通道与开题历史不符，请核对本地存档。");
    }

    private void checkHistory(String id, Optional<byte[]> expected, Harness harness) throws IOException {
        store.checkWorkflowHistory(id, expected, new PaperStore.WorkflowHistory() {
            private Harness newer = harness;

            @Override public void earlier(byte[] checkpoint) throws IOException {
                var prior = decode(id, Optional.of(checkpoint)).orElseThrow();
                if (prior.imported() || prior.harness() != null && prior.harness() != newer) throw changedHarness();
                newer = prior.harness();
            }
        });
    }

    private void writeBinding(State state, Optional<byte[]> expected) throws IOException {
        store.saveEvidenceIf(state.id(), STATE, expected,
                JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(state), () -> {
                    if (verifiedHarnesses.containsKey(state.id())) throw changedHarness();
                    // Neither an empty working directory nor a missing JSON field proves
                    // this is an interrupted opening or an old, never-bound checkpoint.
                    checkHistory(state.id(), expected, null);
                    return true;
                });
        verifiedHarnesses.put(state.id(), state.harness());
    }

    /** Only a mistaken initial selection can be corrected without staging and replaying a proof project. */
    public boolean unusedLeanPin(Paper paper, ResearchRun progress, String oldPin) throws IOException {
        if (!paper.id().equals(progress.id()) || progress.step() > 4 || progress.pending() != null
                || run(paper.id()).filter(progress::equals).isEmpty()
                || !store.open(paper.id()).equals(paper)
                || LeanToolchains.readLock(paper.directory()).filter(oldPin::equals).isEmpty()) return false;
        Path research = paper.directory().resolve("research");
        RecoveryFiles.attributes(research);
        for (String entry : List.of("proofs", "claims.json", "replay.json")) {
            if (!Files.notExists(research.resolve(entry), LinkOption.NOFOLLOW_LINKS)) return false;
        }
        try (var files = Files.list(paper.directory().resolve("lean"))) {
            return files.allMatch(path -> path.getFileName().toString().equals("lean-toolchain"));
        } catch (java.io.UncheckedIOException failure) {
            throw failure.getCause();
        }
    }

    /** Re-check the old selection, workflow, edition and absence of proofs at the point of publication. */
    public String correctLeanPin(Paper paper, ResearchRun progress, String oldPin,
                                 LeanToolchains.Selection selection, LeanToolchains.Catalog catalog) throws IOException {
        String next = LeanToolchains.resolve(selection, catalog)
                .orElseThrow(() -> new IOException("本次尚未确认最新正式版，请稍后再试或填写确切版本。"));
        String file = "lean/lean-toolchain";
        var before = store.readEvidence(paper.id(), file, 256);
        if (before.isEmpty()) throw new IOException("原版本锁已不存在，请重新核对。");
        checkCollection();
        store.saveEvidenceIf(paper.id(), file, before, (next + "\n").getBytes(StandardCharsets.UTF_8),
                () -> unusedLeanPin(paper, progress, oldPin));
        return next;
    }

    /** Append trusted workflow transitions, rejecting stale snapshots and foreign IDs. */
    public synchronized ResearchRun saveRun(String paperId, ResearchRun next) throws IOException {
        var saved = commitRun(paperId, next);
        if (!saved.history().isEmpty()) {
            var last = saved.history().getLast();
            if (last.report() != null || last.instructionReceipt() != null || saved.status() == ResearchRun.Status.SHELVED)
                researchSaved.accept(paperId);
        }
        return saved;
    }

    private ResearchRun commitRun(String paperId, ResearchRun next) throws IOException {
        checkCollection();
        // Compare the exact bytes under PaperStore's writer lock, including edits from other processes.
        var expected = store.readEvidence(paperId, STATE);
        State state = editable(decode(paperId, expected));
        verifyHarness(paperId, expected, state);
        var previous = state.run();
        if (previous.equals(next)) {
            return previous;
        }
        int size = previous.history().size();
        if (!paperId.equals(next.id()) || next.limit() != previous.limit() || !State.paperPhase(next)
                || next.history().size() <= size || !next.history().subList(0, size).equals(previous.history())) {
            throw new IOException("研究任务不符或记录已更新，请重新读取");
        }
        var updated = state.withRun(next);
        var last = next.history().getLast();
        // Only a successful lesson report (including one held for resume) belongs to the final edition.
        boolean lessonsPassed = next.step() == 7 && last.step() == 7 && last.action() == ResearchRun.Action.PASS;
        if (next.phase() == ResearchRun.Status.SHELVED || lessonsPassed) {
            return withEditionLock(paperId, () -> {
                if (last.action() == ResearchRun.Action.SKIP) {
                    write(updated, expected);
                    return next;
                }
                var pass = State.finalPass(next);
                var report = pass == null ? null : pass.report();
                if (report == null || !report.gaps(7).isEmpty()
                        || !report.revision().equals(LessonBook.revision(store, paperId))) {
                    throw new IOException("第 7 步经验回执与当前稿件不符，请重新核对最新版。");
                }
                if (last.action() == ResearchRun.Action.RESUME) {
                    lessons.resume(store, paperId, pass.attempt());
                }
                // A standalone lesson checkpoint may start directly at step seven. Any earlier
                // work obliges us to validate the effective audit under the paper writer lock.
                boolean priorWork = next.history().stream().anyMatch(e -> e.step() < 7);
                try {
                    store.saveEvidenceIf(paperId, STATE, expected,
                            JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(updated), () -> {
                                if (priorWork && !auditApplies(next, report.revision())) throw new StaleAudit();
                                return true;
                            });
                    return next;
                } catch (StaleAudit changed) {
                    var deferred = next.deferForAudit();
                    write(state.withRun(deferred), expected);
                    return deferred;
                }
            });
        }
        // The audit may be held on pause or saved together with the next dispatch.
        // Recheck its files under the paper writer lock before committing that pass.
        for (var event : next.history().subList(size, next.history().size()).reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE || event.action() == ResearchRun.Action.REAUDIT) break;
            if (event.step() != 6 || event.action() != ResearchRun.Action.PASS) continue;
            store.saveEvidenceIf(paperId, STATE, expected,
                    JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(updated), () -> {
                        ReferenceStage.verifyRecordedAudit(this, next, event);
                        return true;
                    });
            return next;
        }
        write(updated, expected);
        return next;
    }

    private static final class StaleAudit extends IOException { }

    /** A reference audit travels only with the same edition, evidence, target and currently selected rules. */
    public boolean auditApplies(ResearchRun run, String revision) {
        for (var event : run.history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE || event.action() == ResearchRun.Action.REAUDIT) break;
            if (event.step() != 6) continue;
            if (event.action() == ResearchRun.Action.SKIP) {
                return event.referenceChoiceRevision() == null || event.referenceChoiceRevision().equals(revision);
            }
            if (event.action() == ResearchRun.Action.PASS) {
                if (event.attempt() == null || event.report() == null || !event.gaps().isEmpty()
                        || !revision.equals(event.report().revision())
                        || !event.report().gaps(6).isEmpty()) return false;
                try {
                    ReferenceStage.verifyRecordedAudit(this, run, event);
                    return event.attempt().rulesVersion().equals(rules.snapshot(6, RuleLoader.Role.COORDINATOR).digest());
                } catch (IOException | SecurityException unreadable) {
                    return false;
                }
            }
        }
        return false;
    }

    @FunctionalInterface
    private interface EditionWrite<T> { T apply() throws IOException; }

    // A second notebook must not append between the final revision check and publication, or
    // continue an already authorized edit after the first notebook has closed the paper.
    private <T> T withEditionLock(String paperId, EditionWrite<T> change) throws IOException {
        checkCollection();
        Path local = store.open(paperId).directory().resolve(".local");
        Files.createDirectories(local); // Git-only restores do not include the ignored lock directory.
        if (!RecoveryFiles.attributes(local).isDirectory()) throw new IOException("本篇本地工作目录不可用");
        try (var channel = FileChannel.open(local.resolve("edition.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS); var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("另一窗口正在保存或上架本篇，请稍后再试。");
            return change.apply();
        } catch (OverlappingFileLockException busy) {
            throw new IOException("另一窗口正在保存或上架本篇，请稍后再试。", busy);
        }
    }

    /** Missing workflow data never implies completion. */
    public Kind kind(String paperId) throws IOException {
        return state(paperId).map(State::kind).orElse(Kind.NOTES);
    }

    /** Display fields from one checkpoint. Channel authorization and writes still recheck the live paper. */
    public record WorkflowView(Kind kind, Optional<ResearchRun> run, Optional<Card> origin) {
        @Override public String toString() { return "WorkflowView[kind=" + kind + "]"; }
    }

    /** Read afresh for each operation, including when another window has changed the workflow. */
    public WorkflowView readWorkflow(String paperId) throws IOException {
        return workflowView(state(paperId));
    }

    private static WorkflowView workflowView(Optional<State> state) {
        return new WorkflowView(state.map(State::kind).orElse(Kind.NOTES),
                state.map(State::run), state.map(State::origin));
    }

    /** Extract only the fields needed by this refresh. The store can still reject a stale projection. */
    @FunctionalInterface
    public interface ShelfReader<T> {
        T read(PaperStore.WorkflowSource entry, Kind kind, Optional<ResearchRun> run, Optional<Card> origin);
    }

    /** Project one checked paper after saving, without scanning other papers in the collection. */
    public <T> T readPaper(String id, ShelfReader<T> reader) throws IOException {
        return store.readWorkflow(id, (entry, bytes) -> {
            var view = workflowView(decode(id, bytes));
            return reader.read(entry, view.kind(), view.run(), view.origin());
        });
    }

    /** Read a fresh shelf, decoding the kind, run and original card from the same checked checkpoint. */
    public <T> PaperStore.WorkflowBatch<T> readShelf(ShelfReader<T> reader) throws IOException {
        return store.readWorkflows((entry, bytes) -> {
            var view = workflowView(decode(entry.paper().id(), bytes));
            return reader.read(entry, view.kind(), view.run(), view.origin());
        });
    }

    /** Start from the edition current at invocation. Editors must pass their original edition instead. */
    public synchronized Paper saveDraft(String paperId, String title, String body) throws IOException {
        return saveDraft(paperId, store.open(paperId).versions().size(), title, body);
    }

    /**
     * Archive escaped notes and a plain-text preview only if the editor's starting edition is current.
     * Zero means no manuscript existed. A stale editor must reload and reconcile its changes.
     */
    public synchronized Paper saveDraft(String paperId, int expectedEdition, String title, String body) throws IOException {
        var saved = withEditionLock(paperId, () -> appendDraft(paperId, expectedEdition, title, body));
        researchSaved.accept(paperId);
        return saved;
    }

    private record Base(State state, String source) { }

    private Base base(String paperId, int expectedEdition) throws IOException {
        if (expectedEdition < 0 || store.open(paperId).versions().size() != expectedEdition) {
            throw new IOException("稿件版本已变化，请重新打开最新稿核对后再保存");
        }
        State state = editable(state(paperId));
        String current = currentSource(paperId, expectedEdition);
        if (!current.isEmpty() && DraftSource.read(current).isEmpty()) {
            throw new IOException("现有稿件不是笔记格式，请保留原稿并另存");
        }
        return new Base(state, current);
    }

    private Paper appendDraft(String paperId, int expectedEdition, String title, String body) throws IOException {
        base(paperId, expectedEdition);
        if (title == null || title.isBlank() || body == null || body.isBlank()) {
            throw new IOException("请填写英文标题和正文");
        }
        if (!DraftSource.plainText(title) || !DraftSource.plainText(body)) {
            throw new IOException("请移除无效字符或控制符");
        }
        byte[] pdf = PaperPdf.draft(title, "Plain-text preview. LaTeX has not been compiled.\n\n" + body);
        return store.saveDraft(paperId, expectedEdition, DraftSource.write(new Draft(title, body)), pdf);
    }

    /**
     * Typeset an anonymous article locally and archive its source, PDF and build record together.
     * No workflow change or plain-text fallback occurs if compilation fails.
     * @param id paper to update
     * @param expectedEdition edition used for the proposal, zero before the first draft
     * @param title single-line English title
     * @param body manuscript paragraphs and supported mathematical notation
     * @return the paper containing the new verified edition
     * @throws IOException if the input, build, archive or read-back check fails
     * @throws InterruptedException if the caller cancels compilation
     */
    public Paper saveArticle(String id, int expectedEdition, String title, String body)
            throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        var before = base(id, expectedEdition);
        var usedModels = ProjectConversation.codexModels(store.open(id));
        String source = ArticleSource.write(title, body, usedModels);
        // Keep the desk responsive while TeX runs. A new instruction or edition invalidates the result.
        var result = TexCompiler.compile(title, body, source);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        byte[] pdf = result.pdf();
        int number = expectedEdition + 1;
        var build = ArticleBuild.checked(id, number, source, pdf, result.log());
        byte[] record = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(build);
        synchronized (this) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            var article = withEditionLock(id, () -> {
                if (!before.equals(base(id, expectedEdition)) || Thread.currentThread().isInterrupted()) {
                    throw new IOException("排版期间稿件或研究任务已变化，请重新核对。");
                }
                Paper saved = store.saveDraft(id, expectedEdition, source, pdf, record);
                if (!articleBuildVerified(id, number)) throw new IOException("构建已写入，但回读核对未通过。");
                return saved;
            });
            researchSaved.accept(id);
            return article;
        }
    }

    /**
     * Check one archived build against its article and PDF. A manual preview has no such record.
     * @param id selected paper
     * @param edition one-based archive number
     * @return whether the recorded compiler output matches the selected edition
     * @throws IOException if the archive is damaged or unreadable
     */
    public boolean articleBuildVerified(String id, int edition) throws IOException {
        return verifiedArticle(id, edition).isPresent();
    }

    /** The physical page count of this checked build, never a reading position or a previous edition. */
    public OptionalInt verifiedPageCount(String id, int edition) throws IOException {
        var article = verifiedArticle(id, edition);
        if (article.isEmpty()) return OptionalInt.empty();
        // ArticleBuild.checked matched this field to the PDF page tree as well as both file digests.
        String pages = ArticleBuild.fields(article.get().build().log()).get("pages");
        return OptionalInt.of(Integer.parseInt(pages));
    }

    /** A single archived snapshot. Only a verified local build has compiler provenance. */
    public record ReadingPdf(byte[] bytes, boolean compiled) {}

    /** Read an edition for display or local search without trusting its file name or source alone. */
    public ReadingPdf readingPdf(String id, int edition) throws IOException {
        var compiled = verifiedArticle(id, edition);
        if (compiled.isPresent()) return new ReadingPdf(compiled.get().pdf(), true);
        boolean imported = state(id).map(State::imported).orElse(false);
        byte[] pdf = store.readPdf(id, edition, PaperPdf.bookByteBudget());
        // Only a registered book or a recognized plain-text note may exceed the exchange limit
        // without a build record. Avoid decoding the entire manuscript on every ordinary page turn.
        if (!imported && pdf.length > 32 * 1024 * 1024) {
            String source = store.readVersion(id, edition);
            if (ArticleSource.read(source).isPresent() || DraftSource.read(source).isEmpty()) {
                throw new IOException("无法确认本版大文件是笔记预览或已核验的构建。");
            }
        }
        return new ReadingPdf(pdf, false);
    }

    /**
     * Local text views of a numbered, compiled article. The caller must still authorize this edition
     * and screen all text before disclosure. An unverified edition contributes no review documents.
     */
    public Map<String, String> reviewDocuments(String id, int edition) throws IOException {
        try {
            var verified = verifiedArticle(id, edition);
            if (verified.isEmpty()) return Map.of();
            var article = verified.get();
            var documents = ArticleReview.documents(article.draft(), article.pdf(), article.build());
            // Extraction can take time. Recheck the registered source, PDF and receipt as one edition.
            if (!Arrays.equals(article.receipt(), store.readBuildRecord(id, edition, 64 * 1024).orElse(null)))
                throw new IOException();
            return documents;
        } catch (IOException | RuntimeException | StackOverflowError invalid) {
            // Parser and filesystem diagnostics may contain manuscript text, identity or paths.
            throw new IOException("无法核对本版稿件、PDF 和构建记录。");
        }
    }

    private record VerifiedArticle(Draft draft, byte[] pdf, ArticleBuild build, byte[] receipt) {
        @Override public String toString() { return "Verified article"; }
    }

    private Optional<VerifiedArticle> verifiedArticle(String id, int edition) throws IOException {
        if (edition < 1 || edition > store.open(id).versions().size()) return Optional.empty();
        var record = store.readBuildRecord(id, edition, 64 * 1024);
        if (record.isEmpty() || state(id).map(State::imported).orElse(false)) return Optional.empty();
        ArticleBuild stored = JSON.readValue(record.get(), ArticleBuild.class);
        if (stored == null || !id.equals(stored.paperId()) || edition != stored.edition()) return Optional.empty();
        String source = store.readVersion(id, edition);
        var draft = ArticleSource.read(source);
        if (draft.isEmpty()) return Optional.empty();
        byte[] pdf = store.readPdf(id, edition);
        return stored.equals(ArticleBuild.checked(id, edition, source, pdf, stored.log()))
                ? Optional.of(new VerifiedArticle(draft.get(), pdf, stored, record.get())) : Optional.empty();
    }

    /** Only verified current notes may prefill a discussion or editor. External edits remain available via the store. */
    public Optional<Draft> draft(String paperId) throws IOException {
        if (state(paperId).map(State::imported).orElse(false)) return Optional.empty();
        int edition = store.open(paperId).versions().size();
        return DraftSource.read(currentSource(paperId, edition));
    }

    private String currentSource(String paperId, int edition) throws IOException {
        // A swapped working copy can be a perfectly valid note from an earlier edition or another paper.
        // Compare before parsing so even line ending or envelope edits cannot silently change the selection.
        String archived = edition == 0 ? "" : store.readVersion(paperId, edition);
        if (!archived.equals(store.readDraft(paperId)) || store.open(paperId).versions().size() != edition) {
            throw new IOException("工作稿与本篇最新存档不符，请先核对本机文件并重新打开稿件。");
        }
        return archived;
    }

    /**
     * Read one verified, one-based archive. Non-notes and unregistered editions have no draft.
     * An unreadable or altered archive raises an error and never falls back to the working copy.
     */
    public Optional<Draft> draft(String paperId, int edition) throws IOException {
        if (edition < 1 || edition > store.open(paperId).versions().size()) {
            return Optional.empty();
        }
        if (state(paperId).map(State::imported).orElse(false)) return Optional.empty();
        return DraftSource.read(store.readVersion(paperId, edition));
    }

    /** Import one reviewed project into its own read-only local repository. No task or topic is started. */
    public Paper importLegacy(LegacyCopy.Material material) throws IOException {
        return importLegacyReceipt(material).paper();
    }

    /** Only the caller that actually published the new repository receives created=true. */
    public record LegacyReceipt(Paper paper, boolean created) { }

    /** Report a repeat import under the same cross-process lock that decides publication. */
    public synchronized LegacyReceipt importLegacyReceipt(LegacyCopy.Material material) throws IOException {
        material.checkTarget(collection);
        String id = legacyId(material.fingerprint());
        return withOpeningLock(() -> {
            var prior = findLegacy(material.fingerprint());
            if (prior.isPresent()) return new LegacyReceipt(store.open(prior.get()), false);
            return new LegacyReceipt(store.importLegacy(id, material, importedState(id)), true);
        });
    }

    /** A read-only preview validates archived content without contacting Git or the old workspace. */
    public Optional<String> locateLegacy(String fingerprint) throws IOException {
        return findLegacy(fingerprint, false);
    }

    /** A matching ID alone is insufficient. Recheck the baseline, attachments and local commit. */
    public Optional<String> findLegacy(String fingerprint) throws IOException {
        return findLegacy(fingerprint, true);
    }

    private Optional<String> findLegacy(String fingerprint, boolean checkCommit) throws IOException {
        String id = legacyId(fingerprint);
        var archive = store.readLegacy(id, importedState(id), checkCommit);
        if (archive.isEmpty()) return Optional.empty();
        if (!archive.get().fingerprint().equals(fingerprint)) throw new IOException("旧项目标识冲突，请核对存档");
        return Optional.of(id);
    }

    /** Read the original manuscript as text only, never as an active draft or an executable input. */
    public Optional<String> legacySource(String paperId) throws IOException {
        var archive = store.readLegacy(paperId, importedState(paperId), false);
        if (archive.isEmpty()) return Optional.empty();
        if (!legacyId(archive.get().fingerprint()).equals(paperId)) throw new IOException("旧项目与存档编号不符");
        return archive.get().source();
    }

    /** A stable game-local UUID for one reviewed history, independent of the old paper ID. */
    public static String legacyId(String fingerprint) throws IOException {
        if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}")) {
            throw new IOException("旧项目缺少有效摘要");
        }
        return UUID.nameUUIDFromBytes(("legacy-project:" + fingerprint).getBytes(UTF_8)).toString();
    }

    private static byte[] importedState(String id) throws IOException {
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(new State(id, true, null, null, null));
    }

    /** Validate once, then archive those exact bytes in a separate read-only paper. */
    public Paper importPdf(Path file) throws IOException {
        byte[] bytes = PaperPdf.readBook(file);
        String title = file.getFileName().toString().replaceFirst("(?i)\\.pdf$", "");
        String id = UUID.randomUUID().toString();
        return withOpeningLock(() -> {
            store.create(id, title.isBlank() ? "PDF" : title);
            write(new State(id, true, null, null, null), Optional.empty());
            return store.saveDraft(id, PDF_IMPORT_SOURCE, bytes);
        });
    }

    private static State editable(Optional<State> current) throws IOException {
        State state = current.orElseThrow(() -> new IOException("缺少开题记录"));
        if (state.kind() != Kind.NOTES) {
            throw new IOException("导入阅读和已上架的论文只读");
        }
        return state;
    }

    private Optional<State> state(String id) throws IOException {
        return decode(id, store.readEvidence(id, STATE));
    }

    /** Only the validated link and pending status are needed by a read-only collection scan. */
    public record Checkpoint(boolean imported, String cardId, boolean pending) { }

    /** Apply the same schema, legacy report defaults and paper identity checks as reopening the notebook. */
    public static Checkpoint inspectCheckpoint(String id, byte[] contents) throws IOException {
        var state = decode(id, Optional.of(contents)).orElseThrow();
        return state.imported() ? new Checkpoint(true, "", false)
                : new Checkpoint(false, state.origin().id(), state.run().pending() != null);
    }

    private static Optional<State> decode(String id, Optional<byte[]> bytes) throws IOException {
        if (bytes.isEmpty()) {
            return Optional.empty();
        }
        // Preserve the strict schema. Only absence denotes a pre-channel checkpoint or import.
        var tree = JSON.readTree(bytes.get());
        if (tree instanceof ObjectNode root) {
            if (!root.has("harness")) root.putNull("harness");
            else if (root.get("harness").isNull()) throw new IOException("开题记录中的执行通道无效。");
        }
        legacyAttempt(tree.path("run").path("pending"));
        for (var event : tree.path("run").path("history")) {
            legacyAttempt(event.path("attempt"));
            if (event instanceof ObjectNode entry) {
                if (entry.get("instruction") instanceof ObjectNode item) {
                    // A pre-conversation instruction keeps the original requirement semantics.
                    if (!item.has("kind")) item.putNull("kind");
                    if (!item.has("reference")) item.putNull("reference");
                    if (!item.has("proposal")) item.putNull("proposal");
                }
                if (!entry.has("instructionReceipt")) entry.putNull("instructionReceipt");
                // Earlier receipts and every ordinary turn have no prior independent review.
                if (entry.get("instructionReceipt") instanceof ObjectNode receipt && !receipt.has("resumedReview"))
                    receipt.putNull("resumedReview");
                // Old EXTEND events and all other actions have no override. Keep the original default.
                if (!entry.has("nextLimit")) entry.putNull("nextLimit");
                if (!entry.has("proofRevision")) entry.putNull("proofRevision");
                if (!entry.has("transportIssue")) entry.putNull("transportIssue");
                if (!entry.has("referenceChoiceRevision")) entry.putNull("referenceChoiceRevision");
            }
            // Pre-attribution reports have no trusted local gaps.
            if (event.path("report") instanceof ObjectNode report
                    && !report.has("localGapCount")) {
                report.put("localGapCount", 0);
            }
        }
        State value = JSON.treeToValue(tree, State.class);
        if (value == null || !id.equals(value.id())) {
            throw new IOException("开题记录与论文编号不符");
        }
        return Optional.of(value);
    }

    // Earlier reservations have no link to individual budget entries. Never allocate IDs on load.
    private static void legacyAttempt(JsonNode node) {
        if (node instanceof ObjectNode attempt && !attempt.has("calls")) attempt.putNull("calls");
    }

    private void write(State state, Optional<byte[]> expected) throws IOException {
        store.saveEvidence(state.id(), STATE, expected, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(state));
    }
}
