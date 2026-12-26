package com.xenoamess.cyan_potion.laevateinn.prior;

import org.junit.jupiter.api.Test;

import static com.xenoamess.cyan_potion.laevateinn.prior.PriorSimilarity.score;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PriorSimilarityTest {
    @Test void ignoresPlaceholdersAndCommonPhrasing() {
        for (String empty : new String[] {null, "", " ！ ", "x + y = z", "关于数学问题的研究", "A new proof of the theorem"}) {
            assertEquals(0, score(empty, empty));
            assertEquals(0, score("Matrix inequalities", empty));
        }
        assertTrue(score("A study of matrix eigenvalues", "A study of planar graph coloring") < 45);
        assertTrue(score("关于矩阵特征值的研究", "关于随机游走的研究") < 45);
        assertTrue(score("Graph colouring", "Graph connectivity") < 45);
        assertTrue(score("Random graph", "Graph coloring") < 45);
        assertTrue(score("Polynomial factorization", "Graph optimization") < 45);
        assertTrue(score("Sharp upper bounds for primes", "Sharp upper bounds for trees") < 45);
        assertTrue(score("Combinatorial optimization", "Combinatorial probability") < 45);
    }

    @Test void commonResearchPhrasesAndModifiersCannotAnchorAMatch() {
        for (String generic : new String[] { "Sharp upper bounds", "An improved estimate for the general case",
                "Main results and applications", "最优上界", "有限情形下的若干性质", "存在性与唯一性问题" }) {
            assertEquals(0, score(generic, generic), generic);
        }
        assertTrue(score("Sharp upper bounds on pi", "Sharp upper bounds on mu") < 45);
        assertTrue(score("Existence and uniqueness of roots", "Existence and uniqueness of flows") < 45);
        assertTrue(score("关于树木的最优上界", "关于素数的最优上界") < 45);
        assertEquals(100, score("Sharp upper bounds on matrices", "Sharp upper bounds on matrices"));
    }

    @Test void comparesSpellingSynonymsAndReorderedTerms() {
        assertEquals(100, score("An upper bound for ｎ-vertex graph colourings", "Graph coloring upper bounds, k vertices"));
        assertEquals(100, score("矩阵本征值的上界", "Upper bounds on matrix eigenvalues"));
        assertEquals(100, score("随机漫步", "随机游走"));
        assertEquals(100, score("平面图的着色", "Colourings of planar graphs"));
        assertTrue(score("Coupon collector probablity reversal", "Reversal probability for the coupon collector") >= 45);
        assertTrue(score("Invaraint", "Invariant") >= 45);
        assertTrue(score("Inequalty", "Inequality") >= 45);
    }

    @Test void overlapsUnknownHanPairsWithoutCountingRepetition() {
        String left = "超曲面上的测地线稳定性";
        String right = "测地线稳定性的超曲面条件";
        int score = score(left, right);
        assertTrue(score >= 45 && score < 100);
        assertEquals(score, score(right, left));
        assertEquals(score, score(left, (right + " ").repeat(5000)));
        assertEquals(100, score("𠀀𠀁", "𠀀𠀁"));
        assertEquals(0, score("𠀀𠀁", "𠀀𠀂"));
    }
}
