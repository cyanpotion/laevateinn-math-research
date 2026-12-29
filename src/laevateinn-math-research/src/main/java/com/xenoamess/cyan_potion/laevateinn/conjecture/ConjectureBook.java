package com.xenoamess.cyan_potion.laevateinn.conjecture;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * A local notebook of precise statements and a read-only index into approved paper snapshots.
 * Each changed statement has its own ID. Mathematical judgements belong to a trusted reviewer,
 * never to text returned by a model. No methods run tools, submit work or edit paper repositories.
 */
public final class ConjectureBook {
    /** Status of the exact statement. Ongoing research is shown separately. */
    public enum Status { UNEXPLORED, INVESTIGATING, FINITE_TESTED, PROVED, REFUTED, PRIOR_ART, REVIEW_REQUIRED }

    /** Results that a prior source may settle. */
    public enum Outcome { PROVED, REFUTED }

    /** Reopen keeps an earlier decision suspended until a fresh review. */
    public enum Decision { ACCEPT, REJECT, REOPEN }

    /** Preserve the original wording and the exact quantifiers, hypotheses and exceptions. */
    public record Statement(String original, String precise, String conditions, String author, String field,
                            String motivation, String openQuestion) {
        public Statement {
            required(original, precise, conditions, author, field);
            Objects.requireNonNull(motivation);
            Objects.requireNonNull(openQuestion);
        }
    }

    /** Portable location. A blank claimId means only the manuscript locator was supplied. */
    public record Source(String paperId, int edition, String locator, String manuscriptDigest,
                         String claimId, String claimDigest) {
        public Source {
            required(paperId, locator);
            if (edition <= 0 || !manuscriptDigest.matches("[a-f0-9]{64}")
                    || !(claimId.isEmpty() ? claimDigest.isEmpty() : claimDigest.matches("[a-f0-9]{64}"))) {
                throw new IllegalArgumentException("请指定已归档的稿件和结论版本");
            }
        }
    }

    /** The log uses named, closed data types. It cannot deserialize arbitrary classes. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = Link.class, name = "link"),
            @JsonSubTypes.Type(value = Attempt.class, name = "attempt"),
            @JsonSubTypes.Type(value = Review.class, name = "review"),
            @JsonSubTypes.Type(value = Experiment.class, name = "experiment"),
            @JsonSubTypes.Type(value = PaperProof.class, name = "paper-proof"),
            @JsonSubTypes.Type(value = Counterexample.class, name = "counterexample"),
            @JsonSubTypes.Type(value = PriorArt.class, name = "prior-art")
    })
    public sealed interface Change permits Link, Attempt, Review, Evidence {}

    /** A reference from the paper to this statement. */
    public record Link(Source source) implements Change {
        public Link { Objects.requireNonNull(source); }
    }

    /** Pausing preserves the last route and its stopping reason. */
    public record Attempt(String route, boolean paused, String reason) implements Change {
        public Attempt { required(route, reason); }
    }

    /** Only evidence explicitly accepted by the reviewer contributes to the displayed result. */
    public record Review(UUID evidenceId, Decision decision, String reviewer, String reason) implements Change {
        public Review {
            Objects.requireNonNull(evidenceId);
            Objects.requireNonNull(decision);
            required(reviewer, reason);
        }
    }

    /** A null source identifies a standalone personal record with no manuscript attribution. */
    public sealed interface Evidence extends Change permits Experiment, PaperProof, Counterexample, PriorArt {
        /** The original linked edition, if present. */
        Source source();
    }

    /** Passing a finite search never supplies a proof. */
    public record Experiment(Source source, String range, long tested, String enumerationOrSeed,
                             String program, String output) implements Evidence {
        public Experiment {
            required(range, enumerationOrSeed, program, output);
            if (tested < 1) throw new IllegalArgumentException("请记录实际检查的对象数");
        }
    }

    /** This is a paper proof only. Formalization and official verification are never inferred. */
    public record PaperProof(Source source, String proof, String hypothesesChecked,
                             String dependencyAudit) implements Evidence {
        public PaperProof { required(proof, hypothesesChecked, dependencyAudit); }
    }

    /** The object must satisfy every hypothesis while violating the conclusion. */
    public record Counterexample(Source source, String object, String hypothesesChecked,
                                 String violation, String replay) implements Evidence {
        public Counterexample { required(object, hypothesesChecked, violation, replay); }
    }

