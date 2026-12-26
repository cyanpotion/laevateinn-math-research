package com.xenoamess.cyan_potion.laevateinn.conjecture;

import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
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
