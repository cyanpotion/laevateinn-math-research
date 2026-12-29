package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;

import java.io.IOException;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** The revised article stays in the edition archive. Only the verified comparison enters the report. */
record OptimizeStageProposal(Notebook.Draft draft, Comparison comparison, boolean coordinatorApproved) {
    record Estimate(int low, int high, String basis, String uncertainty) {}
    record Closure(String correctness, String originality, String reproducibility, String fit,
                   String reason, String risks, boolean targetUnmet, boolean noActionableChange) {}
    record Comparison(String question, String claim, String support, String deferred, String weakness,
                      String before, String after, String impact, String assessment, Estimate estimate,
                      String stop, Closure closure) {}

    private static final Pattern INSUFFICIENT = Pattern.compile(
            "无法(?:可靠|合理)?估计|无法判断|未查明|无可靠依据|(?:没有|缺乏|缺少)(?:可靠|充分)?依据|依据不足|未知|不详|"
                    + "(?:评分|分数|全刊录用率|总体录用率)(?:直接)?(?:折算|换算|转换)");
    private static final Pattern ACTIONABLE = Pattern.compile(
            "(?:仍|尚|还)(?:然)?(?:需|待)(?:要)?(?:修|改|重写|补|证明|核实|澄清|解决)|"
                    + "(?:仍|还|尚)有(?:可执行的|实质性?的?)?(?:改进空间|改进建议|证明缺口)");
    private static final Pattern PRIOR_CLAUSE = Pattern.compile(
            "(?:^|[,;。!?\\n])\\h*(?:修订前|修改前|改稿前|原稿|上轮|上一轮|旧稿)[^,;。!?\\n]*?"
            + "(?=$|[,;。!?\\n]|但|当前|现在|本轮|本版|修订后|修改后)");
    private static final Pattern PLACEHOLDER = Pattern.compile(
            "(?i)\\b(?:TODO|TBD|FIXME)\\b|待填|待补|^\\s*(?:无|略|同上|不详|未知|不适用)[。！]?\\s*$");
    private static final Pattern CHINESE = Pattern.compile("\\p{IsHan}");
    private static final Pattern ENGLISH = Pattern.compile("[A-Za-z]{2,}");
    private static final Pattern REFERENCES = Pattern.compile("(?im)^\\h*# References\\h*$");

    static OptimizeStageProposal read(JsonNode data, String binding, JournalStage.FirstChoice choice, int target)
            throws IOException {
        return read(data, binding, choice, target, false);
    }

