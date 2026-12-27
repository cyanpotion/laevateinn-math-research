package com.xenoamess.cyan_potion.laevateinn.claims;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ClaimMappingTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path GAME = Path.of(".");
    @TempDir Path directory;
    private Notebook notebook;
    private Path profile;
    private Path registered;

    @BeforeEach void prepare() throws Exception {
        profile = directory.resolve("profile");
        notebook = new Notebook(directory, profile);
        Path book = directory.resolve("researches/book");
        var archive = Files.createDirectories(book.resolve("editions/v001")).resolve("main.tex");
        Files.writeString(archive, "Private draft");
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(archive)));
        Files.write(book.resolve("paper.json"), JSON.writeValueAsBytes(Map.of("schema", 1, "title", "Private",
                "paper_id", "A", "versions", List.of(Map.of("number", 1, "sourceSha256", digest)))));
        registered = Files.createDirectories(book.resolve("research")).resolve("claims.json");
        Files.write(registered, JSON.writeValueAsBytes(new KnowledgeIndex.Manuscript("A", 1, digest,
                List.of(claim("C1", "Private.A"), claim("C2", "Private.B")))));
    }

    private static KnowledgeIndex.Claim claim(String id, String name) {
        return new KnowledgeIndex.Claim(id, name, "graph", "Private claim", List.of(),
                KnowledgeIndex.Status.UNCHECKED, "", List.of(), List.of("private p.1"),
                new KnowledgeIndex.Evidence("private path", "author", "a".repeat(64)), List.of());
    }

    private static ClaimForm.Entry entry(String id, String name) {
        return new ClaimForm.Entry(id, 1, "Private text", "", List.of(), "", name);
    }

    @Test void exactNamesDoNotCertifyProofOrRevealMaterial() throws Exception {
        byte[] before = Files.readAllBytes(registered);
        var report = ClaimMapping.report(notebook, "A", 1, GAME, profile,
                List.of(entry("C2", "Private.B"), entry("C1", "Private.A")));
        assertTrue(report.contains("2 项编号"), report);
        assertTrue(report.contains("仍需核对"));
        assertFalse(report.contains("Private"));
        assertArrayEquals(before, Files.readAllBytes(registered));
    }

    @Test void catchesChangedClaimsAndPremisesEvenWhenLeanNamesStillMatch() {
        var rows = List.of(
                new ClaimForm.Entry("C1", List.of(2, 7), "Different statement", "无", List.of(), "", "Private.A"),
                new ClaimForm.Entry("C2", 3, "Private claim", "Unknown constraint", List.of(), "", "Private.B"));
        String result = ClaimMapping.report(notebook, "A", 1, GAME, profile, rows);
        assertTrue(result.contains("2 项编号和 Lean 声明名均与本页一致"), result);
        assertTrue(result.contains("结论文字不同或待补 1 项 · 正文第 2、7 行"), result);
        assertTrue(result.contains("前提文字不同或待补 1 项 · 正文第 3 行"), result);
        assertFalse(result.contains("Private"));
        assertFalse(result.contains("Different"));
        assertFalse(result.contains("Unknown"));
    }

    @Test void distinguishesMissingAndDifferentMappingsWithoutRevealingNames() {
        String report = ClaimMapping.report(notebook, "A", 1, GAME, profile,
                List.of(new ClaimForm.Entry("C2", List.of(2, 9), "Private claim", "无", List.of(), "", "Private.A"),
                        new ClaimForm.Entry("PrivateId", 5, "Private note", "无", List.of(), "private path", "")));
        assertTrue(report.contains("声明名缺失或不同 1 项，仅本页有 1 项，仅登记表有 1 项"), report);
        assertTrue(report.contains("Lean 声明名缺失或不同 · 正文第 2、9 行"), report);
        assertTrue(report.contains("仅本页有 · 正文第 5 行"), report);
        assertFalse(report.contains("Private"));
        assertFalse(report.contains("private"));
    }

    @Test void capsUnmatchedRowsEvenIfNoIdIsShared() {
        var local = IntStream.rangeClosed(11, 19)
                .mapToObj(n -> new ClaimForm.Entry("Local" + n, n, "Private claim", "无", List.of(), "", ""))
                .toList();
        String report = ClaimMapping.report(notebook, "A", 1, GAME, profile, local);
        assertTrue(report.contains("仅本页有 9 项，仅登记表有 2 项"), report);
        assertTrue(report.contains("仅本页有 · 正文第 11、12、13、14、15、16、17、18… 行"), report);
        assertFalse(report.contains("19"));
        assertFalse(report.contains("Local"));
        assertFalse(report.contains("文字相同"));
    }

    @Test void distinguishesBlankTargetsFromAnEmptyValidatedRegister() throws Exception {
        String digest = JSON.readValue(Files.readAllBytes(registered), KnowledgeIndex.Manuscript.class).sourceSha256();
        Files.write(registered, JSON.writeValueAsBytes(new KnowledgeIndex.Manuscript("A", 1, digest,
                List.of(claim("C1", "")))));
        var local = List.of(entry("C1", ""));
        String report = ClaimMapping.report(notebook, "A", 1, GAME, profile, local);
        assertTrue(report.contains("Lean 声明名缺失或不同 · 正文第 1 行"), report);
        Files.write(registered, JSON.writeValueAsBytes(new KnowledgeIndex.Manuscript("A", 1, digest, List.of())));
        String empty = ClaimMapping.report(notebook, "A", 1, GAME, profile, local);
        assertTrue(empty.contains("本版登记清单为空"), empty);
        assertTrue(empty.contains("仅本页有 · 正文第 1 行"), empty);
    }

    @Test void absentManifestCanBeReportedEvenBeforeThePublicRulesAreInstalled() throws Exception {
        Files.delete(registered);
        var report = ClaimMapping.report(notebook, "A", 1, directory, profile, List.of(entry("C1", "Private.A")));
        assertTrue(report.contains("尚无可用的同版登记"), report);
        assertFalse(Files.exists(registered));
    }

    @Test void avoidsStaleEditionsAndHandlesMissingRulesOrStaleIndex() throws Exception {
        assertTrue(ClaimMapping.report(notebook, "A", 2, GAME, profile, List.of()).contains("仅登记最新版"));
        assertTrue(ClaimMapping.report(notebook, "A", 1, directory, profile, List.of()).contains("公共研究规范"));
        Files.writeString(registered, Files.readString(registered).replace("\"edition\":1", "\"edition\":2"));
        assertTrue(ClaimMapping.report(notebook, "A", 1, GAME, profile, List.of()).contains("尚无可用的同版登记"));
    }

    @Test void incompleteOrRevokedPrivateConsentCannotUseInstalledPublicRules() throws Exception {
        var root = Files.createDirectory(directory.resolve("private-rules"));
        Files.createDirectories(root.resolve("docs/research"));
        String iteration = "docs/research/ITERATION_PROTOCOL.md";
        String storage = "docs/research/Research_Storage.md";
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"1":["%s","%s"]}}
                """.formatted(iteration, storage));
        Files.writeString(root.resolve(iteration), "local only\nCompare every claim.");
        Files.writeString(root.resolve(storage), "local only\nRetain the edition.");
        var selection = new RuleSelection(GAME, profile);
        selection.choosePrivate(root);
        selection.approve(selection.preview(iteration, "2"));
        var rows = List.of(entry("C1", "Private.A"), entry("C2", "Private.B"));
        assertTrue(ClaimMapping.report(notebook, "A", 1, GAME, profile, rows).contains("无法比对登记表"));
        selection.approve(selection.preview(storage, "2"));
        String matched = ClaimMapping.report(notebook, "A", 1, GAME, profile, rows);
        assertTrue(matched.contains("2 项编号"), matched);
        assertFalse(matched.contains("Retain the edition"));
        selection.revoke(iteration);
        assertTrue(ClaimMapping.report(notebook, "A", 1, GAME, profile, rows).contains("无法比对登记表"));
        assertTrue(ClaimMapping.report(notebook, "A", 1, GAME, directory.resolve("other"), rows).contains("2 项编号"));
    }
}
