package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReferenceOmissionMarkerTest {
    private static final String REFERENCES = "\n# References\n[1] A. Example, Trees (2024) https://example.org/trees";

    @Test void aValidCitationCannotHideAnExplicitOmissionFromEitherInventory() {
        for (String marker : List.of("[citation needed]", "[ CITE ]", "[ref]", "[]", "[\t]", "[?]", "[@smith2024]",
                "[TODO: cite]", "[source\u00a0needed]", "[missing reference]", "(citation needed)",
                "[Citation\nRequired]", "［待补引用］", "[TODO: citation needed]", "［TODO：add reference］",
                "(TODO: missing source)")) {
            String body = "Paths are finite [1].\r\n\r\nThe following result also holds " + marker + "." + REFERENCES;
            var gap = assertThrows(ReferenceStageInventory.Missing.class,
                    () -> ReferenceStageInventory.scan("", "", body, body), marker);
            assertEquals("正文第 3 行有待补引用，请核对原文后补齐书目和编号。", gap.getMessage());
            assertThrows(ReferenceStageInventory.Missing.class, () -> ReferenceStageInventory.checkStructure(body), marker);
        }
    }

    @Test void repairPositionsAreBodyLinesOnlyAndKeepSeparateOmissionsOnTheSameLine() throws IOException {
        String body = "Trees are connected [1].\r\n\r\nTwo claims [TODO: citation needed] and [??].\r\n"
                + "A formula $a[ref]$.\nA further claim [Citation\nRequired].\n"
                + "  # REFERENCES  \n[1] A. Example, [ref] (2024) https://example.org/trees";
        assertEquals(List.of(3, 3, 5), ReferenceStageInventory.omissionLines(body));
        assertEquals(Set.of("R1", "C1"), ReferenceStageInventory.checkEditIds(body, Set.of("C1")));
        assertEquals(List.of(), ReferenceStageInventory.omissionLines("Trees are connected [1]." + REFERENCES));
    }

    @Test void repairingAnOmissionKeepsTheOldNumberedSubjectsWithoutInventingNewOnes() throws IOException {
        String body = "Paths are finite [1]. Another result holds [citation needed]." + REFERENCES;
        assertEquals(Set.of("R1", "C1"), ReferenceStageInventory.checkEditIds(body, Set.of("C1")));
        assertThrows(ReferenceStageInventory.Missing.class,
                () -> ReferenceStageInventory.checkEditIds(body, Set.of("C2")));
        assertEquals(Set.of(), ReferenceStageInventory.checkEditIds("Older note with no references.", Set.of("R1")));
        ReferenceStageInventory.checkStructure(body.replace("[citation needed]", "[1]"));
    }

    @Test void ordinaryProseAndFormulaIndicesDoNotCountAsMissingReferences() throws IOException {
        String body = "The reference needed to compare these cases is [1].\n"
                + "We use [closed] paths and $a[ref]$ on $[0,1]$." + REFERENCES;
        ReferenceStageInventory.checkStructure(body);
        assertEquals(1, ReferenceStageInventory.scan("", "", body, body).uses().size());
    }

    @Test void escapedDollarsInFormulaeCannotHideTheCitationBetweenThem() throws IOException {
        String body = "The cost rises from $\\text{\\$5}$ at the root [1] to $\\text{\\$6}$ at the leaves [1]."
                + REFERENCES;
        ArticleSource.write("Tree costs", body);
        var index = ReferenceStageInventory.scan("", "", body, "[1]\f[1]\f[1]");
        assertEquals(2, index.uses().size());
        assertEquals(1, index.sites().get("C1").page());
        assertEquals(2, index.sites().get("C2").page());
        String missing = body.replace("root [1]", "root [citation needed]");
        assertThrows(ReferenceStageInventory.Missing.class, () -> ReferenceStageInventory.checkStructure(missing));
    }
}
