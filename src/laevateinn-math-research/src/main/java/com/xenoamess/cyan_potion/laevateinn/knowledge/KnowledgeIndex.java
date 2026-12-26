package com.xenoamess.cyan_potion.laevateinn.knowledge;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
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

/**
 * Read-only local lookup for one player's current collection and explicit reading grants.
 * Rebuild on a grant, collection or manuscript change and discard the old instance. Nothing
 * here authorizes disclosure, edits another paper, or certifies a mathematical result.
 */
public final class KnowledgeIndex {
    private static final String PATH = "research/claims.json";
    private static final JsonMapper JSON = JsonMapper.builder()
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
            check(paperId.matches("[A-Za-z0-9_-]{1,96}") && !claimId.isBlank());
        }
    }

    /** Archived source edition and the fingerprint of the exact claim and its proof evidence. */
    public record Pin(Key key, int edition, String fingerprint) {
        public Pin {
            check(edition > 0 && fingerprint.matches("[0-9a-f]{64}"));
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
            check(!location.isBlank() && !producer.isBlank() && sha256.matches("[0-9a-f]{64}"));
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
            check(edition > 0 && sourceSha256.matches("[0-9a-f]{64}"));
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
        var snapshot = rules.snapshot(1, RuleLoader.Role.COORDINATOR);
        if (!snapshot.paths().containsAll(List.of("docs/research/ITERATION_PROTOCOL.md",
                "docs/research/Research_Storage.md"))) {
            throw new IOException("缺少跨论文复用规范");
        }
        var index = new KnowledgeIndex(snapshot.digest());
        for (String paper : new TreeSet<>(permitted)) {
            try {
                var data = store.readEvidence(paper, PATH);
                if (data.isEmpty()) {
                    index.unavailable.put(paper, "未登记结论清单");
                    continue;
                }
                Manuscript manifest = JSON.readValue(data.get(), Manuscript.class);
                if (manifest == null || !paper.equals(manifest.paperId)
                        || manifest.edition != store.open(paper).versions().size()
                        || !manifest.sourceSha256.equals(digest(store.readVersion(paper, manifest.edition)
                        .getBytes(StandardCharsets.UTF_8)))) {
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

    private void register(Manuscript paper) throws IOException {
        var additions = new LinkedHashMap<Key, Entry>();
        for (var claim : paper.claims) {
            var key = new Key(paper.paperId, claim.id);
            // Moving a proof or changing a search alias does not change its mathematical content.
            var content = JSON.writeValueAsBytes(List.of(claim.statement, claim.target, claim.status,
                    claim.method, new TreeSet<>(claim.premises), claim.evidence.sha256));
            var pin = new Pin(key, paper.edition, digest(content));
            check(additions.put(key, new Entry(pin, claim)) == null);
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
        Map<Key, Integer> remaining = new HashMap<>();
        for (var item : entries.entrySet()) {
            Key consumer = item.getKey();
            for (Use use : item.getValue().claim.uses) {
                var link = new Link(consumer, use);
                Key source = use.source.key;
                outgoing.computeIfAbsent(consumer, k -> new ArrayList<>()).add(link);
                incoming.computeIfAbsent(source, k -> new ArrayList<>()).add(link);
                if (use.purpose != Purpose.RESULT) continue;
                Entry current = entries.get(source);
                if (current == null) {
                    alert(link, Reason.UNAVAILABLE);
                    continue;
                }
                remaining.merge(consumer, 1, Integer::sum);
                if (use.source.edition > current.pin.edition
                        || !use.source.fingerprint.equals(current.pin.fingerprint)) {
                    alert(link, Reason.CHANGED);
                } else if (current.claim.status != Status.PROVED) {
                    alert(link, Reason.NOT_PROVED);
                } else if (use.conditions.size() != current.claim.premises.size()
                        || current.claim.compare(use.conditions).values().stream()
                        .anyMatch(value -> value != Alignment.SATISFIED)) {
                    alert(link, Reason.PREMISES);
                } else if (use.review.isBlank()) {
                    alert(link, Reason.UNREVIEWED);
                }
            }
        }

        // Release direct prerequisites before their consumers. Each use carries the affected
        // paragraph, so a diamond preserves both paths without enumerating all possible walks.
        var ready = new ArrayDeque<Key>();
        for (Key key : entries.keySet()) if (!remaining.containsKey(key)) ready.add(key);
        while (!ready.isEmpty()) {
            Key source = ready.removeFirst();
            for (var link : incoming.getOrDefault(source, List.of())) {
                if (link.use.purpose != Purpose.RESULT) continue;
                if (affected.contains(source)) alert(link, Reason.UPSTREAM);
                if (remaining.merge(link.consumer, -1, Integer::sum) == 0) ready.add(link.consumer);
            }
        }
        // The residual graph contains each circular argument and all results resting on it.
        remaining.forEach((source, count) -> {
            if (count > 0) {
                for (var link : incoming.getOrDefault(source, List.of())) {
                    if (link.use.purpose == Purpose.RESULT) alert(link, Reason.CIRCULAR_CHAIN);
                }
            }
        });
    }

    private void alert(Link link, Reason reason) {
        alerts.putIfAbsent(link, reason);
        affected.add(link.consumer);
    }

    /** Local rule provenance at rebuild. */
    public String rulesDigest() { return rulesDigest; }

    /** Missing, damaged and unbound records among the explicitly approved papers. */
    public Map<String, String> unavailable() { return Map.copyOf(unavailable); }

    /** Fetch the current observed record for side-by-side comparison with the earlier pin. */
    public Optional<Entry> find(Key key) { return Optional.ofNullable(entries.get(key)); }

    /** References made by this conclusion, including non-proof uses. */
    public List<Link> uses(Key key) { return List.copyOf(outgoing.getOrDefault(key, List.of())); }

    /** References to this conclusion, including non-proof uses. */
    public List<Link> users(Key key) { return List.copyOf(incoming.getOrDefault(key, List.of())); }

    /** Structural review prompts. An empty result is not a verification receipt. */
    public Map<Link, Reason> review() { return Map.copyOf(alerts); }

    /** Local substring lookup. A match never asserts equivalence of statements. */
    public List<Hit> search(Query query) {
        var hits = new ArrayList<Hit>();
        for (var row : entries.entrySet()) {
            var key = row.getKey();
            Claim claim = row.getValue().claim;
            if (!query.paperId.isEmpty() && !query.paperId.equals(key.paperId)
                    || !query.field.isEmpty() && !query.field.equalsIgnoreCase(claim.field)
                    || !query.statuses.isEmpty() && !query.statuses.contains(claim.status)
                    || !query.premise.isBlank() && claim.premises.stream()
                    .noneMatch(p -> matches(p, query.premise))) continue;
            var reason = matchedField(claim, query.text);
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
        return null;
    }

    private static boolean matches(String value, String text) {
        return value.toLowerCase(Locale.ROOT).contains(text.strip().toLowerCase(Locale.ROOT));
    }
}
