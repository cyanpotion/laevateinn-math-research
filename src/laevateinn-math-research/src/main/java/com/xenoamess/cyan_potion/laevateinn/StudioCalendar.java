package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Timeline;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Personal one-off reminders. Journal deadlines are read separately and never enter the editable form. */
final class StudioCalendar {
    private static final String GUIDE = """
            # 每行一项个人提醒。日期按本地时间填写，时分可省略。示例
            # %s 09:30 | 待办 | 核对引理 2 的边界条件
            # 改日期可移期，把待办改为完成可勾销。删掉整行可移除提醒。
            # 请保留下方绑定行。只在本机保存，不会自动启动研究或修改期刊截止时间。
            """;
    private static final int MAX_LENGTH = 65_536;
    static final MonthDay BIRTHDAY = MonthDay.of(3, 14);

    private StudioCalendar() { }

    record Reminder(LocalDate date, String when, boolean done, String note) {
        String line() {
            return when + (done ? " | 完成 | " : " | 待办 | ") + note;
        }

        String time() { return when.substring(10).strip(); }

        Reminder toggle() { return new Reminder(date, when, !done, note); }

        static Reminder fromEditor(LocalDate selected, boolean done, String input) {
            var parts = input.lines().map(String::strip).toList();
            if (parts.isEmpty() || parts.size() > 2 || parts.getFirst().isBlank()) throw new IllegalArgumentException();
            String schedule = parts.size() == 1 ? "" : parts.getLast().replace('：', ':');
            if (schedule.isEmpty()) schedule = selected.toString();
            else if (schedule.matches("[0-9]{2}:[0-9]{2}")) schedule = selected + " " + schedule;
            return checked(schedule, done, parts.getFirst());
        }

