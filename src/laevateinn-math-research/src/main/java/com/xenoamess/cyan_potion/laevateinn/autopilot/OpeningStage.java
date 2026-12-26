package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;

import java.io.IOException;
import java.text.Normalizer;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Step 1. Archive the prior-work comparison before building an editable English article. */
public final class OpeningStage implements Stage {
    private static final String GOAL_HEADER = "经玩家选择 A 的衍生目标\n";
    private static final Pattern CITATION = Pattern.compile("\\[([0-9]+)]");
    private static final Pattern PROOF = Pattern.compile("(?im)^(?:#{1,3}\\h+)?(?:\\*\\*)?proof\\b");
    private static final Pattern RESULT = Pattern.compile(
            "(?i)\\b(?:theorem|proposition|lemma|corollary|counterexample|main result)\\b");
    private static final Pattern PLACEHOLDER = Pattern.compile(
            "(?i)\\b(?:TODO|TBD|FIXME|placeholder|proof\\W+(?:is )?(?:omitted|pending|to follow)"
            + "|left to the reader|to be (?:completed|proved))\\b"
            + "|\\x60{3}|(?m:^#{1,3}\\h+(?:references|bibliography)\\b)|[\\p{Cf}\\p{Cc}&&[^\\n\\t]]");
    private static final Pattern ENGLISH_WORD = Pattern.compile("[A-Za-z]{2,}");

    @Override public String format(boolean independent) {
        return """
                先实际联网检索论文、预印本、同义问题、引用链和近期进展，再对照最强前作。勿以同名或摘要相似认定撞题。
                data 提供 channels（已查渠道）、terms（检索词及别名）、limits（未查渠道、检索局限和疑问）。
                prior 是按书目顺序排列的数组，列出最强前作和其余引用。每项提供以下单行字符串
                reference（书目原文，含作者、题名及四位年份）、url（该文具体 HTTPS 永久链接，不带查询参数）、
                locator（原文定理号或页码）、assumptions（假设）、result（原结论）、comparison（与本题的条件、结论及剩余差异）、
                relation（covered 已解决核心问题，partial 部分重合，different 不同）。说明和对照用中文，不得伪造文献。
                发现核心已被覆盖时，报告 COLLISION 并指出文献位置和覆盖证据，立即停止写稿，等玩家选择 A 或 C。
                否则完整写出 title（英文题名）和 body（英文正文）。body 从单行 # Abstract 开始，另起段落写摘要，
                再以 # Introduction 开始引言，后文给出定义、完整定理与论证。Proof 单独起行。每条引用单列 [1] 或 [1][2]，
                从 1 开始按 prior 索引，每条都要引用。不要再附书目，本机会追加 # References。正文为普通段落，
                节标题用 # 至 ###，公式只用 $...$ 或 $$...$$，不用文档命令、宏、程序或署名。核心缺口如实报告。
                """;
    }

    @Override public String context(Context context) {
        return derived(context) ? "玩家已选择 A。保留原稿，另找有价值的衍生问题，用 derivative 单行写出新目标及价值。"
                + "必须针对新目标重新检索、比较并完整写作。若仍被覆盖，报告撞题并等待决定。"
                + "未找到可行方向时报告 BLOCKED，保留检索和前作对照资料，不写正文。"
                : "当前研究原题。尚未获准改变目标，请勿提供 derivative 或擅自改题。";
    }

    private static boolean derived(Context context) {
        return context.run().history().stream().anyMatch(event -> event.action() == ResearchRun.Action.DERIVE);
    }

    /** Propagate only a passed, separately archived derivative. A later collision invalidates the old target. */
    @Override public String question(Context context, String original) throws IOException {
        if (!derived(context)) return original;
        for (var event : context.run().history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (event.step() != 1 || event.action() != ResearchRun.Action.PASS || event.report() == null) continue;
            var report = event.report();
            var goals = report.receipts().stream().filter(r -> r.check() == Check.DERIVATIVE).toList();
            if (goals.size() != 1) break;
            var goal = goals.getFirst();
            if (!goal.revision().equals(report.revision())
                    || !goal.location().matches("research/opening/goal-[a-f0-9]{64}\\.txt")) break;
            byte[] stored = context.notebook().store().readEvidence(context.id(), goal.location(), 8192)
                    .orElseThrow(() -> new IOException("未找到本篇已通过的衍生目标。"));
            String text = new String(stored, UTF_8);
            if (text.length() <= GOAL_HEADER.length() + 1
                    || !goal.location().equals(goalPath(context.id(), goal.source(), text))
                    || !text.startsWith(GOAL_HEADER) || !text.endsWith("\n")) break;
            String value = text.substring(GOAL_HEADER.length(), text.length() - 1);
            if (value.isBlank() || value.contains("\n")) break;
            OutboundMaterial.check(value, true);
            return value;
        }
        if (context.run().step() == 1) return original;
        if (context.run().skipped().contains(1)) return "原题已被覆盖，开题已跳过。请核对当前稿件中的新问题。";
        throw new IOException("本篇衍生问题与存档不符，请先核对第 1 步的目标记录。");
    }

