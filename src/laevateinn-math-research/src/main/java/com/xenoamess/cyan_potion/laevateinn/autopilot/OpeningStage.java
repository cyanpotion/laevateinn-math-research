package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.OpeningGoal;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicScouting;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;

import java.io.IOException;
import java.text.Normalizer;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Step 1. Archive the prior-work comparison before building an editable English article. */
public final class OpeningStage implements Stage {
    private static final Pattern INVALID_LAYOUT = Pattern.compile(
            "(?i)\\x60{3}|~{3}|(?m:^#{1,3}\\h+(?:references|bibliography)\\b)|[\\p{Cf}\\p{Cc}&&[^\\n\\t]]");
    private static final Pattern ENGLISH_WORD = Pattern.compile("[A-Za-z]{2,}");
    private static final String UNCONFIRMED = "本轮未确认完整初稿，保留原稿待继续。";
    private static final String BODY = "本轮缺少可用的英文正文。请让莱雯婷在正文栏写出英文段落。";
    private static final String TITLE = "英文题名未能核对。请用单行英文填写题名，去掉署名和联系方式。";
    private static final String PRIOR = "前作资料不全。请逐篇补齐书目、原文位置、适用条件和与本题的差异。";
    private static final String COVERAGE = "前作覆盖情况待核对。请先比较原文的假设和结论，再决定是否继续写稿。";
    private static final String DECISION = "缺少协调者对本版差异、论证和引文的确认。请据实核对 selfCheck。";
    private static final String LAYOUT = "请去掉代码围栏、控制字符和另附的书目。";
    private static final String FORMAT = "稿件格式未通过。请用普通英文段落，检查公式起止符、花括号和数学命令。";
    private static final String PRIVATE = "材料未通过隐私检查。请核对署名、联系方式、本机路径和凭据。";
    private static final String TOO_LONG = "英文稿过长。请缩短正文和公式后重试。";
    private static final String UNSAVED = "阶段稿未能在本机留存。请检查本篇研究目录和写入权限。";

