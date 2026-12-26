package com.xenoamess.cyan_potion.laevateinn.texbuild;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/**
 * Builds one fixed, self-contained article from the notebook. Requires trusted locally installed
 * tools, formats and packages. It cannot be used as a sandbox for arbitrary TeX sources.
 */
public final class TexCompiler {
    private static final Pattern LOCAL_PATH = Pattern.compile(
            "(?i)(?:file:/|(?:^|[\\s(\"'={])(?:[a-z]:/|\\.\\./|~/|/[a-z0-9_.-]+/))");
    private static final String FAILED = "本机排版未通过，请检查公式、宏包、字体及临时目录权限。";

    private TexCompiler() { }

    /**
     * A validated output snapshot. The log contains no manuscript content or installation paths.
     * @param pdf compiled document
     * @param log per-line receipt with source and PDF SHA-256 digests
     */
    public record Result(byte[] pdf, String log) {
        /** Detach the returned document from its mutable input. */
        public Result {
            pdf = pdf.clone();
        }

        @Override public byte[] pdf() { return pdf.clone(); }
    }

    /**
     * Checks installed resources without starting any executable.
     * @return whether a supported local installation was found
     */
    public static boolean available() {
        try {
            TexInstallation.find();
            return true;
        } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
            return false;
        }
    }

    /**
     * Rebuilds the canonical article before dispatch. Never executes a supplied file or command.
     * @param title one-line title
     * @param body notebook manuscript in the restricted article syntax
     * @param source exact source to be archived alongside the PDF
     * @return validated local output and receipt
     * @throws IOException if the material or build cannot be verified
     * @throws InterruptedException on cancellation
     */
    public static Result compile(String title, String body, String source) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        String canonical = ArticleSource.write(title, body);
        if (!canonical.equals(source) || canonical.contains("^^")
                || LOCAL_PATH.matcher(title).find() || LOCAL_PATH.matcher(body).find()
                || !TexPreflight.inspect(canonical).issues().isEmpty()) {
            throw new IOException("仅可编译本程序生成且通过预检的独立英文稿，请移除外部路径和自定义命令。");
        }
        try {
            TexInstallation installation = TexInstallation.find();
            Path temp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath();
            if (temp.toString().startsWith("\\\\")) throw new IOException(FAILED);
            Path work = Files.createTempDirectory(temp.toRealPath(), "laevateinn-tex-");
            try {
                return build(installation, work, canonical);
            } finally {
                remove(work);
            }
        } catch (IOException | IllegalArgumentException | SecurityException failure) {
            // Native diagnostics may contain local identity, absolute paths or manuscript content.
            throw new IOException(FAILED);
        }
    }

    private static Result build(TexInstallation installation, Path work, String canonical)
            throws IOException, InterruptedException {
        var builder = installation.prepare(work);
        var bytes = canonical.getBytes(UTF_8);
        Files.write(work.resolve("main.tex"), bytes, CREATE_NEW);
        if (Thread.interrupted()) throw new InterruptedException();
        Process process = builder.start();
        try {
            process.getOutputStream().close();
            long start = System.nanoTime();
            while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                if (System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(45)
                        || process.descendants().anyMatch(child -> !consoleHost(child) && child.isAlive())
                        || overLimit(work.resolve("main.log"), 4L << 20)
                        || overLimit(work.resolve("main.pdf"), 32L << 20)) throw new IOException(FAILED);
            }
            if (process.exitValue() != 0) throw new IOException(FAILED);
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
        verifyBuild(work, installation);
        byte[] pdf = CompiledPdf.finish(PaperPdf.readValidated(work.resolve("main.pdf")));
        int pages = PaperPdf.preview(pdf, 0, 128).pageCount();
        if (Thread.interrupted()) throw new InterruptedException();
        String log = "engine=" + installation.name() + "\nshellEscape=disabled\nsourceSha256=" + sha256(bytes)
                + "\npdfSha256=" + sha256(pdf) + "\npages=" + pages + "\nexitCode=0\npasses=1\n";
        return new Result(pdf, log);
    }

    // Windows can attach its own console host even with all streams redirected.
    private static boolean consoleHost(ProcessHandle child) {
        String windows = System.getenv("SystemRoot");
        return java.io.File.separatorChar == '\\' && windows != null && child.info().command()
                .map(Path::of).filter(Path.of(windows, "System32", "conhost.exe")::equals).isPresent();
    }

    private static boolean overLimit(Path file, long limit) throws IOException {
        return Files.exists(file, NOFOLLOW_LINKS) && (!Files.isRegularFile(file, NOFOLLOW_LINKS)
                || Files.size(file) > limit);
    }

    private static String read(Path file) throws IOException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.toRealPath().equals(file)
                || Files.size(file) > (4L << 20)) throw new IOException(FAILED);
        return Files.readString(file, UTF_8);
    }

    // The recorder is an additional check on output eligibility. Safety depends on source generation
    // and installation restrictions before launch, never on filtering a process transcript afterwards.
    static void verifyBuild(Path work, TexInstallation installation) throws IOException {
        String log = read(work.resolve("main.log"));
        if (!log.startsWith("This is pdfTeX") || log.contains("\\write18 enabled")
                || log.contains("Missing character:") || log.contains("Fatal error")) throw new IOException(FAILED);
        Path runtime = work.resolve("data/miktex/log/pdflatex.log");
        if (installation.miktex() && Files.exists(runtime, NOFOLLOW_LINKS)
                && read(runtime).contains("start process:")) throw new IOException(FAILED);
        boolean source = false;
        boolean pdf = false;
        for (var lines = read(work.resolve("main.fls")).lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            if (line.startsWith("PWD ") && work.equals(Path.of(line.substring(4)).normalize())) continue;
            boolean input = line.startsWith("INPUT ");
            if (!input && !line.startsWith("OUTPUT ")) throw new IOException(FAILED);
            Path path = work.resolve(line.substring(input ? 6 : 7)).normalize();
            if (input && path.equals(work.resolve("main.tex"))) source = true;
            else if (!input && path.equals(work.resolve("main.pdf"))) pdf = true;
            else if (path.equals(work.resolve("main.aux"))) continue;
            else if (!input && path.equals(work.resolve("main.log"))) continue;
            else if (!input || !installation.permitsInput(work, path)) throw new IOException(FAILED);
        }
        if (!source || !pdf) throw new IOException(FAILED);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void remove(Path dir) throws IOException {
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
