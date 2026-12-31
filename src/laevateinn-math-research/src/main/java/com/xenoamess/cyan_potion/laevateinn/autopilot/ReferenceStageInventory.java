package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Citation;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Freeze;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Inventory;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Reference;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Use;
import com.xenoamess.cyan_potion.laevateinn.sources.BibliographySources;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.io.StringWriter;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The editor uses one numbered reference per line and one bracketed marker per occurrence. */
record ReferenceStageInventory(String manifest, String pdfHash, List<Reference> works, List<String> origins,
                               List<List<String>> sources, List<Occurrence> uses, Map<String, Site> sites) {
    static final String NUMBER = "[1-9][0-9]*+";
    static final Pattern MARKER = Pattern.compile("\\[(" + NUMBER + ")]");
    private static final Pattern ENTRY = Pattern.compile("^" + MARKER + "\\h++(.+)$");
    private static final Pattern UNKNOWN = Pattern.compile("(?U)(?!" + MARKER + ")[\\[［]\\s*+[-+−]?\\s*+[\\p{Nd}?？]"
            + "|\\[\\h*+" + MARKER + "\\h*+]|\\\\(?i:[a-z]*cite|bibitem)|\\?\\?");
    // Require an explicit placeholder or an unresolved citation key. Ordinary prose can discuss citations.
    private static final String CITATION = "(?:cite|citation|ref|reference|source)s?";
    private static final String TODO = "(?:todo\\s*+[:：]?\\s*+)?";
    private static final String MISSING_CITATION = "(?:" + CITATION + "\\s++(?:needed|required|missing)"
            + "|(?:missing|add)\\s++" + CITATION + "|待补(?:引用|引文|文献))";
    private static final Pattern OMISSION = Pattern.compile("(?iU)[\\[［]\\s*+(?:-?@|(?:[?？]++|" + TODO
            + "(?:" + MISSING_CITATION + "|" + CITATION + "))?\\s*+[\\]］])"
            + "|[(（]\\s*+" + TODO + MISSING_CITATION + "\\s*+[)）]");
    private static final Pattern RANGE = Pattern.compile("(?U)" + MARKER + "\\s*+(?:[\\p{Pd}−]++|\\.{2,3}|…)\\s*+" + MARKER);
    private static final Pattern AUTHOR_CITATION = Pattern.compile("(?i)\\bet\\h++al\\.(?=\\h++" + MARKER + ")");
    // A sentence ending in a citation can be followed by a number or a lowercase variable.
    // Keep abbreviations such as "Fig. 3" intact elsewhere.
    private static final Pattern CITATION_TAIL = Pattern.compile("(?i)(?:see\\b|cf\\.|compare\\b)\\h++");
    private static final Pattern SENTENCE_END = Pattern.compile(
            "(?<=\\d\\])[.!?]\\h++|(?<!\\b\\p{L})[.!?]\\h++(?=[A-Z·\\[])|;\\h++");

    List<String> candidates(int work) { return sources.get(work); }

    record Occurrence(String id, int number, int line, int column, String text) {
        boolean supportsClaim(String anchor) {
            return supportsClaim(text, anchor);
        }

        static boolean supportsClaim(String text, String anchor) {
            return hasOutsideMarker(text, positions(text, anchor));
        }

        boolean overlap(String first, String second) {
            var shared = positions(text, first);
            shared.and(positions(text, second));
            return hasOutsideMarker(text, shared);
        }

        // Keep repeated and overlapping matches separate from gaps between them.
        private static BitSet positions(String text, String excerpt) {
            var covered = new BitSet();
            if (excerpt.isEmpty()) return covered;
            for (int i = text.indexOf(excerpt); i >= 0; i = text.indexOf(excerpt, i + 1)) {
                covered.set(i, i + excerpt.length());
            }
            return covered;
        }

        private static boolean hasOutsideMarker(String text, BitSet covered) {
            // Mask whole markers even for a short excerpt beginning or ending within a number.
            var markers = MARKER.matcher(text);
            while (markers.find()) covered.clear(markers.start(), markers.end());
            return covered.stream().anyMatch(i -> Character.isLetterOrDigit(text.codePointAt(i)));
        }
    }

    /** One-based manuscript coordinates. PDF pages refer to the paper, never an outside source. */
    record Site(int line, int column, int page) {
        String locator() { return line + ":" + column + " P" + page; }
    }

    // Consume every printed numeric bracket, including indices in formulae. Only recognized
    // bibliography entries and prose citations subsequently receive audit IDs.
    private static final class Pages {
        private static final String MISMATCH = "正文与 PDF 的引用数量或编号顺序不一致，须重建并复核。";
        // The optional degree of \sqrt[3]{x} is printed as a superscript, without brackets.
        private static final Pattern SOURCE = Pattern.compile("\\\\sqrt\\s*+\\[" + NUMBER + "]|" + MARKER);
        private final Matcher raw;
        private final Map<Integer, Integer> byOffset = new HashMap<>();

        Pages(String body) { raw = SOURCE.matcher(body); }

        private boolean nextPrinted() {
            while (raw.find()) if (raw.group(1) != null) return true;
            return false;
        }

        void collect(CharSequence page, int number) throws IOException {
            var printed = MARKER.matcher(page);
            while (printed.find()) {
                require(nextPrinted() && raw.group().equals(printed.group()), MISMATCH);
                byOffset.put(raw.start(), number);
            }
        }

        Map<Integer, Integer> finish() throws IOException {
            require(!nextPrinted(), MISMATCH);
            return byOffset;
        }
    }

    static ReferenceStageInventory read(Context c) throws IOException {
        return read(c.notebook(), c.id(), c.edition(), c.revision());
    }

    static ReferenceStageInventory readOpening(Context c) throws IOException {
        return read(c.notebook(), c.id(), c.edition(), c.revision(), true);
    }

    // At a checkpoint we only need to identify the exact files that were already parsed at audit time.
    record ArchivedFiles(String manifest, String pdfHash, byte[] pdf) {}

    static ArchivedFiles archived(Notebook notebook, String id, int edition, String revision) throws IOException {
        var built = notebook.store().readBuildRecord(id, edition, 1024 * 1024);
        require(built.isPresent(), "缺少本版构建记录。");
        byte[] pdf = notebook.store().readPdf(id, edition);
        byte[] source = notebook.store().readVersion(id, edition).getBytes(UTF_8);
        String digest = sha(pdf);
        String manifest = sha((id + "\n" + revision + "\n" + sha(source) + "\n" + digest
                + "\n" + sha(built.orElseThrow())).getBytes(UTF_8));
        return new ArchivedFiles(manifest, digest, pdf);
    }

    static ReferenceStageInventory read(Notebook notebook, String id, int edition, String revision) throws IOException {
        return read(notebook, id, edition, revision, false);
    }

    private static ReferenceStageInventory read(Notebook notebook, String id, int edition, String revision,
                                                boolean opening) throws IOException {
        if (!compiled(notebook, id, edition)) throw new UnavailableBuild();
        var article = notebook.draft(id, edition).orElseThrow(UnavailableBuild::new);
        var files = archived(notebook, id, edition, revision);
        try (var input = new RandomAccessReadBuffer(files.pdf()); var document = new PDFParser(input).parse(false)) {
            require(!document.isEncrypted() && document.getNumberOfPages() > 0, "无法逐页核对本版 PDF。");
            String body = article.body().replace("\r\n", "\n");
            var pages = new Pages(body);
            var buffer = new StringWriter();
            new PDFTextStripper() {
                @Override protected void endPage(PDPage page) throws IOException {
                    super.endPage(page);
                    pages.collect(buffer.getBuffer(), getCurrentPageNo());
                    buffer.getBuffer().setLength(0);
                }
            }.writeText(document, buffer);
            return parse(files.manifest(), files.pdfHash(), body, pages.finish(), opening);
        }
    }

    static ReferenceStageInventory scan(String manifest, String pdfHash, String body, String pdf) throws IOException {
        String normalized = body.replace("\r\n", "\n");
        var pages = new Pages(normalized);
        int page = 1;
        for (String text : pdf.split("\f", -1)) pages.collect(text, page++);
        return parse(manifest, pdfHash, normalized, pages.finish(), false);
    }

    static void checkStructure(String body) throws IOException {
        checkPorts(structure(body, false));
    }

    static void checkOpeningStructure(String body) throws IOException {
        checkPorts(structure(body, true));
    }

    private static void checkPorts(ReferenceStageInventory proposed) throws IOException {
        for (int i = 0; i < proposed.origins().size(); i++) {
            for (var address : proposed.candidates(i)) {
                require(https(address), "R" + (i + 1) + " 来源网址端口无效，请核对原文的 HTTPS 地址。");
            }
        }
    }

    private static ReferenceStageInventory structure(String body, boolean opening) throws IOException {
        // Reject detached markers before saving a new draft. Keep older editions readable for repair.
        var index = parse("", "", body, Map.of(), opening);
        var checked = new HashSet<String>();
        for (var use : index.uses()) {
            if (checked.add(use.text())) {
                require(use.supportsClaim(use.text()), use.id() + " 缺少同句主张。请把引用标记放在主张同行、句末标点之前。");
            }
        }
        return index;
    }

    /** Number only the frozen text. Never use this index in place of an audit of the compiled PDF. */
    static ReferenceStageInventory forRevision(String original) throws IOException {
        // An omission has no R/C number of its own. Keep every existing number available
        // for pending findings while the editor repairs the unnumbered position.
        String visible = OMISSION.matcher(prose(original)).replaceAll(match ->
                match.group().replace('?', '·').replace('？', '·'));
        return numbered("", "", original, visible, Map.of(), false);
    }

    /** Validate the edit and return the original positions eligible for pending findings. */
    static Set<String> checkEditIds(String original, Set<String> ids) throws IOException {
        ReferenceStageInventory before;
        try {
            before = forRevision(original);
        } catch (Missing legacy) {
            // The revision may itself be repairing malformed bibliography or citation markers.
            return Set.of();
        }
        require(before.sites.keySet().containsAll(ids), "修稿问题编号须来自本版书目或正文引用。");
        return before.sites.keySet();
    }

    /** One-based body lines for unresolved citations. Do not count titles, formulas or bibliography entries. */
    static List<Integer> omissionLines(String body) throws IOException {
        String visible = prose(body.replace("\r\n", "\n"));
        var marker = OMISSION.matcher(visible);
        if (!marker.find()) return List.of();
        String[] lines = visible.split("\\R");
        int line = 0;
        int end = 0;
        var positions = new ArrayList<Integer>();
        do {
            while (end <= marker.start()) {
                String current = lines[line++];
                if (current.strip().equalsIgnoreCase("# References")) return List.copyOf(positions);
                end += current.length() + 1;
            }
            positions.add(line);
        } while (marker.find());
        return List.copyOf(positions);
    }

    /** Revisions must retain an auditable structure once established. Older notes may need several repair passes. */
    static void preserveStructure(String original, String proposed) throws IOException {
        try {
            structure(original, false);
        } catch (Missing legacy) {
            return;
        }
        checkStructure(proposed);
    }

    static boolean https(String url) {
        var address = httpsAddress(url);
        // URI also accepts an empty port and numbers outside the range accepted by publicPage.
        return address != null && !address.getRawAuthority().endsWith(":")
                && address.getPort() != 0 && address.getPort() <= 65535;
    }

    // Keep the numbering and edit targets of older manuscripts, even if a new submission must fix a port.
    private static URI httpsAddress(String url) {
        try {
            var address = URI.create(url);
            return "https".equals(address.getScheme()) && address.getHost() != null && address.getUserInfo() == null
                    ? address : null;
        } catch (IllegalArgumentException invalid) {
            return null;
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
            int start = i + end.length();
            int close = body.indexOf(end, start);
            // Follow ArticleSource when an escaped dollar appears before the actual delimiter.
            while (body.charAt(i) == '$' && close > start && body.charAt(close - 1) == '\\') {
                close = body.indexOf(end, close + 1);
            }
            require(close >= 0, "公式未闭合，无法区分数学下标与引文。");
            int stop = close + end.length();
            // Keep each formula distinct from whitespace, including between citation ranges.
            for (; i < stop; i++) {
                if ("\r\n\u000b\f\u0085\u2028\u2029".indexOf(body.charAt(i)) < 0) result.setCharAt(i, '·');
            }
            i--;
        }
        return result.toString();
    }

    private static ReferenceStageInventory parse(String manifest, String pdfHash, String body,
                                                 Map<Integer, Integer> pages, boolean opening) throws IOException {
        String visible = prose(body);
        var omission = OMISSION.matcher(visible);
        if (omission.find()) {
            long line = Pattern.compile("\\R").matcher(visible).region(0, omission.start()).results().count() + 1;
            throw new Missing("正文第 " + line + " 行有待补引用，请核对原文后补齐书目和编号。");
        }
        return numbered(manifest, pdfHash, body, visible, pages, opening);
    }

    private static ReferenceStageInventory numbered(String manifest, String pdfHash, String body, String visible,
                                                    Map<Integer, Integer> pages, boolean opening) throws IOException {
        String[] lines = body.split("\\R");
        require(!UNKNOWN.matcher(visible).find(), "含无法清点的引用，请逐条用 [1][2] 标示，将数学区间和下标放入公式。");
        require(!RANGE.matcher(visible).find(), "请将引文编号范围逐条展开，如 [1][2][3]。");
        String[] masked = visible.split("\\R", -1);
        boolean bibliography = false;
        var works = new ArrayList<Reference>();
        var origins = new ArrayList<String>();
        var sources = new ArrayList<List<String>>();
        var uses = new ArrayList<Occurrence>();
        var seen = new HashSet<String>();
        var sites = new HashMap<String, Site>();
        int nextOffset = 0;
        for (int index = 0; index < lines.length; index++) {
            int offset = nextOffset;
            nextOffset += lines[index].length() + 1;
            String line = lines[index].strip();
            if (line.isEmpty()) continue;
            if (line.equalsIgnoreCase("# References") && !bibliography) {
                bibliography = true;
                continue;
            }
            if (bibliography) {
                var row = ENTRY.matcher(line);
                require(row.matches() && row.group(1).equals(Integer.toString(works.size() + 1)),
                        "书目须连续编号，每行一条，含作者、题名、年份及 HTTPS 来源或 DOI。");
                int start = lines[index].indexOf('[');
                String description = masked[index].substring(start + row.start(2), start + row.end(2));
                require(!MARKER.matcher(description).find(), "同一书目行含额外编号，请每行只列一条书目。");
                BibliographySources entry;
                try {
                    entry = BibliographySources.parse(row.group(2));
                } catch (IOException malformed) {
                    throw new Missing(malformed.getMessage());
                }
                require(entry.dated(), "请补全书目中的作者、题名和年份。");
                for (String candidate : entry.candidates()) {
                    require(seen.add(candidate), "书目来源重复，请合并同作版本或核对出处。");
                }
                String id = "R" + row.group(1);
                sites.put(id, new Site(index + 1, start + 1, pages.getOrDefault(offset + start, 0)));
                works.add(new Reference(id, true, entry.dois(), ""));
                origins.add(entry.candidates().getFirst());
                sources.add(entry.candidates());
            } else {
                // A paragraph can cite different results, even from the same source. Do not let a
                // quotation from an earlier sentence stand in for every occurrence on the line.
                var marker = MARKER.matcher(masked[index]);
                // In "Smith et al. [1]" the period belongs to the attribution. Mask it only
                // for sentence splitting, preserving the original claim and all offsets.
                var prose = AUTHOR_CITATION.matcher(masked[index]).replaceAll(m -> m.group().replace('.', ' '));
                var breaks = SENTENCE_END.matcher(prose);
                int from = 0;
                int previous = 0;
                int end = breaks.find() ? breaks.end() : lines[index].length();
                String sentence = null;
                while (marker.find()) {
                    while (marker.start() >= end) {
                        previous = from;
                        from = end;
                        end = breaks.find() ? breaks.end() : lines[index].length();
                        sentence = null;
                    }
                    if (sentence == null) {
                        // "Claim; see the proof of Lemma 7 [1]." is a single attribution.
                        // Keep verbatim spans and coordinates, never join separate citations.
                        boolean continuation = previous < from
                                && CITATION_TAIL.matcher(prose).region(from, marker.start()).lookingAt()
                                && prose.substring(previous, from).stripTrailing().endsWith(";")
                                && !MARKER.matcher(prose).region(previous, from).find()
                                && !MARKER.matcher(prose).region(marker.end(), end).find();
                        sentence = lines[index].substring(continuation ? previous : from, end).strip();
                    }
                    String id = "C" + (uses.size() + 1);
                    var site = new Site(index + 1, marker.start() + 1, pages.getOrDefault(offset + marker.start(), 0));
                    sites.put(id, site);
                    int number;
                    try {
                        number = Integer.parseInt(marker.group(1));
                    } catch (NumberFormatException invalid) {
                        throw new Missing(id + " 缺少对应书目。");
                    }
                    uses.add(new Occurrence(id, number, site.line(), site.column(), sentence));
                }
            }
        }
        // A search with no matching prior work may start a draft. The final audit still needs a full index.
        require(opening && bibliography && works.isEmpty() && uses.isEmpty() || !works.isEmpty() && !uses.isEmpty(),
                "书目或正文引用为空，不能确认全量覆盖。");
        var cited = new HashSet<Integer>();
        for (var use : uses) {
            require(use.number <= works.size(), use.id + " 缺少对应书目。");
            cited.add(use.number);
        }
        require(cited.size() == works.size(), "存在未引用的书目，请核对文中用途。");
        require(pages.isEmpty() || sites.values().stream().allMatch(site -> site.page() > 0),
                "无法核定本版引文所在的 PDF 页码。");
        return new ReferenceStageInventory(manifest, pdfHash, List.copyOf(works), List.copyOf(origins),
                List.copyOf(sources), List.copyOf(uses), Map.copyOf(sites));
    }

    /** Rebuild the full index from the frozen article alone. */
    String material() {
        var result = new StringBuilder("冻结稿引文索引（R 书目，C 引文）。行:列从英文正文首行第 1 列起，"
                + "不计标题，P 是本稿 PDF 页序。origin 取书目行最后一个 HTTPS 链接，无链接时取首个 DOI 的解析网址。"
                + "候选来源须逐一核对版本和适用范围。\n");
        for (int i = 0; i < works.size(); i++) {
            String id = works.get(i).id();
            result.append(id).append(' ').append(sites.get(id).locator());
            String origin = origins.get(i);
            if (publicPointer(origin)) result.append(' ').append(origin);
            for (var candidate : candidates(i)) {
                if (!candidate.equals(origin) && publicPointer(candidate)) result.append(" 候选 ").append(candidate);
            }
            result.append('\n');
        }
        for (var site : uses) {
            result.append(site.id).append(" R").append(site.number).append(' ')
                    .append(sites.get(site.id).locator()).append('\n');
        }
        return result.toString();
    }

    // Only repeat simple bibliography links. Do not copy query strings, local hosts or access parameters.
    static boolean publicPointer(String origin) {
        return !origin.contains("?") && !origin.contains("#")
                && ResponsesClient.publicPage(origin).isPresent();
    }

    Inventory inventory(Freeze freeze, Map<String, Use> classifications, Set<String> previous) throws IOException {
        var citations = new ArrayList<Citation>();
        for (var site : uses) {
            Use use = classifications.get(site.id);
            require(use != null, site.id + " 缺少引用类型。");
            citations.add(new Citation(site.id, sites.get(site.id).locator(), site.text, "R" + site.number, use));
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

    static sealed class Missing extends IOException permits ReferenceStageIssues.SourceMismatch {
        private static final long serialVersionUID = 1L;
        Missing(String message) { super(message); }
    }

    static void require(boolean condition, String reason) throws IOException {
        if (!condition) throw new Missing(reason);
    }
}
