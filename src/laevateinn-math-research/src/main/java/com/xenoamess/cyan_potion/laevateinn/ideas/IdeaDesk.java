package com.xenoamess.cyan_potion.laevateinn.ideas;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A private, edition-scoped view of the conjecture book. Only native human input may call save. */
public final class IdeaDesk {
    private static final String MISSING = "请先打开论文并保存一版稿件，再打开猜想簿。";
    private static final String UNAVAILABLE = "暂时读不到所选版本或猜想簿，请核对本机存档后再试。";
    private static final int PAGE_SIZE = 6;
    private static final int EVIDENCE_PAGE_SIZE = 12;
    private static final String HISTORY_FORM = """
            # 第 %d 版猜想簿只供查阅。保留版签，每次只填一种操作。
            版签=%s
            操作=检索
            # 检索时各项可留空。填写猜想号可查原条目及直接修订版。
            猜想号=
            关键词=
            # 可选无证据、待复核、已否决、有限实验、纸面证明、反例或前作。
            状态筛选=
            检索页=
            # 操作改为回顾时，只填猜想号和可选的回顾页，查看证据与复核理由。
            回顾页=
            """;
    private static final String FORM = """
            # 本次只填一组。每项一行，保留版签。
            版签=%s
            操作=猜想
            # 新猜想只需陈述和条件。改写旧猜想时另填猜想号及理由。
            陈述=
            条件=
            动机=
            卡点=
            # 也可把操作改为证明、反例、实验、前作、复核或回顾，填写下列对应项。
            猜想号=
            # 证明和反例均需核对假设。手录证明不代表形式化通过。
            假设核对=
            # 证明
            证明正文=
            依赖核对=
            # 反例
            对象=
            违反结论=
            复验=
            # 实验
            范围=
            检查数=
            枚举或种子=
            程序=
            输出=
            # 前作仅记录实际核对过的原文。请用题名或 DOI，勿粘贴网址。前作结论填证明或否定。
            原作者=
            文献=
            出处版本=
            原文定位=
            覆盖关系=
            前作结论=
            # 复核时填证据号、决定和理由。决定可填采纳、否决或重查。请保留复核签。
            复核签=%s
            证据号=
            决定=
            理由=
            # 回顾按新到旧列出证据，回顾页留空看第一页。
            回顾页=
            # 操作改为检索可翻看本版全部记录。可选填关键词或猜想号，后者会列出原条目及其直接修订。
            关键词=
            # 状态筛选可填无证据、待复核、已否决、有限实验、纸面证明、反例或前作。只看本版手录。
            状态筛选=
            检索页=
            # 操作改为放入思维池，填猜想号并另写以下两项。选题转入后待评，不会自动开题。
            # 题名、问题和本版来源标记会进入抽题历史，后续经你确认可随抽题请求发送。
            # 不复制猜想簿内容。确认转入填是。用题卡来源作检索关键词可找回本版猜想。
            选题标题=
            研究问题=
            确认转入=
            # 猜想号与证据号可填完整编号或唯一的前八位。最近的记录如下。
            """;
    static final Pattern PRIVATE = Pattern.compile(
            "(?i)([a-z]:[/\\\\]|\\\\\\\\|/(?:home|users|tmp|var|mnt|root|opt|srv|media|volumes)/"
            + "|(?:^|[\\s\\p{Z}\\p{Ps}\\p{Pi}=:：\"'])/[^/\\s]+/|(?:file|https?)://|@|sk[-_]"
            + "|bearer\\s+|token\\s*[:=]|api[-_ ]?key|password|github_pat_|gh[pousr]_|密码|令牌|密钥"
            + "|[\\p{Cf}\\p{Cc}\\p{Cs}\\p{Zl}\\p{Zp}])");
    private final ConjectureBook book;
    private final Source source;
    private final String ticket;

    private IdeaDesk(Notebook notebook, String paperId, int edition, Path profile) throws IOException {
        book = new ConjectureBook(profile, notebook.store());
        if (notebook.kind(paperId) == Notebook.Kind.IMPORTED && notebook.store().pdf(paperId, edition).isEmpty()) {
            throw new IOException("缺少导入版原稿");
        }
        source = book.source(paperId, edition, "猜想簿手录", "");
        ticket = UUID.nameUUIDFromBytes((paperId + "/" + edition + "/" + source.manuscriptDigest()).getBytes(UTF_8))
                .toString().substring(0, 18);
    }

