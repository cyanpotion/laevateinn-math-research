package com.xenoamess.cyan_potion.laevateinn.submission;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Author-prepared drafts only. Any editorial text must be explicitly supplied in the native form. */
public final class SubmissionPackage {
    private static final List<String> SECTIONS = List.of("投稿附信", "英文亮点", "作者声明");
    private static final List<String> HEADERS = List.of("新目录", "主稿", "主稿去向", "匿名已核对", "必交");
    private static final Pattern ATTACHMENT = Pattern.compile("(?i).+\\.(?:zip|tex|pdf|txt|docx|bib|png|jpg|jpeg)");
    private static final Pattern SHORT_AUTHOR = Pattern.compile(
            "(?i)\\\\shortauthors?\\b\\s*+}?\\s*+\\{(?!\\s*+(?:anonymous|匿名)?\\s*+})");
    private static final Pattern PDF_INFO = Pattern.compile("(?i)\\bpdfinfo\\s*+=\\s*+\\{");
    private static final Pattern INFO_AUTHOR = Pattern.compile(
            "(?i)\\bauthor\\s*+=\\s*+(?!\\{\\s*+(?:anonymous|匿名)?\\s*+})");
    private static final String CREATOR_VALUE = "creator\\s*+=\\s*+(?:\\{([^{}]*+)|([^,{}\\]]++))";
    private static final Pattern PDF_CREATOR = Pattern.compile("(?i)\\bpdf" + CREATOR_VALUE);
    private static final Pattern INFO_CREATOR = Pattern.compile("(?i)\\b" + CREATOR_VALUE);
    private static final Set<String> CREATOR_SOFTWARE = Set.of("Microsoft Word", "Microsoft Office Word",
            "Adobe Acrobat", "Adobe Acrobat Pro", "LibreOffice Writer", "OpenOffice Writer");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?iu)-----BEGIN [A-Z ]*PRIVATE KEY|\\b(?:sk-|ghp_|github_pat_|bearer\\h+)\\S{8,}"
            + "|\\b(?:token|secret|cookie|authorization|password|api[_-]?key)[\"']?\\h*[:=]"
            + "|\\b[a-z]:[/\\\\]|file:/|\\\\\\\\|(?:^|\\s)(?:~/|/(?:users|home|root|var|tmp|mnt)/)"
            + "|[\\p{Cf}\\p{Cs}\\p{Cc}&&[^\\n\\t]]");

    public static final class Notice extends IOException {
        private static final long serialVersionUID = 1L;
        private Notice(String reason) { super(reason); }
    }

    private static void check(boolean condition, String message) throws Notice {
        if (!condition) throw new Notice(message);
    }

    public static String template(boolean imported, boolean pdf) {
        return template(imported, pdf, "");
    }

    public static String template(boolean imported, boolean pdf, String letter) {
        // Never let pasted text turn into additional fields or another attachment.
        boolean include = !letter.isBlank() && letter.lines().map(String::strip).noneMatch(
                line -> line.startsWith("#") || line.startsWith("[") && line.endsWith("]"));
        return """
                # 草稿分包。请填已有本机目录下的新目录绝对路径，避开论文库和玩家档案。
                新目录=
                # 选源码和PDF、仅PDF或仅源码。仅使用指定存档原件，不改署名，不读取私信。
                主稿=%s
                # 选编辑专用或匿名审稿。选匿名前请逐件检查正文、图像、元数据及隐含署名，核对后填是。
                主稿去向=编辑专用
                匿名已核对=否
                # 请按期刊要求删减必交项。保留下方三行标题，选填项留空则不导出。
                必交=投稿附信、英文亮点、作者声明
                # 在各标题下粘贴英文正文，仅供编辑。请勿粘贴首行绑定、核验记录、中文指南或凭据。
                %s
                [投稿附信]
                %s
                [英文亮点]

                [作者声明]
                """.formatted(imported ? "仅PDF" : pdf ? "源码和PDF" : "仅源码",
                include ? "# 已复制本版附信草稿。请核对期刊、称呼和署名，此处修改不会覆盖原信。"
                        : "# 未带入附信。需要时请在下方填写已核对的英文正文。", include ? letter.strip() : "");
    }

    private static Map<String, String> fields(String text, boolean editTarget) throws Notice {
        check(text != null, "请保留分包表单。");
        Map<String, String> fields = new LinkedHashMap<>();
        StringBuilder body = new StringBuilder();
        int section = 0;
        for (var lines = text.lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            String clean = line.strip();
            if (section < SECTIONS.size() && clean.equals("[" + SECTIONS.get(section) + "]")) {
                if (section > 0) fields.put(SECTIONS.get(section - 1), body.toString().strip());
                section++;
                body.setLength(0);
            } else if (section == 0) {
                if (clean.isEmpty() || clean.startsWith("#")) continue;
                String[] pair = clean.split("=", 2);
                check(pair.length == 2 && (HEADERS.contains(pair[0].strip())
                        || editTarget && Set.of("期刊", "稿型").contains(pair[0].strip()))
                        && fields.put(pair[0].strip(), pair[1].strip()) == null, "请保留各字段名，每项只填一次。");
            } else {
                check(!clean.startsWith("#") && !(clean.startsWith("[") && clean.endsWith("]")),
                        "请核对三段标题的顺序，去掉附信绑定行、模板和内部说明。");
                body.append(line).append('\n');
            }
        }
        check(section == 3 && fields.keySet().containsAll(HEADERS), "请保留五个字段及三段标题。");
        fields.put(SECTIONS.getLast(), body.toString().strip());
        if (!fields.get("必交").isEmpty()) {
            for (String key : fields.get("必交").split("[、,，]", -1)) {
                check(SECTIONS.contains(key.strip()), "必交项从投稿附信、英文亮点和作者声明中选择。");
                check(!fields.get(key.strip()).isBlank(), "请补齐必交的" + key.strip() + "。");
            }
        }
        return fields;
    }

    private record Item(String name, byte[] bytes) {
        String label() { return name + "  " + bytes.length + " 字节\n" + hash(bytes); }
    }

    private record Pack(String name, List<Item> items) {
        String digest() throws IOException {
            var sha = sha256();
            write(new DigestOutputStream(OutputStream.nullOutputStream(), sha));
            return HexFormat.of().formatHex(sha.digest());
        }

        void write(OutputStream destination) throws IOException {
            try (var out = new ZipOutputStream(destination, UTF_8)) {
                for (var item : items) {
                    var entry = new ZipEntry(item.name);
                    entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
                    entry.setMethod(ZipEntry.STORED);
                    entry.setSize(item.bytes.length);
                    var crc = new CRC32();
                    crc.update(item.bytes);
                    entry.setCrc(crc.getValue());
                    out.putNextEntry(entry);
                    out.write(item.bytes);
                    out.closeEntry();
                }
            }
        }
    }

    private final Path target;
    private final Object parentKey;
    private final List<Pack> packs;
    private final Map<String, String> expected;
    private final String checklist;
    private final String confirmation;

    private SubmissionPackage(Path target, Object parentKey, List<Pack> packs, Map<String, String> expected,
                              String checklist, String confirmation) {
        this.target = target;
        this.parentKey = parentKey;
        this.packs = packs;
        this.expected = expected;
        this.checklist = checklist;
        this.confirmation = confirmation;
    }

    /** No paths or private author text belong in game reports. Show this only in the native editor. */
    public String confirmation() { return confirmation; }

    public static SubmissionPackage preview(Notebook book, Path profile, String id, int edition,
                                            String journal, String type, String text) throws IOException {
        return preview(book, profile, id, edition, Map.of("期刊", journal, "稿型", type), text);
    }

    /** The standalone desktop form includes the editable recipient and article type. */
    public static SubmissionPackage preview(Notebook book, Path profile, String id, int edition, String text)
            throws IOException {
        return preview(book, profile, id, edition, Map.of(), text);
    }

    private static SubmissionPackage preview(Notebook book, Path profile, String id, int edition,
                                             Map<String, String> fixed, String text) throws IOException {
        try {
            var f = fields(text, fixed.isEmpty());
            f.putAll(fixed);
            return prepare(book, profile, id, edition, f);
        } catch (OutOfMemoryError | StackOverflowError unavailable) {
            throw new Notice("材料结构过深或可用内存不足，无法完整核对分包。");
        }
    }

    private static SubmissionPackage prepare(Notebook book, Path profile, String id, int edition,
                                             Map<String, String> f) throws IOException {
        String journal = f.getOrDefault("期刊", "");
        String type = f.getOrDefault("稿型", "");
        check(!journal.isBlank(), "请填写目标期刊。");
        check(!type.isBlank(), "请填写稿型。");
        check(journal.codePoints().noneMatch(Character::isISOControl)
                && type.codePoints().noneMatch(Character::isISOControl), "请去掉期刊和稿型中的控制字符。");
        Path target = local(f.get("新目录"), profile, book.collection());
        Object key = destination(target);
        var selection = switch (f.get("主稿")) {
            case "源码和PDF" -> Set.of(Material.SOURCE, Material.PDF);
            case "仅PDF" -> Set.of(Material.PDF);
            case "仅源码" -> Set.of(Material.SOURCE);
            default -> throw new Notice("主稿请选择源码和PDF、仅PDF或仅源码。");
        };
        check(book.kind(id) != Notebook.Kind.IMPORTED || !selection.contains(Material.SOURCE), "导入稿只能选择仅PDF。");
        boolean blind = f.get("主稿去向").equals("匿名审稿");
        check(blind || f.get("主稿去向").equals("编辑专用"), "主稿去向请选编辑专用或匿名审稿。");
        check(!blind || f.get("匿名已核对").equals("是"), "请逐件核对匿名性，再确认匿名已核对。");
        var original = ReproductionBundle.preview(book.store(), id, edition, selection);
        byte[] tex = selection.contains(Material.SOURCE) ? original.bytes(Material.SOURCE) : null;
        byte[] pdf = selection.contains(Material.PDF) ? original.bytes(Material.PDF) : null;
        if (blind) {
            var draft = book.draft(id, edition);
            // The snapshot scan has no approved title. Only the title of this exact archived
            // draft can clear the single metadata warning on a plain-text preview PDF.
            boolean recheckProperties = pdf != null && draft.isPresent()
                    && original.disclosure().equals(ReproductionBundle.DISCLOSURE
                            + "\n请重点核对以下内容  PDF " + PdfDisclosure.Risk.PROPERTIES);
            check(recheckProperties || original.disclosure().equals(ReproductionBundle.DISCLOSURE),
                    "原稿预检仍有提示，请在「导出原稿快照」预览中核对后另存符合匿名要求的版本。");
            if (tex != null) {
                String source = new String(tex, UTF_8);
                checkAnonymousText(source, "源码");
                // Check line-based credits inside comments, including comments after a TeX command.
                String comments = source.replace('%', '\n');
                if (source.contains("%")) checkAnonymousText(comments, "源码注释");
                checkAnonymousMetadata(comments);
            }
            if (draft.isPresent()) checkAnonymousText(draft.get().title() + "\n" + draft.get().body(), "正文");
            if (pdf != null) {
                String title = draft.map(Notebook.Draft::title).orElse("");
                check(PdfDisclosure.inspect(pdf, List.of(), title, "", List.of(), SubmissionPackage::isAnonymousText)
                        .isEmpty(), "匿名稿 PDF 属性、书签或无障碍标签仍有提示，请核对后另存符合匿名要求的版本。");
                var pages = ReadingPassages.extract(pdf);
                check(pages.unreadablePages().isEmpty(), "匿名稿 PDF 文字层未能完整核对，请检查正文和图像。");
                checkAnonymousText(pages.passages().stream().map(ReadingPassages.Passage::text)
                        .collect(Collectors.joining("\n")), "PDF 正文");
            }
        }
        List<Item> editor = new ArrayList<>(), review = new ArrayList<>();
        var manuscript = blind ? review : editor;
        if (tex != null) manuscript.add(new Item("main.tex", tex));
        if (pdf != null) manuscript.add(new Item("main.pdf", pdf));

        var pasted = new StringBuilder();
        for (String section : SECTIONS) {
            String value = f.get(section);
            if (value.isEmpty()) continue;
            String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
            check(!PRIVATE.matcher(normalized).find() && value.matches("(?s).*[A-Za-z].*")
                            && value.codePoints().noneMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)
                            && !value.contains("[Target journal]") && !value.contains("[Article type]"),
                    "请检查" + section + "的英文内容，移除内部说明、模板、私人路径和疑似凭据。");
            String name = switch (section) {
                case "投稿附信" -> "cover-letter.txt";
                case "英文亮点" -> "highlights.txt";
                default -> "declarations.txt";
            };
            editor.add(new Item(name, value.getBytes(UTF_8)));
            pasted.append("\n[").append(section).append("]\n").append(value).append('\n');
        }
        var packs = new ArrayList<Pack>();
        if (!editor.isEmpty()) packs.add(new Pack("editor.zip", editor));
        if (!review.isEmpty()) packs.add(new Pack("review.zip", review));
        var guide = new StringBuilder("作者自查清单 · 本机草稿，请勿上传本清单或整份目录\n")
                .append(journal).append("  ·  ").append(type).append("  ·  第 ").append(edition).append(" 版\n")
                .append("作者指定的必交附件  ").append(f.get("必交").isEmpty() ? "无" : f.get("必交")).append('\n')
                .append("主稿去向  ").append(f.get("主稿去向")).append("\n")
                .append("请按最新指南核对稿型、必交项、字数、AI 政策、作者授权、名额、冷却期和上传顺序。\n")
                .append("未核定交付。请复核本版数学、引用及独立审核，另查匿名性、署名、图片、补编与依赖。\n")
                .append("原稿按存档字节保留，未重编或去除身份。编辑专用材料禁止转给匿名审稿人。\n")
                .append("研究笔记的 PDF 可能只是纯文本预览，递交前应核对正式排版及编译记录。\n")
                .append(original.disclosure()).append("\n\n下列为文件字节数和 SHA-256\n");
        for (var pack : packs) {
            guide.append(pack.name.equals("editor.zip") ? "编辑专用  " : "匿名审稿  ").append(pack.name).append('\n');
            for (var item : pack.items) guide.append(item.label()).append('\n');
        }
        var expected = new LinkedHashMap<String, String>();
        guide.append("\n压缩包 SHA-256\n");
        for (var pack : packs) {
            String digest = pack.digest();
            expected.put(pack.name, digest);
            guide.append(pack.name).append('\n').append(digest).append('\n');
        }
        expected.put("author-checklist.txt", hash(guide.toString().getBytes(UTF_8)));
        String consent = "仅将下列草稿保存到本机新目录，不投稿，不登记。核对后原样确认。\n" + target
                + "\n作者自留  author-checklist.txt\n" + guide + pasted;
        return new SubmissionPackage(target, key, packs, expected, guide.toString(), consent);
    }

    private static void checkAnonymousMetadata(String source) throws Notice {
        String warning = "匿名稿源码的短署名或 PDF 属性可能含作者信息，请核对后另存符合匿名要求的版本。";
        check(!SHORT_AUTHOR.matcher(source).find(), warning);
        checkCreators(PDF_CREATOR, source, warning);
        // Hyperref's pdfinfo accepts Author alongside nested values. Confine this check to
        // that group so an ordinary BibTeX author field elsewhere remains a citation.
        var info = PDF_INFO.matcher(source);
        int start = 0;
        while (info.find(start)) {
            int end = info.end();
            int depth = 1;
            while (end < source.length() && depth > 0) {
                char next = source.charAt(end++);
                if (next == '\\' && end < source.length()) end++;
                else if (next == '{') depth++;
                else if (next == '}') depth--;
            }
            check(depth == 0, warning);
            String fields = source.substring(info.end(), end - 1);
            check(!INFO_AUTHOR.matcher(fields).find(), warning);
            checkCreators(INFO_CREATOR, fields, warning);
            start = end;
        }
    }

    // Creator usually names software. Reuse the byline check for a bare personal name.
    private static void checkCreators(Pattern field, String source, String warning) throws Notice {
        var creator = field.matcher(source);
        while (creator.find()) {
            String value = creator.group(creator.start(1) == -1 ? 2 : 1).strip();
            check(CREATOR_SOFTWARE.contains(value) || isAnonymousText(value) && isAnonymousText("By " + value), warning);
        }
    }

    private static boolean isAnonymousText(String text) {
        if (text == null) return false;
        try {
            OutboundMaterial.check(text, true);
            return true;
        } catch (IOException suspect) {
            return false;
        }
    }

    private static void checkAnonymousText(String text, String material) throws Notice {
        check(isAnonymousText(text), "匿名稿" + material + "可能含署名、联系方式或私人资料，请核对后另存符合匿名要求的版本。");
    }

    private static Object destination(Path target) throws IOException {
        Path parent = target.getParent();
        check(parent != null && Files.notExists(target, NOFOLLOW_LINKS)
                && RecoveryFiles.attributes(parent).isDirectory(), "请选择已有本机目录下尚不存在的新目录。");
        return RecoveryFiles.fileKey(parent);
    }

    /** Stage only fixed filenames. A canceled, stale or edited preview cannot release any drafts. */
    public void export(SubmissionPackage current, String approved) throws IOException {
        check(confirmation.equals(approved) && current.confirmation.equals(confirmation)
                && parentKey.equals(current.parentKey) && parentKey.equals(destination(target)),
                "材料或目标已变化，未导出。请重新核对。");
        Path temp = Files.createTempDirectory(target.getParent(), ".submission-");
        Object stage = RecoveryFiles.fileKey(temp);
        Map<Path, Object> owned = new LinkedHashMap<>();
        boolean moved = false;
        try {
            for (Pack pack : packs) {
                Path file = temp.resolve(pack.name);
                try (var out = Files.newOutputStream(file, CREATE_NEW, NOFOLLOW_LINKS)) {
                    owned.put(file, RecoveryFiles.fileKey(file));
                    pack.write(out);
                }
            }
            Path guide = temp.resolve("author-checklist.txt");
            try (var out = Files.newOutputStream(guide, CREATE_NEW, NOFOLLOW_LINKS)) {
                owned.put(guide, RecoveryFiles.fileKey(guide));
                out.write(checklist.getBytes(UTF_8));
            }
            try (var files = Files.list(temp)) {
                if (files.count() != owned.size()) throw new IOException();
            }
            for (var item : owned.entrySet()) {
                Path file = item.getKey();
                if (!item.getValue().equals(RecoveryFiles.fileKey(file))
                        || !expected.get(file.getFileName().toString()).equals(RecoveryFiles.digest(file)))
                    throw new IOException();
            }
            if (Thread.currentThread().isInterrupted() || !stage.equals(RecoveryFiles.fileKey(temp))
                    || !parentKey.equals(destination(target))) throw new IOException();
            Files.move(temp, target);
            moved = true;
        } finally {
            if (!moved && parentKey.equals(RecoveryFiles.fileKey(target.getParent()))
                    && stage.equals(RecoveryFiles.fileKey(temp))) {
                for (var item : owned.entrySet()) {
                    if (Files.exists(item.getKey(), NOFOLLOW_LINKS)
                            && item.getValue().equals(RecoveryFiles.fileKey(item.getKey()))) Files.delete(item.getKey());
                }
                Files.deleteIfExists(temp);
            }
        }
    }

    private static String hash(byte[] bytes) {
        return HexFormat.of().formatHex(sha256().digest(bytes));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static Path local(String text, Path profile, Path collection) throws IOException {
        if (text.startsWith("\"") && text.endsWith("\"") && text.length() > 1)
            text = text.substring(1, text.length() - 1);
        Path path = Path.of(text);
        check(path.isAbsolute() && path.equals(path.normalize()) && !text.startsWith("//") && !text.startsWith("\\\\")
                && path.getFileName() != null && !path.startsWith(profile.toAbsolutePath().normalize())
                && !path.startsWith(collection.toAbsolutePath().normalize())
                && text.codePoints().noneMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                || c == 0x2028 || c == 0x2029), "请使用论文库、玩家档案以外的本机绝对路径。");
        return path;
    }

    public record Attachments(String digest, String confirmation) {
        @Override public String toString() { return "Private submission files"; }
    }

    /** Bind actual bytes only. For multiple files, hash the sorted, LF-terminated hex digests. */
    public static Attachments attachments(String text, Path profile, Path collection) throws IOException {
        var paths = new HashSet<Path>();
        var hashes = new ArrayList<String>();
        var lines = new StringBuilder("请逐件确认实际递交文件，路径不会写入档案。\n");
        for (String file : text.split("\\|", -1)) {
            String item = "第 " + (hashes.size() + 1) + " 份附件";
            Path path;
            try {
                path = local(file.strip(), profile, collection);
            } catch (Notice | InvalidPathException invalid) {
                throw new Notice(item + "的路径无效，请使用论文库、玩家档案以外的本机绝对路径。");
            }
            check(paths.add(path), item + "与前面的附件路径重复。");
            check(ATTACHMENT.matcher(path.getFileName().toString()).matches(), item + "的文件类型不受支持。");
            long size;
            String hash;
            try {
                var before = RecoveryFiles.inspect(path);
                size = before.attributes().size();
                hash = RecoveryFiles.digest(path);
                var after = RecoveryFiles.inspect(path);
                if (!before.key().equals(after.key()) || after.attributes().size() != size
                        || !before.attributes().lastModifiedTime().equals(after.attributes().lastModifiedTime())) {
                    throw new IOException();
                }
            } catch (NoSuchFileException missing) {
                throw new Notice(item + "不存在，请核对路径。");
            } catch (IOException unreadable) {
                throw new Notice(item + "无法读取，请核对文件大小、权限及链接。");
            }
            check(size > 0, item + "为空，请核对文件。");
            lines.append(path).append("  ").append(size).append(" 字节\n").append(hash).append('\n');
            hashes.add(hash);
        }
        hashes.sort(String::compareTo);
        String digest = hashes.size() == 1 ? hashes.getFirst() : hash((String.join("\n", hashes) + "\n").getBytes(UTF_8));
        if (hashes.size() > 1) lines.append("各摘要按字典序排列，每行含末尾换行符 LF，再取 SHA-256。\n");
        return new Attachments(digest, lines.append("附件摘要  ").append(digest).toString());
    }
}