    // Approval comes from the current coordinator delivery, never from a field in the archived comparison.
    static OptimizeStageProposal read(JsonNode data, String binding, JournalStage.FirstChoice choice, int target,
                                      boolean approved) throws IOException {
        require(data != null && data.isObject() && binding.equals(data.path("binding").textValue())
                && (choice == null ? data.path("journal").isNull() && data.path("route").isNull()
                        : choice.journal().equals(data.path("journal").textValue())
                                && choice.route().equals(data.path("route").textValue()))
                && percent(data, "targetPercent") == target, "首投、稿件或目标有变，请按当前资料重新评估。");
        var fields = new Fields(data, approved);
        String title = fields.text("title");
        String body = fields.text("body");
        String content = mainText(body);
        require(english(title) && english(content) && !body.contains("```") && !body.contains("~~~"), "请提交完整的英文标题与正文。");
        String claim = fields.anchor("claim", content);
        String support = fields.anchor("support", content);
        require(!excerptKey(claim, approved).equals(excerptKey(support, approved)), "请分别提供正文中的核心结论和支撑证据。");
        String after = fields.anchor("after", content);
        String before = fields.text("before");
        String stop = fields.text("stop");
        require(List.of("continue", "target", "exhausted").contains(stop), "请说明继续改稿、同刊达标或主线收束。");
        var estimate = estimate(data.path("estimate"), approved);
        require(estimate == null || choice != null && choice.low() >= 0 && choice.low() <= choice.high()
                        && choice.high() <= 100 && !choice.basis().isBlank() && !choice.uncertainty().isBlank(),
                "首投资料缺少本稿估计依据，请保留未知或补充首投核查。");
        var conclusion = data.path("closure");
        Closure closure = null;
        if ("exhausted".equals(stop)) {
            require(conclusion.isObject() && yes(conclusion, "targetUnmet") && yes(conclusion, "noActionableChange"),
                    "收束须明确未达目标且没有可执行的实质改进。");
            var notes = new Fields(conclusion, approved);
            closure = new Closure(notes.note("correctness"), notes.note("originality"),
                    notes.note("reproducibility"), notes.note("fit"), notes.note("reason"),
                    notes.note("risks"), true, true);
            if (!approved) {
                var points = new HashSet<String>();
                for (var point : List.of(closure.correctness(), closure.originality(), closure.reproducibility(),
                        closure.fit(), closure.reason(), closure.risks())) {
                    require(!ACTIONABLE.matcher(normalized(point)).find(), "排查中仍有可执行的改进，不能按主线收束。");
                    require(points.add(normalized(point)), "请分别说明各项排查结果、停止依据和剩余风险。");
                }
            }
            require(estimate == null || estimate.low() < target, "估计已达标，不能同时声称主线收束且未达目标。");
        } else {
            require(conclusion.isNull() || conclusion.isMissingNode(), "未按主线收束时请勿填写收束结论。");
        }
        String assessment = fields.note("assessment");
        if (!approved && estimate != null) {
            require(!assessment.matches("(?s).*(?:本稿|本篇|本轮|当前|现阶段)(?:的录用率|的录用概率|录用率|录用概率)?"
                            + "(?:仍然?|尚|还)?(?:无法(?:可靠|合理)?估计|没有可靠依据|依据不足).*"),
                    "本轮说明与数字估计矛盾。无法估计时请将 estimate 填为 null，并保留风险。");
        }
        var comparison = new Comparison(fields.note("question"), claim, support, fields.note("deferred"),
                fields.note("weakness"), before, after, fields.note("impact"), assessment,
                estimate, stop, closure);
        return new OptimizeStageProposal(new Notebook.Draft(title, body), comparison, approved);
    }

    // The caller has matched the whole article. read() already verified the after quote against it.
    void verifyReview(Estimate currentEstimate, int target) throws IOException {
        require(comparison.before().equals(comparison.after()), "未改稿时请在前后两处引用同一段现有论证。");
        // A fresh search may invalidate the survey sample. Keep the prior range in the report
        // and allow the coordinator to withdraw it only for a fully documented main-line closure.
        boolean withdrawn = coordinatorApproved && currentEstimate != null && comparison.estimate() == null
                && comparison.closure() != null;
        require(withdrawn || Objects.equals(currentEstimate, comparison.estimate()),
                "未改稿时须原样沿用本版首投估计。若原估计已失去依据，本轮自评通过后可撤回估计，按主线收束。");
        require(ending(target) != null, "本版尚无同刊达标或主线收束的充分依据，请继续优化。");
        // With no edit the original weakness still applies, including clauses about the original text.
        if (!coordinatorApproved) {
            for (var note : List.of(comparison.weakness(), comparison.impact(), comparison.assessment())) {
                require(!ACTIONABLE.matcher(normalized(note)).find(), "本稿仍有可执行的实质改进，请先修订论证。");
            }
        }
        ReferenceStageInventory.checkStructure(draft.body());
    }

    // Retrying the evaluation of a real, already archived change is allowed. Such a retry cannot
    // increase the estimated odds without a new manuscript or erase a known source of uncertainty.
    void verifyChange(Notebook.Draft original, Comparison replay) throws IOException {
        String before = comparison.before();
        String after = comparison.after();
        if (!coordinatorApproved) {
            for (String part : List.of("# Abstract", "# Introduction", "Proof", "# References")) {
                require(!original.body().contains(part) || draft.body().contains(part), "请保留论文的摘要、引言、证明和书目。");
            }
        }
        ReferenceStageInventory.preserveStructure(original.body(), draft.body());
        require(mainText(original.body()).contains(before) && (coordinatorApproved || quoteFormat(before)),
                "修订前的证据须取自原稿正文中的连续原文。");
        require(!excerptKey(original.body(), coordinatorApproved).contains(excerptKey(after, coordinatorApproved)),
                "请实际改进正文并标出本次新增或改写的论证。");
        if (replay != null) {
            // A withdrawn estimate is not a new numeric estimate. Keep the previous range in
            // the archived comparison and allow only a fully supported main-line closure.
            boolean withdrawn = comparison.estimate() == null && comparison.closure() != null
                    && (coordinatorApproved || !normalized(comparison.assessment()).equals(normalized(replay.assessment())));
            require(replay.before().equals(before) && replay.after().equals(after)
                    && (withdrawn || Objects.equals(replay.estimate(), comparison.estimate()))
                    && !"continue".equals(comparison.stop()), "复核已有修订时不得改变已核对的原文或抬高数字。");
        }
    }

