package com.xenoamess.cyan_potion.laevateinn.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex.*;
import static com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex.Alignment.*;
import static org.junit.jupiter.api.Assertions.*;

class KnowledgeIndexTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final RuleLoader RULES = new RuleLoader(Path.of("math_research_public"));
    private static final Key L3 = new Key("A", "L3");
    private static final Key L4 = new Key("A", "L4");
    private static final Key C2 = new Key("B", "C2");
    private static final Key C3 = new Key("C", "C3");
    private static final String POSITIVE = "n > 0";
    @TempDir Path root;

    private static Claim claim(Key key, String statement, List<String> limits, Status status, String proof,
                               int page, Use... uses) {
        return new Claim(key.claimId(), "Tree." + key.claimId(), "graph theory", statement, limits, status,
                "decomposition", List.of("最长路", "diam(T)"), List.of("p." + page, "Appendix A"),
                new Evidence("p." + page, "reviewer", proof.repeat(64)), List.of(uses));
    }

    private static Claim proved(Key key, Use... uses) {
        return claim(key, "Longest path " + key.claimId(), List.of(), Status.PROVED, "a", 1, uses);
    }

    private static Use use(Pin source, String site) {
        return new Use(source, Purpose.RESULT, site, Map.of(), "review-1");
    }

    private void paper(String id, int edition, Claim... claims) throws Exception {
        var paper = root.resolve(id);
        var records = new ArrayList<Map<String, Object>>();
        String hash = "";
        for (int i = 1; i <= edition; i++) {
            Path archive = Files.createDirectories(paper.resolve("editions/v%03d".formatted(i))).resolve("main.tex");
            Files.writeString(archive, id + " — " + i);
            hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(archive)));
            records.add(Map.of("number", i, "sourceSha256", hash));
        }
        Files.write(paper.resolve("paper.json"), JSON.writeValueAsBytes(Map.of("schema", 1, "title", id,
                "paper_id", id, "versions", records)));
        Path research = Files.createDirectories(paper.resolve("research"));
        Files.write(research.resolve("claims.json"), JSON.writeValueAsBytes(
                new Manuscript(id, edition, hash, List.of(claims))));
    }

    private KnowledgeIndex index(String... allowed) throws IOException {
        return KnowledgeIndex.rebuild(new PaperStore(root), RULES, Set.of(allowed));
    }

    private static Pin pin(KnowledgeIndex index, Key key) {
        return index.find(key).orElseThrow().pin();
    }

    @Test void watchesOnlyTheAffectedChainAndRetainsUseSites() throws Exception {
        paper("A", 1, proved(L3), proved(L4));
        var a = index("A");
        var original = pin(a, L3);
        paper("B", 1, proved(C2, use(original, "p.3")));
        var b = index("A", "B");
        paper("C", 1, proved(C3, use(pin(b, C2), "Section 2")),
                proved(new Key("C", "C4"), use(pin(a, L4), "Table 2")));
        var before = index("A", "B", "C");
        assertTrue(before.review().isEmpty());
        assertEquals(before.users(L3), before.uses(C2));
        byte[] submitted = Files.readAllBytes(root.resolve("B/research/claims.json"));

        paper("A", 2, claim(L3, "Longest path L3", List.of(POSITIVE), Status.PROVED, "a", 1), proved(L4));
        var after = index("A", "B", "C");
        assertEquals(2, after.review().size());
        assertEquals(Reason.CHANGED, after.review().get(new Link(C2, use(original, "p.3"))));
        assertEquals(Reason.UPSTREAM, after.review().get(new Link(C3, use(pin(b, C2), "Section 2"))));
        assertArrayEquals(submitted, Files.readAllBytes(root.resolve("B/research/claims.json")));
        assertEquals(original, pin(before, L3));
        assertTrue(after.search(new Query("C3", "C", "", Set.of(), "")).getFirst().needsReview());

        paper("B", 2, proved(C2, new Use(pin(after, L3), Purpose.RESULT, "p.3",
                Map.of(POSITIVE, SATISFIED), "proof-chain-review-2")));
        assertTrue(index("A", "B", "C").review().isEmpty());
    }

    @Test void pageMovesPreservePinsButNewEvidenceRequiresReview() throws Exception {
        paper("A", 1, proved(L3));
        var initial = pin(index("A"), L3);
        paper("B", 1, proved(C2, use(initial, "p.3")));
        paper("A", 2, claim(L3, "Longest path L3", List.of(), Status.PROVED, "a", 12));
        var next = index("A", "B");
        assertTrue(next.review().isEmpty());
        assertEquals("p.12", next.find(L3).orElseThrow().claim().locations().getFirst());
        paper("A", 3, claim(L3, "Longest path L3", List.of(), Status.PROVED, "b", 12));
        assertEquals(Reason.CHANGED, index("A", "B").review().get(new Link(C2, use(initial, "p.3"))));
    }

    @Test void checksPremisesExactlyAndSearchesTerminologyWithReasons() throws Exception {
        var claim = claim(L3, "P ∩ Q ≠ ∅", List.of(POSITIVE, "T finite"), Status.PROVED, "c", 5);
        paper("A", 1, claim);
        var a = index("A");
        assertEquals(Map.of(POSITIVE, MISSING, "T finite", OPEN), claim.compare(Map.of("T finite", OPEN)));
        var use = new Use(pin(a, L3), Purpose.RESULT, "p.4", Map.of(POSITIVE, OPPOSED, "T finite", SATISFIED), "a");
        paper("B", 1, proved(C2, use));
        var ab = index("A", "B");
        assertEquals(Reason.PREMISES, ab.review().get(new Link(C2, use)));
        var result = ab.search(new Query("DIAM(T)", "A", "Graph Theory", Set.of(Status.PROVED), POSITIVE));
        assertEquals(1, result.size());
        assertEquals("别名 · diam(T)", result.getFirst().match());
        assertEquals("原文陈述", ab.search(new Query("∩", "", "", Set.of(), "")).getFirst().match());
        assertTrue(ab.search(new Query("", "", "", Set.of(Status.REFUTED), "")).isEmpty());
        assertEquals(RULES.snapshot(1, RuleLoader.Role.COORDINATOR).digest(), ab.rulesDigest());
    }

    @Test void flagsCircularChainsWithoutConfusingIndependentReproofs() throws Exception {
        paper("A", 1, proved(L3));
        paper("B", 1, proved(C2));
        var first = index("A", "B");
        paper("A", 2, proved(L3, use(pin(first, C2), "p.5")));
        paper("B", 2, proved(C2, use(pin(first, L3), "p.6")));
        paper("C", 1, proved(C3, new Use(pin(first, C2), Purpose.REPROVED, "p.1", Map.of(), "")));
        var loop = index("A", "B", "C");
        assertEquals(2, loop.review().size());
        assertTrue(loop.review().values().stream().allMatch(r -> r == Reason.CIRCULAR_CHAIN));
        assertEquals(2, loop.users(C2).size());
    }

    @Test void lostAccessOrInvalidSourcesRetainOnlyConsumerReference() throws Exception {
        paper("A", 1, proved(L3));
        var use = use(pin(index("A"), L3), "p.6");
        paper("B", 1, proved(C2, use));
        var revoked = index("B");
        assertTrue(revoked.find(L3).isEmpty());
        assertTrue(revoked.unavailable().isEmpty());
        assertEquals(Reason.UNAVAILABLE, revoked.review().get(new Link(C2, use)));
        Files.writeString(root.resolve("A/editions/v001/main.tex"), "externally changed");
        assertTrue(index("A").unavailable().containsKey("A"));
        paper("A", 1, proved(L4), proved(L3), proved(L3));
        assertTrue(index("A").find(L4).isEmpty());
        Files.writeString(root.resolve("A/research/claims.json"), "{\"claims\":[{\"id\":\"L3\"}]}");
        assertTrue(index("A").unavailable().containsKey("A"));
        assertThrows(IOException.class, () -> KnowledgeIndex.rebuild(new PaperStore(root),
                new RuleLoader(root.resolve("missing")), Set.of("B")));
    }

    @Test void observationRefutationAndUnreviewedProofCannotBeAdoptedDirectly() throws Exception {
        for (Status status : Status.values()) {
            paper("A", 1, claim(L3, "P", List.of(), status, "b", 2));
            var use = new Use(pin(index("A"), L3), Purpose.RESULT, "p.7", Map.of(), "");
            paper("B", 1, proved(C2, use));
            assertEquals(status == Status.PROVED ? Reason.UNREVIEWED : Reason.NOT_PROVED,
                    index("A", "B").review().get(new Link(C2, use)));
        }
    }

    @Test void rejectsUnboundManuscriptsAndNeverReadsFollowingEditionsAsThePinnedOne() throws Exception {
        paper("A", 1, proved(L3));
        var source = root.resolve("A/research/claims.json");
        byte[] old = Files.readAllBytes(source);
        var previous = pin(index("A"), L3);
        paper("A", 2, proved(L3));
        var current = pin(index("A"), L3);
        paper("B", 1, proved(C2, use(previous, "p.1")));
        Files.write(source, old);
        var gap = index("A", "B");
        assertTrue(gap.find(L3).isEmpty());
        assertEquals(Reason.UNAVAILABLE, gap.review().get(new Link(C2, use(previous, "p.1"))));

        paper("A", 1, proved(L3));
        var future = use(current, "p.1");
        paper("B", 1, proved(C2, future));
        assertEquals(Reason.CHANGED, index("A", "B").review().get(new Link(C2, future)));
        Files.delete(source);
        assertTrue(index("A").unavailable().containsKey("A"));
        assertTrue(index().unavailable().isEmpty());
    }
}
