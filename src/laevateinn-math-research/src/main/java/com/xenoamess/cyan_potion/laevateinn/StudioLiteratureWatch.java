package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Round;
import com.xenoamess.cyan_potion.laevateinn.tracking.PublicLiteratureService;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchSettings;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchStatus;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchTarget;
import com.xenoamess.cyan_potion.laevateinn.window.DesktopPaths;

import java.io.IOException;
import java.net.ProxySelector;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/** Local controls for public index lookups. The game thread owns navigation and the polling clock. */
final class StudioLiteratureWatch {
    private static final DateTimeFormatter LOCAL_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm");
    private final Path profile;
    private final boolean nativeMode;
    private final LiteratureWatch watch;
    private final LiteratureWatch.Service service;
    private Instant lastPoll;

    StudioLiteratureWatch(Path profile, Path home, ProxySelector network, boolean nativeMode) {
        this(profile, home, new PublicLiteratureService(network), nativeMode);
    }

    StudioLiteratureWatch(Path profile, Path home, LiteratureWatch.Service service, boolean nativeMode) {
        this.profile = profile;
        this.nativeMode = nativeMode;
        this.watch = new LiteratureWatch(profile, home, Clock.systemDefaultZone());
        this.service = service;
    }

    private boolean desktop() {
        return nativeMode && !DesktopPaths.automated(profile);
    }

    /** No file reads here. The watch itself checks the actual cadence on a worker. */
    boolean due(Instant now) {
        if (!nativeMode || lastPoll != null && !now.isBefore(lastPoll) && now.isBefore(lastPoll.plusSeconds(60))) {
            return false;
        }
        lastPoll = now;
        return desktop();
    }

    int pending() throws IOException {
        return desktop() ? pending(watch.status()) : 0;
    }

    private static int pending(List<WatchStatus> status) {
        return status.stream().mapToInt(item -> item.pending().size()).sum();
    }

    private static boolean active(Notebook book, String id) {
        try {
            return book.run(id).map(run -> switch (run.status()) {
                case PAUSED, STOPPED, SHELVED, FAILED, POOL -> false;
                default -> true;
            }).orElse(false);
        } catch (IOException | RuntimeException unavailable) {
            // A paper outside the current collection cannot authorize a request.
            return false;
        }
    }

    Round run(Notebook book, boolean now) throws IOException, InterruptedException {
        if (!desktop()) return new Round(0, 0, 0, 0);
        var active = new ArrayList<WatchTarget>();
        for (var entry : watch.settings().activeTerms().entrySet()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (active(book, entry.getKey())) active.add(WatchTarget.active(entry.getKey(), entry.getValue()));
        }
        return watch.run(active, now, target -> desktop()
                && (target.kind() != Kind.ACTIVE || active(book, target.paperId())), service);
    }

    private boolean visible(ResearchSession s, Notebook book) {
        return desktop() && s.notebook == book && s.screen == ResearchSession.Screen.LITERATURE_WATCH;
    }

