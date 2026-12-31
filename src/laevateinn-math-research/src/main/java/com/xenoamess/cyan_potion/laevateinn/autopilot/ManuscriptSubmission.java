package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;

import java.io.IOException;
import java.util.List;

/** Check a complete reply after resolving the manuscript, without looking up a paper or accepting any evidence. */
final class ManuscriptSubmission {
    private ManuscriptSubmission() {}

    static void validate(int step, JsonNode data) throws IOException {
        if (step != 1 && step != 3) return;
        if (data == null || !data.isObject()) throw new IOException("data 须为本步的 JSON 对象。");
        String title = text(data, "title", "data");
        if (title.contains("\r") || title.contains("\n") || !OpeningStage.english(title))
            throw new IOException("data.title 须为单行英文标题。");
        String body = text(data, "body", "data");
        if (step == 1) {
            String references = openingReferences(data);
            try {
                OpeningStage.manuscript(data, references);
            } catch (ArticleSource.LineError invalid) {
                throw lineError("data", invalid);
            } catch (IOException invalid) {
                throw new IOException("请核对 data.title、data.body 和 prior 书目。" + invalid.getMessage());
            }
        } else {
            optimization(data);
            if (!OpeningStage.english(OptimizeStageProposal.mainText(body))
                    || body.contains("```") || body.contains("~~~"))
                throw new IOException("data.body 须用普通英文段落和 # 至 ### 节标题，不加代码围栏。");
            layout("data", title, body);
        }
    }

    static void layout(String path, String title, String body) throws IOException {
        try {
            ArticleSource.write(title, body);
        } catch (ArticleSource.LineError invalid) {
            throw lineError(path, invalid);
        }
    }

    private static IOException lineError(String path, ArticleSource.LineError failure) {
        String field = failure.editorLine() == 1 ? path + ".title" : path + ".body 第 " + (failure.editorLine() - 1) + " 行";
        String column = failure.column() == 0 ? "" : "第 " + failure.column() + " 列";
        return new IOException(field + column + "的排版格式有误。" + failure.getMessage()
                + "按解码后的字段原文定位，从 1 开始计数。请对照公式命令表改写该处，保留原数学含义。");
    }

    static String openingReferences(JsonNode data) throws IOException {
        for (var field : List.of("channels", "terms", "limits")) OpeningStageSearch.searchField(data, field);
        if (data.hasNonNull("derivative")) OpeningStageSearch.field(data, "derivative");
        var prior = data.path("prior");
        if (!prior.isArray()) throw new IOException(OpeningStageSearch.PRIOR_FORMAT);
        var references = new StringBuilder("# References");
        int i = 0;
        for (var work : prior) {
            String path = "data.prior[" + i + "]";
            if (!work.isObject()) throw new IOException(path + " 须为一个前作对象。");
            String reference;
            try {
                reference = OpeningStageSearch.reference(work);
            } catch (IOException invalid) {
                throw new IOException(path + ".reference 须为包含作者、题名和四位年份的单行书目字符串。");
            }
            for (var field : List.of("locator", "assumptions", "result", "comparison", "relation")) {
                try {
                    OpeningStageSearch.field(work, field);
                } catch (IOException invalid) {
                    throw new IOException(path + "." + field + " 须为非空单行字符串，请核对占位文字及私人信息。");
                }
            }
            OpeningStageSearch.Citation citation;
            try {
                citation = OpeningStageSearch.citation(work, reference);
            } catch (IOException invalid) {
                throw new IOException(path + ".url 或 reference 须提供具体文献的公开 HTTPS 永久链接或 DOI，"
                        + "去掉查询参数和登录信息。书目年份须写在链接外。");
            }
            if (!List.of("covered", "partial", "different").contains(work.get("relation").textValue().strip()))
                throw new IOException(path + ".relation 只能填写 covered、partial 或 different。");
            references.append('\n').append(citation.entry(++i));
        }
        return references.toString();
    }

    private static void optimization(JsonNode data) throws IOException {
        text(data, "binding", "data");
        for (var field : List.of("claim", "support", "before", "after")) text(data, field, "data");
        for (var field : List.of("question", "deferred", "weakness", "impact", "assessment"))
            note(data, field, "data");
        if (!(data.path("journal").isNull() && data.path("route").isNull())) {
            text(data, "journal", "data");
            text(data, "route", "data");
        }
        percent(data, "targetPercent", "data");
        var estimate = data.path("estimate");
        if (!estimate.isNull()) {
            if (!estimate.isObject()) throw new IOException("data.estimate 须为估计对象，无可靠估计时显式填 null。");
            if (percent(estimate, "low", "data.estimate") > percent(estimate, "high", "data.estimate"))
                throw new IOException("data.estimate.low 不能大于 data.estimate.high，请核对区间方向。");
            // A first review of the unedited draft quotes the same passage twice and must
            // reproduce the journal survey verbatim. OptimizeStage checks the full estimate
            // and rejects an unchanged passage as evidence of an actual edit.
            boolean samePassage = data.get("before").equals(data.get("after"));
            for (String field : List.of("basis", "uncertainty")) {
                if (samePassage) text(estimate, field, "data.estimate");
                else note(estimate, field, "data.estimate");
            }
        }
        String stop = text(data, "stop", "data");
        if (!List.of("continue", "target", "exhausted").contains(stop))
            throw new IOException("data.stop 只能填写 continue、target 或 exhausted。");
        if ("exhausted".equals(stop)) {
            var closure = data.path("closure");
            if (!closure.isObject()) throw new IOException("按主线收束时 data.closure 须为排查结果对象。");
            for (var field : List.of("correctness", "originality", "reproducibility", "fit", "reason", "risks"))
                note(closure, field, "data.closure");
            for (var field : List.of("targetUnmet", "noActionableChange")) {
                if (!closure.path(field).isBoolean())
                    throw new IOException("data.closure." + field + " 须为 JSON 布尔值，请据实填写。");
            }
        } else if (data.hasNonNull("closure")) {
            throw new IOException("data.stop 不是 exhausted 时，data.closure 请填 null。");
        }
        if (data.hasNonNull("sources")) {
            var sources = data.path("sources");
            if (!sources.isObject()) throw new IOException("data.sources 须为包含 estimate、policy 和 comparable 的对象。");
            for (var field : List.of("estimate", "policy", "comparable")) {
                var links = sources.path(field);
                if (!links.isArray() || links.valueStream().anyMatch(link -> !link.isTextual() || link.textValue().isBlank()))
                    throw new IOException("data.sources." + field + " 须为网址字符串数组，查无结果时填 []。");
            }
        }
    }

    private static void note(JsonNode object, String field, String path) throws IOException {
        if (text(object, field, path).codePoints().noneMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN))
            throw new IOException(path + "." + field + " 请用中文说明。");
    }

    private static int percent(JsonNode object, String field, String path) throws IOException {
        var number = object.path(field);
        if (!number.isIntegralNumber() || !number.canConvertToInt() || number.intValue() < 0 || number.intValue() > 100)
            throw new IOException(path + "." + field + " 须为 0 到 100 的整数，不写百分号或引号。");
        return number.intValue();
    }

    private static String text(JsonNode object, String field, String path) throws IOException {
        String value = object.path(field).textValue();
        if (value == null || value.isBlank()) throw new IOException(path + "." + field + " 须为非空 JSON 字符串。");
        return value;
    }
}
