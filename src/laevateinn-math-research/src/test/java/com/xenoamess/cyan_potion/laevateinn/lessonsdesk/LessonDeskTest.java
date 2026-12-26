package com.xenoamess.cyan_potion.laevateinn.lessonsdesk;

import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class LessonDeskTest {
    @TempDir Path root;
    private Path game, profile, collection, library;
    private Notebook notebook;

    @BeforeEach void open() throws Exception {
        game = Files.createDirectory(root.resolve("game"));
        profile = root.resolve("private-profile");
        collection = root.resolve("private-collection");
        library = game.resolve("paper_lessons_learned");
        seed("alpha", "private-draft", 1);
        seed("beta", "unrelated-draft", 1);
        notebook = new Notebook(game, profile, collection);
    }

    @Test void formAndReportAreReadOnlyAndDoNotExposeSourceOrCreateAWorkflow() throws Exception {
        assertTrue(report(1).contains("本版关联 0 条"));
        String template = template(1);
        assertTrue(template.endsWith("否"));
        assertNoPrivateData(template + report(1));
        assertTrue(report(0).contains("选择已保存"));
        assertTrue(report(3).contains("无法核对"));
        assertTrue(notebook.run("alpha").isEmpty());
        assertFalse(Files.exists(library));
    }

    @Test void approvedManualReviewPersistsAcrossReopenWithExactEditionLinksAndNoShelving() throws Exception {
        String form = fill(template(1), "检查端点");
        assertTrue(save(1, form).contains("已回读"));
        byte[] firstCopy = Files.readAllBytes(library.resolve("alpha.md"));
        notebook = new Notebook(game, profile, collection);
        assertTrue(save(1, form).contains("本版关联 1 条"));
        assertArrayEquals(firstCopy, Files.readAllBytes(library.resolve("alpha.md")));
        assertTrue(save(1, fill(template(1), "列出例外")).contains("本版关联 2 条"));
        assertTrue(report(1).contains("检查端点"));
        assertTrue(report(1).contains("列出例外"));
        assertTrue(report(1).contains("本篇索引已关联"));
        assertTrue(report(1).contains("检查表已关联"));
        seed("alpha", "private-draft", 2);
        assertTrue(template(1).contains("历史版本仅供查阅"));
        assertTrue(save(1, form).contains("未保存"));
        assertTrue(report(1).contains("检查端点"));
        assertTrue(report(2).contains("本版关联 0 条"));
        assertFalse(report(2).contains("检查端点"));
        assertFalse(LessonDesk.report(notebook, "beta", 1, game, profile).contains("检查端点"));
        assertEquals(2, new LessonBook(game).select(List.of("alpha")).size());
        for (String file : List.of("alpha.md", "README.md", "paper_checklist.md")) {
            assertNoPrivateData(Files.readString(library.resolve(file)));
        }
        assertNoPrivateData(report(1));
        assertFalse(Files.exists(collection.resolve("paper_lessons_learned")));
        assertFalse(Files.exists(profile.resolve("paper_lessons_learned")));
        assertEquals(Notebook.Kind.NOTES, notebook.kind("alpha"));
        assertTrue(notebook.run("alpha").isEmpty());
        assertEquals("private-draft1", notebook.store().readVersion("alpha", 1));
    }

    @Test void rejectsMissingConsentMalformedFieldsAndIdentifiersBeforeWriting() throws Exception {
        String approved = fill(template(1), "检查端点");
        String denied = approved.substring(0, approved.length() - 1) + "否";
        for (String input : List.of(denied, approved + "\n额外的输入", approved.replace("检查端点", ""),
                approved.replace("检查端点", "owner@example.invalid"),
                approved.replace("检查端点", "C:\\private-profile\\draft"),
                approved.replace("检查端点", "API_KEY=private-draft"),
                approved.replace("【后来发现】", "【当时判断】"))) {
            String result = save(1, input);
            assertTrue(result.contains("未保存"));
            assertNoPrivateData(result);
        }
        assertFalse(Files.exists(library));
    }

    @Test void refusesFormsCarriedAcrossPapersEditionsAndReplacedArchives() throws Exception {
        String approved = fill(template(1), "检查端点");
        assertTrue(save(2, approved).contains("未保存"));
        assertTrue(LessonDesk.save(notebook, "beta", 1, game, profile, approved).contains("存档不符"));
        seed("alpha", "new-content", 1);
        assertTrue(save(1, approved).contains("存档不符"));
        assertFalse(Files.exists(library));
    }

    @Test void associationUsesTheRegisteredDigestAndReportPreviewsAreBounded() throws Exception {
        String longText = "核对边界".repeat(45) + "最后的提醒";
        String result = save(1, fill(template(1), longText));
        assertTrue(result.contains("核对边界"));
        assertTrue(result.contains("…"));
        assertFalse(result.contains("最后的提醒"));
        assertEquals(longText, new LessonBook(game).select(List.of("alpha")).getFirst().nextCheck());
        seed("alpha", "replacement", 1);
        assertTrue(report(1).contains("本版关联 0 条"));
        assertFalse(report(1).contains("核对边界"));
    }

    @Test void missingLinksCanBeRepairedButDamagedEntriesAreNeverReplacedOrEchoed() throws Exception {
        String form = fill(template(1), "检查端点");
        save(1, form);
        Files.delete(library.resolve("README.md"));
        Files.delete(library.resolve("paper_checklist.md"));
        assertTrue(report(1).contains("本篇索引缺项"));
        assertTrue(report(1).contains("检查表缺项"));
        assertFalse(Files.exists(library.resolve("README.md")));
        assertTrue(save(1, form).contains("检查表已关联"));
        Path article = library.resolve("alpha.md");
        Files.writeString(article, "private-draft");
        assertTrue(report(1).contains("无法核对"));
        assertNoPrivateData(report(1));
        assertTrue(save(1, form).contains("未能确认保存"));
        assertEquals("private-draft", Files.readString(article));
    }

    private void assertNoPrivateData(String text) {
        assertFalse(text.contains(root.toString()));
        assertFalse(text.contains("private-"));
        assertFalse(text.contains("owner@example.invalid"));
    }

    private String template(int edition) throws IOException {
        return LessonDesk.template(notebook, "alpha", edition, game, profile);
    }

    private String report(int edition) throws IOException {
        return LessonDesk.report(notebook, "alpha", edition, game, profile);
    }

    private String save(int edition, String text) throws IOException {
        return LessonDesk.save(notebook, "alpha", edition, game, profile, text);
    }

    private static String fill(String form, String action) {
        return form.replace("【当时判断】", "【当时判断】端点也成立")
                .replace("【后来发现】", "【后来发现】闭区间左端不成立")
                .replace("【证据位置】", "【证据位置】引理三的反例 E03")
                .replace("【适用边界】", "【适用边界】开区间")
                .replace("【下次先查什么】", "【下次先查什么】" + action)
                .replace("】否", "】是").replace("\n", "\r\n");
    }

    // Registered synthetic archives. No Git, user account, document processor or model is involved.
    private void seed(String id, String manuscript, int editions) throws Exception {
        Path paper = collection.resolve(id);
        var versions = new java.util.ArrayList<String>();
        for (int i = 0; i < editions; i++) {
            Path source = Files.createDirectories(paper.resolve("editions/v00" + (i + 1))).resolve("main.tex");
            String text = manuscript + (i + 1);
            Files.writeString(source, text);
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
            versions.add("""
                    {"number":%d,"created":"2026-01-01","sourceSha256":"%s","pdfSha256":null}
                    """.formatted(i + 1, sha));
        }
        Files.writeString(paper.resolve("paper.json"), """
                {"schema":1,"paper_id":"%s","title":"private-title","versions":[%s]}
                """.formatted(id, String.join(",", versions)));
    }
}
