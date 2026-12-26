package com.xenoamess.cyan_potion.laevateinn.staging;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** The same path, size and content checks apply to the original and proposed text. */
final class StagingFiles {
    static final int MAX_FILES = 32;
    private static final int MAX_FILE = 512 * 1024;
    private static final int MAX_TOTAL = 4 * 1024 * 1024;
    private static final int MAX_MANIFEST = 8 * 1024 * 1024;
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final Set<String> DIRECTORIES = Set.of("manuscript", "research", "lean", "experiments");
    private static final Pattern ALLOWED = Pattern.compile(
            "manuscript/(main|supplement)\\.tex|research/(problem|claims)\\.md|"
            + "lean/(Main|Proof|Lemma[0-9]{1,4})\\.lean|"
            + "experiments/(main|check|experiment[0-9]{1,4})\\.(py|cpp)");
    // Defense in depth. The caller must review and approve the exact anonymous text before preparation.
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)\\\\(?:author(?!\\s*\\{(?:anonymous)?\\})|thanks|address|affil(?:iation)?|institute|email|orcid|pdfinfo)\\b"
            + "|pdfauthor|acknowledg(?:e)?ments?|orcid|@[a-z0-9-]+\\.[a-z]+|(?<![a-z0-9_])[a-z]:[\\\\/]|/(?:users|home)/"
            + "|(?:access|refresh|id)[ _-]?token|api[ _-]?key|authorization|bearer\\s|client[ _-]?secret"
            + "|github_pat_|akia[a-z0-9]{16}|(?:https?|ssh)://[^\\s/]{1,256}@|user\\.(?:name|email)\\b"
            + "|@localhost\\b|~[/\\\\]\\.(?:ssh|codex|aws|config|git)"
            + "|password|(?:secret|token)[\"']?\\s*[:=]|sk-[a-z0-9_-]{12}|gh[pousr]_|-----begin [a-z0-9 _-]{0,64}private key"
            + "|[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]");

    private int bytes;
    private int count;

    static Path directory(Path supplied) throws IOException {
        Path dir = supplied.toAbsolutePath();
        if (!dir.equals(dir.normalize()) || (WINDOWS && dir.toString().startsWith("\\\\"))) {
            throw new IOException("工作目录必须是规范的本机路径");
        }
        Path path = dir.getRoot();
        for (Path part : dir) {
            path = path.resolve(part);
            check(path, true);
        }
        return dir;
    }

    static void checkFolder(Path folder) throws IOException {
        if (!DIRECTORIES.contains(folder.getFileName().toString())) {
            throw new IOException("副本中有未获准的目录");
        }
        check(folder, true);
        for (String marker : List.of(".git", ".hg", ".svn", "paper.json")) {
            if (!Files.notExists(folder.resolve(marker), NOFOLLOW_LINKS)) {
                throw new IOException("拒绝嵌套的仓库或论文");
            }
        }
    }

    static Path resolve(Path root, String relative) throws IOException {
        if (relative == null || !ALLOWED.matcher(relative).matches()) {
            throw new IOException("文件不在匿名研究源码白名单中");
        }
        return root.resolve(relative);
    }

    // Keep only the local digest. A changed identity, a new edition, or a missing manifest invalidates approval.
    static byte[] manifestDigest(Path paper) throws IOException {
        Path path = paper.resolve("paper.json");
        if (Files.notExists(path, NOFOLLOW_LINKS)) {
            return new byte[0];
        }
        if (check(path, false).size() > MAX_MANIFEST) {
            throw new IOException("论文清单过大");
        }
        requireSingleLink(path);
        try (var input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_MANIFEST + 1);
            if (bytes.length > MAX_MANIFEST) {
                throw new IOException("论文清单过大");
            }
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }

    String read(Path file) throws IOException {
        checkFolder(file.getParent());
        var before = check(file, false);
        if (++count > MAX_FILES || before.size() > MAX_FILE || bytes + before.size() > MAX_TOTAL) {
            throw new IOException("研究副本超过文件个数或大小限制");
        }
        requireSingleLink(file);
        byte[] content;
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            content = input.readNBytes(MAX_FILE + 1);
        }
        var after = check(file, false);
        if (content.length != before.size() || after.size() != before.size()
                || !Objects.equals(before.fileKey(), after.fileKey())
                || !before.lastModifiedTime().equals(after.lastModifiedTime())) {
            throw new IOException("读取时研究文件发生变化");
        }
        bytes += content.length;
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
        if (SENSITIVE.matcher(text).find()) {
            throw new IOException("请先核对署名、个人资料、凭据或非文本内容");
        }
        return text;
    }

    boolean matches(Path file, String approved) throws IOException {
        try {
            return read(file).equals(approved);
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    private static BasicFileAttributes check(Path path, boolean directory) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (attrs.isSymbolicLink() || attrs.isOther() || !(directory ? attrs.isDirectory() : attrs.isRegularFile())
                || !path.equals(path.toRealPath())
                || (WINDOWS && ((int) Files.getAttribute(path, "dos:attributes", NOFOLLOW_LINKS) & 0x400) != 0)) {
            throw new IOException("拒绝链接、重解析点和特殊文件");
        }
        return attrs;
    }

    // The public Windows NIO attributes omit the hard-link count. Query only the OS utility directly,
    // never a shell, an executable on PATH or anything in the paper. Treat unsupported queries as unsafe.
    private static void requireSingleLink(Path file) throws IOException {
        if (!WINDOWS) {
            if (!Integer.valueOf(1).equals(Files.getAttribute(file, "unix:nlink", NOFOLLOW_LINKS))) {
                throw new IOException("拒绝硬链接");
            }
            return;
        }
        String system = System.getenv("SystemRoot");
        if (system == null || !Path.of(system).isAbsolute()) {
            throw new IOException("无法定位系统目录");
        }
        Path bin = Path.of(system, "System32");
        var builder = new ProcessBuilder(bin.resolve("fsutil.exe").toString(), "hardlink", "list", file.toString())
                .directory(bin.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        builder.environment().put("SystemRoot", system);
        for (String name : List.of("TEMP", "TMP", "TMPDIR")) {
            builder.environment().put(name, System.getProperty("java.io.tmpdir"));
        }
        Process process = builder.start();
        try (var output = process.inputReader(StandardCharsets.ISO_8859_1)) {
            if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0
                    || output.readLine() == null || output.readLine() != null) {
                throw new IOException("无法核验文件链接数");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("链接核验已中断", interrupted);
        } finally {
            process.destroyForcibly();
        }
    }
}