    /** Prior work is a separate attribution, preserving the local attempt history. */
    public record PriorArt(Source source, String authors, String version, String publication,
                           String location, String coverage, Outcome outcome) implements Evidence {
        public PriorArt {
            required(authors, version, publication, location, coverage);
            Objects.requireNonNull(outcome);
        }
    }

    /** Stable identifier used by later reviews and corrections. */
    public record Item(UUID id, long recordedAt, Change change) {
        public Item {
            Objects.requireNonNull(id);
            Objects.requireNonNull(change);
        }
    }

    /** Immutable history in append order, including any superseded reviews. */
    public record Page(UUID id, UUID parent, String relationship, Statement statement, long createdAt,
                       List<Item> history) {
        public Page {
            Objects.requireNonNull(id);
            Objects.requireNonNull(statement);
            if (parent == null ? !relationship.isEmpty() : parent.equals(id) || relationship.isBlank()) {
                throw new IllegalArgumentException("原命题和版本关系不符");
            }
            history = List.copyOf(history);
        }
    }

    /** Peer reviews are advisory. The affected papers are never rewritten. */
    public record View(Page page, Status status, Attempt latestAttempt, List<Item> accepted,
                       Set<Source> unavailable, Set<Source> needsReview) {}


    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS, MapperFeature.ALLOW_FINAL_FIELDS_AS_MUTATORS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();
    // One proof or experiment can occupy an entire archive field. Keep claim parsing independent.
    private static final JsonMapper BOOK = JSON.copy();
    static {
        var factory = BOOK.getFactory();
        factory.setStreamReadConstraints(factory.streamReadConstraints().rebuild()
                .maxStringLength(Integer.MAX_VALUE - 8).build());
    }

    private final Path directory;
    private final Path file;
    private final PaperStore papers;

    /** Use a player-private profile and only the paper collection authorized for local indexing. */
    public ConjectureBook(Path profile, PaperStore papers) {
        this.papers = Objects.requireNonNull(papers);
        directory = profile.toAbsolutePath().normalize().resolve("conjectures");
        file = directory.resolve("book.json");
    }

    private static void required(String... fields) {
        for (var field : fields) {
            if (field == null || field.isBlank()) throw new IllegalArgumentException("请补全猜想或证据的必要信息");
        }
    }

