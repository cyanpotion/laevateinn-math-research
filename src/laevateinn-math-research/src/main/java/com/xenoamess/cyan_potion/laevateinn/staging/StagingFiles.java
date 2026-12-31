package com.xenoamess.cyan_potion.laevateinn.staging;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

/** A single scan of approved sources or their disposable working copy. */
final class StagingFiles {
    private static final Set<String> DIRECTORIES = Set.of("manuscript", "research", "lean", "experiments");
    private static final Pattern ALLOWED = Pattern.compile(
            "manuscript/((main|supplement|chapter[0-9]++)\\.tex|references\\.bib)|research/(problem|claims)\\.md|"
            + "lean/(Main|Proof|Lemma[0-9]++)\\.lean|"
            + "experiments/(main|check|experiment[0-9]++)\\.(py|cpp)");
    // Defense in depth. The caller must review and approve the exact anonymous text before preparation.
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)\\\\(?:author(?!\\s*\\{(?:anonymous)?\\})|authors|authorrunning|IEEEauthorblock[NA]|thanks"
            + "|address|affil(?:iation)?|institute|institution|email|orcid|pdfinfo)\\b"
            + "|pdfauthor|acknowledg(?:e)?ments?|orcid|@[a-z0-9-]+\\.[a-z]+|(?<![a-z0-9_])[a-z]:[\\\\/]|/(?:users|home)/"
            + "|(?:access|refresh|id)[ _-]?token|api[ _-]?key|authorization|bearer\\s|client[ _-]?secret"
            + "|github_pat_|akia[a-z0-9]{16}|(?:https?|ssh)://[^\\s/]{1,256}@|user\\.(?:name|email)\\b"
            + "|@localhost\\b|~[/\\\\]\\.(?:ssh|codex|aws|config|git)"
            + "|password|(?:secret|token)[\"']?\\s*[:=]|sk-[a-z0-9_-]{12}|gh[pousr]_|-----begin [a-z0-9 _-]{0,64}private key"
            + "|[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]");

    private final Map<Path, RecoveryFiles.SourceDirectory> folders = new HashMap<>();
    private final char[] buffer = new char[8192];
    private long bytes;

    record Root(Path path, Object key) {
        void verify() throws IOException {
            if (!key.equals(RecoveryFiles.fileKey(path))) throw new IOException("论文或副本目录已被替换");
        }
    }

    static Root directory(Path supplied) throws IOException {
        Path path = supplied.toAbsolutePath();
        var entry = RecoveryFiles.inspect(path);
        if (!entry.attributes().isDirectory()) throw new IOException("工作位置不是目录");
        return new Root(path, entry.key());
    }

    static boolean isLink(Path path, BasicFileAttributes attrs) throws IOException {
        return attrs.isSymbolicLink() || attrs.isOther() || java.io.File.separatorChar == '\\'
                && ((int) Files.getAttribute(path, "dos:attributes", NOFOLLOW_LINKS) & 0x400) != 0;
    }

    // A proof-only attempt must not open an unapproved (possibly signed) draft to compare its text.
    record Draft(Object key, long size, FileTime modified) {}

    static Map<String, Draft> unselectedManuscripts(Path paper, Set<String> selected) throws IOException {
        Path folder = paper.resolve("manuscript");
        if (Files.notExists(folder, NOFOLLOW_LINKS)) return Map.of();
        checkFolder(folder);
        var source = new RecoveryFiles.SourceDirectory(folder);
        var snapshots = new TreeMap<String, Draft>();
        try (var entries = Files.newDirectoryStream(folder)) {
            for (Path file : entries) {
                String name = file.getFileName().toString();
                if (java.io.File.separatorChar == '\\') name = name.toLowerCase(Locale.ROOT);
                String relative = "manuscript/" + name;
                if (!ALLOWED.matcher(relative).matches() || selected.contains(relative)) continue;
                var entry = source.inspectFile(file);
                var draft = new Draft(entry.key(), entry.attributes().size(), entry.attributes().lastModifiedTime());
                if (snapshots.putIfAbsent(relative, draft) != null) throw new IOException("论文源码文件重名");
            }
        }
        source.verifyUnchanged();
        return Map.copyOf(snapshots);
    }

    static void checkFolder(Path folder) throws IOException {
        if (!DIRECTORIES.contains(folder.getFileName().toString())) {
            throw new IOException("副本中有未获准的目录");
        }
        if (!RecoveryFiles.attributes(folder).isDirectory()) throw new IOException("请核对工作副本目录");
        checkOutsidePaper(folder);
        for (String marker : List.of(".git", ".hg", ".svn")) {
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

    static void checkOutsidePaper(Path folder) throws IOException {
        if (!Files.notExists(folder.resolve("paper.json"), NOFOLLOW_LINKS)) {
            throw new IOException("工作副本与其他论文目录重叠，请先核对");
        }
        checkPending(folder);
    }

    // A crash can leave working files and pending markers without a usable manifest.
    private static void checkPending(Path paper) throws IOException {
        Path local = paper.resolve(".local");
        if (!Files.notExists(local, NOFOLLOW_LINKS) && (!RecoveryFiles.attributes(local).isDirectory()
                || !Files.notExists(local.resolve("save-pending.json"), NOFOLLOW_LINKS)
                || !Files.notExists(local.resolve("evidence-pending.json"), NOFOLLOW_LINKS))) {
            throw new IOException("本地保存尚未完成，请先核对稿件和证据");
        }
    }

    // Keep only the local digest. A changed identity, a new edition, or a missing manifest invalidates approval.
    static byte[] manifestDigest(Path paper) throws IOException {
        checkPending(paper);
        Path path = paper.resolve("paper.json");
        RecoveryFiles.Entry before;
        try {
            before = RecoveryFiles.inspect(path);
        } catch (NoSuchFileException missing) {
            return new byte[0];
        }
        if (!before.attributes().isRegularFile()) throw new IOException("论文清单不是普通文件");
        try (var in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] block = new byte[64 * 1024];
            long bytes = 0;
            for (int n; (n = in.read(block)) != -1;) {
                if (n > before.attributes().size() - bytes) throw new IOException("读取期间论文清单增长");
                digest.update(block, 0, n);
                bytes += n;
            }
            verifyFile(before, RecoveryFiles.inspect(path), bytes);
            return digest.digest();
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }

    private static void verifyFile(RecoveryFiles.Entry before, RecoveryFiles.Entry after, long size) throws IOException {
        if (size != before.attributes().size() || size != after.attributes().size() || !before.key().equals(after.key())
                || !before.attributes().lastModifiedTime().equals(after.attributes().lastModifiedTime())) {
            throw new IOException("读取期间文件或文件身份发生变化");
        }
    }

    RecoveryFiles.SourceDirectory folder(Path path) throws IOException {
        var source = folders.get(path);
        if (source == null) {
            checkFolder(path);
            source = new RecoveryFiles.SourceDirectory(path);
            folders.put(path, source);
        }
        return source;
    }

    void verify() throws IOException {
        for (var entry : folders.entrySet()) {
            checkFolder(entry.getKey());
            entry.getValue().verifyUnchanged();
        }
    }

    void checkSpace(Path destination) throws IOException {
        if (bytes > Files.getFileStore(destination).getUsableSpace()) throw new IOException("工作副本磁盘空间不足");
    }

    static void checkText(String text) throws IOException {
        var sensitive = SENSITIVE.matcher(text);
        if (!sensitive.find()) return;
        // Only the generated heading may match, at the exact boundary of a verified v5 article.
        // Do not remove text for the scan. TeX escaping can also hide underscores in credentials.
        int heading = sensitive.start() - "\n\\section*{".length();
        if (text.startsWith("% Mathematical Days article v5\n")
                && text.startsWith("\n\\section*{Acknowledgments}\n", heading) && !sensitive.find()
                && ArticleSource.bodyEnd(text) == heading) {
            var draft = ArticleSource.read(text);
            if (draft.isPresent() && !SENSITIVE.matcher(draft.get().title()).find()
                    && !SENSITIVE.matcher(draft.get().body()).find()) return;
        }
        throw new IOException("请先核对署名、个人资料、凭据或非文本内容");
    }

    // Reuse the already checked immutable input when every character matches. Only materialize
    // changed text, so a review does not retain a second copy of every approved document.
    String read(Path file, String approved) throws IOException {
        var source = folder(file.getParent());
        var before = source.inspectFile(file);
        try (var channel = FileChannel.open(file, READ, NOFOLLOW_LINKS);
             var reader = Channels.newReader(channel, StandardCharsets.UTF_8.newDecoder(), -1)) {
            StringBuilder changed = approved == null ? new StringBuilder() : null;
            int offset = 0;
            for (int n; (n = reader.read(buffer)) != -1;) {
                if (channel.position() > before.attributes().size()) throw new IOException("读取期间研究文件增长");
                if (changed == null) {
                    int i = 0;
                    while (i < n && offset + i < approved.length() && buffer[i] == approved.charAt(offset + i)) i++;
                    if (i == n) {
                        offset += n;
                        continue;
                    }
                    changed = new StringBuilder().append(approved, 0, offset);
                }
                changed.append(buffer, 0, n);
            }
            long size = channel.position();
            verifyFile(before, source.inspectFile(file), size);
            if (size > Long.MAX_VALUE - bytes) throw new IOException("工作副本大小超出本机容量");
            bytes += size;
            if (changed == null && offset == approved.length()) return approved;
            String text = changed == null ? approved.substring(0, offset) : changed.toString();
            checkText(text);
            return text;
        } catch (OutOfMemoryError exhausted) {
            throw new IOException("内存不足，无法完整核对研究文件", exhausted);
        }
    }

    boolean matches(Path file, String approved) throws IOException {
        try {
            return read(file, approved).equals(approved);
        } catch (NoSuchFileException missing) {
            return false;
        }
    }
}
