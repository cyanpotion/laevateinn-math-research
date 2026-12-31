package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Source;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.SelectionChanged;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Slot;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.Tier;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueFieldIssue;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.journalKey;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Step two. Search is attested by the transport. The local planner alone chooses and reserves a route. */
public final class JournalStage implements Stage {
    static final String FILE = "research/journal/first-choice.json";
    private static final String SOURCES_MARKER = "#sources=";
    private static final String REPORTED_BLOCK = "莱雯婷报告选刊受阻，本轮未登记首投。请查看报告中的原因和恢复条件。";
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES).build();
    static final List<String> FIELDS = List.of("期刊", "路线", "级别", "分区体系", "学科", "分区版本",
            "分区", "匹配", "理由", "AI研究", "AI写作", "AI披露", "AI署名", "AI代投", "名额", "冷却天数",
            "冷却适用", "触发条件", "开放获取", "费用", "币种", "本稿录用区间", "不确定性");
    // Keep model decisions attached to their own evidence, outside the player's editable form.
    static final List<String> REVIEW_FIELDS = List.of("条款支持", "费用有据", "可预留");
    static final List<String> SOURCES = List.of("分区来源", "同类成果来源", "AI研究来源", "AI写作来源",
            "AI披露来源", "AI署名来源", "AI代投来源", "名额来源", "冷却来源", "费用来源", "录用估计来源");
    static final Set<String> ROUTE_KEYS = java.util.stream.Stream.of(FIELDS, REVIEW_FIELDS, SOURCES, List.of("别名", "ISSN"))
            .flatMap(List::stream).collect(Collectors.toUnmodifiableSet());
    static final String ROW_PREFIX = "第 [1-9][0-9]{0,8} 条的";
    private static final String REVIEW_NOTICE = "未获确认，请重新审阅该路线的条款与费用证据。";
    private static final Pattern REVIEW_GAP = Pattern.compile(ROW_PREFIX + "(?:"
            + String.join("|", REVIEW_FIELDS) + ")" + REVIEW_NOTICE);
    private static final String CHANGED = "登记期间名额、费用或路线发生变化。请重新核对本版候选。未自动改投其他期刊。";
    private static final Pattern FIELD_WARNING = Pattern.compile(ROW_PREFIX + "(?:"
            + ROUTE_KEYS.stream().map(Pattern::quote).collect(Collectors.joining("|")) + ")含(?:"
            + Arrays.stream(VenueFieldIssue.values()).map(issue -> Pattern.quote(issue.label()))
                    .collect(Collectors.joining("|")) + ")。");

    /** Recognize the two exact local messages without rewriting a saved report or draft. */
    public static boolean isReportedBlock(String text) {
        return REPORTED_BLOCK.equals(text) || "博士报告选刊受阻，本轮未登记首投。请查看报告中的原因和恢复条件。".equals(text);
    }

    public static boolean isFieldWarning(String text) {
        return text != null && FIELD_WARNING.matcher(text).matches();
    }

    public static boolean isReviewWarning(String text) {
        return text != null && (CHANGED.equals(text) || REVIEW_GAP.matcher(text).matches());
    }

    /** An estimate of -1 means a documented search yielded no supportable manuscript-specific range. */
    public record FirstChoice(String journal, String route, String division, int low, int high, String basis,
                              String uncertainty, String revision) {
        @Override public String toString() { return "FirstChoice[首投建议]"; }

        static FirstChoice unverified(String journal, String route, String division, String revision) {
            return new FirstChoice(journal, route, division, -1, -1, "本机没有有效的本稿估计依据", "无法估计", revision);
        }
    }

    private record Archive(int edition, String revision, String attempt, String rules, String slot,
                           String generation, boolean generated,
                           JsonNode data, FirstChoice selected, int projectLimit, int occupied, List<String> risks) {}

    @Override public String format(boolean independent) {
        return """
                实际联网检索并打开各刊当前作者指南、AI 政策、收费页、分区依据及同类工作。仅查公开资料，
                不发送稿件，不投稿，不付费。优先核对玩家指定路线。按玩家偏好、学术适配度和核查证据排列 routes。
                冲刺、主投、备选三档各选一本不同期刊。同刊的别名、不同发表路线只算一本。
                三档都优先寻找仍接收此类新稿、适合实际 AI 用法且费用可核实的期刊。遇到停收或条款不支持的期刊时，
                保留排除依据，继续从全表和公开检索中寻找可投的替代刊。不要用停收刊凑足三档就结束调查。
                查证后确实缺少可行替代时，在 summary 说明查过哪些选择、哪一档暂无推荐。仅作比较的路线不得预留。
                data 的业务字段为 routes 数组，至少 3 个期刊路线对象。每条路线的字段值均为单行字符串，数字也要加引号。每条必填字段如下。
                %s
                级别填冲刺、主投或备选，匹配与开放获取填是或否。理由须结合本稿贡献和近期同类成果，列入一区时注明例外理由。
                期刊只填正式刊名，路线只填路线名（如普通讲解文章），分区只填一区、二区、三区、四区等分区标签。
                不要在标签里放网址、费用、备注或出处。费用和来源须分别填入对应字段。
                可另填别名、ISSN，多项以 | 分隔，不重复或留空项。未知时省略这两个可选字段。
                五项 AI 政策分别填允许、要求、禁止或未知。实际使用 AI 研究和写作，禁止替玩家排除该事实。
                核对期刊及适用的出版商政策原文，在「AI研究来源」和「AI写作来源」分别写明适用范围和限制。
                若条款仅允许语言润色，不得推定允许 AI 辅助研究或实质写作。明文禁止本稿用法填「禁止」，未查明填「未知」。
                在「AI披露来源」和「AI署名来源」中说明如何披露、署名限制及人类作者对核实内容和引用承担的责任。
                summary 请分清本轮选刊结论与将来投稿时的作者义务。匿名、披露、签署等准备工作写入对应路线的条款说明。
                如实报告选刊本身的障碍和缺口，不代作者声明已履责。
                名额、冷却天数为非负整数或未知，未知不能写零。冷却适用填是、否或未知，触发条件注明拒稿日、投稿日等。
                「名额」只填同刊同时在审的稿件数上限，不得用每位作者在滚动期内的投稿次数替代。
                仅有滚动限额时，「名额」填「未知」，在「名额来源」写明适用对象、滚动周期和投稿次数上限。
                若期刊规定拒稿后不得重投，在「冷却来源」写明禁令及适用条件，不得折算为冷却天数。
                费用填新增必付费用上限或未知，金额只填非负数，整数部分至多 12 位，小数至多 4 位。免费填 0。
                币种用三位字母。费用和币种都未查明时，两项都填「未知」，该路线仅作比较。不能替玩家填写起算日期、预算或更改首投。
                每条路线另必填「条款支持」「费用有据」「可预留」，各填是或否。逐条对照本稿、原文、费用来源和 summary 作判断。
                当该刊该路线的稿型、投稿及 AI 条款支持本稿按实际用法规划首投时，条款支持填是。区分未来作者义务与本轮障碍。
                当本条费用来源足以支持该路线的新增必付上限或免费结论时，费用有据填是。普通路线明确免费时，可选开放获取另收费不影响本条。
                免 APC 仍须核对其他必付费。证据不足或上限未查明时，费用填未知，费用有据和可预留均填否。无需查齐其他可选路线的报价。
                前两项均为是且确认可为本稿登记该路线的计划名额，可预留才填是。不得把另一条路线的证据用于本条。
                不适用或存疑的路线可以保留作比较。首选费用缺证或请勿预留时，明确填否并在 gaps 说明缺口，改报 INCOMPLETE。
                本稿录用区间填整数百分比区间如 20-35。无依据时本稿录用区间填「无法估计」。说明不确定性，不得由期刊总体录用率或评分换算。
                将「未查明」写在来源的核查结果中。未查明的 AI 政策、名额、冷却天数、冷却适用、触发条件和费用填「未知」。
                另逐项必填以下来源，不得以单个笼统来源替代。
                %s
                每项格式为 公开网址 | 条款定位与核查结果 | 核查日 | 有效至。日期用 YYYY-MM-DD，核查日按本机时区填写本轮实际查证的日期。
                来源未公布截止日时，第四栏填「未注明」。无需向玩家索取日期，禁止猜测或把核查日当作截止日。
                跨过午夜时，保留各条实际核查日。若条款已过期或未注明截止日且核查日已过，请重新核实，不要只改日期。
                使用公开文章或政策页的原始网址。条款只用单行纯文字概括，不复制网页格式、隐形字符或联系资料。
                描述作者义务时只写角色与责任，不列个人标识、联系字段、登录信息、投稿编号或本地路径。
                查无明文时保留检索范围和风险。录用估计来源要解释本稿相对同类论文的依据或无法估计的原因。
                """.formatted(String.join("、", FIELDS), String.join("、", SOURCES));
    }

    @Override public String format(Context context, boolean independent) {
        String contract = format(independent);
        var run = context.run();
        var current = run.pending();
        var events = run.history();
        if (independent || run.step() != 2 || current == null || events.size() < 3
                || events.getLast().action() != ResearchRun.Action.DISPATCH) return contract;
        var event = events.get(events.size() - 2);
        var previous = event.attempt();
        var report = event.report();
        if (event.action() != ResearchRun.Action.RETRY || event.step() != 2 || previous == null
                || !previous.revision().equals(current.revision()) || !previous.rulesVersion().equals(current.rulesVersion())
                || previous.instructionCount() != current.instructionCount() || report == null
                || !current.revision().equals(report.revision()) || !report.receipts().isEmpty()
                || report.localGapCount() != 1) return contract;
        // Only fixed local notices may travel. Neither the rejected value nor the desk's
        // reading copy, free-form reason or storage digest belongs in a new request.
        String gap = report.localGaps().getFirst();
        String reason = JournalDraft.reason(event, gap);
        if (report.meaning() == StepReport.Meaning.COMPLETE && isReviewWarning(reason))
            return contract + "\n上轮选刊未通过。" + reason + "请根据本轮实际检索重新判断，不能沿用上轮的预留结论。";
        String notice = report.meaning() == StepReport.Meaning.COMPLETE && isFieldWarning(gap)
                ? gap : JournalDraft.notice(event, gap);
        return notice.isEmpty() ? contract : contract + "\n上轮选刊未通过。" + notice
                + "条次仅对应上轮候选。请重新查证公开资料，逐条核对本轮相应字段。";
    }

    @Override public String context(Context context) throws IOException {
        var zone = ZoneId.systemDefault();
        return "选刊资料准备时间为本机 " + LocalDate.now(zone) + "（" + zone + "）。\n"
                + desk(context, context.edition()).directions();
    }

    private static VenueAutomation desk(Context context, int edition) throws IOException {
        return new VenueAutomation(context.notebook(), context.id(), edition, context.home(), context.profile());
    }

    @Override public Evidence apply(Context context, Answer coordinator, Answer independent) throws IOException {
        var run = context.run();
        if (run.step() != 2 || run.status() != ResearchRun.Status.PENDING || context.edition() < 1
                || !run.pending().revision().equals(context.revision())
                || run.pending().instructionCount() != run.instructions().size())
            return Evidence.missing(context, "请先确认本版选刊请求和最新指令。");
        if (independent != null || coordinator == null || coordinator.blindReadOnly()
                || coordinator.requestId() == null || coordinator.requestId().isBlank())
            return Evidence.missing(context, "本轮缺少可核对的选刊主任务答复，请核对请求来源。");
        if (!coordinator.searched())
            return Evidence.missing(context, "本轮缺少成功检索记录，请重新检索期刊资料。");
        if (coordinator.meaning() == StepReport.Meaning.BLOCKED)
            return JournalDraft.keep(context, coordinator, Evidence.awaiting(context, REPORTED_BLOCK));
        if (coordinator.meaning() != StepReport.Meaning.COMPLETE)
            return JournalDraft.keep(context, coordinator,
                    Evidence.missing(context, "本轮选刊答复尚未完成，请继续逐刊核查。"));
        context.ensureCurrent();
        var store = context.notebook().store();
        var prior = store.readEvidence(context.id(), FILE);
        var priorReport = store.readEvidence(context.id(), JournalSearchReport.FILE);
        var desk = desk(context, context.edition());
        Survey proposal;
        List<Map<String, String>> routes;
        try {
            if (coordinator.started() == null || coordinator.submitted() == null
                    || coordinator.submitted().isBefore(coordinator.started()))
                throw new IOException("无法核对本轮选刊检索起止时间，请重新检索。");
            var zone = ZoneId.systemDefault();
            var received = coordinator.submitted().atZone(zone).toLocalDate();
            var today = LocalDate.now(zone);
            if (received.isAfter(today)) throw new IOException("选刊回执日期晚于本机日期，请核对时钟。");
            routes = routes(coordinator.data(), coordinator.started().atZone(zone).toLocalDate(), received, today);
            proposal = survey(desk, routes);
            // The desk only accepts a manual target if the survey includes that exact route.
            var decision = proposal.plan().decision();
            if (decision.playerChoice().isPresent() && decision.recommendation().isEmpty()) {
                return JournalDraft.keep(context, coordinator, Evidence.awaiting(context,
                        "指定的首投路线有冲突，请在「期刊选择」核对政策、费用和名额后再继续。"));
            }
            requireReviewed(proposal.plan(), routes);
        } catch (IOException | IllegalArgumentException incomplete) {
            return JournalDraft.keep(context, coordinator, Evidence.missing(context, incomplete instanceof IOException
                    ? incomplete.getMessage() : "选刊结果的政策或数字字段不完整。"));
        }
        context.ensureCurrent();
        if (!proposal.plan().decision().rulesDigest().equals(run.pending().rulesVersion()))
            return Evidence.missing(context, "公共选刊规范在本轮发生变化，请重新检索。");
        boolean generated = !desk.hasRecord() || prior.isPresent() && generatedByStage(prior.get(), desk);
        VenueAutomation.Reservation reservation;
        try {
            reservation = desk.reserve(proposal.plan(), run.pending().rulesVersion(), generated);
        } catch (SelectionChanged changed) {
            return JournalDraft.keep(context, coordinator, Evidence.missing(context, CHANGED));
        }
        var chosen = reservation.plan();
        var assessment = chosen.selected();
        var choice = choice(chosen, context.revision(), coordinator.data());
        var archive = new Archive(context.edition(), context.revision(), run.pending().id(),
                chosen.decision().rulesDigest(), digest(chosen.checkedSlot().evidence().getBytes(UTF_8)),
                digest(reservation.generation().getBytes(UTF_8)), generated, coordinator.data(), choice,
                chosen.decision().projectLimit(), assessment.occupied().size(), assessment.risks());
        byte[] bytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(archive);
        String hash = digest(bytes);
        byte[] report = JournalSearchReport.render(context.edition(), chosen.decision().date(), hash,
                routes, chosen.request().options().indexOf(assessment.candidate()), coordinator.searchSources(),
                proposal.journals())
                .getBytes(UTF_8);
        context.ensureCurrent();
        store.saveEvidenceIf(context.id(), FILE, prior, bytes, () -> {
            context.ensureCurrent();
            return Arrays.equals(priorReport.orElse(null),
                    store.readEvidence(context.id(), JournalSearchReport.FILE).orElse(null));
        });
        // Attach the comparison only to the exact survey we just saved. Its metadata never grants
        // workflow credit, so old first-choice records remain valid without a companion report.
        store.saveEvidenceIf(context.id(), JournalSearchReport.FILE, priorReport, report, () -> {
            context.ensureCurrent();
            return Arrays.equals(bytes, store.readEvidence(context.id(), FILE).orElse(null));
        });
        if (!Arrays.equals(bytes, store.readEvidence(context.id(), FILE).orElse(null))
                || !Arrays.equals(report, store.readEvidence(context.id(), JournalSearchReport.FILE).orElse(null))
                || !firstChoice(context).equals(choice))
            return Evidence.missing(context, "首投记录与本机计划不符，请重新核对。");
        context.ensureCurrent();
        // Bind both artifacts in the receipt: the comparison already includes the archive digest.
        String location = FILE + "#" + hash + SOURCES_MARKER + digest(report);
        var receipts = StepReport.required(2).stream().sorted().map(check ->
                new StepReport.Receipt(check, context.revision(), coordinator.requestId(), location)).toList();
        return new Evidence(context.revision(), receipts, List.of());
    }

    static List<Map<String, String>> routes(JsonNode data, LocalDate checked) throws IOException {
        return routes(data, checked, checked, checked);
    }

    // The model may check different clauses on different days within one search.
    // A prior survey or a delay between receipt and reservation must not extend that interval.
    private static List<Map<String, String>> routes(JsonNode data, LocalDate first, LocalDate last,
                                                     LocalDate checked) throws IOException {
        if (data == null || !data.isObject() || data.size() != 1 || !data.path("routes").isArray()
                || data.path("routes").size() < 3)
            throw new IOException("请按 routes 数组提交三档选刊记录。");
        var tiers = new HashSet<String>();
        var result = new ArrayList<Map<String, String>>();
        for (var route : data.path("routes")) {
            if (!route.isObject()) throw new IOException("每条路线应为独立记录。");
            var fields = new LinkedHashMap<String, String>();
            for (var entry : route.properties()) {
                String key = entry.getKey();
                if (!ROUTE_KEYS.contains(key) || !entry.getValue().isTextual())
                    throw new IOException("请仅填写模板规定的单行期刊字段。");
                String raw = entry.getValue().textValue();
                // New replies must pass before strip() hides trailing controls. Read old records as submitted.
                if (checked != null) {
                    var issue = VenueFieldIssue.detect(raw);
                    if (issue.isPresent())
                        throw new IOException("第 " + (result.size() + 1) + " 条的" + key + "含" + issue.get().label() + "。");
                }
                fields.put(key, raw.strip());
            }
            for (String key : FIELDS) {
                if (fields.getOrDefault(key, "").isBlank()) throw new IOException("每条路线都需回答" + key + "。");
            }
            if (checked != null) {
                for (String key : REVIEW_FIELDS)
                    if (!Set.of("是", "否").contains(fields.getOrDefault(key, "")))
                        throw new IOException("第 " + (result.size() + 1) + " 条的" + key + "请填是或否。");
            }
            var findings = new HashSet<String>();
            for (String key : SOURCES) {
                String[] parts = fields.getOrDefault(key, "").split("\\|", -1);
                String label = "第 " + (result.size() + 1) + " 条的" + key;
                if (parts.length != 4 || parts[1].isBlank())
                    throw new IOException(label + "须分四栏填写网址、条款定位与核查结果、核查日和有效至。");
                // Require a public citation for new surveys. Older archives keep their original receipt.
                if (checked != null && ResponsesClient.publicPage(parts[0].strip()).isEmpty())
                    throw new IOException("请为第 " + (result.size() + 1) + " 条的" + key + "提供可比对的公开网址。");
                findings.add(parts[1].strip());
                if (checked != null) {
                    try {
                        var date = LocalDate.parse(parts[2].strip());
                        if (date.isBefore(first) || date.isAfter(last))
                            throw new IOException(label + "的核查日不在本轮检索期间，请重新核实。");
                        var expiry = Source.parseValidThrough(parts[3]);
                        if (expiry == null && date.isBefore(checked))
                            throw new IOException(label + "未公布截止日，已跨日，请重新核查并保留「未注明」。");
                        if (expiry != null && (expiry.isBefore(checked) || expiry.isBefore(date)))
                            throw new IOException(label + "已过期，请重新核查。");
                    } catch (DateTimeParseException invalid) {
                        throw new IOException(label + "的核查日和有效至须填真实日期，格式为 YYYY-MM-DD。未公布截止日时，第四栏填「未注明」。");
                    }
                }
            }
            if (findings.size() == 1) throw new IOException("请按各项分别记录条款和检索判断。");
            for (String key : List.of("期刊", "路线", "分区")) {
                try {
                    VenueAutomation.publicLabel(fields.get(key));
                } catch (IOException invalid) {
                    throw new IOException("第 " + (result.size() + 1) + " 条的" + key + "标签需先在本机核对。");
                }
            }
            tiers.add(fields.get("级别"));
            result.add(fields);
        }
        if (!tiers.equals(Set.of("主投", "冲刺", "备选"))) throw new IOException("请分列冲刺、主投和备选的核查结果。");
        return result;
    }

    private record Survey(VenueAutomation.Plan plan, List<List<Integer>> journals) {}

    // Survey and desk render in submission order. A match by journal alone could credit a
    // different route with the fee evidence of an optional or inapplicable alternative.
    private static void requireReviewed(VenueAutomation.Plan plan, List<Map<String, String>> rows) throws IOException {
        int index = plan.request().options().indexOf(plan.selected().candidate());
        var selected = rows.get(index);
        for (String key : REVIEW_FIELDS) {
            if (!"是".equals(selected.get(key))) throw new IOException("第 " + (index + 1) + " 条的" + key + REVIEW_NOTICE);
        }
    }

    static List<Map<String, String>> deskRows(List<Map<String, String>> routes) {
        return routes.stream().<Map<String, String>>map(row -> {
            var form = new LinkedHashMap<>(row);
            REVIEW_FIELDS.forEach(form::remove);
            return form;
        }).toList();
    }

    /** Use the same journal identities for the three tiers and for cross-checking the search report. */
    private static Survey survey(VenueAutomation desk, List<Map<String, String>> routes) throws IOException {
        return survey(desk.survey(deskRows(routes)));
    }

    private static Survey survey(VenueAutomation.Plan plan) throws IOException {
        record Group(Set<String> keys, EnumSet<Tier> tiers, List<Integer> rows) {}
        var groups = new ArrayList<Group>();
        var options = plan.request().options();
        for (int i = 0; i < options.size(); i++) {
            var option = options.get(i);
            var rows = new ArrayList<Integer>();
            rows.add(i);
            var journal = option.target().journal();
            var keys = new HashSet<String>();
            keys.add("name/" + journalKey(journal.name()));
            journal.aliases().forEach(alias -> keys.add("name/" + journalKey(alias)));
            journal.issns().forEach(issn -> keys.add("issn/" + journalKey(issn)));
            var tiers = EnumSet.of(option.tier());
            // Existing groups are disjoint. A later record may connect two via an alias and an ISSN.
            for (var it = groups.iterator(); it.hasNext();) {
                var group = it.next();
                if (Collections.disjoint(keys, group.keys())) continue;
                keys.addAll(group.keys());
                tiers.addAll(group.tiers());
                rows.addAll(group.rows());
                it.remove();
            }
            groups.add(new Group(keys, tiers, rows));
        }
        // Three groups alone are insufficient if two tiers share a sole candidate.
        for (var main : groups) {
            if (!main.tiers().contains(Tier.MAIN)) continue;
            for (var stretch : groups) {
                if (stretch == main || !stretch.tiers().contains(Tier.STRETCH)) continue;
                for (var backup : groups)
                    if (backup != main && backup != stretch && backup.tiers().contains(Tier.BACKUP))
                        return new Survey(plan, groups.stream().map(Group::rows).toList());
            }
        }
        throw new IOException("请为冲刺、主投、备选各列一本不同期刊。同刊的别名、不同发表路线或共用 ISSN 的记录只算一本。");
    }

    private static FirstChoice choice(VenueAutomation.Plan plan, String revision, JsonNode data) throws IOException {
        var selected = plan.selected();
        var candidate = selected.candidate();
        String label = VenueAutomation.publicLabel(candidate.target().journal().name());
        String route = VenueAutomation.publicLabel(candidate.target().routeId());
        String division = VenueAutomation.publicLabel(candidate.ranking().division());
        var forecast = selected.estimate();
        if (forecast.isPresent()) {
            var f = forecast.get();
            String basis = f.basis().link().getHost() + " · " + f.basis().finding();
            return new FirstChoice(label, route, division, f.low(), f.high(), basis, f.uncertainty(), revision);
        }
        if (data != null && candidate.forecast() == null) {
            var row = data.path("routes").get(plan.request().options().indexOf(candidate));
            var reason = row.path("录用估计来源").asText().split("\\|", -1);
            return new FirstChoice(label, route, division, -1, -1, reason[1].strip(),
                    row.path("不确定性").asText(), revision);
        }
        return FirstChoice.unverified(label, route, division, revision);
    }

    /** A main-line-only optimization must never silently discard an unresolved player choice. */
    public static boolean skippedWithoutChoice(Context context) throws IOException {
        return context.run().skipped().contains(2) && !desk(context, context.edition()).manualTarget();
    }

    /** Revalidate the original survey across optimization drafts. Later manual switches take priority. */
    public static FirstChoice firstChoice(Context context) throws IOException {
        return firstChoice(context, false);
    }

    static FirstChoice writingTarget(Context context) throws IOException {
        return firstChoice(context, context.run().step() == 3);
    }

    private static FirstChoice firstChoice(Context context, boolean writing) throws IOException {
        if (context.run().skipped().contains(2)) {
            // A skip grants no evidence. Optimization can still target an explicit, locally
            // feasible route selected in the desk on the current research goal.
            var current = desk(context, context.edition());
            var registered = current.registered().orElseThrow(() ->
                    new IOException("选刊已跳过，请在研究助手的选刊表明确指定首投。"));
            for (var event : context.run().history().reversed()) {
                if (event.action() == ResearchRun.Action.DERIVE) break;
                if (event.step() == 2 && event.action() == ResearchRun.Action.DISPATCH && event.attempt() != null) {
                    String attempted = event.attempt().revision();
                    if (!attempted.matches("v[1-9][0-9]{0,8}-[0-9a-f]{64}")) break;
                    int minimum = Integer.parseInt(attempted.substring(1, attempted.indexOf('-')));
                    return manualChoice(context, registered, minimum, current.hasRecord(), true);
                }
            }
            throw new IOException("缺少对应本轮研究目标的选刊请求记录。");
        }
        var store = context.notebook().store();
        byte[] bytes = store.readEvidence(context.id(), FILE)
                .orElseThrow(() -> new IOException("缺少第 2 步的首投记录。"));
        Archive archive;
        try {
            archive = JSON.readValue(bytes, Archive.class);
        } catch (IOException malformed) {
            throw new IOException("选刊记录损坏，请重新核查。");
        }
        if (archive == null || archive.edition() < 1 || archive.edition() > context.edition()
                || !archive.revision().equals(LessonBook.archivedRevision(store, context.id(), archive.edition())))
            throw new IOException("选刊记录与原稿不一致。");
        verifyAttempt(context.run(), archive, digest(bytes));
        var current = desk(context, context.edition());
        var slot = current.registered().orElseThrow(() -> new IOException("首投计划已取消，请重新选择。"));
        var original = context.edition() == archive.edition() ? current : desk(context, archive.edition());
        boolean changedGeneration = !archive.generation().equals(generation(original));
        boolean newForm = context.edition() > archive.edition() && current.hasRecord();
        if (newForm || !archive.slot().equals(digest(slot.evidence().getBytes(UTF_8)))) {
            return manualChoice(context, slot, archive.edition(), newForm, false);
        }
        // A directory move invalidates the path-bound editor token. Recover the original
        // explanation only for the exact automatic form, never for an override or a new budget.
        // The separate write check in generatedByStage still requires the current token.
        if (changedGeneration && !archive.generated())
            return manualChoice(context, slot, archive.edition(), false, false);
        var rows = routes(archive.data(), null);
        if (changedGeneration && !original.matchesAutomaticForm(deskRows(rows)))
            return manualChoice(context, slot, archive.edition(), false, false);
        // The archived choice is a writing target, not permission to submit. Recheck the
        // recorded survey with its actual dates while retaining today's live slot and rules.
        VenueAutomation.Plan plan;
        if (writing) {
            LocalDate checked;
            try {
                checked = rows.stream().flatMap(row -> SOURCES.stream().map(row::get))
                        .map(value -> LocalDate.parse(value.split("\\|", -1)[2].strip()))
                        .max(LocalDate::compareTo).orElseThrow();
            } catch (DateTimeParseException invalid) {
                throw new IOException("选刊记录缺少真实核查日期。");
            }
            plan = survey(original.writingContext(deskRows(rows), checked)).plan();
        } else {
            plan = survey(original, rows).plan();
        }
        if (!plan.checkedSlot().equals(slot) || !plan.decision().rulesDigest().equals(archive.rules()))
            throw new IOException("首投建议或第 2 步规范有变化。");
        // Historical surveys lacked these fields. Reopening them never creates a new reservation.
        if (rows.stream().anyMatch(row -> REVIEW_FIELDS.stream().anyMatch(row::containsKey)))
            requireReviewed(plan, rows);
        var result = choice(plan, archive.revision(), archive.data());
        if (!result.equals(archive.selected())) throw new IOException("原首投估计有变动或已失效。");
        return result;
    }

    private static FirstChoice manualChoice(Context context, Slot slot, int minimumEdition, boolean newForm,
                                             boolean explicit) throws IOException {
        if (!slot.revision().matches("v[1-9][0-9]{0,8}-[0-9a-f]{64}")) throw new IOException("请核对在投记录。");
        int edition = Integer.parseInt(slot.revision().substring(1, slot.revision().indexOf('-')));
        if (edition < minimumEdition || edition > context.edition()) throw new IOException("首投版本不符。");
        if (newForm && edition != context.edition()) throw new IOException("最新稿的选刊变更尚未生效。");
        var manual = desk(context, edition).deskPlan();
        if (!manual.checkedSlot().equals(slot) || explicit && manual.decision().playerChoice().isEmpty())
            throw new IOException("请在研究助手的选刊表明确指定可行首投。");
        var revision = LessonBook.archivedRevision(context.notebook().store(), context.id(), edition);
        return choice(manual, revision, null);
    }

    /** Validate the survey identity and return the optional comparison digest. Only old receipts lack it. */
    public static Optional<String> sourceDigest(String location, String archiveDigest) throws IOException {
        String survey = FILE + "#" + archiveDigest;
        if (location.equals(survey)) return Optional.empty();
        String prefix = survey + SOURCES_MARKER;
        if (location.startsWith(prefix)) {
            String value = location.substring(prefix.length());
            if (value.matches("[0-9a-f]{64}")) return Optional.of(value);
        }
        throw new IOException("选刊回执与本轮存档不符。");
    }

    private static void verifyAttempt(ResearchRun run, Archive archive, String digest) throws IOException {
        if (run.step() == 2 && run.pending() != null && run.pending().id().equals(archive.attempt())) return;
        for (var event : run.history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (event.step() == 2 && event.action() == ResearchRun.Action.PASS) {
                if (event.attempt() != null && event.attempt().id().equals(archive.attempt()) && event.report() != null) {
                    for (var receipt : event.report().receipts()) {
                        if (receipt.check() == StepReport.Check.JOURNAL && receipt.revision().equals(archive.revision())) {
                            // Only the history viewer consumes the appendix. Its loss cannot change a reservation.
                            sourceDigest(receipt.location(), digest);
                            return;
                        }
                    }
                }
                break;
            }
        }
        throw new IOException("缺少当前研究目标对应的选刊回执，请重新核对。");
    }

    private static String generation(VenueAutomation desk) {
        return digest(desk.generation().getBytes(UTF_8));
    }

    // Refresh only the exact untouched table created by a previous automatic attempt.
    private static boolean generatedByStage(byte[] prior, VenueAutomation desk) {
        try {
            var archived = JSON.readValue(prior, Archive.class);
            return archived != null && archived.generated() && generation(desk).equals(archived.generation());
        } catch (IOException unreadable) {
            return false;
        }
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
