package com.xenoamess.cyan_potion.laevateinn.revisiondesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Draft;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

/** Edition-bound local replies. Reviewer correspondence never enters the manuscript repository. */
public final class RevisionDesk {
    private static final String MISSING = "请先选择已保存的英文草稿。只读导入的 PDF 没有可对照的正文。";
    private static final String GUIDE = """
            # 仅存本机。请填匿名英文意见与答复，保留绑定行。请勿粘贴决定信、个人资料或凭据。
            # 对照版填投出稿版号。每张表只对应一组版本。追加意见时只复制从编号到定位的八行。
            # 编号如 [E1]、[R1.1]、[R2.1.2]。同一审稿人的下一条意见请另编号，如 [R1.2]。
            # 处理填 待定、修改 或 保留。说明写修订内容或保留理由。每个字段占一行，未完成可留空。
            # 原行按对照版、新行按所选修订版的英文正文计数，从 1 开始，不计标题。纯新增或删除在缺少的一侧填 -。
            # 定位填终稿页行或定理编号。换版后请逐条核对，行号可能因增删而移动。
            """;
    private static final String EMPTY = """

            [R1.1]
            意见=
            处理=待定
            回复=
            说明=
            原行=
            新行=
            定位=
            """;
    private static final String LETTER = "Response-to-Reviewers.txt";
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)@|[a-z]:[\\\\/]|/users/|/home/|sk-[a-z0-9_-]{12,}|bearer\\s+");
    private static final Pattern ITEM_ID = Pattern.compile(
            "\\[(?:E[1-9]\\d*+|R[1-9]\\d*+\\.[1-9]\\d*+)(?:\\.[1-9]\\d*+)?]");
    // Only author-authored fields are checked. A reviewer's question is not an author statement.
    private static final Pattern ATTACHMENT = Pattern.compile(
            "(?i)\\b(?:attachments?|(?:attach(?:ed|ing)?|enclos(?:e|ed|ing)|upload(?:ed|ing)?)\\s+"
                    + "(?!(?:to|at|on)\\b)[^.!?\\n]{0,60}\\b(?:data(?:sets?)?|files?|materials?|supplements?|"
                    + "code|proofs?|manuscripts?|tables?|figures?|appendi(?:x|ces))"
                    + "|(?:is|are|been|find)\\s+(?:attached(?!\\s+(?:to|at|on)\\b)|enclosed|uploaded))\\b");
    private static final Pattern AUTHOR_APPROVAL = Pattern.compile(
            "(?i)\\b(?:(?:co[- ]?)?authors?\\b[^.!?\\n]{0,80}\\b(?:approv(?:ed?|al)|consent(?:ed)?|agreed?)"
                    + "|(?:approved|agreed)\\s+by\\s+(?:all |both |the )?(?:co[- ]?)?authors?)\\b");
    private static final Pattern AI_DISCLOSURE = Pattern.compile(
            "(?i)\\b(?:AI|A\\.I|LLMs?|ChatGPT|Codex|artificial intelligence|large language models?)\\b");

    private RevisionDesk() { }

    /** Read the selected version's status without returning confidential correspondence. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Snapshot state = load(notebook, paperId, edition, profile);
        if (state == null) return reportText(MISSING);
        boolean latest = edition == notebook.store().open(paperId).versions().size();
        if (!latest && state.saved != null) return state.saved.summary;
        Round round = currentRound(profile, paperId);
        boolean stale = state.saved != null && !round.key.equals(state.round);
        Result result = state.saved != null && !stale ? state.saved
                : analyze(notebook, paperId, edition, state, round.suggestedBase(edition), false);
        return latest ? localSummary(round, result, stale) : result.summary;
    }

    /** Local preview for optional discussion. Excludes all free text, reviewer labels and submission records. */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Snapshot state = load(notebook, paperId, edition, profile, true);
        if (state == null || state.saved == null) return "";
        var round = currentRound(profile, paperId);
        if (!round.key.equals(state.round) || round.base != 0 && round.base != state.saved.base) return "";
        return state.saved.excerpt;
    }

    /** Return the private native-editor form, suggesting a recorded delivery when available. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Snapshot state = load(notebook, paperId, edition, profile);
        if (state == null) return MISSING;
        var round = currentRound(profile, paperId);
        boolean reset = state.saved != null && !round.key.equals(state.round);
        String body = state.saved == null || reset ? round.suggestedBase(edition) + "\n" + EMPTY : state.form;
        return GUIDE + (reset ? "# 本轮请重新填写意见。旧答复仍在原保存目录，编号可在本轮重新使用。\n" : "")
                + "# 所选修订稿为第 " + edition + " 版\n绑定=" + state.token(round.key) + "\n" + body;
    }

    // Read one effective timeline for both the proposed comparison and the editor binding.
    private record Round(String key, int base, SubmissionLedger.Timeline timeline) {
        String suggestedBase(int edition) {
            if (timeline != null) {
                for (var e : timeline.events().reversed()) {
                    if ((e.type() == SubmissionLedger.Type.SUBMITTED || e.type() == SubmissionLedger.Type.RESUBMITTED)
                            && e.delivery().edition() <= edition) return "对照版=" + e.delivery().edition();
                }
            }
            return "对照版=" + Math.max(1, edition - 1);
        }
    }

    private static Round currentRound(Path profile, String paperId) throws IOException {
        var history = new SubmissionLedger(profile).timelines();
        for (var attempt : SubmissionLedger.asOf(history, Instant.now()).reversed()) {
            var t = attempt.current();
            if (!paperId.equals(t.registration().paperId())) continue;
            // A future first delivery reserves a plan, but cannot yet select a comparison edition.
            if (t.events().isEmpty()) {
                String key = t.registration().id() + "/planned/" + attempt.deferred().getFirst().id();
                return new Round(UUID.nameUUIDFromBytes(key.getBytes(UTF_8)).toString(), 0, t);
            }
            // Keep the existing key for a revision decision. Awaiting a decision and closed submissions
            // also need distinct keys: only a paper with no registration may use the offline binding.
            for (var event : t.events().reversed()) {
                switch (event.type()) {
                    case PLANNED, SUBMITTED, RESUBMITTED, MAJOR_REVISION, MINOR_REVISION,
                         CANCELLED, REJECTED, WITHDRAWN, ACCEPTED, PUBLISHED -> {
                        boolean revision = event.type() == SubmissionLedger.Type.MAJOR_REVISION
                                || event.type() == SubmissionLedger.Type.MINOR_REVISION;
                        String key = t.registration().id() + "/" + t.resubmissions() + "/" + t.delivery().edition()
                                + "/" + event.id();
                        return new Round(UUID.nameUUIDFromBytes(key.getBytes(UTF_8)).toString(),
                                revision ? t.delivery().edition() : 0, t);
                    }
                }
            }
            throw new IOException("请核对本轮返修登记。");
        }
        return new Round("", 0, null);
    }

    /** Save a new local English draft and the corresponding editable notes. No submission action. */
    public static synchronized String save(Notebook notebook, String paperId, int edition, Path gameHome,
                                           Path profile, String form) throws IOException {
        Snapshot state = load(notebook, paperId, edition, profile);
        if (state == null) return MISSING;
        if (edition != notebook.store().open(paperId).versions().size())
            return "未保存。历史版本仅供查阅，请在最新版重新核对意见和行号。";
        if (form != null && form.length() > Formalization.readBudget())
            return "未保存。本机可用内存不足，请保留表单后重试。";
        if (form == null || !UTF_8.newEncoder().canEncode(form)) return "未保存。请核对表单的文字编码。";
        var input = form.lines().map(String::strip).filter(s -> !s.isEmpty() && !s.startsWith("#")).toList();
        if (input.stream().skip(1).anyMatch(s -> s.startsWith("绑定="))
                || input.stream().skip(2).anyMatch(s -> s.startsWith("对照版="))) {
            return "未保存。请勿混用不同版本的回复。只保留本表的绑定和对照版，追加意见时只复制八行。";
        }
        var round = currentRound(profile, paperId);
        if (input.size() < 3 || !input.getFirst().equals("绑定=" + state.token(round.key))) {
            return "未保存。稿件、版本、返修轮次或已有答复发生变化，请重新打开本版表单。";
        }
        String body = String.join("\n", input.subList(1, input.size())) + "\n";
        Result result;
        try {
            result = analyze(notebook, paperId, edition, state, body, true);
        } catch (FormError error) {
            return "未保存。" + error.getMessage();
        } catch (IllegalArgumentException invalid) {
            return "未保存。请核对版号、意见编号、字段和英文内容。请勿填写凭据、邮箱或本机路径。";
        }
        if (!body.equals(state.form) || !round.key.equals(state.round)) write(state, body, result, round.key);
        return "英文草稿已存入玩家档案的 revisiondesk，未发送。\n"
                + localSummary(round, result, false);
    }

    // Deadlines are local and mutable. Never bake them into the reply, saved answers or discussion excerpt.
    private static String localSummary(Round round, Result result, boolean stale) {
        String notice = stale ? reportText("旧答复未绑定本轮，已保留在原保存目录。本轮尚未录入意见，请重新填写。") : "";
        if (round.base == 0) return stale ? notice + "\n" + result.summary : result.summary;
        var t = round.timeline;
        String kind = t.status() == SubmissionLedger.Type.MAJOR_REVISION ? reportText("大修") : reportText("小修");
        var text = new StringBuilder(reportText("本机登记  ·  第 ")).append(t.resubmissions() + 1)
                .append(reportText(" 轮")).append(kind).append(reportText("  ·  投出第 ")).append(round.base).append(reportText(" 版"));
        if (round.base != result.base)
            text.append(reportText("\n对照版与本轮投出版不同，请先核对行号和回复。"));
        if (t.withdrawalRequested()) text.append(reportText("\n已申请撤回，等待期刊确认。"));
        var due = t.deadline();
        if (due == null) text.append(reportText("\n尚未登记返修截止时间，请核对决定信。"));
        else {
            text.append(reportText("\n登记截止  ")).append(due);
            try {
                text.append(reportText("\n本地截止  ")).append(due.withZoneSameInstant(ZoneId.systemDefault()));
            } catch (java.time.DateTimeException unavailable) {
                text.append(reportText("无法换算，请查看投稿记录。"));
            }
        }
        if (stale) return text.append('\n').append(notice).toString();
        if (round.base != result.base)
            return text.append(reportText("\n请在编写说明中核对对照版后再统计本轮答复。")).toString();
        return text.append("\n\n").append(result.summary).toString();
    }

    private record Snapshot(Draft draft, Path directory, int generation, String form, Result saved, String round) {
        String token(String currentRound) {
            return UUID.nameUUIDFromBytes((directory + "\0" + stamp() + "\0" + currentRound).getBytes(UTF_8)).toString();
        }

        String stamp() {
            // Unbound and pre-upgrade drafts retain the original one-field checksum.
            String suffix = round.isEmpty() ? "" : ":" + round;
            return UUID.nameUUIDFromBytes((directory.getFileName() + "\0" + generation + "\0" + draft.title() + "\0"
                    + draft.body() + "\0" + form + suffix).getBytes(UTF_8)) + suffix;
        }
    }

    private record Result(int base, String letter, String summary, String excerpt) { }

    // Only validated labels and counts may be echoed. Never include the submitted text.
    private static final class FormError extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        FormError(String message) { super(message); }
    }

    private record Item(String id, String comment, String action, String reply, String reason,
                        String before, String after, String location) {
        void checkLines(String base, int oldCount, int edition, int newCount) {
            if (!valid(before, oldCount) || !valid(after, newCount)
                    || before.equals("-") && after.equals("-")) {
                throw new FormError(id + " 请核对原行与新行。原行按第 " + base + " 版正文（" + oldCount
                        + " 行），新行按第 " + edition + " 版正文（" + newCount + " 行）。从 1 开始，仅缺少的一侧填 -。");
            }
        }

        private static boolean valid(String value, int count) {
            return value.isEmpty() || value.equals("-") || Integer.parseInt(value) <= count;
        }

        // Keep the stored English letter byte-identical when re-evaluating an older draft.
        private static boolean missing(String value) {
            return value.isBlank() || value.equalsIgnoreCase("[Pending]");
        }

        String declarations() {
            String statements = reply + "\n" + reason;
            var checks = new ArrayList<String>();
            if (ATTACHMENT.matcher(statements).find()) checks.add(reportText("附件"));
            if (AUTHOR_APPROVAL.matcher(statements).find()) checks.add(reportText("作者批准"));
            if (AI_DISCLOSURE.matcher(statements).find()) checks.add(reportText("AI 使用声明"));
            return checks.isEmpty() ? "" : reportText("需作者确认") + String.join(reportText("、"), checks);
        }

        String gap(List<String> oldText, List<String> newText, boolean changed) {
            if (missing(comment)) return reportText("缺意见");
            if (action.equals("待定")) return reportText("待裁定");
            if (missing(reply)) return reportText("缺回复");
            if (missing(reason)) return reportText("缺修订说明或保留理由");
            String a = line(oldText, before), b = line(newText, after);
            if (a == null && !before.equals("-") || b == null && !after.equals("-") || a == null && b == null)
                return reportText("请核对原行与新行");
            if (action.equals("修改")) {
                // Different line numbers can point to two untouched passages. If either passage
                // occurs in both editions, the claimed replacement still needs a human check.
                if (!changed || (a != null && newText.contains(a)) || (b != null && oldText.contains(b)))
                    return reportText("未能从所指行确认修改");
            } else if (a == null || !a.equals(b)) return reportText("所指行有变动，请复核保留理由");
            return missing(location) ? reportText("缺终稿定位") : "";
        }

        private static String line(List<String> lines, String index) {
            if (index.isEmpty() || index.equals("-")) return null;
            int number = Integer.parseInt(index);
            return number <= lines.size() ? lines.get(number - 1) : null;
        }

        void append(StringBuilder out) {
            out.append('\n').append(id).append("\nComment\n").append(orPending(comment))
                    .append("\n\nResponse\n").append(orPending(reply)).append("\n\n")
                    .append(switch (action) {
                        case "修改" -> "Proposed revision";
                        case "保留" -> "Reason for retaining the text";
                        default -> "Action pending author decision";
                    }).append('\n').append(orPending(reason))
                    .append("\n\nLocation in the revised manuscript\n").append(orPending(location)).append("\n");
        }

        private static String orPending(String value) { return value.isBlank() ? "[Pending]" : value; }
    }

    private static Result analyze(Notebook notebook, String id, int edition, Snapshot state, String form, boolean saving)
            throws IOException {
        var lines = form.lines().toList();
        String base = field(lines.getFirst(), "对照版");
        if (!base.matches("[1-9][0-9]*+") || Integer.parseInt(base) > edition)
            throw new FormError("对照版请填 1 至 " + edition + " 之间的投出稿版号。");
        Draft original = notebook.draft(id, Integer.parseInt(base)).orElseThrow(IllegalArgumentException::new);
        List<String> oldText = original.body().lines().toList(), newText = state.draft.body().lines().toList();
        StringBuilder letter = new StringBuilder("Response to Reviewers\n\nDraft for author review\n");
        var pending = new ArrayList<String>();
        var gaps = new LinkedHashMap<String, Integer>();
        boolean hasMaterial = false;
        boolean changed = !oldText.equals(newText);
        int revised = 0, retained = 0;
        var byLine = new LinkedHashMap<String, List<Item>>();
        for (Item item : items(lines)) {
            // Older local drafts could retain an out-of-range pointer as a pending item.
            if (saving) item.checkLines(base, oldText.size(), edition, newText.size());
            item.append(letter);
            String gap = item.gap(oldText, newText, changed);
            if (!item.before.isEmpty() && !item.before.equals("-") && !item.action.equals("待定"))
                byLine.computeIfAbsent(item.before, unused -> new ArrayList<>()).add(item);
            hasMaterial |= !Item.missing(item.comment) || !Item.missing(item.reply) || !Item.missing(item.reason);
            String declarations = item.declarations();
            if (!gap.isEmpty() || !declarations.isEmpty()) {
                // Count each reviewer item once. The discussion excerpt omits declaration categories.
                String joiner = gap.isEmpty() || declarations.isEmpty() ? "" : reportText("，");
                pending.add(item.id + "  " + gap + joiner + declarations);
                gaps.merge(gap.isEmpty() ? reportText("声明需作者确认") : gap, 1, Integer::sum);
            } else if (item.action.equals("修改")) revised++;
            else retained++;
        }
        int prefix = 0, a = oldText.size(), b = newText.size();
        while (prefix < a && prefix < b && oldText.get(prefix).equals(newText.get(prefix))) prefix++;
        while (a > prefix && b > prefix && oldText.get(a - 1).equals(newText.get(b - 1))) {
            a--;
            b--;
        }
        String delta = a == prefix && b == prefix ? reportText("正文各行相同") :
                reportText("首尾差异范围（含中间未变行）  原稿 ") + range(prefix, a) + reportText("  →  本稿 ") + range(prefix, b);
        String overview = reportText("审稿意见回复  ·  对照第 ") + base + reportText(" 版与第 ") + edition + reportText(" 版\n")
                + (original.title().equals(state.draft.title()) ? reportText("标题未变") : reportText("标题有改动")) + "  ·  " + delta
                + (lines.size() == 1 ? reportText("\n尚未录入意见。请打开编辑框核对投出稿版号，逐项填写英文回复。")
                : reportText("\n拟修改 ") + revised + reportText(" 条，拟保留 ") + retained + reportText(" 条，待处理 ") + pending.size() + reportText(" 条。"));
        if (!pending.isEmpty()) {
            int undecided = gaps.getOrDefault(reportText("待裁定"), 0);
            overview += reportText("\n其中待裁定 ") + undecided + reportText(" 条，待核验或补充 ") + (pending.size() - undecided) + reportText(" 条。");
        }
        var conflicts = new StringBuilder();
        byLine.forEach((line, related) -> {
            if (related.stream().map(Item::action).distinct().count() < 2) return;
            conflicts.append(reportText("\n原稿第 ")).append(line).append(reportText(" 行有不同处理，请核对是否冲突。"));
            for (Item item : related) conflicts.append("  ").append(item.id).append(reportText(item.action));
        });
        String summary = overview + conflicts
                + (pending.isEmpty() ? "" : "\n" + String.join("\n", pending))
                + reportText("\n仅对照本地正文。终稿定位、数学结论和引用仍需复核，本页不会登记修回。");
        // Each key is a fixed diagnostic from Item.gap; repeated issues never expand the excerpt.
        var excerpt = new StringBuilder();
        if (hasMaterial) {
            excerpt.append(overview);
            gaps.forEach((gap, count) -> excerpt.append('\n').append(gap).append("  ·  ").append(count).append(reportText(" 条")));
            excerpt.append(reportText("\n仅为本机草稿的统计，未摘录审稿意见或答复原文。定位和论证仍需核对。"));
        }
        return new Result(Integer.parseInt(base), letter.toString(), summary, excerpt.toString());
    }

    private static String range(int start, int end) {
        return start == end ? reportText("无对应行") : reportText("第 ") + (start + 1) + "–" + end + reportText(" 行");
    }

    private static List<Item> items(List<String> lines) {
        if ((lines.size() - 1) % 8 != 0) throw new IllegalArgumentException();
        var entries = new ArrayList<Item>();
        var ids = new HashSet<String>();
        for (int i = 1; i < lines.size(); i += 8) {
            String id = lines.get(i);
            if (!ITEM_ID.matcher(id).matches())
                throw new FormError("请核对第 " + (entries.size() + 1) + " 组的意见编号，如 [E1] 或 [R1.1]。");
            if (!ids.add(id)) throw new FormError("意见编号 " + id + " 重复。请为每条意见分配不同的编号。");
            var item = new Item(id, field(lines.get(i + 1), "意见"), field(lines.get(i + 2), "处理"),
                    field(lines.get(i + 3), "回复"), field(lines.get(i + 4), "说明"), field(lines.get(i + 5), "原行"),
                    field(lines.get(i + 6), "新行"), field(lines.get(i + 7), "定位"));
            if (!Set.of("修改", "保留", "待定").contains(item.action)) throw new IllegalArgumentException();
            for (var index : List.of(item.before, item.after)) {
                if (!index.isEmpty() && !index.matches("-|[1-9][0-9]*+"))
                    throw new FormError(id + " 请核对原行与新行。行号从 1 开始，纯增删在缺少的一侧填 -。");
            }
            for (var text : List.of(item.comment, item.reply, item.reason, item.location)) {
                if (text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN))
                    throw new IllegalArgumentException();
            }
            entries.add(item);
        }
        return entries;
    }

    private static String field(String line, String label) {
        if (!line.startsWith(label + "=") || PRIVATE.matcher(line).find()
                || line.codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
        return line.substring(label.length() + 1).strip();
    }

    private static Snapshot load(Notebook notebook, String id, int edition, Path profile) throws IOException {
        return load(notebook, id, edition, profile, false);
    }

    private static Snapshot load(Notebook notebook, String id, int edition, Path profile, boolean savedOnly)
            throws IOException {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,96}") || edition < 1) return null;
        try {
            Path dir = profile.toAbsolutePath().normalize().resolve("revisiondesk").resolve("paper-" + id + "-v" + edition);
            check(dir);
            int generation = 0;
            if (Files.exists(dir, NOFOLLOW_LINKS)) {
                try (var folders = Files.list(dir)) {
                    generation = folders.map(p -> p.getFileName().toString()).filter(n -> n.matches("[1-9][0-9]*+"))
                            .mapToInt(Integer::parseInt).max().orElse(0);
                }
            }
            if (savedOnly && generation == 0) return null;
            Draft draft = notebook.draft(id, edition).orElse(null);
            if (draft == null) return null;
            if (generation == 0) return new Snapshot(draft, dir, 0, "", null, "");
            Path folder = dir.resolve(Integer.toString(generation));
            check(folder);
            String archive = read(folder.resolve("form.txt"));
            int split = archive.indexOf('\n');
            String text = archive.substring(split + 1);
            String header = archive.substring(0, split);
            int separator = header.indexOf(':');
            String round = separator < 0 ? "" : UUID.fromString(header.substring(separator + 1)).toString();
            Snapshot state = new Snapshot(draft, dir, generation, text, null, round);
            if (!header.equals(state.stamp())) throw new IOException();
            Result saved = analyze(notebook, id, edition, state, text, false);
            if (!read(folder.resolve(LETTER)).equals(saved.letter)) throw new IOException();
            return new Snapshot(draft, dir, generation, text, saved, round);
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("无法核对返修记录或版本，请检查本机档案。原文件已保留。");
        }
    }

    private static String read(Path path) throws IOException {
        var bytes = RecoveryFiles.read(path, Formalization.readBudget());
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static void check(Path folder) throws IOException {
        while (folder != null && Files.notExists(folder, NOFOLLOW_LINKS)) folder = folder.getParent();
        if (folder == null || !RecoveryFiles.attributes(folder).isDirectory())
            throw new IOException("请核对本机目录");
    }

    private static void write(Snapshot state, String form, Result result, String round) throws IOException {
        if (state.generation == Integer.MAX_VALUE) throw new IOException("未保存。返修记录序号已用尽。");
        Snapshot next = new Snapshot(state.draft, state.directory, state.generation + 1, form, result, round);
        byte[] archive = (next.stamp() + "\n" + form).getBytes(UTF_8);
        byte[] letter = result.letter.getBytes(UTF_8);
        if (Math.max(archive.length, letter.length) > Formalization.readBudget())
            throw new IOException("未保存。本机可用内存不足以完整回读返修记录。");
        try {
            check(state.directory);
            Files.createDirectories(state.directory);
            check(state.directory);
            Path temp = Files.createTempDirectory(state.directory, ".saving-");
            try {
                Files.write(temp.resolve("form.txt"), archive);
                Files.write(temp.resolve(LETTER), letter);
                Files.move(temp, state.directory.resolve(Integer.toString(next.generation)), ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp.resolve(LETTER));
                Files.deleteIfExists(temp.resolve("form.txt"));
                Files.deleteIfExists(temp);
            }
        } catch (IOException failure) {
            throw new IOException("未能保存返修记录。请检查档案权限并重新打开表单。");
        }
    }
}