    /** Only the verifier's local gap may be passed here. Never display its raw text or draft digest. */
    public static String failureAdvice(String localGap) {
        if (localGap == null || localGap.length() > 512) return "";
        if (localGap.startsWith("开题稿")
                && ReviewStage.referenceCorrectionNotice(localGap.replaceFirst("^开题稿", "修订稿"))) return localGap;
        int end = localGap.indexOf('\n');
        if (end >= 0) {
            if (!localGap.substring(end + 1).matches("本机已留存未核验的开题阶段稿，仍需完成初稿。记录摘要 [0-9a-f]{64}")) return "";
            localGap = localGap.substring(0, end);
        }
        if (localGap.matches("C[1-9][0-9]{0,3} (缺少对应书目。|缺少同句主张。请把引用标记放在主张同行、句末标点之前。)")) {
            return "请核对引用编号对应的书目，把引用标记放在所引主张的句末标点之前。";
        }
        return switch (localGap) {
            case BODY -> BODY;
            case TITLE, "请核对开题资料的 title 栏，须用一行实质内容填写。" -> TITLE;
            case "请核对开题资料的 channels 栏，须用一行实质内容填写。",
                    "请核对开题资料的 terms 栏，须用一行实质内容填写。",
                    "请核对开题资料的 limits 栏，须用一行实质内容填写。" ->
                    "检索范围和日期由本机记录。补充渠道、检索词或局限时，请写明实际情况或省略该栏。";
            case OpeningStageSearch.NO_PAGES, OpeningStageSearch.PRIOR_FORMAT -> localGap;
            case "请核对开题资料的 locator 栏，须用一行实质内容填写。" ->
                    "前作定位不完整。请补上原文页码或定理编号，再核对适用条件。";
            case PRIOR, "请列出最强前作及其他引用文献，每篇注明原文位置和适用范围。",
                    "请补全前作书目中的作者、题名和年份。", "请核对开题资料的 reference 栏，须用一行实质内容填写。",
                    "请核对开题资料的 assumptions 栏，须用一行实质内容填写。",
                    "请核对开题资料的 result 栏，须用一行实质内容填写。",
                    "请核对开题资料的 comparison 栏，须用一行实质内容填写。" -> PRIOR;
            case DECISION, LAYOUT -> localGap;
            case "请核对开题资料的 url 栏，须用一行实质内容填写。", "前作文献地址格式有误。",
                    "请提供具体文献的公开 HTTPS 永久链接，去除登录信息、跟踪参数和临时授权。",
                    "请核对书目中各条 HTTPS 来源地址。", "请为每条书目列出 HTTPS 来源或 DOI。",
                    "请核对书目中的 DOI，去除查询参数、账号和私人标识。",
                    "请核对前作网址，仅可使用不含私人信息的公开文献链接。" ->
                    "前作链接未通过。请提供具体文献的公开 HTTPS 永久链接或 DOI，去掉私人信息和查询参数。";
            case COVERAGE, "请标明前作对核心问题的覆盖程度。", "核心覆盖与本轮结论矛盾，请重核前作假设、结论及原文位置。",
                    "请核对开题资料的 relation 栏，须用一行实质内容填写。" -> COVERAGE;
            case "请提供英文题名与完整英文正文，先写 # Abstract 和 # Introduction 两节。" ->
                    "初稿结构不全。请用英文写出摘要和引言，分节标题使用 # Abstract 和 # Introduction。";
            case "请在引言之后给出明确的数学结果及完整证明，Proof 单独起行。", "请去掉占位、代码块和重复书目，补齐正文与证明。" ->
                    "请补齐结果和证明。Proof 单独起行，去掉占位文字、代码块和重复书目。";
            case "书目或正文引用为空，不能确认全量覆盖。", "存在未引用的书目，请核对文中用途。",
                    "同一文献请合并成一条，统一引用编号。", "请将引文编号范围逐条展开，如 [1][2][3]。",
                    "含无法清点的引用，请逐条用 [1][2] 标示，将数学区间和下标放入公式。",
                    "书目须连续编号，每行一条，含作者、题名、年份及 HTTPS 来源或 DOI。",
                    "同一书目行含额外编号，请每行只列一条书目。", "书目来源重复，请合并同作版本或核对出处。",
                    "书目须连续编号，每行一条，含作者、题名、年份及末尾的 HTTPS 来源。",
                    "同一书目行含额外编号或链接，请每行只列一条书目和一个末尾来源。" ->
                    "正文与书目未对齐。请合并重复条目，逐条核对引用编号和对应主张。";
            case FORMAT, "请检查数学公式起止符。标题和行内公式不能跨行或放置独立公式。",
                    "请将数学命令放入公式，正文只允许普通文字和分节标题。", "公式含未支持的命令，请使用基础数学语法。",
                    "请检查公式分组、特殊字符或过深嵌套。", "请检查公式中的特殊字符。", "公式中的花括号不成对。" -> FORMAT;
            case PRIVATE, "本轮资料可能含私人信息、凭据或未匿名的盲核材料，请核对后重新授权。" -> PRIVATE;
            case TOO_LONG, "排版后的源码超过 4 MiB，请缩短稿件。", "排版后的源码过长。" -> TOO_LONG;
            case "本机可用内存不足，无法完整处理排版源码。请释放内存后重试。" -> "排版时可用内存不足。请释放内存后重试。";
            case UNSAVED -> UNSAVED;
            default -> "";
        };
    }

