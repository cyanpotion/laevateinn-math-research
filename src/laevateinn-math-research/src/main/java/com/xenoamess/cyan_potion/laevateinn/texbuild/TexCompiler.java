package com.xenoamess.cyan_potion.laevateinn.texbuild;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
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
    private static final String BYLINE = "\\author{}";
    // article resets \thefootnote inside \maketitle. Use built-in decimal numbers for
    // \thanks, avoiding TS1 symbol fonts and on-demand bitmap font generation.
    private static final String NUMBERED_NOTES = "\\makeatletter\\let\\@fnsymbol\\@arabic\\makeatother\n";
    // Modern LaTeX routes \$ through TS1 as well. The template uses OT1 Computer Modern Roman.
    private static final String ROMAN_DOLLAR = "\\DeclareTextSymbol{\\textdollar}{OT1}{36}\n";
    private static final String DOLLAR_INPUT = ROMAN_DOLLAR.stripTrailing() + "\\input{main.tex}";
    private static final String INVALID_SIGNED =
            "请使用本程序生成的匿名原稿和已选择的英文署名，检查特殊字符、命令和路径。";
    private static final String FAILED = "本机排版未通过，请检查公式、宏包、字体及临时目录权限。";
    private static final Pattern FILE_ERROR = Pattern.compile("(?m)^(?:\\.[/\\\\])?main\\.tex:([1-9][0-9]{0,6}): ");
    private static final Pattern LINE_CONTEXT = Pattern.compile("(?m)^l\\.([1-9][0-9]{0,6})(?:\\h|$)");

    private TexCompiler() { }

    /** No supported local installation was found. Never infer this from compiler output. */
    public static final class Unavailable extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;

        public static final String NOTICE = "未找到可用的本机排版工具 pdfLaTeX 或所需依赖。恢复排版环境后可重试。";

        Unavailable() { super(NOTICE); }
    }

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

        @Override public String toString() { return "TexCompiler.Result[local PDF]"; }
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
        String canonical = ArticleSource.regenerate(title, body, source);
        if (!safeArticle(title, body, canonical)) {
            throw new IOException("仅可编译本程序生成且通过预检的独立英文稿，请移除外部路径和自定义命令。");
        }
        return compileValidated(canonical);
    }

    private static boolean safeArticle(String title, String body, String source) {
        return !source.contains("^^") && !LOCAL_PATH.matcher(title).find() && !LOCAL_PATH.matcher(body).find()
                && TexPreflight.inspect(source).issues().isEmpty();
    }

    /**
     * Create a separate, private source. Never send its contents to an agent or store it as an
     * anonymous manuscript. No file or process is opened by this method.
     * @param canonicalArticle unchanged anonymous output of {@link ArticleSource#write}
     * @param selected immutable author selection for this edition
     * @return the article with its author block and numbered declaration footnotes
     * @throws IOException if the article or selection cannot be typeset safely
     */
    public static String signedSource(String canonicalArticle, IdentityBook.Snapshot selected) throws IOException {
        if (canonicalArticle == null || selected == null || selected.anonymous()) throw new IOException(INVALID_SIGNED);
        try {
            // ArticleSource.read reconstructs from the trailer and compares every character, including
            // comments. Never accept a supplied author command, even one that looks like our output.
            var draft = ArticleSource.read(canonicalArticle).orElseThrow();
            int slot = canonicalArticle.indexOf(BYLINE);
            if (slot < 0 || slot != canonicalArticle.lastIndexOf(BYLINE)
                    || !safeArticle(draft.title(), draft.body(), canonicalArticle)) throw new IOException(INVALID_SIGNED);
            for (var author : selected.authors()) {
                for (var field : author.entrySet()) {
                    // The snapshot constructor validates and normalizes the full ORCID URL.
                    if (!field.getKey().equals("ORCID")) checkByline(field.getValue());
                }
            }
            for (String value : selected.declarations().values()) checkByline(value);
            String numbering = selected.declarations().isEmpty() ? "" : NUMBERED_NOTES;
            String byline = selected.latex();
            String dollar = byline.indexOf('$') < 0 ? "" : ROMAN_DOLLAR;
            String article = selected.authors().size() > 1
                    ? ArticleSource.forMultipleAuthors(canonicalArticle) : canonicalArticle;
            String signed = article.substring(0, slot) + numbering + dollar + byline
                    + article.substring(slot + BYLINE.length());
            if (signed.contains("^^") || !TexPreflight.inspect(signed).issues().isEmpty()) {
                throw new IOException(INVALID_SIGNED);
            }
            return signed;
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足，无法核对完整的署名稿。");
        } catch (RuntimeException failure) {
            throw new IOException(INVALID_SIGNED);
        }
    }

    // The fixed pdfLaTeX template has no international font packages. Accept ordinary printable
    // English text and Latin names, including accents. All TeX punctuation is escaped by Snapshot.
    private static void checkByline(String value) throws IOException {
        if (value.indexOf('\\') >= 0 || value.indexOf('/') >= 0 || value.contains("^^")
                || value.codePoints().anyMatch(c -> !(c >= 32 && c <= 126
                || c >= 0x00c0 && c <= 0x017f && Character.isLetter(c)
                || c == '’' || c == '‘' || c == '–' || c == '—'))) {
            throw new IOException(INVALID_SIGNED);
        }
    }

    /**
     * Compile a private signed copy through the same isolated build and artifact checks.
     * @param canonicalArticle unchanged anonymous output of {@link ArticleSource#write}
     * @param selected immutable author selection for this edition
     * @return a private PDF and a content-free build receipt
     * @throws IOException if validation or local compilation fails
     * @throws InterruptedException on cancellation
     */
    public static Result compileSigned(String canonicalArticle, IdentityBook.Snapshot selected)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        return compileValidated(signedSource(canonicalArticle, selected));
    }

    private static Result compileValidated(String canonical) throws IOException, InterruptedException {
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
        } catch (ArticleSource.LineError known) {
            throw known;
        } catch (IOException | RuntimeException | OutOfMemoryError | StackOverflowError failure) {
            if (Thread.interrupted()) throw new InterruptedException();
            if (failure instanceof Unavailable unavailable) throw unavailable;
            // Native diagnostics may contain local identity, absolute paths or manuscript content.
            throw new IOException(FAILED);
        }
    }

    private static Result build(TexInstallation installation, Path work, String canonical)
            throws IOException, InterruptedException {
        var builder = installation.prepare(work);
        // Keep the exact v1 manuscript in main.tex: old receipts and reproducible archives hash its
        // bytes. Both engines accept this fixed startup sequence. No manuscript text enters argv.
        if (canonical.contains("\\$") && !canonical.contains(ROMAN_DOLLAR)) {
            var command = builder.command();
            command.set(command.size() - 1, DOLLAR_INPUT);
        }
        var bytes = canonical.getBytes(UTF_8);
        Files.write(work.resolve("main.tex"), bytes, CREATE_NEW);
        if (Thread.interrupted()) throw new InterruptedException();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        Process process = builder.start();
        try {
            awaitCompletion(process, work, deadline);
        } catch (IOException failure) {
            if (!process.isAlive() && process.exitValue() == 1) {
                int line = errorLine(read(work.resolve("main.log")));
                if (line > 0) throw ArticleSource.compilerError(canonical, line).orElseThrow(() -> failure);
            }
            throw failure;
        }
        verifyBuild(work, installation);
        var raw = RecoveryFiles.read(work.resolve("main.pdf"));
        PaperPdf.validateCompiled(raw);
        byte[] pdf = CompiledPdf.finish(raw);
        int pages = PaperPdf.previewCompiled(pdf, 0, 128).pageCount();
        if (Thread.interrupted()) throw new InterruptedException();
        String log = "engine=" + installation.name() + "\nshellEscape=disabled\nsourceSha256=" + sha256(bytes)
                + "\npdfSha256=" + sha256(pdf) + "\npages=" + pages + "\nexitCode=0\npasses=1\n";
        return new Result(pdf, log);
    }

    // Retain only a line number corroborated by both pdfTeX diagnostics. Never expose the source excerpt.
    static int errorLine(String log) {
        if (!log.startsWith("This is pdfTeX")) return 0;
        var file = FILE_ERROR.matcher(log);
        var context = LINE_CONTEXT.matcher(log);
        if (!file.find() || !context.find() || context.start() <= file.end()
                || !file.group(1).equals(context.group(1))) return 0;
        return Integer.parseInt(file.group(1));
    }

    static void awaitCompletion(Process process, Path work, long deadline) throws IOException, InterruptedException {
        try {
            process.getOutputStream().close();
            while (true) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new IOException(FAILED);
                boolean exited = process.waitFor(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)),
                        TimeUnit.NANOSECONDS);
                // A timed wait can return success after the deadline, including after a scheduling delay.
                if (System.nanoTime() - deadline >= 0) throw new IOException(FAILED);
                if (exited) break;
                if (process.descendants().anyMatch(child -> !consoleHost(child) && child.isAlive())
                        || overLimit(work.resolve("main.log"), 4L << 20)
                        || overLimit(work.resolve("main.pdf"), Math.min(Integer.MAX_VALUE, Runtime.getRuntime().maxMemory()))) {
                    throw new IOException(FAILED);
                }
            }
            if (process.exitValue() != 0) throw new IOException(FAILED);
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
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
                || log.contains("Missing character:") || log.contains("Fatal error")
                || log.lines().anyMatch("No pages of output."::equals)) throw new IOException(FAILED);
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

    // Windows may briefly retain handles after a cancelled font helper exits. Remove each
    // accessible artifact even if another file is locked, then retry only the remaining tree.
    private static void remove(Path dir) throws IOException {
        boolean interrupted = Thread.interrupted();
        try {
            for (int retry = 0; ; retry++) {
                try {
                    if (Files.notExists(dir, NOFOLLOW_LINKS)) return;
                    Files.walkFileTree(dir, new Cleanup());
                    if (Files.notExists(dir, NOFOLLOW_LINKS)) return;
                    throw new IOException(FAILED);
                } catch (IOException locked) {
                    if (retry == 12) throw locked;
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException cancelled) {
                        interrupted = true;
                    }
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static final class Cleanup extends SimpleFileVisitor<Path> {
        private FileVisitResult delete(Path path) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException locked) {
                // The outer loop verifies the entire directory has disappeared.
            }
            return FileVisitResult.CONTINUE;
        }

        @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
            return delete(file);
        }

        @Override public FileVisitResult visitFileFailed(Path file, IOException failure) {
            return FileVisitResult.CONTINUE;
        }

        @Override public FileVisitResult postVisitDirectory(Path directory, IOException failure) {
            return delete(directory);
        }
    }
}
