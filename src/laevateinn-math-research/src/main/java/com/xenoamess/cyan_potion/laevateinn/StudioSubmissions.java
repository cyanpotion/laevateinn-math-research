package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Article;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Evidence;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Ranking;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Timeline;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Native-only journal registration. No upload, filesystem access to attachments or network lookup. */
final class StudioSubmissions {
    private static final Set<String> FIELDS = Set.of("事件", "期刊", "稿型", "版本", "时间", "截止", "依据", "已核对",
            "稿号", "附件摘要", "附件文件", "期刊DOI", "文章页", "分区体系", "学科", "年份", "分区", "分区依据", "分区已核对", "更正序号", "原因", "绑定");

    private StudioSubmissions() {}

    static String label(Type type) {
        return switch (type) {
            case PLANNED -> "计划";
            case CANCELLED -> "取消计划";
            case SUBMITTED -> "投稿";
            case EDITORIAL -> "编辑审核";
            case PEER_REVIEW -> "外审";
            case REPLY -> "期刊回复";
            case MINOR_REVISION -> "小修";
            case MAJOR_REVISION -> "大修";
            case EXTENSION -> "延期";
            case RESUBMITTED -> "修回";
            case WITHDRAWAL_REQUESTED -> "申请撤回";
            case WITHDRAWAL_DENIED -> "撤回未获准";
            case WITHDRAWN -> "确认撤回";
            case REJECTED -> "拒稿";
            case ACCEPTED -> "录用";
            case PUBLISHED -> "发表";
        };
    }

    private static List<Timeline> history(SubmissionLedger ledger, String paper) throws IOException {
        if (paper == null || !paper.matches("[A-Za-z0-9_-]{1,96}")) throw new IOException("请先选择论文。");
        return ledger.timelines().stream().filter(t -> t.registration().paperId().equals(paper)).toList();
    }

    static String report(Path profile, String paperId) throws IOException {
        return report(profile, paperId, Clock.systemDefaultZone());
    }

    static String report(Path profile, String paperId, Clock clock) throws IOException {
        var history = history(new SubmissionLedger(profile), paperId);
        if (history.isEmpty()) return reportText("本篇暂无投稿记录。请在期刊系统亲自递交后登记，也可以先记录投稿计划。");
        var out = new StringBuilder(reportText("本篇投稿与返修  ·  仅本机登记\n"));
        var snapshot = Clock.fixed(clock.instant(), clock.getZone());
        var attempts = SubmissionLedger.asOf(history, snapshot.instant());
        var latest = attempts.getLast().current();
        boolean planned = latest.status() == Type.PLANNED || latest.status() == Type.CANCELLED;
        out.append(reportText("最近一次  ·  ")).append(latest.registration().journal()).append("  ·  ")
                .append(reportText(label(latest.status()))).append(planned ? reportText("  ·  计划稿第 ") : reportText("  ·  最近投出第 "))
                .append(latest.delivery().edition()).append(reportText(" 版\n"));
        if (latest.withdrawalRequested()) out.append(reportText("已申请撤回，仍占用名额。请等待期刊确认。\n"));
        if (latest.status() == Type.MINOR_REVISION || latest.status() == Type.MAJOR_REVISION) {
            out.append(reportText("返修第 ")).append(latest.resubmissions() + 1).append(reportText(" 轮  ·  "));
            deadline(out, latest.deadline(), snapshot);
        }
        if (!attempts.getLast().deferred().isEmpty()) {
            out.append(reportText("事件 ")).append(attempts.size()).append('.').append(latest.events().size() + 1)
                    .append(reportText(" 的时间在未来，从该项起暂不计入当前进度。请核对日期和时区。\n"));
        }
        // The archive keeps the original event numbers for corrections, including future entries.
        for (int attempt = history.size(); attempt > 0; attempt--) {
            var t = history.get(attempt - 1);
            out.append(reportText("\n第 ")).append(attempt).append(reportText(" 次  ·  ")).append(t.registration().journal()).append("  ·  ");
            if (attempt > attempts.size()) {
                out.append(reportText("暂未生效\n"));
            } else {
                var current = attempts.get(attempt - 1).current();
                out.append(reportText(label(current.status()))).append(reportText("  ·  已修回 ")).append(current.resubmissions()).append(reportText(" 次\n"));
            }
            int index = 0;
            for (var event : t.events()) {
                out.append(attempt).append('.').append(++index).append("  ").append(reportText(label(event.type())))
                        .append("  ·  ").append(event.at() == null ? reportText("日期未知") : event.at());
                if (attempt > attempts.size() || attempt == attempts.size() && index > latest.events().size())
                    out.append(reportText("  ·  暂未生效"));
                if (event.delivery() != null) {
                    int edition = event.delivery().edition();
                    out.append(ReportText.format("submissions.edition", "  ·  第 " + edition + " 版", "edition", edition));
                }
                if (event.delivery() != null && !event.delivery().attachmentSha256().isEmpty())
                    out.append(reportText("  ·  已存附件摘要"));
                if (event.deadline() != null) out.append(reportText("  ·  当次截止 ")).append(event.deadline());
                out.append(event.confirmed() ? reportText("  ·  玩家已核对") : event.evidence() == null ? reportText("  ·  待补证") : reportText("  ·  待核对"));
                if (event.article() != null && event.article().ranking() != null) {
                    var rank = event.article().ranking();
                    out.append("  ·  ").append(rank.year()).append(reportText(" 年 ")).append(rank.quartile()).append(reportText(" 区"))
                            .append(rank.source().confirmedByPlayer() ? reportText("（已核对）") : reportText("（待核对）"));
                }
                out.append('\n');
            }
            int revisions = t.history().size() - t.events().size();
            if (revisions > 0) out.append(reportText("已更正 ")).append(revisions).append(reportText(" 次，原记录保留在本地。\n"));
        }
        return out.append(reportText("\n未核对的决定暂不计入录用率。稿号、来信位置和链接仅存于本机档案。")).toString();
    }

