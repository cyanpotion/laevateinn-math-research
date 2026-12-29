package com.xenoamess.cyan_potion.laevateinn.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.crosspaper.SearchDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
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
        paper(id, edition, id, claims);
    }

    private void paper(String id, int edition, String source, Claim... claims) throws Exception {
        var paper = root.resolve(id);
        var records = new ArrayList<Map<String, Object>>();
        String hash = "";
        for (int i = 1; i <= edition; i++) {
            Path archive = Files.createDirectories(paper.resolve("editions/v%03d".formatted(i))).resolve("main.tex");
            Files.writeString(archive, source + " — " + i);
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

    @Test void deskFindsWrappedClaimsAndDomainLabelsWithoutWeakeningProofConditions() throws Exception {
        String premise = "k\t≥\u00a02";
        paper("A", 1, claim(L3, "A longest\r\n  path in Ｔ has  n² ≥ k vertices.",
                List.of(premise), Status.PROVED, "a", 5));
        Path game = Path.of(".");
        var notebook = new Notebook(game, root.resolve("profile"), root);
        String form = SearchDesk.template(notebook, "A", 1, game, root).replace("类型=全文", "类型=结论卡");
        for (String query : List.of("longest path in T", "n²≥k", "k ≥ 2", "Graph   Theory")) {
            String report = SearchDesk.save(notebook, "A", 1, game, root, form.replace("词句=", "词句=" + query));
            assertTrue(report.contains("结论 L3 · p.5"), report);
        }
        var index = index("A");
        for (String query : List.of("n2≥k", "n²>k", "n²≤k", "longestpath", "\u00a0")) {
            assertTrue(index.search(new Query(query, "A", "", Set.of(), "")).isEmpty(), query);
        }
        var hit = index.search(new Query("graph theory", "A", "Graph  Theory", Set.of(), "k≥2")).getFirst();
        assertEquals("学科领域", hit.match());
        assertEquals(Map.of(premise, MISSING), hit.entry().claim().compare(Map.of("k≥2", SATISFIED)));
    }

    @Test void sameNameAcrossPapersAndEditionsKeepsEachPinnedUseDistinct() throws Exception {
        var other = new Key("D", "L3");
        paper("A", 1, proved(L3));
        var first = pin(index("A"), L3);
        paper("A", 2, proved(L3));
        paper("D", 1, proved(other));
        var sources = index("A", "D");
        var second = pin(sources, L3);
        var namesake = pin(sources, other);
        assertEquals(first.fingerprint(), namesake.fingerprint());
        assertEquals(first.fingerprint(), second.fingerprint());
        Use old = use(first, "p.1"), current = use(second, "p.2"), independent = use(namesake, "p.3");
        paper("B", 1, proved(C2, old, current, independent));
        var all = index("D", "B", "A");
        assertEquals(2, all.search(new Query("Tree.L3", "", "", Set.of(), "")).size());
        assertEquals(List.of(new Link(C2, old)), all.usersAt(first));
        assertEquals(List.of(new Link(C2, current)), all.usersAt(second));
        assertEquals(List.of(new Link(C2, independent)), all.usersAt(namesake));
        assertTrue(all.review().isEmpty());
        var revoked = index("D", "B");
        assertEquals(List.of(new Link(C2, old)), revoked.usersAt(first));
        assertEquals(Map.of(new Link(C2, old), Reason.UNAVAILABLE, new Link(C2, current), Reason.UNAVAILABLE),
                revoked.review());
    }

    @Test void importedPdfStubCannotBackAnIdenticallyNamedResultOrSatisfyItsConsumers() throws Exception {
        paper("A", 1, proved(L3));
        var valid = pin(index("A"), L3);
        Path game = Path.of(".");
        var notebook = new Notebook(game, root.resolve("profile"), root);
        var pdf = Files.write(root.resolve("A.pdf"), PaperPdf.draft("Other work", "A different question."));
        var imported = notebook.importPdf(pdf);
        var namesake = new Key(imported.id(), L3.claimId());
        byte[] stub = Files.readAllBytes(imported.versions().getFirst().source());
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(stub));
        var manifest = new Manuscript(imported.id(), 1, hash, List.of(proved(namesake)));
        notebook.store().saveEvidence(imported.id(), "research/claims.json", JSON.writeValueAsBytes(manifest));

        Use invalid = use(new Pin(namesake, 1, valid.fingerprint()), "p.2");
        paper("B", 1, proved(C2, use(valid, "p.1"), invalid));
        var rebuilt = index(imported.id(), "A", "B");
        assertEquals(List.of(valid), rebuilt.search(new Query("Tree.L3", "", "", Set.of(), ""))
                .stream().map(hit -> hit.entry().pin()).toList());
        assertTrue(rebuilt.unavailable().containsKey(imported.id()));
        assertEquals(Map.of(new Link(C2, invalid), Reason.UNAVAILABLE), rebuilt.review());
        String report = SearchDesk.save(notebook, "A", 1, game, root, "类型=结论卡\n词句=Tree.L3\n范围=书架");
        assertTrue(report.contains("命中 1 处") && report.contains("跳过 1 版"), report);
    }

    @Test void isolatesRealCyclesFromDownstreamUsesAndIndependentCitations() throws Exception {
        paper("A", 1, proved(L3), proved(L4));
        paper("B", 1, proved(C2));
        var before = index("A", "B");
        Use self = use(pin(before, L3), "p.1");
        Use downstream = use(pin(before, L3), "p.2");
        Use downstreamAgain = use(pin(before, C2), "p.3");
        Use incidental = new Use(pin(before, C2), Purpose.CITATION, "p.4", Map.of(), "");
        paper("A", 2, proved(L3, self, incidental), proved(L4, incidental));
        paper("B", 2, proved(C2, downstream));
        paper("C", 1, proved(C3, downstreamAgain));
        var loop = index("A", "B", "C");
        assertEquals(Map.of(new Link(L3, self), Reason.CIRCULAR_CHAIN, new Link(C2, downstream), Reason.UPSTREAM,
                new Link(C3, downstreamAgain), Reason.UPSTREAM), loop.review());
        assertFalse(loop.search(new Query("L4", "A", "", Set.of(), "")).getFirst().needsReview());
    }

    @Test void indexesAnEntireStatementBeyondTheDefaultJsonStringLimit() throws Exception {
        var longClaim = claim(L3, "X".repeat(21_000_000) + " equals itself.", List.of(), Status.UNCHECKED, "a", 1);
        paper("A", 1, longClaim);
        var entry = index("A").find(L3).orElseThrow();
        assertTrue(longClaim.equals(entry.claim()), "Registration changed while indexing a long statement");
    }

    @Test void indexesEveryRegisteredClaimAndTracesALongChainBeyondTheOldCollectionBudget() throws Exception {
        var claims = new Claim[30_000];
        var previous = new Pin(new Key("prior", "unavailable"), 1, "b".repeat(64));
        for (int i = 0; i < claims.length; i++) {
            claims[i] = proved(new Key("A", "R" + i), use(previous, "proof of R" + i));
            previous = claims[i].pin("A", 1);
        }
        String source = "Theorem. Each path has an ordered list of edges. ".repeat(3) + "\n";
        paper("A", 1, source.repeat(claims.length), claims);
        assertTrue(Files.size(root.resolve("A/editions/v001/main.tex")) > 4L * 1024 * 1024);
        assertTrue(Files.size(root.resolve("A/research/claims.json")) > 16L * 1024 * 1024);
        paper("B", 1, proved(C2));
        var index = index("A", "B");
        assertTrue(index.unavailable().isEmpty(), index.unavailable()::toString);
        assertTrue(index.find(C2).isPresent());
        assertEquals(claims.length, index.search(new Query("", "A", "", Set.of(), "")).size());
        assertEquals(previous, pin(index, previous.key()));
        assertEquals(claims.length, index.review().size());
        assertThrows(UnsupportedOperationException.class, index.review()::clear);
        assertThrows(UnsupportedOperationException.class, index.uses(previous.key())::clear);
        assertThrows(UnsupportedOperationException.class, index.usersAt(claims[0].uses().getFirst().source())::clear);
        for (int i = 0; i < claims.length; i++) {
            var consumer = new Key("A", claims[i].id());
            var link = new Link(consumer, claims[i].uses().getFirst());
            assertEquals(i == 0 ? Reason.UNAVAILABLE : Reason.UPSTREAM, index.review().get(link));
            assertEquals(List.of(link), index.uses(consumer));
            assertEquals(List.of(link), index.usersAt(link.use().source()));
        }
    }

    @Test void refusesOversizedInputsWithoutSuppressingOtherApprovedPapers() throws Exception {
        paper("A", 1, proved(L3));
        Files.writeString(root.resolve("A/research/claims.json"), " ".repeat(2 * 1024 * 1024),
                java.nio.file.StandardOpenOption.APPEND);
        paper("B", 1, proved(C2));
        var index = index("A", "B");
        assertTrue(index.unavailable().containsKey("A"));
        assertTrue(index.find(L3).isEmpty());
        assertTrue(index.find(C2).isPresent());
    }

    @Test void aThousandUnavailableGrantsCannotHideTheLastApprovedPaperOrGrantAccessToAnother() throws Exception {
        var approved = new HashSet<String>();
        for (int i = 0; i < 1_000; i++) approved.add("paper-" + i);
        var last = new Key("z-last", "R1001");
        approved.add(last.paperId());
        paper(last.paperId(), 1, proved(last));
        paper("A", 1, proved(L3));

        var index = KnowledgeIndex.rebuild(new PaperStore(root), RULES, approved);
        var hits = index.search(new Query("Longest path", "", "", Set.of(), ""));
        assertEquals(List.of(last), hits.stream().map(hit -> hit.entry().pin().key()).toList());
        assertEquals(proved(last).pin(last.paperId(), 1), pin(index, last));
        assertTrue(index.find(L3).isEmpty());
        approved.remove(last.paperId());
        assertEquals(approved, index.unavailable().keySet());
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

    private Path interruptManifestCommit(boolean hasPrior) throws Exception {
        var store = new PaperStore(root);
        var paper = store.create("A", "Tree paths").directory();
        var source = store.saveDraft("A", "Tree paths", null).versions().getFirst().source();
        var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(source)));
        String path = "research/claims.json";
        if (hasPrior) {
            var prior = new Manuscript("A", 1, hash, List.of(proved(L3)));
            store.saveEvidence("A", path, JSON.writeValueAsBytes(prior));
        }
        byte[] candidate = JSON.writeValueAsBytes(new Manuscript("A", 1, hash, List.of(proved(L4))));
        var lock = Files.createFile(paper.resolve(".git/refs/heads/master.lock"));
        try {
            assertThrows(IOException.class, () -> store.saveEvidence("A", path, candidate));
        } finally {
            Files.delete(lock);
        }
        assertArrayEquals(candidate, Files.readAllBytes(paper.resolve(path)));
        return paper;
    }

    @Test void failedFirstCommitLeavesNoClaimInCrossPaperSearch() throws Exception {
        interruptManifestCommit(false);
        var failed = index("A");
        assertEquals("未登记结论清单", failed.unavailable().get("A"));
        assertTrue(failed.find(L4).isEmpty());
        assertTrue(failed.search(new Query("Tree.L4", "", "", Set.of(), "")).isEmpty());
    }

    @Test void interruptedReplacementUsesOnlyThePriorSingleLinkManifest() throws Exception {
        Path paper = interruptManifestCommit(true);
        var prior = index("A");
        assertEquals(proved(L3), prior.find(L3).orElseThrow().claim());
        assertTrue(prior.find(L4).isEmpty());
        var dependency = use(pin(prior, L3), "p.3");
        paper("B", 1, proved(C2, dependency));
        assertTrue(index("A", "B").review().isEmpty());

        Files.createLink(root.resolve("aliased-record"), paper.resolve(".local/evidence-prior"));
        var invalid = index("A", "B");
        assertTrue(invalid.find(L3).isEmpty());
        assertTrue(invalid.find(L4).isEmpty());
        assertEquals(Reason.UNAVAILABLE, invalid.review().get(new Link(C2, dependency)));
    }

    @Test void externalHardLinkedManifestCannotExposeWithdrawnNotesOrSupplyAProof() throws Exception {
        paper("A", 1, proved(L3));
        var dependency = use(pin(index("A"), L3), "p.6");
        paper("B", 1, proved(C2, dependency));
        Path manifest = root.resolve("A/research/claims.json");
        Path privateCopy = Files.createDirectories(root.resolve("private")).resolve("notes.json");
        Files.move(manifest, privateCopy);
        Files.createLink(manifest, privateCopy);

        var after = index("A", "B");
        assertTrue(after.unavailable().containsKey("A"));
        assertTrue(after.find(L3).isEmpty());
        assertTrue(after.search(new Query("Tree.L3", "", "", Set.of(), "")).isEmpty());
        assertEquals(Reason.UNAVAILABLE, after.review().get(new Link(C2, dependency)));
        assertTrue(after.search(new Query("C2", "", "", Set.of(), "")).getFirst().needsReview());
        assertTrue(Files.isSameFile(privateCopy, manifest));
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
