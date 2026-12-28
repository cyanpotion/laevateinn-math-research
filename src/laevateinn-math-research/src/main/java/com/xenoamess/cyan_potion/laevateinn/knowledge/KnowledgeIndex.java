package com.xenoamess.cyan_potion.laevateinn.knowledge;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Read-only local lookup for one player's current collection and explicit reading grants.
 * Rebuild on a grant, collection or manuscript change and discard the old instance. Nothing
 * here authorizes disclosure, edits another paper, or certifies a mathematical result.
 */
public final class KnowledgeIndex {
    private static final String PATH = "research/claims.json";
    private static final int MAX_PAPERS = 1_000;
    private static final int EXCESS_PADDING_BYTES = 2 * 1024 * 1024;
    private static final Pattern PAPER_ID = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build();

    /** Labels reported by the source, including non-proofs. */
    public enum Status { PROVED, CONJECTURE, OBSERVATION, REFUTED, STALE, UNCHECKED }

    /** Only RESULT means that the consumer's proof actually assumes the source result. */
    public enum Purpose { RESULT, REPROVED, ANALOGY, QUESTION, CITATION }

    /** Assessment supplied by a reviewer for a specific source premise. */
    public enum Alignment { SATISFIED, MISSING, OPPOSED, OPEN }

    /** Reasons to inspect a particular dependency at its use site. */
    public enum Reason { UNAVAILABLE, CHANGED, NOT_PROVED, PREMISES, UNREVIEWED, CIRCULAR_CHAIN, UPSTREAM }

    /** Source and claim identity independent of paper title or page. */
    public record Key(String paperId, String claimId) {
        public Key {
            check(PAPER_ID.matcher(paperId).matches() && !claimId.isBlank());
        }
    }

    /** Archived source edition and the fingerprint of the exact claim and its proof evidence. */
    public record Pin(Key key, int edition, String fingerprint) {
        public Pin {
            check(edition > 0 && SHA256.matcher(fingerprint).matches());
        }
    }

    /**
     * Stored on the consumer only. The review reference identifies the local check of the
     * source, permissions and proof chain. An empty reference remains pending.
     */
    public record Use(Pin source, Purpose purpose, String site,
                      Map<String, Alignment> conditions, String review) {
        public Use {
            check(!site.isBlank());
            conditions = Map.copyOf(conditions);
        }
    }

    /** Location and producer are descriptive text, never paths to follow or commands to run. */
    public record Evidence(String location, String producer, String sha256) {
        public Evidence {
            check(!location.isBlank() && !producer.isBlank() && SHA256.matcher(sha256).matches());
        }
    }

    /**
     * Normalized local claim row. Keep target for the Lean mapping, empty for unmapped rows.
     * Statement includes definitions, quantifiers, parameter ranges and boundaries.
     */
    public record Claim(String id, String target, String field, String statement, List<String> premises,
                        Status status, String method, List<String> aliases, List<String> locations,
                        Evidence evidence, List<Use> uses) {
        public Claim {
            check(!id.isBlank() && !statement.isBlank() && !locations.isEmpty());
            premises = List.copyOf(premises);
            aliases = List.copyOf(aliases);
            locations = List.copyOf(locations);
            uses = List.copyOf(uses);
            check(locations.stream().noneMatch(String::isBlank) && premises.stream().noneMatch(String::isBlank)
                    && new HashSet<>(premises).size() == premises.size());
        }

        /** Use the same content fingerprint for registration and a local dependency on this row. */
        public Pin pin(String paperId, int edition) throws IOException {
            // Moving a proof or changing a search alias does not change its mathematical content.
            var content = JSON.writeValueAsBytes(List.of(statement, target, status,
                    method, new TreeSet<>(premises), evidence.sha256));
            return new Pin(new Key(paperId, id), edition, digest(content));
        }

        /** Align by exact premise. An unmentioned condition is never silently satisfied. */
        public Map<String, Alignment> compare(Map<String, Alignment> assessed) {
            var result = new LinkedHashMap<String, Alignment>();
            for (String premise : premises) result.put(premise, assessed.getOrDefault(premise, Alignment.MISSING));
            return java.util.Collections.unmodifiableMap(result);
        }
    }