    Check ending(int target) {
        // Preserve the verified edit for the next round even if its stated conclusion conflicts
        // with the comparison. The original weakness and deliberately deferred side topics do
        // not by themselves imply that the current argument needs further work.
        if (!coordinatorApproved) {
            for (var note : List.of(comparison.impact(), comparison.assessment())) {
                var current = PRIOR_CLAUSE.matcher(Normalizer.normalize(note, Normalizer.Form.NFKC)).replaceAll(" ");
                if (ACTIONABLE.matcher(normalized(current)).find()) return null;
            }
            if (comparison.closure() == null && (StepReport.reportsMissedTarget(comparison.assessment())
                    || StepReport.reportsMissedTarget(comparison.impact()))) return null;
        }
        if (comparison.closure() != null) return Check.EXHAUSTED;
        Estimate estimate = comparison.estimate();
        return "target".equals(comparison.stop()) && estimate != null && estimate.low() >= target ? Check.TARGET : null;
    }

    private static Estimate estimate(JsonNode value, boolean approved) throws IOException {
        if (value.isNull()) return null;
        require(value.isObject(), "请明确填写本稿估计，依据不足时填写 null。");
        int low = percent(value, "low");
        int high = percent(value, "high");
        var fields = new Fields(value, approved);
        String basis = fields.note("basis");
        String uncertainty = fields.note("uncertainty");
        String evidence = OptimizeStageSearchReport.withoutLinks(basis).strip();
        String risks = OptimizeStageSearchReport.withoutLinks(uncertainty);
        boolean documented = approved
                ? evidence.codePoints().anyMatch(Character::isLetterOrDigit) && risks.codePoints().anyMatch(Character::isLetterOrDigit)
                : noteFormat(evidence) && !INSUFFICIENT.matcher(evidence).find() && !PLACEHOLDER.matcher(evidence).find();
        require(low <= high && documented && !normalized(evidence).equals(normalized(risks)),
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

    static boolean quoteFormat(String quote) {
        return english(quote) && normalized(quote).length() >= 8;
    }

    static boolean noteFormat(String value) {
        return CHINESE.matcher(value).find() && normalized(value).length() >= 4;
    }

    private record Fields(JsonNode data, boolean approved) {
        String anchor(String key, String body) throws IOException {
            String quote = text(key);
            require((approved || quoteFormat(quote)) && body.contains(quote),
                    "结论、支撑证据和改后论证须逐字引用新稿中的连续原文。");
            return quote;
        }

        String note(String key) throws IOException {
            String value = text(key);
            require(approved || noteFormat(value), "请用中文具体说明本轮的分析依据。");
            return value;
        }

        String text(String key) throws IOException {
            String value = data.path(key).textValue();
            require(value != null && !value.isBlank() && (approved || !PLACEHOLDER.matcher(value).find()),
                    "请按本轮格式补齐有效材料，不能留下占位文字。");
            OutboundMaterial.check(value, true);
            return value;
        }
    }

    static String mainText(String body) {
        var heading = REFERENCES.matcher(body);
        return heading.find() ? body.substring(0, heading.start()) : body;
    }

    // Whitespace alone is not an edit. Preserve case, decimal points and mathematical operators.
    private static String excerptKey(String value, boolean approved) {
        return approved ? ReviewStage.withoutWhitespace(value) : normalized(value);
    }

    private static boolean english(String value) {
        return ENGLISH.matcher(value).find() && !CHINESE.matcher(value).find();
    }

    private static String normalized(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{Z}\\p{C}\\s.,!?:;#*]", "");
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalArgumentException(reason);
    }

    @Override public String toString() { return "OptimizeStageProposal[article]"; }
}
