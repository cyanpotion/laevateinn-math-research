package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Rebuild a single self-contained English article. No arbitrary TeX, shell, Git or network input. */
public final class LocalReproduction {
    private LocalReproduction() { }

    private static final String DEPENDENCIES = "缺少可用的本机 pdfLaTeX。请检查 MiKTeX 或 TeX Live、article、"
            + "amsmath、amssymb、字体映射和预生成格式。未安装或下载任何依赖。";
    private static final Pattern PRIVATE = Pattern.compile(
            "(?imu)\\b(?:orcid|mailto|github_pat_|gh[pousr]_|bearer\\h|sk-(?:proj-|svcacct-)?[\\w-]{8,})"
            + "|\\b\\d{4}-\\d{4}-\\d{4}-\\d{3}[\\dX]\\b"
            + "|\\b(?:token|secret|api[_ -]?key|password|cookie|authorization)\\h*[:=]"
            + "|https?://\\S*[@?]|(?:^|\\s)(?:/|~/)[\\w.-]+/|\\\\\\\\|\\bfile:"
            + "|^\\h*#*\\h*(?:authors?|affiliations?|correspondence|acknowledg(?:e)?ments?|"
            + "e-?mail|institution|address|funding|department of|university of)\\b"
            + "|^\\h*(?:assistant|system|user|developer|by)\\h*[:=]|(?:^|\\s)\\S+@\\S+"
            + "|^\\h*by\\h+(?-i:\\p{Lu}\\p{L}+[.\\h-]+\\p{Lu}\\p{L}+)\\h*$"
            + "|\\b(?:zenodo|openai)[_ -]?(?:token|key)\\b");
    private static final Pattern ENGLISH = Pattern.compile("[a-zA-Z]{2,}");

    /** Only fixed, player-facing diagnostics may be displayed by the desktop. */
    public static final class Notice extends IOException {
        private static final long serialVersionUID = 1L;
        private Notice(String message) { super(message); }
    }

    /** The manuscript and selected policy are local. Only the bundled rulesSha256 belongs in a portable ZIP. */
    public record Preview(String id, int edition, String sourceSha256, String rulesSha256, boolean compiled,
                          Notebook.Draft draft, String selectedRulesSha256, String selectionRevision) {
        @Override public String toString() { return "Preview[edition=" + edition + "]"; }
    }

    /** Re-read the selected, one-based archive before asking the player to authorize a build. */
    public static Preview preview(Notebook book, String id, int edition, Path home) throws IOException {
        String rules = bundledRules(home);
        var loader = book.rules();
        String selection, selectedRules;
        try {
            selection = loader.selectionRevision();
            var snapshot = loader.snapshot("reproduction", RuleLoader.Role.COORDINATOR);
            selectedRules = snapshot.digest();
            if (!selection.equals(loader.selectionRevision())
                    || !snapshot.privateSource() && !rules.equals(selectedRules)) throw new IOException();
        } catch (IOException | SecurityException invalid) {
            throw new Notice("当前复现规范未就绪，请核对所选规范库与私人摘录核准。");
        }
        var draft = book.draft(id, edition).orElseThrow(() -> new Notice("该版本缺少可重建的英文稿，请先保存正文。"));
        boolean compiled = book.store().readBuildRecord(id, edition, 65536).isPresent();
        String archived = book.store().readVersion(id, edition);
        if (compiled && !book.articleBuildVerified(id, edition)) {
            throw new Notice("无法核对这版排版记录，请检查本机存档。");
        }
        if (!compiled && ArticleSource.read(archived).isPresent()) {
            throw new Notice("已排版稿件缺少本版构建记录，不能按手录笔记重建。");
        }
        String source = clean(draft, compiled ? archived : null);
        return new Preview(id, edition, RebuiltZip.digest(source.getBytes(UTF_8)), rules, compiled, draft,
                selectedRules, selection);
    }

    private static String bundledRules(Path home) throws Notice {
        try {
            return new RuleLoader(home.resolve("math_research_public")).snapshot("reproduction",
                    RuleLoader.Role.COORDINATOR).digest();
        } catch (IOException | SecurityException invalid) {
            throw new Notice("复现规范不完整，请检查游戏随附的公共规范库。");
        }
    }