    // Compare instants, not local dates. A daylight-saving transition can make the last day shorter.
    private static void deadline(StringBuilder out, ZonedDateTime due, Clock clock) {
        if (due == null) {
            out.append(reportText("截止时间未知，请核对期刊来信。\n"));
            return;
        }
        out.append(reportText("当前截止时间  ")).append(due).append('\n');
        try {
            out.append(reportText("本地时间  ")).append(due.withZoneSameInstant(clock.getZone()));
        } catch (DateTimeException unsupported) {
            out.append(reportText("超出本地时区显示范围"));
        }
        Duration left = Duration.between(clock.instant(), due.toInstant());
        if (left.isNegative() || left.isZero()) out.append(reportText("  ·  已到期，请核对延期或修回记录。"));
        else if (left.toMinutes() == 0) out.append(reportText("  ·  距截止不足 1 分钟"));
        else {
            out.append(reportText("  ·  距截止 "));
            if (left.toDays() > 0) out.append(left.toDays()).append(reportText(" 天 "));
            if (left.toHoursPart() > 0) out.append(left.toHoursPart()).append(reportText(" 小时 "));
            out.append(left.toMinutesPart()).append(reportText(" 分钟"));
        }
        out.append('\n');
    }

    // A second dialog from the same snapshot uses the same event ID. The ledger rejects conflicting retries.
    private static UUID binding(Path profile, String paper, List<Timeline> history) {
        var key = new StringBuilder(profile.toAbsolutePath().normalize().toString()).append('\0').append(paper);
        for (var t : history) key.append('\0').append(t.history().getLast().event().id());
        return UUID.nameUUIDFromBytes(key.toString().getBytes(StandardCharsets.UTF_8));
    }

    static String template(Path profile, String paperId) throws IOException {
        return template(profile, paperId, Clock.systemUTC());
    }

    record PackageDefaults(String journal, String type, String stamp) {}

    private static PackageDefaults defaults(Path profile, String paperId, List<Timeline> history) {
        var latest = history.isEmpty() ? null : history.getLast();
        var current = latest == null || switch (latest.status()) {
            case REJECTED, WITHDRAWN, CANCELLED -> true;
            default -> false;
        } ? null : latest.registration();
        return new PackageDefaults(current == null ? "" : current.journal(),
                current == null ? "Article" : current.articleType(), binding(profile, paperId, history).toString());
    }

    static PackageDefaults defaults(Path profile, String paperId) throws IOException {
        return defaults(profile, paperId, history(new SubmissionLedger(profile), paperId));
    }

