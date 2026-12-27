package com.xenoamess.cyan_potion.laevateinn.recovery;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyCopy;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles.*;

/**
 * Read-only inventory for an idle collection. Run on a worker, without an active writer.
 * Names in findings are for local display only, never paths to open or upload.
 */
public final class CollectionRecovery {
    /** A fixed diagnosis with a suggested manual action. */
    public enum Issue {
        UNAVAILABLE("集合不可访问，请核对盘符、权限和设置中的论文目录，勿用空目录替代原库"),
        UNRECOGNIZED("没有论文清单，待识别，请核对目录来源"),
        WRONG_LEVEL("集合根目录有论文清单。若选成了单篇目录，请切回其上一级集合再自检"),
        LOOSE_FILE("集合根目录有独立稿件。单份 PDF 可用书架导入，迁移论文请从原库复制完整目录"),
        PARTIAL_PAPER("发现论文材料但缺少 paper.json。先保留现状，从旧库或备份找回含 .git 和清单的整篇目录"),
        PARTIAL_CREATE("开题临时目录，请先核对对应的正式副本，保留未完成内容，勿直接改名上架"),
        BAD_METADATA("论文清单损坏或格式不受支持，请比对备份"),
        DUPLICATE("有多个副本共用论文编号，请先选定工作副本"),
        MISSING_GIT("缺少独立本地 Git 或必要文件，请先找回历史"),
        ROOT_GIT("集合根目录发现 Git 标记，请确认没有将整个论文库纳入同一仓库或子模块"),
        LINKED_GIT("本篇 .git 是文件，可能来自子模块或共享工作区。请核对独立的本地历史，未读取其指向位置"),
        REMOTE_GIT("本篇 Git 配置含远端段。请核对是否误用了外部仓库，研究室不会推送论文"),
        INCLUDED_GIT("本篇 Git 配置含外部配置引用。请核对独立仓库的来源，未加载被引用文件"),
        GIT_CONFLICT("Git 分支、锁或操作状态异常。先确认写入已结束并核对本地历史，勿直接删除锁"),
        READ_ONLY("当前目录或文件不可写。可先只读查阅已核对的存档，保存前请检查磁盘和权限"),
        COMMITTED_DRAFT("本版草稿已在本地 Git 提交，保存标记待清理。已按本版核对存档，请勿重复保存或手动删除标记"),
        COMMITTED_EVIDENCE("证据已在本地 Git 提交，保存标记待清理。已按提交后的记录检查进度，请勿重复提交或手动删除标记"),
        UNFINISHED_DRAFT("草稿保存可能中断，本地 Git 仍对应保存前的版本。请先备份整篇，再核对工作稿和临时文件"),
        UNFINISHED_EVIDENCE("证据保存可能中断，本地 Git 仍对应保存前的记录。请保留原件和临时记录，核对后再继续研究"),
        SAVE_UNKNOWN("保存结果未知。请保留标记与备份，先核对本篇的本地 Git 及保存记录"),
        BAD_PRIOR("无法核对保存前的记录，提交结果未知。请保留现场，从本机历史或备份比对，勿直接采用候选内容"),
        NO_CHECKPOINT("缺少开题记录，请核对关联题卡或导入记录"),
        BAD_CHECKPOINT("研究进度损坏或编号不符，勿直接重置"),
        PENDING("上次请求的结果未确定，请先核对回执，勿重复派发"),
        UNLINKED("题卡与本篇关联不一致，请核对原来的论文集合"),
        MISSING_PAPER("题卡关联的论文未被识别。先切回原集合，若是误删，请从回收站或备份找回整篇目录再自检"),
        MISSING_EDITION("存档文件缺失，请从同版备份或本机历史中找回，勿用其他版补齐"),
        MATCHING_ARCHIVE("最新存档与登记摘要相符。先备份工作稿，再另存该存档作恢复比对，勿直接覆盖"),
        MATCHING_WORKING("工作文件与最新登记摘要相符。请先另存该文件，再与缺损存档及备份核对"),
        ALTERED_EDITION("存档内容与登记摘要不符，请保留并比对两版"),
        WORKING_COPY("工作稿缺失或与最新存档不同，请比对后再保存"),
        ORPHAN("发现未登记的版本或文件，请先核对清单和内容"),
        STAGED("发现中断保存的临时材料，请核对是否有未保存内容"),
        UNSAFE("遇到链接、特殊文件或无法核对的链接数，已跳过"),
        TOO_LARGE("超过自检大小或数量上限，未完成检查"),
        UNREADABLE("无法稳定读取，请暂停写入并核对权限后重试");