    /** JSON representation of a consumer's research/claims.json, bound to an archived main.tex. */
    public record Manuscript(String paperId, int edition, String sourceSha256, List<Claim> claims) {
        public Manuscript {
            claims = List.copyOf(claims);
            check(edition > 0 && SHA256.matcher(sourceSha256).matches());
        }
    }

    /** Current source with a stable pin to copy into the consuming paper's Use record. */
    public record Entry(Pin pin, Claim claim) {}

    /** One consumer and the exact record used at one location. */
    public record Link(Key consumer, Use use) {}

    /** Search result with the matching field and any unresolved dependency alerts. */
    public record Hit(Entry entry, String match, boolean needsReview) {}

    /** Empty text fields and an empty status set each mean no filter. */
    public record Query(String text, String paperId, String field, Set<Status> statuses, String premise) {
        public Query {
            statuses = Set.copyOf(statuses);
        }
    }

    private final Map<Key, Entry> entries = new LinkedHashMap<>();
    private final Map<Key, List<Link>> incoming = new HashMap<>();
    private final Map<Pin, List<Link>> pinned = new HashMap<>();
    private final Map<Key, List<Link>> outgoing = new HashMap<>();
    private final Map<Link, Reason> alerts = new LinkedHashMap<>();
    private final Set<Key> affected = new HashSet<>();
    private final Map<String, String> unavailable = new LinkedHashMap<>();
    private final String rulesDigest;

    private KnowledgeIndex(String rulesDigest) {
        this.rulesDigest = rulesDigest;
    }

    /**
     * Rebuild from specifically approved paper IDs. Only the registered, latest archived
     * edition is indexed. No previous cache, profile, blind-review data or network is consulted.
     */
    public static KnowledgeIndex rebuild(PaperStore store, RuleLoader rules, Set<String> permitted) throws IOException {
        if (permitted.size() > MAX_PAPERS) throw new IOException("每次最多检索 " + MAX_PAPERS + " 篇获准论文");
        var snapshot = rules.snapshot(1, RuleLoader.Role.COORDINATOR);
        if (!snapshot.paths().containsAll(List.of("docs/research/ITERATION_PROTOCOL.md",
                "docs/research/Research_Storage.md"))) {
            throw new IOException("缺少跨论文复用规范");
        }
        var index = new KnowledgeIndex(snapshot.digest());
        for (String paper : new TreeSet<>(permitted)) {
            try {
                var registered = store.open(paper);
                // A failed Git commit leaves the candidate at PATH. PaperStore selects the published
                // record (or its absence). Reassess available memory as earlier papers enter the index.
                var evidence = store.readEvidence(paper, PATH, Formalization.readBudget());
                if (evidence.isEmpty()) {
                    index.unavailable.put(paper, "未登记结论清单");
                    continue;
                }
                Manuscript manifest = manifest(evidence.get());
                if (manifest == null || !paper.equals(manifest.paperId)
                        || manifest.edition != registered.versions().size()) {
                    index.unavailable.put(paper, "稿件与清单版本不一致");
                    continue;
                }
                String source = store.readVersion(paper, manifest.edition, Formalization.readBudget());
                // Every PDF import shares a dummy main.tex. Its digest cannot identify the actual paper.
                if (source.startsWith("% Read-only PDF import.")) {
                    index.unavailable.put(paper, "导入的 PDF 缺少可核对的稿源，请按页查阅原文");
                    continue;
                }
                if (!manifest.sourceSha256.equals(digest(source.getBytes(StandardCharsets.UTF_8)))
                        || !registered.equals(store.open(paper))) {
                    index.unavailable.put(paper, "稿件与清单版本不一致");
                    continue;
                }
                index.register(manifest);
            } catch (IOException | IllegalArgumentException failed) {
                index.unavailable.put(paper, "稿件或结论清单无法核对");
            }
        }
        index.trace();
        return index;
    }

