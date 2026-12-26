package com.xenoamess.cyan_potion.laevateinn.ideas;

import com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.conjecture.ConjectureBook.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A private, edition-scoped view of the conjecture book. Only native human input may call save. */
public final class IdeaDesk {
    private static final String MISSING = "请先打开论文并保存一版稿件，再打开猜想簿。";
    private static final String UNAVAILABLE = "暂时读不到所选版本或猜想簿，请核对本机存档后再试。";
    private static final String FORM = """
            # 本次只填一组。每项一行，保留版签。
            版签=%s
            操作=猜想
            # 新猜想只需陈述和条件。改写旧猜想时另填猜想号及理由。
            陈述=
            条件=
            动机=
            卡点=
            # 也可把操作改为反例、实验、复核或回顾，填写下列对应项。
            猜想号=
            # 反例
            对象=
            假设核对=
            违反结论=
            复验=
            # 实验
            范围=
            检查数=
            枚举或种子=
            程序=
            输出=
            # 复核时填证据号、决定和理由。决定可填采纳、否决或重查。
            证据号=
            决定=
            理由=
            # 回顾按新到旧列出证据，回顾页留空看第一页。
            回顾页=
            """;
    static final Pattern PRIVATE = Pattern.compile(
            "(?i)([a-z]:[/\\\\]|\\\\\\\\|/(?:home|users|tmp|var|mnt)/|(?:^|\\s)/[^/\\s]+/|(?:file|https?)://|@|sk[-_]"
            + "|bearer\\s+|token\\s*[:=]|api[-_ ]?key|password|github_pat_|gh[pousr]_|密码|令牌|密钥|\\p{Cf}|\\p{Cc})");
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
        if (paperId == null || paperId.isBlank() || edition < 1) return MISSING;
        try {
            return new IdeaDesk(notebook, paperId, edition, profile).summary();
        } catch (IOException unavailable) {
            return UNAVAILABLE;
        }
    }

    /** Build the player-editable form stamped with the selected paper and the verified source bytes. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return MISSING;
        try {
            var desk = new IdeaDesk(notebook, paperId, edition, profile);
            var text = new StringBuilder(FORM.formatted(desk.ticket));
            for (Page page : desk.pages()) {
                text.append("# ").append(code(page.id())).append("  ").append(brief(page.statement().precise(), 24)).append('\n');
            }
            return text.toString();
        } catch (IOException unavailable) {
            return UNAVAILABLE;
        }
    }

    /** Record one human observation or review. Never alter a manuscript or request model work. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return MISSING;
        try {
            var desk = new IdeaDesk(notebook, paperId, edition, profile);
            var request = IdeaForm.parse(form, desk.ticket);
            if (!request.get("操作").equals("回顾") && notebook.store().open(paperId).versions().size() != edition) {
                return "历史版本仅供回顾，请切换到最新版后再记录。";
            }
            return desk.apply(request);
        } catch (IdeaForm.Invalid invalid) {
            return invalid.getMessage();
        } catch (IOException unavailable) {
            return UNAVAILABLE;
        }
    }

    private static String code(UUID id) {
        return id.toString().substring(0, 8);
    }

    private static String brief(String text, int limit) {
        if (PRIVATE.matcher(text).find()) return "〔已隐藏〕";
        return text.codePointCount(0, text.length()) <= limit ? text
                : text.substring(0, text.offsetByCodePoints(0, limit)) + "…";
    }

    private List<Page> pages() throws IOException {
        var link = new Link(source);
        return book.pages().stream().filter(p -> p.history().stream().anyMatch(i -> link.equals(i.change())))
                .sorted(Comparator.comparingLong((Page p) -> p.history().getLast().recordedAt()).reversed()).toList();
    }

    private String summary() throws IOException {
        var entries = pages();
        var out = new StringBuilder("猜想簿  ·  第 " + source.edition() + " 版  ·  " + entries.size() + " 条\n");
        if (entries.isEmpty()) return out + "先写一句能判断真假的陈述，列出适用条件。记录只留在本机。";
        out.append("仅列本版手录。有限实验不能证明一般结论。填猜想号可回顾更多记录。\n");
        for (Page entry : entries.stream().limit(6).toList()) out.append(describe(entry, 0));
        return out.toString();
    }

    private List<Item> evidence(Page page) {
        return page.history().reversed().stream()
                .filter(i -> i.change() instanceof Evidence e && source.equals(e.source())
                        && (e instanceof Counterexample || e instanceof Experiment)).toList();
    }

    private String describe(Page entry, int section) {
        boolean detail = section > 0;
        var status = new HashMap<UUID, Review>();
        for (var item : entry.history()) {
            if (item.change() instanceof Review review) status.put(review.evidenceId(), review);
        }
        var s = entry.statement();
        var out = new StringBuilder("\n猜想号 " + code(entry.id()));
        if (entry.parent() != null) out.append("  ·  由 ").append(code(entry.parent())).append(" 修订");
        out.append("\n").append(brief(s.precise(), detail ? 200 : 64))
                .append("\n条件  ").append(brief(s.conditions(), detail ? 120 : 48)).append('\n');
        if (detail) {
            if (!entry.relationship().isBlank()) out.append("变化  ").append(brief(entry.relationship(), 80)).append('\n');
            if (!s.motivation().isBlank()) out.append("动机  ").append(brief(s.motivation(), 80)).append('\n');
            if (!s.openQuestion().isBlank()) out.append("卡点  ").append(brief(s.openQuestion(), 80)).append('\n');
        }
        var findings = evidence(entry);
        int count = detail ? 12 : 2;
        if (findings.isEmpty()) out.append("尚无实验或反例。\n");
        int sections = Math.max(1, Math.ceilDiv(findings.size(), count));
        if (section > sections) return "这条猜想的回顾共 " + sections + " 页，请调整回顾页。";
        int offset = detail ? (section - 1) * count : 0;
        for (var item : findings.stream().skip(offset).limit(count).toList()) {
            var decision = status.get(item.id());
            String label = decision == null ? "待复核" : switch (decision.decision()) {
                case ACCEPT -> "人工采纳";
                case REJECT -> "已否决";
                case REOPEN -> "待重查";
            };
            out.append("证据号 ").append(code(item.id())).append("  ·  ").append(label).append("  ·  ");
            if (item.change() instanceof Experiment experiment) {
                out.append("有限实验  ").append(brief(experiment.range(), 40)).append("，检查 ")
                        .append(experiment.tested()).append(" 个对象\n");
                if (detail) out.append("方法  ").append(brief(experiment.enumerationOrSeed(), 60))
                        .append("\n程序  ").append(brief(experiment.program(), 60))
                        .append("\n输出  ").append(brief(experiment.output(), 80)).append('\n');
            } else if (item.change() instanceof Counterexample example) {
                out.append("反例  ").append(brief(example.object(), 52)).append('\n');
                if (detail) out.append("假设核对  ").append(brief(example.hypothesesChecked(), 80))
                        .append("\n违反结论  ").append(brief(example.violation(), 80))
                        .append("\n复验  ").append(brief(example.replay(), 80)).append('\n');
            }
            if (detail && decision != null) out.append("复核理由  ").append(brief(decision.reason(), 80)).append('\n');
        }
        if (sections > 1 && detail) out.append("回顾第 ").append(section).append(" / ").append(sections).append(" 页。\n");
        if (sections > 1 && !detail) out.append("本次仅列最近两条证据。\n");
        return out.toString();
    }

    private String apply(IdeaForm form) throws IOException {
        String operation = form.get("操作");
        Page page = null;
        if (!form.get("猜想号").isEmpty()) {
            var matches = pages().stream().filter(p -> code(p.id()).equals(form.get("猜想号"))).toList();
            if (matches.size() != 1) return "请核对本版唯一的猜想号。";
            page = matches.getFirst();
        }
        if (operation.equals("猜想")) {
            String precise = form.get("陈述");
            var statement = new Statement(precise, precise, form.get("条件"), "玩家", "数学",
                    form.get("动机"), form.get("卡点"));
            UUID parent = page == null ? null : page.id();
            if (page != null && page.statement().precise().equals(precise)
                    && page.statement().conditions().equals(statement.conditions())) {
                return "修订时请改写陈述或条件。旧命题与证据会保留。";
            }
            UUID id = UUID.nameUUIDFromBytes(String.join("\0", ticket, form.get("猜想号"),
                    precise, statement.conditions()).getBytes(UTF_8));
            var entry = book.register(id, statement, parent, form.get("理由"));
            book.append(id, new Link(source));
            return "手录猜想已保存，只关联第 " + source.edition() + " 版。\n" + describe(entry, 1);
        }
        if (page == null) return "请先填写本版猜想号。";
        if (operation.equals("回顾")) {
            int section = form.get("回顾页").isEmpty() ? 1 : Integer.parseInt(form.get("回顾页"));
            return "本版回顾  ·  有限实验不能证明一般结论。\n" + describe(page, section);
        }
        Change change;
        if (operation.equals("反例")) {
            change = new Counterexample(source, form.get("对象"), form.get("假设核对"),
                    form.get("违反结论"), form.get("复验"));
        } else if (operation.equals("实验")) {
            change = new Experiment(source, form.get("范围"), Long.parseLong(form.get("检查数")),
                    form.get("枚举或种子"), form.get("程序"), form.get("输出"));
        } else {
            var candidates = evidence(page).stream().filter(i -> code(i.id()).equals(form.get("证据号"))).toList();
            if (candidates.size() != 1) return "请核对本版这条猜想的证据号。";
            Decision decision = switch (form.get("决定")) {
                case "采纳" -> Decision.ACCEPT;
                case "否决" -> Decision.REJECT;
                case "重查" -> Decision.REOPEN;
                default -> null;
            };
            if (decision == null) return "请在决定栏填入采纳、否决或重查。";
            change = new Review(candidates.getFirst().id(), decision, "玩家", form.get("理由"));
        }
        book.append(page.id(), change);
        return (change instanceof Review ? "人工复核已记录。" : "手录证据已保存。")
                + "有限实验不能证明一般结论。\n" + describe(findPage(page.id()), 1);
    }

    private Page findPage(UUID id) throws IOException {
        return pages().stream().filter(page -> page.id().equals(id)).findFirst().orElseThrow(IOException::new);
    }
}