        private final String advice;

        Issue(String advice) { this.advice = advice; }

        /** Localized description without raw filesystem or parser exceptions. */
        public String advice() { return advice; }
    }

    /** Relative location and recovery advice. */
    public record Finding(String location, Issue issue) {}

    /** A recognized manifest and an intact archive are separate facts. */
    public record Report(int recognized, int intactEditions, List<Finding> findings) {
        public Report { findings = List.copyOf(findings); }

        /** Player-facing local text. No manuscript, identity, absolute path, or Git output. */
        public String chinese() {
            var text = new StringBuilder("论文集合只读自检\n已识别 ").append(recognized)
                    .append(" 篇，存档摘要一致 ").append(intactEditions).append(" 版。未修改文件。");
            if (findings.isEmpty()) text.append(recognized == 0
                    ? "\n集合为空。若原先有论文，请核对盘符和设置中的论文目录，勿据此清空旧记录。"
                    : "\n本次检查未发现异常。");
            for (Finding f : findings) text.append('\n').append(f.location()).append(" · ").append(f.issue().advice());
            return text.toString();
        }
    }

    private record Manifest(int schema, @JsonProperty("paper_id") String id, String title, List<Edition> versions) {}
    private record Edition(int number, String created, String sourceSha256,
                           @JsonProperty(required = true) String pdfSha256, String buildSha256) {}
    private record Checkpoint(String id, boolean imported, Card origin, ResearchRun run) {}
    private record PriorEvidence(String relative, String sha256) {}

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();
    private static final int MAX_ENTRIES = 4096;
    // Only recognize section headers. Never expand URLs, includes or repository pointers.
    private static final Pattern EXTERNAL = Pattern.compile("(?im)^\\h*\\[\\h*(remote|includeif|include)(?=[.\\h\\]])");
    private final Path root;
    private final List<Finding> findings = new ArrayList<>();
    private final Map<String, List<Path>> byId = new HashMap<>();
    private final Map<String, String> linkedCards = new HashMap<>();
    private final boolean checkLinks;
    private int recognized;
    private int intact;

    /** Inspect only the collection, without opening a profile or creating a notebook. */
    public static Report inspect(Path collection) {
        return new CollectionRecovery(collection, null).scan();
    }

    /** Explicit passive entry point for the library view. All inspections avoid external processes. */
    public static Report inspectPassive(Path collection) {
        return inspect(collection);
    }

    /** Also check both sides of topic links using an already loaded snapshot of the active profile. */
    public static Report inspect(Path collection, Collection<Card> cards) {
        return new CollectionRecovery(collection, List.copyOf(cards)).scan();
    }

    private CollectionRecovery(Path collection, Collection<Card> cards) {
        root = collection.toAbsolutePath();
        checkLinks = cards != null;
        if (checkLinks) {
            for (Card card : cards) {
                if (card.started() && linkedCards.put(card.paperId(), card.id()) != null) add(root, Issue.UNLINKED);
            }
        }
    }

    private Report scan() {
        try {
            if (!attributes(root).isDirectory()) throw new IOException();
            checkWritable(root);
            for (Path entry : children(root)) {
                check(entry, () -> {
                    String name = entry.getFileName().toString().toLowerCase(Locale.ROOT);
                    var info = attributes(entry);
                    if (name.equals(".git") || name.equals(".gitmodules")) add(entry, Issue.ROOT_GIT);
                    else if (info.isDirectory()) inspectDirectory(entry);
                    else {
                        if (name.equals("paper.json")) add(entry, Issue.WRONG_LEVEL);
                        else if (name.endsWith(".tex") || name.endsWith(".pdf")) add(entry, Issue.LOOSE_FILE);
                        else if (name.startsWith("paper-")) add(entry, Issue.UNRECOGNIZED);
                    }
                });
            }
            for (var group : byId.values()) {
                if (group.size() > 1) group.forEach(path -> add(path, Issue.DUPLICATE));
            }
            for (String id : linkedCards.keySet()) {
                if (!byId.containsKey(id)) {
                    String location = id.matches("[A-Za-z0-9_-]{1,96}") ? "题卡关联的论文 " + id : "题卡";
                    findings.add(new Finding(location, Issue.MISSING_PAPER));
                }
            }
        } catch (UnsafePath rejected) {
            add(root, Issue.UNSAFE);
        } catch (IOException | UncheckedIOException | SecurityException unavailable) {
            add(root, Issue.UNAVAILABLE);
        }
        return new Report(recognized, intact, findings.stream()
                .sorted(java.util.Comparator.comparing(Finding::location).thenComparing(Finding::issue)).toList());
    }

