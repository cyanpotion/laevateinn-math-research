package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class PreprintDeskTest {
    @TempDir Path home;

    @Test void samePdfWithReplacedSourceOrNewBylineRequiresAnotherReview() throws IOException {
        Path profile = home.resolve("profile");
        Notebook first = new Notebook(home, profile);
        Notebook replaced = new Notebook(home, profile, home.resolve("restored"));
        byte[] pdf = PaperPdf.draft("Test", "Same bytes");
        first.store().create("paper", "Test");
        first.store().saveDraft("paper", "Original source", pdf);
        replaced.store().create("paper", "Test");
        replaced.store().saveDraft("paper", "Different source", pdf);
        String form = PreprintDesk.template(first, "paper", 1, home, profile)
                .replace("英文题名=", "英文题名=Manually entered");
        assertTrue(PreprintDesk.save(first, "paper", 1, home, profile, form).startsWith("已保存"));
        String opened = PreprintDesk.template(first, "paper", 1, home, profile);
        assertTrue(PreprintDesk.save(replaced, "paper", 1, home, profile, opened).startsWith("未保存"));
        assertTrue(PreprintDesk.excerpt(replaced, "paper", 1, home, profile).isEmpty());
        assertTrue(PreprintDesk.report(replaced, "paper", 1, home, profile).contains("重新核对"));
        assertFalse(PreprintDesk.excerpt(first, "paper", 1, home, profile).isEmpty());

        var book = new IdentityBook(profile);
        book.save("别名=甲\n英文署名=Private Name");
        assertEquals(opened, PreprintDesk.template(first, "paper", 1, home, profile));
        book.bind("paper", 1, "作者=甲");
        assertTrue(PreprintDesk.save(first, "paper", 1, home, profile, opened).startsWith("未保存"));
        assertTrue(PreprintDesk.excerpt(first, "paper", 1, home, profile).isEmpty());
        String review = PreprintDesk.template(first, "paper", 1, home, profile);
        assertTrue(review.contains("重新核对") && review.contains("Manually entered"));
        assertFalse(review.contains("Private Name"));
        assertTrue(PreprintDesk.save(first, "paper", 1, home, profile, review).startsWith("已保存"));
        book.save("别名=甲\n英文署名=New Name");
        assertFalse(PreprintDesk.excerpt(first, "paper", 1, home, profile).isEmpty());
        assertFalse(PreprintDesk.template(first, "paper", 1, home, profile).contains("New Name"));
    }

    @Test void expandedEditorTextCannotReplaceAReadableDraftWithOneThatCannotReopen() throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        String id = notebook.importPdf(Files.write(home.resolve("test.pdf"), PaperPdf.draft("Test", "Abstract"))).id();
        String draft = PreprintDesk.template(notebook, id, 1, home, profile).replace("英文题名=", "英文题名=Previous");
        assertTrue(PreprintDesk.save(notebook, id, 1, home, profile, draft).startsWith("已保存"));
        String original = PreprintDesk.template(notebook, id, 1, home, profile);
        // Pasting a compact form fits the input limit, but generated guidance pushes it over on reopen.
        String field = "abc ".repeat(8186).strip();
        String compact = "英文题名=" + field + "\n摘要=" + field + "\nAI 披露=" + field + "\n关键词=" + field;
        String formatted = ReleaseMetadata.parse(compact).form();
        assertTrue(compact.length() < 131_072 && formatted.length() > 131_072);
        String prefix = original.substring(0, original.indexOf("# 只填拟公开内容"));
        String result = PreprintDesk.save(notebook, id, 1, home, profile, prefix + compact);
        assertTrue(result.startsWith("未保存"), result);
        assertEquals(original, PreprintDesk.template(new Notebook(home, profile), id, 1, home, profile));

        // Older clients accepted compact input and stored the expanded form. It must remain recoverable.
        String hash = PreprintPdf.digest(notebook, id, 1);
        ReleaseDraft.save(profile, id, 1, hash, ReleaseDraft.read(profile, id, 1, hash),
                "站点=沙盒\n本机账号=\n" + formatted);
        var reopened = new Notebook(home, profile);
        String recovered = PreprintDesk.template(reopened, id, 1, home, profile);
        assertTrue(recovered.endsWith(formatted));
        assertTrue(PreprintDesk.save(reopened, id, 1, home, profile,
                recovered.replace(field, "shorter")).startsWith("已保存"));
        assertTrue(PreprintDesk.template(reopened, id, 1, home, profile).contains("英文题名=shorter"));
    }

    @Test void reviewAndSaveStayLocalAndKeepPublicFieldsOutOfTheReport() throws IOException {
        var game = Files.isDirectory(Path.of("math_research_public")) ? Path.of(".") : Path.of("src/laevateinn-math-research");
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var id = notebook.start(notebook.topics().add("Paths", "How many paths?").id(), "stable").id();
        var paper = notebook.saveDraft(id, "Local note", "This draft is synthetic.");
        var head = paper.directory().resolve(".git/refs/heads/master");
        var before = Files.readString(head);
        String initial = PreprintDesk.report(notebook, id, 1, game, profile);
        String blank = PreprintDesk.template(notebook, id, 1, game, profile);
        assertTrue(initial.contains("待补充"));
        assertTrue(initial.contains("纯文本预览"));
        assertTrue(initial.contains("SHA-256 " + PreprintPdf.digest(notebook, id, 1)));
        var rules = new RuleLoader(game.resolve("math_research_public")).snapshot("zenodo_preprint", RuleLoader.Role.COORDINATOR);
        assertTrue(initial.contains(rules.digest().substring(0, 12)));
        assertFalse(Files.exists(profile.resolve("preprint-drafts")));
        String form = blank.replace("站点=沙盒", "站点=正式站").replace("本机账号=", "本机账号=my-label")
                .replace("作者=", "作者=Test, Author|Example Lab|").replace("英文题名=", "英文题名=Some paths")
                .replace("摘要=", "摘要=We count simple paths.").replace("AI 披露=", "AI 披露=Editing assistance only.")
                .replace("日期=", "日期=2026-01-31").replace("许可=", "许可=cc-by-4.0");
        String result = PreprintDesk.save(notebook, id, 1, game, profile, form.replace("\n", "\r\n"));
        assertTrue(result.startsWith("已保存"), result);
        assertTrue(result.contains("必填项已填写"));
        assertTrue(result.contains("正式站"));
        assertTrue(result.contains("本次仅准备本机草稿，未上传或公开"));
        for (String privateField : new String[]{"Example Lab", "Test, Author", "my-label", "Some paths",
                "Editing assistance only", home.toString()}) assertFalse(result.contains(privateField));
        assertFalse(Files.exists(profile.resolve("publications")));
        assertEquals(before, Files.readString(head));
        var restored = new Notebook(home, profile);
        assertTrue(PreprintDesk.template(restored, id, 1, game, profile).contains("作者=Test, Author|Example Lab|"));
        assertTrue(PreprintDesk.save(restored, id, 1, game, profile, blank).startsWith("未保存"));
        assertEquals(1, restored.run(id).orElseThrow().step());
    }

    @Test void samePdfInAnotherPaperOrEditionCannotReuseTheForm() throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        byte[] pdf = PaperPdf.draft("Test", "Abstract");
        for (String id : new String[]{"p1", "p2"}) {
            notebook.store().create(id, "Same title");
            notebook.store().saveDraft(id, "notes", pdf);
        }
        notebook.store().saveDraft("p1", "new notes", pdf);
        String form = PreprintDesk.template(notebook, "p1", 1, home, profile);
        assertTrue(PreprintDesk.save(notebook, "p1", 2, home, profile, form).startsWith("未保存"));
        assertTrue(PreprintDesk.save(notebook, "p2", 1, home, profile, form).startsWith("未保存"));
        assertTrue(PreprintDesk.save(notebook, "p1", 1, home, home.resolve("other"), form).startsWith("未保存"));
        assertTrue(PreprintDesk.save(notebook, "p1", 1, home, profile,
                form.replace("本机账号=", "本机账号=test@example.invalid")).startsWith("未保存"));
        assertFalse(Files.exists(profile.resolve("preprint-drafts")));
        assertTrue(PreprintDesk.save(notebook, "p1", 1, home, profile,
                form.replace("英文题名=", "英文题名=Title")).startsWith("已保存"));
        assertFalse(PreprintDesk.template(notebook, "p1", 2, home, profile).contains("Title"));
        assertTrue(PreprintDesk.report(notebook, "p1", 1, home, profile).contains("规范未就绪"));
    }

    @Test void importAndCorruptionAreNotMistakenForReleaseAuthority() throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var file = Files.write(home.resolve("synthetic.pdf"), PaperPdf.draft("Test", "Synthetic paper"));
        String id = notebook.importPdf(file).id();
        assertTrue(PreprintDesk.report(notebook, id, 1, home, profile).contains("只读导入件"));
        String form = PreprintDesk.template(notebook, id, 1, home, profile);
        assertThrows(IOException.class, () -> PreprintDesk.template(notebook, id, 0, home, profile));
        Files.writeString(notebook.store().pdf(id, 1).orElseThrow(), "corrupted");
        String failure = PreprintDesk.save(notebook, id, 1, home, profile, form);
        assertTrue(failure.startsWith("未保存"));
        assertFalse(failure.contains(home.toString()));
        assertFalse(Files.exists(profile.resolve("preprint-drafts")));
    }

    @Test void skippedStepsRemainVisibleAfterAnExplicitBypass() throws IOException {
        var profile = home.resolve("profile");
        var notebook = new Notebook(home, profile);
        var id = notebook.start(notebook.topics().add("Colourings", "How many?").id(), "stable", 10).id();
        notebook.saveDraft(id, "Local note", "Synthetic.");
        var run = notebook.run(id).orElseThrow();
        for (int step = 1; step <= 7; step++) {
            for (int count = 0; count < run.limit(); count++) {
                run = run.dispatch("r", "rules");
                run = run.finish(run.pending().id(), StepReport.unverified("r", "Not yet checked"));
            }
            run = LegacySkip.skip(run);
        }
        notebook.saveRun(id, run);
        String result = PreprintDesk.report(notebook, id, 1, home, profile);
        assertTrue(result.contains("本机形式化已跳过"));
        assertTrue(result.contains("参考文献已跳过"));
        assertFalse(result.contains("有历史通过回执"));
    }
}
