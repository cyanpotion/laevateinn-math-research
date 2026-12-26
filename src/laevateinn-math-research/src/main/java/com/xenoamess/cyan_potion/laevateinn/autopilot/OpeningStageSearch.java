package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.net.URI;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** A record of the search and the model's comparisons, never a claim that the cited sources were independently read. */
record OpeningStageSearch(String report, String references, int count, boolean covered) {
    private static final Pattern INVALID = Pattern.compile("[\\p{C}\\p{Zl}\\p{Zp}]");
    private static final Pattern YEAR = Pattern.compile("(?<![0-9])[12][0-9]{3}(?![0-9])");
    private static final Set<String> EMPTY = Set.of("none", "unknown", "n/a", "todo", "tbd", "待补", "待查", "未知",
            "略", "未核实", "未核对", "未查阅", "待核", "未提供", "待确认");

    static OpeningStageSearch parse(JsonNode data, LocalDate date) throws IOException {
        String channels = field(data, "channels");
        String terms = field(data, "terms");
        String limits = field(data, "limits");
        JsonNode works = data.path("prior");
        if (!works.isArray() || works.isEmpty() || works.size() > 100) {
            throw new IOException("请列出最强前作及其他引用文献，每篇注明原文位置和适用范围。");
        }
        var report = new StringBuilder("# 检索与前作对照\n\n检索日期 ").append(date)
                .append("\n已查渠道 ").append(channels).append("\n检索词与别名 ").append(terms)
                .append("\n未查渠道与风险 ").append(limits)
                .append("\n\n以下对照来自本轮联网检索答复，原文及引用仍需另行核验。\n");
        var references = new StringBuilder("# References");
        boolean covered = false;
        var seen = new HashSet<URI>();
        int number = 0;
        for (var work : works) {
            String reference = field(work, "reference");
            String url = field(work, "url");
            if (!YEAR.matcher(reference).find() || reference.codePoints().noneMatch(Character::isLetter)) {
                throw new IOException("请补全前作书目中的作者、题名和年份。");
            }
            if (!seen.add(publication(url))) throw new IOException("同一文献请合并成一条，统一引用编号。");
            String relation = switch (field(work, "relation")) {
                case "covered" -> { covered = true; yield "覆盖核心问题"; }
                case "partial" -> "部分重合";
                case "different" -> "不同";
                default -> throw new IOException("请标明前作对核心问题的覆盖程度。");
            };
            String entry = "[" + (++number) + "] " + reference + " " + url;
            references.append('\n').append(entry);
            report.append("\n## ").append(entry)
                    .append("\n原文定位 ").append(field(work, "locator"))
                    .append("\n假设 ").append(field(work, "assumptions"))
                    .append("\n结论 ").append(field(work, "result"))
                    .append("\n覆盖关系 ").append(relation)
                    .append("\n与目标的比较 ").append(field(work, "comparison")).append('\n');
        }
        return new OpeningStageSearch(report.toString(), references.toString(), number, covered);
    }

    static String field(JsonNode object, String key) throws IOException {
        JsonNode node = object.path(key);
        String value = node.isTextual() ? node.textValue().strip() : "";
        if (value.isBlank() || value.length() > 1500 || INVALID.matcher(value).find()
                || value.codePoints().noneMatch(Character::isLetterOrDigit)
                || EMPTY.contains(value.toLowerCase(Locale.ROOT))) {
            throw new IOException("请核对开题资料的 " + key + " 栏，须用一行实质内容填写。");
        }
        OutboundMaterial.check(value, true);
        return value;
    }

    // No link is requested by this parser. Never put a signed or credential-bearing address into the paper.
    private static URI publication(String text) throws IOException {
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
        return uri.normalize();
    }
}