    /** Show recent local entries for this edition. No other manuscript is consulted. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return reportText(MISSING);
        try {
            return new IdeaDesk(notebook, paperId, edition, profile).summary();
        } catch (IOException unavailable) {
            return reportText(UNAVAILABLE);
        }
    }

    /** A discussion candidate with counts only. Free text and local identifiers stay in the book. */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return "";
        try {
            var desk = new IdeaDesk(notebook, paperId, edition, profile);
            var entries = desk.pages();
            if (entries.isEmpty()) return "";
            var experiments = new ReviewCounts();
            var examples = new ReviewCounts();
            var proofs = new ReviewCounts();
            var prior = new ReviewCounts();
            int empty = 0, conflicts = 0;
            for (Page entry : entries) {
                var findings = desk.evidence(entry);
                if (findings.isEmpty()) {
                    empty++;
                    continue;
                }
                var reviews = latestReviews(entry);
                for (var item : findings) {
                    var counts = switch ((Evidence) item.change()) {
                        case Experiment ignored -> experiments;
                        case Counterexample ignored -> examples;
                        case PaperProof ignored -> proofs;
                        case PriorArt ignored -> prior;
                    };
                    counts.add(reviews.get(item.id()));
                }
                if (summary(findings, reviews).conflict()) conflicts++;
            }
            String other = proofs.line("纸面证明") + prior.line("前作");
            return "本版手录猜想共 " + entries.size() + " 条，其中 " + empty
                    + (other.isEmpty() ? " 条尚无本版实验或反例。\n" : " 条尚无本版证据。\n")
                    + experiments.line("有限实验") + examples.line("反例") + other
                    + (conflicts == 0 ? "" : conflicts + " 条猜想有结论冲突，须重新复核。\n")
                    + "复核只统计最近一次人工判断。有限实验不能证明一般结论。";
        } catch (IOException unavailable) {
            return "";
        }
    }

    private static final class ReviewCounts {
        private long pending, accepted, rejected, reopened;

        void add(Review review) {
            if (review == null) {
                pending++;
                return;
            }
            switch (review.decision()) {
                case ACCEPT -> accepted++;
                case REJECT -> rejected++;
                case REOPEN -> reopened++;
            }
        }

        String line(String kind) {
            long count = pending + accepted + rejected + reopened;
            return count == 0 ? "" : kind + "共 " + count + " 项，待复核 " + pending + " 项，人工采纳 " + accepted
                    + " 项，已否决 " + rejected + " 项，待重查 " + reopened + " 项。\n";
        }
    }

    /** Build the player-editable form stamped with the selected paper and the verified source bytes. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return MISSING;
        try {
            var desk = new IdeaDesk(notebook, paperId, edition, profile);
            var pages = desk.pages();
            var text = new StringBuilder(FORM.formatted(desk.ticket, IdeaReviews.stamp(desk.ticket, pages, desk.source)));
            for (Page page : pages.stream().limit(PAGE_SIZE).toList()) {
                text.append("# ").append(code(page.id())).append("  ").append(brief(page.statement().precise(), 24)).append('\n');
            }
            return text.toString();
        } catch (IOException unavailable) {
            return UNAVAILABLE;
        }
    }

    public static String historyTemplate(Notebook notebook, String paperId, int edition, Path profile) throws IOException {
        var desk = new IdeaDesk(notebook, paperId, edition, profile);
        return HISTORY_FORM.formatted(edition, desk.ticket);
    }

    public static String historyQuery(Notebook notebook, String paperId, int edition, Path profile, String form)
            throws IOException {
        return submit(notebook, paperId, edition, profile, form, true);
    }

    /** Record one human observation or review. Never alter a manuscript or request model work. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        return submit(notebook, paperId, edition, profile, form, false);
    }

    private static String submit(Notebook notebook, String paperId, int edition, Path profile, String form,
                                 boolean readOnly) throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return MISSING;
        try {
            var desk = new IdeaDesk(notebook, paperId, edition, profile);
            var request = IdeaForm.parse(form, desk.ticket);
            if (request.get("操作").equals("回顾") || request.get("操作").equals("检索")) {
                return desk.query(request);
            }
            if (readOnly || notebook.store().open(paperId).versions().size() != edition) {
                return "历史版本仅供检索和回顾，请切换到最新版后再记录。";
            }
            if (request.get("操作").equals("复核")) {
                return IdeaReviews.locked(profile, () -> desk.apply(request, notebook.topics()));
            }
            return desk.apply(request, notebook.topics());
        } catch (IdeaForm.Invalid invalid) {
            return invalid.getMessage();
        } catch (IOException unavailable) {
            return UNAVAILABLE;
        }
    }

    private static String code(UUID id) {
        return id.toString().substring(0, 8);
    }

    private static boolean matches(UUID id, String ref) {
        return code(id).equalsIgnoreCase(ref) || id.toString().equalsIgnoreCase(ref);
    }

    private static String visible(String text) {
        return PRIVATE.matcher(text).find() ? "〔已隐藏〕" : text;
    }

    private static String brief(String text, int limit) {
        text = visible(text);
        return text.codePointCount(0, text.length()) <= limit ? text
                : text.substring(0, text.offsetByCodePoints(0, limit)) + "…";
    }

    private List<Page> pages() throws IOException {
        // A shared conjecture may receive evidence on another edition while this one is read-only.
        record Recent(Page page, long recordedAt) {}
        var entries = new ArrayList<Recent>();
        for (Page page : book.pages()) {
            var findings = new HashSet<UUID>();
            Item latest = null;
            for (var item : page.history()) {
                switch (item.change()) {
                    case Link link when source.equals(link.source()) -> latest = item;
                    case Evidence evidence when source.equals(evidence.source()) -> {
                        findings.add(item.id());
                        latest = item;
                    }
                    case Review review when findings.contains(review.evidenceId()) -> latest = item;
                    default -> { }
                }
            }
            if (latest != null) entries.add(new Recent(page, latest.recordedAt()));
        }
        return entries.stream().sorted(Comparator.comparingLong(Recent::recordedAt).reversed()
                .thenComparing(entry -> entry.page().id())).map(Recent::page).toList();
    }

    private String summary() throws IOException {
        var entries = pages();
        var out = new StringBuilder(reportText("猜想簿  ·  第 ") + source.edition() + reportText(" 版  ·  ") + entries.size() + reportText(" 条\n"));
        if (entries.isEmpty()) return out + reportText("先写一句能判断真假的陈述，列出适用条件。记录只留在本机。");
        out.append(reportText("仅列本版手录。有限实验不能证明一般结论。填猜想号可回顾更多记录。\n"));
        if (entries.size() > PAGE_SIZE) out.append(reportText("先列最近六条。用右侧表单的检索操作可按关键词查找或翻页。\n"));
        for (Page entry : entries.stream().limit(PAGE_SIZE).toList()) out.append(describe(entry, 0));
        return out.toString();
    }

    private boolean contains(Page page, String keyword) {
        if (keyword.isEmpty()) return true;
        var s = page.statement();
        for (var text : List.of(page.id().toString(), topicOrigin(page), s.precise(), s.conditions(), s.motivation(),
                s.openQuestion(), page.relationship())) {
            if (!PRIVATE.matcher(text).find() && text.toLowerCase(Locale.ROOT).contains(keyword)) return true;
        }
        return false;
    }

    private String search(List<Page> entries, Page original, IdeaForm form) {
        String keyword = form.get("关键词").toLowerCase(Locale.ROOT);
        int section = form.page("检索页");
        String filter = form.get("状态筛选");
        var found = entries.stream().filter(p -> original == null || original.id().equals(p.id())
                        || original.id().equals(p.parent())).filter(p -> contains(p, keyword))
                .filter(p -> filter.isEmpty() || filter.equals(summary(evidence(p), latestReviews(p)).label()))
                .toList();
        if (found.isEmpty()) return "本版没有符合条件的猜想。";
        int sections = Math.ceilDiv(found.size(), PAGE_SIZE);
        if (section > sections) return "本次检索共 " + sections + " 页，请调整检索页。";
        var out = new StringBuilder("本版检索  ·  " + found.size() + " 条  ·  第 " + section + " / " + sections + " 页\n");
        out.append("按最近记录排序。填完整猜想号可回顾证据。有限实验不能证明一般结论。\n");
        for (Page entry : found.stream().skip((long) (section - 1) * PAGE_SIZE).limit(PAGE_SIZE).toList()) {
            out.append(describe(entry, 0));
        }
        return out.toString();
    }

    private List<Item> evidence(Page page) {
        return page.history().reversed().stream()
                .filter(i -> i.change() instanceof Evidence e && source.equals(e.source())).toList();
    }

    private static Map<UUID, Review> latestReviews(Page entry) {
        var status = new HashMap<UUID, Review>();
        for (var item : entry.history()) {
            if (item.change() instanceof Review review) status.put(review.evidenceId(), review);
        }
        return status;
    }

    // Only summarize decisions linked to this exact edition. A global book inspection would
    // reopen other manuscripts and could turn their evidence into a claim about this draft.
    private record Summary(String label, boolean conflict) {}

    private static Summary summary(List<Item> findings, Map<UUID, Review> reviews) {
        if (findings.isEmpty()) return new Summary(reportText("无证据"), false);
        boolean positive = false, negative = false, prior = false, finite = false;
        boolean pending = false, suspended = false;
        for (var item : findings) {
            var review = reviews.get(item.id());
            if (review == null || review.decision() == Decision.REOPEN) {
                pending = true;
                if (review != null && !(item.change() instanceof Experiment)) suspended = true;
                continue;
            }
            if (review.decision() == Decision.REJECT) continue;
            switch ((Evidence) item.change()) {
                case Experiment ignored -> finite = true;
                case PaperProof ignored -> positive = true;
                case Counterexample ignored -> negative = true;
                case PriorArt work -> {
                    prior = true;
                    if (work.outcome() == Outcome.PROVED) positive = true;
                    else negative = true;
                }
            }
        }
        if (suspended || positive && negative) return new Summary(reportText("待复核"), positive && negative);
        if (prior) return new Summary(reportText("前作"), false);
        if (positive) return new Summary(reportText("纸面证明"), false);
        if (negative) return new Summary(reportText("反例"), false);
        if (pending) return new Summary(reportText("待复核"), false);
        return new Summary(finite ? reportText("有限实验") : reportText("已否决"), false);
    }

    private String describe(Page entry, int section) {
        return describe(entry, section, evidence(entry));
    }

    private String describe(Page entry, int section, List<Item> findings) {
        boolean detail = section > 0;
        var status = latestReviews(entry);
        var s = entry.statement();
        var out = new StringBuilder(reportText("\n猜想号 ") + entry.id());
        if (entry.parent() != null) out.append(reportText("\n由 ")).append(entry.parent()).append(reportText(" 修订"));
        out.append("\n").append(detail ? visible(s.precise()) : brief(s.precise(), 64))
                .append(reportText("\n条件  ")).append(detail ? visible(s.conditions()) : brief(s.conditions(), 48)).append('\n');
        if (detail) {
            if (!entry.relationship().isBlank()) out.append(reportText("变化  ")).append(visible(entry.relationship())).append('\n');
            if (!s.motivation().isBlank()) out.append(reportText("动机  ")).append(visible(s.motivation())).append('\n');
            if (!s.openQuestion().isBlank()) out.append(reportText("卡点  ")).append(visible(s.openQuestion())).append('\n');
        }
        int count = detail ? EVIDENCE_PAGE_SIZE : 2;
        var state = summary(findings, status);
        out.append(reportText("本版记录  ")).append(state.label());
        if (state.conflict()) out.append(reportText("  ·  已采纳证据的结论冲突，请回顾并重查。"));
        out.append('\n');
        if (findings.isEmpty()) out.append(reportText("尚无实验或反例。\n"));
        int sections = Math.max(1, Math.ceilDiv(findings.size(), count));
        if (section > sections) return reportText("这条猜想的回顾共 ") + sections + reportText(" 页，请调整回顾页。");
        int offset = detail ? (section - 1) * count : 0;
        for (var item : findings.stream().skip(offset).limit(count).toList()) {
            var decision = status.get(item.id());
            String label = decision == null ? reportText("待复核") : switch (decision.decision()) {
                case ACCEPT -> reportText("人工采纳");
                case REJECT -> reportText("已否决");
                case REOPEN -> reportText("待重查");
            };
            out.append(reportText("证据号 ")).append(detail ? item.id() : code(item.id())).append("  ·  ").append(label).append("  ·  ");
            if (item.change() instanceof Experiment experiment) {
                out.append(reportText("有限实验  ")).append(detail ? visible(experiment.range()) : brief(experiment.range(), 40)).append(reportText("，检查 "))
                        .append(experiment.tested()).append(reportText(" 个对象\n"));
                if (detail) out.append(reportText("方法  ")).append(visible(experiment.enumerationOrSeed()))
                        .append(reportText("\n程序  ")).append(visible(experiment.program()))
                        .append(reportText("\n输出  ")).append(visible(experiment.output())).append('\n');
            } else if (item.change() instanceof PaperProof proof) {
                out.append(reportText("纸面证明  ·  未核验 Lean 或 Comparator。\n"));
                if (detail) out.append(reportText("证明正文  ")).append(visible(proof.proof()))
                        .append(reportText("\n假设核对  ")).append(visible(proof.hypothesesChecked()))
                        .append(reportText("\n依赖核对  ")).append(visible(proof.dependencyAudit())).append('\n');
            } else if (item.change() instanceof PriorArt work) {
                out.append(work.outcome() == Outcome.PROVED ? reportText("前作证明  ") : reportText("前作否定  "))
                        .append(detail ? visible(work.publication()) : brief(work.publication(), 46)).append('\n');
                if (detail) out.append(reportText("原作者  ")).append(visible(work.authors()))
                        .append(reportText("\n出处版本  ")).append(visible(work.version()))
                        .append(reportText("\n原文定位  ")).append(visible(work.location()))
                        .append(reportText("\n覆盖关系  ")).append(visible(work.coverage())).append('\n');
            } else if (item.change() instanceof Counterexample example) {
                out.append(reportText("反例  ")).append(detail ? visible(example.object()) : brief(example.object(), 52)).append('\n');
                if (detail) out.append(reportText("假设核对  ")).append(visible(example.hypothesesChecked()))
                        .append(reportText("\n违反结论  ")).append(visible(example.violation()))
                        .append(reportText("\n复验  ")).append(visible(example.replay())).append('\n');
            }
            if (detail && decision != null) out.append(reportText("复核理由  ")).append(visible(decision.reason())).append('\n');
        }
        if (sections > 1 && detail) out.append(reportText("回顾第 ")).append(section).append(" / ").append(sections).append(reportText(" 页。\n"));
        if (sections > 1 && !detail) out.append(reportText("本次仅列最近两条证据。\n"));
        return out.toString();
    }

    // Topic history is previewed for future draws. Never copy a paper ID, conjecture UUID,
    // statement, evidence or review text into that history. Resolve the tag only within this edition.
    private String topicOrigin(Page page) {
        UUID tag = UUID.nameUUIDFromBytes(("topic/" + ticket + "/" + page.id()).getBytes(UTF_8));
        return "猜想簿 · 第 " + source.edition() + " 版 · " + tag.toString().substring(0, 18);
    }

    private String transfer(Page page, IdeaForm form, TopicPool topics) throws IOException {
        String title = form.get("选题标题");
        String question = form.get("研究问题");
        String origin = topicOrigin(page);
        try {
            // Use the pool's atomic duplicate and freeze checks, including aliases and trash.
            topics.add(title, question, origin);
        } catch (IllegalArgumentException invalid) {
            return "未新增题目。请填写有实际内容的选题标题和研究问题。";
        } catch (IllegalStateException duplicate) {
            for (var card : topics.cards()) {
                if (card.manual() && origin.equals(card.source()) && title.equals(card.title())
                        && question.equals(card.question())) {
                    String status = card.trashed() ? "原卡在垃圾桶，可在思维池按 Tab 后恢复。"
                            : card.started() ? "原卡已开题，可从思维池回到论文。" : "请在思维池查看原卡。";
                    return "此题已转入，未新增题目。" + status + "\n来源  " + origin;
                }
            }
            return "未新增题目。请检查思维池、垃圾桶和已冻结题目的题名与问题。原卡与来源未更改。";
        }
        return "选题已放入思维池，当前待评，未开题。请另查前作与重合风险。\n选题方式  手动指定（X）\n来源  " + origin
                + "\n在本版猜想簿按来源检索可找回原猜想。";
    }

    private static Page selectedPage(List<Page> entries, IdeaForm form) throws IdeaForm.Invalid {
        String ref = form.get("猜想号");
        if (ref.isEmpty()) return null;
        var matches = entries.stream().filter(p -> matches(p.id(), ref)).toList();
        if (matches.size() != 1) throw new IdeaForm.Invalid("请核对本版唯一的猜想号。前八位重复时，请检索并填写完整编号。");
        return matches.getFirst();
    }

    private String query(IdeaForm form) throws IOException {
        var entries = pages();
        Page page = selectedPage(entries, form);
        if (form.get("操作").equals("检索")) return search(entries, page, form);
        if (page == null) return "请先填写本版猜想号。";
        int section = form.page("回顾页");
        return "本版回顾  ·  有限实验不能证明一般结论。\n" + describe(page, section);
    }

    private String apply(IdeaForm form, TopicPool topics) throws IOException {
        String operation = form.get("操作");
        var entries = pages();
        Page page = selectedPage(entries, form);
        if (operation.equals("猜想")) {
            String precise = form.get("陈述");
            var statement = new Statement(precise, precise, form.get("条件"), "玩家", "数学",
                    form.get("动机"), form.get("卡点"));
            UUID parent = page == null ? null : page.id();
            if (page != null && page.statement().precise().equals(precise)
                    && page.statement().conditions().equals(statement.conditions())) {
                return "修订时请改写陈述或条件。旧命题与证据会保留。";
            }
            // Legacy entries used eight-digit parent references. Resolve these before generating a canonical ID.
            for (var existing : entries) {
                if (Objects.equals(existing.parent(), parent) && existing.statement().precise().equals(precise)
                        && existing.statement().conditions().equals(statement.conditions())) {
                    return "相同陈述与条件已登记，原记录保持不变。\n" + describe(existing, 1);
                }
            }
            UUID id = UUID.nameUUIDFromBytes(String.join("\0", ticket, parent == null ? "" : parent.toString(),
                    precise, statement.conditions()).getBytes(UTF_8));
            var entry = book.register(id, statement, parent, form.get("理由"));
            book.append(id, new Link(source));
            return "手录猜想已保存，只关联第 " + source.edition() + " 版。\n" + describe(entry, 1);
        }
        if (page == null) return "请先填写本版猜想号。";
        if (operation.equals("放入思维池")) return transfer(page, form, topics);
        Change change;
        if (operation.equals("证明")) {
            change = new PaperProof(source, form.get("证明正文"), form.get("假设核对"), form.get("依赖核对"));
        } else if (operation.equals("前作")) {
            change = new PriorArt(source, form.get("原作者"), form.get("出处版本"), form.get("文献"),
                    form.get("原文定位"), form.get("覆盖关系"),
                    form.get("前作结论").equals("证明") ? Outcome.PROVED : Outcome.REFUTED);
        } else if (operation.equals("反例")) {
            change = new Counterexample(source, form.get("对象"), form.get("假设核对"),
                    form.get("违反结论"), form.get("复验"));
        } else if (operation.equals("实验")) {
            change = new Experiment(source, form.get("范围"), Long.parseLong(form.get("检查数")),
                    form.get("枚举或种子"), form.get("程序"), form.get("输出"));
        } else {
            var candidates = evidence(page).stream().filter(i -> matches(i.id(), form.get("证据号"))).toList();
            if (candidates.size() != 1) return "请核对本版这条猜想的证据号。";
            Decision decision = switch (form.get("决定")) {
                case "采纳" -> Decision.ACCEPT;
                case "否决" -> Decision.REJECT;
                case "重查" -> Decision.REOPEN;
                default -> null;
            };
            if (decision == null) return "请在决定栏填入采纳、否决或重查。";
            var review = new Review(candidates.getFirst().id(), decision, "玩家", form.get("理由"));
            if (!IdeaReviews.allows(form.get("复核签"), ticket, entries, source, review)) {
                return "未保存。证据或复核记录已有变化，请重新打开猜想簿核对最新决定。";
            }
            change = review;
        }
        var saved = book.append(page.id(), change);
        // Replayed evidence keeps its original position. Reviews also belong to the finding's page.
        UUID target = change instanceof Review review ? review.evidenceId() : saved.id();
        var updated = findPage(page.id());
        var findings = evidence(updated);
        for (int i = 0; i < findings.size(); i++) {
            if (!target.equals(findings.get(i).id())) continue;
            return (change instanceof Review ? "人工复核已记录。" : "手录证据已保存。")
                    + (i == 0 ? "" : "本次证据号 " + target + "。")
                    + "有限实验不能证明一般结论。\n" + describe(updated, i / EVIDENCE_PAGE_SIZE + 1, findings);
        }
        throw new IOException();
    }

    private Page findPage(UUID id) throws IOException {
        return pages().stream().filter(page -> page.id().equals(id)).findFirst().orElseThrow(IOException::new);
    }
}