    @Override public String format(boolean independent) {
        return """
                先实际联网检索论文、预印本、同义问题、引用链和近期进展，再对照最强前作。勿以同名或摘要相似认定撞题。
                本机从本轮检索回传自动整理检索范围、公开页面和日期。以下三栏均可省略，如需补充，在 data 中用
                channels 记录实际查过的渠道，terms 记录检索词及别名，limits 说明局限和疑问。
                每栏可用单行字符串或字符串数组。仅据实补充，勿照抄示例。
                {"channels":"期刊官网、预印本平台","terms":"finite paths、path incidence","limits":"未能读取付费全文"}
                在 data.prior 按书目顺序列出找到的相关前作和其余引用，数量不限。实际检索未发现匹配前作且初稿无引用，
                填 prior=[]，可继续写稿。勿据此断言首创。缺少论证所需的来源时仍须补查，勿编造或删除必要引用。
                同一文献合并为一条，每项用以下单行字符串
                reference（书目原文，含作者、题名及四位年份，不带编号）、url（该文具体 HTTPS 永久链接，不带查询参数）、
                locator（原文定理号或页码）、assumptions（假设，核实原文确无额外假设时可填“无”）、result（原结论）、
                comparison（与本题的条件、结论及剩余差异）、
                relation（covered 已解决核心问题，partial 部分重合，different 不同）。说明和对照用中文，不得伪造文献。
                同作的多个公开 HTTPS 永久链接和 DOI 可一并写入 reference，此时可省略 url。最后一个 HTTPS 链接为主来源，
                仅有 DOI 时本机用首个 DOI 生成 https://doi.org/… 链接。不要猜测 DOI 或用检索结果页代替原文链接。
                locator 要能定位到所引结论。链接或原文位置尚未核实且仍可补查时，报 INCOMPLETE，在 gaps 中列明文献和待查项。
                逐篇核对原文位置、适用条件和结论。引用别人的说法、类比或相近题名本身都不能证明覆盖。
                """ + TopicScouting.priorWorkCheck() + """
                在相应文献的 comparison 中记录验算和更正。影响论证的疑点未核清时，报 INCOMPLETE 并写入 gaps。
                确认核心已被覆盖时，对相应文献填 covered，报告 COLLISION 并指出原文位置和覆盖证据，
                填 gaps=[]，省略 selfCheck，立即停止写稿，等玩家选择 A 或 C。若尚有疑问，报 INCOMPLETE 并列出缺口。
                初稿未写完且仍可推进时，报 INCOMPLETE。在顶层 summary 中简记仍适用的假设、失败路线及原因、
                中间引理的结论及证明状态、剩余缺口与下一步。按实际进展更新旧线索，指出已纠正的错误，不要只写“同上”。
                重开或上下文压缩后可能只剩最近一轮获准的摘要。不要把关键线索只留在正文、gaps 或工具输出中。
                续写时若有「上轮开题线索（未核实）」，先核对该栏。若工作区仅展示首段，按提示读完 request.txt 中该栏再继续。
                报告 COMPLETE 时完整写出 title（英文题名）和 body（英文正文）。body 从单行 # Abstract 开始，另起段落写摘要，
                再以 # Introduction 开始引言，后文给出定义、完整的数学结果与论证。按内容组织小节，核对每个结果的证明。
                引用标记须与所引主张同行同句，放在句末标点之前，不要另起一行。例如 Trees are connected [1].
                有引用时按 prior 从 1 连续编号，每条都要引用，编号范围须展开如 [1][2]。本机会追加 # References，每行一条，勿另附书目。
                正文为普通段落，节标题用 # 至 ###。不用文档命令、环境、宏、程序或署名。核心缺口如实报告。
                区间、下标和数学命令只放公式内。行内 $...$ 不跨行，独立式 $$...$$ 不放题名或节标题。
                JSON 字符串中每个反斜杠写两次，例如 "$\\\\frac{1}{n}$"。提交前逐个核对命令，未列出的改用基本符号或英文说明。
                """ + ArticleSource.formulaSyntax();
    }

