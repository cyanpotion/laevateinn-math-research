package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** The revised article stays in the edition archive. Only the verified comparison enters the report. */
record OptimizeStageProposal(Notebook.Draft draft, Comparison comparison) {
    record Estimate(int low, int high, String basis, String uncertainty) {}
    record Closure(String correctness, String originality, String reproducibility, String fit,
                   String reason, String risks, boolean targetUnmet, boolean noActionableChange) {}
    record Comparison(String question, String claim, String support, String deferred, String weakness,
                      String before, String after, String impact, String assessment, Estimate estimate,
                      String stop, Closure closure) {}

    private static final Pattern CHINESE = Pattern.compile("\\p{IsHan}");
    private static final Pattern ENGLISH = Pattern.compile("[A-Za-z]{2,}");
    private static final Pattern REFERENCES = Pattern.compile("(?im)^\\h*# References\\h*$");

    static OptimizeStageProposal read(JsonNode data, String binding, JournalStage.FirstChoice choice, int target)
            throws IOException {
        require(data != null && data.isObject() && binding.equals(data.path("binding").textValue())
                && (choice == null ? data.path("journal").isNull() && data.path("route").isNull()
                        : choice.journal().equals(data.path("journal").textValue())
                                && choice.route().equals(data.path("route").textValue()))
                && percent(data, "targetPercent") == target, "首投、稿件或目标有变，请按当前资料重新评估。");
        var fields = new Fields(data);
        String title = fields.text("title");
        String body = fields.text("body");
        String content = mainText(body);
        require(english(title) && english(content) && !body.contains("```") && !body.contains("~~~"), "请提交完整的英文标题与正文。");
        require(missingExcerpts(data).isEmpty(), "结论、支撑证据和改后论证须逐字引用新稿中的连续原文。");
        String claim = fields.text("claim");
        String support = fields.text("support");
        require(!ReviewStage.withoutWhitespace(claim).equals(ReviewStage.withoutWhitespace(support)),
                "请分别提供正文中的核心结论和支撑证据。");
        String after = fields.text("after");
        String before = fields.text("before");
        String stop = fields.text("stop");
        require(List.of("continue", "target", "exhausted").contains(stop), "请说明继续改稿、同刊达标或主线收束。");
        var estimate = estimate(data.path("estimate"));
        require(estimate == null || choice != null && choice.low() >= 0 && choice.low() <= choice.high()
                        && choice.high() <= 100 && !choice.basis().isBlank() && !choice.uncertainty().isBlank(),
                "首投资料缺少本稿估计依据，请保留未知或补充首投核查。");
        var conclusion = data.path("closure");
        Closure closure = null;
        if ("exhausted".equals(stop)) {
            require(conclusion.isObject() && yes(conclusion, "targetUnmet") && yes(conclusion, "noActionableChange"),
                    "收束须明确未达目标且没有可执行的实质改进。");
            var notes = new Fields(conclusion);
            closure = new Closure(notes.text("correctness"), notes.text("originality"),
                    notes.text("reproducibility"), notes.text("fit"), notes.text("reason"),
                    notes.text("risks"), true, true);
            require(estimate == null || estimate.low() < target, "估计已达标，不能同时声称主线收束且未达目标。");
        } else {
            require(conclusion.isNull() || conclusion.isMissingNode(), "未按主线收束时请勿填写收束结论。");
        }
        String assessment = fields.text("assessment");
        var comparison = new Comparison(fields.text("question"), claim, support, fields.text("deferred"),
                fields.text("weakness"), before, after, fields.text("impact"), assessment,
                estimate, stop, closure);
        return new OptimizeStageProposal(new Notebook.Draft(title, body), comparison);
    }

    // The caller has matched the whole article. read() already verified the after quote against it.
    void verifyReview(Estimate currentEstimate, int target) throws IOException {
        require(comparison.before().equals(comparison.after()), "未改稿时请在前后两处引用同一段现有论证。");
        // A fresh search may invalidate the survey sample. Keep the prior range in the report
        // and allow the coordinator to withdraw it only for a fully documented main-line closure.
        boolean withdrawn = currentEstimate != null && comparison.estimate() == null
                && comparison.closure() != null;
        require(withdrawn || Objects.equals(currentEstimate, comparison.estimate()),
                "未改稿时须原样沿用本版首投估计。若原估计已失去依据，本轮自评通过后可撤回估计，按主线收束。");
        require(ending(target) != null, "本版尚无同刊达标或主线收束的充分依据，请继续优化。");
        ReferenceStageInventory.checkStructure(draft.body());
    }

