package com.xenoamess.cyan_potion.laevateinn.sources;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.Loader;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Private pointers to player-selected PDFs. No copy, upload, citation verdict or directory discovery. */
public final class SourceDesk {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .build();
    private static final List<String> KEYS = List.of("操作", "编号", "题名", "来源", "版本", "用途", "页码", "PDF", "确认码");
    private static final Pattern PAGES = Pattern.compile("([1-9][0-9]{0,2})(?:-([1-9][0-9]{0,2}))?");
    private static final int LIMIT = 1024 * 1024;

    private SourceDesk() { }

    private record Source(String title, String origin, String version, String purpose, String pages, String path,
                          int count, String sha256, String identity) { }
    private record Archive(String scope, String checksum, Map<String, Source> items) { }

    /** Check only previously registered files for this saved edition. No path or free text leaves the profile. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Path file = index(notebook, paperId, edition, profile);
        var sources = read(file);
        if (sources.isEmpty()) return "第 " + edition + " 版还没有资料。请在本机登记一份前作 PDF 和页码。";
        StringBuilder text = new StringBuilder("资料档案 · 第 ").append(edition).append(" 版\n");
        for (var item : sources.entrySet()) {
            Source source = item.getValue();
            text.append(item.getKey()).append(" · PDF 第 ").append(source.pages).append(" 页，共 ")
                    .append(source.count).append(" 页 · 登记摘要 ").append(source.sha256, 0, 12)
                    .append("\n").append(status(source)).append("\n");
        }
        return text.append("点「登记资料」查看题名、出处和版本。文件一致只表示字节相同。").toString();
    }

    /** Native editor only. The guide includes prior metadata for lookup, never a preselected file path. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var items = read(latest(notebook, paperId, edition, profile));
        StringBuilder form = new StringBuilder("""
                # 每次登记一份本机 PDF。确认后，查看档案会只读检查已登记文件。
                # 编号如 S1。来源填公开标识或出处。页码按 PDF 页序，如 5 或 5-8。
                # PDF 填本机绝对路径。更新时只填编号和改动字段，按提示填确认码。
                # 移除时只填操作和编号，再按提示确认。不会删除 PDF。
                操作=登记
                编号=
                题名=
                来源=
                版本=
                用途=
                页码=
                PDF=
                确认码=
                """);
        items.forEach((id, item) -> form.append("\n# ").append(id).append(" · ").append(item.title)
                .append(" · ").append(item.origin).append(" · ").append(item.version).append(" · ").append(item.purpose)
                .append(" · 第 ").append(item.pages).append(" 页\n# SHA-256 ").append(item.sha256).append('\n'));
        return form.toString();
    }

    /** Register one source. Rebinding and removal require a short confirmation bound to the exact old and new data. */
    public static synchronized String save(Notebook notebook, String paperId, int edition, Path gameHome,
                                           Path profile, String form) throws IOException {
        Path file = latest(notebook, paperId, edition, profile);
        var fields = parse(form);
        String id = fields.get("编号");
        var items = read(file);
        Source old = items.get(id);
        boolean remove = "移除".equals(fields.get("操作"));
        if (remove && old == null) return "当前版本没有这个编号，未移除资料。";
        Source next = remove ? null : inspect(fields, old);
        if (!remove && next.equals(old)) return "登记内容未变化。";
        String reason = remove ? "只移除本版本的登记" : "新增资料";
        if (old != null) {
            if (!remove) {
                reason = old.path.equals(next.path) ? "原位置" : "位置已变";
                reason += !old.sha256.equals(next.sha256) ? "，PDF 内容已变，请重新核对页码"
                        : !old.identity.equals(next.identity) ? "，文件记录已变，内容一致" : "，内容一致";
            }
            String token = hash(JSON.writeValueAsBytes(java.util.Arrays.asList(file.getFileName().toString(),
                    id, old, next))).substring(0, 12);
            if (!token.equals(fields.get("确认码"))) {
                return reason + "。原登记仍保留。确认时用相同的输入，另填\n确认码=" + token;
            }
        } else if (fields.containsKey("确认码")) {
            return "原登记已不存在，请重新核对编号。";
        }
        var changed = new TreeMap<>(items);
        if (remove) changed.remove(id);
        else changed.put(id, next);
        if (!file.equals(latest(notebook, paperId, edition, profile))) throw new IOException("稿件已变化，请重新打开。");
        write(file, items, changed);
        return remove ? "已移除 " + id + " 的登记。没有删除或读取 PDF。"
                : "已登记 " + id + " · " + reason + "\n第 " + next.pages + " 页，共 " + next.count
                + " 页\nSHA-256 " + next.sha256 + "\n原件留在本机。";
    }