    private static String clean(Notebook.Draft draft, String archived) throws Notice {
        String text = draft.title() + "\n" + draft.body();
        try {
            OutboundMaterial.check(text, true);
            if (PRIVATE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find()
                    || !ENGLISH.matcher(draft.title()).find() || !ENGLISH.matcher(draft.body()).find()
                    || text.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)) {
                throw new IOException();
            }
            String source = archived == null ? ArticleSource.write(draft.title(), draft.body())
                    : ArticleSource.regenerate(draft.title(), draft.body(), archived);
            if (!ExportChecks.disclosure(Map.of(Material.SOURCE, source.getBytes(UTF_8)))
                    .equals(ReproductionBundle.DISCLOSURE)) throw new IOException();
            return source;
        } catch (OutOfMemoryError | StackOverflowError unavailable) {
            throw new Notice("可用内存不足或源码结构过深，未完成脱敏检查。");
        } catch (IOException risk) {
            throw new Notice("请先核对英文稿，移除署名、致谢、联系方式、本机路径、凭据或外部命令，再保存新版本。");
        }
    }

    /** Freeze the whole input archive for the second, explicit verification prompt. */
    public static String archiveDigest(Path file) throws IOException {
        return RebuiltZip.fileDigest(file);
    }

    /** Authorize only the exact preview and a new local ZIP outside the paper collection. */
    public static String export(Notebook book, String id, Path home, Preview approved, Path target)
            throws IOException, InterruptedException {
        if (!target.isAbsolute() || target.startsWith(book.store().open(id).directory().getParent())) throw new IOException();
        Path parent = target.getParent();
        Object key = directory(parent);
        ReproductionBundle.checkArchiveName(target);
        int version = approved.edition();
        if (!approved.equals(preview(book, id, version, home))) throw new Notice("稿件或规范已变化，请重新核对。");
        String source = clean(approved.draft(), approved.compiled() ? book.store().readVersion(id, version) : null);
        if (!approved.sourceSha256().equals(RebuiltZip.digest(source.getBytes(UTF_8)))) throw new IOException();
        var result = compile(approved.draft(), source);
        byte[] pdf = result.pdf();
        if (approved.compiled()) {
            var saved = book.readingPdf(id, version);
            if (!saved.compiled()) throw new Notice("无法核对这版排版记录，请检查本机存档。");
            compare(saved.bytes(), PaperPdf.validateCompiled(saved.bytes()), pdf);
        }
        String engine = result.log().lines().filter(s -> s.startsWith("engine=")).findFirst()
                .orElseThrow(IOException::new).substring("engine=".length());
        var pack = new RebuiltZip(version, approved.rulesSha256(), engine, approved.draft(), pdf, source);
        if (!key.equals(directory(parent))) throw new IOException();
        Path partial = Files.createTempFile(parent, ".anonymous-", ".tmp");
        Object fileKey = RecoveryFiles.fileKey(partial);
        boolean published = false;
        try {
            var generated = SnapshotZip.sha256();
            try (var out = new DigestOutputStream(Files.newOutputStream(partial, NOFOLLOW_LINKS), generated)) {
                pack.write(out);
            }
            String digest = HexFormat.of().formatHex(generated.digest());
            String report = verify(home, partial, digest);
            if (!key.equals(directory(parent)) || !approved.equals(preview(book, id, version, home))
                    || !digest.equals(archiveDigest(partial))) throw new IOException();
            ReproductionBundle.checkArchiveName(target);
            if (Thread.interrupted()) throw new InterruptedException();
            if (!fileKey.equals(RecoveryFiles.fileKey(partial))) throw new IOException();
            Files.move(partial, target);
            published = true;
            return "已另存本机脱敏复现包。未上传。\n" + (approved.compiled()
                    ? "已与存档 PDF 逐页比对。\n" : "原稿为手录笔记，本次首次排版。\n") + report;
        } finally {
            if (!published && key.equals(directory(parent)) && Files.exists(partial, NOFOLLOW_LINKS)
                    && fileKey.equals(RecoveryFiles.fileKey(partial))) Files.delete(partial);
        }
    }

    private static Object directory(Path parent) throws IOException {
        if (parent == null) throw new IOException();
        return parent.equals(parent.getRoot()) ? Files.getFileStore(parent) : RecoveryFiles.fileKey(parent);
    }

    /** Verify the exact package independently of the original player, collection or archive. */
    public static String verify(Path home, Path file, String approvedDigest) throws IOException, InterruptedException {
        String policy = bundledRules(home);
        var pack = RebuiltZip.read(file, approvedDigest);
        // A matching ZIP digest cannot vouch for the provenance of a received PDF.
        int expectedPages = PaperPdf.readBook(pack.pdf, PDDocument::getNumberOfPages);
        var result = compile(pack.draft, clean(pack.draft, pack.source()));
        byte[] replay = result.pdf();
        compare(pack.pdf, expectedPages, replay);
        if (!policy.equals(bundledRules(home)) || !approvedDigest.equals(archiveDigest(file))) throw new IOException();
        return "第 " + pack.edition + " 版已从包内源码在新目录重编，" + expectedPages + " 页在 96 DPI 下渲染一致。\n"
                + (java.util.Arrays.equals(pack.pdf, replay) ? "PDF 文件逐字节相同。" : "PDF 字节有差异，逐页图像相同。")
                + "本次仅核对排版，未执行实验、形式化验证或引文审核。\n"
                + "打包引擎  " + pack.engine + "\n本机  " + result.log().lines().findFirst().orElseThrow() + "\n"
                + (policy.equals(pack.rules) ? "随附公共复现规范摘要一致。" : "当前公共规范与打包时不同。")
                + "摘要不能证明来源身份。\nZIP SHA-256\n" + approvedDigest;
    }

    private static TexCompiler.Result compile(Notebook.Draft draft, String source)
            throws IOException, InterruptedException {
        if (!TexCompiler.available()) throw new Notice(DEPENDENCIES);
        try {
            return TexCompiler.compile(draft.title(), draft.body(), source);
        } catch (IOException failed) {
            throw new Notice("本机重编失败。请检查公式、排版依赖和临时目录权限，未验证通过。");
        }
    }

    private static void compare(byte[] expected, int expectedPages, byte[] actual) throws IOException, InterruptedException {
        if (expectedPages != PaperPdf.validateCompiled(actual)) {
            throw new Notice("重编后 PDF 页数不同。请检查字体、排版引擎和依赖版本。");
        }
        try {
            List<String> a = pages(expected);
            List<String> b = pages(actual);
            if (a.size() != expectedPages || b.size() != expectedPages) throw new IOException();
            for (int i = 0; i < a.size(); i++) {
                if (!a.get(i).equals(b.get(i))) {
                    throw new Notice("重编后第 " + (i + 1) + " 页图像不同。请核对正文、字体和排版环境。");
                }
            }
        } catch (OutOfMemoryError | StackOverflowError unavailable) {
            throw new Notice("可用内存不足或 PDF 结构过深，未完成逐页核对。");
        }
    }

    // Compare visible pages at a fixed scale. Never publish or treat the PDF file ID as a layout guarantee.
    private static List<String> pages(byte[] pdf) throws IOException, InterruptedException {
        if (!PdfDisclosure.inspect(pdf, List.of(), "", "", List.of()).isEmpty()) throw new IOException();
        try (var source = new RandomAccessReadBuffer(pdf); var document = new PDFParser(source).parse(false)) {
            var pages = new ArrayList<String>();
            var renderer = new PDFRenderer(document);
            for (int i = 0; i < document.getNumberOfPages(); i++) {
                if (Thread.interrupted()) throw new InterruptedException();
                var page = document.getPage(i);
                var box = page.getCropBox();
                if (!(box.getWidth() >= 100 && box.getWidth() <= 1000 && box.getHeight() >= 100
                        && box.getHeight() <= 1400) || page.getRotation() != 0) throw new IOException();
                // The article template cannot produce images, forms, annotations or multimedia.
                var resources = page.getResources();
                if (resources == null || resources.getXObjectNames().iterator().hasNext()
                        || resources.getShadingNames().iterator().hasNext()
                        || resources.getPatternNames().iterator().hasNext()) throw new IOException();
                var image = renderer.renderImageWithDPI(i, 96, ImageType.RGB);
                var hash = SnapshotZip.sha256();
                int[] row = new int[image.getWidth()];
                var bytes = java.nio.ByteBuffer.allocate(row.length * Integer.BYTES);
                var pixels = bytes.asIntBuffer();
                for (int y = 0; y < image.getHeight(); y++) {
                    image.getRGB(0, y, row.length, 1, row, 0, row.length);
                    pixels.put(0, row);
                    hash.update(bytes.array());
                }
                pages.add(image.getWidth() + "x" + image.getHeight() + "-" + HexFormat.of().formatHex(hash.digest()));
            }
            return pages;
        }
    }
}