        static Reminder checked(String when, boolean done, String note) {
            if (!when.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}( [0-9]{2}:[0-9]{2})?")
                    || note.isBlank() || note.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException();
            }
            LocalDate day = LocalDate.parse(when.substring(0, 10));
            if (when.length() > 10) LocalTime.parse(when.substring(11));
            if (day.getYear() == 0) throw new IllegalArgumentException();
            return new Reminder(day, when, done, note);
        }
    }

    private record Snapshot(String revision, List<Reminder> reminders) {
        Snapshot { reminders = List.copyOf(reminders); }

        String binding(Path file, LocalDate date) {
            String key = file + "\n" + date + "\n" + revision + "\n" + body();
            return "绑定=" + UUID.nameUUIDFromBytes(key.getBytes(UTF_8));
        }

        String body() {
            StringBuilder text = new StringBuilder();
            for (Reminder item : reminders) text.append(item.line()).append('\n');
            return text.toString();
        }
    }

    /** One read supplies the grid, agenda, original text report and optimistic edit token. */
    record Book(Path file, LocalDate opened, Snapshot personal, List<Timeline> revisions) {
        Book atDate(LocalDate date) { return new Book(file, date, personal, revisions); }

        boolean editable() { return personal != null; }

        List<Reminder> reminders() { return personal == null ? List.of() : personal.reminders(); }

        String replace(LocalDate today, Reminder original, Reminder replacement) throws IOException {
            if (personal == null) return "未保存。请先核对本机日历档案。";
            var next = new ArrayList<>(reminders());
            if (original != null && !next.remove(original)) return "未保存。请重新打开日历。";
            if (replacement != null) {
                if (next.contains(replacement)) return "未保存。已有相同提醒。";
                next.add(replacement);
            }
            return save(file.getParent(), today, personal.binding(file, opened) + "\n" + new Snapshot("", next).body());
        }

        String report() { return StudioCalendar.report(this); }
    }

    static Book load(Path profile, LocalDate date) throws IOException {
        Path personal = file(profile);
        Snapshot state;
        List<Timeline> revisions;
        try {
            state = read(personal);
        } catch (IOException unavailable) {
            state = null;
        }
        try {
            revisions = new SubmissionLedger(profile).timelines().stream()
                    .filter(t -> t.status() == Type.MAJOR_REVISION || t.status() == Type.MINOR_REVISION)
                    .sorted(Comparator.comparing(Timeline::deadline,
                            Comparator.nullsLast(Comparator.comparing(ZonedDateTime::toInstant))))
                    .toList();
        } catch (IOException unavailable) {
            revisions = null;
        }
        return new Book(personal, date, state, revisions);
    }

    static String report(Path profile, LocalDate date) throws IOException {
        return load(profile, date).report();
    }

    private static String report(Book book) {
        LocalDate date = book.opened();
        StringBuilder out = new StringBuilder("研究日历  ·  ").append(date).append("  ·  本地日期\n");
        if (BIRTHDAY.equals(MonthDay.from(date))) {
            out.append("\nπ  圆周率日，也是莱雯婷的生日。有空去「私人信箱」看看吧。\n");
        }
        if (book.revisions() != null) {
            appendDeadlines(out, date, book.revisions());
        } else {
            out.append("\n返修截止时间暂时无法读取，请核对投稿档案。\n");
        }
        if (book.personal() == null) {
            return out.append("\n个人提醒暂时无法读取，请核对本机日历档案。").toString();
        }
        List<Reminder> entries = book.reminders();
        int done = 0;
        for (Reminder item : entries) {
            if (item.done()) {
                done++;
                continue;
            }
            String kind = item.date().isBefore(date) ? "已过期" : item.date().equals(date) ? "今天" : "即将到来";
            out.append('\n').append(kind).append("    ").append(item.when()).append("    ")
                    .append(caption(item.note(), "全文见编辑框"));
        }
        if (done == entries.size()) out.append("\n个人提醒暂无待办。点选日期即可添加。");
        out.append("\n\n个人提醒    待办 ").append(entries.size() - done).append(" 项    已完成 ").append(done).append(" 项");
        return out.toString();
    }

    // Keep subsequent dates on screen without changing the original note or the journal registration.
    private static String caption(String value, String detail) {
        if (value.codePointCount(0, value.length()) <= 72) return value;
        return value.substring(0, value.offsetByCodePoints(0, 48)) + "…"
                + value.substring(value.offsetByCodePoints(value.length(), -16)) + "（" + detail + "）";
    }

    private static void appendDeadlines(StringBuilder out, LocalDate today, List<Timeline> revisions) {
        ZoneId zone = ZoneId.systemDefault();
        for (var revision : revisions) {
            var paper = revision.registration();
            out.append("\n返修截止（只读）    ").append(caption(paper.journal(), "全名见投稿记录"))
                    .append("\n论文 ").append(paper.paperId()).append("  ·  第 ").append(revision.delivery().edition())
                    .append(" 版  ·  返修第 ").append(revision.resubmissions() + 1).append(" 轮")
                    .append(revision.status() == Type.MAJOR_REVISION ? "（大修）" : "（小修）");
            var deadline = revision.deadline();
            if (deadline == null) {
                out.append("\n截止时间未知，请核对期刊来信。\n");
                continue;
            }
            try {
                var local = deadline.withZoneSameInstant(zone);
                if (deadline.equals(local)) out.append("\n期刊时间与本地时间    ").append(local);
                else out.append("\n期刊时间    ").append(deadline).append("\n本地时间    ").append(local);
                long days = ChronoUnit.DAYS.between(today, local.toLocalDate());
                out.append("  ·  ");
                if (days < 0) out.append("已过截止日 ").append(-days).append(" 天");
                else if (days == 0) out.append("截止日为今天，请核对时刻");
                else out.append("距截止日 ").append(days).append(" 天");
            } catch (DateTimeException outsideLocalRange) {
                out.append("\n期刊时间    ").append(deadline).append("\n超出本地时区显示范围，请核对期刊时间。");
            }
            out.append('\n');
        }
    }

    static String template(Path profile, LocalDate date) throws IOException {
        Path file = file(profile);
        Snapshot state = read(file);
        return GUIDE.formatted(date) + state.binding(file, date) + "\n" + state.body();
    }

    static synchronized String save(Path profile, LocalDate date, String form) throws IOException {
        if (form == null || form.length() > MAX_LENGTH || !UTF_8.newEncoder().canEncode(form)) {
            return "未保存。请缩短提醒并检查文字。";
        }
        List<String> lines = form.lines().map(String::strip)
                .filter(line -> !line.isBlank() && !line.startsWith("#")).toList();
        Path file = file(profile);
        Files.createDirectories(file.getParent());
        try (var channel = FileChannel.open(file.resolveSibling("calendar.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             var _ = channel.lock()) {
            Snapshot current = read(file);
            if (lines.isEmpty() || !lines.getFirst().equals(current.binding(file, date))) {
                return "未保存。日期、档案或日历已变更，请重新打开表单。";
            }
            Snapshot next;
            try {
                next = new Snapshot(UUID.randomUUID().toString(), parse(lines.subList(1, lines.size())));
            } catch (IllegalArgumentException | DateTimeException invalid) {
                return "未保存。请逐行填写有效日期、待办或完成、提醒内容，用竖线分隔，勿重复。";
            }
            String body = next.body();
            if (body.length() + GUIDE.formatted(date).length() + 64 > MAX_LENGTH) {
                return "未保存。请缩短提醒。";
            }
            if (!current.reminders().equals(next.reminders())) {
                Path tmp = Files.createTempFile(file.getParent(), "calendar-", ".tmp");
                try {
                    Files.writeString(tmp, next.revision() + "\n" + body);
                    Files.move(tmp, file, ATOMIC_MOVE, REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
            return "已保存本地日历，共 " + next.reminders().size() + " 项个人提醒。";
        }
    }

    private static List<Reminder> parse(List<String> lines) {
        var unique = new LinkedHashSet<Reminder>();
        for (String line : lines) {
            String[] fields = line.split("[|｜]", 3);
            if (fields.length != 3) throw new IllegalArgumentException();
            String when = fields[0].strip(), state = fields[1].strip(), note = fields[2].strip();
            if (!(state.equals("待办") || state.equals("完成"))
                    || !unique.add(Reminder.checked(when, state.equals("完成"), note))) {
                throw new IllegalArgumentException();
            }
        }
        var sorted = new ArrayList<>(unique);
        sorted.sort(Comparator.comparing(Reminder::when));
        return sorted;
    }

    private static Path file(Path profile) throws IOException {
        Path root = profile.toAbsolutePath().normalize();
        if (!Files.notExists(root, NOFOLLOW_LINKS) && !Files.isDirectory(root, NOFOLLOW_LINKS)) {
            throw new IOException("请检查本机日历档案目录。");
        }
        return root.resolve("calendar.txt");
    }

    private static Snapshot read(Path file) throws IOException {
        if (Files.notExists(file, NOFOLLOW_LINKS)) return new Snapshot("", List.of());
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new IOException("请核对日历文件。");
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_LENGTH * 4 + 1);
            String stored = UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            if (stored.length() > MAX_LENGTH || !stored.endsWith("\n")) throw new IllegalArgumentException();
            var lines = stored.lines().toList();
            String revision = UUID.fromString(lines.getFirst()).toString();
            var saved = new Snapshot(revision, parse(lines.subList(1, lines.size())));
            if (!stored.equals(revision + "\n" + saved.body())) throw new IllegalArgumentException();
            return saved;
        } catch (IllegalArgumentException | DateTimeException invalid) {
            throw new IOException("本机日历记录损坏，原文件已保留。");
        }
    }
}