    private static Map<String, String> parse(String form) throws IOException {
        if (form == null || form.length() > LIMIT) throw new IOException("请核对资料表单大小。");
        Map<String, String> fields = new HashMap<>();
        for (String row : form.lines().toList()) {
            String line = row.strip();
            if (line.isBlank() || line.startsWith("#")) continue;
            int split = line.indexOf('=');
            if (split < 1) throw new IOException("请按字段名和等号填写资料。");
            String name = line.substring(0, split).strip();
            String value = line.substring(split + 1).strip();
            if (!KEYS.contains(name) || fields.putIfAbsent(name, value) != null
                    || value.length() > (name.equals("PDF") ? 2048 : 180)
                    || value.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029)) {
                throw new IOException("请检查字段名称、重复字段及填写长度。");
            }
        }
        fields.values().removeIf(String::isEmpty);
        if (!fields.getOrDefault("编号", "").matches("[A-Za-z][A-Za-z0-9_-]{0,15}")) {
            throw new IOException("编号请用英文字母开头，最多 16 个字母、数字、短横线或下划线。");
        }
        if (!List.of("登记", "移除").contains(fields.getOrDefault("操作", ""))) {
            throw new IOException("操作请填登记或移除。");
        }
        return fields;
    }

    private static Source inspect(Map<String, String> fields, Source old) throws IOException {
        String title = fields.getOrDefault("题名", old == null ? "" : old.title);
        String origin = fields.getOrDefault("来源", old == null ? "" : old.origin);
        String version = fields.getOrDefault("版本", old == null ? "" : old.version);
        String purpose = fields.getOrDefault("用途", old == null ? "" : old.purpose);
        String pages = fields.getOrDefault("页码", old == null ? "" : old.pages);
        String path = fields.getOrDefault("PDF", old == null ? "" : old.path);
        if (origin.matches("(?i)(?:file:.*|[a-z]:[\\\\/].*|[\\\\/].*|https?://.*[?@].*)")) {
            throw new IOException("来源请填公开标识或出处，不要填文件路径或带访问参数的链接。");
        }
        if (title.isBlank() || origin.isBlank() || version.isBlank() || path.isBlank()) {
            throw new IOException("首次登记请填写题名、公开来源、版本、页码和本机 PDF 路径。");
        }
        var range = PAGES.matcher(pages);
        if (!range.matches()) throw new IOException("页码请用正整数或连续范围，如 5-8。");
        int start = Integer.parseInt(range.group(1));
        int end = range.group(2) == null ? start : Integer.parseInt(range.group(2));
        Source selected;
        try {
            Path pdf = local(path);
            String stamp = identity(pdf);
            byte[] content = PaperPdf.readValidated(pdf);
            try (var document = Loader.loadPDF(content)) {
                selected = new Source(title, origin, version, purpose, pages, pdf.toString(), document.getNumberOfPages(),
                        hash(content), stamp);
            }
            if (!stamp.equals(identity(pdf))) throw new IOException();
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("请指定可读、未加密的本机 PDF。限 32 MiB 和 300 页，不支持网络路径或链接。");
        }
        if (start > end || end > selected.count) throw new IOException("页码顺序或范围有误。共 " + selected.count + " 页。");
        return selected;
    }

    private static String status(Source source) {
        try {
            Path pdf = local(source.path);
            String before = identity(pdf);
            byte[] bytes;
            try (var in = Files.newInputStream(pdf, NOFOLLOW_LINKS)) {
                bytes = in.readNBytes(32 * 1024 * 1024 + 1);
            }
            if (!before.equals(identity(pdf))) return "读取时文件变化，请再次查看。";
            if (!hash(bytes).equals(source.sha256)) return "内容已变，原页码待核。请确认文件是否已替换。";
            return before.equals(source.identity) ? "内容一致。" : "文件记录已变，内容一致。请核对是否已替换。";
        } catch (IOException | RuntimeException unavailable) {
            return "原位置不可读或已移动。请核对后按原编号重新登记。";
        }
    }

    private static Path local(String value) throws IOException {
        if (value.startsWith("\"") && value.endsWith("\"") && value.length() > 1) {
            value = value.substring(1, value.length() - 1);
        }
        if (value.replace('\\', '/').startsWith("//") || !value.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new IOException();
        }
        Path path = Path.of(value);
        if (!path.isAbsolute() || !path.equals(path.normalize())) throw new IOException();
        Path cursor = path.getRoot();
        for (Path part : path) {
            cursor = cursor.resolve(part);
            var attrs = Files.readAttributes(cursor, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (attrs.isSymbolicLink() || attrs.isOther()) throw new IOException();
        }
        if (!path.toRealPath().equals(path)) throw new IOException();
        return path;
    }

    private static String identity(Path pdf) throws IOException {
        var info = Files.readAttributes(pdf, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!info.isRegularFile() || info.size() > 32 * 1024 * 1024) throw new IOException();
        return hash((info.fileKey() + "|" + info.creationTime() + "|" + info.lastModifiedTime()
                + "|" + info.size()).getBytes(UTF_8));
    }

    private static String hash(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static Path latest(Notebook notebook, String paperId, int edition, Path profile) throws IOException {
        Path file = index(notebook, paperId, edition, profile);
        if (notebook.store().open(paperId).versions().size() != edition) {
            throw new IOException("历史版本只供查阅。请在最新版登记资料。");
        }
        return file;
    }

    private static Path index(Notebook notebook, String paperId, int edition, Path profile) throws IOException {
        try {
            String manuscript = notebook.store().readVersion(paperId, edition);
            String scope = hash((paperId + "\n" + edition + "\n" + manuscript).getBytes(UTF_8));
            return profile.toAbsolutePath().normalize().resolve("sources").resolve(scope + ".json");
        } catch (IOException | InvalidPathException invalid) {
            throw new IOException("请先选择已保存且原稿完整的论文版本。");
        }
    }

    private static Map<String, Source> read(Path file) throws IOException {
        try {
            Path dir = file.getParent();
            if (Files.notExists(dir, NOFOLLOW_LINKS)) return Map.of();
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || !dir.equals(dir.toRealPath())) throw new IOException();
            if (Files.notExists(file, NOFOLLOW_LINKS)) return Map.of();
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.equals(file.toRealPath())) throw new IOException();
            byte[] bytes;
            try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                bytes = in.readNBytes(LIMIT + 1);
            }
            if (bytes.length > LIMIT) throw new IOException();
            Archive saved = JSON.readValue(bytes, Archive.class);
            if (!saved.scope.equals(file.getFileName().toString())
                    || !saved.checksum.equals(hash(JSON.writeValueAsBytes(saved.items)))) throw new IOException();
            for (var entry : saved.items.entrySet()) {
                if (!entry.getKey().matches("[A-Za-z][A-Za-z0-9_-]{0,15}") || entry.getValue() == null
                        || !PAGES.matcher(entry.getValue().pages).matches()
                        || !entry.getValue().sha256.matches("[0-9a-f]{64}")) throw new IOException();
            }
            return new TreeMap<>(saved.items);
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("本机资料索引不可用，请检查或恢复该版本的档案。");
        }
    }

    private static void write(Path file, Map<String, Source> prior, Map<String, Source> items) throws IOException {
        Path dir = file.getParent();
        try {
            String checksum = hash(JSON.writeValueAsBytes(items));
            byte[] bytes = JSON.writeValueAsBytes(new Archive(file.getFileName().toString(), checksum, items));
            if (bytes.length > LIMIT) throw new IOException();
            if (!dir.getParent().toRealPath().equals(dir.getParent())) throw new IOException();
            Files.createDirectories(dir);
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || !dir.toRealPath().equals(dir)) throw new IOException();
            try (var channel = FileChannel.open(dir.resolve("index.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var lock = channel.tryLock()) {
                if (lock == null || !read(file).equals(prior)) throw new IOException();
                Path temp = Files.createTempFile(dir, "source-", ".tmp");
                try {
                    Files.write(temp, bytes, WRITE, NOFOLLOW_LINKS);
                    Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
        } catch (IOException | RuntimeException conflict) {
            throw new IOException("未保存资料，请重新打开并核对本机档案和目录权限。");
        }
    }
}