    private List<Path> children(Path dir) throws IOException {
        if (!attributes(dir).isDirectory()) throw new IOException();
        try (var files = Files.list(dir)) {
            var first = files.limit(MAX_ENTRIES + 1).toList();
            if (first.size() > MAX_ENTRIES) add(dir, Issue.TOO_LARGE);
            return first.subList(0, Math.min(MAX_ENTRIES, first.size()));
        }
    }

    private void add(Path path, Issue issue) {
        String relative = path.equals(root) ? "集合" : root.relativize(path).toString().replace('\\', '/')
                .replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", "?");
        findings.add(new Finding(relative, issue));
    }

    @FunctionalInterface private interface Check { void run() throws IOException; }

    private void check(Path path, Check task) {
        try {
            task.run();
        } catch (UnsafePath unsafe) {
            add(path, Issue.UNSAFE);
        } catch (TooLarge large) {
            add(path, Issue.TOO_LARGE);
        } catch (IOException | UncheckedIOException | SecurityException failure) {
            add(path, Issue.UNREADABLE);
        }
    }

    // Probe only paths already checked by RecoveryFiles. Opening a test file could damage a read-only backup.
    private void checkWritable(Path path) {
        if (!Files.isWritable(path)) add(path, Issue.READ_ONLY);
    }

    private void inspectDirectory(Path dir) {
        if (dir.getFileName().toString().startsWith(".creating-")) {
            add(dir, Issue.PARTIAL_CREATE);
            return;
        }
        Path meta = dir.resolve("paper.json");
        check(meta, () -> {
            var current = metadata(meta);
            if (current == null) return;
            checkWritable(dir);
            checkWritable(meta);
            Path git = dir.resolve(".git");
            int beforeGit = findings.size();
            check(git, () -> git(git));
            boolean usable = findings.subList(beforeGit, findings.size()).stream()
                    .allMatch(f -> f.issue() == Issue.READ_ONLY);
            var manifest = visibleManifest(dir, current, usable);
            if (manifest == null) return;
            recognized++;
            byId.computeIfAbsent(manifest.id, ignored -> new ArrayList<>()).add(dir);
            Path state = dir.resolve("research/workflow/state.json");
            check(state, () -> checkEvidence(dir, state, manifest, usable));
            checkEditions(dir, manifest.versions);

            Path temp = dir.resolve(".local");
            check(temp, () -> {
                if (!present(temp)) return;
                checkWritable(temp);
                for (var child : children(temp)) {
                    String name = child.getFileName().toString();
                    if (name.startsWith("edition-") || name.startsWith("save-") && !name.equals("save-pending.json")) {
                        add(child, Issue.STAGED);
                    }
                }
            });
        });
    }

    // Mirror PaperStore's read barrier without opening another paper or starting Git. A candidate may
    // already have replaced paper.json and main.tex while its commit could still have failed.
    private Manifest visibleManifest(Path dir, Manifest current, boolean usable) throws IOException {
        Path marker = dir.resolve(".local/save-pending.json");
        if (!present(marker)) return current;
        var previous = metadata(marker);
        if (previous == null) {
            add(marker, Issue.BAD_PRIOR);
            return null;
        }
        int count = previous.versions.size();
        if (!previous.id.equals(current.id) || !previous.title.equals(current.title)
                || current.versions.size() < count || current.versions.size() > count + 1
                || !previous.versions.equals(current.versions.subList(0, count))) {
            add(marker, Issue.BAD_PRIOR);
            return null;
        }
        if (!usable || present(dir.resolve(".local/evidence-pending.json"))) {
            add(marker, Issue.SAVE_UNKNOWN);
        } else if (current.versions.size() == count + 1 && PaperStore.committedDraft(dir)) {
            add(marker, Issue.COMMITTED_DRAFT);
            return current;
        } else if (PaperStore.previousCommitIntact(dir)) {
            add(marker, Issue.UNFINISHED_DRAFT);
        } else {
            add(marker, Issue.SAVE_UNKNOWN);
        }
        return previous;
    }

