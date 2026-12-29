package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.sources.SourceSpacing.Edit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SourceSpacingTest {
    private static List<Edit> hint(String quote, String... pages) {
        var reader = new SourceSpacing(quote);
        for (String page : pages) reader.accept(page);
        return reader.suggestions();
    }

    @Test void spellingAndPunctuationStayFixedAndOnlyQuoteOffsetsLeaveTheScanner() {
        var reader = new SourceSpacing("(n + 1)st");
        reader.accept("PRIVATE column 7\nUse the (n+ 1)st entry in the SECRET row.");
        var edits = reader.suggestions();
        assertEquals(List.of(new Edit(2, false)), edits);
        assertThrows(UnsupportedOperationException.class, edits::clear);
        assertEquals(List.of(new Edit(3, false)), hint("(t, u)", "Pairs (t,u) are ordered."));
        assertEquals(List.of(new Edit(3, true)), hint("(t,u)", "Take (t, u)."));
        assertTrue(hint("(t, u)", "(t;u)").isEmpty());
        assertTrue(hint("(n + 1)st", "(n+ 2)st").isEmpty());
        assertTrue(hint("(n + 1)st", "(N+ 1)st").isEmpty());
        assertTrue(hint("x - 1", "x−1").isEmpty());
    }

    @Test void allPositionsReferToTheOriginalCodePointsIncludingEarlierSpaces() {
        assertEquals(List.of(new Edit(1, false), new Edit(3, true), new Edit(4, true), new Edit(5, false)),
                hint("𝑥 +y= 3", "Prefix 𝑥+ y =3."));
        assertEquals(List.of(new Edit(2, false)), hint("(𝑥\u2009+1)", "(𝑥+1)"));
        assertEquals(List.of(new Edit(2, true)), hint("(α+1)", "(α\u00a0+1)"));
        assertEquals(List.of(new Edit(1, false)), hint("x\t=y", "x=y"));
        assertTrue(hint("x  +1", "x+1").isEmpty());
        assertTrue(hint("x+1", "x  +1").isEmpty());
        assertTrue(hint("x\u200B+1", "x+1").isEmpty());
        assertTrue(hint("x\ud800 +1", "x\ud800+1").isEmpty());
        assertTrue(hint("e\u0301 + 1", "é+ 1").isEmpty());
    }

    @Test void neverSuggestsSpacingForClippedSuperscriptsOrSubscripts() {
        for (String expression : List.of("x²", "x₂", "x⁻¹", "x₊₁", "xⁿ", "xₙ")) {
            assertTrue(hint("a +x", "a+" + expression).isEmpty(), expression);
            assertEquals(List.of(new Edit(1, false)), hint("a +" + expression, "a+" + expression));
        }
        assertTrue(hint("a +𝑥²", "a+𝑥²³").isEmpty());
        assertTrue(hint("𝑥 +y", "x₂𝑥+y").isEmpty());
        assertTrue(hint("₁ +y", "x₊₁+y").isEmpty());
    }

    @Test void neverSplicesLinesOrPagesOrFillsInOmittedWords() {
        for (String separator : List.of("\n", "\r", "\r\n", "\f", "\u000B", "\u0085", "\u2028", "\u2029")) {
            assertTrue(hint("x + 1", "x+" + separator + "1").isEmpty());
            assertTrue(hint("x +" + separator + "1", "x+ 1").isEmpty());
        }
        assertTrue(hint("x + 1", "x+", " 1").isEmpty());
        assertTrue(hint("a + b", "a+ line b").isEmpty());
        assertTrue(hint("", "a + b").isEmpty());
        assertTrue(hint(null, "a + b").isEmpty());
        assertTrue(hint("( + )", "(+)").isEmpty());
        assertTrue(hint("a + b", "a+b", null).isEmpty());
    }

    @Test void refusesWordBoundariesDecimalFragmentsAndNonFormulaSpacing() {
        assertTrue(hint("a b+c", "ab +c").isEmpty());
        assertTrue(hint("ab +c", "a b+c").isEmpty());
        assertTrue(hint("N 2 +3", "N2+3").isEmpty());
        assertTrue(hint("1 2 +3", "12+3").isEmpty());
        assertTrue(hint("x + 2", "prefix+ 2").isEmpty());
        assertTrue(hint("x + 2", "x+ 20").isEmpty());
        assertTrue(hint("x + 2", "x+ 2.5").isEmpty());
        assertTrue(hint("x + 2.", "x+ 2.5").isEmpty());
        assertTrue(hint("2 + x", "1.2+ x").isEmpty());
        assertTrue(hint(".2 + x", "1.2+ x").isEmpty());
        assertTrue(hint("x + 2. 5", "x+ 2.5").isEmpty());
        assertTrue(hint("x = 2, 5", "x=2,5").isEmpty());
        assertTrue(hint("x = 1,000", "x=1, 000").isEmpty());
        assertTrue(hint("x = 1", "x=1\u066b5").isEmpty());
        assertTrue(hint("term, word", "term,word").isEmpty());
        assertTrue(hint("well - known", "well-known").isEmpty());
    }

    @Test void aFormulaJoinedToTheFollowingWordNeedsAConsistentInsertionOnly() {
        String joined = "ab−1cdbecomes c + d (mod n),";
        String spaced = "ab−1cd becomes c + d (mod n),";
        assertEquals(List.of(new Edit(6, true)), hint(joined, spaced, "Here " + spaced));
        assertEquals(List.of(new Edit(5, true)), hint("𝑥−1rsbecomes z,", "𝑥−1rs becomes z,"));
        assertTrue(hint(spaced, joined).isEmpty());
        assertTrue(hint(joined, spaced, joined).isEmpty());
        assertTrue(hint(joined, spaced, "ab−1c dbecomes c + d (mod n),").isEmpty());
        assertTrue(hint(joined, "ab−1cd becomes c+d (mod n),").isEmpty());
        assertTrue(hint(joined, "ab−1cd becomes c + d (mod p),").isEmpty());
        assertTrue(hint("ab−1cd2becomes z,", "ab−1cd2 becomes z,").isEmpty());
        assertTrue(hint("wordstogether", "words together").isEmpty());
    }

    @Test void terminalFormulaPeriodCanVaryWithoutJoiningDecimalsOrProse() {
        String q = "yn = xn .";
        assertEquals(List.of(new Edit(7, false)), hint(q, "where yn = xn. Thus yn = xn."));
        assertEquals(List.of(new Edit(7, true)), hint("yn = xn.", q));
        for (String suffix : List.of("5", "x", "_tail", "..")) {
            assertTrue(hint(q, "yn = xn." + suffix).isEmpty());
        }
        assertTrue(hint(q, "yn = xn.", q).isEmpty());
        assertTrue(hint("x = 12 .", "x = 12.5").isEmpty());
        assertTrue(hint("x = 12 .5", "x = 12.5").isEmpty());
        assertTrue(hint("A (word) ends .", "A (word) ends.").isEmpty());
    }

    @Test void distinctSuggestionsOrAnExactOccurrenceSuppressAllAdvice() {
        String q = "x + y";
        assertEquals(List.of(new Edit(1, false)), hint(q, "x+ y and x+ y", "x+ y"));
        assertTrue(hint(q, "x+ y or x +y").isEmpty());
        assertTrue(hint(q, "x+ y", "x +y", "x+ y").isEmpty());
        assertTrue(hint(q, "x + y and x+ y").isEmpty());
        assertTrue(hint(q, "x+ y", "x + y").isEmpty());
        assertTrue(hint("x + x", "x+ x +x").isEmpty());
        assertEquals(List.of(new Edit(1, false)), hint("x + x", "x+ x+ x"));
    }

    @Test @Timeout(10)
    void overlappingOccurrencesInALongPageDoNotRequireRescanningTheQuote() {
        String quote = "x +" + " x+".repeat(10_000) + " x";
        String page = "x+ ".repeat(120_000) + "x";
        assertEquals(List.of(new Edit(1, false)), hint(quote, page));
        assertTrue(hint(quote, page + " +x").isEmpty());
    }

    @Test void eachDistinctGapPatternCancelsTheHintRegardlessOfOccurrenceOrder() {
        for (int first = 0; first < 16; first++) {
            String candidate = formula(first);
            var edits = hint("x + y = z", candidate);
            assertEquals(4 - Integer.bitCount(first), edits.size());
            for (int second = 0; second < 16; second++) {
                var expected = first == second ? edits : List.of();
                assertEquals(expected, hint("x + y = z", candidate + " and " + formula(second)));
                assertEquals(expected, hint("x + y = z", candidate, formula(second)));
            }
        }
    }

    private static String formula(int spaces) {
        var result = new StringBuilder("x");
        for (char c : "+y=z".toCharArray()) {
            if ((spaces & 1) != 0) result.append(' ');
            result.append(c);
            spaces >>= 1;
        }
        return result.toString();
    }
}