    private static Manuscript manifest(byte[] data) throws IOException {
        // Keep rejecting megabytes of empty padding without counting any of the actual claims.
        int start = 0, end = data.length;
        while (start < end && Character.isWhitespace(data[start])) start++;
        while (end > start && Character.isWhitespace(data[end - 1])) end--;
        if (data.length - (end - start) >= EXCESS_PADDING_BYTES) throw new IOException();
        return JSON.readValue(data, Manuscript.class);
    }

    private void register(Manuscript paper) throws IOException {
        var additions = new LinkedHashMap<Key, Entry>();
        for (var claim : paper.claims) {
            var pin = claim.pin(paper.paperId, paper.edition);
            check(additions.put(pin.key, new Entry(pin, claim)) == null);
        }
        entries.putAll(additions);
    }

    private static String digest(byte[] source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void check(boolean condition) {
        if (!condition) throw new IllegalArgumentException("结论编号、定位、前提或证据无效");
    }

    private void trace() {
        for (var item : entries.entrySet()) {
            Key consumer = item.getKey();
            for (Use use : item.getValue().claim.uses) {
                var link = new Link(consumer, use);
                Key source = use.source.key;
                outgoing.computeIfAbsent(consumer, k -> new ArrayList<>()).add(link);
                incoming.computeIfAbsent(source, k -> new ArrayList<>()).add(link);
                pinned.computeIfAbsent(use.source, k -> new ArrayList<>()).add(link);
                if (use.purpose != Purpose.RESULT) continue;
                Entry current = entries.get(source);
                if (current == null) {
                    alert(link, Reason.UNAVAILABLE);
                    continue;
                }
                if (use.source.edition > current.pin.edition
                        || !use.source.fingerprint.equals(current.pin.fingerprint)) {
                    alert(link, Reason.CHANGED);
                } else if (current.claim.status != Status.PROVED) {
                    alert(link, Reason.NOT_PROVED);
                } else if (use.conditions.size() != current.claim.premises.size()
                        || current.claim.premises.stream()
                        .anyMatch(premise -> use.conditions.get(premise) != Alignment.SATISFIED)) {
                    alert(link, Reason.PREMISES);
                } else if (use.review.isBlank()) {
                    alert(link, Reason.UNREVIEWED);
                }
            }
        }

        markCycles();
        // Visit affected claims once but keep every downstream use site, including diamonds.
        var ready = new ArrayDeque<>(affected);
        while (!ready.isEmpty()) {
            Key source = ready.removeFirst();
            for (var link : incoming.getOrDefault(source, List.of())) {
                if (link.use.purpose != Purpose.RESULT) continue;
                if (!affected.contains(link.consumer)) ready.add(link.consumer);
                alert(link, Reason.UPSTREAM);
            }
        }
    }

    // Iterative Kosaraju traversal. Only an edge inside a strongly connected component
    // closes a proof cycle. A result that merely invokes that component is downstream.
    private void markCycles() {
        record Visit(Key key, boolean exiting) {}
        var seen = new HashSet<Key>();
        var order = new ArrayDeque<Key>();
        var stack = new ArrayDeque<Visit>();
        for (Key start : entries.keySet()) {
            if (seen.contains(start)) continue;
            stack.push(new Visit(start, false));
            while (!stack.isEmpty()) {
                Visit visit = stack.pop();
                if (visit.exiting) {
                    order.push(visit.key);
                } else if (seen.add(visit.key)) {
                    stack.push(new Visit(visit.key, true));
                    for (Link link : outgoing.getOrDefault(visit.key, List.of())) {
                        Key next = link.use.source.key;
                        if (link.use.purpose == Purpose.RESULT && entries.containsKey(next) && !seen.contains(next)) {
                            stack.push(new Visit(next, false));
                        }
                    }
                }
            }
        }
        var component = new HashMap<Key, Key>();
        var todo = new ArrayDeque<Key>();
        for (Key start : order) {
            if (component.putIfAbsent(start, start) != null) continue;
            todo.push(start);
            while (!todo.isEmpty()) {
                for (Link link : incoming.getOrDefault(todo.pop(), List.of())) {
                    if (link.use.purpose != Purpose.RESULT) continue;
                    Key previous = component.putIfAbsent(link.consumer, start);
                    if (previous == null) todo.push(link.consumer);
                    if (previous == null || previous.equals(start)) alert(link, Reason.CIRCULAR_CHAIN);
                }
            }
        }
    }

    private void alert(Link link, Reason reason) {
        alerts.putIfAbsent(link, reason);
        affected.add(link.consumer);
    }

    /** Local rule provenance at rebuild. */
    public String rulesDigest() { return rulesDigest; }

    /** Missing, damaged and unbound records among the explicitly approved papers. */
    public Map<String, String> unavailable() { return Collections.unmodifiableMap(unavailable); }

    /** Fetch the current observed record for side-by-side comparison with the earlier pin. */
    public Optional<Entry> find(Key key) { return Optional.ofNullable(entries.get(key)); }

    /** References made by this conclusion, including non-proof uses. */
    public List<Link> uses(Key key) { return Collections.unmodifiableList(outgoing.getOrDefault(key, List.of())); }

    /** References to this conclusion, including non-proof uses. */
    public List<Link> users(Key key) { return Collections.unmodifiableList(incoming.getOrDefault(key, List.of())); }

    /** References pinned to this exact source edition, including older and unavailable sources. */
    public List<Link> usersAt(Pin pin) {
        return Collections.unmodifiableList(pinned.getOrDefault(pin, List.of()));
    }

    /** Structural review prompts. An empty result is not a verification receipt. */
    public Map<Link, Reason> review() { return Collections.unmodifiableMap(alerts); }

    /** Local substring lookup. A match never asserts equivalence of statements. */
    public List<Hit> search(Query query) {
        String text = searchText(query.text);
        String field = searchText(query.field);
        String premise = searchText(query.premise);
        // An invisible, non-empty phrase pasted into the desk must not become a request for every claim.
        if (text.isEmpty() && !query.text.isBlank()) return List.of();
        var hits = new ArrayList<Hit>();
        for (var row : entries.entrySet()) {
            var key = row.getKey();
            Claim claim = row.getValue().claim;
            if (!query.paperId.isEmpty() && !query.paperId.equals(key.paperId)
                    || !query.field.isEmpty() && (field.isEmpty() || !field.equals(searchText(claim.field)))
                    || !query.statuses.isEmpty() && !query.statuses.contains(claim.status)
                    || !query.premise.isBlank() && claim.premises.stream()
                    .noneMatch(p -> matches(p, premise))) continue;
            var reason = matchedField(claim, text);
            if (reason != null) hits.add(new Hit(row.getValue(), reason, affected.contains(key)));
        }
        return List.copyOf(hits);
    }

    private static String matchedField(Claim claim, String text) {
        if (text.isBlank()) return "符合筛选条件";
        if (matches(claim.id, text) || matches(claim.target, text)) return "结论编号或声明";
        if (matches(claim.statement, text)) return "原文陈述";
        if (matches(claim.method, text)) return "证明方法";
        for (String premise : claim.premises) if (matches(premise, text)) return "前提 · " + premise;
        for (String alias : claim.aliases) if (matches(alias, text)) return "别名 · " + alias;
        if (matches(claim.field, text)) return "学科领域";
        return null;
    }

    private static boolean matches(String value, String text) {
        return !text.isEmpty() && searchText(value).contains(text);
    }

    // Match the desk's line wrapping and full-width keyboard input only at lookup time.
    // Keep superscripts distinct and never use this representation in proof pins or premise checks.
    private static String searchText(String raw) {
        String value = Normalizer.normalize(raw, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        var result = new StringBuilder(value.length());
        boolean space = false;
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                space = true;
                continue;
            }
            if (cp >= 0xff01 && cp <= 0xff5e) cp -= 0xfee0;
            if (space && !result.isEmpty() && !tight(cp) && !tight(result.codePointBefore(result.length()))) {
                result.append(' ');
            }
            result.appendCodePoint(cp);
            space = false;
        }
        return result.toString();
    }

    private static boolean tight(int cp) {
        return Character.isIdeographic(cp) || "+-*/=<>≤≥≠≈±×÷∈∩∪_^()[]{}$".indexOf(cp) >= 0;
    }
}
