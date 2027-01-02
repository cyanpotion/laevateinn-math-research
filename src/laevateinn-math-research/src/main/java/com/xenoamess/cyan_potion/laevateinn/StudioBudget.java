package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Permit;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Predicate;
import static com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog.UNLIMITED;
import static com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Shared limits for automatic research and companion reading. Each ticket represents one transport call. */
final class StudioBudget {
    private static final String DAMAGED = "研究预算无法安全读写，已停发新的自动研究和伴读请求。请核对本机档案后重启。";
    private static final String BUSY = "另一窗口正在使用本档案的研究预算。请在原窗口操作。";
    private static final String INVALID = "请保留预算字段和最后一行，填写非负整数或「不限」。";
    private static final String SHARED = "自动研究与中文伴读共用预算。伴读按段发起请求，离线重读和手动修订不计次。";
    static final String DIRECT_RECONNECT = "直连断流或可恢复的失败最多接续 5 次。每次发送遇到临时 HTTP 5xx 时可另重试 4 次。每次额外发送均单独计入本机请求预算，可能消耗订阅用量。";
    private static final String CODEX_RECONNECT = "原版 Codex 在同一轮内重连，本机预算仍只计 1 次。";
    private static final String CORRECTION_COST = """
            交付格式有误时，原角色每份最多再修正 10 次。
            每次追加请求都有独立请求号，计入本机请求预算。
            这些请求可能消耗订阅用量，不另计研究轮次。""";
    static final String DIRECT_REVIEW = "第 5 步审稿和第 6 步补审中，直连回传只读证据时每次另计 1 次请求。";
    static final String RESEARCH_COST = """
            第 4 步核验证明，第 6 步先盲核再对照引用。
            各自通过本机验收后，另发 1 次独立只读模型复核请求。
            """ + CORRECTION_COST;
    static final String REVIEW_MINIMUM = "第 5、6 步只剩 1 次请求也可先做独审。预算恢复后，核对通过的暂存结果可供主笔接续。";
    private static final String REVIEW_LIMIT = REVIEW_MINIMUM + "\n" + """
            独立核对和协调答复分别记账，其他论文可能先用完余量。
            最终复核和格式修正各按 1 次检查余量，不预留后续额度。""";
    private static final Set<Path> HELD = new HashSet<>();
    private final Path profile;
    private final Clock clock;
    private final StudioExecution execution;
    private final Set<String> active = new HashSet<>();
    private FileChannel lease;
    private volatile BudgetLog log;
    private ResearchBudget meter;
    private volatile boolean blocked;

    StudioBudget(Path profile) {
        this(profile, Clock.systemUTC());
    }

    StudioBudget(Path profile, Clock clock) {
        this(profile, clock, null);
    }

    StudioBudget(Path profile, StudioExecution execution) {
        this(profile, Clock.systemUTC(), execution);
    }

    private StudioBudget(Path profile, Clock clock, StudioExecution execution) {
        this.profile = profile.toAbsolutePath().normalize();
        this.clock = clock;
        this.execution = execution;
        refresh();
    }

    private boolean directAvailable() {
        return execution != null && execution.current();
    }

    private String transportCosts() {
        return directAvailable() ? DIRECT_RECONNECT + "\n" + DIRECT_REVIEW + "\n" + CODEX_RECONNECT : CODEX_RECONNECT;
    }

    private void refresh() {
        if (blocked || !active.isEmpty()) return;
        try {
            var disk = BudgetLog.load(profile);
            if (log != null && (disk.receipts().size() < log.receipts().size() || !log.empty() && disk.empty())) {
                blocked = true;
                return;
            }
            if (disk.equals(log)) return;
            meter = new ResearchBudget(disk.room(), disk.receipts(), clock);
            disk.papers().forEach((key, cap) -> meter.limit(Scope.paper(key), cap));
            log = disk;
        } catch (IOException | RuntimeException failure) {
            blocked = true;
        }
    }

