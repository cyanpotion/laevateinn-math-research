package com.xenoamess.cyan_potion.laevateinn.staging;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** The same path, size and content checks apply to the original and proposed text. */
final class StagingFiles {
    static final int MAX_FILES = 32;
    private static final int MAX_FILE = 512 * 1024;
    private static final int MAX_TOTAL = 4 * 1024 * 1024;
    private static final int MAX_MANIFEST = 8 * 1024 * 1024;
    private static final Set<String> DIRECTORIES = Set.of("manuscript", "research", "lean", "experiments");
    private static final Pattern ALLOWED = Pattern.compile(
            "manuscript/((main|supplement|chapter[0-9]{1,4})\\.tex|references\\.bib)|research/(problem|claims)\\.md|"
            + "lean/(Main|Proof|Lemma[0-9]{1,4})\\.lean|"
            + "experiments/(main|check|experiment[0-9]{1,4})\\.(py|cpp)");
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

    private int bytes;
    private int count;

    record Root(Path path, Object key) {
        void verify() throws IOException {
            if (!key.equals(RecoveryFiles.fileKey(path))) throw new IOException("论文或副本目录已被替换");
        }
    }

    static Root directory(Path supplied) throws IOException {
        Path path = supplied.toAbsolutePath();
        if (!RecoveryFiles.attributes(path).isDirectory()) throw new IOException("工作位置不是目录");
        return new Root(path, RecoveryFiles.fileKey(path));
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
        var snapshots = new TreeMap<String, Draft>();
        try (var entries = Files.newDirectoryStream(folder)) {
            for (Path file : entries) {
                String name = file.getFileName().toString();
                if (java.io.File.separatorChar == '\\') name = name.toLowerCase(Locale.ROOT);
                String relative = "manuscript/" + name;
                if (!ALLOWED.matcher(relative).matches() || selected.contains(relative)) continue;
                var attrs = RecoveryFiles.attributes(file);
                if (!attrs.isRegularFile()) throw new IOException("请核对论文源码文件");
                var draft = new Draft(RecoveryFiles.fileKey(file), attrs.size(), attrs.lastModifiedTime());
                if (snapshots.putIfAbsent(relative, draft) != null) throw new IOException("论文源码文件重名");
            }
        }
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
        try {
            return MessageDigest.getInstance("SHA-256").digest(RecoveryFiles.read(path, MAX_MANIFEST));
        } catch (NoSuchFileException missing) {
            return new byte[0];
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }

    String read(Path file) throws IOException {
        checkFolder(file.getParent());
        if (++count > MAX_FILES) throw new IOException("研究副本超过文件个数限制");
        byte[] content = RecoveryFiles.read(file, Math.min(MAX_FILE, MAX_TOTAL - bytes));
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
}