    static String template(Path profile, String paperId, Clock clock) throws IOException {
        var history = history(new SubmissionLedger(profile), paperId);
        var latest = history.isEmpty() ? null : history.getLast();
        var current = defaults(profile, paperId, history);
        String hint = current.journal().isEmpty() ? "请先登记计划或投稿。" : "最近登记为" + label(latest.status()) + "。";
        var attempts = SubmissionLedger.asOf(history, clock.instant());
        if (!attempts.isEmpty() && !attempts.getLast().deferred().isEmpty()) {
            var active = attempts.getLast().current();
            hint = "第 " + attempts.size() + " 次投稿当前为" + label(active.status()) + "。自事件 "
                    + attempts.size() + "." + (active.events().size() + 1)
                    + " 起暂未生效。追加记录会排在全部事件之后，请核对时间和更正序号。";
        }
        return """
                # 只登记一项本机事实，不向期刊发送。%s
                # 只准备材料时，事件填「准备投稿包」，另填期刊、稿型和版本。下一页分包，不登记。
                # 事件可填  计划、取消计划、投稿、编辑审核、外审、期刊回复、小修、大修、延期、修回、申请撤回、撤回未获准、确认撤回、拒稿、录用、发表
                事件=
                期刊=%s
                稿型=%s
                # 计划、投稿、修回须填正整数版本，稿号可留空
                版本=
                稿号=
                # 仅投稿或修回可选填实际投递文件。可多选，或填本机绝对路径，多份用 | 分隔。另页确认后仅保存摘要。
                # 也可单填 64 位 SHA-256，未知留空。更正时须重填应保留的摘要。
                附件文件=
                附件摘要=
                # 时间和截止须带时区，如 2026-03-14T16:30+08:00 或 2026-03-14T08:30Z。未知留空
                时间=
                截止=
                # 只填本地凭据代号，亲自核对后将“否”改为“是”
                依据=
                已核对=否
                # 以下仅正式发表时选填，勿填预印本
                期刊DOI=
                文章页=
                分区体系=
                学科=
                年份=
                分区=
                分区依据=
                分区已核对=否
                # 更正时填原事件序号（如 1.2）、原因和完整替换内容
                更正序号=
                原因=
                # 保留下方绑定行
                绑定=%s
                """.formatted(hint, current.journal(), current.type(), current.stamp());
    }

