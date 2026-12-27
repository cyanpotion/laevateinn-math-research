package com.xenoamess.cyan_potion.laevateinn.texbuild;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TexBuildEdgeTest {
    @Test void diagnosticsRequireMatchingMainFileAndContextLines() {
        String header = "This is pdfTeX\r\n";
        String context = "\r\nl.16 Private source\r\n";
        assertEquals(16, TexCompiler.errorLine(header + "main.tex:16: Missing }." + context));
        assertEquals(16, TexCompiler.errorLine(header + "./main.tex:16: Error" + context));
        for (String other : new String[]{"main.tex:15: Error", "foo.sty:16: Error", "C:/private/main.tex:16: Error",
                "main.tex:160000000000: Error", "main.tex:16a: Error", "main.tex:0: Error", "main.tex:16: "}) {
            assertEquals(0, TexCompiler.errorLine(header + other + (other.endsWith(" ") ? "" : context)));
        }
        assertEquals(0, TexCompiler.errorLine("main.tex:16: Error" + context));
    }

    private static TexInstallation installation(Path work) {
        return new TexInstallation(work.resolve("bin/pdflatex"), work.resolve("dist"), work.resolve("fmt"),
                work.resolve("map"), false);
    }

    private static Process runSyntheticCompiler(Path work, int delay) throws IOException {
        var script = Files.writeString(work.resolve("SyntheticTex.java"), """
                class SyntheticTex {
                    public static void main(String[] args) throws Exception {
                        Thread.sleep(Long.parseLong(args[0]));
                    }
                }
                """);
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-XX:ActiveProcessorCount=1", "-Duser.home=" + work, "-Djava.io.tmpdir=" + work,
                script.toString(), Integer.toString(delay)).directory(work.toFile())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }

    @Test void lateZeroExitIsStillATimeout(@TempDir Path work) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50);
        var process = runSyntheticCompiler(work, 100);
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
            assertThrows(IOException.class, () -> TexCompiler.awaitCompletion(process, work, deadline));
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }
    }

    @Test void timedOutCompilerIsReaped(@TempDir Path work) throws Exception {
        var process = runSyntheticCompiler(work, 30_000);
        try {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50);
            assertThrows(IOException.class, () -> TexCompiler.awaitCompletion(process, work, deadline));
            assertFalse(process.isAlive());
            assertNotEquals(0, process.exitValue());
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }
    }

    @Test void missingOrEmptyRequiredPackagesAreUnavailable(@TempDir Path work) throws Exception {
        var executable = Path.of(System.getProperty("java.home"), "bin",
                java.io.File.separatorChar == '\\' ? "java.exe" : "java").toRealPath();
        var tex = new TexInstallation(executable, work, Files.writeString(work.resolve("fmt"), "format"),
                Files.writeString(work.resolve("map"), "font map"), true);
        var packages = work.resolve("tex/latex");
        for (String name : new String[]{"base/article.cls", "base/size11.clo", "amsmath/amsmath.sty",
                "amsfonts/amsfonts.sty", "amsfonts/amssymb.sty", "l3backend/l3backend-pdftex.def"}) {
            var file = packages.resolve(name);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "synthetic package");
        }
        assertTrue(tex.ready());
        var empty = Files.createFile(work.resolve("pdflatex.exe"));
        assertFalse(new TexInstallation(empty, work, tex.format(), tex.fontMap(), true).ready());
        var symbols = packages.resolve("amsfonts/amssymb.sty");
        Files.writeString(symbols, "");
        assertFalse(tex.ready());
        Files.delete(symbols);
        assertFalse(tex.ready());
    }

    @Test void refusesAnExistingPdfBeforeLaunchWithoutOverwritingIt(@TempDir Path work) throws Exception {
        var previous = Files.writeString(work.resolve("main.pdf"), "Previous edition");
        assertThrows(IOException.class, () -> installation(work).prepare(work));
        assertEquals("Previous edition", Files.readString(previous));
    }

    @Test void aRecorderCannotOverrideAnExplicitNoOutputReport(@TempDir Path work) throws Exception {
        var tex = installation(work);
        tex.prepare(work);
        Files.writeString(work.resolve("main.tex"), "Synthetic source");
        Files.writeString(work.resolve("main.fls"), "INPUT main.tex\nOUTPUT main.pdf\nOUTPUT main.log\n");
        var pdf = work.resolve("main.pdf");
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            document.save(pdf.toFile());
        }
        var log = work.resolve("main.log");
        Files.writeString(log, "This is pdfTeX\nSample text mentions No pages of output.\n"
                + "Output written on main.pdf (1 page, " + Files.size(pdf) + " bytes).\n");
        TexCompiler.verifyBuild(work, tex);
        Files.writeString(log, "This is pdfTeX\nNo pages of output.\n");
        assertThrows(IOException.class, () -> TexCompiler.verifyBuild(work, tex));
    }
}
