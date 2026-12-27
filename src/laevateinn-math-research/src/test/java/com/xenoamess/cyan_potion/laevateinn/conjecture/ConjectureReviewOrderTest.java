package com.xenoamess.cyan_potion.laevateinn.conjecture;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook.*;
import static org.junit.jupiter.api.Assertions.*;

final class ConjectureReviewOrderTest {
    @TempDir Path home;

    @Test void refutingAProvedClaimFlagsBothLocationsRegardlessOfLinkAndDecisionOrder() throws Exception {
        var store = new PaperStore(home.resolve("papers"));
        var book = new ConjectureBook(home.resolve("profile"), store);
        store.create("A", "Longest paths");
        String statement = "Any two longest paths in a tree share an edge.";
        store.saveDraft("A", statement, null);
        var claim = new KnowledgeIndex.Claim("T1", "", "Trees", statement, List.of(), KnowledgeIndex.Status.PROVED,
                "By cases", List.of(), List.of("Theorem 1", "Appendix A"),
                new KnowledgeIndex.Evidence("Appendix A", "review", "a".repeat(64)), List.of());
        var manifest = new KnowledgeIndex.Manuscript("A", 1,
                book.source("A", 1, "Theorem 1", "").manuscriptDigest(), List.of(claim));
        store.saveEvidence("A", "research/claims.json", new ObjectMapper().writeValueAsBytes(manifest));
        var theorem = book.source("A", 1, "Theorem 1", "T1");
        var appendix = book.source("A", 1, "Appendix A", "T1");
        var both = Set.of(theorem, appendix);
        for (boolean reverse : List.of(true, false)) {
            var id = UUID.randomUUID();
            book.register(id, new Statement(statement, statement, "有限树", "玩家", "图论", "", ""));
            book.append(id, new Link(reverse ? appendix : theorem));
            book.append(id, new Link(reverse ? theorem : appendix));
            var example = book.append(id, new Counterexample(theorem, "四叶星形树", "有限树", "无公共边",
                    "AOB 和 COD 的长度均为直径 2"));
            var proof = book.append(id, new PaperProof(appendix, "按直径分类", "有限树", "已核对定义"));
            assertEquals(Status.UNEXPLORED, book.inspect(id).status());
            var first = reverse ? proof : example;
            var second = reverse ? example : proof;
            book.append(id, new Review(first.id(), Decision.ACCEPT, "甲", "初核"));
            assertEquals(reverse ? Status.PROVED : Status.REFUTED, book.inspect(id).status());
            book.append(id, new Review(second.id(), Decision.ACCEPT, "乙", "复核"));
            var conflict = book.inspect(id);
            assertEquals(Status.REVIEW_REQUIRED, conflict.status());
            assertEquals(both, conflict.needsReview());

            book.append(id, new Review(proof.id(), Decision.REJECT, "甲", "偶数直径情形有误"));
            var resolved = new ConjectureBook(home.resolve("profile"), store).inspect(id);
            assertEquals(Status.REFUTED, resolved.status());
            assertEquals(List.of(example), resolved.accepted());
            assertEquals(both, resolved.needsReview());
            book.append(id, new Review(example.id(), Decision.REJECT, "乙", "撤回记录"));
            assertEquals(Status.UNEXPLORED, book.inspect(id).status());
            assertTrue(book.inspect(id).needsReview().isEmpty());
        }
    }
}