    private void checkEvidence(Path dir, Path state, Manifest manifest, boolean usable) throws IOException {
        Path marker = dir.resolve(".local/evidence-pending.json");
        Path backup = dir.resolve(".local/evidence-prior");
        if (!present(marker)) {
            if (present(backup)) add(backup, Issue.STAGED);
            checkpoint(dir, state, manifest);
            return;
        }
        // Only PaperStore can validate a marker against its Git objects. This inspector reads
        // the fixed workflow path or its verified prior snapshot, never a marker-supplied path.
        PriorEvidence prior;
        byte[] data = read(marker, 8 * 1024 * 1024);
        try {
            prior = JSON.readValue(data, PriorEvidence.class);
        } catch (IOException malformed) {
            add(marker, Issue.BAD_PRIOR);
            return;
        }
        if (prior == null || !validEvidenceLabel(prior.relative) || prior.sha256 == null
                || !prior.sha256.matches("-|[0-9a-f]{64}")) {
            add(marker, Issue.BAD_PRIOR);
            return;
        }
        boolean canConfirm = usable && !present(dir.resolve(".local/save-pending.json"));
        if (canConfirm && PaperStore.committedEvidence(dir)) {
            add(marker, Issue.COMMITTED_EVIDENCE);
            checkpoint(dir, state, manifest);
            return;
        }
        boolean absent = prior.sha256.equals("-");
        if (absent ? present(backup) : !present(backup) || !prior.sha256.equals(digest(backup))) {
            add(marker, Issue.SAVE_UNKNOWN);
            add(backup, Issue.BAD_PRIOR);
            return;
        }
        boolean previous = canConfirm && PaperStore.previousCommitIntact(dir);
        add(marker, previous ? Issue.UNFINISHED_EVIDENCE : Issue.SAVE_UNKNOWN);
        if (Path.of("research/workflow/state.json").equals(Path.of(prior.relative))) {
            // Without a matching commit, a structurally sound backup can still represent the
            // wrong checkpoint. Do not infer a new, lost or still-pending request from it.
            if (!previous) return;
            if (absent) add(state, Issue.NO_CHECKPOINT);
            else checkpoint(dir, backup, manifest);
        } else {
            checkpoint(dir, state, manifest);
        }
    }

