package com.xenoamess.cyan_potion.laevateinn.texbuild;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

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
        } finally {
            Thread.interrupted();
        }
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

    @Test void compilesInstalledTemplateIntoReadablePdfWithMatchingHashes() throws Exception {
        assumeTrue(TexCompiler.available(), "Requires locally provisioned pdfLaTeX");
        String source = ArticleSource.write(TITLE, BODY);
        var result = TexCompiler.compile(TITLE, BODY, source);
        byte[] pdf = result.pdf();
        try (var document = Loader.loadPDF(pdf)) {
            assertEquals(1, document.getNumberOfPages());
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
