package com.xenoamess.cyan_potion.laevateinn.lesson;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * Step 7's shared, local Markdown library. Saving and selecting are explicit operations.
 * Neither operation adds text to a prompt or contacts a service.
 */
public final class LessonBook {
    private static final String DIRECTORY = "paper_lessons_learned";
    private static final String INDEX = "README.md";
    private static final String CHECKLIST = "paper_checklist.md";
    private static final String HEADER = "# 研究经验\n";
    private static final Pattern RESERVED = Pattern.compile(
            "(?i)README|paper_checklist|AGENTS|MEMORY|AUTHOR_PROFILE|acknowledgments|CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]");
    private static final Pattern MARKER = Pattern.compile(
            "<!-- lesson-v1 (v[1-9][0-9]*-[a-f0-9]{64}) ([a-f0-9,]+) [a-f0-9]{64} -->");
    private final Path gameHome;

    /** The game installation directory is independent of the active paper collection. */
    public LessonBook(Path gameHome) {
        this.gameHome = gameHome.toAbsolutePath().normalize();
    }

    /**
     * Freeze the current registered source for a step-7 dispatch. A missing PDF is allowed.
     * The editable source must still match the verified archive.
     */
    public static String revision(PaperStore papers, String paperId) throws IOException {
        validateId(paperId);
        int edition = papers.open(paperId).versions().size();
        require(edition > 0, "请先保存可核对的稿件版本");
        return checkedRevision(paperId, edition, papers.readVersion(paperId, edition), () -> papers.readDraft(paperId));
    }

    /** Same source checks within a shelf refresh, subject to its final identity and manifest checks. */
    public static String revision(PaperStore.WorkflowSource entry) throws IOException {
        String paperId = entry.paper().id();
        validateId(paperId);
        int edition = entry.paper().versions().size();
        require(edition > 0, "请先保存可核对的稿件版本");
        return checkedRevision(paperId, edition, entry.archived(), entry::draft);
    }

    private static String checkedRevision(String paperId, int edition, String archived, TextReader draft) throws IOException {
        require(!archived.isBlank() && archived.equals(draft.read()), "当前稿件与存档不一致");
        return version(paperId, edition, archived);
    }

    /** Pin a desk annotation to a registered edition without consulting the editable manuscript. */
    public static String archivedRevision(PaperStore papers, String paperId, int edition) throws IOException {
        validateId(paperId);
        require(edition > 0, "请先选择稿件存档");
        String archived = papers.readVersion(paperId, edition);
        require(!archived.isBlank(), "存档源码为空");
        return version(paperId, edition, archived);
    }

    private static String version(String paperId, int edition, String archived) {
        return "v" + edition + "-" + digest(paperId + "\n" + archived);
    }

    /**
     * Save an explicitly reviewed lesson for a pending step-7 request. Receipts are issued
     * only after all three files and the source revision have been rechecked. Retrying a
     * partial write with the same request repairs missing index or checklist entries.
     */
    public List<Receipt> save(PaperStore papers, ResearchRun run, Lesson lesson) throws IOException {
        Objects.requireNonNull(lesson);
        require(run.step() == 7 && run.status() == ResearchRun.Status.PENDING
                && run.pending().instructionCount() == run.instructions().size(), "需要当前第 7 步的有效请求");
        String id = run.id();
        String version = run.pending().revision();
        write(id, version, digest(run.pending().id()), Optional.of(lesson), () -> revision(papers, id));
        return List.of(receipt(Check.LESSON, version, id + ".md"), receipt(Check.INDEX, version, INDEX),
                receipt(Check.CHECKLIST, version, CHECKLIST));
    }

    /** Annotate the latest saved edition without dispatching work or issuing workflow receipts. */
    public void saveManual(PaperStore papers, String id, int edition, String expected, Lesson lesson) throws IOException {
        String key = digest("manual\n" + expected + "\n" + String.join("\n", lesson.lines()));
        write(id, expected, key, Optional.of(lesson), () -> {
            require(edition == papers.open(id).versions().size(), "已有新版稿件，请重新核对");
            return archivedRevision(papers, id, edition);
        });
    }

    /** A paused completion may outlive either shared index. Restore links only from the bound article. */
    public void resume(PaperStore papers, String id, ResearchRun.Attempt attempt) throws IOException {
        validateId(id);
        require(attempt != null && attempt.step() == 7, "缺少原始经验请求。");
        write(id, attempt.revision(), digest(attempt.id()), Optional.empty(), () -> revision(papers, id));
    }

    @FunctionalInterface
    private interface TextReader {
        String read() throws IOException;
    }

