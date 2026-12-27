package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Citation;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Freeze;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Inventory;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Reference;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Use;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The editor uses one numbered reference per line and one bracketed marker per occurrence. */
record ReferenceStageInventory(String manifest, String pdfHash, List<Reference> works, List<String> origins,
                               List<Occurrence> uses) {
    private static final Pattern ENTRY = Pattern.compile("^\\[([1-9][0-9]{0,3})]\\h+(.+)\\h+(https://\\S+)$");
    private static final Pattern MARKER = Pattern.compile("\\[([1-9][0-9]{0,3})]");
    private static final Pattern UNKNOWN = Pattern.compile("\\[\\h*[0-9?]|\\\\(?:cite|bibitem)|\\?\\?");
    private static final Pattern DOI = Pattern.compile("(?i)\\b10\\.[0-9]{4,9}/[^\\s]+");
    private static final Pattern YEAR = Pattern.compile("\\b[12][0-9]{3}\\b");

    record Occurrence(String id, int number, int line, int column, String text) {}

    static ReferenceStageInventory read(Context c) throws IOException {
        return read(c.notebook(), c.id(), c.edition(), c.revision());
    }

    static ReferenceStageInventory read(Notebook notebook, String id, int edition, String revision) throws IOException {
        if (!compiled(notebook, id, edition)) throw new UnavailableBuild();
        var article = notebook.draft(id, edition).orElseThrow(UnavailableBuild::new);
        byte[] pdf = notebook.store().readPdf(id, edition, 32 * 1024 * 1024);
        byte[] source = notebook.store().readVersion(id, edition).getBytes(UTF_8);
        var built = notebook.store().readBuildRecord(id, edition, 1024 * 1024);
        require(built.isPresent(), "缺少本版构建记录。");
        String digest = sha(pdf);
        String manifest = sha((id + "\n" + revision + "\n" + sha(source) + "\n" + digest
                + "\n" + sha(built.orElseThrow())).getBytes(UTF_8));
        try (var input = new RandomAccessReadBuffer(pdf); var document = new PDFParser(input).parse(false)) {
            require(!document.isEncrypted() && document.getNumberOfPages() <= 500, "无法逐页核对本版 PDF。");
            return scan(manifest, digest, article.body(), new PDFTextStripper().getText(document));
        }
    }

    static ReferenceStageInventory scan(String manifest, String pdfHash, String body, String pdf) throws IOException {
        var index = parse(manifest, pdfHash, body);
        require(MARKER.matcher(body).results().map(m -> m.group()).toList()
                .equals(MARKER.matcher(pdf).results().map(m -> m.group()).toList()),
                "正文与 PDF 的引用数量或编号顺序不一致，须重建并复核。");
        return index;
    }

    static void checkStructure(String body) throws IOException {
        parse("", "", body);
    }

    static boolean https(String url) {
        try {
            var address = URI.create(url);
            return "https".equals(address.getScheme()) && address.getHost() != null && address.getUserInfo() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    // Preserve source coordinates but keep intervals and numeric indices out of the citation inventory.
    private static String prose(String body) throws IOException {
        var result = new StringBuilder(body);
        for (int i = 0; i < body.length(); i++) {
            if (body.startsWith("\\$", i)) {
                i++;
                continue;
            }
            String end = body.startsWith("$$", i) ? "$$" : body.startsWith("$", i) ? "$"
                    : body.startsWith("\\[", i) ? "\\]" : body.startsWith("\\(", i) ? "\\)" : null;
            if (end == null) continue;
            int close = body.indexOf(end, i + end.length());
            require(close >= 0, "公式未闭合，无法区分数学下标与引文。");
            int stop = close + end.length();
            for (; i < stop; i++) {
                if (body.charAt(i) != '\r' && body.charAt(i) != '\n') result.setCharAt(i, ' ');
            }
            i--;
        }
        return result.toString();
    }

    private static ReferenceStageInventory parse(String manifest, String pdfHash, String body) throws IOException {
        String[] lines = body.split("\\R");
        String[] masked = prose(body).split("\\R", -1);
        boolean bibliography = false;
        var works = new ArrayList<Reference>();
        var origins = new ArrayList<String>();
        var uses = new ArrayList<Occurrence>();
        var seen = new HashSet<String>();
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index].strip();
            if (line.isEmpty()) continue;
            if (line.equalsIgnoreCase("# References") && !bibliography) {
                bibliography = true;
                continue;
            }
            if (bibliography) {
                var row = ENTRY.matcher(line);
                require(row.matches() && Integer.parseInt(row.group(1)) == works.size() + 1
                        && YEAR.matcher(row.group(2)).find(), "书目须连续编号，每行一条，含作者、题名、年份及末尾的 HTTPS 来源。");
                String origin = row.group(3);
                require(seen.add(origin) && https(origin), "书目来源重复或含私人标识，请逐条核对。");
                var dois = DOI.matcher(line).results().map(m -> m.group().replaceFirst("[.,;]+$", "")).toList();
                require(dois.size() <= 1, "同一条目提供多个 DOI，请逐个核验并整理后复查。");
                works.add(new Reference("R" + row.group(1), true, dois, ""));
                origins.add(origin);
            } else {
                var marker = MARKER.matcher(masked[index]);
                while (marker.find()) {
                    uses.add(new Occurrence("C" + (uses.size() + 1), Integer.parseInt(marker.group(1)),
                            index + 1, marker.start() + 1, line));
                }
                require(!UNKNOWN.matcher(marker.replaceAll("")).find(), "正文含无法清点的引用，请逐条用 [1][2] 形式标示。");
            }
            require(works.size() + uses.size() <= 1000, "单次核验清单过长，请人工复核。");
        }
        require(!works.isEmpty() && !uses.isEmpty(), "书目或正文引用为空，不能确认全量覆盖。");
        var cited = new HashSet<Integer>();
        for (var use : uses) {
            require(use.number <= works.size(), use.id + " 缺少对应书目。");
            cited.add(use.number);
        }
        require(cited.size() == works.size(), "存在未引用的书目，请核对文中用途。");
        return new ReferenceStageInventory(manifest, pdfHash, List.copyOf(works), List.copyOf(origins), List.copyOf(uses));
    }

    Inventory inventory(Freeze freeze, Map<String, Use> classifications, Set<String> previous) throws IOException {
        var citations = new ArrayList<Citation>();
        for (var site : uses) {
            Use use = classifications.get(site.id);
            require(use != null, site.id + " 缺少引用类型。");
            citations.add(new Citation(site.id, site.line + ":" + site.column, site.text, "R" + site.number, use));
        }
        var basis = new EnumMap<Metric, String>(Metric.class);
        if (works.stream().allMatch(work -> work.dois().isEmpty())) basis.put(Metric.DOI, "本版书目未提供 DOI。");
        if (!classifications.containsValue(Use.MATHEMATICAL)) basis.put(Metric.MATHEMATICS, "本表未列出数学引用。");
        if (classifications.values().stream().allMatch(use -> use == Use.NAVIGATION)) {
            basis.put(Metric.ORIGINAL_TEXT, "本版仅有导读引用。");
        }
        return new Inventory(freeze, true, works, citations, basis, previous);
    }

    static String sha(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static boolean compiled(Notebook notebook, String id, int edition) throws IOException {
        try {
            return notebook.articleBuildVerified(id, edition);
        } catch (java.io.InterruptedIOException cancelled) {
            throw cancelled;
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    static final class UnavailableBuild extends IOException {
        private static final long serialVersionUID = 1L;
        static final String GUIDANCE = "本版正式稿 PDF 或构建记录无法核实，请核对存档后使用「正式排版」或「编辑正式稿」重新编译。";
        UnavailableBuild() { super(GUIDANCE); }
    }

    static final class Missing extends IOException {
        private static final long serialVersionUID = 1L;
        Missing(String message) { super(message); }
    }

    static void require(boolean condition, String reason) throws IOException {
        if (!condition) throw new Missing(reason);
    }
}