    private static String goalPath(String paper, String request, String text) {
        byte[] binding = (paper + "\0" + request + "\0" + text).getBytes(UTF_8);
        return "research/opening/goal-" + ReferenceStageInventory.sha(binding) + ".txt";
    }

    @Override public boolean needsIndependent(Context context) { return false; }

    @Override public Evidence apply(Context context, Answer coordinator, Answer independent)
            throws IOException, InterruptedException {
        var run = context.run();
        if (run.step() != 1 || run.status() != ResearchRun.Status.PENDING
                || !run.pending().revision().equals(context.revision())
                || run.pending().instructionCount() != run.instructions().size()) {
            return Evidence.missing(context, "请按当前开题请求和最新指令重新核对。");
        }
        if (coordinator == null || independent != null || coordinator.blindReadOnly()
                || !coordinator.searched() || coordinator.requestId() == null || coordinator.requestId().isBlank()
                || coordinator.submitted() == null || coordinator.data() == null || !coordinator.data().isObject()) {
            return Evidence.missing(context, "缺少本轮实际联网检索及前作对照记录。");
        }
        boolean collision = coordinator.meaning() == Meaning.COLLISION;
        boolean blocked = coordinator.meaning() == Meaning.BLOCKED && derived(context);
        if (!collision && !blocked && coordinator.meaning() != Meaning.COMPLETE) {
            return Evidence.missing(context, "本轮未确认完整初稿，保留原稿待继续。");
        }
        context.ensureCurrent();
        JsonNode data = coordinator.data();
        OpeningStageSearch search;
        String derivative = "";
        Notebook.Draft article = null;
        try {
            search = OpeningStageSearch.parse(data, coordinator.submitted().atZone(ZoneId.systemDefault()).toLocalDate());
            if (!blocked && collision != search.covered()) {
                return Evidence.missing(context, "核心覆盖与本轮结论矛盾，请重核前作假设、结论及原文位置。");
            }
            if (!collision && !blocked) {
                if (derived(context)) {
                    derivative = OpeningStageSearch.field(data, "derivative");
                } else if (data.hasNonNull("derivative") && !data.path("derivative").asText().isBlank()) {
                    return Evidence.missing(context, "玩家尚未选择 A，不得更换研究目标。");
                }
                article = manuscript(data, search);
            }
        } catch (IOException invalid) {
            return Evidence.missing(context, invalid.getMessage());
        }

        if (!derivative.isEmpty()) {
            var card = context.notebook().origin(context.id()).orElseThrow(() -> new IOException("无法核对原选题。"));
            String target = normalize(derivative);
            if (target.isEmpty() || target.equals(normalize(card.title())) || target.equals(normalize(card.question()))) {
                return Evidence.missing(context, "衍生目标仍是原问题，请另找有价值的差异并重新查重。");
            }
        }
        String base = "research/opening/attempt-" + run.history().size();
        String prior = base + "-prior.txt";
        String target = GOAL_HEADER + derivative + "\n";
        String goal = goalPath(context.id(), coordinator.requestId(), target);
        if (!derivative.isEmpty()) archive(context, goal, target);
        archive(context, prior, search.report());
        context.ensureCurrent();
        String source = coordinator.requestId();
        if (collision || blocked) {
            var check = collision ? Check.OVERLAP : Check.PRIOR_WORK;
            var receipt = new Receipt(check, context.revision(), source, prior);
            return new Evidence(context.revision(), List.of(receipt),
                    collision ? List.of() : List.of("衍生问题仍有阻碍，已保存本轮调查。"));
        }

        var book = context.notebook();
        int edition = context.edition() + 1;
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        var saved = book.saveArticle(context.id(), context.edition(), article.title(), article.body());
        String revision = LessonBook.archivedRevision(book.store(), context.id(), edition);
        var frozen = new Context(book, context.home(), context.profile(), run, edition, context.targetPercent(), revision);
        frozen.ensureCurrent();
        if (saved.versions().size() != edition || book.draft(context.id(), edition).filter(article::equals).isEmpty()) {
            return Evidence.missing(frozen, "未能回读相符的英文全文与书目。");
        }
        try {
            // Same local source/PDF citation inventory as step 6. This does not verify the references themselves.
            ReferenceStageInventory.read(frozen);
            PaperPdf.preview(book.store().readPdf(context.id(), edition, 32 * 1024 * 1024), 0, 480);
        } catch (IOException unavailable) {
            return Evidence.missing(frozen, "请核对本版构建记录及 PDF 可读性，逐条对齐正文与 PDF 引用编号。");
        }
        verify(frozen, prior, search.report());
        if (!derivative.isEmpty()) verify(frozen, goal, target);
        frozen.ensureCurrent();
        String folder = String.format(Locale.ROOT, "editions/v%03d/", edition);
        var receipts = new ArrayList<Receipt>();
        receipts.add(new Receipt(Check.PRIOR_WORK, revision, source, prior));
        if (!derivative.isEmpty()) receipts.add(new Receipt(Check.DERIVATIVE, revision, source, goal));
        receipts.add(new Receipt(Check.MANUSCRIPT, revision, source, folder + "main.tex"));
        receipts.add(new Receipt(Check.BIBLIOGRAPHY, revision, source, folder + "main.tex#References"));
        receipts.add(new Receipt(Check.PDF, revision, source, folder + "main.pdf"));
        receipts.add(new Receipt(Check.BUILD, revision, source, folder + "build.json"));
        return new Evidence(revision, receipts, List.of());
    }

