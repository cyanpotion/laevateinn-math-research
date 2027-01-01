package com.xenoamess.cyan_potion.laevateinn.texdesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight.Kind;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight.Report;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Append-only, anonymous TeX attachments to a saved desk edition. Does not invoke a typesetter. */
public final class TexDesk {
    private static final Pattern NAME = Pattern.compile("r([0-9]{4}|[1-9][0-9]{4,})-[0-9a-f]{64}\\.tex");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)\\\\author\\b(?!\\s*\\{\\s*(?:anonymous\\s*)?})"
            + "|\\\\(?:email|address|affil|affiliation|institute|orcid|orcidlink|thanks|authornote)\\b"
            + "|[a-z0-9._+-]@[a-z0-9.-]+\\.[a-z]{2,}|\\b\\d{4}-\\d{4}-\\d{4}-\\d{3}[0-9x]\\b"
            + "|\\b(?:sk-[a-z0-9_-]{12}|gh[pousr]_|github_pat_|bearer\\s+\\S{8})"
            + "|\\b(?:(?:openai|zenodo|github)[ _-]?)?(?:api[ _-]?key|password|(?:access[ _-]?|refresh[ _-]?)?token)"
            + "[\"']?\\s*[:=]"
            // Build notes in TeX comments are archived too. Do not reject public URL paths or f:\mathbb.
            + "|\\bfile://|\\b[a-z]:[\\\\/]users[\\\\/]|(?<![\\w./-])(?:/(?:home|users)/|~/)"
            + "|-----BEGIN [A-Z0-9 _-]{0,64}PRIVATE KEY");
    private static final String BOUNDARY = "手写源码独立保存。书架仍显示原笔记预览，未编译或更新 PDF。";
    private static final String MISSING = "请先在研究桌保存一版英文草稿，再打开「TeX 原稿」。";
    private static final String READ_ONLY = "当前稿仅供阅读。请在最新可编辑的英文草稿上保存手写源码。";
    private static final String BUSY = "另一个窗口正在保存或上架本篇，请稍后重试。";
    private static final String CHANGED = "稿件或手写源码已变化。请先复制当前编辑内容，再重新打开并核对。";
    private static final String UNAVAILABLE = "无法核对所选存档或手写源码。请检查论文目录、存档摘要和文件权限。";

    private TexDesk() { }

    private record Snapshot(String base, Path directory, String folder, long count, String previous, String latest,
                            String text, String archived) {
        String marker() {
            // A copy moved to a different collection keeps the same paper id and source digest.
            return "% 保留首行，在下方粘贴匿名英文 TeX。首行不写入文件。  " + folder + "  "
                    + (count == 0 ? "笔记源码" : "手写稿第 " + count + " 份") + "  "
                    + digest(directory + "\n" + base + "\n", latest.getBytes(UTF_8));
        }

        String name(long index, byte[] source) {
            return String.format(Locale.ROOT, "r%04d-", index) + digest(base + "\n" + index + "\n", source) + ".tex";
        }

        @Override public String toString() { return "TeX snapshot"; }
    }

    /**
     * Read only the selected, one-based edition and its latest manual source, if any.
     * @param notebook local research notebook
     * @param paperId selected paper
     * @param edition archived edition
     * @param gameHome reserved by the desktop
     * @param profile reserved by the desktop
     * @return text for the research assistant without manuscript content or private paths
     * @throws IOException if the selected snapshot is inconsistent
     */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return reportText(MISSING);
        Snapshot snapshot;
        try {
            snapshot = load(notebook, paperId, edition);
        } catch (IOException unavailable) {
            return unavailable.getMessage();
        }
        if (snapshot.count == 0) {
            return reportText("英文原稿  ·  第 ") + edition + reportText(" 版\n本版尚无手写 TeX。编辑时请保留首行，在下方替换整份源码。")
                    + reportText("\n首次编辑从本版笔记源码开始。保存位置在「打开目录」下的 ") + snapshot.folder
                    + reportText("\n只保存匿名英文稿。确认前请自行删除个人资料、路径和凭据。\n") + reportText(BOUNDARY)
                    + workingCopy(notebook, paperId, edition, snapshot);
        }
        String history = "";
        if (!snapshot.previous.isEmpty()) {
            try {
                String old = readCopy(notebook, paperId, snapshot, snapshot.previous, snapshot.count - 1);
                history = history(snapshot.previous, old, snapshot.text);
            } catch (IOException | SecurityException invalid) {
                history = reportText("上一份手写稿无法核对，未对比差异。请从本篇本地 Git 核查原文件。");
            }
        }
        return describe(edition, snapshot.count, snapshot.folder + snapshot.latest, history, snapshot.text,
                TexPreflight.inspectEnglish(snapshot.text)) + workingCopy(notebook, paperId, edition, snapshot);
    }

    /**
     * Prepare counts and line-level checks for the player's discussion preview. The manuscript, comments,
     * paths and preflight messages may contain private text, so only fixed category names are included.
     * @param notebook local research notebook
     * @param paperId selected paper
     * @param edition archived edition
     * @param gameHome reserved by the desktop
     * @param profile reserved by the desktop
     * @return diagnostics or empty text if the requested manual source is absent or unverifiable
     * @throws IOException if the local notebook cannot be read
     */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return "";
        Snapshot snapshot;
        try {
            snapshot = load(notebook, paperId, edition);
        } catch (IOException unavailable) {
            return "";
        }
        if (snapshot.count == 0) return "";
        return "笔记第 " + edition + " 版 · 第 " + snapshot.count + " 份手写 TeX，共 "
                + snapshot.text.lines().count() + " 行。未附原文，未编译。\n"
                + diagnostics(TexPreflight.inspectEnglish(snapshot.text), true) + "\n" + TexReview.citations(snapshot.text);
    }

    /**
     * Build the native editor's private form. Never send its contents to automation or to a model.
     * @param notebook local research notebook
     * @param paperId selected paper
     * @param edition archived edition
     * @param gameHome reserved by the desktop
     * @param profile reserved by the desktop
     * @return a binding marker followed by the current manual copy or the selected note source
     * @throws IOException if no usable edition is available
     */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Snapshot snapshot = load(notebook, paperId, edition);
        return snapshot.marker() + "\n" + snapshot.text;
    }

    /**
     * Append a versioned artifact through the local evidence store without replacing the paper or its PDF.
     * @param notebook local research notebook
     * @param paperId selected paper
     * @param edition expected original edition
     * @param gameHome reserved by the desktop
     * @param profile reserved by the desktop
     * @param form returned marker line and player-edited LaTeX
     * @return local receipt or actionable preflight diagnostics
     * @throws IOException if the paper could not be checked or archived
     */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        if (edition < 1) return MISSING;
        int newline = form == null ? -1 : form.indexOf('\n');
        if (newline < 0) return "未保存。请保留编辑框首行，在下一行粘贴源码。";
        String source = form.substring(newline + 1);
        // A surrogate that remains after code point decoding is unpaired and cannot be encoded as UTF-8.
        if (source.isBlank() || source.codePoints().anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE
                || Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t')) {
            return "未保存。请提供非空 UTF-8 文本并移除特殊控制字符。";
        }
        if (PRIVATE.matcher(source).find()) {
            return "未保存。检测到可能的署名、联系方式、私有路径或凭据。请先去除这些内容，另在身份卡中管理署名。";
        }
        Report check = TexPreflight.inspectEnglish(source);
        if (check.issues().stream().anyMatch(TexDesk::blocking)) {
            return "未保存。请先检查外部操作、越界路径或预检上限。\n" + diagnostics(check);
        }
        try {
            Path root = notebook.store().open(paperId).directory();
            Path local = root.resolve(".local");
            if (!regular(local, true)) throw new IOException();
            // Match Notebook's lock order for draft saves and shelving. Keep the TeX lock for older editors.
            synchronized (notebook) {
                try (var editions = FileChannel.open(local.resolve("edition.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                     var editionLock = editions.tryLock();
                     var copies = FileChannel.open(local.resolve("texdesk.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                     var copyLock = copies.tryLock()) {
                    if (editionLock == null || copyLock == null) return BUSY;
                    Snapshot s = load(notebook, paperId, edition);
                    if (!s.directory.equals(root) || !s.marker().equals(form.substring(0, newline).stripTrailing())) {
                        return "未保存。" + CHANGED + "\n当前所选笔记第 " + edition + " 版"
                                + (s.count == 0 ? "尚无手写稿。" : "上次保存于 " + s.folder + s.latest);
                    }
                    int current = notebook.store().open(paperId).versions().size();
                    if (current != edition) return READ_ONLY + "\n当前为第 " + edition + " 版，最新为第 " + current + " 版。";
                    if (notebook.kind(paperId) != Notebook.Kind.NOTES || notebook.run(paperId).isEmpty()) return READ_ONLY;
                    if (s.text.equals(source)) return "内容没有变化，未新增手写稿。\n"
                            + report(notebook, paperId, edition, gameHome, profile);
                    byte[] bytes = source.getBytes(UTF_8);
                    String relative = s.folder + s.name(s.count + 1, bytes);
                    notebook.store().saveEvidence(paperId, relative, Optional.empty(), bytes);
                    return "已记入本篇本地 Git。\n" + describe(edition, s.count + 1, relative,
                            history(s.latest, s.text, source), source, check) + workingCopy(notebook, paperId, edition, s);
                }
            }
        } catch (OverlappingFileLockException busy) {
            return BUSY;
        } catch (IOException | SecurityException failure) {
            throw new IOException("未确认保存完成。请核对本篇 Git、磁盘上的手写稿和版本后再试。");
        }
    }

    private static Snapshot load(Notebook notebook, String id, int edition) throws IOException {
        if (edition < 1) throw new IOException(MISSING);
        Notebook.Kind kind;
        try {
            kind = notebook.kind(id);
        } catch (IOException | SecurityException failure) {
            throw new IOException(UNAVAILABLE);
        }
        if (kind == Notebook.Kind.IMPORTED) throw new IOException("导入的 PDF 只供阅读，没有可编辑的 TeX 原稿。");
        try {
            var store = notebook.store();
            var paper = store.open(id);
            if (edition > paper.versions().size()) throw new IOException();
            String original = store.readVersion(id, edition);
            String base = digest(id + "\n" + edition + "\n", original.getBytes(UTF_8));
            String folder = String.format(Locale.ROOT, "research/texdesk/v%03d/", edition);
            Path dir = paper.directory();
            var initial = new Snapshot(base, dir, folder, 0, "", "", original, original);
            for (Path part : Path.of(folder)) {
                dir = dir.resolve(part);
                if (Files.notExists(dir, NOFOLLOW_LINKS)) return initial;
                if (!regular(dir, true)) throw new IOException();
            }
            // r10000 follows r9999 numerically. Only the last two names are needed for the report.
            var numbers = new HashSet<Long>();
            long count = 0;
            String latest = "", previous = "";
            try (var files = Files.list(dir)) {
                var copies = files.iterator();
                while (copies.hasNext()) {
                    String name = copies.next().getFileName().toString();
                    var match = NAME.matcher(name);
                    if (!match.matches()) throw new IOException();
                    long number = Long.parseLong(match.group(1));
                    if (number == 0 || !numbers.add(number)) throw new IOException();
                    if (number > count) {
                        previous = latest;
                        latest = name;
                        count = number;
                    } else if (number == count - 1) {
                        previous = name;
                    }
                }
            }
            if (count == 0) return initial;
            if (count != numbers.size()) throw new IOException(); // a gap in the sequence
            String text = readCopy(notebook, id, initial, latest, count);
            return new Snapshot(base, paper.directory(), folder, count, previous, latest, text, original);
        } catch (IOException | java.io.UncheckedIOException | NumberFormatException | SecurityException failure) {
            throw new IOException(UNAVAILABLE);
        }
    }

    // The editable main.tex may have changed outside the game. Only compare locally with its own archive.
    private static String workingCopy(Notebook notebook, String id, int edition, Snapshot snapshot) {
        try {
            var paper = notebook.store().open(id);
            if (paper.versions().size() != edition) return reportText("\n历史版未与当前工作稿对比。");
            if (!paper.directory().equals(snapshot.directory)) throw new IOException();
            byte[] bytes = RecoveryFiles.read(snapshot.directory.resolve("manuscript/main.tex"));
            String working = UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            if (!notebook.store().open(id).equals(paper)) throw new IOException();
            String heading = reportText("\n主稿对照 · 工作稿与第 ") + edition + reportText(" 版归档源码");
            return heading + (snapshot.archived.equals(working) ? reportText("一致。")
                    : reportText("不同。工作稿改动尚未收入本版，请先备份再核对。\n")
                    + TexReview.compare(snapshot.archived, working));
        } catch (IOException | SecurityException unavailable) {
            return reportText("\n无法核对工作稿。请检查主稿文件、编码、大小和当前版号。");
        }
    }

    private static boolean regular(Path path, boolean directory) throws IOException {
        var a = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        return (directory ? a.isDirectory() : a.isRegularFile()) && !a.isOther()
                && !a.isSymbolicLink() && path.toRealPath().equals(path);
    }

    private static String readCopy(Notebook notebook, String id, Snapshot snapshot, String name, long number)
            throws IOException {
        Path file = snapshot.directory.resolve(snapshot.folder).resolve(name);
        if (!regular(file, false)) throw new IOException();
        byte[] bytes = notebook.store().readEvidence(id, snapshot.folder + name).orElseThrow(IOException::new);
        if (!name.equals(snapshot.name(number, bytes))) throw new IOException();
        return UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    }

    private static String history(String name, String old, String current) {
        if (name.isEmpty()) return "";
        return reportText("上一份手写稿仍在同一目录下 ") + name + "\n" + TexReview.changes(old, current);
    }

    private static String describe(int edition, long count, String file, String history, String source, Report check) {
        return reportText("英文原稿  ·  笔记第 ") + edition + reportText(" 版  ·  第 ") + count + reportText(" 份手写稿\n")
                + reportText("在「打开目录」中查找\n") + file + "\n"
                + (history.isEmpty() ? reportText("首次手写前的笔记源码仍保留在本版存档中。") : history)
                + "\n" + reportText(BOUNDARY) + "\n" + diagnostics(check) + "\n" + TexReview.citations(source);
    }

    private static boolean blocking(TexPreflight.Issue i) {
        return i.kind() == Kind.EXTERNAL_ACTION || i.kind() == Kind.INVALID_PATH || i.kind() == Kind.LIMIT;
    }

    private static String diagnostics(Report check) {
        return diagnostics(check, false);
    }

    private static String diagnostics(Report check, boolean excerpt) {
        var text = new StringBuilder(reportText("预检只查看这一份源码。未展开宏或核对书目，无法保证执行安全。"));
        if (check.issues().isEmpty()) return text.append(reportText("\n暂未发现可定位的问题。")).toString();
        text.append(reportText("\n需核对 ")).append(check.issues().size()).append(reportText(" 处。"));
        var blocking = check.issues().stream().filter(TexDesk::blocking);
        var warnings = check.issues().stream().filter(issue -> !blocking(issue));
        for (var issue : Stream.concat(blocking, warnings).limit(10).toList()) {
            text.append(reportText("\n第 ")).append(issue.line()).append(reportText(" 行  "));
            text.append(excerpt ? switch (issue.kind()) {
                case EXTERNAL_ACTION -> reportText("可能访问外部文件或程序");
                case INVALID_PATH -> reportText("引用路径异常");
                case MISSING_FILE -> reportText("当前预检缺少所需文件");
                case INCLUDE_CYCLE -> reportText("文件循环引用");
                case UNSUPPORTED -> reportText("正文或命令需人工核对");
                case DUPLICATE_LABEL -> reportText("标签重复");
                case UNKNOWN_LABEL -> reportText("引用的标签未在本稿定义");
                case STRUCTURE -> reportText("文档结构或配对符异常");
                case LIMIT -> reportText("已达预检上限，检查不完整");
            } : issue.message());
        }
        if (check.issues().size() > 10) text.append(reportText("\n本页仅列前 10 处。"));
        return text.toString();
    }

    private static String digest(String prefix, byte[] content) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            hash.update(prefix.getBytes(UTF_8));
            return HexFormat.of().formatHex(hash.digest(content));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }
}
