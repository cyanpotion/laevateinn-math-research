package com.xenoamess.cyan_potion.laevateinn.texbuild;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TexCompilerTest {
    private static final String TITLE = "An elementary identity";
    private static final String BODY = """
            # Proof
            For any real number $x \\in \\mathbb{R}$ the claim follows by expansion.
            $$ (1+x)^2=1+2x+x^2. $$
            A consistency check at 50% gives $\\frac{1}{2}$.
            """;

    private static IdentityBook.Snapshot selection(Path profile) throws IOException {
        var authors = new IdentityBook(profile);
        authors.save("""
                别名=甲
                英文署名=Élodie Synthetic
                机构=Fictional Lab_A & Co.
                邮箱=example_author@example.invalid
                ORCID=0000-0000-0000-001X
                地址=Undisclosed
                """);
        authors.save("别名=乙\n英文署名=José Example");
        return authors.preview("作者=甲|机构,邮箱,ORCID\n作者=乙\n致谢=50% #1 {trial} $5 ^ ~\nAI使用说明=Language review.");
    }

    @Test void signingSubstitutesOnlyTheVerifiedSelectionAndCannotBypassTheAnonymousCompiler(@TempDir Path profile)
            throws Exception {
        String source = ArticleSource.write(TITLE, BODY);
        var selected = selection(profile);
        String signed = TexCompiler.signedSource(source, selected);
        assertEquals(source.replace("The author thanks Dr.", "The authors thank Dr.")
                .replace("\\author{}", "\\makeatletter\\let\\@fnsymbol\\@arabic\\makeatother\n"
                + "\\DeclareTextSymbol{\\textdollar}{OT1}{36}\n" + selected.latex()), signed);
        var plain = new IdentityBook(profile).preview("作者=甲");
        assertEquals(source.replace("\\author{}", plain.latex()), TexCompiler.signedSource(source, plain));
        assertTrue(signed.contains("Élodie Synthetic"));
        assertTrue(signed.contains("Fictional Lab\\_A \\& Co."));
        assertTrue(signed.contains("\\and José Example"));
        assertTrue(signed.contains("https://orcid.org/0000-0000-0000-001X"));
        assertTrue(signed.contains("50\\% \\#1 \\{trial\\} \\$5 \\textasciicircum{} \\textasciitilde{}"));
        assertFalse(signed.contains("Undisclosed"));
        assertTrue(ArticleSource.read(signed).isEmpty());
        assertThrows(IOException.class, () -> TexCompiler.compile(TITLE, BODY, signed));
        for (String bad : List.of(source + "% edited", signed, "\\input{dummy}", source.replace("%!", "%!!"),
                source.replace("\\author{}", "\\author{Synthetic}"),
                source.replace("Proof", "\\write18{dummy}"), ArticleSource.write(TITLE, "See /home/Private/path"),
                ArticleSource.write(TITLE, "Unbalanced $\\left( x$"))) {
            var error = assertThrows(IOException.class, () -> TexCompiler.signedSource(bad, selected));
            assertFalse(error.getMessage().contains("Synthetic"));
            assertNull(error.getCause());
            assertThrows(IOException.class, () -> TexCompiler.compileSigned(bad, selected));
        }
        assertThrows(IOException.class, () -> TexCompiler.signedSource(null, selected));
        assertThrows(IOException.class, () -> TexCompiler.signedSource(source, null));
        var anonymous = new IdentityBook(profile).preview("");
        assertThrows(IOException.class, () -> TexCompiler.compileSigned(source, anonymous));
        assertThrows(IOException.class, () -> TexCompiler.signedSource(source, anonymous));
    }

    @Test void authorAndDeclarationFieldsCannotInjectCommandsPathsOrInvisibleText() throws Exception {
        String source = ArticleSource.write(TITLE, BODY);
        for (String value : List.of("Private \\input{notes}", "Private ^^5cwrite", "D:/Private/record",
                "\\\\Private\\share", "Private/record.tex", "/tmp/Private", "Private\u200D",
                "Private 😊", "Private \\thanks{extra}")) {
            for (var invalid : List.of(
                    new IdentityBook.Snapshot(List.of(Map.of("英文署名", value)), Map.of()),
                    new IdentityBook.Snapshot(List.of(Map.of("英文署名", "Example")), Map.of("贡献", value)))) {
                var error = assertThrows(IOException.class, () -> TexCompiler.compileSigned(source, invalid));
                assertFalse(error.getMessage().contains("Private"));
                assertNull(error.getCause());
            }
        }
        assertFalse(new TexCompiler.Result(new byte[0], "Private diagnostics").toString().contains("Private"));
    }

    @Test void creditAndCodexModelsAreIndependentOfThePrivateByline(@TempDir Path profile) throws Exception {
        var models = List.of("gpt-5.4", "gpt-5.4", "gpt-test_2");
        String source = ArticleSource.write(TITLE, BODY, models);
        String credit = "The author thanks Dr.~Lævateinn for insightful discussions and valuable assistance throughout this research.";
        assertTrue(source.contains(credit + "\n\\section*{AI Use}\n"));
        assertEquals(List.of("gpt-5.4", "gpt-test_2"), ArticleSource.disclosedModels(source));
        assertTrue(source.contains("Codex was used in preparing this manuscript. Models used: gpt-5.4, gpt-test\\_2."));
        assertFalse(source.substring(source.indexOf("\\section*{AI Use}")).contains("Lævateinn"));
        assertEquals(source, ArticleSource.regenerate(TITLE, BODY, source));
        assertEquals(BODY, ArticleSource.read(source).orElseThrow().body());
        assertTrue(ArticleSource.read(source.replace("Models used: gpt-5.4", "Models used: other")).isEmpty());
        assertTrue(ArticleSource.read(source.replace("% Codex models: gpt-5.4", "% Codex models: other")).isEmpty());
        assertTrue(ArticleSource.read(source.replace("Codex was", "Another tool was")).isEmpty());
        for (String model : List.of("unknown", "sk-synthetic", "X\n\\input{other}", "p%1")) {
            assertThrows(IOException.class, () -> ArticleSource.write(TITLE, BODY, List.of(model)));
        }
        String signed = TexCompiler.signedSource(source, selection(profile));
        assertTrue(signed.contains("The authors thank Dr.~Lævateinn"));
        assertTrue(signed.contains("Language review."));
        assertTrue(signed.endsWith(source.substring(source.indexOf("\\section*{AI Use}"))));
    }

    @Test void compilesSignedCopyWithAccentsEscapedSymbolsAndASeparateReceipt(@TempDir Path profile)
            throws Exception {
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        var selected = selection(profile);
        String source = ArticleSource.write(TITLE, BODY, List.of("gpt-5.4"));
        String signed = TexCompiler.signedSource(source, selected);
        var result = TexCompiler.compileSigned(source, selected);
        var digest = MessageDigest.getInstance("SHA-256");
        assertTrue(result.log().contains("sourceSha256=" + HexFormat.of().formatHex(digest.digest(signed.getBytes(UTF_8)))));
        assertFalse(result.log().contains(HexFormat.of().formatHex(digest.digest(source.getBytes(UTF_8)))));
        assertTrue(result.log().contains("pdfSha256=" + HexFormat.of().formatHex(digest.digest(result.pdf()))));
        assertTrue(result.log().contains("shellEscape=disabled"));
        for (String secret : List.of("Synthetic", "Example", "Fictional", "Élodie", "example.invalid", "0000-0000")) {
            assertFalse(result.log().contains(secret));
            assertFalse(result.toString().contains(secret));
        }
        try (var document = Loader.loadPDF(result.pdf())) {
            assertFalse(document.getDocument().getTrailer().containsKey(COSName.INFO));
            var text = new PDFTextStripper().getText(document);
            assertTrue(text.contains(TITLE));
            assertTrue(text.contains("Synthetic"));
            assertTrue(text.contains("Example"));
            assertTrue(text.contains("Fictional"));
            assertTrue(text.contains("&"));
            assertTrue(text.contains("Acknowledgments"));
            String compact = text.replaceAll("\\s+", "");
            assertTrue(compact.contains("TheauthorsthankDr.Lævateinn"));
            assertTrue(compact.contains("AIUseCodexwasusedinpreparingthismanuscript.Modelused:gpt-5.4."));
            assertTrue(text.contains("50%"));
            assertTrue(text.contains("$5"));
            assertTrue(text.contains("Language review."));
            assertFalse(text.contains("Undisclosed"));
        }
    }

    @Test void failedSignedTypesettingNeverIncludesBylineInDiagnostics(@TempDir Path profile) throws Exception {
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        String source = ArticleSource.write(TITLE, "Hidden text before an invalid double exponent $x^2^3$.");
        var selected = selection(profile);
        var error = assertThrows(IOException.class, () -> TexCompiler.compileSigned(source, selected));
        assertTrue(error.getMessage().contains("本机排版"));
        for (String secret : List.of("Synthetic", "Example", "Fictional", "Élodie", "example.invalid",
                "0000-0000", "Hidden text", System.getProperty("java.io.tmpdir"))) {
            assertFalse(error.getMessage().contains(secret));
        }
        assertNull(error.getCause());
        assertEquals(0, error.getSuppressed().length);
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void retriesLockedTemporaryFilesWithoutLeavingAnAuthorCopy(@TempDir Path dir) throws Exception {
        var work = Files.createDirectory(dir.resolve("sandbox"));
        var artifact = Files.writeString(work.resolve("main.tex"), "Synthetic byline");
        var log = Files.writeString(work.resolve("main.log"), "Synthetic diagnostics");
        var cleanup = TexCompiler.class.getDeclaredMethod("remove", Path.class);
        assertTrue(cleanup.trySetAccessible());
        try (var tasks = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> result;
            try (var handle = new FileInputStream(log.toFile())) {
                assertTrue(handle.getChannel().isOpen());
                result = tasks.submit(() -> {
                    Thread.currentThread().interrupt();
                    cleanup.invoke(null, work);
                    return Thread.interrupted();
                });
                long start = System.nanoTime();
                // During Windows deletion both exists and notExists can briefly return false.
                while (!Files.notExists(artifact) && !result.isDone()
                        && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3)) Thread.sleep(10);
                assertTrue(Files.notExists(artifact));
                assertFalse(result.isDone());
            }
            assertTrue(result.get(3, TimeUnit.SECONDS));
            assertTrue(Files.notExists(work));
        }
    }

    @Test void literalCurrencyUsesTheUnmodifiedArticleAndKeepsMathDelimitersDistinct() throws Exception {
        String title = "A \\$12 example";
        String body = "# Estimate for \\$15\nFor $x=1$, the total is \\$20.";
        // Captured from the v1 writer. Rebuilding an archive must never silently upgrade it.
        String legacy = """
                % Mathematical Days article v1
                \\documentclass[11pt]{article}
                \\usepackage{amsmath,amssymb}
                \\title{A \\$12 example}
                \\author{}
                \\date{}
                \\begin{document}
                \\maketitle
                \\section*{Estimate for \\$15}
                For \\(x=1\\), the total is \\$20.
                \\end{document}
                %!QSBcJDEyIGV4YW1wbGUKIyBFc3RpbWF0ZSBmb3IgXCQxNQpGb3IgJHg9MSQsIHRoZSB0b3RhbCBp
                %!cyBcJDIwLg==
                """;
        assertEquals("911bda519217ca283d12eeeffdffc97f13a2848f0c1d86e4ae83b6ab86068b80",
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                        ArticleSource.regenerate(title, body, legacy).getBytes(UTF_8))));
        var source = ArticleSource.write(title, body);
        String hash = "d2dd563a33a1d7c7d5f4847d3e2bfcd2affb3c23ce6e3af78cb44c213bc66c8a";
        assertEquals(hash, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(UTF_8))));
        assertEquals(body, ArticleSource.read(source).orElseThrow().body());
        assertThrows(IOException.class, () -> TexCompiler.compile(title, body,
                source.replace("\\title{", "\\DeclareTextSymbol{\\textdollar}{OT1}{36}\n\\title{")));
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        var result = TexCompiler.compile(title, body, source);
        assertTrue(result.log().contains("sourceSha256=" + hash));
        assertTrue(result.log().contains("shellEscape=disabled"));
        try (var pdf = Loader.loadPDF(result.pdf())) {
            var text = new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("$12"));
            assertTrue(text.contains("$15"));
            assertTrue(text.contains("$20"));
            assertFalse(text.contains("$x"));
        }
    }

    @Test void requiresExactGeneratedSourceEvenInComments() throws Exception {
        String source = ArticleSource.write(TITLE, BODY);
        for (String replacement : List.of("\\input{../file}\n" + source, source + "% edited",
                source.replace("Proof", "\\write18{external}"), source.replace("article}", "book}"),
                source.replace("%!", "%"), " ")) {
            var error = assertThrows(IOException.class, () -> TexCompiler.compile(TITLE, BODY, replacement));
            assertTrue(error.getMessage().contains("本程序生成"));
        }
    }

    @Test void unsafeOrNonCanonicalManuscriptsCannotReachTheTool() throws Exception {
        for (String text : List.of("Please see /home/guest/private", "Review file:///data",
                "See ../archive", "On C:/notes")) {
            var canonical = ArticleSource.write(TITLE, text);
            var error = assertThrows(IOException.class, () -> TexCompiler.compile(TITLE, text, canonical));
            assertTrue(error.getMessage().contains("本程序生成"));
        }
        for (String text : List.of("\\input{local}", "$\\write18{x}$", "$\\csname input\\endcsname$",
                "$a^^b$", "\\usepackage{file}", "\\includegraphics{https://example.invalid/x}")) {
            assertThrows(IOException.class, () -> TexCompiler.compile(TITLE, text, text));
        }
    }

    @Test void interruptionIsPropagatedBeforeLaunch() throws Exception {
        String source = ArticleSource.write(TITLE, BODY);
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> TexCompiler.compile(TITLE, BODY, source));
            var selected = new IdentityBook.Snapshot(List.of(Map.of("英文署名", "Example")), Map.of());
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> TexCompiler.compileSigned(source, selected));
        } finally {
            Thread.interrupted();
        }
    }

    @Test void newOutputRenewsTheIdleBudgetButRewritingTheSameBytesDoesNot(@TempDir Path work) throws Exception {
        long idle = TimeUnit.SECONDS.toNanos(45);
        var progress = new TexCompiler.Progress(idle);
        long now = 0;
        for (String artifact : List.of("main.log", "main.fls", "main.pdf")) {
            now += idle - 1;
            assertEquals(1, progress.remaining(now));
            Files.writeString(work.resolve(artifact), "data");
            progress.observe(work, now);
            assertEquals(idle, progress.remaining(now));
        }
        Files.writeString(work.resolve("main.log"), "data");
        progress.observe(work, now + 1);
        assertEquals(idle - 1, progress.remaining(now + 1));
        long stalled = now + idle;
        assertThrows(IOException.class, () -> progress.remaining(stalled));
    }

    @Test void reusedParentPidExcludesOnlyProcessesKnownToPredateTheCompiler() {
        var compiler = Optional.of(Instant.ofEpochMilli(100));
        var earlier = Optional.of(Instant.ofEpochMilli(99));
        assertFalse(TexCompiler.possibleDescendant(compiler, earlier));
        assertTrue(TexCompiler.possibleDescendant(compiler, compiler));
        assertTrue(TexCompiler.possibleDescendant(earlier, compiler));
        assertTrue(TexCompiler.possibleDescendant(compiler, Optional.empty()));
        assertTrue(TexCompiler.possibleDescendant(Optional.empty(), earlier));
        assertTrue(TexCompiler.possibleDescendant(Optional.empty(), Optional.empty()));
    }

    @Test void liveNonConsoleProcessIsRejectedUnlessItPredatesTheCompiler() {
        var child = ProcessHandle.current();
        var started = child.info().startInstant();
        assertTrue(TexCompiler.unexpectedChild(Optional.empty(), child));
        assumeTrue(started.isPresent(), "Process start times unavailable on this platform");
        assertTrue(TexCompiler.unexpectedChild(started, child));
        assertTrue(TexCompiler.unexpectedChild(Optional.of(started.get().minusMillis(1)), child));
        assertFalse(TexCompiler.unexpectedChild(Optional.of(started.get().plusMillis(1)), child));
    }

    private static Process exited(Path work, boolean success) throws IOException, InterruptedException {
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Duser.home=" + work, "-Djava.io.tmpdir=" + work, success ? "-version" : "--invalid-tex-test-option")
                .directory(work.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        assertEquals(success, child.waitFor() == 0);
        return child;
    }

    @Test void timeoutAndMissingDependencyTryFreshRootsAndKeepOnlySafeDiagnostics(@TempDir Path dir)
            throws Exception {
        var engines = List.of(TexInstallation.release(dir.resolve("first")),
                TexInstallation.release(dir.resolve("second")), TexInstallation.release(dir.resolve("third")),
                TexInstallation.release(dir.resolve("unused")));
        var workspaces = new ArrayList<Path>();
        var error = assertThrows(IOException.class, () -> TexCompiler.withInstallations(engines, (engine, work) -> {
            assertTrue(workspaces.stream().allMatch(previous -> Files.notExists(previous)));
            assertFalse(workspaces.contains(work));
            workspaces.add(work);
            Files.writeString(work.resolve("main.pdf"), "invalid partial output");
            if (engine.equals(engines.getFirst())) {
                TexCompiler.awaitCompletion(exited(work, true), work, System.nanoTime() - 1);
            }
            String message = engine.equals(engines.get(1)) ? "LaTeX Error: File 'private.sty' not found."
                    : "Double superscript.";
            Files.writeString(work.resolve("main.log"), "This is pdfTeX\nmain.tex:14: " + message
                    + "\nl.14 Private source\n");
            TexCompiler.awaitCompletion(exited(work, false), work, System.nanoTime() + TimeUnit.SECONDS.toNanos(45));
            return fail("An unsuccessful attempt must not yield a PDF");
        }));
        assertEquals(3, workspaces.size());
        assertTrue(workspaces.stream().allMatch(previous -> Files.notExists(previous)));
        assertFalse(error instanceof TexCompiler.Unavailable);
        assertTrue(error.getMessage().contains("编译进度超时"));
        assertTrue(error.getMessage().contains("缺少排版依赖"));
        assertTrue(error.getMessage().contains("退出码 1"));
        assertFalse(error.getMessage().contains("private.sty"));
        assertFalse(error.getMessage().contains("Private source"));
        assertNull(error.getCause());
    }

    @Test void interruptionAndUnverifiedArtifactsNeverTriggerFallback(@TempDir Path dir) {
        var engines = List.of(TexInstallation.release(dir.resolve("one")), TexInstallation.release(dir.resolve("two")));
        assertThrows(InterruptedException.class, () -> TexCompiler.withInstallations(engines, (engine, work) -> {
            assertEquals(engines.getFirst(), engine);
            throw new InterruptedException();
        }));
        var failed = assertThrows(IOException.class, () -> TexCompiler.withInstallations(engines, (engine, work) -> {
            assertEquals(engines.getFirst(), engine);
            Files.writeString(work.resolve("main.log"), "This is pdfTeX\nrestricted \\write18 enabled.\n");
            TexCompiler.verifyBuild(work, engine);
            return fail("An unsafe build was accepted");
        }));
        assertFalse(failed instanceof TexCompiler.Unavailable);
        assertThrows(TexCompiler.Unavailable.class, () -> TexCompiler.withInstallations(List.of(),
                (engine, work) -> fail("An unavailable installation was used")));
    }

    @Test void recorderRejectsExternalIoEvenWhenExitCodeWasZero(@TempDir Path dir) throws Exception {
        var tex = new TexInstallation(dir.resolve("pdflatex"), dir.resolve("dist"), dir.resolve("format"),
                dir.resolve("fontmap"), false);
        String valid = "INPUT main.tex\nOUTPUT main.log\nINPUT dist/tex/latex/base/article.cls\n"
                + "OUTPUT main.pdf\nOUTPUT main.aux\nINPUT main.aux\n";
        var recorder = dir.resolve("main.fls");
        var log = dir.resolve("main.log");
        Files.writeString(log, "This is pdfTeX\n");
        Files.writeString(recorder, valid);
        TexCompiler.verifyBuild(dir, tex);
        for (String bad : List.of("INPUT ../private.tex", "INPUT dist/tex/../../secrets",
                "OUTPUT ../main.pdf", "OUTPUT invented", "INPUT unknown")) {
            Files.writeString(recorder, valid + bad);
            assertThrows(IOException.class, () -> TexCompiler.verifyBuild(dir, tex));
        }
        Files.writeString(recorder, "INPUT main.tex");
        assertThrows(IOException.class, () -> TexCompiler.verifyBuild(dir, tex));
        Files.writeString(recorder, valid);
        Files.writeString(log, "This is pdfTeX\nrestricted \\write18 enabled.\n");
        assertThrows(IOException.class, () -> TexCompiler.verifyBuild(dir, tex));
    }

    @Test void linuxCommandHasNoUserProfileOrInstaller(@TempDir Path dir) throws Exception {
        var tex = new TexInstallation(dir.resolve("bin/pdflatex"), dir.resolve("dist"), dir.resolve("format"),
                dir.resolve("fontmap"), false);
        var builder = tex.prepare(dir);
        assertEquals(tex.executable().toString(), builder.command().getFirst());
        assertEquals("main.tex", builder.command().getLast());
        assertTrue(builder.command().containsAll(List.of("-no-shell-escape", "-no-parse-first-line",
                "-no-mktex=fmt", "-no-mktex=pk", "-no-mktex=tfm", "-no-mktex=mf", "-recorder")));
        assertEquals("p", builder.environment().get("openin_any"));
        assertEquals("p", builder.environment().get("openout_any"));
        assertEquals("f", builder.environment().get("shell_escape"));
        assertFalse(builder.environment().containsKey("TEXINPUTS"));
        assertEquals(dir.toString(), builder.environment().get("HOME"));
    }

    @Test void provisionedCompilerRejectsSyntacticallyInvalidMathWithoutLeakingTheManuscript() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        String invalid = "Hidden text before an invalid double exponent $x^2^3$.";
        String source = ArticleSource.write(TITLE, invalid);
        IOException error = assertThrows(IOException.class, () -> TexCompiler.compile(TITLE, invalid, source));
        assertFalse(error instanceof TexCompiler.Unavailable);
        assertTrue(error.getMessage().contains("本机排版"));
        assertFalse(error.getMessage().contains("Hidden text"));
        assertFalse(error.getMessage().contains(System.getProperty("java.io.tmpdir")));
        assertNull(error.getCause());
    }

    @Test void installedCommandIsIsolatedAndNeverRequestsDownloads(@TempDir Path work) throws Exception {
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        var tex = TexInstallation.find();
        var builder = tex.prepare(work);
        assertEquals(tex.executable().toString(), builder.command().getFirst());
        assertEquals(work.toFile(), builder.directory());
        assertEquals(work.toString(), builder.environment().get("TEMP"));
        assertEquals(tex.executable().getParent().toString(), builder.environment().get("PATH"));
        assertFalse(builder.environment().containsKey("TEXINPUTS"));
        if (tex.miktex()) {
            assertTrue(builder.command().containsAll(List.of("--disable-write18", "--disable-installer",
                    "--miktex-disable-maintenance", "--miktex-disable-diagnose", "--dont-parse-first-line")));
            assertEquals("f", builder.environment().get("MIKTEX_MPM_AUTOINSTALL"));
            assertEquals("Forbidden", builder.environment().get("MIKTEX_CORE_SHELLCOMMANDMODE"));
            assertEquals(-1L, Files.mismatch(tex.format(), work.resolve("pdflatex.fmt")));
            assertEquals(-1L, Files.mismatch(tex.fontMap(), work.resolve("pdftex.map")));
        }
    }

    @Test void normalizesKnownTeXLiveInfoWithoutCreatingPreviousRevisions() throws IOException {
        try (var doc = new PDDocument()) {
            for (int i = 0; i < 501; i++) doc.addPage(new PDPage());
            var info = doc.getDocumentInformation();
            info.setCreator("TeX");
            info.setProducer("pdfTeX-1.40.26");
            info.setTrapped("False");
            info.setCustomMetadataValue("PTEX.Fullbanner", "This is pdfTeX, Version 3.141592653-2.6-1.40.26 "
                    + "(TeX Live 2024/Debian) kpathsea version 6.4.0");
            var out = new ByteArrayOutputStream();
            doc.save(out);
            byte[] raw = out.toByteArray();
            assertEquals(501, PaperPdf.validateCompiled(raw));
            assertTrue(PdfDisclosure.inspect(raw, List.of(), "", "", List.of()).contains(PdfDisclosure.Risk.PROPERTIES));
            byte[] result = CompiledPdf.finish(raw);
            assertEquals(501, PaperPdf.previewCompiled(result, 500, 128).pageCount());
            assertTrue(PdfDisclosure.inspect(result, List.of(), "", "", List.of()).isEmpty());
            try (var clean = Loader.loadPDF(result)) {
                assertEquals(501, clean.getNumberOfPages());
                assertFalse(clean.getDocument().getTrailer().containsKey(COSName.PREV));
                assertFalse(clean.getDocument().getTrailer().containsKey(COSName.INFO));
            }
        }
    }

    @Test void removingDefaultPropertiesCannotHideReviewNotesOrUndeclaredAuthors() throws IOException {
        for (String field : List.of("Author", "Creator", "Reviewer", "Annotation", "PTEX.Fullbanner")) {
            try (var doc = new PDDocument()) {
                doc.addPage(new PDPage());
                var info = doc.getDocumentInformation();
                info.setProducer("MiKTeX pdfTeX-1.40.25");
                info.setCreator("TeX");
                String privateName = "unapproved@example.invalid";
                if (field.equals("Annotation")) {
                    var note = new PDAnnotationText();
                    note.setContents(privateName);
                    doc.getPage(0).getAnnotations().add(note);
                } else {
                    info.setCustomMetadataValue(field, "This is MiKTeX-pdfTeX " + privateName);
                }
                var out = new ByteArrayOutputStream();
                doc.save(out);
                var error = assertThrows(IOException.class, () -> CompiledPdf.finish(out.toByteArray()));
                assertFalse(error.getMessage().contains(privateName));
            }
        }
    }

    @Test void compilesInstalledTemplateIntoReadablePdfWithMatchingHashes() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        String source = ArticleSource.write(TITLE, BODY);
        var result = TexCompiler.compile(TITLE, BODY, source);
        byte[] pdf = result.pdf();
        assertTrue(PdfDisclosure.inspect(pdf, List.of("Example, Ada"), TITLE, "", List.of()).isEmpty());
        try (var document = Loader.loadPDF(pdf)) {
            assertEquals(1, document.getNumberOfPages());
            assertFalse(document.getDocument().getTrailer().containsKey(COSName.PREV));
            assertFalse(document.getDocument().getTrailer().containsKey(COSName.INFO));
            var text = new PDFTextStripper().getText(document);
            assertTrue(text.contains(TITLE));
            assertTrue(text.contains("Proof"));
        }
        var sha = MessageDigest.getInstance("SHA-256");
        assertEquals("engine=" + TexInstallation.find().name() + "\nshellEscape=disabled\nsourceSha256="
                + HexFormat.of().formatHex(sha.digest(source.getBytes(UTF_8))) + "\npdfSha256="
                + HexFormat.of().formatHex(sha.digest(pdf)) + "\npages=1\nexitCode=0\npasses=1\n", result.log());
        pdf[0] = 0;
        assertEquals('%', result.pdf()[0]);
    }
}