    // Only fixed labels and guidance are safe to show. Parser diagnostics may contain private values.
    static final class FormError extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        FormError(String hint) { super(hint); }
    }

    static Map<String, String> parse(String form) {
        if (form == null || form.isBlank()) throw new FormError("请使用本篇的登记表。");
        Map<String, String> fields = new HashMap<>();
        int row = 0;
        var lines = form.lines().iterator();
        while (lines.hasNext()) {
            String line = lines.next().strip();
            row++;
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] pair = line.split("=", 2);
            String key = pair[0].strip();
            if (pair.length != 2 || !FIELDS.contains(key))
                throw new FormError("请检查第 " + row + " 行，保留原字段名和等号。");
            if (fields.put(key, pair[1].strip()) != null) throw new FormError("“" + key + "”只能填写一次。");
        }
        FIELDS.forEach(key -> fields.putIfAbsent(key, ""));
        return fields;
    }

    static String required(Map<String, String> f, String key) {
        String value = f.get(key);
        if (value.isBlank()) throw new FormError("请填写“" + key + "”。");
        if (value.codePoints().anyMatch(Character::isISOControl))
            throw new FormError("请去掉“" + key + "”中的制表符等控制字符。");
        return value;
    }

    private static Evidence evidence(Map<String, String> f, String prefix) {
        String key = prefix + "依据";
        String checked = f.get(prefix + "已核对");
        if (checked.equals("是")) return new Evidence(required(f, key), true);
        if (!checked.isEmpty() && !checked.equals("否"))
            throw new FormError("“" + prefix + "已核对”请填是或否。");
        return f.get(key).isEmpty() ? null : new Evidence(required(f, key), false);
    }

    private static Article article(Map<String, String> f, Type type) {
        var proof = evidence(f, "分区");
        if (type != Type.PUBLISHED) {
            for (var key : List.of("文章页", "期刊DOI", "分区体系", "学科", "年份", "分区", "分区依据")) {
                if (!f.get(key).isEmpty()) throw new FormError("“" + key + "”仅在发表时填写。");
            }
            return null;
        }
        Ranking rank = null;
        if (proof != null || !f.get("分区体系").isEmpty() || !f.get("学科").isEmpty()
                || !f.get("年份").isEmpty() || !f.get("分区").isEmpty()) {
            String system = required(f, "分区体系");
            String subject = required(f, "学科");
            if (!f.get("年份").matches("[1-9][0-9]{3}")) throw new FormError("“年份”请填四位年份。");
            if (!f.get("分区").matches("[1-4]")) throw new FormError("“分区”请填 1 至 4。");
            if (proof == null) throw new FormError("请填写“分区依据”。");
            rank = new Ranking(system, subject, Integer.parseInt(f.get("年份")),
                    Integer.parseInt(f.get("分区")), proof);
        }
        if (rank == null && f.get("文章页").isEmpty() && f.get("期刊DOI").isEmpty()) return null;
        Article article;
        try {
            article = new Article(f.get("文章页"), f.get("期刊DOI"), rank);
        } catch (IllegalArgumentException invalid) {
            try {
                new Article(f.get("文章页"), "", null);
            } catch (IllegalArgumentException page) {
                throw new FormError("“文章页”请填正式期刊的 HTTPS 文章链接。");
            }
            throw new FormError("“期刊DOI”请填正式期刊 DOI，去掉网址前缀。");
        }
        if (article.conflictingReference())
            throw new FormError("请核对“文章页”和“期刊DOI”，使用正式发表的公开链接，勿填预印本或私人参数。");
        return article;
    }

    private static ZonedDateTime time(Map<String, String> f, String key) {
        String value = f.get(key);
        if (value.isEmpty()) return null;
        try {
            // Reject nonexistent local times or incompatible offsets instead of silently shifting the receipt.
            var parsed = DateTimeFormatter.ISO_ZONED_DATE_TIME.parse(value);
            return ZonedDateTime.ofStrict(LocalDateTime.from(parsed), ZoneOffset.from(parsed), ZoneId.from(parsed));
        } catch (DateTimeException invalid) {
            throw new FormError("请核对“" + key + "”的日期和时区，如 2026-03-14T16:30+08:00。未知留空。");
        }
    }

    static String record(Path profile, String paperId, String form) throws IOException {
        return record(profile, paperId, form, null);
    }

    static boolean current(Path profile, String paperId, String stamp) throws IOException {
        return binding(profile, paperId, history(new SubmissionLedger(profile), paperId)).toString().equals(stamp);
    }

    // A file selected in the native dialog must have a separate, freshly confirmed receipt.
    static String record(Path profile, String paperId, String form, String approvedDigest) throws IOException {
        var ledger = new SubmissionLedger(profile);
        var history = history(ledger, paperId);
        UUID id = binding(profile, paperId, history);
        try {
            var f = parse(form);
            if (!id.toString().equals(f.get("绑定"))) return "未登记。稿件或历史已变化，请重新打开登记表。";
            Type type = Arrays.stream(Type.values()).filter(t -> label(t).equals(f.get("事件"))).findFirst().orElse(null);
            if (type == null) return "未登记。请从表头选择一项事件。";
            required(f, "期刊");
            required(f, "稿型");
            var evidence = evidence(f, "");
            if (type == Type.WITHDRAWN && (evidence == null || !evidence.confirmedByPlayer()))
                return "未登记。确认撤回须核对期刊依据，等待期间请填申请撤回。";
            boolean delivered = type == Type.PLANNED || type == Type.SUBMITTED || type == Type.RESUBMITTED;
            if (delivered && !f.get("版本").matches("[1-9][0-9]{0,8}")) return "未登记。请填写正整数稿件版本。";
            if (!delivered && (!f.get("稿号").isEmpty() || !f.get("版本").isEmpty()))
                return "未登记。仅计划、投稿和修回需要填写版本和稿号。";
            if (f.get("稿号").length() > 256) return "未登记。“稿号”请限于 256 字符内。";
            String digest = f.get("附件摘要").toLowerCase(Locale.ROOT);
            if (!f.get("附件文件").isEmpty()) {
                if (approvedDigest == null || approvedDigest.isEmpty()) return "未登记。请先核对附件文件。";
                if (!digest.isEmpty() && !digest.equals(approvedDigest)) return "未登记。附件摘要与文件不符。";
                digest = approvedDigest;
            }
            if (!digest.isEmpty()) {
                if (type != Type.SUBMITTED && type != Type.RESUBMITTED)
                    return "未登记。仅投稿和修回可填写附件摘要。";
                if (!digest.matches("[0-9a-f]{64}")) return "未登记。附件摘要请填 64 位十六进制 SHA-256。";
            }
            var at = time(f, "时间");
            var deadline = time(f, "截止");
            if (type == Type.EXTENSION && deadline == null) return "未登记。延期须填写新的“截止”时间。";
            if (deadline != null && type != Type.MINOR_REVISION && type != Type.MAJOR_REVISION && type != Type.EXTENSION)
                return "未登记。“截止”仅在小修、大修和延期时填写。";
            if (deadline != null && at != null && deadline.isBefore(at))
                return "未登记。“截止”不能早于本次事件的“时间”。";
            var event = new Event(id, type, at, delivered
                    ? new Delivery(Integer.parseInt(f.get("版本")), f.get("稿号"), digest) : null,
                    deadline, evidence, article(f, type));
            String correction = f.get("更正序号");
            if (!correction.isEmpty()) {
                if (!correction.matches("[1-9][0-9]{0,6}\\.[1-9][0-9]{0,6}"))
                    return "未登记。“更正序号”请填投稿记录中的序号，如 1.2。";
                required(f, "原因");
                String[] parts = correction.split("\\.");
                int attempt = Integer.parseInt(parts[0]) - 1;
                int index = Integer.parseInt(parts[1]) - 1;
                if (attempt >= history.size() || index >= history.get(attempt).events().size())
                    return "未登记。“更正序号”不存在，请核对投稿次数和事件序号。";
                Timeline existing = history.get(attempt);
                var target = existing.events().get(index);
                checkRegistration(existing, f);
                checkOrder(history, event, target);
                ledger.correct(existing.registration().id(), target.id(), event, f.get("原因"));
            } else {
                if (!f.get("原因").isEmpty()) return "未登记。请核对更正序号。";
                Timeline current = history.isEmpty() ? null : history.getLast();
                checkOrder(history, event, null);
                if (current == null || type == Type.PLANNED
                        || type == Type.SUBMITTED && current.status() != Type.PLANNED) {
                    if (current != null && current.occupiesSlot())
                        return "未登记。本篇仍占用原期刊名额，请先核对原投稿状态。申请撤回须等期刊确认。";
                    if (current != null && (current.status() == Type.ACCEPTED || current.status() == Type.PUBLISHED))
                        return "未登记。本篇已有录用或发表记录，请核对原决定，不能直接改投。";
                    var registration = new Registration(UUID.randomUUID(), paperId, f.get("期刊"), f.get("稿型"));
                    ledger.open(registration, event);
                } else {
                    checkRegistration(current, f);
                    if (type == Type.EXTENSION && current.deadline() != null && !deadline.isAfter(current.deadline()))
                        return "未登记。延期的“截止”须晚于原截止时间。";
                    ledger.record(current.registration().id(), event);
                }
            }
            return "已在本机登记" + label(type) + "。" + (event.confirmed() ? "已记录人工核对。" : "依据待补充或核对。");
        } catch (FormError invalid) {
            return "未登记。" + invalid.getMessage();
        } catch (IllegalArgumentException invalid) {
            return "未登记。请核对“事件”是否与前后记录相符，若是更正请同时核对“更正序号”。";
        }
    }

    private static void checkOrder(List<Timeline> history, Event event, Event replacing) {
        if (event.at() == null && event.deadline() == null) return;
        boolean later = false;
        for (var timeline : history) {
            for (var past : timeline.events()) {
                if (past == replacing) {
                    later = true;
                    continue;
                }
                if (past.at() != null) {
                    if (!later && event.deadline() != null && event.deadline().isBefore(past.at()))
                        throw new FormError("“截止”不能早于此前的投稿记录，请一并核对改投前的时间。");
                    if (event.at() == null) continue;
                    if (later && event.at().isAfter(past.at()))
                        throw new FormError("更正的“时间”不能晚于后一条有日期的记录。");
                    if (!later && event.at().isBefore(past.at()))
                        throw new FormError("“时间”不能早于前一条有日期的记录。");
                }
                if (later && event.at() != null && past.deadline() != null
                        && event.at().isAfter(past.deadline()))
                    throw new FormError("更正的“时间”不能晚于后续返修的截止时间。");
            }
        }
    }

    private static void checkRegistration(Timeline current, Map<String, String> fields) {
        if (!Normalizer.normalize(current.registration().journal(), Normalizer.Form.NFC)
                .equals(Normalizer.normalize(fields.get("期刊"), Normalizer.Form.NFC)))
            throw new FormError("“期刊”须与原投稿记录一致。");
        if (!current.registration().articleType().equals(fields.get("稿型")))
            throw new FormError("“稿型”须与原投稿记录一致。");
    }
}
