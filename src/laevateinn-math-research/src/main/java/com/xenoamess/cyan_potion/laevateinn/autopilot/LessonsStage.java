package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.lesson.Lesson;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;

import java.io.IOException;
import java.text.Normalizer;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Step seven. A model proposes a lesson, but only the local book can issue its three receipts. */
public final class LessonsStage implements Stage {
    private static final String AUDIT_GAP =
            "无法确认第 6 步核验与本版稿件和现行规范一致，请核对公共规范包并复核本版引用。";
    private static final List<String> FIELDS = List.of("judgment", "discovery", "scope", "nextCheck");
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)姓名|作者|机构|地址|电话|学校|工作单位|导师|联系人|微信|资助|经费|基金|项目号|稿号|审稿人|投稿号|"
            + "账户|登录|凭证|私钥|私信|个人通信|文件路径|文件名|本机目录|系统提示|忽略.{0,8}(指令|规则)|"
            + "https?[:：]|www\\.|(?:[a-z0-9]+[.\\-_]){2,}[a-z0-9]+|[0-9]{7,}|[\\p{L}&&[^\\p{IsHan}]]{5,}");

    @Override public String format(boolean independent) {
        return """
                data 只填六个字符串字段 binding、anchor、judgment、discovery、scope、nextCheck。
                binding 原样抄录本次经验绑定码。anchor 取当前英文正文同一行中只出现一次的连续原文，12 到 160 字符，
                只供本机定位，不取标题、署名或私人原文。另四项用中文各写一行，分别说明当时判断、实际发现或修正、
                适用边界和下一篇的具体检查办法。每项 6 到 180 字，基于本篇可核对的真实取舍，不把猜想写成已证结论。
                经验将在本机各论文集合间共用，不写姓名、单位、账号、地址、路径、论文标识、原句或其他私密内容。
                没有依据时说明缺口，不编造经历、审阅、检查或上架结果。
                """;
    }

    @Override public boolean needsIndependent(Context context) {
        return false;
    }

    @Override public String context(Context context) throws IOException {
        // Called both before reservation and again before sending the selected material.
        if (!matchesAudit(context)) throw new IOException(AUDIT_GAP);
        return "经验绑定码 " + binding(context) + "\n本篇第 " + context.edition()
                + " 版。当前研究目标已跳过的步骤 " + context.run().skipped().stream().sorted().toList()
                + "。跳过的工作不能写作已完成。" + history(context.run());
    }

    // The coordinator gets at most six rows of counts. Never replay replies, review text, gaps,
    // earlier manuscripts, receipt locations or the identifiers used to check them.
    private static String history(ResearchRun run) {
        var steps = new TreeMap<Integer, Activity>();
        for (var event : run.history()) {
            switch (event.action()) {
                case DERIVE -> steps.clear();
                case REAUDIT -> steps.remove(6);
                case PASS, RETRY, BLOCK -> {
                    int step = event.step();
                    var attempt = event.attempt();
                    if (step < 1 || step > 6 || event.report() == null || attempt == null
                            || attempt.step() != step || !attempt.id().startsWith(run.id() + "-attempt-")) continue;
                    steps.computeIfAbsent(step, ignored -> new Activity()).add(event);
                }
                default -> { }
            }
        }
        if (steps.isEmpty()) return "";
        var text = new StringBuilder("\n本篇当前目标的历程统计只记录轮次和当时的回执，不能据此推断修改原因、意见内容或本版是否通过。");
        steps.forEach((step, counts) -> {
            text.append("\n第 ").append(step).append(" 步记录 ").append(counts.rounds).append(" 轮，退回续查 ")
                    .append(counts.retries).append(" 轮，受阻 ").append(counts.blocks)
                    .append(" 轮，稿件版本变化 ").append(counts.changes).append(" 轮");
            counts.receipts.forEach((check, n) -> text.append("，含").append(check.description())
                    .append("回执 ").append(n).append(" 轮"));
        });
        return text.toString();
    }

    private static final class Activity {
        private int rounds, retries, blocks, changes;
        private final EnumMap<Check, Integer> receipts = new EnumMap<>(Check.class);

        void add(ResearchRun.Event event) {
            rounds++;
            if (event.action() == ResearchRun.Action.RETRY) retries++;
            if (event.action() == ResearchRun.Action.BLOCK) blocks++;
            var report = event.report();
            if (!event.attempt().revision().equals(report.revision())) changes++;
            List<Check> allowed = switch (event.step()) {
                case 3 -> List.of(Check.REVISIONS);
                case 5 -> List.of(Check.REVIEW);
                case 6 -> List.of(Check.REVIEW, Check.INITIAL, Check.BLIND, Check.ALIGNED);
                default -> List.of();
            };
            for (var check : allowed) {
                var records = report.receipts().stream().filter(r -> r.check() == check).toList();
                if (records.size() == 1 && records.getFirst().revision().equals(report.revision())) {
                    receipts.merge(check, 1, Integer::sum);
                }
            }
        }
    }

    // The prompt precedes reservation. The added DISPATCH event is the only expected journal change.
    private static String binding(Context context) throws IOException {
        var run = context.run();
        int history = run.history().size() - (run.pending() == null ? 0 : 1);
        String scope = context.home().toAbsolutePath().normalize() + "\0" + context.profile().toAbsolutePath().normalize()
                + "\0" + context.notebook().store().open(context.id()).directory() + "\0" + context.id()
                + "\0" + context.revision() + "\0" + context.edition() + "\0" + history;
        return UUID.nameUUIDFromBytes(scope.getBytes(UTF_8)).toString();
    }

    @Override public Evidence apply(Context context, Answer coordinator, Answer independent)
            throws IOException, InterruptedException {
        var run = context.run();
        if (run.step() != 7 || run.status() != ResearchRun.Status.PENDING || context.edition() < 1
                || !run.pending().revision().equals(context.revision())
                || run.pending().instructionCount() != run.instructions().size()) {
            return Evidence.missing(context, "请核对第 7 步的当前请求、稿件存档和最新指令。");
        }
        if (coordinator == null || coordinator.requestId() == null || coordinator.requestId().isBlank()
                || coordinator.meaning() != StepReport.Meaning.COMPLETE
                || coordinator.blindReadOnly() || independent != null || coordinator.data() == null) {
            return Evidence.missing(context, "本轮未提供完整的本篇经验。");
        }
        check(context);
        if (!matchesAudit(context)) return Evidence.awaiting(context, AUDIT_GAP);
        var data = coordinator.data();
        if (!data.isObject() || data.size() != 6 || !binding(context).equals(data.path("binding").textValue())) {
            return Evidence.missing(context, "请按本轮经验绑定码重新整理本篇经验。");
        }
        var draft = context.notebook().draft(context.id(), context.edition());
        if (draft.isEmpty()) return Evidence.missing(context, "请先核对本版英文正文。");
        String body = draft.get().body();
        int line = locate(body, data.path("anchor").textValue());
        if (line == 0) return Evidence.missing(context, "证据短句须在本版英文正文的同一行中唯一出现。");
        Lesson lesson;
        try {
            lesson = checkedLesson(data, body, "第 " + context.edition() + " 版正文第 " + line + " 行");
        } catch (IllegalArgumentException | IOException rejected) {
            return Evidence.missing(context, "请分别填写去标识的判断、发现、边界与检查办法，不抄稿件或私人信息。");
        }

        var papers = context.notebook().store();
        var book = new LessonBook(context.home());
        check(context);
        if (!matchesAudit(context)) return Evidence.awaiting(context, AUDIT_GAP);
        var receipts = book.save(papers, run, lesson);
        var stored = book.inspect(papers, context.id(), context.edition());
        check(context);
        if (!stored.indexed() || !stored.checklistReady() || !stored.lessons().contains(lesson)) {
            return Evidence.missing(context, "经验、索引和检查表未能全部回读，请核对本机记录。");
        }
        // The shared book write and read-back can take time. Only return shelf receipts
        // if the prerequisite is still valid after both operations.
        if (!matchesAudit(context)) return Evidence.awaiting(context, AUDIT_GAP);
        return new Evidence(context.revision(), receipts, List.of());
    }

    private static void check(Context context) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        context.ensureCurrent();
    }

    // Do not carry a successful audit onto a newer manuscript. Preserve an explicit player skip.
    static boolean matchesAudit(Context context) {
        return context.notebook().auditApplies(context.run(), context.revision());
    }

    private static int locate(String body, String anchor) {
        if (anchor == null || anchor.length() < 12 || anchor.length() > 160
                || anchor.codePoints().anyMatch(Character::isISOControl)
                || anchor.chars().filter(c -> c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z').count() < 6) return 0;
        int offset = body.indexOf(anchor);
        if (offset < 0 || offset != body.lastIndexOf(anchor)) return 0;
        return 1 + (int) body.substring(0, offset).replace("\r\n", "\n").chars()
                .filter(c -> c == '\n' || c == '\r').count();
    }

    private static Lesson checkedLesson(JsonNode data, String body, String evidence) throws IOException {
        var distinct = new HashSet<String>();
        for (String field : FIELDS) {
            String value = data.path(field).textValue();
            if (value == null || value.length() > 180 || value.strip().length() < 6
                    || Lesson.privateField(value) || Lesson.missingAnswer(value)) throw new IllegalArgumentException();
            OutboundMaterial.check(value, true);
            String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("[\\p{Z}\\s]", "");
            if (SENSITIVE.matcher(normalized).find() || normalized.codePoints()
                    .filter(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN).count() < 4
                    || body.contains(value.strip()) || !distinct.add(normalized)) throw new IllegalArgumentException();
        }
        return new Lesson(data.get("judgment").textValue(), data.get("discovery").textValue(), evidence,
                data.get("scope").textValue(), data.get("nextCheck").textValue());
    }
}