    private static String digest(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /** Capture the verified archived source and optionally the current matching claims.json row. */
    public Source source(String paperId, int edition, String locator, String claimId) throws IOException {
        return capture(paperId, edition, locator, claimId).source;
    }

    // A review must use the same manifest bytes that confirmed the link, even during an edit.
    private record Capture(Source source, JsonNode registered) {}

    private Capture capture(String paperId, int edition, String locator, String claimId) throws IOException {
        String text = papers.readVersion(paperId, edition, Formalization.readBudget());
        JsonNode registered = null;
        String sourceHash = digest(text.getBytes(UTF_8));
        // Every imported PDF has the same TeX stub. A restored shelf can reuse both ID and edition.
        String manuscriptHash = text.startsWith("% Read-only PDF import.")
                ? digest(papers.readPdf(paperId, edition)) : sourceHash;
        String claim = "";
        if (!claimId.isEmpty()) {
            required(claimId);
            // A failed Git write can leave an uncommitted candidate at claims.json. Use the
            // same published record (or absence) as the knowledge index and proof workflow.
            byte[] manifest = papers.readEvidence(paperId, "research/claims.json", Formalization.readBudget())
                    .orElseThrow(() -> new IOException("未登记该版结论清单"));
            var record = JSON.readTree(manifest);
            // Older local ledgers only contained the claims array. Newer manifests bind all three fields.
            if (record.has("paperId") || record.has("edition") || record.has("sourceSha256")) {
                var number = record.path("edition");
                if (!paperId.equals(record.path("paperId").textValue()) || !number.isIntegralNumber()
                        || !number.canConvertToInt() || number.intValue() != edition
                        || !sourceHash.equals(record.path("sourceSha256").textValue())) {
                    throw new IOException("结论清单与所选稿件版本不一致");
                }
                registered = record.path("claims");
            }
            var rows = record.path("claims");
            if (!rows.isArray()) throw new IOException("结论清单格式错误");
            for (var row : rows) {
                if (!claimId.equals(row.path("id").textValue())) continue;
                if (!claim.isEmpty()) throw new IOException("结论编号重复");
                claim = digest(JSON.writeValueAsBytes(row));
            }
            if (claim.isEmpty()) throw new IOException("未登记该结论");
        }
        return new Capture(new Source(paperId, edition, locator, manuscriptHash, claimId, claim), registered);
    }

    private boolean current(Source anchor) {
        try {
            return anchor.equals(source(anchor.paperId, anchor.edition, anchor.locator, anchor.claimId));
        } catch (IOException unavailable) {
            return false;
        }
    }

    /** Register an independent statement. Reusing the same import ID is idempotent. */
    public Page register(UUID id, Statement statement) throws IOException {
        return register(id, statement, null, "");
    }

    /** A revised statement retains its relationship, never the parent's verdict or links. */
    public Page register(UUID id, Statement statement, UUID parent, String relationship) throws IOException {
        var page = new Page(id, parent, relationship, statement, System.currentTimeMillis(), List.of());
        return write(shelf -> {
            if (parent != null && !shelf.containsKey(parent)) throw new IOException("未找到原猜想");
            Page prior = shelf.putIfAbsent(id, page);
            if (prior == null) return page;
            if (!Objects.equals(prior.parent, parent) || !prior.relationship.equals(relationship)
                    || !prior.statement.equals(statement)) throw new IOException("修改命题须使用新编号");
            return prior;
        });
    }

    /** Append a link, activity, finding or trusted review. Duplicate findings return their first ID. */
    public Item append(UUID id, Change change) throws IOException {
        return write(shelf -> {
            Page page = requirePage(shelf, id);
            var log = page.history;
            var index = new Index(page);
            boolean repeatedReview = change instanceof Review review && review.equals(index.reviews.get(review.evidenceId));
            var item = new Item(UUID.randomUUID(), System.currentTimeMillis(), change);
            index.apply(item);
            Source source = switch (change) {
                case Link link -> link.source;
                case Evidence evidence -> evidence.source();
                case Review review when review.decision == Decision.ACCEPT ->
                        index.findings.get(review.evidenceId).source();
                default -> null;
            };
            if (source != null && !current(source)) throw new IOException("来源缺失或已变更，请先核对版本");
            // A retry must not confirm stale evidence just because a previous submission succeeded.
            if (change instanceof Link || change instanceof Evidence) {
                for (var previous : log) if (previous.change.equals(change)) return previous;
            }
            if (repeatedReview) {
                for (var previous : log.reversed()) if (previous.change.equals(change)) return previous;
            }
            var history = new ArrayList<>(log);
            history.add(item);
            shelf.put(id, new Page(id, page.parent, page.relationship, page.statement, page.createdAt, history));
            return item;
        });
    }

    /** List pages without reading the papers' contents. */
    public List<Page> pages() throws IOException {
        return List.copyOf(read().values());
    }

    /** Recheck only the explicit sources of a single page before displaying a judgement. */
    public View inspect(UUID id) throws IOException {
        var page = requirePage(read(), id);
        var index = new Index(page);
        var unavailable = new LinkedHashSet<Source>();
        boolean checkUsers = index.findings.entrySet().stream().anyMatch(entry -> {
            var review = index.reviews.get(entry.getKey());
            return review != null && review.decision == Decision.ACCEPT && refutes(entry.getValue());
        });
        var impacts = new Impacts();
        for (var source : index.links) {
            try {
                var found = capture(source.paperId, source.edition, source.locator, source.claimId);
                if (!source.equals(found.source)) unavailable.add(source);
                else if (checkUsers && found.registered != null) impacts.include(source, found.registered);
            } catch (IOException changed) {
                unavailable.add(source);
            }
        }
        var accepted = new ArrayList<Item>();
        var affected = new LinkedHashSet<Source>();
        var outcomes = new LinkedHashSet<Outcome>();
        boolean prior = false, experiment = false, suspended = false, pendingExperiment = false;
        for (var item : page.history) {
            if (!(item.change instanceof Evidence evidence)) continue;
            Review review = index.reviews.get(item.id);
            if (review == null || review.decision == Decision.REJECT) continue;
            if (review.decision == Decision.REOPEN || unavailable.contains(evidence.source())) {
                // A withdrawn finite search cannot invalidate an independent proof or counterexample.
                if (evidence instanceof Experiment test) {
                    pendingExperiment = true;
                    if (test.source != null) affected.add(test.source);
                } else {
                    suspended = true;
                }
                continue;
            }
            accepted.add(item);
            switch (evidence) {
                case PaperProof ignored -> outcomes.add(Outcome.PROVED);
                case Counterexample ignored -> outcomes.add(Outcome.REFUTED);
                case Experiment ignored -> experiment = true;
                case PriorArt work -> {
                    prior = true;
                    outcomes.add(work.outcome);
                }
            }
            if (refutes(evidence)) {
                for (var peer : index.links) if (!peer.equals(evidence.source())) affected.add(peer);
            }
        }
        Status status;
        if (suspended || outcomes.size() > 1 || (pendingExperiment && outcomes.isEmpty())) {
            status = Status.REVIEW_REQUIRED;
            affected.addAll(index.links);
        } else if (prior) status = Status.PRIOR_ART;
        else if (outcomes.contains(Outcome.PROVED)) status = Status.PROVED;
        else if (outcomes.contains(Outcome.REFUTED)) status = Status.REFUTED;
        else if (experiment) status = Status.FINITE_TESTED;
        else if (index.attempt != null) status = Status.INVESTIGATING;
        else status = Status.UNEXPLORED;
        if (outcomes.contains(Outcome.REFUTED)) impacts.mark(affected);
        return new View(page, status, index.attempt, List.copyOf(accepted), Set.copyOf(unavailable), Set.copyOf(affected));
    }

    private static boolean refutes(Evidence evidence) {
        return evidence instanceof Counterexample || evidence instanceof PriorArt work && work.outcome == Outcome.REFUTED;
    }

    // Only follow RESULT edges between explicitly linked, edition-bound manifests. The links
    // describe the same conjecture. No dependency can authorize opening a different paper.
    private static final class Impacts {
        private record ClaimAt(String paper, int edition, String id) {
            ClaimAt(Source source) { this(source.paperId, source.edition, source.claimId); }
        }

        // A single claim can be linked at several locations, such as its statement and proof.
        private final Map<ClaimAt, Set<Source>> linked = new HashMap<>();
        private final Set<ClaimAt> proved = new LinkedHashSet<>();
        private final Map<ClaimAt, List<Source>> users = new HashMap<>();
        private final Set<String> loaded = new LinkedHashSet<>();

        void include(Source source, JsonNode rows) throws IOException {
            var key = new ClaimAt(source);
            if (!loaded.contains(source.paperId)) {
                var edges = new HashMap<ClaimAt, List<Source>>();
                var ids = new LinkedHashSet<String>();
                for (var row : rows) {
                    String id = row.path("id").textValue();
                    if (id == null || id.isBlank()) continue;
                    if (!ids.add(id)) throw new IOException("结论编号重复");
                    if ("PROVED".equals(row.path("status").textValue())) {
                        proved.add(new ClaimAt(source.paperId, source.edition, id));
                    }
                    var uses = row.path("uses");
                    if (!uses.isArray() || uses.isEmpty()) continue;
                    String location = row.path("locations").path(0).textValue();
                    if (location == null || location.isBlank()) continue;
                    Source user = new Source(source.paperId, source.edition, location, source.manuscriptDigest, id,
                            digest(JSON.writeValueAsBytes(row)));
                    for (var edge : uses) {
                        if (!"RESULT".equals(edge.path("purpose").textValue())) continue;
                        var pin = JSON.treeToValue(edge.path("source"), KnowledgeIndex.Pin.class);
                        if (pin == null || pin.key() == null) throw new IOException("缺少结论依赖的版本");
                        // A changed fingerprint also requires review. Never transfer a warning to a different edition.
                        var origin = new ClaimAt(pin.key().paperId(), pin.edition(), pin.key().claimId());
                        edges.computeIfAbsent(origin, ignored -> new ArrayList<>()).add(user);
                    }
                }
                edges.forEach((origin, targets) ->
                        users.computeIfAbsent(origin, ignored -> new ArrayList<>()).addAll(targets));
                loaded.add(source.paperId);
            }
            linked.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(source);
        }

        void mark(Set<Source> affected) {
            var pending = new ArrayDeque<>(linked.keySet());
            var visited = new LinkedHashSet<>(linked.keySet());
            for (var key : linked.keySet()) if (proved.contains(key)) affected.addAll(linked.get(key));
            while (!pending.isEmpty()) {
                for (var user : users.getOrDefault(pending.remove(), List.of())) {
                    var key = new ClaimAt(user);
                    affected.addAll(linked.getOrDefault(key, Set.of(user)));
                    if (visited.add(key)) pending.add(key);
                }
            }
        }
    }

    /** Replay on load, so reviews cannot reference omitted evidence or another conjecture's IDs. */
    private static final class Index {
        private final Set<Source> links = new LinkedHashSet<>();
        private final Map<UUID, Evidence> findings = new HashMap<>();
        private final Map<UUID, Review> reviews = new HashMap<>();
        private final Set<UUID> ids;
        private Attempt attempt;

        Index(Page page) throws IOException {
            this(page, new LinkedHashSet<>());
        }

        Index(Page page, Set<UUID> ids) throws IOException {
            this.ids = ids;
            for (Item item : page.history) apply(item);
        }

        void apply(Item item) throws IOException {
            if (!ids.add(item.id)) throw new IOException("记录编号重复");
            switch (item.change) {
                case Attempt work -> attempt = work;
                case Link link -> links.add(link.source);
                case Evidence evidence -> {
                    if (evidence.source() != null && !links.contains(evidence.source())) {
                        throw new IOException("请先关联本命题与该版稿件");
                    }
                    findings.put(item.id, evidence);
                }
                case Review review -> {
                    if (!findings.containsKey(review.evidenceId)) throw new IOException("证据不属于此命题");
                    reviews.put(review.evidenceId, review);
                }
            }
        }
    }

    private static Page requirePage(Map<UUID, Page> shelf, UUID id) throws IOException {
        Page page = shelf.get(id);
        if (page == null) throw new IOException("未登记该猜想");
        return page;
    }

    private void prepareDirectory() throws IOException {
        try {
            RecoveryFiles.attributes(directory);
        } catch (NoSuchFileException absent) {
            Files.createDirectories(directory);
        }
        if (!RecoveryFiles.attributes(directory).isDirectory()) {
            throw new IOException("请核对本地猜想簿目录");
        }
    }

    private record Archive(int schema, List<Page> pages) {}

    private Map<UUID, Page> read() throws IOException {
        var shelf = new LinkedHashMap<UUID, Page>();
        Archive archive;
        try {
            archive = BOOK.readValue(RecoveryFiles.read(file), Archive.class);
        } catch (NoSuchFileException absent) {
            return shelf;
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机可用内存不足，无法完整读取猜想簿。", unavailable);
        }
        if (archive == null || archive.schema != 1 || archive.pages == null) throw new IOException("无效的猜想簿");
        // Restored pages must not reuse a previous edition's evidence identity or its reviews.
        var itemIds = new LinkedHashSet<UUID>();
        for (var page : archive.pages) {
            if (page == null || page.parent != null && !shelf.containsKey(page.parent)
                    || shelf.putIfAbsent(page.id, page) != null) throw new IOException("猜想版本关系损坏");
            new Index(page, itemIds);
        }
        return shelf;
    }

    @FunctionalInterface
    private interface Edit<T> { T apply(Map<UUID, Page> shelf) throws IOException; }

    private <T> T write(Edit<T> edit) throws IOException {
        prepareDirectory();
        try (var channel = FileChannel.open(directory.resolve("book.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("猜想簿正由其他会话编辑");
            var shelf = read();
            var before = List.copyOf(shelf.values());
            T result = edit.apply(shelf);
            var pages = List.copyOf(shelf.values());
            if (pages.equals(before)) return result;
            Path next = Files.createTempFile(directory, "book-", ".tmp");
            try {
                try (var output = Files.newOutputStream(next, WRITE, NOFOLLOW_LINKS)) {
                    BOOK.writeValue(output, new Archive(1, pages));
                }
                Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(next);
            }
            return result;
        } catch (OverlappingFileLockException busy) {
            throw new IOException("猜想簿正由其他会话编辑", busy);
        }
    }
}
