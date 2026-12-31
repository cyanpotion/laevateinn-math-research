package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.sources.BibliographySources;

import java.io.IOException;
import java.net.URI;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** A record of the search and the model's comparisons, never a claim that the cited sources were independently read. */
record OpeningStageSearch(String report, String references, int count, boolean covered) {
    static final String NO_MATCH = "主笔在本轮检索范围内未发现匹配前作。检索有局限，不能据此断言首创。";
    static final String NO_PAGES = "本轮没有可核对的公开检索页，请补查后再报告无匹配。";
    static final String PRIOR_FORMAT = "data.prior 须为按引用编号排列的前作对象数组。查无匹配且正文无引用时填 []。";
    private static final Pattern INVALID = Pattern.compile("[\\p{C}\\p{Zl}\\p{Zp}]");
    private static final Pattern YEAR = Pattern.compile("(?<![0-9])[12][0-9]{3}(?![0-9])");
    private static final Pattern ABSENT = Pattern.compile("[\\p{P}\\p{Z}]*暂?无[\\p{P}\\p{Z}]*");
    private static final Pattern EMPTY = Pattern.compile(
            "(?i)[\\p{P}\\p{Z}]*(?:none|null|unknown|n\\h*/\\h*a|todo|tbd|待补|待查|未知|不详|略"
            + "|未核实|未核对|未查阅|待核|未提供|待确认)[\\p{P}\\p{Z}]*");

    static boolean declaresCoverage(JsonNode data) {
        for (var work : data.path("prior")) {
            if ("covered".equalsIgnoreCase(work.path("relation").asText().strip())) return true;
        }
        return false;
    }

    static OpeningStageSearch parse(JsonNode data, LocalDate date, List<String> searchSources) throws IOException {
        return parse(data, date, searchSources, "");
    }

    static OpeningStageSearch parse(JsonNode data, LocalDate date, List<String> searchSources, String collisionTarget)
            throws IOException {
        String channels = searchField(data, "channels");
        String terms = searchField(data, "terms");
        String limits = searchField(data, "limits");
        JsonNode works = data.path("prior");
        if (!works.isArray()) throw new IOException(PRIOR_FORMAT);
        var pages = publicPages(searchSources);
        // An explicit empty comparison is meaningful only alongside an actual, inspectable search.
        if (works.isEmpty() && pages.isEmpty()) throw new IOException(NO_PAGES);
        String domains = pages.keySet().stream().map(page -> URI.create(page).getHost())
                .distinct().collect(Collectors.joining("、"));
        var report = new StringBuilder("# 检索与前作对照\n\n检索日期 ").append(date)
                .append("\n检索范围（客户端回传） ").append(domains.isEmpty() ? "无可用回传" : domains);
        if (!channels.isEmpty() || !terms.isEmpty() || !limits.isEmpty()) {
            report.append("\n主笔补充记录");
            if (!channels.isEmpty()) report.append("\n已查渠道 ").append(channels);
            if (!terms.isEmpty()) report.append("\n检索词与别名 ").append(terms);
            if (!limits.isEmpty()) report.append("\n未查渠道与风险 ").append(limits);
        }
        report.append("\n\n## 本轮检索页来源（客户端回传）\n")
                .append("网址比对保留公开文献参数和定位，隐藏私人查询。网页出现在检索结果中不等于已核实全文。")
                .append("无匹配或无可用回传也不能据此判断是否撞题，请核对原文的假设和结论。\n");
        if (pages.isEmpty()) report.append("无可用回传\n");
        pages.forEach((page, index) -> report.append("检索页 ").append(index).append("  ").append(page).append('\n'));
        if (works.isEmpty()) {
            report.append('\n').append(NO_MATCH).append('\n');
            return new OpeningStageSearch(report.toString(), "# References", 0, false);
        }
        report.append("\n以下前作信息与比较来自模型答复，原文及引用仍需另行核验。\n");
        var unmatched = new StringJoiner("、").setEmptyValue("无");
        var references = new StringBuilder("# References");
        boolean covered = false;
        var seen = new HashSet<URI>();
        int number = 0;
        for (var work : works) {
            var citation = citation(work, reference(work));
            Integer index = null;
            // Same-work links can point to several sections of one page. Do not let a second
            // numbered entry claim the same page with a conflicting coverage decision.
            var current = new HashSet<URI>();
            for (String page : citation.pages()) {
                if (index == null) index = pages.get(page);
                int anchor = page.indexOf('#');
                URI key = URI.create(anchor < 0 ? page : page.substring(0, anchor)).normalize();
                if (current.add(key) && !seen.add(key)) throw new IOException("同一文献请合并成一条，统一引用编号。");
            }
            boolean firstCoverage = !covered;
            String relation = switch (field(work, "relation")) {
                case "covered" -> { covered = true; yield "覆盖核心问题"; }
                case "partial" -> "部分重合";
                case "different" -> "不同";
                default -> throw new IOException("请标明前作对核心问题的覆盖程度。");
            };
            String entry = citation.entry(++number);
            references.append('\n').append(entry);
            if (index == null) unmatched.add("[" + number + "]");
            report.append("\n## ").append(entry)
                    .append("\n检索页对照 ").append(index != null ? "匹配（检索页 " + index + "）"
                            : pages.isEmpty() ? "无可用回传" : "无匹配")
                    .append("\n原文定位 ").append(field(work, "locator"))
                    .append("\n假设 ").append(field(work, "assumptions"))
                    .append("\n结论 ").append(field(work, "result"))
                    .append("\n覆盖关系 ").append(relation)
                    .append("\n与目标的比较 ");
            // Keep the failed derivative in the hashed comparison, never as an adopted goal.
            if (firstCoverage && covered && !collisionTarget.isEmpty()) {
                report.append("本轮衍生目标为「").append(collisionTarget).append("」。");
            }
            report.append(field(work, "comparison")).append('\n');
        }
        report.append("\n未匹配编号 ").append(unmatched).append('\n');
        return new OpeningStageSearch(report.toString(), references.toString(), number, covered);
    }

