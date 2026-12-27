package com.xenoamess.cyan_potion.laevateinn.crosspaper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchDeskPositionTest {
    private static final Path GAME = Path.of("").toAbsolutePath();
    @TempDir Path root;

    private void archive(String id, String source) throws Exception {
        Path paper = root.resolve("papers").resolve(id);
        Path tex = Files.createDirectories(paper.resolve("editions/v001")).resolve("main.tex");
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        Files.write(tex, bytes);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        Files.write(paper.resolve("paper.json"), new ObjectMapper().writeValueAsBytes(Map.of(
                "schema", 1, "paper_id", id, "title", "Same title",
                "versions", List.of(Map.of("number", 1, "sourceSha256", digest)))));
    }

    private String reportedId(Notebook notebook, String id) throws Exception {
        return SearchDesk.report(notebook, id, 1, GAME, root).lines()
                .filter(line -> line.startsWith("论文编号 ")).findFirst().orElseThrow().substring("论文编号 ".length());
    }

    @Test void reportedIdsWithTheSameLongPrefixSelectTheExactArchive() throws Exception {
        var notebook = new Notebook(GAME, root.resolve("profile"), root.resolve("papers"));
        String prefix = "a".repeat(26);
        String first = prefix + "1", second = prefix + "12345";
        archive(first, "Lemma");
        archive(second, "Other\nLemma");
        assertEquals(first, reportedId(notebook, first));
        String copied = reportedId(notebook, second);
        assertEquals(second, copied);
        String report = SearchDesk.save(notebook, first, 1, GAME, root, "词句=lemma\n范围=" + copied);
        assertTrue(report.contains("已查 1 版，命中 1 处") && report.contains("源码第 2 行"), report);
    }

    @Test void reportedIdsStillProtectCredentialLikeStringsAndAllowStandardUuids() throws Exception {
        var notebook = new Notebook(GAME, root.resolve("profile"), root.resolve("papers"));
        for (String id : List.of("x".repeat(32), "y".repeat(96), "a".repeat(25) + "token")) {
            archive(id, "Lemma");
            assertEquals("（已隐藏）", reportedId(notebook, id));
        }
        String uuid = "12345678-1234-1234-1234-123456789abc";
        archive(uuid, "Lemma");
        assertEquals(uuid, reportedId(notebook, uuid));
    }

    @Test void nonBreakingBlankRowsSeparateParagraphsButCommentsKeepOriginalLineNumbers() {
        for (String blank : List.of("\u00a0", "\u2007", "\u202f")) {
            var matches = new ArrayList<String>();
            var search = new TextSearch("𝑥≠𝑦", "全文", "", matches::add);
            search.tex("𝑥\r\n" + blank + "\r\n≠𝑦\r𝑥\n% note\n≠𝑦");
            assertEquals(List.of("源码第 4–6 行"), matches);
        }
    }
}