    void settings(ResearchSession s) {
        var book = s.notebook;
        if (!visible(s, book) || s.editor == null) return;
        var current = s.watchFromPaper() ? s.paper : null;
        var papers = s.papers;
        var kinds = s.kinds;
        s.async("正在本机核对已发表论文与在研记录…", () -> {
            var original = watch.settings();
            List<WatchTarget> publications;
            try {
                publications = watch.publications();
            } catch (IOException damaged) {
                // Never make revoking active lookups depend on an unrelated submission ledger.
                return () -> {
                    if (!visible(s, book)) return;
                    s.editFields("发表记录暂不可读。将否改为是，可关闭全部联网跟踪并清除授权，保留历史。",
                            "停止全部跟踪=否", input -> {
                        if (visible(s, book) && "停止全部跟踪=是".equals(input.strip())) {
                            save(s, book, List.of(), original, WatchSettings.disabled());
                        }
                    });
                };
            }
            var inProgress = new ArrayList<String>();
            for (int i = 0; i < papers.size(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                String id = papers.get(i).id();
                if (kinds.get(i) == Notebook.Kind.NOTES && active(book, id)) inProgress.add(id);
            }
            var form = new LiteratureWatchForm(original, publications, inProgress, current == null ? null : current.id());
            return () -> {
                if (!visible(s, book) || current != (s.watchFromPaper() ? s.paper : null)) return;
                s.editFields("文献跟踪  ·  确认后授权按所填范围自动联网查询公开书目，不发送稿件，不调用模型",
                        form.template(), input -> {
                    if (!visible(s, book)) return;
                    try {
                        save(s, book, publications, original, form.parse(input));
                    } catch (IllegalArgumentException invalid) {
                        s.message = invalid.getMessage();
                    }
                });
            };
        });
    }

    private void save(ResearchSession s, Notebook book, List<WatchTarget> publications,
                      WatchSettings original, WatchSettings next) {
        s.async("正在保存本机文献跟踪设置…", () -> {
            for (var entry : next.activeTerms().entrySet()) {
                if (!entry.getValue().equals(original.activeTerms().get(entry.getKey()))
                        && !active(book, entry.getKey())) {
                    return () -> s.message = "在研状态已变化，未保存。请重新打开文献跟踪设置。";
                }
            }
            try {
                if (next.scope() != WatchSettings.Scope.OFF && !publications.equals(watch.publications())) {
                    return () -> s.message = "发表记录已变化，未保存。请重新打开文献跟踪设置。";
                }
                if (!desktop() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
                watch.save(original, next);
            } catch (IOException unavailable) {
                return () -> s.message = "请重新打开设置，核对其他窗口的修改和本机档案。";
            }
            return () -> {
                if (!original.equals(next)) s.watchChanged();
                if (!visible(s, book)) return;
                s.message = "设置已保存。发表范围 " + LiteratureWatchForm.scope(next.scope())
                        + "，在研检索词 " + next.activeTerms().size() + " 条。";
            };
        });
    }

    void history(ResearchSession s) { open(s, false); }

    void check(ResearchSession s) { open(s, true); }

    private void open(ResearchSession s, boolean manual) {
        var book = s.notebook;
        if (!visible(s, book)) return;
        s.async(manual ? "正在查询已授权的公开文献索引…" : "正在读取本机跟踪报告…", () -> {
            Round round = manual ? run(book, true) : null;
            var seen = watch.status();
            String report = report(watch.settings(), seen, round);
            return () -> {
                if (!visible(s, book)) return;
                s.reportFromHere(report);
                s.reportTitle = "文献跟踪报告";
                s.message = "书目线索仍待查原文。首次成功只建立基线，未检出不能证明首创。";
                if (pending(seen) > 0) {
                    // A cancelled request or a player who left the page never consumes the reminders.
                    s.async("正在标记本次报告中的提醒…", () -> {
                        watch.acknowledge(seen);
                        return s::watchChanged;
                    });
                }
            };
        });
    }

    static String report(WatchSettings settings, List<WatchStatus> status, Round round) {
        var out = new StringBuilder();
        if (round != null) {
            if (round.attempted() == 0) out.append("本次未发出新查询。请核对授权、在研状态、已核实的 DOI 或正在进行的检查。\n");
            else out.append("本次查询 ").append(round.attempted()).append(" 次，成功 ").append(round.succeeded())
                    .append(" 次，未完成 ").append(round.failed()).append(" 次，新增 ").append(round.fresh()).append(" 条。\n");
        }
        out.append("发表范围 ").append(LiteratureWatchForm.scope(settings.scope()))
                .append("  ·  在研检索词 ").append(settings.activeTerms().size()).append(" 条")
                .append("  ·  待看 ").append(pending(status)).append(" 条\n")
                .append("首次成功建立基线。以下为本机保存的书目线索，含已暂停或取消的历史。请回查原文。\n");
        if (status.isEmpty()) return out.append("暂无跟踪记录。可先打开设置，选择已发表论文或填写在研公开检索词。").toString();
        var ordered = status.stream().sorted(Comparator.comparing((WatchStatus item) -> item.pending().isEmpty())
                .thenComparing(Comparator.comparingLong(WatchStatus::lastAttempt).reversed())).toList();
        for (var item : ordered) {
            var target = item.target();
            out.append('\n').append(target.kind() == Kind.ACTIVE ? "在研检索  " : "期刊 DOI  ")
                    .append(target.term()).append("  ·  ").append(item.source()).append('\n')
                    .append("本机论文  ").append(target.paperId()).append('\n')
                    .append("上次尝试  ").append(time(item.lastAttempt())).append("  ·  上次成功  ")
                    .append(time(item.lastSuccess())).append('\n');
            if (!item.gap().isEmpty()) out.append("缺口  ").append(item.gap()).append('\n');
            if (item.history().isEmpty() && item.lastSuccess() != 0) out.append("尚未检出书目线索。\n");
            var unread = new HashSet<>(item.pending());
            for (var finding : item.history().reversed()) {
                out.append(unread.contains(finding) ? "【新增】" : "· ").append(finding.title()).append('\n')
                        .append(finding.work()).append("  ·  ").append(finding.version()).append("  ·  ")
                        .append(finding.change()).append('\n').append(finding.url()).append('\n');
            }
        }
        return out.toString();
    }

    private static String time(long millis) {
        return millis == 0 ? "暂无" : LOCAL_TIME.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
    }
}