    @Override public String context(Context context) {
        return derived(context) ? "玩家已选择 A。保留原稿，另找有价值的衍生问题，用 derivative 单行写出新目标及价值。"
                + "核对 selfCheck.novelty 时，确认新目标与原题有实质差异，仅改写措辞或符号不算新问题。"
                + "必须针对新目标重新检索、比较并完整写作。若仍被覆盖，保留 derivative，报告撞题并等待决定。"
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
            var goal = OpeningGoal.read(context.notebook().store(), context.id(), event);
            if (goal.isPresent()) return goal.get();
            break;
        }
        if (context.run().step() == 1) return original;
        if (context.run().skipped().contains(1)) return "原题已被覆盖，开题已跳过。请核对当前稿件中的新问题。";
        throw new IOException("本篇衍生问题与存档不符，请先核对第 1 步的目标记录。");
    }

    @Override public boolean needsIndependent(Context context) { return false; }

    /** Reconcile the model's explicit decisions before a format repair can ask for a manuscript. */
    static StageReply reconcile(StageReply reply) throws StageReply.Invalid {
        if (reply.meaning() != Meaning.COMPLETE && reply.meaning() != Meaning.COLLISION) return reply;
        var data = reply.data();
        if (reply.meaning() == Meaning.COLLISION) {
            if (reply.gaps().isEmpty() && consistentCollision(data)) {
                try {
                    ManuscriptSubmission.openingReferences(data);
                } catch (IOException invalid) {
                    throw new StageReply.Invalid(invalid.getMessage());
                }
                return reply;
            }
        } else if (!OpeningStageSearch.declaresCoverage(data)) {
            return reply;
        }
        var gaps = new ArrayList<>(reply.gaps());
        gaps.add(COVERAGE);
        return new StageReply(Meaning.INCOMPLETE, reply.summary(), reply.quote(), gaps, data);
    }

    private static boolean consistentCollision(JsonNode data) {
        var novelty = data.path("selfCheck").path("novelty");
        return !data.hasNonNull("selfCheck") || novelty.isBoolean() && !novelty.booleanValue();
    }

    static String priorPath(int dispatch) {
        return "research/opening/attempt-" + dispatch + "-prior.txt";
    }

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
        boolean deriving = derived(context);
        boolean blocked = coordinator.meaning() == Meaning.BLOCKED && deriving;
        boolean incomplete = coordinator.meaning() == Meaning.INCOMPLETE;
        if (!collision && !blocked && !incomplete && coordinator.meaning() != Meaning.COMPLETE) {
            return Evidence.missing(context, UNCONFIRMED);
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        context.ensureCurrent();
        JsonNode data = coordinator.data();
        if (collision && !consistentCollision(data)) return Evidence.missing(context, COVERAGE);
        var proposed = data.path("derivative");
        if (!deriving && data.hasNonNull("derivative") && (!proposed.isTextual() || !proposed.textValue().isBlank())) {
            return Evidence.missing(context, "玩家尚未选择 A，不得更换研究目标。");
        }
        if (incomplete) {
            var result = OpeningDraft.keep(context, data);
            return result.gaps().equals(List.of(UNCONFIRMED)) ? Evidence.missing(context, draftFailure(data)) : result;
        }
        OpeningStageSearch search;
        String derivative = "";
        Notebook.Draft article = null;
        try {
            if (deriving && !blocked) derivative = OpeningStageSearch.field(data, "derivative");
            search = OpeningStageSearch.parse(data, coordinator.submitted().atZone(ZoneId.systemDefault()).toLocalDate(),
                    coordinator.searchSources(), collision ? derivative : "");
            if (!blocked && collision != search.covered()) {
                return Evidence.missing(context, "核心覆盖与本轮结论矛盾，请重核前作假设、结论及原文位置。");
            }
            if (!collision && !blocked) {
                if (!coordinator.coordinatorApproved()) throw new IOException(DECISION);
                article = manuscript(data, search.references());
            }
        } catch (IOException invalid) {
            // Only the original, still-empty opening can keep a rejected candidate. Never use this
            // fallback once writing the prior comparison, compiling or saving a version has begun.
            if (coordinator.meaning() == Meaning.COMPLETE && !deriving && context.edition() == 0) {
                return OpeningDraft.keep(context, data, invalid.getMessage());
            }
            return Evidence.missing(context, invalid.getMessage());
        }

        if (!derivative.isEmpty()) {
            var card = context.notebook().origin(context.id()).orElseThrow(() -> new IOException("无法核对原选题。"));
            String target = targetKey(derivative);
            if (target.isEmpty() || target.equals(targetKey(card.title())) || target.equals(targetKey(card.question()))) {
                return Evidence.missing(context, "衍生目标仍是原问题，请另找有价值的差异并重新查重。");
            }
        }
        String prior = priorPath(run.history().size());
        String target = OpeningGoal.text(derivative);
        String goal = OpeningGoal.path(context.id(), coordinator.requestId(), target);
        byte[] goalBytes = target.getBytes(UTF_8);
        byte[] priorBytes = search.report().getBytes(UTF_8);
        if (!collision && !derivative.isEmpty()) archive(context, goal, goalBytes);
        archive(context, prior, priorBytes);
        context.ensureCurrent();
        String source = coordinator.requestId();
        // Keep the request ID intact. Bind the exact archived UTF-8 comparison, including transport pages.
        String comparison = prior + "#" + ReferenceStageInventory.sha(priorBytes);
        if (collision || blocked) {
            var check = collision ? Check.OVERLAP : Check.PRIOR_WORK;
            var receipt = new Receipt(check, context.revision(), source, comparison);
            return new Evidence(context.revision(), List.of(receipt),
                    collision ? List.of() : List.of("衍生问题仍有阻碍，已保存本轮调查。"));
        }

        var book = context.notebook();
        int edition = context.edition() + 1;
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        Paper saved;
        try {
            saved = book.saveArticle(context.id(), context.edition(), article.title(), article.body());
        } catch (IOException failure) {
            return compilationFailure(context, failure);
        }
        String revision = LessonBook.archivedRevision(book.store(), context.id(), edition);
        var frozen = new Context(book, context.home(), context.profile(), run, edition, context.targetPercent(), revision);
        frozen.ensureCurrent();
        if (saved.versions().size() != edition || book.draft(context.id(), edition).filter(article::equals).isEmpty()) {
            return Evidence.missing(frozen, "未能回读相符的英文全文与书目。");
        }
        try {
            // Check all source/PDF citation markers. An empty opening still needs the later full audit.
            ReferenceStageInventory.readOpening(frozen);
            PaperPdf.previewCompiled(book.store().readPdf(context.id(), edition), 0, 480);
        } catch (IOException unavailable) {
            return Evidence.missing(frozen, "请核对本版构建记录及 PDF 可读性，逐条对齐正文与 PDF 引用编号。");
        }
        verify(frozen, prior, priorBytes);
        if (!derivative.isEmpty()) verify(frozen, goal, goalBytes);
        frozen.ensureCurrent();
        String folder = String.format(Locale.ROOT, "editions/v%03d/", edition);
        var receipts = new ArrayList<Receipt>();
        receipts.add(new Receipt(Check.PRIOR_WORK, revision, source, comparison));
        if (!derivative.isEmpty()) receipts.add(new Receipt(Check.DERIVATIVE, revision, source, goal));
        receipts.add(new Receipt(Check.MANUSCRIPT, revision, source, folder + "main.tex"));
        receipts.add(new Receipt(Check.BIBLIOGRAPHY, revision, source, folder + "main.tex#References"));
        receipts.add(new Receipt(Check.PDF, revision, source, folder + "main.pdf"));
        receipts.add(new Receipt(Check.BUILD, revision, source, folder + "build.json"));
        return new Evidence(revision, receipts, List.of());
    }

    // Only a recognized proposal defect can be returned to the coordinator after the comparison was saved.
    static Evidence compilationFailure(Context context, IOException failure) throws IOException {
        String correction = ReviewStage.referenceCorrection(failure);
        if (correction == null) throw failure;
        context.ensureCurrent();
        return Evidence.missing(context, correction.replaceFirst("^修订稿", "开题稿"));
    }

    // Explain a declined copy only. These checks cannot authorize a save, a receipt or another request.
    private static String draftFailure(JsonNode data) {
        if (data.hasNonNull("prior") && !data.path("prior").isArray()) return PRIOR;
        if (OpeningStageSearch.declaresCoverage(data)) return COVERAGE;
        String body = data.path("body").textValue();
        if (body == null || !english(body)) return BODY;
        var supplied = data.path("title");
        try {
            String title = !data.hasNonNull("title") || supplied.isTextual() && supplied.textValue().isBlank()
                    ? "Draft" : OpeningStageSearch.field(data, "title");
            if (!english(title)) return TITLE;
            OutboundMaterial.check(body, true);
            ArticleSource.write(title, body);
        } catch (IOException invalid) {
            String advice = failureAdvice(invalid.getMessage());
            return advice.isEmpty() ? FORMAT : advice;
        }
        return body.contains("```") ? FORMAT : UNSAVED;
    }

    static Notebook.Draft manuscript(JsonNode data, String references) throws IOException {
        String title = OpeningStageSearch.field(data, "title");
        String body = data.path("body").isTextual() ? data.path("body").textValue().strip().replace("\r\n", "\n") : "";
        if (!english(title)) throw new IOException(TITLE);
        if (!english(body)) throw new IOException(BODY);
        if (INVALID_LAYOUT.matcher(title).find() || INVALID_LAYOUT.matcher(body).find()) throw new IOException(LAYOUT);
        OutboundMaterial.check(body, true);
        var draft = new Notebook.Draft(title, body + "\n\n" + references);
        int intro = body.indexOf("\n# Introduction\n");
        if (!body.startsWith("# Abstract\n") || intro < 0 || !english(draft.abstractText())) {
            throw new IOException("请提供英文题名与完整英文正文，先写 # Abstract 和 # Introduction 两节。");
        }
        if (!english(body.substring(intro + "\n# Introduction\n".length()))) throw new IOException(BODY);
        // Check the exact assembled draft before saving anything.
        ArticleSource.write(draft.title(), draft.body());
        ReferenceStageInventory.checkOpeningStructure(draft.body());
        return draft;
    }

    static boolean english(String text) {
        return ENGLISH_WORD.matcher(text).find() && text.codePoints().noneMatch(
                cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }

    // Fold full-width ASCII only. NFKC would turn both x² and x₂ into x2.
    static String targetKey(String value) {
        var text = new StringBuilder(value.length());
        value.codePoints().filter(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c))
                .forEach(c -> text.appendCodePoint(c >= 0xff01 && c <= 0xff5e ? c - 0xfee0 : c));
        while (!text.isEmpty() && ".?。".indexOf(text.charAt(text.length() - 1)) >= 0) {
            text.setLength(text.length() - 1);
        }
        return Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
                .replace("<=", "≤").replace(">=", "≥").replace("!=", "≠").replace('-', '−');
    }

    private static void archive(Context context, String location, byte[] data) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        context.ensureCurrent();
        context.notebook().store().saveEvidence(context.id(), location, Optional.empty(), data);
        verify(context, location, data);
    }

    private static void verify(Context context, String location, byte[] data) throws IOException {
        var store = context.notebook().store();
        if (!Arrays.equals(data, store.readEvidence(context.id(), location, data.length).orElse(null))) {
            throw new IOException("开题证据未能完整回读，请核对本机论文记录。");
        }
    }
}
