package com.xenoamess.cyan_potion.laevateinn.conjecture;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.ideas.IdeaDesk;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ConjectureBookTest {
    @TempDir Path root;
    private final UUID id = UUID.randomUUID();
    private static final String CLAIM = "{\"claims\":[{\"id\":\"T1\",\"target\":\"Tree.Diameter\"}]}";
    private static final Statement TREE = new Statement("最长路径有公共边吗？", "任意两条最长路径都有一条公共边",
            "有限无权树，至少一条边", "研究员", "图论", "考察树的中心", "奇数直径呢？");

    private ConjectureBook book() {
        return new ConjectureBook(root.resolve("profile"), new PaperStore(root.resolve("papers")));
    }

    private Source bind(String paperId) throws IOException {
        var store = new PaperStore(root.resolve("papers"));
        store.create(paperId, "Local tree " + paperId);
        store.saveDraft(paperId, "Claim T1. Any two longest paths share an edge.", null);
        store.saveEvidence(paperId, "research/claims.json", CLAIM.getBytes(UTF_8));
        var source = book().source(paperId, 1, "Theorem 1", "T1");
        book().append(id, new Link(source));
        return source;
    }

    private static Review accept(Item item) {
        return new Review(item.id(), Decision.ACCEPT, "本机复核者", "已逐项核对该版命题与依据");
    }

    private static Counterexample star(Source source) {
        return new Counterexample(source, "四叶星形树", "有限连通无圈图，边权均为一", "两条最长路径交集只有顶点",
                "A–O–B 与 C–O–D 长度均为直径 2，共同边集为空");
    }

    @Test void twoPapersShareOneResultButPeerAndNewVersionRemainUntouched() throws Exception {
        var book = book();
        var original = book.register(id, TREE);
        var a = bind("A");
        var b = bind("B");
        var peer = root.resolve("papers/paper-B");
        var head = Files.readString(peer.resolve(".git/logs/HEAD"));
        var evidence = book.append(id, star(a));
        assertEquals(Status.UNEXPLORED, book.inspect(id).status());
        book.append(id, accept(evidence));
        assertEquals(Status.REFUTED, book.inspect(id).status());
        assertEquals(List.of(b), List.copyOf(book.inspect(id).needsReview()));
        assertEquals(head, Files.readString(peer.resolve(".git/logs/HEAD")));
        assertEquals(CLAIM, Files.readString(peer.resolve("research/claims.json")));

        var revised = new Statement(TREE.original(), TREE.precise(), TREE.conditions() + "，直径为奇数",
                TREE.author(), TREE.field(), TREE.motivation(), "证明所有直径都经过中心边");
        assertThrows(IOException.class, () -> book.register(id, revised));
        UUID next = UUID.randomUUID();
        book.register(next, revised, original.id(), "增加奇数直径条件");
        assertThrows(IOException.class, () -> book.append(next, accept(evidence)));
        assertEquals(Status.UNEXPLORED, book().inspect(next).status());
        assertEquals(Status.REFUTED, book().inspect(id).status());
        assertEquals(id, book().inspect(next).page().parent());
    }

    private static KnowledgeIndex.Claim result(String id, KnowledgeIndex.Use... uses) {
        return new KnowledgeIndex.Claim(id, "Tree." + id, "Trees", "Claim " + id, List.of(),
                KnowledgeIndex.Status.PROVED, "counting", List.of(), List.of("Theorem " + id),
                new KnowledgeIndex.Evidence("Appendix", "review", "a".repeat(64)), List.of(uses));
    }

    private static KnowledgeIndex.Use use(String paper, int edition, String claim, KnowledgeIndex.Purpose purpose) {
        var pin = new KnowledgeIndex.Pin(new KnowledgeIndex.Key(paper, claim), edition, "b".repeat(64));
        return new KnowledgeIndex.Use(pin, purpose, "Proof", Map.of(), "review");
    }

    private Source registerManifest(String paper, KnowledgeIndex.Claim... claims) throws Exception {
        var store = new PaperStore(root.resolve("papers"));
        store.create(paper, "Local tree " + paper);
        store.saveDraft(paper, "Tree example for " + paper, null);
        var source = book().source(paper, 1, "Theorem T1", "");
        var manifest = new KnowledgeIndex.Manuscript(paper, 1, source.manuscriptDigest(), List.of(claims));
        store.saveEvidence(paper, "research/claims.json", new ObjectMapper().writeValueAsBytes(manifest));
        var linked = book().source(paper, 1, source.locator(), "T1");
        book().append(id, new Link(linked));
        return linked;
    }

    @Test void aLargeRegisteredManifestKeepsItsLastClaimAndDependencyReviewable() throws Exception {
        var book = book();
        book.register(id, TREE);
        var claims = new KnowledgeIndex.Claim[10_001];
        for (int i = 0; i < claims.length - 1; i++) claims[i] = result("T" + (i + 1));
        claims[claims.length - 1] = result("T10001", use("A", 1, "T1", KnowledgeIndex.Purpose.RESULT));
        var first = registerManifest("A", claims);
        assertTrue(Files.size(root.resolve("papers/paper-A/research/claims.json")) > 2L * 1024 * 1024);
        var last = book.source("A", 1, "Theorem T10001", "T10001");
        assertNotEquals(first.claimDigest(), last.claimDigest());
        var counterexample = book.append(id, star(first));
        book.append(id, accept(counterexample));
        var reopened = book().inspect(id);
        assertTrue(reopened.unavailable().isEmpty());
        assertEquals(Set.of(first, last), reopened.needsReview());
    }

    @Test void aRefutationFlagsOnlyDependentResultsInLinkedEditionsUntilReviewIsWithdrawn() throws Exception {
        var book = book();
        book.register(id, TREE);
        var a = registerManifest("A", result("T1"));
        var b = registerManifest("B", result("T1"),
                result("L", use("A", 1, "T1", KnowledgeIndex.Purpose.RESULT)),
                result("T2", use("B", 1, "L", KnowledgeIndex.Purpose.RESULT)),
                result("T3", use("A", 1, "T1", KnowledgeIndex.Purpose.CITATION)),
                result("T4", use("A", 2, "T1", KnowledgeIndex.Purpose.RESULT)));
        var other = book.source("B", 1, "Theorem L", "L");
        var downstream = book.source("B", 1, "Theorem T2", "T2");
        Path linked = root.resolve("papers/paper-B/research/claims.json");
        byte[] before = Files.readAllBytes(linked);
        var example = book.append(id, star(a));
        assertTrue(book.inspect(id).needsReview().isEmpty());
        book.append(id, accept(example));
        var impact = book().inspect(id);
        assertEquals(Status.REFUTED, impact.status());
        assertEquals(Set.of(a, b, other, downstream), impact.needsReview());
        assertArrayEquals(before, Files.readAllBytes(linked));

        book.append(id, new Review(example.id(), Decision.REJECT, "乙", "重新检查假设"));
        assertTrue(book.inspect(id).needsReview().isEmpty());
        book.append(id, accept(example));
        Files.writeString(linked, Files.readString(linked).replace("Claim T1", "Different claim"));
        var changed = book().inspect(id);
        assertEquals(Set.of(b), changed.unavailable());
        assertEquals(Set.of(a, b), changed.needsReview());
        assertEquals(Status.REFUTED, changed.status());
    }

    private static void interruptClaimSave(PaperStore store, byte[] candidate) throws IOException {
        Path paper = store.open("A").directory();
        Path lock = Files.createFile(paper.resolve(".git/refs/heads/master.lock"));
        try {
            assertThrows(IOException.class, () -> store.saveEvidence("A", "research/claims.json", candidate));
        } finally {
            Files.delete(lock);
        }
        assertArrayEquals(candidate, Files.readAllBytes(paper.resolve("research/claims.json")));
    }

    @Test void interruptedRestoreCannotReviveAProofAfterItsRegisteredClaimWasRefuted() throws Exception {
        var book = book();
        book.register(id, TREE);
        Source source = registerManifest("A", result("T1"));
        var proof = book.append(id, new PaperProof(source, "旧论证", "已核对假设", "逐项检查了引用"));
        book.append(id, accept(proof));
        assertEquals(Status.PROVED, book.inspect(id).status());

        var store = new PaperStore(root.resolve("papers"));
        String path = "research/claims.json";
        byte[] original = store.readEvidence("A", path).orElseThrow();
        byte[] corrected = new String(original, UTF_8).replace("\"PROVED\"", "\"REFUTED\"").getBytes(UTF_8);
        store.saveEvidence("A", path, corrected);
        var refuted = book.source("A", 1, source.locator(), "T1");
        assertEquals(Status.REVIEW_REQUIRED, book.inspect(id).status());

        interruptClaimSave(store, original);
        assertArrayEquals(corrected, store.readEvidence("A", path).orElseThrow());
        var reopened = book();
        var view = reopened.inspect(id);
        assertEquals(Status.REVIEW_REQUIRED, view.status());
        assertTrue(view.accepted().isEmpty());
        assertEquals(Set.of(source), view.unavailable());
        assertEquals(refuted, reopened.source("A", 1, source.locator(), "T1"));
        assertThrows(IOException.class, () -> reopened.append(id, accept(proof)));
        assertArrayEquals(original, Files.readAllBytes(store.open("A").directory().resolve(path)));
    }

    @Test void interruptedFirstClaimSaveCannotBeLinkedAsARegisteredConclusion() throws Exception {
        var store = new PaperStore(root.resolve("papers"));
        store.create("A", "Tree");
        store.saveDraft("A", "Claim T1.", null);
        interruptClaimSave(store, CLAIM.getBytes(UTF_8));
        assertTrue(store.readEvidence("A", "research/claims.json").isEmpty());
        assertThrows(IOException.class, () -> book().source("A", 1, "Theorem 1", "T1"));
        assertTrue(book().source("A", 1, "Page 1", "").claimId().isEmpty());
    }

    @Test void finiteSearchAndActiveWorkAreIndependentOfGeneralProof() throws Exception {
        var book = book();
        book.register(id, TREE);
        assertThrows(IllegalArgumentException.class, () -> new Experiment(null, "n=2", 0, "逐个枚举", "source", "ok"));
        assertThrows(IllegalArgumentException.class, () -> new PaperProof(null, "没找到反例", "  ", "omitted"));
        var test = book.append(id, new Experiment(null, "2 ≤ n ≤ 3", 2, "逐个列出无标号树", "枚举回执 1", "两棵均成立"));
        book.append(id, accept(test));
        var attempt = new Attempt("按直径奇偶分类", false, "检查一般情形");
        book.append(id, attempt);
        assertEquals(attempt, book.inspect(id).latestAttempt());
        assertEquals(Status.FINITE_TESTED, book.inspect(id).status());
        book.append(id, new Attempt(attempt.route(), true, "等待新的线索"));
        assertTrue(book().inspect(id).latestAttempt().paused());
        assertEquals(Status.FINITE_TESTED, book().inspect(id).status());
        assertFalse(Files.exists(root.resolve("papers")));
    }

    @Test void retractionAndCorrectionsKeepOriginalDecisionsAndConflicts() throws Exception {
        var book = book();
        book.register(id, TREE);
        var proof = book.append(id, new PaperProof(null, "候选证明", "已核条件", "中心边唯一"));
        assertEquals(Status.UNEXPLORED, book.inspect(id).status());
        book.append(id, accept(proof));
        assertEquals(Status.PROVED, book.inspect(id).status());
        var example = book.append(id, star(null));
        book.append(id, accept(example));
        assertEquals(Status.REVIEW_REQUIRED, book.inspect(id).status());
        book.append(id, new Review(proof.id(), Decision.REOPEN, "复核者", "撤回先前判断"));
        assertEquals(Status.REVIEW_REQUIRED, book.inspect(id).status());
        book.append(id, new Review(proof.id(), Decision.REJECT, "复核者", "偶数直径的树未必有唯一中心边"));
        assertEquals(Status.REFUTED, book.inspect(id).status());
        var prior = new PriorArt(null, "示例作者", "第 1 版", "模拟文献", "例 2", "同一反例", Outcome.REFUTED);
        var item = book.append(id, prior);
        book.append(id, accept(item));
        var old = book.inspect(id).page();
        assertEquals(Status.PRIOR_ART, book.inspect(id).status());
        assertEquals(List.of(example, item), book.inspect(id).accepted());
        assertTrue(old.history().stream().anyMatch(i -> i.change().equals(accept(proof))));
        assertEquals(item, book().append(id, prior));
        book().append(id, accept(item));
        assertEquals(old, book().register(id, TREE));
        assertEquals(List.of(old), book().pages());
    }

    @Test void changedClaimOrMissingPaperSuspendsOnlyAffectedEvidence() throws Exception {
        var book = book();
        book.register(id, TREE);
        var source = bind("A");
        var store = new PaperStore(root.resolve("papers"));
        assertThrows(IOException.class, () -> book.source("A", 0, "p.1", "T1"));
        assertThrows(IOException.class, () -> book.source("A", 1, "p.1", "T2"));
        var item = book.append(id, star(source));
        book.append(id, accept(item));
        var updated = store.saveDraft("A", "Different manuscript", null);
        assertEquals(Status.REFUTED, book.inspect(id).status());
        assertThrows(IOException.class, () -> book.append(id, star(book.source("A", 2, "p.1", ""))));
        store.saveEvidence("A", "research/claims.json", CLAIM.replace("Diameter", "Center").getBytes(UTF_8));
        assertEquals(Status.REVIEW_REQUIRED, book.inspect(id).status());
        assertTrue(book.inspect(id).unavailable().contains(source));
        assertTrue(book.inspect(id).accepted().isEmpty());
        Files.move(updated.directory(), root.resolve("disconnected"));
        assertEquals(Status.REVIEW_REQUIRED, book().inspect(id).status());
        assertEquals(3, book().inspect(id).page().history().size());
    }

    @Test void staleFiniteSearchDoesNotSuspendAnIndependentRefutation() throws Exception {
        var book = book();
        book.register(id, TREE);
        var search = bind("A");
        var refutation = bind("B");
        var test = book.append(id, new Experiment(search, "n=2..3", 2, "枚举", "程序甲", "通过"));
        book.append(id, accept(test));
        var object = book.append(id, star(refutation));
        book.append(id, accept(object));
        new PaperStore(root.resolve("papers")).saveEvidence("A", "research/claims.json",
                CLAIM.replace("Diameter", "Center").getBytes(UTF_8));

        var current = book().inspect(id);
        assertEquals(Status.REFUTED, current.status());
        assertEquals(List.of(object), current.accepted());
        assertEquals(java.util.Set.of(search), current.unavailable());
        assertEquals(java.util.Set.of(search), current.needsReview());

        book.append(id, new Review(object.id(), Decision.REOPEN, "乙", "重新核对边集"));
        assertEquals(Status.REVIEW_REQUIRED, book.inspect(id).status());
        book.append(id, new Review(object.id(), Decision.REJECT, "乙", "对象记录错误"));
        assertEquals(Status.REVIEW_REQUIRED, book.inspect(id).status());
        assertTrue(book.inspect(id).accepted().isEmpty());
        var corrected = book.append(id, new Counterexample(refutation, "K1,4", "树，四边",
                "任意两条最长路径未必共边", "取四个不同的叶节点，两两配对"));
        book.append(id, accept(corrected));
        var updated = book().inspect(id);
        assertEquals(Status.REFUTED, updated.status());
        assertEquals(List.of(corrected), updated.accepted());
        assertTrue(updated.page().history().contains(object));
    }

    @Test void changedArchivedBytesInvalidateManuscriptOnlyReference() throws Exception {
        var book = book();
        book.register(id, TREE);
        bind("A");
        var anchor = book.source("A", 1, "p. 2", "");
        book.append(id, new Link(anchor));
        var example = book.append(id, star(anchor));
        Files.writeString(root.resolve("papers/paper-A/editions/v001/main.tex"), "wrong");
        assertThrows(IOException.class, () -> book.append(id, accept(example)));
        assertTrue(book.inspect(id).unavailable().contains(anchor));
    }

    @Test void retryAfterDuplicateClaimIdsCannotConfirmAnOldDecisionUntilRepair() throws Exception {
        var book = book();
        book.register(id, TREE);
        var anchor = bind("A");
        var example = book.append(id, star(anchor));
        var accepted = book.append(id, accept(example));
        var file = root.resolve("profile/conjectures/book.json");
        byte[] original = Files.readAllBytes(file);
        var store = new PaperStore(root.resolve("papers"));
        String broken = CLAIM.replace("]}", ",{\"id\":\"T1\",\"target\":\"Tree.Center\"}]}");
        store.saveEvidence("A", "research/claims.json", broken.getBytes(UTF_8));

        var reopened = book();
        assertEquals(Status.REVIEW_REQUIRED, reopened.inspect(id).status());
        assertThrows(IOException.class, () -> reopened.append(id, accept(example)));
        assertThrows(IOException.class, () -> reopened.append(id, star(anchor)));
        assertThrows(IOException.class, () -> reopened.append(id, new Link(anchor)));
        assertArrayEquals(original, Files.readAllBytes(file));

        store.saveEvidence("A", "research/claims.json", CLAIM.getBytes(UTF_8));
        assertEquals(example, reopened.append(id, star(anchor)));
        assertEquals(accepted, reopened.append(id, accept(example)));
        assertEquals(Status.REFUTED, reopened.inspect(id).status());
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test void importedBookUsesEveryArchivedByteEvenPastTheFormerPdfLimit() throws Exception {
        Path file = root.resolve("large.pdf");
        var hash = MessageDigest.getInstance("SHA-256");
        try (var document = new PDDocument();
             var output = new DigestOutputStream(Files.newOutputStream(file), hash)) {
            var page = new PDPage();
            document.addPage(page);
            var content = new PDStream(document);
            try (var stream = content.createOutputStream()) {
                byte[] block = new byte[64 * 1024];
                Arrays.fill(block, (byte) ' ');
                for (int i = 0; i < 512; i++) stream.write(block);
            }
            page.setContents(content);
            document.save(output);
        }
        assertTrue(Files.size(file) > 32L * 1024 * 1024);
        Path profile = root.resolve("profile");
        var notebook = new Notebook(root, profile, root.resolve("papers"));
        String paper = notebook.importPdf(file).id();
        var book = new ConjectureBook(profile, notebook.store());
        var source = book.source(paper, 1, "p. 1", "");
        assertEquals(HexFormat.of().formatHex(hash.digest()), source.manuscriptDigest());
        book.register(id, TREE);
        book.append(id, new Link(source));
        Path archived = notebook.store().pdf(paper, 1).orElseThrow();
        Files.writeString(archived, " ", StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> book.source(paper, 1, "p. 1", ""));
        assertEquals(Set.of(source), book.inspect(id).unavailable());
    }

    @Test void importedPaperNotesFollowTheVerifiedPdfAcrossCollectionsRatherThanItsPlaceholder() throws Exception {
        Path player = root.resolve("player");
        var first = new Notebook(root, player, root.resolve("first"));
        var second = new Notebook(root, player, root.resolve("second"));
        Path pdf = Files.write(root.resolve("A.pdf"), PaperPdf.draft("Tree A", "Paths in a star."));
        String paper = first.importPdf(pdf).id();
        String form = IdeaDesk.template(first, paper, 1, root, player)
                .replace("陈述=", "陈述=两条最长路径有公共边")
                .replace("条件=", "条件=有限树");
        assertTrue(IdeaDesk.save(first, paper, 1, root, player, form).contains("已保存"));
        var initial = new ConjectureBook(player, first.store());
        UUID page = initial.pages().getFirst().id();
        var source = initial.source(paper, 1, "猜想簿手录", "");
        var evidence = initial.append(page, star(source));
        initial.append(page, accept(evidence));
        assertEquals(Status.REFUTED, initial.inspect(page).status());

        // Recovered copy has the same permanent ID, edition and dummy TeX file, but a different PDF.
        second.store().create(paper, "B");
        second.store().saveEvidence(paper, "research/workflow/state.json",
                first.store().readEvidence(paper, "research/workflow/state.json").orElseThrow());
        second.store().saveDraft(paper, first.store().readVersion(paper, 1),
                PaperPdf.draft("Tree B", "Paths with odd diameter."));
        assertEquals(Notebook.Kind.IMPORTED, second.kind(paper));
        String old = "两条最长路径有公共边";
        assertFalse(IdeaDesk.report(second, paper, 1, root, player).contains(old));
        assertEquals("", IdeaDesk.excerpt(second, paper, 1, root, player));
        assertTrue(IdeaDesk.save(second, paper, 1, root, player, form).contains("版签"));
        var other = new ConjectureBook(player, second.store());
        assertEquals(Status.REVIEW_REQUIRED, other.inspect(page).status());
        assertThrows(IOException.class, () -> other.append(page, accept(evidence)));
        assertTrue(IdeaDesk.report(first, paper, 1, root, player).contains(old));
        assertEquals(Status.REFUTED, initial.inspect(page).status());

        Files.delete(first.store().pdf(paper, 1).orElseThrow());
        assertEquals(Status.REVIEW_REQUIRED, initial.inspect(page).status());
        assertEquals(1, initial.pages().size());
    }

    @Test void identicalClaimRowsCannotMigrateAcrossExplicitlyBoundManifests() throws Exception {
        var book = book();
        book.register(id, TREE);
        var source = bind("A");
        var evidence = book.append(id, star(source));
        book.append(id, accept(evidence));
        var manifest = root.resolve("papers/paper-A/research/claims.json");
        var correct = "{\"paperId\":\"A\",\"edition\":1,\"sourceSha256\":\""
                + source.manuscriptDigest() + "\"," + CLAIM.substring(1);
        for (var mismatch : List.of(correct.replace("\"A\"", "\"B\""),
                correct.replace(":1,", ":2,"), correct.replace(source.manuscriptDigest(), "0".repeat(64)),
                correct.replace(":1,", ":\"1\","))) {
            Files.writeString(manifest, mismatch);
            assertThrows(IOException.class, () -> book.source("A", 1, "Theorem 1", "T1"));
            assertEquals(Status.REVIEW_REQUIRED, book.inspect(id).status());
        }
        Files.writeString(manifest, correct);
        assertEquals(Status.REFUTED, book.inspect(id).status());
    }

    @Test void restoredReviewCannotUseAnEarlierEditionsEvidenceIdInTheDiscussionExcerpt() throws Exception {
        Path player = root.resolve("player");
        var notebook = new Notebook(root, player);
        String paper = notebook.start(notebook.topics().add("Paths", "Is the center unique?").id(), "stable").id();
        var book = new ConjectureBook(player, notebook.store());
        notebook.saveDraft(paper, "Tree", "Original statement");
        var first = book.source(paper, 1, "猜想簿手录", "");
        book.register(id, TREE);
        book.append(id, new Link(first));
        var old = book.append(id, star(first));
        book.append(id, accept(old));

        notebook.saveDraft(paper, "Tree", "Changed statement");
        var second = book.source(paper, 2, "猜想簿手录", "");
        var next = UUID.randomUUID();
        book.register(next, TREE, id, "重新陈述");
        book.append(next, new Link(second));
        var current = book.append(next, star(second));
        book.append(next, accept(current));
        assertTrue(IdeaDesk.excerpt(notebook, paper, 2, root, player).contains("人工采纳 1 项"));

        Path archive = player.resolve("conjectures/book.json");
        String crossed = Files.readString(archive).replace(current.id().toString(), old.id().toString());
        Files.writeString(archive, crossed);
        assertEquals("", IdeaDesk.excerpt(notebook, paper, 2, root, player));
        assertThrows(IOException.class, () -> book.append(next, accept(old)));
        assertEquals(crossed, Files.readString(archive));
    }

    @Test void restoredBooksCannotSilentlyReuseAnotherPlayersHardLinkedEntries() throws Exception {
        var book = book();
        book.register(id, TREE);
        Path original = root.resolve("profile/conjectures/book.json");
        Path second = Files.createDirectories(root.resolve("another/conjectures")).resolve("book.json");
        Files.createLink(second, original);
        var other = new ConjectureBook(root.resolve("another"), new PaperStore(root.resolve("papers")));
        assertThrows(IOException.class, other::pages);
        assertThrows(IOException.class, () -> other.append(id, star(null)));
        assertTrue(Files.isSameFile(original, second));
        Files.delete(second);
        assertEquals(TREE, book.inspect(id).page().statement());
        assertTrue(other.pages().isEmpty());
    }

    @Test void oldPagesAndLongEvidenceSurviveReopeningAndAnAdditionalReview() throws Exception {
        Path file = Files.createDirectories(root.resolve("profile/conjectures")).resolve("book.json");
        var original = new Page(id, null, "", TREE, 123L, List.of());
        new ObjectMapper().writeValue(file.toFile(), Map.of("schema", 1, "pages", List.of(original)));
        var proof = new PaperProof(null, "x".repeat(20_000_001) + " QED", "finite", "checked");
        var item = book().append(id, proof);
        assertTrue(Files.size(file) > 16L * 1024 * 1024);
        var review = book().append(id, accept(item));
        var restored = book().inspect(id);
        assertEquals(original.statement(), restored.page().statement());
        assertEquals(original.createdAt(), restored.page().createdAt());
        assertEquals(List.of(item, review), restored.page().history());
        assertEquals(Status.PROVED, restored.status());

        Files.writeString(file, "{}", StandardOpenOption.APPEND);
        long damagedSize = Files.size(file);
        assertThrows(IOException.class, () -> book().append(id, star(null)));
        assertEquals(damagedSize, Files.size(file));
    }

    @Test void staleWriterAndCorruptedJournalDoNotOverwriteGoodData() throws Exception {
        var book = book();
        var original = book.register(id, TREE);
        var folder = root.resolve("profile/conjectures");
        try (var lock = FileChannel.open(folder.resolve("book.lock"), StandardOpenOption.WRITE);
             var held = lock.lock()) {
            assertTrue(held.isValid());
            assertThrows(IOException.class, () -> book.append(id, star(null)));
        }
        assertEquals(original, book.inspect(id).page());
        Path file = folder.resolve("book.json");
        Files.writeString(file, "{\"schema\":2,\"pages\":[]}");
        assertThrows(IOException.class, () -> book.register(UUID.randomUUID(), TREE));
        assertEquals("{\"schema\":2,\"pages\":[]}", Files.readString(file));
    }
}