    // Keep one writer for the entire lifetime of in-flight calls. A second desktop must not
    // restore their crash checkpoints as settled receipts and borrow those same slots.
    private void acquire() throws IOException {
        if (blocked) throw new IOException(DAMAGED);
        if (lease != null) return;
        synchronized (HELD) {
            if (!HELD.add(profile)) throw new IOException(BUSY);
        }
        try {
            if (!Files.isDirectory(profile, NOFOLLOW_LINKS)) throw new IOException();
            lease = FileChannel.open(profile.resolve(".research-budget.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
            if (lease.tryLock() == null) throw new IOException(BUSY);
            refresh();
            if (blocked) throw new IOException(DAMAGED);
        } catch (IOException | RuntimeException failure) {
            release();
            throw new IOException(BUSY.equals(failure.getMessage()) ? BUSY : DAMAGED);
        }
    }

    private void release() {
        if (!active.isEmpty()) return;
        try {
            if (lease != null) lease.close();
        } catch (IOException failure) {
            blocked = true;
        } finally {
            lease = null;
            synchronized (HELD) { HELD.remove(profile); }
        }
    }

    @FunctionalInterface
    interface ReleaseCheck {
        boolean confirm(BudgetLog current) throws IOException;
    }

    // Only for the final refusal checkpoint. Never borrow a running request's lease.
    synchronized boolean tryConfirmRelease(ReleaseCheck check) throws IOException {
        if (!active.isEmpty()) return false;
        try {
            acquire();
        } catch (IOException unavailable) {
            return false;
        }
        try {
            return check.confirm(log);
        } finally {
            release();
        }
    }

    // Callers without an explicit search flag use the independent review tool policy.
    Ticket begin(UUID registration, String paper, int step, boolean independent,
                 String model, UUID request) throws IOException {
        return begin(registration, paper, step, independent, independent, model, request);
    }

    Ticket begin(UUID registration, String paper, int step, boolean independent, boolean search,
                 String model, UUID request) throws IOException {
        return begin(registration, paper, step, independent, search, model, request, null);
    }

    /** Check the actual reviewer reservation, including a stream reconnected before its first result. */
    boolean reviewPaid(UUID owner, String paper, String model, UUID request) {
        return reviewPaid(owner, paper, 5, model, request);
    }

    synchronized boolean reviewPaid(UUID owner, String paper, int step, String model, UUID request) {
        if (step != 5 && step != 6) return false;
        refresh();
        if (blocked) return false;
        UUID expected = request;
        boolean started = false;
        for (var row : log.receipts()) {
            if (!started ? !row.request().requestId().equals(expected.toString())
                    : !expected.equals(row.reconnectOf())) continue;
            var current = UUID.fromString(row.request().requestId());
            if (!started && row.reconnectOf() != null
                    || !row.request().equals(BudgetLog.request(owner, paper, step, true, model, current))
                    || active.contains(row.request().requestId())) return false;
            if (row.usage().outcome() == Outcome.COMPLETED) return true;
            expected = current;
            started = true;
        }
        return false;
    }

    private synchronized Ticket begin(UUID registration, String paper, int step, boolean independent, boolean search,
                                      String model, UUID request, Permit reconnectOf) throws IOException {
        acquire();
        try {
            var entry = BudgetLog.request(registration, paper, step, independent, model, request);
            if (active.contains(entry.requestId()) || log.receipts().stream()
                    .anyMatch(r -> entry.requestId().equals(r.request().requestId()))) {
                throw new IOException("同一请求已有预算记录，未重复派发。");
            }
            // Reserve only this send. A later writer, tool continuation or reconnect needs its own ticket.
            meter.bind(paper, entry.owner());
            Permit permit = meter.begin(entry, reconnectOf);
            try {
                checkpoint();
            } catch (IOException | RuntimeException failure) {
                permit.close();
                blocked = true;
                throw new IOException(DAMAGED);
            }
            active.add(entry.requestId());
            return new Ticket(permit, entry, search);
        } catch (Denied denied) {
            String scope = Scope.ROOM.equals(denied.scope()) ? "全室" : "本篇";
            String reason = switch (denied.reason()) {
                case CONCURRENCY -> "同时请求";
                case TIME -> "活跃时长";
                case REQUESTS -> "累计请求";
                default -> "请求";
            };
            throw new IOException(scope + reason + "已达上限，请核对研究预算后再继续。");
        } catch (IllegalStateException | IllegalArgumentException failure) {
            throw new IOException("请先核对请求信息或等待本篇已发请求结束。");
        } finally {
            release();
        }
    }

    private void checkpoint() throws IOException {
        var next = new BudgetLog(log.revision(), log.room(), log.papers(), meter.checkpoint());
        next.replace(profile, log);
        log = next;
    }

    final class Ticket implements AutoCloseable {
        private final Permit permit;
        private final Request entry;
        private final boolean search;
        private boolean bound, finished;
        private ResearchTools grant;

        private Ticket(Permit permit, Request entry, boolean search) {
            this.permit = permit;
            this.entry = entry;
            this.search = search;
        }

        Duration remaining() { return permit.remaining(); }

        // Even a message-only request is bound once. A second wrapper cannot convert
        // a blind citation check into a supplementary review while the POST is open.
        void bindTools(ResearchTools tools) {
            synchronized (StudioBudget.this) {
                if (bound || finished) throw new IllegalStateException("该预算票已绑定或结算。");
                bound = true;
                grant = tools;
            }
        }

        boolean permitsTools() {
            if (grant == null || !grant.readOnlyReview()) return "coordinator".equals(entry.role());
            return "independent".equals(entry.role()) && search
                    && (entry.step() == 6 || entry.step() == 5 && !grant.citationReview())
                    && grant.reviewActive();
        }

        // A tool can take time. Check capacity before invoking it, then atomically admit the
        // continuation against the latest policy when its output is actually ready to send.
        void checkContinuation() throws IOException {
            if (!permitsTools()) throw new IOException("本轮未获准调用研究工具。");
            synchronized (StudioBudget.this) {
                refresh();
                if (blocked) throw new IOException(DAMAGED);
                if (!meter.available(Scope.ROOM) || !meter.available(Scope.paper(entry.paper())))
                    throw new IOException("研究预算已达上限。");
            }
        }

        Ticket continuation(UUID next) throws IOException {
            if (!permitsTools()) throw new IOException("本轮未获准调用研究工具。");
            return nextPost(next, null);
        }

        Ticket reconnect(UUID next) throws IOException {
            return nextPost(next, permit);
        }

        private Ticket nextPost(UUID next, Permit reconnectOf) throws IOException {
            var ticket = begin(entry.owner().registration(), entry.paper(), entry.step(),
                    "independent".equals(entry.role()), search, entry.model(), next, reconnectOf);
            ticket.bindTools(grant);
            return ticket;
        }

        void finish(Outcome outcome) { finish(new Usage(outcome, -1, -1)); }

        void finish(Usage usage) {
            synchronized (StudioBudget.this) {
                if (finished) return;
                boolean interrupted = Thread.interrupted();
                try {
                    permit.finish(usage);
                    if (!blocked) checkpoint();
                } catch (IOException | RuntimeException failure) {
                    // The durable pre-send entry remains unresolved. Never replay on an I/O failure.
                    blocked = true;
                } finally {
                    finished = true;
                    active.remove(entry.requestId());
                    release();
                    if (interrupted) Thread.currentThread().interrupt();
                }
            }
        }

        @Override public void close() { finish(Outcome.UNKNOWN); }
    }

    private Limits paperLimit(String paper) {
        return log.papers().getOrDefault(paper, UNLIMITED);
    }

    private static String value(long number) {
        return number == Integer.MAX_VALUE ? "不限" : String.valueOf(number);
    }

    private static String fields(String label, Limits cap) {
        return label + "同时请求=" + value(cap.concurrent()) + "\n"
                + label + "累计请求=" + value(cap.requests()) + "\n"
                + label + "活跃分钟=" + value(cap.time().toMinutes()) + "\n";
    }

    private String stamp(String paper) {
        return "# 设置版本 " + log.revision() + (paper == null ? " 全室" : " 本篇 " + paper);
    }

    synchronized String template(String paper) {
        refresh();
        if (blocked) return DAMAGED;
        String scope = paper == null ? "从书架打开论文后，可在这里设置本篇额度。"
                : "本篇按论文编号累计，各版本共用额度。全室和本篇限额同时生效。";
        return """
                # %s
                # %s
                # 填 0 到 999999999 的整数。0 暂停新请求，调高上限或填「不限」可恢复。
                # 修改额度或重启保留已用量。活跃时间按请求起止计算，并行重叠部分只计一次。
                # 订阅余额请在账号页面核对。
                # %s
                """.formatted(SHARED, scope,
                        (transportCosts() + "\n" + RESEARCH_COST + "\n" + REVIEW_LIMIT).replace("\n", "\n# "))
                + fields("全室", log.room())
                + (paper == null ? "" : fields("本篇", paperLimit(paper)))
                + stamp(paper);
    }

    private static int parse(String line, String name) throws IOException {
        if (!line.startsWith(name + "=")) throw new IOException(INVALID);
        String value = line.substring(name.length() + 1).strip();
        if (value.equals("不限")) return Integer.MAX_VALUE;
        if (!value.matches("[0-9０-９]{1,9}")) throw new IOException(INVALID);
        return Integer.parseInt(value);
    }

    private static Limits parse(String[] lines, int offset, String label) throws IOException {
        return new Limits(parse(lines[offset], label + "同时请求"), parse(lines[offset + 1], label + "累计请求"),
                Duration.ofMinutes(parse(lines[offset + 2], label + "活跃分钟")));
    }

    synchronized void save(String paper, String form) throws IOException {
        if (form == null || form.length() > 4096) throw new IOException(INVALID);
        acquire();
        try {
            String[] lines = form.strip().lines().map(String::strip).toArray(String[]::new);
            if (lines.length == 0 || !stamp(paper).equals(lines[lines.length - 1])) {
                throw new IOException("预算设置或当前论文已变化，请重新打开。");
            }
            lines = java.util.Arrays.stream(lines).filter(line -> !line.startsWith("#")).toArray(String[]::new);
            if (lines.length != (paper == null ? 3 : 6)) throw new IOException(INVALID);
            var room = parse(lines, 0, "全室");
            var papers = new HashMap<>(log.papers());
            if (paper != null) {
                var limit = parse(lines, 3, "本篇");
                if (limit.equals(UNLIMITED)) papers.remove(paper);
                else papers.put(BudgetLog.paperId(paper), limit);
            }
            var next = new BudgetLog(UUID.randomUUID(), room, papers, meter.checkpoint());
            try {
                next.replace(profile, log);
            } catch (IOException | RuntimeException failure) {
                blocked = true;
                throw new IOException(DAMAGED);
            }
            log = next;
            meter.limit(Scope.ROOM, room);
            if (paper != null) meter.limit(Scope.paper(paper), paperLimit(paper));
        } finally {
            release();
        }
    }

    private static String line(String paper, Summary s, BudgetLog policy) {
        String label = paper == null ? "全室" : "本篇";
        Limits limits = paper == null ? policy.room() : policy.papers().getOrDefault(paper, UNLIMITED);
        return label + "同时 " + s.concurrent() + "/" + value(limits.concurrent())
                + " · 累计 " + s.requests() + "/" + value(limits.requests())
                + " 次 · 活跃 " + s.activeTime().toSeconds() + " 秒（上限 "
                + (limits.time().equals(UNLIMITED.time()) ? "不限" : limits.time().toMinutes() + " 分钟") + "）";
    }

    // Read other windows' changes once per authorization preview, including a batch of papers.
    synchronized Function<String, String> summaries() {
        refresh();
        if (blocked) return paper -> DAMAGED;
        var policy = log;
        var usage = meter;
        return paper -> line(paper, usage.summary(paper == null ? Scope.ROOM : Scope.paper(paper)), policy);
    }

    synchronized String summary(String paper) {
        return summaries().apply(paper);
    }

    record QueueBudget(boolean roomAvailable, Predicate<String> paperAvailable) { }

    // Refresh once per queue scan. A positive preview never replaces a ticket at dispatch.
    synchronized QueueBudget queueBudget() throws IOException {
        refresh();
        if (blocked) throw new IOException(DAMAGED);
        var usage = meter;
        return new QueueBudget(usage.available(Scope.ROOM), id -> usage.available(Scope.paper(id)));
    }

    // A local snapshot for the decision dialog. The current policy may differ from the one at dispatch.
    synchronized String decisionSummary(String paper) {
        var usage = summaries();
        if (blocked) return DAMAGED;
        return "打开窗口时的本机请求预算（已用/上限），暂停时的用量可能不同。\n"
                + usage.apply(paper) + "\n" + usage.apply(null);
    }

    // Elapsed time shown to the player is a snapshot. Compare the actual request
    // counts, policy and time ceiling instead of comparing a ticking display.
    record Allowance(int concurrent, int requests, Limits limits, boolean timeExhausted) {
        boolean available() {
            return !timeExhausted && concurrent < limits.concurrent() && requests < limits.requests();
        }

        static Allowance at(Summary usage, Limits limits) {
            return new Allowance(usage.concurrent(), usage.requests(), limits,
                    usage.activeTime().compareTo(limits.time()) >= 0);
        }
    }

    record Preview(UUID revision, Allowance room, Allowance paper, String roomLine, String paperLine, boolean directAvailable) {
        boolean matches(Preview current) {
            return revision.equals(current.revision) && room.equals(current.room) && paper.equals(current.paper)
                    && directAvailable == current.directAvailable;
        }

        // Single-paper approval and account handoff must only describe steps still in scope.
        Preview forResearch(int firstStep, StudioExecution.Mode mode) {
            String costs = firstStep <= 4 ? RESEARCH_COST : firstStep == 7 ? CORRECTION_COST : """
                    修稿后按需回到第 4 步核验证明。第 6 步先盲核再对照引用。
                    各自通过本机验收后，另发 1 次独立只读模型复核请求。
                    """ + CORRECTION_COST;
            if (directAvailable && mode == StudioExecution.Mode.DIRECT && firstStep <= 6) costs += "\n" + DIRECT_REVIEW;
            return new Preview(revision, room, paper, roomLine, paperLine + "\n" + costs, directAvailable);
        }
    }

    synchronized Preview preview(String paper) throws IOException {
        refresh();
        if (blocked) throw new IOException(DAMAGED);
        var all = meter.summary(Scope.ROOM);
        var one = meter.summary(Scope.paper(paper));
        return new Preview(log.revision(), Allowance.at(all, log.room()), Allowance.at(one, paperLimit(paper)),
                line(null, all, log), line(paper, one, log), directAvailable());
    }

    private static String tokens(long known, int missing, int ended) {
        String total = known < 0 ? "总量未知" : String.valueOf(known);
        if (missing == 0) return total;
        String unknown = missing + " 次未知";
        if (missing == ended) return unknown;
        return (known < 0 ? total : "已报 " + total) + "，" + unknown;
    }

    private static final Function<UUID, String> UNAVAILABLE = ignored -> "本机记录无法核对，用量未知";
    private static final Function<UUID, String> LOADING = ignored -> "正在汇总本机记录…";
    private record Registrations(WeakReference<BudgetLog> source, CompletableFuture<Function<UUID, String>> rows) { }
    private Registrations registrations;
    private Function<UUID, String> pendingRows = LOADING;

    // The usage page polls on the game thread. Never wait there for a writer or rescan an unchanged
    // checkpoint. A ticket's opening and settlement both replace the immutable log, even within one policy revision.
    Function<UUID, String> registrationUsage() {
        if (blocked) return UNAVAILABLE;
        if (registrations != null && !registrations.rows().isDone()) return pendingRows;
        var current = log;
        if (registrations == null || !registrations.source().refersTo(current)) {
            // During parallel research a new checkpoint may exist at every poll. Keep the last
            // complete sample labelled as such while the next one is being computed.
            if (registrations != null) {
                var previous = registrations.rows().getNow(LOADING);
                if (previous != LOADING && previous != UNAVAILABLE)
                    pendingRows = id -> "正在汇总，上次记录  ·  " + previous.apply(id);
            }
            var rows = CompletableFuture.supplyAsync(() -> registrationRows(current), Thread::startVirtualThread)
                    .exceptionally(failure -> UNAVAILABLE);
            registrations = new Registrations(new WeakReference<>(current), rows);
        }
        return registrations.rows().getNow(pendingRows);
    }

    private Function<UUID, String> registrationRows(BudgetLog current) {
        ResearchBudget ledger;
        synchronized (this) {
            if (blocked) return UNAVAILABLE;
            if (log != current) return LOADING;
            ledger = meter;
        }
        var rows = new HashMap<UUID, String>();
        for (var receipt : current.receipts()) {
            var owner = receipt.request().owner().registration();
            rows.computeIfAbsent(owner, id -> registrationRow(ledger.summary(Scope.registration(id))));
        }
        if (blocked) return UNAVAILABLE;
        if (log != current) return LOADING;
        return id -> rows.getOrDefault(id, "本机暂无请求记录");
    }

    private static String registrationRow(Summary s) {
        int ended = s.requests() - s.concurrent();
        String active = s.concurrent() == 0 ? "" : "，进行中 " + s.concurrent() + " 次";
        String requests = "本机已结束 " + ended + " 次" + active;
        if (ended == 0) return requests;
        return requests + "  ·  输入 token  " + tokens(s.inputTokens(), s.missingInputs(), ended)
                + "  ·  输出 token  " + tokens(s.outputTokens(), s.missingOutputs(), ended);
    }

    private void append(StringBuilder out, String paper) {
        var s = meter.summary(paper == null ? Scope.ROOM : Scope.paper(paper));
        out.append(line(paper, s, log)).append("\n失败或拒绝 ").append(s.failed()).append(" 次，结果未知 ")
                .append(s.unresolved()).append(" 次。\n");
        int ended = s.requests() - s.concurrent();
        if (ended > 0) {
            out.append("已结束请求的 token 用量中，输入 ").append(tokens(s.inputTokens(), s.missingInputs(), ended))
                    .append("，输出 ").append(tokens(s.outputTokens(), s.missingOutputs(), ended)).append("。\n");
        }
    }

    synchronized String report(String paper) {
        refresh();
        if (blocked) return DAMAGED;
        var out = new StringBuilder(reportText("研究预算 · 本机累计记录\n"));
        append(out, null);
        if (paper != null) append(out, paper);
        out.append(RESEARCH_COST).append('\n').append(SHARED).append('\n').append(transportCosts()).append('\n').append("""
                全室和本篇限额同时生效。失败、未受理和结果未知的请求也占额度。
                活跃时间只合并本机测得的请求区间。中断后只计到最后保存时刻。
                不含抽题、手动讨论、编译和本地证明。不能从请求次数推算订阅余额。
                达到上限只暂停新请求。调整预算后可重新预览伴读，或回研究记录处理阻碍并重新委托。
                """).append(REVIEW_LIMIT).append('\n');
        out.append(paper == null ? reportText("全室") : reportText("本篇")).append(reportText("最近 20 次请求 · 按开始顺序编号，起止时间为 UTC\n"));
        var rows = meter.checkpoint().stream().filter(row -> paper == null || paper.equals(row.request().paper()))
                .sorted(java.util.Comparator.comparing(Receipt::started)).toList();
        int first = Math.max(0, rows.size() - 20);
        var numbers = new HashMap<String, Integer>();
        for (var row : rows.subList(first, rows.size())) {
            if (row.reconnectOf() != null) numbers.put(row.reconnectOf().toString(), null);
        }
        if (!numbers.isEmpty()) {
            for (int i = 0; i < rows.size(); i++) numbers.replace(rows.get(i).request().requestId(), i + 1);
        }
        // A reconnect always follows its predecessor, even with equal timestamps. An eligible
        // stream stop alone cannot prove a new request passed the grant and budget checks.
        var reconnects = new HashMap<String, Integer>();
        for (int i = rows.size() - 1; i >= first; i--) {
            var receipt = rows.get(i);
            var r = receipt.request();
            boolean running = active.contains(r.requestId());
            String status = running ? reportText("运行中") : switch (receipt.usage().outcome()) {
                case COMPLETED -> reportText("收到回复");
                case REJECTED -> reportText("未受理");
                case FAILED -> reportText("失败");
                case UNKNOWN -> reportText("结果未知");
            };
            out.append(reportText("第 ")).append(i + 1).append(reportText(" 笔 · "));
            if (receipt.reconnectOf() != null) {
                reconnects.put(receipt.reconnectOf().toString(), i + 1);
                out.append(reportText("第 ")).append(numbers.get(receipt.reconnectOf().toString())).append(reportText(" 笔的重连 · "));
            }
            if (r.step() == 0) out.append(reportText("中文伴读 · "));
            else out.append(reportText("第 ")).append(r.step()).append(reportText(" 步 · "))
                    .append("independent".equals(r.role()) ? reportText("独立核对") : reportText("主会话")).append(" · ");
            out.append("unknown".equals(r.model()) ? reportText("模型未知") : r.model()).append(" · ").append(status)
                    .append("\n").append(receipt.started().truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
                    .append(!running && receipt.usage().outcome() == Outcome.UNKNOWN ? reportText(" 记录至 ") : reportText(" 至 "))
                    .append(running ? reportText("现在") : receipt.ended().truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
                    .append("\n");
            var outcome = receipt.usage().outcome();
            if (!running && r.step() > 0 && outcome != Outcome.COMPLETED) {
                appendStreamStop(out, r.requestId(), reconnects.get(r.requestId()), outcome == Outcome.REJECTED);
            }
        }
        return out.toString();
    }

    private void appendStreamStop(StringBuilder out, String request, Integer reconnect, boolean rejected) {
        try {
            var stop = BudgetLog.responseStop(profile, UUID.fromString(request)).orElse(null);
            if (stop == null || rejected && !stop.cause().rejectedRequest()) return;
            String cause = switch (stop.cause()) {
                case HTTP_400 -> reportText("HTTP 400，请求无效，请核对模型和输入");
                case HTTP_401 -> reportText("HTTP 401，认证未通过，请核对登录状态");
                case HTTP_402 -> reportText("HTTP 402，请核对当前账号的付费方案");
                case HTTP_403 -> reportText("HTTP 403，无权访问，请核对权限和网络");
                case HTTP_404 -> reportText("HTTP 404，未找到请求的资源");
                case HTTP_405 -> reportText("HTTP 405，请求方法不受支持");
                case HTTP_413 -> reportText("HTTP 413，请求内容过大");
                case HTTP_415 -> reportText("HTTP 415，请求内容类型不受支持");
                case HTTP_422 -> reportText("HTTP 422，服务无法处理本次输入");
                case PROTOCOL_INVALID -> reportText("回复格式异常，未能核实本次结果");
                case HTTP_UNEXPECTED -> reportText("收到异常 HTTP 状态，未能核实本次结果");
                case TLS_INTERRUPTED -> reportText("建立 TLS 连接时对端中断");
                case TLS_FAILED -> reportText("TLS 连接失败，请检查网络与代理");
                case NETWORK_INTERRUPTED -> reportText("等待响应或读取回复时连接中断");
                case SERVICE_UNAVAILABLE -> reportText("服务暂时不可用（HTTP 5xx）");
                case STREAM_TEMPORARY -> reportText("回复流报告临时服务异常");
                case STREAM_UNKNOWN_ERROR -> reportText("回复流报告未识别的错误");
                case ERROR_EVENT -> reportText("收到单独的错误通知，缺少可接续的失败回执");
                case INVALID_FAILURE -> reportText("失败回执缺少错误对象或字段类型不符");
                case LIMIT_REPORTED -> reportText("服务报告额度或频率限制");
                case POLICY_REJECTED -> reportText("服务拒绝了这次请求");
                case REQUEST_REJECTED -> reportText("请检查请求参数、账号授权和可用模型");
                case BUSY -> reportText("服务暂时没有可用容量");
                case RETRIES_EXHAUSTED -> reportText("本轮自动接续后服务仍返回失败");
                case SEARCH_UNVERIFIED -> reportText("未确认检索完成");
                case MISSING_COMPLETION -> reportText("未收到成功完成事件");
                case TRUNCATED_EVENT -> reportText("回复流在事件中途结束");
                case TRAILING_EVENT -> reportText("结束标记后仍有残缺事件");
            };
            out.append(rejected ? reportText("直连未受理 · ") : reportText("直连中断 · ")).append(cause)
                    .append(stop.reconnectAllowed() ? reportText(" · 当时允许自动接续") : reportText(" · 当时不允许自动接续"))
                    .append(reconnect == null ? reportText(" · 未见重连记录") : reportText(" · 重连见第 ") + reconnect + reportText(" 笔"))
                    .append('\n');
        } catch (IOException | RuntimeException unavailable) {
            // A missing or invalid diagnostic must never hide the ledger or disclose local data.
        }
    }
}
