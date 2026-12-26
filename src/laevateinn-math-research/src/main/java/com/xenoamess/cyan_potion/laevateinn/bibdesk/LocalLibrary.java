package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Invalid;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibText.Work;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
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
            for (Work item : new BibText(content).parse()) works.put(item.key(), item);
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
                var keys = new HashMap<String, Work>();
                var editions = new HashMap<BibText.Signature, Work>();
                for (Work old : works.values()) {
                    keys.put(old.key().toLowerCase(Locale.ROOT), old);
                    editions.put(old.identity(), old);
                }
                var retained = new StringBuilder();
                for (Work work : batch) {
                    Work existing = keys.putIfAbsent(work.key().toLowerCase(Locale.ROOT), work);
                    if (existing != null && !work.equals(existing)) {
                        throw new Invalid("引用键 " + work.key() + " 与已有条目冲突。请核对差异或使用新键。");
                    }
                    Work same = editions.putIfAbsent(work.identity(), work);
                    if (same == null) works.put(work.key(), work);
                    else if (!same.key().equals(work.key()) && retained.length() < 800) {
                        retained.append("\n").append(work.key()).append(" 未另存，沿用 \\cite{").append(same.key()).append('}');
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