    private static boolean validEvidenceLabel(String relative) {
        if (relative == null || relative.length() > 4096 || !relative.matches("(research|references|lean|experiments)/.+")) {
            return false;
        }
        for (String part : relative.split("/", -1)) {
            if (!part.matches("[\\p{L}\\p{N}_-][\\p{L}\\p{N} _.-]*") || part.endsWith(".") || part.endsWith(" ")
                    || part.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?")) return false;
        }
        return true;
    }

    private Manifest metadata(Path path) throws IOException {
        if (!present(path)) {
            Path directory = path.getParent();
            boolean partial = directory.getFileName().toString().startsWith("paper-")
                    || present(directory.resolve("editions")) || present(directory.resolve("manuscript"))
                    || present(directory.resolve("research/workflow"));
            add(directory, partial ? Issue.PARTIAL_PAPER : Issue.UNRECOGNIZED);
            return null;
        }
        byte[] contents = read(path, 8 * 1024 * 1024);
        try {
            // Only buildSha256 is optional. Older manifests explicitly store null for a source-only
            // PDF, so continue requiring that key as well as the fields validated below.
            Manifest m = JSON.readerFor(Manifest.class)
                    .without(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES).readValue(contents);
            if (m == null || m.schema != 1 || m.id == null || !m.id.matches("[A-Za-z0-9_-]{1,96}")
                    || m.title == null || m.title.isBlank() || m.versions == null) throw new IOException();
            int next = 1;
            for (Edition e : m.versions) {
                if (e == null || e.number != next++ || e.sourceSha256 == null || !e.sourceSha256.matches("[0-9a-f]{64}")
                        || e.pdfSha256 != null && !e.pdfSha256.matches("[0-9a-f]{64}")
                        || e.buildSha256 != null && (e.pdfSha256 == null
                        || !e.buildSha256.matches("[0-9a-f]{64}"))) throw new IOException();
                java.time.Instant.parse(e.created);
            }
            return m;
        } catch (IOException | RuntimeException bad) {
            add(path, Issue.BAD_METADATA);
            return null;
        }
    }

    private void git(Path git) throws IOException {
        if (!present(git)) {
            add(git, Issue.MISSING_GIT);
            return;
        }
        if (!attributes(git).isDirectory()) {
            add(git, Issue.LINKED_GIT);
            return;
        }
        checkWritable(git);
        for (String needed : List.of("HEAD", "index", "config", "objects")) {
            Path path = git.resolve(needed);
            try {
                var info = attributes(path);
                if (needed.equals("objects") ? !info.isDirectory() : !info.isRegularFile() || info.size() == 0) {
                    add(path, Issue.MISSING_GIT);
                } else if (needed.equals("config")) {
                    check(path, () -> inspectConfig(path));
                }
            } catch (NoSuchFileException missing) {
                add(path, Issue.MISSING_GIT);
            }
        }
        Path head = git.resolve("HEAD");
        if (present(head) && attributes(head).isRegularFile()
                && !"ref: refs/heads/master\n".equals(new String(read(head, 1024), StandardCharsets.UTF_8))) {
            add(head, Issue.GIT_CONFLICT);
        }
        Path branch = git.resolve("refs/heads/master");
        if (present(branch)) {
            check(branch, () -> {
                String id = new String(read(branch, 1024), StandardCharsets.US_ASCII).stripTrailing();
                if (!objectId(id)) add(branch, Issue.GIT_CONFLICT);
            });
        } else {
            Path packed = git.resolve("packed-refs");
            check(packed, () -> inspectPackedMaster(packed, branch));
        }
        for (String name : List.of("index.lock", "HEAD.lock", "refs/heads/master.lock", "packed-refs.lock",
                "config.lock", "MERGE_HEAD", "CHERRY_PICK_HEAD", "REVERT_HEAD",
                "rebase-apply", "rebase-merge", "sequencer", "objects/info/alternates", "commondir")) {
            if (present(git.resolve(name))) add(git.resolve(name), Issue.GIT_CONFLICT);
        }
    }

    private void inspectConfig(Path path) throws IOException {
        String text = new String(read(path, 256 * 1024), StandardCharsets.UTF_8).replaceFirst("^\uFEFF", "");
        var sections = EXTERNAL.matcher(text);
        var seen = new HashSet<Issue>();
        while (sections.find()) {
            Issue issue = sections.group(1).equalsIgnoreCase("remote") ? Issue.REMOTE_GIT : Issue.INCLUDED_GIT;
            if (seen.add(issue)) add(path, issue);
        }
    }

    // Check the expected branch name without following references or opening Git objects.
    private void inspectPackedMaster(Path packed, Path branch) throws IOException {
        if (!present(packed)) {
            add(branch, Issue.MISSING_GIT);
            return;
        }
        String entries = new String(read(packed, 4 * 1024 * 1024), StandardCharsets.US_ASCII);
        String suffix = " refs/heads/master";
        var ids = entries.lines().filter(line -> !line.startsWith("#") && line.endsWith(suffix))
                .map(line -> line.substring(0, line.length() - suffix.length())).limit(2).toList();
        if (ids.isEmpty()) add(branch, Issue.MISSING_GIT);
        else if (ids.size() != 1 || !objectId(ids.getFirst())) add(packed, Issue.GIT_CONFLICT);
    }

    private static boolean objectId(String value) {
        return value.matches("[0-9a-fA-F]{40}(?:[0-9a-fA-F]{24})?") && !value.matches("0+");
    }

    private void checkpoint(Path dir, Path file, Manifest m) throws IOException {
        if (!present(file)) {
            add(file, Issue.NO_CHECKPOINT);
            return;
        }
        byte[] contents = read(file, 16 * 1024 * 1024);
        try {
            var cp = JSON.readValue(contents, Checkpoint.class);
            if (cp == null || !m.id.equals(cp.id)) throw new IOException();
            if (cp.imported) {
                if (cp.origin != null || cp.run != null || m.versions.isEmpty()) throw new IOException();
                if (m.versions.getLast().pdfSha256 == null) {
                    // A reviewed legacy manuscript may have no PDF. Require the immutable first
                    // edition, its original bytes and the matching game ID, without launching Git.
                    if (m.versions.size() != 1) throw new IOException();
                    byte[] source = read(dir.resolve("editions/v001/main.tex"), 4 << 20);
                    String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(source)).toString();
                    String history = LegacyCopy.verify(dir.resolve("research/legacy"), m.title, text, null);
                    if (!Notebook.legacyId(history).equals(m.id)) throw new IOException();
                }
                if (linkedCards.containsKey(m.id)) add(file, Issue.UNLINKED);
                return;
            }
            if (cp.run == null || !m.id.equals(cp.run.id()) || cp.run.step() == 0
                    || cp.origin == null || cp.origin.id() == null || cp.origin.id().isBlank()) throw new IOException();
            if (cp.run.pending() != null) add(file, Issue.PENDING);
            if (checkLinks && !cp.origin.id().equals(linkedCards.get(m.id))) add(file, Issue.UNLINKED);
        } catch (IOException | RuntimeException invalid) {
            add(file, Issue.BAD_CHECKPOINT);
        }
    }

