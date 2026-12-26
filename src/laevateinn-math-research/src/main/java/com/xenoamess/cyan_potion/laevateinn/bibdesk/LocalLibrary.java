package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Invalid;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Located;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Work;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Append-only personal library. All changes in a paste succeed together or leave the old library intact. */
final class LocalLibrary {
    private static final int LIMIT = 8 * 1024 * 1024;
    private static final Object WRITER = new Object();
    private final Path folder;
    private final Path file;

    LocalLibrary(Path profile) {
        folder = profile.toAbsolutePath().normalize().resolve("bibdesk");
        file = folder.resolve("library.bib");
    }

    private void checkFolder() throws IOException {
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS) || !folder.toRealPath().equals(folder)) {
            throw new IOException("无法确认本机文献库目录。");
        }
    }

    LinkedHashMap<String, Work> read() throws IOException {
        var works = new LinkedHashMap<String, Work>();
        if (Files.notExists(folder, NOFOLLOW_LINKS)) return works;
        checkFolder();
        if (Files.notExists(file, NOFOLLOW_LINKS)) return works;
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.toRealPath().equals(file)) {
            throw new IOException("文献库需要普通文件。");
        }
        try (var stream = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] raw = stream.readNBytes(LIMIT + 1);
            if (raw.length > LIMIT) throw new IOException("文献库超过 8 MiB。");
            String content = UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            // Windows backup tools may have changed the encoding marker and line endings.
            // Queries must not rewrite that file. Keep the canonical comparison for every field.
            if (content.startsWith("\ufeff")) content = content.substring(1);
            content = content.replace("\r\n", "\n");
            var keys = new HashSet<String>();
            var editions = new HashSet<BibText.Signature>();
            for (Work item : new BibText(content).parse()) {
                if (!keys.add(item.key().toLowerCase(Locale.ROOT)) || !editions.add(item.identity())) {
                    throw new IOException("文献库存在冲突的引用键或重复收录的版本，请核对备份。");
                }
                works.put(item.key(), item);
            }
            if (works.isEmpty() || !text(works).equals(content)) throw new IOException("文献库已损坏或被外部改写。");
        } catch (Invalid error) {
            throw new IOException("现有文献库无法解析，未改动旧档。");
        }
        return works;
    }

    private static String text(LinkedHashMap<String, Work> works) {
        var text = new StringBuilder();
        works.values().forEach(work -> text.append(work.bib()).append("\n\n"));
        return text.toString();
    }

    String add(List<Work> batch) throws IOException {
        return addBatch(batch.stream().map(item -> new Located(item, -1)).toList());
    }

    String addBatch(List<Located> batch) throws IOException {
        if (batch.isEmpty()) throw new Invalid("请粘贴至少一条 BibTeX 文献。");
        synchronized (WRITER) {
            Files.createDirectories(folder.getParent());
            if (!folder.getParent().toRealPath().equals(folder.getParent())) throw new IOException("档案目录异常。");
            if (Files.notExists(folder, NOFOLLOW_LINKS)) Files.createDirectory(folder);
            checkFolder();
            try (var channel = FileChannel.open(folder.resolve("library.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var lock = channel.lock()) {
                if (!lock.isValid()) throw new IOException("无法独占文献库。");
                var works = read();
                int previous = works.size();
                rejectConflicts(works.values(), batch);
                var editions = new HashMap<BibText.Signature, Work>();
                var similar = new HashMap<String, Located>();
                for (Work old : works.values()) {
                    editions.put(old.identity(), old);
                    if (old.fields().containsKey("doi")) similar.putIfAbsent(doiHint(old), new Located(old, 0));
                }
                var retained = new StringBuilder();
                for (Located entry : batch) {
                    Work work = entry.work();
                    Work same = editions.putIfAbsent(work.identity(), work);
                    if (same == null) {
                        works.put(work.key(), work);
                        if (!work.fields().containsKey("doi")) continue;
                        Located near = similar.putIfAbsent(doiHint(work), entry);
                        if (near != null && retained.length() < 800) {
                            retained.append("\n").append(work.key()).append(location(entry)).append(" 与 ")
                                    .append(near.work().key()).append(location(near))
                                    .append(" 的 DOI 近似，已分别保留。请检查全半角、末尾标点及版本。");
                        }
                    } else if (!same.key().equals(work.key()) && retained.length() < 800) {
                        retained.append("\n").append(work.key()).append(location(entry))
                                .append(" 未另存，沿用 \\cite{").append(same.key()).append('}');
                        if (!same.type().equals(work.type()) || !same.fields().equals(work.fields())) {
                            retained.append("。相同 DOI 的书目信息有差异，请核对原条目。");
                        }
                    }
                }
                int added = works.size() - previous;
                if (added > 0) write(works);
                return "文献库  ·  新增 " + added + " 条，重复 " + (batch.size() - added) + " 条，现有 "
                        + works.size() + " 条。重复项保留先收录的资料，请核对版本。" + retained
                        + "\n可输入 查看=引用键 阅读条目。未改动论文或核验原文。";
            }
        }
    }

    // This is only a warning index. Punctuation may be part of a DOI; never use this value to merge.
    private static String doiHint(Work work) {
        String doi = Normalizer.normalize(work.fields().get("doi"), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        int end = doi.length();
        while (end > 0 && ".,;:。".indexOf(doi.charAt(end - 1)) >= 0) end--;
        return doi.substring(0, end);
    }

    private static String location(Located entry) {
        if (entry.doiLine() > 0) return "（DOI 第 " + entry.doiLine() + " 行）";
        if (entry.line() > 0) return "（第 " + entry.line() + " 行）";
        return entry.line() == 0 ? "（已有条目）" : "";
    }

    private static void rejectConflicts(Iterable<Work> existing, List<Located> batch) {
        var groups = new LinkedHashMap<String, List<Located>>();
        for (Located entry : batch) {
            String key = entry.work().key().toLowerCase(Locale.ROOT);
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry);
        }
        for (Work work : existing) {
            var group = groups.get(work.key().toLowerCase(Locale.ROOT));
            if (group != null) group.addFirst(new Located(work, 0));
        }
        int conflicts = 0;
        var details = new StringBuilder();
        for (var group : groups.values()) {
            Work first = group.getFirst().work();
            if (group.size() == 1 || group.stream().allMatch(entry -> first.equals(entry.work()))) continue;
            if (++conflicts > 10) continue;
            details.append("\n第 ").append(conflicts).append(" 组");
            int listed = 0;
            for (Located entry : group) {
                if (listed == 6) break;
                if (listed > 0 && group.size() > 6 && first.equals(entry.work())) continue;
                details.append("  ").append(entry.work().key());
                if (entry.line() == 0) details.append("（已有条目）");
                else if (entry.line() > 0) details.append("（第 ").append(entry.line()).append(" 行）");
                listed++;
            }
            if (group.size() > 6) details.append(" 等共 ").append(group.size()).append(" 条");
        }
        if (conflicts > 0) {
            throw new Invalid("引用键冲突共 " + conflicts + " 组，本批未导入。请核对键的大小写和书目内容。"
                    + (conflicts > 10 ? "仅列前 10 组。" : "") + details);
        }
    }

    private void write(LinkedHashMap<String, Work> works) throws IOException {
        String content = text(works);
        byte[] bytes = content.getBytes(UTF_8);
        if (works.size() > 10_000 || bytes.length > LIMIT) throw new Invalid("文献库已超过 10000 条或 8 MiB。");
        if (!new BibText(content).parse().equals(List.copyOf(works.values()))) {
            throw new Invalid("字段无法完整保存，请检查转义及括号。");
        }
        Path next = Files.createTempFile(folder, "library-", ".tmp");
        try {
            Files.write(next, bytes, NOFOLLOW_LINKS, WRITE);
            Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(next);
        }
    }
}
