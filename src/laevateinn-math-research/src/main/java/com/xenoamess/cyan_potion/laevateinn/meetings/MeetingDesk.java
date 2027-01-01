package com.xenoamess.cyan_potion.laevateinn.meetings;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable;
import com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.Excerpt;
import com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.Grant;
import com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.Opinion;
import com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.Question;
import com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.Revision;
import com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.Role;
import com.xenoamess.cyan_potion.laevateinn.roundtable.Roundtable.Stance;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** A local, manual roundtable notebook. No assistant is contacted and no audit receipt is created. */
public final class MeetingDesk {
    private static final Map<Role, String> ROLES = Map.of(Role.RESEARCHER, "研究者", Role.SKEPTIC, "怀疑者",
            Role.REVIEWER, "审稿人", Role.FORMALIST, "形式化专家");
    private static final Map<Stance, String> STANCES = Map.of(Stance.SUPPORT, "支持", Stance.OBJECT, "反对",
            Stance.COUNTEREXAMPLE, "反例", Stance.UNCERTAIN, "待核");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}@]|[a-z]:[\\\\/]|\\\\\\\\|"
            + "(?:^|\\s|[=:(])[/~]|/(?:home|users|private|tmp|var|root)/|file:|"
            + "api[ _-]?key|secret|(?:access|refresh)[ _-]?token|authorization|bearer|"
            + "password|cookie|密钥|密码|令牌|凭据|token\\s*[:=]|sk-|github_pat_|gh[pousr]_|[a-z0-9_-]{36,}");
    private static final String EMPTY = "请先保存稿件，再从研究桌选择要讨论的版本。";

    private MeetingDesk() { }

    record Note(Role role, Stance stance, String comment, String check) {}

    record Topic(int step, String claim, String conditions, String location, List<Role> seats, List<Note> notes,
                 String summary, String context) {
        boolean applies(MeetingFile.Context current) {
            return context.equals(current.digest()) && step == current.step();
        }

        boolean closed() { return !summary.isEmpty(); }

        List<Note> current() {
            int size = seats.size();
            int start = Math.max(0, (notes.size() - 1) / size * size);
            return notes.subList(start, notes.size());
        }

        List<Role> pending() {
            var missing = new ArrayList<>(seats);
            current().forEach(n -> missing.remove(n.role));
            return missing;
        }

        boolean aligned() {
            return pending().isEmpty() && current().stream().allMatch(n -> n.stance == Stance.SUPPORT);
        }

        // Index the target by issue and round. Neither a repeated claim nor an old seat name identifies it.
        String target(int issue) {
            return issue + "/" + (notes.size() / seats.size() + (aligned() ? 0 : 1));
        }

        void validate() throws IOException {
            if (!context.isEmpty() && !context.matches("[0-9a-f]{64}")) throw new IOException("议题指令记录不完整。");
            if (step < 0 || step > 7 || seats.size() < 2 || !ROLES.keySet().containsAll(seats)
                    || Set.copyOf(seats).size() != seats.size()) {
                throw new IOException("请填写至少两个不同席位。");
            }
            checked(claim);
            checked(location);
            if (!conditions.isEmpty()) checked(conditions);
            if (closed()) checked(summary);
            var remaining = new ArrayList<>(seats);
            boolean unanimous = true;
            for (Note note : notes) {
                if (remaining.isEmpty()) {
                    if (unanimous) throw new IOException("一致意见后不能追加新一轮批注。");
                    remaining.addAll(seats);
                    unanimous = true;
                }
                if (!remaining.remove(note.role) || note.stance == null) throw new IOException("本轮席位不符或重复。");
                unanimous &= note.stance == Stance.SUPPORT;
                checked(note.comment);
                checked(note.check);
            }
        }

        Roundtable table(RuleLoader loader, String selection, Revision revision, int number) throws IOException {
            var source = new Excerpt(revision, location, claim);
            var question = new Question(revision, step, "Q" + number, claim, conditions, "人工记录");
            var table = new Roundtable(loader, question,
                    Set.copyOf(seats), List.of(new Grant(source, Set.copyOf(seats))), Integer.MAX_VALUE);
            if (!selection.equals(loader.selectionRevision())) throw new IOException("规范选择已变化。");
            return table;
        }

        // Bind the form to the same rule snapshots used for replay, including the seats' supplements.
        // No packet leaves this process and neither rule text nor local paths enter the form.
        String rules(Roundtable table, Revision revision, String selection) {
            var stamps = new LinkedHashMap<Integer, String>();
            for (Role seat : seats) {
                var packet = table.claim(seat, revision);
                packet.rules().forEach(rule -> stamps.put(rule.step(), rule.digest()));
                table.abandon(packet, revision);
            }
            return stamps.entrySet().stream().map(e -> e.getKey() + "/" + e.getValue())
                    .collect(Collectors.joining(" ")) + (selection.isEmpty() ? "" : " 选择/" + selection);
        }

        // Replay the existing dispute rules. Individual sessions and model verdicts are never
        // inferred from manual notes. The sole shared reference is the player's issue locator.
        void replay(Roundtable table, Revision revision) {
            for (Note note : notes) {
                if (table.missing().isEmpty()) table.cross(revision);
                var packet = table.claim(note.role, revision);
                table.submit(packet, revision, "人工记录", new Opinion(note.stance, note.comment, Set.of(location), note.check));
            }
        }
    }

    /** View the chosen edition without creating files. Partial rounds hide the text of all their seats. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) return reportText(EMPTY);
        return describe(edition, MeetingFile.read(notebook, paperId, edition, profile).topics());
    }

    /**
     * Review candidate only. Issue text, seat names, evidence locators, comments and checks are
     * private. Even a stance is counted only after all seats in its round have replied.
     */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1 || paperId == null || paperId.isBlank()) return "";
        var topics = MeetingFile.read(notebook, paperId, edition, profile).topics();
        if (topics.isEmpty()) return "";
        var current = MeetingFile.Context.read(notebook, paperId);
        var text = new StringBuilder("第 ").append(edition).append(" 版 · 圆桌手录共 ").append(topics.size())
                .append(" 个议题。仅列状态，不能据此认定证明或独立审核通过。");
        for (int i = topics.size() - 1; i >= 0; i--) {
            var topic = topics.get(i);
            var round = latestRound(topic);
            var line = new StringBuilder("\n议题 ").append(i + 1).append(topic.closed() ? " · 已归档" : " · 讨论中")
                    .append("，第 ").append(topic.step).append(" 步，共 ").append(topic.seats.size()).append(" 席");
            if (!topic.applies(current)) {
                line.append(topic.context.isEmpty() ? "。旧记录无法核对指令" : "。步骤、目标或指令已变")
                        .append("，历史意见不能沿用");
            }
            if (topic.closed()) line.append("。归档仍有复核项");
            if (round.number > 0) {
                line.append("。第 ").append(round.number).append(" 轮")
                        .append(topic.aligned() && !topic.applies(current) ? "需重新核对" : round.status(false));
                long counterexamples = round.notes.stream().filter(n -> n.stance == Stance.COUNTEREXAMPLE).count();
                if (counterexamples > 0) line.append("，反例意见 ").append(counterexamples).append(" 条");
                if (round.earlierCounterexample.isPresent()) line.append("，早期反例待核");
                int prior = (round.number - 1) * topic.seats.size();
                if (topic.notes.subList(0, prior).stream().anyMatch(n ->
                        n.stance == Stance.OBJECT || n.stance == Stance.UNCERTAIN)) {
                    line.append("，请复查早期异议或待核项");
                }
            }
            int pending = topic.pending().size();
            if (pending > 0) line.append("。第 ").append(round.number + 1).append(" 轮尚缺 ").append(pending).append(" 席");
            line.append("。");
            if (text.length() + line.length() > 1960) {
                text.append("\n摘录不完整，另有 ").append(i + 1).append(" 个较早议题未列出。");
                break;
            }
            text.append(line);
        }
        return text.toString();
    }

    /** One local action per form. The binding changes on every save and across editions. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) throw new IOException(EMPTY);
        requireCurrent(notebook, paperId, edition);
        MeetingFile file = MeetingFile.read(notebook, paperId, edition, profile);
        var topics = file.topics();
        var current = MeetingFile.Context.read(notebook, paperId);
        String header = "# 第 " + edition + " 版 · 仅供本机手录。请勿填写私人资料、凭据或路径。\n绑定=" + current.bind(file) + "\n";
        if (!topics.isEmpty()) header += """
                # 回看时不保存。填议题号看完整条件与归档复核项，填议题号/轮次看已收齐的批注，例如 1/2。
                # 填「反例」查阅各议题已收齐的反例意见，填「反例/2」看第二页。
                回看=
                """;
        if (topics.isEmpty() || topics.getLast().closed()) {
            return header + """
                    # 写下一个具体断言和它在本版中的位置。条件可留空。
                    操作=新建
                    议题=
                    条件=
                    位置=
                    # 可选研究者、怀疑者、审稿人、形式化专家。至少保留两个不同席位。
                    席位=研究者、怀疑者
                    """;
        }
        Topic topic = topics.getLast();
        header += "# 议题 " + topics.size() + "　" + topic.claim + "\n# " + topic.location
                + (topic.conditions.isEmpty() ? "" : "　" + topic.conditions)
                + "\n# 同名议题按编号区分，请保留下面的议题号和轮次。\n议题与轮次=" + topic.target(topics.size()) + "\n";
        if (!topic.applies(current)) {
            return header + "# 原讨论与当前步骤、目标或指令无法核对。请先记录遗留问题并归档，再另开议题。\n操作=归档\n复核=\n";
        }
        if (topic.aligned()) return header + "# 同意不代表已证明。请填写下一步复核计划。\n操作=归档\n复核=\n";
        var available = topic.pending().isEmpty() ? topic.seats : topic.pending();
        try {
            var loader = RuleLoader.selected(gameHome, profile);
            String selection = loader.selectionRevision();
            var table = topic.table(loader, selection, file.revision(), topics.size());
            var rules = topic.rules(table, file.revision(), selection);
            header += "# 所选规范按步骤号和摘要列出。保存批注时会重新核对，请保留版本行。\n规范版本=" + rules + "\n";
        } catch (IOException | RuntimeException unavailable) {
            header += "# 暂时无法核对所选规范。可以回看或归档，请核对规范及摘录授权后重新打开表单录入批注。\n";
        }
        return header + """
                # 第 %d 轮，可填席位为%s。收齐本轮批注后才展示。
                # 立场可填支持、反对、反例或待核。复核栏请写仍需检查的具体步骤。
                # 如需结束，请把操作改成归档，留空批注，在复核栏写下遗留问题。
                操作=批注
                发言=%s
                立场=待核
                批注=
                复核=
                """.formatted(1 + topic.notes.size() / topic.seats.size(), labels(available), ROLES.get(available.getFirst()));
    }

    /** Save one topic, one manual contribution or an explicit closing note to the player's profile. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        if (edition < 1) throw new IOException(EMPTY);
        MeetingFile file = MeetingFile.read(notebook, paperId, edition, profile);
        var fields = parse(form);
        var current = MeetingFile.Context.read(notebook, paperId);
        if (!current.bind(file).equals(fields.remove("绑定"))) {
            throw new IOException("稿件、研究指令或讨论记录已变化，请重新打开表单。");
        }
        requireCurrent(notebook, paperId, edition);
        String lookup = fields.remove("回看");
        if (lookup != null && !lookup.isBlank()) return recall(file.topics(), lookup);
        var topics = new ArrayList<>(file.topics());
        Topic active = topics.isEmpty() ? null : topics.getLast();
        String action = fields.remove("操作");
        String expectedRules = fields.remove("规范版本");
        if (active == null || active.closed()) {
            if (!"新建".equals(action)) throw new IOException("请新建议题。");
            var seats = new ArrayList<Role>();
            for (String label : fields.getOrDefault("席位", "").split("[、,，]", -1)) {
                seats.add(value(ROLES, label.strip()));
            }
            fields.remove("席位");
            topics.add(new Topic(current.step(), fields.remove("议题"), fields.getOrDefault("条件", ""),
                    fields.remove("位置"), List.copyOf(seats), List.of(), "", current.digest()));
            fields.remove("条件");
        } else {
            if (!active.target(topics.size()).equals(fields.remove("议题与轮次"))) {
                throw new IOException("批注所指的议题或轮次已变化，请按当前表单重新核对。");
            }
            var notes = new ArrayList<>(active.notes);
            String summary = "";
            String check = checked(fields.remove("复核"));
            if ("归档".equals(action)) {
                if (!fields.getOrDefault("批注", "").isEmpty()) throw new IOException("请先保存批注，再归档。");
                fields.keySet().removeAll(Set.of("发言", "立场", "批注"));
                summary = check;
            } else if ("批注".equals(action) && !active.aligned() && active.applies(current)) {
                notes.add(new Note(value(ROLES, fields.remove("发言")), value(STANCES, fields.remove("立场")),
                        checked(fields.remove("批注")), check));
            } else throw new IOException("请按当前表单选择批注或归档。");
            topics.set(topics.size() - 1, new Topic(active.step, active.claim, active.conditions, active.location,
                    active.seats, List.copyOf(notes), summary, active.context));
        }
        if (!fields.isEmpty()) throw new IOException("表单出现额外字段，请重新打开并逐行填写。");
        Topic changed = topics.getLast();
        changed.validate();
        if (!changed.closed()) {
            try {
                var loader = RuleLoader.selected(gameHome, profile);
                String selection = loader.selectionRevision();
                var table = changed.table(loader, selection, file.revision(), topics.size());
                if (!changed.notes.isEmpty() && !changed.rules(table, file.revision(), selection).equals(expectedRules)) {
                    throw new IOException("规范版本不符");
                }
                changed.replay(table, file.revision());
            } catch (RuntimeException | IOException invalid) {
                throw new IOException("席位或所选研究规范无法核对，请重新打开表单，确认最新规范后再填写。");
            }
        }
        requireCurrent(notebook, paperId, edition);
        if (!current.equals(MeetingFile.Context.read(notebook, paperId))) {
            throw new IOException("研究进度或指令已变化，请重新打开表单。");
        }
        file.write(topics);
        return "已保存到本机。\n" + describe(edition, topics);
    }

    private static void requireCurrent(Notebook notebook, String paperId, int edition) throws IOException {
        if (notebook.store().open(paperId).versions().size() != edition) throw new IOException("历史版本仅供查阅，请打开最新稿。");
    }

    private static String recall(List<Topic> topics, String lookup) throws IOException {
        String[] pair = lookup.split("/", 2);
        long number = pair.length == 1 ? 1 : lookupNumber(pair[1]);
        if (pair[0].equals("反例")) return counterexamples(topics, number);
        long issue = lookupNumber(pair[0]);
        if (issue > topics.size()) throw new IOException("找不到该议题。");
        var topic = topics.get((int) issue - 1);
        if (pair.length == 1) {
            return "议题 " + issue + (topic.closed() ? " · 已归档" : " · 讨论中")
                    + "\n原句　" + topic.claim + "\n条件　" + (topic.conditions.isBlank() ? "未填写" : topic.conditions)
                    + "\n定位　" + topic.location + "\n席位　" + labels(topic.seats)
                    + "\n已收齐 " + topic.notes.size() / topic.seats.size() + " 轮。"
                    + (topic.pending().isEmpty() ? "" : "本轮尚缺" + labels(topic.pending()) + "的意见。")
                    + (topic.closed() ? "\n归档复核项　" + topic.summary : "");
        }
        if (number > topic.notes.size() / topic.seats.size()) throw new IOException("该轮尚未收齐，暂时无法回看。");
        int end = (int) number * topic.seats.size();
        var text = new StringBuilder("回看议题 " + issue + " · 第 " + number + " 轮 · 人工批注，未修改记录\n");
        text.append(brief(topic.claim)).append("\n条件　").append(brief(topic.conditions))
                .append("\n定位　").append(brief(topic.location)).append('\n');
        for (Note note : topic.notes.subList(end - topic.seats.size(), end)) {
            text.append(ROLES.get(note.role)).append(" · ").append(STANCES.get(note.stance)).append("　")
                    .append(note.comment).append("\n  复核　").append(note.check).append('\n');
        }
        return text.toString();
    }

    private static long lookupNumber(String value) throws IOException {
        if (value.matches("[1-9][0-9]*")) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException overflow) {
                throw new IOException("回看编号超出记录范围。");
            }
        }
        throw new IOException("回看请填写议题号、议题号/轮次或反例。");
    }

    // Include archived issues and earlier objections even after a later unanimous round.
    private static String counterexamples(List<Topic> topics, long page) throws IOException {
        final int size = 10;
        long count = 0;
        var rows = new StringBuilder();
        for (int i = 0; i < topics.size(); i++) {
            Topic topic = topics.get(i);
            int seats = topic.seats.size();
            int revealed = topic.notes.size() / seats * seats;
            for (int j = 0; j < revealed; j++) {
                Note note = topic.notes.get(j);
                if (note.stance != Stance.COUNTEREXAMPLE) continue;
                if (count++ / size != page - 1) continue;
                rows.append("\n\n").append(i + 1).append('/').append(j / seats + 1).append(" · ")
                        .append(ROLES.get(note.role)).append(" · ").append(brief(topic.location))
                        .append("\n反例　").append(brief(note.comment)).append("\n复核　").append(brief(note.check));
            }
        }
        if (count == 0) return "已收齐的轮次中暂无反例意见，仍须核对命题和证明。";
        long pages = Math.ceilDiv(count, size);
        if (page > pages) throw new IOException("反例意见共 " + pages + " 页，请核对页码。");
        return "已收齐的反例意见共 " + count + " 条 · 第 " + page + " / " + pages + " 页"
                + "\n仅为手录线索，未判定真假。用议题号/轮次回看整轮内容。" + rows;
    }

    private static Map<String, String> parse(String form) throws IOException {
        if (form == null) throw new IOException("请按模板填写批注。");
        var fields = new LinkedHashMap<String, String>();
        for (var lines = form.lines().iterator(); lines.hasNext(); ) {
            String line = lines.next().strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int equals = line.indexOf('=');
            if (equals < 1 || fields.put(line.substring(0, equals).strip(), line.substring(equals + 1).strip()) != null) {
                throw new IOException("请使用每行一个字段的模板，字段名不能重复。");
            }
        }
        return fields;
    }

    private static String checked(String text) throws IOException {
        if (!Roundtable.hasVisibleText(text)
                || PRIVATE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find()) {
            throw new IOException("每项请填写可见的单行文字，移除路径、凭据和个人资料。");
        }
        return text;
    }

    private static <E> E value(Map<E, String> labels, String text) throws IOException {
        for (var entry : labels.entrySet()) if (entry.getValue().equals(text)) return entry.getKey();
        throw new IOException("请核对参与席位、发言角色与立场。");
    }

    private static String labels(List<Role> roles) {
        return roles.stream().map(ROLES::get).collect(Collectors.joining("、"));
    }

    private static String brief(String text) {
        return text.codePointCount(0, text.length()) <= 88 ? text : text.substring(0, text.offsetByCodePoints(0, 87)) + "…";
    }

    private record Round(int number, List<Note> notes, Optional<Note> earlierCounterexample) {
        String status(boolean local) {
            if (notes.stream().anyMatch(n -> n.stance == Stance.OBJECT || n.stance == Stance.COUNTEREXAMPLE)) {
                return local ? reportText("仍有异议，请对照原文复核") : reportText("仍有异议");
            }
            if (notes.stream().anyMatch(n -> n.stance == Stance.UNCERTAIN)) return reportText("仍缺依据");
            return local ? reportText("意见一致，仍需核对证明") : reportText("意见一致");
        }
    }

    // Both the local report and the review candidate use only fully collected rounds.
    private static Round latestRound(Topic topic) {
        int size = topic.seats.size();
        int number = topic.notes.size() / size;
        int end = number * size;
        int start = Math.max(0, end - size);
        return new Round(number, topic.notes.subList(start, end), topic.notes.subList(0, start).stream()
                .filter(n -> n.stance == Stance.COUNTEREXAMPLE).findFirst());
    }

    private static String describe(int edition, List<Topic> topics) {
        var text = new StringBuilder(reportText("第 ") + edition + reportText(" 版 · 圆桌讨论记录\n"));
        text.append(reportText("本机人工批注，未请求模型或独立盲核，不判定证明通过。\n"));
        if (topics.isEmpty()) return text + reportText("请编辑记录，新建一个议题，写下原句、条件和位置。");
        int start = Math.max(0, topics.size() - 4);
        if (start > 0) text.append(reportText("共 ")).append(topics.size()).append(reportText(" 个议题，列出最近 4 个。\n"));
        for (int i = topics.size() - 1; i >= start; i--) {
            Topic topic = topics.get(i);
            text.append(reportText("\n议题 ")).append(i + 1).append(topic.closed() ? reportText(" · 已归档　") : reportText(" · 讨论中　"))
                    .append(brief(topic.claim)).append(reportText("\n定位　")).append(brief(topic.location));
            if (!topic.conditions.isEmpty()) text.append(reportText("　条件　")).append(brief(topic.conditions));
            text.append('\n');
            var round = latestRound(topic);
            if (!topic.pending().isEmpty()) {
                text.append(reportText("第 ")).append(round.number + 1).append(reportText(" 轮缺少")).append(labels(topic.pending()))
                        .append(reportText("的意见，本轮尚未汇齐。\n"));
            }
            if (round.number > 0) {
                text.append(reportText("第 ")).append(round.number).append(reportText(" 轮 · ")).append(round.status(true)).append(reportText("。\n"));
                for (Note note : round.notes) {
                    text.append(ROLES.get(note.role)).append(" · ").append(STANCES.get(note.stance)).append("　")
                            .append(brief(note.comment)).append(reportText("\n  复核　")).append(brief(note.check)).append('\n');
                }
                round.earlierCounterexample.ifPresent(note -> text.append(reportText("早期反例待核　"))
                        .append(brief(note.comment)).append('\n'));
            }
            if (topic.closed()) text.append(reportText("归档复核项　")).append(brief(topic.summary)).append('\n');
        }
        Topic last = topics.getLast();
        if (last.closed()) text.append(reportText("可编辑记录，另开议题。"));
        else if (last.aligned()) text.append(reportText("请写下复核计划，再归档。"));
        else if (last.pending().isEmpty()) text.append(reportText("请逐席补充下一轮批注，或填写复核计划并归档。"));
        else text.append(reportText("请为未提交的席位分别录入意见。"));
        return text.toString();
    }
}