    private void write(String id, String version, String request, Optional<Lesson> lesson, TextReader current) throws IOException {
        require(lesson.isEmpty() || lesson.get().reusable(), "请先移除身份信息并补齐经验各项");
        require(current.read().equals(version), "论文版本已变化，请重新整理");
        Files.createDirectories(gameHome);
        Path root = directory(lesson.isPresent());
        try (var channel = FileChannel.open(root.resolve(".writer.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            require(lock != null, "经验库正在更新，请稍后重试");
            Path article = root.resolve(id + ".md");
            Path index = root.resolve(INDEX);
            Path checklist = root.resolve(CHECKLIST);
            String previous = read(article);
            String previousIndex = read(index);
            String previousList = read(checklist);
            // The article is committed first. A surviving link with no article means prior
            // history was lost, not that the current form is enough to rebuild it.
            require(!previous.isEmpty() || !rows(previousIndex).contains(link(id)),
                    "本篇已有索引但经验文件缺失或为空，请先核对备份");
            var entries = parse(id, previous);
            // A repair must never republish a private or placeholder row from an older file.
            requireReusable(entries);
            String updated = previous;
            if (lesson.isPresent()) {
                merge(entries, version, request, lesson.get());
                updated = render(id, entries, previous);
            } else {
                require(entries.stream().anyMatch(e -> e.revision().equals(version) && e.requests().contains(request)),
                        "找不到暂停前本轮保存的经验。请恢复本篇经验文件后再继续。");
            }
            String links = append(previousIndex, "# 研究经验索引", List.of(link(id)));
            String checks = append(previousList, "# 下一篇论文检查表",
                    entries.stream().map(entry -> check(entry.lesson())).toList());
            require(version.equals(current.read()), "论文版本已变化，请重新整理");
            replace(article, previous, updated);
            replace(index, previousIndex, links);
            replace(checklist, previousList, checks);
            require(updated.equals(read(article)) && links.equals(read(index)) && checks.equals(read(checklist))
                    && version.equals(current.read()), "经验或稿件已变更，请重新核对");
        } catch (OverlappingFileLockException busy) {
            throw new IOException("经验库正在更新，请稍后重试");
        }
    }

    /**
     * Load only the requested paper entries, with no filenames, request IDs or manuscripts
     * in the returned lessons. Empty selection does no I/O. No directory or lock is created.
     */
    public List<Lesson> select(Collection<String> paperIds) throws IOException {
        if (paperIds.isEmpty()) return List.of();
        for (String id : paperIds) validateId(id);
        Path root = directory(false);
        var index = rows(read(root.resolve(INDEX)));
        var checklist = rows(read(root.resolve(CHECKLIST)));
        var selected = new LinkedHashSet<Lesson>();
        for (String id : new LinkedHashSet<>(paperIds)) {
            var entries = parse(id, read(root.resolve(id + ".md")));
            require(!entries.isEmpty() && index.contains(link(id)), "所选经验或索引缺失");
            requireReusable(entries);
            for (Entry entry : entries) {
                require(checklist.contains(check(entry.lesson())), "经验检查表尚未写入");
                selected.add(entry.lesson());
            }
        }
        return List.copyOf(selected);
    }

    /** Selected edition's annotations and the state of this paper's two shared links. */
    public record Inspection(List<Lesson> lessons, int otherEntries, boolean indexed, boolean checklistReady) {
        /** Freeze the selected annotations. */
        public Inspection {
            lessons = List.copyOf(lessons);
        }
    }

    /** Read-only inspection also reports partially saved entries so the player can repair them. */
    public Inspection inspect(PaperStore papers, String id, int edition) throws IOException {
        String selected = archivedRevision(papers, id, edition);
        if (Files.notExists(gameHome.resolve(DIRECTORY), NOFOLLOW_LINKS)) {
            return new Inspection(List.of(), 0, false, false);
        }
        Path root = directory(false);
        var entries = parse(id, read(root.resolve(id + ".md")));
        var lessons = entries.stream().filter(e -> selected.equals(e.revision())).map(Entry::lesson).toList();
        boolean indexed = rows(read(root.resolve(INDEX))).contains(link(id));
        var checks = rows(read(root.resolve(CHECKLIST)));
        boolean complete = !entries.isEmpty() && entries.stream().allMatch(e -> checks.contains(check(e.lesson())));
        return new Inspection(lessons, entries.size() - lessons.size(), indexed, complete);
    }

    private static Receipt receipt(Check check, String version, String file) {
        return new Receipt(check, version, "lesson-book", DIRECTORY + "/" + file);
    }

    private static String link(String id) {
        return "- [" + id + "](" + id + ".md)";
    }

    private static String check(Lesson lesson) {
        return "- [ ] " + lesson.scope() + " · " + lesson.nextCheck();
    }

    private static void requireReusable(List<Entry> entries) throws IOException {
        require(entries.stream().allMatch(entry -> entry.lesson().reusable()),
                "本篇历史经验含未填写项或身份信息，请先核对本机记录");
    }

    private static Set<String> rows(String content) {
        // A restored file can start directly with a link or check after its byte-order mark.
        String body = content.startsWith("\uFEFF") ? content.substring(1) : content;
        // Markdown hard breaks leave trailing spaces on otherwise identical links and checks.
        var rows = new HashSet<String>();
        body.lines().forEach(line -> rows.add(line.stripTrailing()));
        return rows;
    }

    private static String append(String current, String header, List<String> additions) {
        var seen = rows(current);
        String newline = current.contains("\r\n") ? "\r\n" : "\n";
        var missing = new StringBuilder();
        for (String line : additions) {
            if (seen.add(line)) missing.append(line).append(newline);
        }
        if (missing.isEmpty()) return current;
        if (current.isEmpty()) current = header + "\n\n";
        return current + (current.endsWith("\n") ? "" : newline) + missing;
    }

    private record Entry(String revision, List<String> requests, Lesson lesson) {
        String block(String id) {
            String keys = String.join(",", requests);
            String body = String.join("\n", lesson.lines());
            String hash = digest(id + "\n" + revision + "\n" + keys + "\n" + body);
            return "## 第 " + revision.substring(1, revision.indexOf('-')) + " 版\n"
                    + "<!-- lesson-v1 " + revision + " " + keys + " " + hash + " -->\n" + body + "\n";
        }
    }

    private static void merge(List<Entry> entries, String revision, String request, Lesson lesson) throws IOException {
        int match = -1;
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            boolean same = entry.revision().equals(revision) && entry.lesson().equals(lesson);
            if (entry.requests().contains(request)) {
                require(same, "请求已关联另一版本或经验");
                return;
            }
            if (same) match = i;
        }
        if (match < 0) {
            entries.add(new Entry(revision, List.of(request), lesson));
        } else {
            var requests = new ArrayList<>(entries.get(match).requests());
            requests.add(request);
            entries.set(match, new Entry(revision, requests, lesson));
        }
    }

    private static String render(String id, List<Entry> entries, String previous) {
        // Restored Markdown may have a UTF-8 BOM or Windows line endings. Reproduce that
        // exact file format while keeping each entry's canonical body and marker unchanged.
        var out = new StringBuilder();
        if (previous.startsWith("\uFEFF")) out.append('\uFEFF');
        out.append(HEADER);
        for (Entry entry : entries) out.append('\n').append(entry.block(id));
        String text = out.toString();
        return previous.contains("\r\n") ? text.replace("\n", "\r\n") : text;
    }

    private static List<Entry> parse(String id, String content) throws IOException {
        var entries = new ArrayList<Entry>();
        if (content.isEmpty()) return entries;
        String error = "经验已在外部更改或格式无法识别，请先核对";
        var requests = new HashSet<String>();
        var lines = content.lines().toList();
        require(lines.size() >= 9 && (lines.size() - 1) % 8 == 0, error);
        for (int i = 1; i < lines.size(); i += 8) {
            var marker = MARKER.matcher(lines.get(i + 2));
            require(marker.matches(), error);
            List<String> keys = List.of(marker.group(2).split(",", -1));
            for (String key : keys) require(key.length() == 64 && requests.add(key), error);
            try {
                entries.add(new Entry(marker.group(1), keys, Lesson.parse(lines.subList(i + 3, i + 8))));
            } catch (IllegalArgumentException invalid) {
                throw new IOException(error);
            }
        }
        require(content.equals(render(id, entries, content)), error);
        if (entries.size() == 1) return entries;

        // Validate every original block first. Restored copies can carry separate request
        // keys for identical content. Keep all bindings and combine them only on a later save.
        record Key(String revision, Lesson lesson) { }
        var merged = new LinkedHashMap<Key, Entry>();
        for (var entry : entries) {
            var key = new Key(entry.revision(), entry.lesson());
            merged.computeIfAbsent(key, k -> new Entry(k.revision(), new ArrayList<>(), k.lesson()))
                    .requests().addAll(entry.requests());
        }
        return new ArrayList<>(merged.values());
    }

    private Path directory(boolean create) throws IOException {
        Path root = gameHome.toRealPath().resolve(DIRECTORY);
        if (create && Files.notExists(root, NOFOLLOW_LINKS)) Files.createDirectories(root);
        var attrs = Files.readAttributes(root, BasicFileAttributes.class, NOFOLLOW_LINKS);
        require(attrs.isDirectory() && !attrs.isOther() && root.toRealPath().equals(root), "经验目录不可用");
        return root;
    }

    private static void validateId(String id) throws IOException {
        require(id != null && id.matches("[a-zA-Z0-9_-]{1,96}") && !RESERVED.matcher(id).matches(),
                "论文编号无效或与经验库保留文件冲突");
    }

    private static String read(Path path) throws IOException {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return "";
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(RecoveryFiles.read(path))).toString();
    }

    private static void replace(Path target, String expected, String updated) throws IOException {
        if (expected.equals(updated)) return;
        byte[] bytes = updated.getBytes(UTF_8);
        Path temp = Files.createTempFile(target.getParent(), ".lesson-", ".tmp");
        try {
            Files.write(temp, bytes);
            require(read(target).equals(expected), "经验已被其他写入者更新，请重读");
            Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }
}
