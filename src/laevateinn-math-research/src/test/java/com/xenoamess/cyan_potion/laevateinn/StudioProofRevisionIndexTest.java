package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch.Draft;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioProofRevisionIndexTest {
    private static final String FIRST = "theorem Hidden.first : 1 = 1 := by ";
    private static final String SECOND = "public theorem Hidden.second'\r\n  (n : Nat) : n = n := by ";
    private static final String THIRD = "theorem Hidden.third : 3 = 3 := by ";
    private static final String CHALLENGE = "-- 𐐀\r\n" + FIRST + "sorry\r\n" + SECOND + "sorry\r\n" + THIRD + "sorry";
    private static final String SOLUTION = FIRST + "rfl\n-- theorem Hidden.decoy 🧩🧩\n"
            + SECOND + "rfl\n" + THIRD + "rfl";

    private static String claims(String... names) {
        var array = JsonNodeFactory.instance.arrayNode();
        for (String name : names) {
            array.addObject().put("target", name).put("line", 1).put("evidenceLine", 2)
                    .put("statement", "Private result").put("premises", "Private premise");
        }
        return array.toString();
    }

    private static String resume(String challenge, String solution, String inventory) {
        String help = StudioProofRevisionIndex.resume(new Draft(challenge, solution, inventory));
        for (String privateText : List.of("Hidden", "Private", "sorry", "rfl", "🧩", "𐐀"))
            assertFalse(help.contains(privateText));
        return help;
    }

    @Test void changesLocateReplacementsInsertionsAndDeletionsWithoutCopyingEitherDraft() {
        String before = "Private first\r\nA\r\nB\r\nC\r\nRemoved proof\r\nD\r\n";
        String after = "Secret new\n🧩\nA\nB\nNew lemma\nC\nD\nAdded proof";
        String help = StudioProofRevisionIndex.changes(before, after);
        assertTrue(help.contains("L1→L1–2、—→L5、L5→—、—→L8"), help);
        for (String text : List.of("Private", "Secret", "🧩", "proof", "lemma"))
            assertFalse(help.contains(text));
        assertEquals("", StudioProofRevisionIndex.changes(before, before.replace("\r", "")));
    }

    @Test void repeatedLinesAndWhitespaceAreNotAssumedToHaveTheSameMeaning() {
        String before = "Same\n\nA B\n\nSame";
        assertTrue(StudioProofRevisionIndex.changes(before, before.replace("A B", "AB")).contains("L3→L3"));
        assertTrue(StudioProofRevisionIndex.changes(before, "").contains("L1–5→—"));
        assertTrue(StudioProofRevisionIndex.changes("", before).contains("—→L1–5"));
        var old = new StringBuilder();
        var updated = new StringBuilder();
        for (int i = 1; i <= 20001; i++) {
            old.append("anchor").append(i).append("\nold\n");
            updated.append("anchor").append(i).append("\nnew\n");
        }
        var guide = StudioProofRevisionIndex.changes(old.toString(), updated.toString());
        assertTrue(guide.contains("L40002→L40002"));
    }

    private static int at(String text, String declaration) {
        return text.codePointCount(0, text.indexOf(declaration));
    }

    @Test void aPrefixLocatesTheNextDeclarationInEachOriginalFileAndTheInventoryTail() {
        String inventory = claims("Hidden.first").replace("premise", "🧩".repeat(900)) + "\r\n";
        int length = inventory.codePointCount(0, inventory.length());
        String help = resume(CHALLENGE, SOLUTION, inventory);
        assertTrue(help.contains("lean/claims.json，共 " + length + " 个码点，末段 offset=" + (length - 800) + "。"));
        assertTrue(help.contains("数组有 1 项"));
        assertTrue(help.contains("下一未列项为第 2 项，lean/Challenge.lean offset=" + at(CHALLENGE, SECOND)
                + "，lean/Solution.lean offset=" + at(SOLUTION, SECOND) + "。"));
    }

    @Test void brokenArraysKeepOnlyNumericTailGuidance() {
        String valid = claims("Hidden.first");
        for (String text : List.of(valid + "{}", valid.substring(0, valid.length() - 1),
                valid.replace("\"target\":", "\"target\":\"Hidden.bad\",\"target\":"),
                "null", "{}", "[\"Private" + "𐐀".repeat(900))) {
            int length = text.codePointCount(0, text.length());
            String help = resume(CHALLENGE, SOLUTION, text);
            assertTrue(help.contains("末段 offset=" + Math.max(0, length - 800) + "。"));
            assertTrue(help.contains("核对 JSON 数组格式"));
            assertFalse(help.contains("下一未列项") || help.contains("数组有"));
        }
    }

    @Test void onlyAProperOrderedPrefixHasANextEntry() {
        assertFalse(resume(CHALLENGE, SOLUTION, "  ").contains("下一未列项"));
        String empty = resume(CHALLENGE, SOLUTION, "[]");
        assertTrue(empty.contains("数组有 0 项"));
        assertTrue(empty.contains("下一未列项为第 1 项，lean/Challenge.lean offset=" + at(CHALLENGE, FIRST)
                + "，lean/Solution.lean offset=0。"));
        for (String text : List.of(claims("Hidden.second'"), claims("Hidden.first", "Hidden.third"),
                claims("Hidden.first", "Hidden.first"), claims("Hidden.first", "Hidden.second'", "Hidden.third"),
                claims("Hidden.first", "Hidden.second'", "Hidden.third", "Hidden.extra"),
                "[{}]", "[null]", "[{\"target\":1}]")) {
            String help = resume(CHALLENGE, SOLUTION, text);
            assertTrue(help.contains("数组有"));
            assertFalse(help.contains("下一未列项"));
        }
    }

    @Test void aMismatchAnywhereOrACommentMasqueradingAsADeclarationSuppressesThePair() {
        String inventory = claims("Hidden.first");
        for (String solution : List.of("", SOLUTION.substring(0, SOLUTION.indexOf(THIRD)),
                SOLUTION.replace("3 = 3", "4 = 4"), SOLUTION.replace(THIRD, FIRST),
                FIRST + "rfl\n" + THIRD + "rfl\n" + SECOND + "rfl",
                SOLUTION.replace(SECOND + "rfl", "/-\n" + SECOND + "rfl\n-/"),
                SOLUTION.replace(THIRD, "-- " + THIRD))) {
            String help = resume(CHALLENGE, solution, inventory);
            assertTrue(help.contains("数组有 1 项"));
            assertFalse(help.contains("下一未列项"));
        }
    }

    @Test void longInventoriesLocateTheFirstUnlistedItemWithoutTruncation() {
        var question = new StringBuilder();
        var answer = new StringBuilder();
        String[] names = new String[2_001];
        for (int i = 0; i < names.length; i++) {
            names[i] = "Hidden.a" + i;
            String head = "theorem " + names[i] + " : 1 = 1 := by ";
            question.append(head).append("sorry\n");
            answer.append(head).append("rfl\n");
        }
        String help = resume(question + THIRD + "sorry", answer + THIRD + "rfl", claims(names));
        assertTrue(help.contains("数组有 2001 项"));
        assertTrue(help.contains("下一未列项为第 2002 项，lean/Challenge.lean offset=" + question.length()
                + "，lean/Solution.lean offset=" + answer.length() + "。"));
    }
}