    private static Notebook.Draft manuscript(JsonNode data, OpeningStageSearch search) throws IOException {
        String title = OpeningStageSearch.field(data, "title");
        String body = data.path("body").isTextual() ? data.path("body").textValue().strip().replace("\r\n", "\n") : "";
        if (body.length() > 1_000_000 || PLACEHOLDER.matcher(title).find() || PLACEHOLDER.matcher(body).find()) {
            throw new IOException("请去掉占位、代码块和重复书目，补齐正文与证明。");
        }
        OutboundMaterial.check(body, true);
        var draft = new Notebook.Draft(title, body + "\n\n" + search.references());
        int intro = body.indexOf("\n# Introduction\n");
        if (!body.startsWith("# Abstract\n") || intro < 0 || !english(title)
                || !english(draft.abstractText()) || !english(body)) {
            throw new IOException("请提供英文题名与完整英文正文，先写 # Abstract 和 # Introduction 两节。");
        }
        var proof = PROOF.matcher(body);
        if (!proof.find(intro) || !RESULT.matcher(body.substring(intro, proof.start())).find()
                || !english(body.substring(proof.end()))) {
            throw new IOException("请在引言之后给出明确的数学结果及完整证明，Proof 单独起行。");
        }
        var citations = CITATION.matcher(body);
        var used = new HashSet<Integer>();
        while (citations.find()) {
            String key = citations.group(1);
            if (key.length() > 3 || key.startsWith("0") || Integer.parseInt(key) > search.count()) {
                throw new IOException("正文中的引用编号与前作书目不符。");
            }
            used.add(Integer.parseInt(key));
        }
        if (used.size() != search.count()) throw new IOException("请逐条核对书目与文内引用，补齐缺失的引用位置。");
        // Use the same restricted renderer as the real build, without executing anything in the model's reply.
        ArticleSource.write(draft.title(), draft.body());
        return draft;
    }

    private static boolean english(String text) {
        return ENGLISH_WORD.matcher(text).find() && text.codePoints().noneMatch(
                cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private static void archive(Context context, String location, String text) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        context.ensureCurrent();
        context.notebook().store().saveEvidence(context.id(), location, Optional.empty(), text.getBytes(UTF_8));
        verify(context, location, text);
    }

    private static void verify(Context context, String location, String text) throws IOException {
        byte[] data = text.getBytes(UTF_8);
        var store = context.notebook().store();
        if (!Arrays.equals(data, store.readEvidence(context.id(), location, data.length).orElse(null))) {
            throw new IOException("开题证据未能完整回读，请核对本机论文记录。");
        }
    }
}
