package com.xenoamess.cyan_potion.laevateinn.recovery;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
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

import static com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles.*;

/**
 * Read-only inventory for an idle collection. Run on a worker, without an active writer.
 * Names in findings are for local display only, never paths to open or upload.
 */
public final class CollectionRecovery {
    /** A fixed diagnosis with a suggested manual action. */
    public enum Issue {
        UNAVAILABLE("集合不可访问，请核对位置与权限，保留旧索引"),
        UNRECOGNIZED("没有论文清单，待识别，请核对目录来源"),
        PARTIAL_CREATE("开题临时目录，请核对是否已有正式副本"),
        BAD_METADATA("论文清单损坏或格式不受支持，请比对备份"),
        DUPLICATE("有多个副本共用论文编号，请先选定工作副本"),
        MISSING_GIT("缺少独立本地 Git 或必要文件，请先找回历史"),
        GIT_CONFLICT("Git 分支、锁或操作状态异常，请先核对本地历史"),
        NO_CHECKPOINT("缺少开题记录，请核对关联题卡或导入记录"),
        BAD_CHECKPOINT("研究进度损坏或编号不符，勿直接重置"),
        PENDING("上次请求的结果未确定，请先核对回执，勿重复派发"),
        UNLINKED("题卡与本篇关联不一致，请核对原来的论文集合"),
        MISSING_PAPER("已开题的题卡在当前集合中找不到论文，请核对原目录"),
        MISSING_EDITION("存档文件缺失，请从备份或历史中查找"),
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
            if (findings.isEmpty()) text.append("\n本次检查未发现异常。");
            for (Finding f : findings) text.append('\n').append(f.location()).append(" · ").append(f.issue().advice());
            return text.toString();
        }
    }

    private record Manifest(int schema, @JsonProperty("paper_id") String id, String title, List<Edition> versions) {}
    private record Edition(int number, String created, String sourceSha256, String pdfSha256) {}
    private record Checkpoint(String id, boolean imported, Card origin, ResearchRun run) {}

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();
    private static final int MAX_ENTRIES = 4096;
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
            for (Path entry : children(root)) {
                check(entry, () -> {
                    if (attributes(entry).isDirectory()) inspectDirectory(entry);
                    else if (entry.getFileName().toString().startsWith("paper-")) add(entry, Issue.UNRECOGNIZED);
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

    private void inspectDirectory(Path dir) {
        if (dir.getFileName().toString().startsWith(".creating-")) {
            add(dir, Issue.PARTIAL_CREATE);
            return;
        }
        Path meta = dir.resolve("paper.json");
        check(meta, () -> {
            var manifest = metadata(meta);
            if (manifest == null) return;
            recognized++;
            byId.computeIfAbsent(manifest.id, ignored -> new ArrayList<>()).add(dir);
            Path git = dir.resolve(".git");
            check(git, () -> git(git));
            Path state = dir.resolve("research/workflow/state.json");
            check(state, () -> checkpoint(state, manifest));
            checkEditions(dir, manifest.versions);

            Path temp = dir.resolve(".local");
            check(temp, () -> {
                if (present(temp)) for (var child : children(temp)) {
                    String name = child.getFileName().toString();
                    if (name.startsWith("edition-") || name.startsWith("save-")) add(child, Issue.STAGED);
                }
            });
        });
    }

    private Manifest metadata(Path path) throws IOException {
        if (!present(path)) {
            add(path.getParent(), Issue.UNRECOGNIZED);
            return null;
        }
        byte[] contents = read(path, 8 * 1024 * 1024);
        try {
            var m = JSON.readValue(contents, Manifest.class);
            if (m == null || m.schema != 1 || m.id == null || !m.id.matches("[A-Za-z0-9_-]{1,96}")
                    || m.title == null || m.title.isBlank() || m.versions == null) throw new IOException();
            int next = 1;
            for (Edition e : m.versions) {
                if (e == null || e.number != next++ || e.sourceSha256 == null || !e.sourceSha256.matches("[0-9a-f]{64}")
                        || e.pdfSha256 != null && !e.pdfSha256.matches("[0-9a-f]{64}")) throw new IOException();
                java.time.Instant.parse(e.created);
            }
            return m;
        } catch (IOException | RuntimeException bad) {
            add(path, Issue.BAD_METADATA);
            return null;
        }
    }

    private void git(Path git) throws IOException {
        if (!present(git) || !attributes(git).isDirectory()) {
            add(git, Issue.MISSING_GIT);
            return;
        }
        for (String needed : List.of("HEAD", "index", "config", "objects")) {
            Path path = git.resolve(needed);
            try {
                var info = attributes(path);
                if (needed.equals("objects") ? !info.isDirectory() : !info.isRegularFile() || info.size() == 0) {
                    add(path, Issue.MISSING_GIT);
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
        if (!present(branch) && !present(git.resolve("packed-refs"))) add(branch, Issue.MISSING_GIT);
        for (String name : List.of("index.lock", "MERGE_HEAD", "CHERRY_PICK_HEAD", "REVERT_HEAD",
                "rebase-apply", "rebase-merge", "sequencer", "objects/info/alternates", "commondir")) {
            if (present(git.resolve(name))) add(git.resolve(name), Issue.GIT_CONFLICT);
        }
    }

    private void checkpoint(Path file, Manifest m) throws IOException {
        if (!present(file)) {
            add(file, Issue.NO_CHECKPOINT);
            return;
        }
        byte[] contents = read(file, 16 * 1024 * 1024);
        try {
            var cp = JSON.readValue(contents, Checkpoint.class);
            if (cp == null || !m.id.equals(cp.id)) throw new IOException();
            if (cp.imported) {
                if (cp.origin != null || cp.run != null || m.versions.isEmpty() || m.versions.getLast().pdfSha256 == null) {
                    throw new IOException();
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
        for (Edition e : versions) {
            String name = String.format(Locale.ROOT, "v%03d", e.number);
            registered.add(name);
            Path saved = editions.resolve(name);
            int before = findings.size();
            compare(saved.resolve("main.tex"), e.sourceSha256, false);
            if (e.pdfSha256 != null) compare(saved.resolve("main.pdf"), e.pdfSha256, false);
            else unexpected(saved.resolve("main.pdf"));
            if (before == findings.size()) intact++;
        }
        check(editions, () -> {
            if (present(editions)) for (Path child : children(editions)) {
                if (!registered.contains(child.getFileName().toString())) add(child, Issue.ORPHAN);
            }
        });

        Path current = dir.resolve("manuscript");
        if (versions.isEmpty()) {
            unexpected(current.resolve("main.tex"));
            unexpected(current.resolve("main.pdf"));
        } else {
            Edition latest = versions.getLast();
            compare(current.resolve("main.tex"), latest.sourceSha256, true);
            // Saving a source-only draft does not remove an older preview from the working folder.
            if (latest.pdfSha256 != null) compare(current.resolve("main.pdf"), latest.pdfSha256, true);
        }
    }

    private void unexpected(Path file) {
        check(file, () -> {
            if (present(file)) add(file, Issue.ORPHAN);
        });
    }

    private void compare(Path file, String expected, boolean working) {
        check(file, () -> {
            try {
                if (!digest(file).equals(expected)) add(file, working ? Issue.WORKING_COPY : Issue.ALTERED_EDITION);
            } catch (NoSuchFileException missing) {
                add(file, working ? Issue.WORKING_COPY : Issue.MISSING_EDITION);
            }
        });
    }
}
