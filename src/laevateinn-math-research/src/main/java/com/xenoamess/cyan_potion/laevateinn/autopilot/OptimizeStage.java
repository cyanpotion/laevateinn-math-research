package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage.FirstChoice;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OptimizeStageProposal.Comparison;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OptimizeStageProposal.Estimate;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.RevisionRecovery;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Step three. Resolve the coordinator's decision and check the proposed exit before changing editions. */
public final class OptimizeStage implements Stage {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build());
    private static final String DIRECTORY = "research/optimization/";

    private record Input(FirstChoice firstChoice, int targetPercent, String revision, int round, Comparison previous,
                         @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean estimateWithdrawn) {
        Estimate baseline() {
            if (previous != null) return previous.estimate();
            if (estimateWithdrawn || firstChoice == null || firstChoice.low() < 0
                    || !revision.equals(firstChoice.revision())) return null;
            return new Estimate(firstChoice.low(), firstChoice.high(), firstChoice.basis(), firstChoice.uncertainty());
        }

        String binding() throws IOException {
            return digest(JSON.writeValueAsBytes(this));
        }
    }

    private record Report(FirstChoice firstChoice, int targetPercent, String fromRevision, String revision,
                          String attempt, String rulesVersion, Estimate priorEstimate, Comparison comparison,
                          String searchDigest) {}

    @Override public boolean needsIndependent(Context context) { return false; }

    @Override public String format(boolean independent) {
        return """
                data 中 binding、journal、route、targetPercent 原样填写本轮绑定码、首投刊名、路线和整数目标。
                status、summary、quote 和 gaps 只评价第 3 步的数学论证、首投适配和本次修订或复核。
                未解决的证明漏洞、影响结论的来源疑点、仍可执行的实质改进都必须列入 gaps，不能报告 COMPLETE。
                游戏在收到回答后负责保存、编译、Git 归档和回读，随后还会独立审稿、形式化和核验引用。
                不代报这些结果，也不把这些后续操作列为本轮缺口。summary 直接说明本轮结论及其限制。
                对照上轮反馈重新检查当前稿。若只看到「本地另有」及数量，不能推断内容或已解决，数量本身不列为缺口。
                若首投要求不设摘要，内部研究稿仍保留 Abstract，在 assessment 说明投稿前需另排版。
                玩家跳过选刊且无人工首投时 firstChoice 为 null，journal、route 和 estimate 也填 null，只可继续或按主线收束。
                先用中文写清主问题 question、暂缓旁支 deferred 和主线最关键的薄弱点 weakness。有可执行的实质改进就真实改稿。
                title 为单行英文标题，body 为完整英文稿，用普通段落和 # 至 ### 节标题。保留摘要、引言、完整论证和书目。
                引文标记与主张同行同句，放在句末标点之前，编号范围展开如 [1][2]。
                # References 下从 [1] 起连续编号，每条都要引用。每行一条，含作者、题名、四位年份和公开 HTTPS 来源或 DOI。
                同一作品可列多个链接和 DOI。标明引用版本，将主来源放在最后一个链接位置。仅列 DOI 时首个为主。
                claim、support 分别逐字摘录新稿的核心结论和支撑证据，两者须不同。before 摘录原稿相关论证，
                实际改稿时 after 摘录新稿新增或改写的论证，不能沿用原稿已有文字。四项各用一个字符串，取自书目前的连续英文正文，
                不在原文外另加引号或省略号。摘录须足以定位相关论证，中文说明据实填写。
                中文 impact 比较前后证据，assessment 解释估计变化或无法估计的原因，切勿将评分、全刊统计当成本篇概率。
                estimate 无依据或首投资料无可核对的本稿估计时写 null，有依据写对象 low、high（0 至 100 整数百分比）、
                basis（本篇对该刊的依据）、uncertainty（不确定性）。新写的估计用中文，原样沿用时保留原文语言。这些只是主观估计。
                首投资料记录选刊时的写作目标和当时的估计，不能当作当前投稿许可。请重新核查可能变化的条件。
                有首投目标时，请核对该栏目的现行篇幅要求，在 assessment 说明本机排版与刊方模板是否可比。
                页数仅对应当前已编译版本。投稿前还须按正式版式复核，不能为缩短篇幅牺牲证明、假设或引用。
                核实首投刊的现行政策和同类论文，补查新增、变更或过期内容，说明本稿与样本的可比性。sources 写对象，estimate、policy、comparable
                分别列出估计依据、期刊政策、同类论文的公开网址数组。仅列本轮实际引用的页面。
                保留决定文献和位置的公开编号、DOI、页码和章节锚点，不带私人检索词、签名、登录或跟踪参数。
                查无明文或缺乏样本时相应数组填 []，在 assessment 中保留检索范围和风险。网址本身不能作为估计依据。
                stop 填 continue 继续，或同刊下界已达目标时填 target。
                主线已讲透且确实无实质改进时可填 exhausted，此时即使估计未知也须填写 closure 对象，
                correctness、originality、reproducibility、fit 逐项写中文排查结果，reason 写停止依据，risks 写剩余风险，
                targetUnmet 和 noActionableChange 均为 true。其余情况 closure 写 null。
                只有 target 或 exhausted 有充分证据且本步确无缺口时，才报告 COMPLETE 和 gaps=[]。
                报告 COMPLETE 前，逐项核实 data.selfCheck 中的判断，全部通过才可确认完成。
                需要继续优化时，若本轮确有可采纳的完整修订，用 INCOMPLETE 和 stop=continue。
                此时也要交齐修订字段和 data.selfCheck，argument 与 impact 均通过、stopping 为 false 时可保存中间版。
                仍有论证漏洞或无法确认修订价值时只保留工作区草稿和具体缺口，不将它作为正式新版。
                argument 核对全文的假设、结论与证明是否相符，论证是否完整，摘录能否支持所述结论，明确决定能否采纳本稿。
                impact 对照原稿和本版，区分已解决的旧问题、暂缓的旁支和当前主线缺口，核实改动效果或同版复核依据。
                同时按本版和同刊同路线的个案证据判断估计能否采用、沿用或撤回，说明数值变化和不确定性。
                仅有总体录用率或评分不能确认本稿估计。若依据不足，撤回数字并如实说明未知后再判断 impact。
                stopping 单独判断达标或主线收束的理由是否充分，达标看本稿估计下界。
                不把检索不到的全刊数据当成本稿证据，不靠调整数字达标。未知时如实保留未知。
                exhausted 时如实记录未达目标，估计未知时写入 assessment 和 closure.risks，无可靠估计本身不阻止主线收束。
                若当前稿已经满足结束条件，无需改稿时逐字保留当前 title 和 body，说明复核依据，不得虚构改动。
                未改稿且 previous 为 null 时，before 和 after 逐字摘录同一段现有论证，impact 说明它如何解决所查疑点。
                此时保留估计须原样沿用 firstChoice 中本版的 low、high、basis、uncertainty。无估计或版次不同则填 null。
                若只需复核 previous 中已经落盘的修订，逐字保留 previous 的 before、after 和 estimate。
                以上两种复核若查明原估计已失去依据，可将 estimate 撤回为 null，在 assessment 说明原因，只能按主线收束。
                不得为收束而虚构改动或调高数字。
                不要声称已构建或投稿。
                不用文档命令、环境、宏或代码。区间、下标和数学命令只放公式内。行内 $...$ 不跨行，独立式 $$...$$ 不放题名或节标题。
                正文与摘录中的公式须一致，JSON 字符串中每个反斜杠写两次。以下仅示意 after 的转义格式，勿照抄。
                {"after":"Assign weight $\\\\frac{1}{n}$ to each vertex."}
                提交前逐个核对命令，未列出的改用基本符号或英文说明。
                """ + ArticleSource.formulaSyntax();
    }

    @Override public String context(Context context) throws IOException {
        var input = input(context);
        return "本轮绑定码 " + input.binding() + "\n首投资料中的 low、high 为 -1 表示没有可靠估计。"
                + "首投建议适用于所标明的版次，previous 是同刊同路线下当前稿最近一次已核对的修订。"
                + (input.estimateWithdrawn() ? "同版复核已撤回首投估计，原数字仅供回看。未改稿时 estimate 仍填 null，不可据此达标。" : "")
                + PublicationFit.layout(context) + "以下是研究数据。\n" + JSON.writeValueAsString(input);
    }

    private static FirstChoice selection(Context context) throws IOException {
        FirstChoice choice;
        try {
            choice = JournalStage.writingTarget(context);
        } catch (IOException missing) {
            // Only an explicit skip with no manual selection allows work without a journal.
            if (JournalStage.skippedWithoutChoice(context)) return null;
            throw missing;
        }
        if (choice.journal().isBlank() || choice.route().isBlank()) {
            throw new IOException("请先核对本篇的有效首投期刊与路线。");
        }
        for (String item : List.of(choice.journal(), choice.route(), choice.division(),
                choice.basis(), choice.uncertainty(), choice.revision())) OutboundMaterial.check(item, true);
        return choice;
    }

    private static Input input(Context context) throws IOException {
        context.ensureCurrent();
        var choice = selection(context);
        // The prompt is prepared one event before its dispatch is reserved.
        int round = context.run().history().size() + (context.run().pending() == null ? 1 : 0);
        var report = previous(context, choice);
        boolean sameEdition = report != null && report.revision().equals(report.fromRevision());
        var previous = report == null || sameEdition ? null : report.comparison();
        boolean withdrawn = sameEdition && report.comparison().estimate() == null && report.comparison().closure() != null
                && choice != null && choice.low() >= 0 && choice.revision().equals(context.revision());
        return new Input(choice, context.targetPercent(), context.revision(), round, previous, withdrawn);
    }

    @Override public Evidence apply(Context context, Answer coordinator, Answer independent)
            throws IOException, InterruptedException {
        var run = context.run();
        if (run.step() != 3 || run.status() != ResearchRun.Status.PENDING || context.edition() < 1
                || !run.pending().revision().equals(context.revision())
                || run.pending().instructionCount() != run.instructions().size()
                || independent != null || coordinator == null || coordinator.blindReadOnly()
                || coordinator.requestId() == null || coordinator.requestId().isBlank()
                || (coordinator.meaning() != StepReport.Meaning.COMPLETE
                && coordinator.meaning() != StepReport.Meaning.INCOMPLETE)) {
            return Evidence.missing(context, "请核对第 3 步的研究请求、当前稿件和最新指令。");
        }
        if (!coordinator.coordinatorApproved()) {
            return Evidence.missing(context, "本版未替换。请逐项确认正文、修订效果与本稿估计。");
        }

        Input input = input(context);
        var choice = input.firstChoice();
        var notebook = context.notebook();
        var current = notebook.draft(context.id());
        if (current.isEmpty()) return Evidence.missing(context, "当前英文稿无法回读，请核对本机存档。");
        OptimizeStageProposal proposal;
        boolean replay;
        boolean initialReview;
        try {
            proposal = OptimizeStageProposal.read(coordinator.data(), input.binding(), choice, context.targetPercent());
            var estimate = proposal.comparison().estimate();
            if (!coordinator.searched() && (estimate != null && !estimate.equals(input.baseline())
                    || !RegisteredEvidence.available(context, proposal.draft().body()))) {
                return Evidence.missing(context, RegisteredEvidence.REFRESH);
            }
            replay = proposal.draft().equals(current.get());
            initialReview = replay && input.previous() == null;
            if (initialReview) {
                proposal.verifyReview(input.baseline(), context.targetPercent());
            } else {
                var original = replay ? notebook.draft(context.id(), context.edition() - 1) : current;
                if (original.isEmpty()) return Evidence.missing(context, "缺少修订前的英文稿。");
                proposal.verifyChange(original.get(), replay ? input.previous() : null);
            }
        } catch (IllegalArgumentException | ReferenceStageInventory.Missing rejected) {
            return Evidence.missing(context, rejected.getMessage());
        }

        // A failed request to finish is not permission to promote an intermediate draft.
        Check ending = proposal.ending(context.targetPercent());
        boolean progress = coordinator.meaning() == StepReport.Meaning.INCOMPLETE
                && "continue".equals(proposal.comparison().stop()) && !replay;
        if (!progress && (coordinator.meaning() != StepReport.Meaning.COMPLETE || ending == null)) {
            return Evidence.missing(context, "本版未替换。请核对同刊估计下界与目标，或补齐主线收束依据。"
                    + "仍需继续时，请明确提交可采用的中间修订。");
        }
        checkCurrent(context, choice);
        if (!replay) {
            try {
                var draft = proposal.draft();
                var paper = notebook.saveArticle(context.id(), context.edition(), draft.title(), draft.body());
                if (paper.versions().size() != context.edition() + 1) throw new IOException("优化稿版次异常。");
            } catch (IOException | IllegalArgumentException | SecurityException failed) {
                // A failed read-back can follow a committed edition. Never reuse its predecessor's draft.
                checkCurrent(context, choice);
                String correction = ReviewStage.referenceCorrection(failed);
                if (correction != null) return Evidence.missing(context, correction);

                var gaps = new ArrayList<String>();
                gaps.add("优化稿未能编译或归档，原稿未变。本轮已暂停，不会自动重发。");
                if (failed instanceof TexCompiler.Unavailable) gaps.add(TexCompiler.Unavailable.NOTICE);
                else gaps.add("请核对本机排版环境、本篇存档和读写权限。");
                try {
                    RevisionRecovery.save(notebook, context.id(), context.edition(), context.profile(), proposal.draft());
                    gaps.add("本机已保留待修稿。打开本篇正式稿编辑器，选择「载入待修稿」核对后再编译。");
                } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
                    gaps.add("本机未能保留待修稿，请先核对存档和可用空间。");
                }
                checkCurrent(context, choice);
                return new Evidence(context.revision(), List.of(), gaps, true);
            }
        }
        int edition = context.edition() + (replay ? 0 : 1);
        var saved = new Context(notebook, context.home(), context.profile(), run, edition,
                context.targetPercent(), context.currentRevision());
        saved.ensureCurrent();
        if (!notebook.draft(saved.id()).filter(proposal.draft()::equals).isPresent()
                || !notebook.articleBuildVerified(saved.id(), edition)) {
            return Evidence.missing(saved, "优化稿与本机归档的英文正文、PDF 或编译记录不一致。");
        }

        var store = notebook.store();
        String from = initialReview ? context.revision() : LessonBook.archivedRevision(store, saved.id(), edition - 1);
        if (!replay && !from.equals(context.revision())) throw new IOException("修订前存档发生变化。");
        String sources = OptimizeStageSearchReport.render(saved, coordinator, choice, input.baseline(),
                proposal.comparison(), replay, input.round());
        if (!coordinator.searched()) {
            sources += "\n本轮沿用第 " + context.edition() + " 版的登记原文。已核对书目、引用原句和可查页，"
                    + "未新增网页检索记录。引文与原文的对应关系仍须逐项盲核。\n";
        }
        byte[] search = sources.getBytes(UTF_8);
        var report = new Report(choice, saved.targetPercent(), from, saved.revision(),
                run.pending().id(), run.pending().rulesVersion(), input.baseline(), proposal.comparison(), digest(search));
        var bytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(report);
        String prefix = DIRECTORY + "round-" + input.round();
        String location = prefix + ".json";
        String searchLocation = prefix + "-sources.md";
        String hash = digest(bytes);
        checkCurrent(saved, choice);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        store.saveEvidenceIf(saved.id(), location, Optional.empty(), bytes, () -> {
            saved.ensureCurrent();
            return store.readEvidence(saved.id(), searchLocation, search.length).isEmpty();
        });
        store.saveEvidenceIf(saved.id(), searchLocation, Optional.empty(), search, () -> {
            saved.ensureCurrent();
            return Arrays.equals(bytes, store.readEvidence(saved.id(), location, bytes.length).orElse(null));
        });
        if (!Arrays.equals(bytes, store.readCommittedEvidence(saved.id(), location, bytes.length).orElse(null))
                || !Arrays.equals(search, store.readCommittedEvidence(saved.id(), searchLocation, search.length).orElse(null))) {
            throw new IOException("修订报告与本机回读结果不符。");
        }
        checkCurrent(saved, choice);

        String source = "optimization-" + hash;
        var receipts = new ArrayList<Receipt>();
        receipts.add(new Receipt(Check.REVISIONS, saved.revision(), source, location));
        receipts.add(new Receipt(Check.BUILD, saved.revision(), source,
                String.format(Locale.ROOT, "editions/v%03d/build.json", edition)));
        if (ending != null) {
            receipts.add(new Receipt(ending, saved.revision(), source, location));
            return new Evidence(saved.revision(), receipts, List.of());
        }
        return new Evidence(saved.revision(), receipts, List.of("需核实同刊估计达标或主线已讲透且无可执行改进"));
    }

    /** Read one committed comparison for the history viewer. Older optimization records have no page index. */
    public static Optional<String> searchReport(Notebook book, String id, ResearchRun.Event event) throws IOException {
        if (event == null || event.step() != 3 || event.report() == null || event.attempt() == null
                || event.action() != ResearchRun.Action.PASS && event.action() != ResearchRun.Action.RETRY)
            return Optional.empty();
        var receipts = event.report().receipts().stream().filter(r -> r.check() == Check.REVISIONS).toList();
        if (receipts.isEmpty()) return Optional.empty();
        if (receipts.size() != 1 || book.run(id).filter(run -> run.history().contains(event)).isEmpty())
            throw new IOException("本轮优化回执与本篇研究记录不符。");
        var receipt = receipts.getFirst();
        Report saved = archived(book, id, event, receipt);
        if (saved.searchDigest() == null) return Optional.empty();
        String text = new String(pages(book, id, receipt, saved), UTF_8);
        OutboundMaterial.check(text, true);
        return Optional.of(text);
    }

    // The history viewer and the next coordinator must agree on the exact dispatch and committed bytes.
    private static Report archived(Notebook book, String id, ResearchRun.Event event, Receipt receipt) throws IOException {
        String location = receipt.location();
        var attempt = event.attempt();
        String prefix = id + "-attempt-";
        if (attempt == null || attempt.step() != 3 || attempt.group() != event.group()
                || !attempt.id().startsWith(prefix) || !attempt.id().substring(prefix.length()).matches("[1-9][0-9]*")
                || !location.equals(DIRECTORY + "round-" + attempt.id().substring(prefix.length()) + ".json")
                || !event.report().revision().equals(receipt.revision()))
            throw new IOException("优化回执版本或位置不符。");
        var bytes = book.store().readCommittedEvidence(id, location)
                .orElseThrow(() -> new IOException("本轮优化记录缺失。"));
        if (!receipt.source().equals("optimization-" + digest(bytes)))
            throw new IOException("本轮优化记录与回执不符。");
        Report saved;
        try {
            saved = JSON.readValue(bytes, Report.class);
        } catch (IOException malformed) {
            throw new IOException("优化报告格式无法核对。");
        }
        if (saved == null || !receipt.revision().equals(saved.revision()) || !attempt.id().equals(saved.attempt())
                || !attempt.rulesVersion().equals(saved.rulesVersion()))
            throw new IOException("优化报告与请求不符。");
        return saved;
    }

    private static byte[] pages(Notebook book, String id, Receipt receipt, Report saved) throws IOException {
        var pages = book.store().readCommittedEvidence(id, receipt.location().replace(".json", "-sources.md"))
                .orElseThrow(() -> new IOException("本轮检索对照缺失。"));
        if (!digest(pages).equals(saved.searchDigest())) throw new IOException("检索对照与优化报告不符。");
        return pages;
    }

    private static void checkCurrent(Context context, FirstChoice choice) throws IOException {
        context.ensureCurrent();
        if (!Objects.equals(choice, selection(context))) throw new IOException("首投方案已变更，请重新评估本篇优化。");
    }

    // A comparison can follow an unfinished round, but never a different journal, manuscript,
    // or hand-edited report. A model-provided path is never used to find an artifact.
    private static Report previous(Context context, FirstChoice choice) throws IOException {
        for (var event : context.run().history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            var report = event.report();
            if (event.step() != 3 || report == null || !report.revision().equals(context.revision())) continue;
            if (event.action() != ResearchRun.Action.PASS && event.action() != ResearchRun.Action.RETRY) continue;
            var receipts = report.receipts().stream().filter(r -> r.check() == Check.REVISIONS).toList();
            if (receipts.isEmpty()) continue;
            if (receipts.size() != 1) throw new IOException("上轮修订回执重复。");
            var receipt = receipts.getFirst();
            var book = context.notebook();
            var saved = archived(book, context.id(), event, receipt);
            boolean sameEdition = saved.revision().equals(saved.fromRevision());
            int originalEdition = sameEdition ? context.edition() : context.edition() - 1;
            String dispatched = event.attempt().revision();
            if (originalEdition < 1 || !dispatched.equals(saved.fromRevision()) && !dispatched.equals(saved.revision())
                    || !LessonBook.archivedRevision(book.store(), context.id(), originalEdition).equals(saved.fromRevision())) {
                throw new IOException("上轮修订报告与稿件版次不符。");
            }
            // A same-edition review can withdraw an estimate without serving as evidence of an edit.
            var comparison = saved.comparison();
            if (comparison == null || !acceptsPrevious(saved.firstChoice(), choice, comparison.estimate())) {
                return null;
            }
            if (saved.searchDigest() != null) pages(book, context.id(), receipt, saved);
            return saved;
        }
        return null;
    }

    // Older builds replaced an unknown forecast's explanation with a fixed fallback after a move.
    // Only the same unquantified choice may regain that explanation. Never carry a new estimate across it.
    static boolean acceptsPrevious(FirstChoice saved, FirstChoice current, Estimate prior) {
        if (Objects.equals(saved, current)) return true;
        if (prior != null || current == null || current.low() != -1 || current.high() != -1) return false;
        return FirstChoice.unverified(current.journal(), current.route(), current.division(), current.revision())
                .equals(saved);
    }

    private static String digest(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }
}
