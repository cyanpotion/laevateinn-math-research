package com.xenoamess.cyan_potion.laevateinn.topics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TopicRatingTest {
    @TempDir Path folder;

    @ParameterizedTest
    @CsvSource({
            "45444454, false, 60, 25, 85, A",
            "45444444, false, 60, 24, 84, B",
            "44433234, false, 53, 17, 70, B",
            "44433233, false, 53, 16, 69, C",
            "44432433, false, 53, 18, 71, C",
            "33332234, false, 42, 15, 57, C",
            "33332232, false, 42, 13, 55, C",
            "33332231, false, 42, 12, 54, D",
            "23335555, false, 39, 30, 69, D",
            "55555555, true,  70, 30, 100, X",
            "50555555, false, 50, 30, 80, X",
            "55555550, false, 70, 25, 95, X",
            "55?55555, false, , , , 待补",
            "55?55555, true,  , , , X",
            "50?55555, false, , , , X",
            "55?55550, false, , , , X"
    })
    void referenceGradesIncludeMinimumLevelsAndVetoesBeforeMissingData(
            String raw, boolean frozen, Integer value, Integer evidence, Integer total, String grade) throws IOException {
        var levels = raw.chars().mapToObj(c -> c == '?' ? "" : Character.toString(c)).toList();
        assertEquals(new TopicRating(value, evidence, total, grade), TopicRating.rate(levels, frozen));
    }

    private void tables(String candidates, String reviews) throws IOException {
        Files.writeString(folder.resolve("candidates.tsv"), "\ufeff编号\t题目\t来源\r\n" + candidates);
        Files.writeString(folder.resolve("reviews.tsv"), TopicRatingTable.header(TopicRatingTable.REVIEWS) + reviews);
    }

    private static final String REVIEW = "T1\t4\t4\t4\t4\t4\t4\t4\t4\t高\t—\t未入选\t理由\t条件\t证据";

    @Test void reportOrdersEvidenceByRegistrationAndShowsFrozenAndIncompleteRows() throws IOException {
        tables("T2\t\"题\"\"二\"\t来源\r\n\r\nT1\t题一\t来源\nT3\t题三\t来源",
                REVIEW + "\nT2\t5\t1\t5\t5\t5\t5\t5\t5\t中\t\t未入选\t理由\t条件\t证据\r\n"
                        + "T3\t5\t0\t\t5\t5\t5\t5\t5\t低\t已覆盖\t未入选\t理由\t条件\t证据\n");
        String report = TopicRating.render(folder);
        assertTrue(report.contains("登记和审核各 3 题。A 0、B 1、C 1、D 0、X 1、待补 0。"));
        assertTrue(report.contains("| T2 | 题\"二 | 84 | C | 80 X | 理由 | 条件 |"));
        assertTrue(report.contains("| T3 | 题三 | — | X | — | 已覆盖。 理由 | 条件 |"));
        assertTrue(report.endsWith("""
                | T2 | 5 | 1 | 5 | 5 | 5 | 5 | 5 | 5 | 54 | 30 | 中 | 来源 | 证据 |
                | T1 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 4 | 56 | 24 | 高 | 来源 | 证据 |
                | T3 | 5 | 0 | — | 5 | 5 | 5 | 5 | 5 | — | — | 低 | 来源 | 证据 |
                """));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "T2\t题\t来源", "T1\t题", "T1\t题\t来源\t其他", "T1\t\u0085待填\u00a0\t来源",
            "T1\t题\t来源\nT1\t题\t来源", "T1\t\"题\t来源", "T1\t\"题\"外\t来源"})
    void strictInputRequiresValidQuotingAndExactlyOneMatchingRowPerKey(String candidates) throws IOException {
        tables(candidates, REVIEW);
        assertThrows(IOException.class, () -> TopicRating.render(folder));
    }

    @Test void aRepeatedIdAfterTheFirstThousandRowsStillInvalidatesTheWholeTable() throws IOException {
        var rows = new StringBuilder();
        for (int i = 1; i <= 1001; i++) rows.append('T').append(i).append("\t题\t来源\n");
        tables(rows.append("T1001\t另一题\t来源").toString(), REVIEW);
        assertEquals("选题表编号重复", assertThrows(IOException.class, () -> TopicRating.render(folder)).getMessage());
    }

    @Test void invalidRowsCannotEnterTheReport() throws IOException {
        for (String review : List.of(REVIEW.replace("未入选", "优先审议"), REVIEW.replace("高", "不明"),
                REVIEW.replace("证据", "—"), REVIEW.replaceFirst("4", "４"), REVIEW.replaceFirst("4", "6"),
                REVIEW.replaceFirst("4", "04"), REVIEW.replaceFirst("4\t4", "4\t0"), REVIEW + "\n" + REVIEW)) {
            tables("T1\t题\t来源", review);
            assertThrows(IOException.class, () -> TopicRating.render(folder), review);
        }
    }
}