    static String reference(JsonNode work) throws IOException {
        String reference = field(work, "reference");
        if (!YEAR.matcher(reference).find() || reference.codePoints().noneMatch(Character::isLetter))
            throw new IOException("请补全前作书目中的作者、题名和年份。");
        return reference;
    }

    record Citation(String description, List<String> pages) {
        String entry(int number) { return "[" + number + "] " + description; }
    }

    static Citation citation(JsonNode work, String reference) throws IOException {
        String description = reference;
        if (work.hasNonNull("url")) {
            String url = field(work, "url");
            publication(url);
            description += " " + url;
        }
        var sources = BibliographySources.parse(description);
        if (!sources.dated()) throw new IOException("请补全前作书目中的作者、题名和年份。");
        var pages = new LinkedHashSet<String>();
        for (String url : sources.candidates()) pages.add(publication(url));
        return new Citation(description, List.copyOf(pages));
    }

    // Only transport metadata can populate this index. Do not echo rejected addresses or read model-added fields.
    private static Map<String, Integer> publicPages(List<String> sources) {
        var pages = new LinkedHashMap<String, Integer>();
        for (String raw : sources) {
            ResponsesClient.publicPage(raw).ifPresent(page -> pages.putIfAbsent(page, pages.size() + 1));
        }
        return pages;
    }

    // Some replies list search details as separate strings. Only these three descriptive
    // fields may be joined. Never flatten a publication, source URL or manuscript field.
    static String searchField(JsonNode data, String key) throws IOException {
        JsonNode items = data.path(key);
        if (items.isMissingNode() || items.isNull()) return "";
        if (!items.isArray()) return field(data, key);
        if (items.isEmpty()) throw invalidField(key);
        var joined = new StringJoiner("、");
        for (var item : items) {
            if (!item.isTextual() || INVALID.matcher(item.textValue()).find()) throw invalidField(key);
            String part = checked(item.textValue().strip(), key);
            if (items.size() > 1 && ABSENT.matcher(part).matches()) throw invalidField(key);
            joined.add(part);
        }
        return checked(joined.toString(), key);
    }

    static String field(JsonNode object, String key) throws IOException {
        JsonNode node = object.path(key);
        return checked(node.isTextual() ? node.textValue().strip() : "", key);
    }

    private static String checked(String value, String key) throws IOException {
        // An explicit negative answer about assumptions is different from missing evidence.
        boolean noAssumptions = key.equals("assumptions") && value.equals("无");
        if (value.isBlank() || INVALID.matcher(value).find()
                || value.codePoints().noneMatch(Character::isLetterOrDigit)
                || EMPTY.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC)).matches()
                || !key.equals("limits") && !noAssumptions && ABSENT.matcher(value).matches()) {
            throw invalidField(key);
        }
        OutboundMaterial.check(value, true);
        return value;
    }

    private static IOException invalidField(String key) {
        return new IOException("请核对开题资料的 " + key + " 栏，须用一行实质内容填写。");
    }

    // No link is requested by this parser. Never put a signed or credential-bearing address into the paper.
    static String publication(String text) throws IOException {
        URI uri;
        try {
            uri = URI.create(text);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("前作文献地址格式有误。");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equals(uri.getScheme()) || !host.contains(".") || host.endsWith(".")
                || host.endsWith(".localhost") || host.endsWith(".local") || host.matches("[0-9.]+")
                || uri.getPort() != -1 || uri.getUserInfo() != null || uri.getRawQuery() != null
                || text.contains("@") || uri.getPath().length() < 2) {
            throw new IOException("请提供具体文献的公开 HTTPS 永久链接，去除登录信息、跟踪参数和临时授权。");
        }
        return ResponsesClient.publicPage(text)
                .orElseThrow(() -> new IOException("请核对前作网址，仅可使用不含私人信息的公开文献链接。"));
    }
}
