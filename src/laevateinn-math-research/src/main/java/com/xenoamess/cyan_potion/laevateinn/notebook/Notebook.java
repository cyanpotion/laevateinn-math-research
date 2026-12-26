package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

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
    private static final String STATE = "research/workflow/state.json";
    private final PaperStore store;
    private final TopicPool topics;

    /** Notes remain on the desk until the actual workflow shelves the paper. */
    public enum Kind { NOTES, IMPORTED, COMPLETED }

    /** Original plain text of one manual edition, separate from the topic's display title. */
    public record Draft(String title, String body) {}

    /** Local overlap-search fields only. Absent values are empty, unreadable material is flagged. */
    public record LocalTopic(String id, String title, String question, String manuscriptTitle, boolean incomplete) {}

    private record State(String id, boolean imported, Card origin, ResearchRun run) {
        private State {
            if (imported ? origin != null || run != null
                    : origin == null || run == null || !run.id().equals(id) || !paperPhase(run)) {
                throw new IllegalArgumentException("开题记录与研究任务不符");
            }
        }

        // A phase field alone must never turn a restored notebook into an immutable shelf item.
        static boolean paperPhase(ResearchRun run) {
            if (run.step() == 0 || run.phase() == ResearchRun.Status.POOL) return false;
            if (run.phase() != ResearchRun.Status.SHELVED) return true;
            if (run.step() != 7 || run.hold() != ResearchRun.Hold.NONE || run.history().isEmpty()) return false;
            var last = run.history().getLast();
            if (last.step() != 7 || last.group() != run.group()) return false;
            if (last.action() == ResearchRun.Action.SKIP) return run.used() == run.limit();
            // A successful reply can arrive during a pause and take effect only after resume.
            if (last.action() != ResearchRun.Action.PASS && last.action() != ResearchRun.Action.RESUME) return false;
            for (var event : run.history().reversed()) {
                if (event.step() != 7 || event.group() != run.group()) return false;
                switch (event.action()) {
                    case PAUSE, STOP, RESUME -> { }
                    default -> {
                        return event.action() == ResearchRun.Action.PASS && event.report() != null;
                    }
                }
            }
            return false;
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
        store = new PaperStore(collection);
        topics = new TopicPool(profile, gameHome.resolve("math_research_public"));
    }

    /** Local papers and archived editions. */
    public PaperStore store() {
        return store;
    }

    /** Profile-local cards and draw batches. */
    public TopicPool topics() {
        return topics;
    }

    /** Scan up to 1,000 papers in directory order, using only the latest verified archive of each paper. */
    public List<LocalTopic> localTopics(int limit) throws IOException {
        return store.readShelf(limit).stream().map(Notebook::localTopic).toList();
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
        String manuscript = item.source().flatMap(DraftSource::read).map(Draft::title).orElse("");
        return new LocalTopic(item.id(), item.title(), question, manuscript, incomplete);
    }

    /** Open step one, or resume the linked paper. A floating Lean choice stays unresolved offline. */
    public synchronized Paper start(String cardId, String leanVersion) throws IOException {
        Card card = topics.cards().stream().filter(c -> c.id().equals(cardId)).findFirst()
                .orElseThrow(() -> new IOException("找不到题卡"));
        if (card.trashed() || "冻结".equals(card.grade())) {
            throw new IOException("已丢弃或冻结的题卡不能开题");
        }
        // A retry between creating the repository and linking the profile must find the same paper.
        String id = card.started() ? card.paperId()
                : UUID.nameUUIDFromBytes(("paper:" + cardId).getBytes(UTF_8)).toString();
        var choice = card.started() || leanVersion == null || leanVersion.isBlank()
                ? LeanToolchains.latest() : LeanToolchains.choose(leanVersion);
        Paper paper = card.started() ? store.open(id) : store.create(id, card.title());
        var prior = state(id);
        if (prior.isPresent()) {
            if (prior.get().imported() || !cardId.equals(prior.get().origin().id())) {
                throw new IOException("论文已关联其他来源");
            }
        } else {
            if (card.started() || !paper.versions().isEmpty()) {
                throw new IOException("缺少开题记录，请先核对现有论文");
            }
            var offline = LeanToolchains.offline();
            if (LeanToolchains.readLock(paper.directory()).isEmpty()
                    && LeanToolchains.resolve(choice, offline).isPresent()) {
                // A second window can pin this same card before the workflow is linked.
                LeanToolchains.pinPending(store, id, choice, offline);
            }
            write(new State(id, false, card, ResearchRun.start(id, 1)), Optional.empty());
        }
        if (!card.started()) {
            topics.markStarted(cardId, id);
        }
        return paper;
    }

    /** Frozen card as it appeared before the profile link was added. */
    public Optional<Card> origin(String paperId) throws IOException {
        return state(paperId).map(State::origin);
    }

    /** Read the checkpoint verbatim without dispatching or settling requests. */
    public Optional<ResearchRun> run(String paperId) throws IOException {
        return state(paperId).map(State::run);
    }

    /** Append trusted workflow transitions, rejecting stale snapshots and foreign IDs. */
    public synchronized void saveRun(String paperId, ResearchRun next) throws IOException {
        // Compare the exact bytes under PaperStore's writer lock, including edits from other processes.
        var expected = store.readEvidence(paperId, STATE);
        State state = editable(decode(paperId, expected));
        var previous = state.run();
        if (previous.equals(next)) {
            return;
        }
        int size = previous.history().size();
        if (!paperId.equals(next.id()) || next.limit() != previous.limit() || !State.paperPhase(next)
                || next.history().size() <= size || !next.history().subList(0, size).equals(previous.history())) {
            throw new IOException("研究任务不符或记录已更新，请重新读取");
        }
        write(new State(paperId, false, state.origin(), next), expected);
    }

    /** Missing workflow data never implies completion. */
    public Kind kind(String paperId) throws IOException {
        return state(paperId).map(State::kind).orElse(Kind.NOTES);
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
        // Avoid rendering a stale preview. PaperStore repeats this check under the paper's writer lock.
        if (expectedEdition < 0 || store.open(paperId).versions().size() != expectedEdition) {
            throw new IOException("稿件版本已变化，请重新打开最新稿核对后再保存");
        }
        editable(state(paperId));
        String current = store.readDraft(paperId);
        if (!current.isEmpty() && DraftSource.read(current).isEmpty()) {
            throw new IOException("现有稿件不是笔记格式，请保留原稿并另存");
        }
        if (title == null || title.isBlank() || body == null || body.isBlank()) {
            throw new IOException("请填写英文标题和正文");
        }
        if (!DraftSource.plainText(title) || !DraftSource.plainText(body)) {
            throw new IOException("请移除无效字符或控制符");
        }
        byte[] pdf = PaperPdf.draft(title, "Plain-text preview. LaTeX has not been compiled.\n\n" + body);
        return store.saveDraft(paperId, expectedEdition, DraftSource.write(new Draft(title, body)), pdf);
    }

    /** Recover editable text only for recognized desk drafts. Other sources remain available via the store. */
    public Optional<Draft> draft(String paperId) throws IOException {
        return DraftSource.read(store.readDraft(paperId));
    }

    /**
     * Read one verified, one-based archive. Non-notes and unregistered editions have no draft.
     * An unreadable or altered archive raises an error and never falls back to the working copy.
     */
    public Optional<Draft> draft(String paperId, int edition) throws IOException {
        if (edition < 1 || edition > store.open(paperId).versions().size()) {
            return Optional.empty();
        }
        return DraftSource.read(store.readVersion(paperId, edition));
    }

    /** Validate once, then archive those exact bytes in a separate read-only paper. */
    public Paper importPdf(Path file) throws IOException {
        byte[] bytes = PaperPdf.readValidated(file);
        String title = file.getFileName().toString().replaceFirst("(?i)\\.pdf$", "");
        String id = UUID.randomUUID().toString();
        store.create(id, title.isBlank() ? "PDF" : title);
        write(new State(id, true, null, null), Optional.empty());
        return store.saveDraft(id, "% Read-only PDF import. No manuscript source was provided.\n", bytes);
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

    private static Optional<State> decode(String id, Optional<byte[]> bytes) throws IOException {
        if (bytes.isEmpty()) {
            return Optional.empty();
        }
        State value = JSON.readValue(bytes.get(), State.class);
        if (value == null || !id.equals(value.id())) {
            throw new IOException("开题记录与论文编号不符");
        }
        return Optional.of(value);
    }

    private void write(State state, Optional<byte[]> expected) throws IOException {
        store.saveEvidence(state.id(), STATE, expected, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(state));
    }
}
