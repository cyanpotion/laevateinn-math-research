package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimForm.Entry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClaimChangesTest {
    private static Entry row(String id, String... upstream) {
        return new Entry(id, 1, "A path exists", "finite tree", List.of(upstream), "appendix", "Tree." + id);
    }

    @Test void propagatesEvidenceChangeAcrossDiamondOnceRegardlessOfOrder() {
        var earlier = List.of(row("A"), row("B", "A"), row("C", "A"), row("D", "C", "B"), row("E"));
        var revised = new Entry("A", 1, "A path exists", "finite tree", List.of(), "F:\\private\\review", "Tree.A");
        String report = ClaimChanges.report(earlier, List.of(row("D", "B", "C"), row("E"), row("B", "A"),
                revised, row("C", "A")));
        assertTrue(report.contains("改动 1 项"));
        assertTrue(report.contains("另有 3 项"));
        assertTrue(report.contains("A · 证据有变"));
        assertTrue(report.contains("B · 依赖 A"));
        assertTrue(report.contains("C · 依赖 A"));
        assertEquals(1, report.lines().filter(line -> line.startsWith("D · 依赖")).count());
        assertFalse(report.contains("E ·"));
        assertFalse(report.contains("private"));
    }

    @Test void replacementAndEditedFieldsDoNotPrintSourceMaterial() {
        var earlier = List.of(row("Old"), row("X", "Old"), row("Y", "X"));
        var revised = new Entry("X", 2, "A path is unique", "connected", List.of("New"), "", "Graph.unique");
        String report = ClaimChanges.report(earlier, List.of(row("New"), revised, row("Y", "X")));
        assertTrue(report.contains("新增 1 项，移除 1 项，改动 1 项"));
        assertTrue(report.contains("X · 结论、前提、依赖、证据、Lean 声明名有变"));
        assertTrue(report.contains("Y · 依赖 X"));
        assertTrue(report.contains("Old · 已移除"));
        assertTrue(report.contains("New · 新增"));
        for (String secret : List.of("unique", "exists", "connected", "appendix", "Tree.")) {
            assertFalse(report.contains(secret));
        }
    }

    @Test void locatesChangesAndGivesSpecificNextActionsForEachRow() {
        var old = List.of(row("A"), row("B", "A"), row("R"));
        var edit = new Entry("A", 8, "Changed claim", "", List.of(), "", "");
        var dependent = new Entry("B", 9, "A path exists", "finite tree", List.of("A"), "appendix", "Tree.B");
        var added = new Entry("C", 12, "", "无", List.of(), "", "");
        String report = ClaimChanges.report(old, List.of(edit, dependent, added));
        assertTrue(report.contains("上版第 1 行，本版第 8 行。请补充前提、证据位置、Lean 声明名。"));
        assertTrue(report.contains("B · 依赖 A，待复核，上版第 1 行，本版第 9 行"));
        assertTrue(report.contains("R · 已移除，上版第 1 行。请核对是否漏标或改号。"));
        assertTrue(report.contains("C · 新增，待核对，本版第 12 行。请补充结论、证据位置、Lean 声明名。"));
        assertFalse(report.contains("Changed claim"));
    }

    @Test void movingLinesAndReorderingDoNotTriggerReview() {
        var earlier = List.of(row("A"), row("B"), row("C", "A", "B"), row("D", "C"));
        var moved = new Entry("C", 15, "A path exists", "finite tree", List.of("B", "A"), "appendix", "Tree.C");
        String report = ClaimChanges.report(earlier, List.of(row("B"), row("A"), moved, row("D", "C")));
        assertTrue(report.contains("1 项仅行号改变"));
        assertFalse(report.contains("待复核"));
        assertTrue(report.contains("改动 0 项"));
    }

    @Test void limitsDisplayButCountsEntireChain() {
        var prior = new ArrayList<Entry>();
        prior.add(row("C0"));
        for (int i = 1; i <= 1000; i++) prior.add(row("C" + i, "C" + (i - 1)));
        var now = new ArrayList<>(prior);
        now.set(0, new Entry("C0", 1, "A path exists", "stronger", List.of(), "appendix", "Tree.C0"));
        String report = ClaimChanges.report(prior, now);
        assertTrue(report.contains("另有 1000 项"));
        assertTrue(report.contains("C0 · 前提有变"));
        assertTrue(report.contains("仅列出前 20 项"));
        assertEquals(20, report.lines().filter(line -> line.contains(" · ")).count());
    }

    @Test void refusesAmbiguousAndUnsafeIdentifiers() {
        assertThrows(IllegalArgumentException.class,
                () -> ClaimChanges.report(List.of(row("A"), row("A")), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> ClaimChanges.report(List.of(), List.of(row("A"), row("A"))));
        assertThrows(IllegalArgumentException.class,
                () -> ClaimChanges.report(List.of(), List.of(row("F:\\private\\file"))));
    }
}
