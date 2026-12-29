package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class BibDeskTest {
    @TempDir Path home;

    private static final String FIRST = """
            @Article{Example:1,
              title = {A {Small} Example},
              author = "Demo, A.",
              doi = {https://doi.org/10.1234/Test.A},
              year = 2026,
              file = {private_attachment.pdf},
              note = {private_note},
              abstract = {unused_text},
              url = {https://example.invalid/?token=private}
            }
            """;
    private static final String NEXT = "@Book(Key2, title=\"Volume {Two}\", year=2025)";

    private String save(String form) throws IOException {
        return BibDesk.save(null, "", 0, home, home.resolve("profile"), form);
    }

    private String template() throws IOException {
        return BibDesk.template(null, "", 0, home, home.resolve("profile"));
    }

    private Path archive() {
        return home.resolve("profile/bibdesk/library.bib");
    }

    @Test void pasteAndNativeQueriesKeepOnlyBibliographicFields() throws IOException {
        String shell = template();
        assertFalse(Files.exists(archive().getParent()));
        assertTrue(save(shell + FIRST + NEXT).contains("新增 2 条"));
        var stored = Files.readString(archive());
        assertFalse(stored.contains("private"));
        assertFalse(stored.contains("unused_text"));
        assertTrue(template().contains("\\cite{Example:1}"));
        assertTrue(save(template() + "查找=demo").contains("A {Small} Example"));
        assertTrue(save("查看=Example:1").contains("10.1234/test.a"));
        assertTrue(save("目录=1").contains("Volume {Two}"));
        assertTrue(save("引用=Key2， Example:1,Key2").endsWith("\\cite{Key2,Example:1}"));
        assertFalse(save("引用=Key2,absent").contains("\\cite"));
        assertEquals(stored, Files.readString(archive()));
    }

    @Test void duplicateWithoutDoiMatchesByFieldsAndTypeRegardlessOfOrder() throws IOException {
        String result = save(NEXT + "\n@book{Other,year={2025},title={Volume {Two}}}");
        assertTrue(result.contains("新增 1 条"), result);
        assertTrue(result.contains("\\cite{Key2}"));
        assertFalse(template().contains("Other"));
    }

    @Test void aLargePasteAndSelectionRoundTripThroughTheTemplateAndTheManuscript() throws IOException {
        String stem = "key" + "x".repeat(84);
        var keys = IntStream.rangeClosed(1, 6000).mapToObj(i -> stem + i).toList();
        var batch = new StringBuilder(template());
        for (String key : keys) batch.append("@book{").append(key).append(",title={Volume ").append(key).append("}}\n");
        assertTrue(batch.length() > 524288);
        String feedback = save(batch.toString());
        assertTrue(feedback.contains("新增 6000 条"), feedback);
        byte[] before = Files.readAllBytes(archive());
        String preview = template();
        assertTrue(preview.contains("\\cite{" + keys.getLast() + "}"));
        String selection = String.join(",", keys.reversed());
        assertTrue(selection.length() > 524288);
        String result = save(preview + "引用=" + selection + "，" + keys.getFirst() + "," + keys.getLast());
        String command = result.substring(result.lastIndexOf('\n') + 1);
        assertTrue(command.equals("\\cite{" + selection + "}"), "保留全部键及首次指定的顺序");

        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "Count the trees.").id(), "").id();
        book.store().saveDraft(id, 0, "\\begin{document}\n" + command + "\n\\end{document}", null);
        String report = BibDesk.report(new Notebook(home, profile), id, 1, home, profile);
        assertTrue(report.contains("库中匹配 6000 个，未匹配 0 个"), report);
        assertFalse(report.contains("盘点不完整"));
        assertArrayEquals(before, Files.readAllBytes(archive()));
    }

    @Test void lateSelectionAndPasteErrorsReturnNoPartialCommandOrWrite() throws IOException {
        save(NEXT);
        byte[] before = Files.readAllBytes(archive());
        String repeated = "引用=" + "Key2,".repeat(110_000);
        assertTrue(save(repeated + "Key2").endsWith("\\cite{Key2}"));
        for (String suffix : new String[]{"", "key2", "missing", "，Key2"}) {
            String response = save(repeated + suffix);
            assertTrue(response.contains("未保存"));
            assertFalse(response.contains("\\cite"));
        }
        String head = "@comment{" + "a".repeat(524288) + "}\n" + FIRST;
        assertTrue(save(head + NEXT.replace("Two", "Changed")).contains("冲突"));
        assertTrue(save(head + "@book{invalid").contains("未保存"));
        assertArrayEquals(before, Files.readAllBytes(archive()));
    }

    @Test void canonicalDoiKeepsTheOriginalKeyAndVersion() throws IOException {
        save(FIRST);
        var old = Files.readString(archive());
        assertTrue(save(FIRST).contains("新增 0 条"));
        var feedback = save("@article{other,title={Another name},doi={doi:10.1234/TEST.A}}");
        assertTrue(feedback.contains("\\cite{Example:1}"));
        assertEquals(old, Files.readString(archive()));
    }

    @Test void keyConflictsRejectTheWholePasteWithoutOverwriting() throws IOException {
        save(FIRST);
        var old = Files.readString(archive());
        String feedback = save(NEXT + FIRST.replace("Small", "Different"));
        assertTrue(feedback.contains("冲突"));
        assertTrue(save(NEXT + NEXT.replace("Key2", "key2")).contains("冲突"));
        assertEquals(old, Files.readString(archive()));
    }

    @Test void malformedAndConflictingDoiFieldsShowTheActualRowsAndPreserveTheWholeLibrary() throws IOException {
        save(FIRST);
        var old = Files.readAllBytes(archive());
        String head = NEXT + "\r\n@article{Second,\r\n title={Another},\r\n";
        String duplicate = save(head + " doi={},\r\n DOI={10.1234/sample}}");
        assertTrue(duplicate.contains("第 5 行与第 4 行重复填写 DOI"), duplicate);
        String error = save(head + " doi={10.1234/a\u00a0b}}");
        assertTrue(error.contains("第 4 行，请核对 DOI"), error);
        assertArrayEquals(old, Files.readAllBytes(archive()));
    }

    @Test void conflictsPointToKeyLinesInEveryGroupIncludingTheExistingLibrary() throws IOException {
        save(FIRST);
        String old = Files.readString(archive());
        String result = save("\ufeff\r\n% paste\r\n@article{\r\n example:1, title={Other}}\r\n"
                + NEXT + "\r@comment{ignored\n@book{Key2,title={hidden}}}\n"
                + "@book{key2,title={private_title}}\n@book{fresh,title={Unused}}");
        assertTrue(result.contains("冲突共 2 组"), result);
        assertTrue(result.contains("第 1 组  Example:1（已有条目）  example:1（第 4 行）"), result);
        assertTrue(result.contains("第 2 组  Key2（第 5 行）  key2（第 8 行）"), result);
        assertFalse(result.contains("private_title"));
        assertEquals(old, Files.readString(archive()));
    }

    @Test void commentsNeverImportNestedEntriesAndLiteralValuesKeepPercentSigns() throws IOException {
        String response = save("""
                @Comment{hidden, \\}
                    @book{hidden,title={Secret}}
                }
                @COMMENT(outer (inner) {braced ) text}
                    @book(hidden, title={Secret})
                )
                @book{Real% after the key
                    , % before a field
                    title={50\\% of {X} and 50% of Y},
                    % @book{hidden,title={Secret}}
                    year=2026
                }
                """);
        assertTrue(response.contains("新增 1 条"), response);
        String stored = Files.readString(archive());
        assertFalse(stored.contains("Secret"));
        assertTrue(stored.contains("50\\% of {X} and 50% of Y"));
        assertTrue(save(NEXT + "\n@comment{unclosed\n" + FIRST).contains("第 2 行的多行注释未闭合"));
        assertEquals(stored, Files.readString(archive()));
    }

    @Test void longConflictGroupsStillLocateTheDifferentEntryAndLimitTheReport() throws IOException {
        StringBuilder batch = new StringBuilder((NEXT + "\n").repeat(12))
                .append(NEXT.replace("Two", "Three")).append('\n');
        for (int i = 0; i < 12; i++) {
            batch.append("@book{a").append(i).append(",title={One}}\n")
                    .append("@book{A").append(i).append(",title={Two}}\n");
        }
        String result = save(batch.toString());
        assertTrue(result.contains("冲突共 13 组"), result);
        assertTrue(result.contains("Key2（第 13 行）"), result);
        assertTrue(result.contains("仅列前 10 组"), result);
        assertFalse(result.contains("第 11 组"));
        assertFalse(Files.exists(archive()));
    }

    @Test void invalidInputAndNonliteralFieldsNeverImportAnyPart() throws IOException {
        for (String invalid : new String[]{"@article{key,year=2026}", "@misc{key,title=macro # {more}}",
                "@preamble{\"unsafe\"}", "@string{x=\"title\"}", "@book{key,title={unclosed}",
                "@book{k\\evil,title={a}}", "@book{key,title={\\input{secret}}}",
                "@book{key,title={C:\\private}}", "@book{key,title={a},title={b}}",
                "@article{key,title={ok},doi={not-a-doi}}"}) {
            String response = save(FIRST + invalid);
            assertTrue(response.contains("未保存"), invalid);
            assertFalse(Files.exists(archive()));
        }
        assertTrue(save("查看=a\n" + FIRST).contains("未保存"));
        assertFalse(Files.exists(archive()));
    }

    @Test void damagedOrRedirectedLibraryCannotBeReplaced() throws IOException {
        Files.createDirectories(archive().getParent());
        Files.writeString(archive(), "unknown-format");
        assertThrows(IOException.class, this::template);
        assertThrows(IOException.class, () -> save(NEXT));
        assertEquals("unknown-format", Files.readString(archive()));
        Files.delete(archive());
        Files.createDirectory(archive());
        assertThrows(IOException.class, () -> save(NEXT));
    }

    @Test void pagedDirectoryAllowsCopyingOlderKeysWithoutEditingAnything() throws IOException {
        var batch = new StringBuilder();
        for (int i = 1; i <= 16; i++) {
            batch.append("@book{key").append(i).append(",title={Volume ").append(i).append("}}\n");
        }
        assertTrue(save(batch.toString()).contains("新增 16 条"));
        assertTrue(template().contains("\\cite{key16}"));
        assertFalse(template().contains("\\cite{key1}"));
        assertTrue(save("目录=2").contains("\\cite{key1}"));
        assertTrue(save("目录=3").contains("最多 2 页"));
        assertTrue(save("目录=10000").contains("最多 2 页"));
        for (String invalid : new String[]{"0", "02", "-1", "+1", "1.5", "2147483648", "9".repeat(100)}) {
            assertTrue(save("目录=" + invalid).contains("未保存"), invalid);
        }
        assertTrue(save("查找=Volume").contains("缩小搜索范围"));
    }

    @Test void distinctConcurrentPastesRemainVisible() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> save(FIRST));
            var second = executor.submit(() -> save(NEXT));
            assertTrue(first.get().contains("新增 1 条"));
            assertTrue(second.get().contains("新增 1 条"));
        }
        assertTrue(template().contains("共 2 条"));
    }

    @Test void excerptOnlyIncludesVersionSpecificCountsAndBoundedNumericLocations() throws Exception {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var topic = notebook.topics().add("Private topic", "Count the paths in a small tree.");
        String id = notebook.start(topic.id(), "stable").id();
        String body = "Private contact example@example.invalid\n\\cite{Example:1}\n"
                + "\\cite{HiddenKey}\n".repeat(15) + "\\nocite{IgnoreMe}";
        notebook.saveDraft(id, 0, "Private title", body);
        assertEquals("", BibDesk.excerpt(notebook, id, 1, home, profile));
        save(FIRST);
        String first = BibDesk.excerpt(notebook, id, 1, home, profile);
        assertTrue(first.contains("库中匹配 1 个，未匹配 1 个"));
        assertTrue(first.contains("仅列前 12 处") && first.contains("L3:7") && first.contains("L14:7"));
        assertFalse(first.contains("L15:7"));
        assertTrue(first.length() < 2000);
        for (String hidden : new String[]{"Example", "private", "Private", "HiddenKey", "IgnoreMe", "Demo",
                "10.1234", "example@", "Key2", id, home.toString(), "本机共"}) {
            assertFalse(first.contains(hidden));
        }
        save(NEXT);
        byte[] before = Files.readAllBytes(archive());
        notebook.saveDraft(id, 1, "New title", "\\nocite{Key2}");
        assertEquals("", BibDesk.excerpt(notebook, id, 2, home, profile));
        assertEquals("", BibDesk.excerpt(notebook, id, 3, home, profile));
        assertEquals(first, BibDesk.excerpt(notebook, id, 1, home, profile));
        assertArrayEquals(before, Files.readAllBytes(archive()));
    }

    @Test void comparesOnlyTheSelectedEditionAndNeverExposesItsKeys() throws Exception {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var root = home.resolve("researches/paper-example");
        String tex = "\\cite{Example:1,hidden}\\cite{Example:1}\\nocite{Key2}";
        var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(tex.getBytes(UTF_8)));
        Files.createDirectories(root.resolve("editions/v001"));
        Files.writeString(root.resolve("editions/v001/main.tex"), tex);
        Files.writeString(root.resolve("paper.json"), """
                {"schema":1,"paper_id":"example","title":"private title",
                "versions":[{"number":1,"sourceSha256":"%s","pdfSha256":null,"created":"2026-12-27"}]}
                """.formatted(digest));
        save(FIRST + NEXT);
        var report = BibDesk.report(notebook, "example", 1, home, profile);
        assertTrue(report.contains("识别 2 个不同"), report);
        assertTrue(report.contains("库中匹配 1 个"));
        assertFalse(report.contains("Example:1"));
        assertFalse(report.contains("hidden"));
        var excerpt = BibDesk.excerpt(notebook, "example", 1, home, profile);
        assertTrue(excerpt.contains("库中匹配 1 个，未匹配 1 个"));
        assertFalse(excerpt.contains("Example:1") || excerpt.contains("hidden"));
        assertFalse(report.contains("private"));
        assertTrue(BibDesk.report(notebook, "example", 2, home, profile).contains("无法读取"));
        assertEquals(tex, Files.readString(root.resolve("editions/v001/main.tex")));
    }
}