    // Retrying the evaluation of a real, already archived change is allowed. Such a retry cannot
    // increase the estimated odds without a new manuscript or erase a known source of uncertainty.
    void verifyChange(Notebook.Draft original, Comparison replay) throws IOException {
        String before = comparison.before();
        String after = comparison.after();
        ReferenceStageInventory.preserveStructure(original.body(), draft.body());
        require(mainText(original.body()).contains(before),
                "修订前的证据须取自原稿正文中的连续原文。");
        require(!ReviewStage.withoutWhitespace(original.body()).contains(ReviewStage.withoutWhitespace(after)),
                "请实际改进正文并标出本次新增或改写的论证。");
        if (replay != null) {
            // A withdrawn estimate is not a new numeric estimate. Keep the previous range in
            // the archived comparison and allow only a fully supported main-line closure.
            boolean withdrawn = comparison.estimate() == null && comparison.closure() != null;
            require(replay.before().equals(before) && replay.after().equals(after)
                    && (withdrawn || Objects.equals(replay.estimate(), comparison.estimate()))
                    && !"continue".equals(comparison.stop()), "复核已有修订时不得改变已核对的原文或抬高数字。");
        }
    }

    Check ending(int target) {
        if (comparison.closure() != null) return Check.EXHAUSTED;
        Estimate estimate = comparison.estimate();
        return "target".equals(comparison.stop()) && estimate != null && estimate.low() >= target ? Check.TARGET : null;
    }

    private static Estimate estimate(JsonNode value) throws IOException {
        if (value.isNull()) return null;
        require(value.isObject(), "请明确填写本稿估计，依据不足时填写 null。");
        int low = percent(value, "low");
        int high = percent(value, "high");
        var fields = new Fields(value);
        String basis = fields.text("basis");
        String uncertainty = fields.text("uncertainty");
        String evidence = OptimizeStageSearchReport.withoutLinks(basis).strip();
        String risks = OptimizeStageSearchReport.withoutLinks(uncertainty);
        require(low <= high && evidence.codePoints().anyMatch(Character::isLetterOrDigit)
                        && risks.codePoints().anyMatch(Character::isLetterOrDigit)
                        && !ReviewStage.withoutWhitespace(evidence).equals(ReviewStage.withoutWhitespace(risks)),
                "请核对估计区间及本稿依据，缺少依据时不得填写概率。");
        return new Estimate(low, high, basis, uncertainty);
    }

    private static int percent(JsonNode data, String key) {
        var value = data.path(key);
        require(value.isIntegralNumber() && value.canConvertToInt() && value.intValue() >= 0 && value.intValue() <= 100,
                "录用估计和目标须为 0 至 100 的整数百分比。");
        return value.intValue();
    }

    private static boolean yes(JsonNode data, String key) {
        return data.path(key).isBoolean() && data.path(key).booleanValue();
    }

    // Called on the resolved submission. The previous edition and the meaning of the
    // excerpts are deliberately outside this check and still require the stage review.
    static List<String> missingExcerpts(JsonNode data) {
        String body = mainText(data.path("body").asText(""));
        return List.of("claim", "support", "after").stream().filter(key -> {
            String quote = data.path(key).textValue();
            return quote == null || quote.isBlank() || !body.contains(quote);
        }).map(key -> "data." + key).toList();
    }

    private record Fields(JsonNode data) {
        String text(String key) throws IOException {
            String value = data.path(key).textValue();
            require(value != null && !value.isBlank(),
                    "请按本轮格式补齐非空文字。");
            OutboundMaterial.check(value, true);
            return value;
        }
    }

    static String mainText(String body) {
        var heading = REFERENCES.matcher(body);
        return heading.find() ? body.substring(0, heading.start()) : body;
    }

    private static boolean english(String value) {
        return ENGLISH.matcher(value).find() && !CHINESE.matcher(value).find();
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalArgumentException(reason);
    }

    @Override public String toString() { return "OptimizeStageProposal[article]"; }
}