    private void checkEditions(Path dir, List<Edition> versions) {
        var registered = new HashSet<String>();
        Path editions = dir.resolve("editions");
        if (versions.size() > MAX_ENTRIES) {
            add(editions, Issue.TOO_LARGE);
            return;
        }
        Path current = dir.resolve("manuscript");
        for (Path folder : List.of(current, editions)) {
            check(folder, () -> { if (present(folder)) checkWritable(folder); });
        }
        for (Edition e : versions) {
            String name = String.format(Locale.ROOT, "v%03d", e.number);
            registered.add(name);
            Path saved = editions.resolve(name);
            int before = findings.size();
            boolean sourceIntact = compare(saved.resolve("main.tex"), e.sourceSha256, false);
            boolean pdfIntact = e.pdfSha256 != null && compare(saved.resolve("main.pdf"), e.pdfSha256, false);
            if (e.pdfSha256 == null) unexpected(saved.resolve("main.pdf"));
            if (e.buildSha256 == null) unexpected(saved.resolve("build.json"));
            else compare(saved.resolve("build.json"), e.buildSha256, false);
            if (before == findings.size()) intact++;
            if (e.number == versions.size()) {
                checkPair(saved, current, "main.tex", e.sourceSha256, sourceIntact);
                // A source-only save can leave an older preview in the working folder.
                if (e.pdfSha256 != null) checkPair(saved, current, "main.pdf", e.pdfSha256, pdfIntact);
            }
        }
        check(editions, () -> {
            if (present(editions)) for (Path child : children(editions)) {
                if (!registered.contains(child.getFileName().toString())) add(child, Issue.ORPHAN);
            }
        });

        if (versions.isEmpty()) {
            unexpected(current.resolve("main.tex"));
            unexpected(current.resolve("main.pdf"));
        }
    }

    private void checkPair(Path archive, Path current, String name, String expected, boolean archived) {
        Path workingFile = current.resolve(name);
        boolean working = compare(workingFile, expected, true);
        if (working) checkWritable(workingFile);
        if (archived && !working) add(archive.resolve(name), Issue.MATCHING_ARCHIVE);
        if (!archived && working) add(current.resolve(name), Issue.MATCHING_WORKING);
    }

    private void unexpected(Path file) {
        check(file, () -> {
            if (present(file)) add(file, Issue.ORPHAN);
        });
    }

    private boolean compare(Path file, String expected, boolean working) {
        int before = findings.size();
        check(file, () -> {
            try {
                if (!digest(file).equals(expected)) add(file, working ? Issue.WORKING_COPY : Issue.ALTERED_EDITION);
            } catch (NoSuchFileException missing) {
                add(file, working ? Issue.WORKING_COPY : Issue.MISSING_EDITION);
            }
        });
        return before == findings.size();
    }
}
