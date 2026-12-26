package com.xenoamess.cyan_potion.laevateinn.meetings;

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
                 String summary) {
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

        void validate() throws IOException {
            if (step < 0 || step > 7 || seats.size() < 2 || !ROLES.keySet().containsAll(seats)
                    || Set.copyOf(seats).size() != seats.size()) {
                throw new IOException("请填写至少两个不同席位。");
            }
            checked(claim);
            checked(location);
            if (!conditions.isEmpty()) checked(conditions);
            if (closed()) checked(summary);
            var remaining = new ArrayList<>(seats);
            for (Note note : notes) {
                if (remaining.isEmpty()) remaining.addAll(seats);
                if (!remaining.remove(note.role) || note.stance == null) throw new IOException("本轮席位不符或重复。");
                checked(note.comment);
                checked(note.check);
            }
        }

        // Replay the existing dispute rules. Individual sessions and model verdicts are never
        // inferred from manual notes. The sole shared reference is the player's issue locator.
        void replay(Path home, Revision revision, int number) throws IOException {
            var source = new Excerpt(revision, location, claim);
            var question = new Question(revision, step, "Q" + number, claim, conditions, "人工记录");
            var table = new Roundtable(new RuleLoader(home.resolve("math_research_public")), question,
                    Set.copyOf(seats), List.of(new Grant(source, Set.copyOf(seats))), Integer.MAX_VALUE);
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
        if (edition < 1) return EMPTY;
        return describe(edition, MeetingFile.read(notebook, paperId, edition, profile).topics());
    }

    /** One local action per form. The binding changes on every save and across editions. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1) throw new IOException(EMPTY);
        requireCurrent(notebook, paperId, edition);
        MeetingFile file = MeetingFile.read(notebook, paperId, edition, profile);
        var topics = file.topics();
        String header = "# 第 " + edition + " 版 · 仅供本机手录。请勿填写私人资料、凭据或路径。\n绑定=" + file.binding() + "\n";
        if (!topics.isEmpty()) header += "# 回看已收齐的批注，填写议题号/轮次，例如 1/2。回看时不保存。\n回看=\n";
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
                + (topic.conditions.isEmpty() ? "" : "　" + topic.conditions) + "\n";
        if (topic.aligned()) return header + "# 同意不代表已证明。请填写下一步复核计划。\n操作=归档\n复核=\n";
        var available = topic.pending().isEmpty() ? topic.seats : topic.pending();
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
        if (!file.binding().equals(fields.remove("绑定"))) {
            throw new IOException("稿件版本或讨论记录已变化，请重新打开表单。");
        }
        String lookup = fields.remove("回看");
        if (lookup != null && !lookup.isBlank()) return recall(file.topics(), lookup);
        requireCurrent(notebook, paperId, edition);
        var topics = new ArrayList<>(file.topics());
        Topic active = topics.isEmpty() ? null : topics.getLast();
        String action = fields.remove("操作");
        if (active == null || active.closed()) {
            if (!"新建".equals(action)) throw new IOException("请新建议题。");
            var seats = new ArrayList<Role>();
            for (String label : fields.getOrDefault("席位", "").split("[、,，]", -1)) {
                seats.add(value(ROLES, label.strip()));
            }
            fields.remove("席位");
            int step = notebook.run(paperId).map(run -> run.step()).orElse(5);
            topics.add(new Topic(step, fields.remove("议题"), fields.getOrDefault("条件", ""),
                    fields.remove("位置"), List.copyOf(seats), List.of(), ""));
            fields.remove("条件");
        } else {
            var notes = new ArrayList<>(active.notes);
            String summary = "";
            String check = checked(fields.remove("复核"));
            if ("归档".equals(action)) {
                if (!fields.getOrDefault("批注", "").isEmpty()) throw new IOException("请先保存批注，再归档。");
                fields.keySet().removeAll(Set.of("发言", "立场", "批注"));
                summary = check;
            } else if ("批注".equals(action) && !active.aligned()) {
                notes.add(new Note(value(ROLES, fields.remove("发言")), value(STANCES, fields.remove("立场")),
                        checked(fields.remove("批注")), check));
            } else throw new IOException("请按当前表单选择批注或归档。");
            topics.set(topics.size() - 1, new Topic(active.step, active.claim, active.conditions, active.location,
                    active.seats, List.copyOf(notes), summary));
        }
        if (!fields.isEmpty()) throw new IOException("表单出现额外字段，请重新打开并逐行填写。");
        Topic changed = topics.getLast();
        changed.validate();
        if (!changed.closed()) {
            try {
                changed.replay(gameHome, file.revision(), topics.size());
            } catch (RuntimeException | IOException invalid) {
                throw new IOException("请核对本轮发言席位和公共研究规范。");
            }
        }
        requireCurrent(notebook, paperId, edition);
        file.write(topics);
        return "已保存到本机。\n" + describe(edition, topics);
    }

    private static void requireCurrent(Notebook notebook, String paperId, int edition) throws IOException {
        if (notebook.store().open(paperId).versions().size() != edition) throw new IOException("历史版本仅供查阅，请打开最新稿。");
    }

    private static String recall(List<Topic> topics, String lookup) throws IOException {
        if (!lookup.matches("[1-9][0-9]{0,5}/[1-9][0-9]{0,5}")) throw new IOException("回看请填写议题号/轮次。");
        String[] pair = lookup.split("/");
        int issue = Integer.parseInt(pair[0]);
        int round = Integer.parseInt(pair[1]);
        if (issue > topics.size()) throw new IOException("找不到该议题。");
        var topic = topics.get(issue - 1);
        int end = round * topic.seats.size();
        if (end > topic.notes.size()) throw new IOException("该轮尚未收齐，暂时无法回看。");
        var text = new StringBuilder("回看议题 " + issue + " · 第 " + round + " 轮 · 人工批注，未修改记录\n");
        text.append(brief(topic.claim)).append("\n条件　").append(brief(topic.conditions))
                .append("\n定位　").append(brief(topic.location)).append('\n');
        for (Note note : topic.notes.subList(end - topic.seats.size(), end)) {
            text.append(ROLES.get(note.role)).append(" · ").append(STANCES.get(note.stance)).append("　")
                    .append(note.comment).append("\n  复核　").append(note.check).append('\n');
        }
        return text.toString();
    }

    private static Map<String, String> parse(String form) throws IOException {
        if (form == null || form.length() > 8192) throw new IOException("请按模板填写简短批注。");
        var fields = new LinkedHashMap<String, String>();
        for (String line : form.lines().map(String::strip).toList()) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            int equals = line.indexOf('=');
            if (equals < 1 || fields.put(line.substring(0, equals).strip(), line.substring(equals + 1).strip()) != null) {
                throw new IOException("请使用每行一个字段的模板，字段名不能重复。");
            }
        }
        return fields;
    }

    private static String checked(String text) throws IOException {
        if (text == null || text.isBlank() || text.length() > 400
                || PRIVATE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find()) {
            throw new IOException("每项请写 1 至 400 字的单行短句，移除路径、凭据和个人资料。");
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

    private static String describe(int edition, List<Topic> topics) {
        var text = new StringBuilder("第 " + edition + " 版 · 圆桌讨论记录\n");
        text.append("本机人工批注，未请求模型或独立盲核，不判定证明通过。\n");
        if (topics.isEmpty()) return text + "请编辑记录，新建一个议题，写下原句、条件和位置。";
        int start = Math.max(0, topics.size() - 4);
        if (start > 0) text.append("共 ").append(topics.size()).append(" 个议题，列出最近 4 个。\n");
        for (int i = topics.size() - 1; i >= start; i--) {
            Topic topic = topics.get(i);
            text.append("\n议题 ").append(i + 1).append(topic.closed() ? " · 已归档　" : " · 讨论中　")
                    .append(brief(topic.claim)).append("\n定位　").append(brief(topic.location));
            if (!topic.conditions.isEmpty()) text.append("　条件　").append(brief(topic.conditions));
            text.append('\n');
            int count = topic.seats.size();
            int complete = topic.notes.size() / count;
            if (!topic.pending().isEmpty()) {
                text.append("第 ").append(complete + 1).append(" 轮缺少").append(labels(topic.pending()))
                        .append("的意见，本轮尚未汇齐。\n");
            }
            // Only a completed round may be displayed. Earlier counterexamples stay visible
            // even if everyone later voiced support.
            List<Note> shared = topic.notes.subList(0, complete * count);
            if (!shared.isEmpty()) {
                var latest = shared.subList(shared.size() - count, shared.size());
                text.append("第 ").append(complete).append(" 轮");
                if (latest.stream().anyMatch(n -> n.stance == Stance.OBJECT || n.stance == Stance.COUNTEREXAMPLE)) {
                    text.append(" · 仍有异议，请对照原文复核。\n");
                } else if (latest.stream().anyMatch(n -> n.stance == Stance.UNCERTAIN)) {
                    text.append(" · 仍缺依据。\n");
                } else text.append(" · 意见一致，仍需核对证明。\n");
                for (Note note : latest) {
                    text.append(ROLES.get(note.role)).append(" · ").append(STANCES.get(note.stance)).append("　")
                            .append(brief(note.comment)).append("\n  复核　").append(brief(note.check)).append('\n');
                }
                shared.subList(0, shared.size() - count).stream().filter(n -> n.stance == Stance.COUNTEREXAMPLE)
                        .findFirst().ifPresent(note -> text.append("早期反例待核　").append(brief(note.comment)).append('\n'));
            }
            if (topic.closed()) text.append("归档复核项　").append(brief(topic.summary)).append('\n');
        }
        Topic last = topics.getLast();
        if (last.closed()) text.append("可编辑记录，另开议题。");
        else if (last.aligned()) text.append("请写下复核计划，再归档。");
        else if (last.pending().isEmpty()) text.append("请逐席补充下一轮批注，或填写复核计划并归档。");
        else text.append("请为未提交的席位分别录入意见。");
        return text.toString();
    }
}
