package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.sun.management.OperatingSystemMXBean;
import java.awt.Color;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** A local snapshot. JVM figures describe this process only, never a paper or a Codex child. */
final class StudioResources {
    private static final Color INK = new Color(0x143e37);
    private static final Color GOLD = new Color(0x975f1c);
    private static final Color MUTED = new Color(0x52665c);
    private static final Color RULE = new Color(0xd0bd95);
    private static final String PAUSED = "ChatGPT  ·  收到用量限制，已暂停";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);

    private StudioResources() { }

    record Vitals(double load, long usedBytes, long uptimeMillis) {
        private static final long FAILED = Long.MIN_VALUE;

        static Vitals sample() {
            // getProcessCpuLoad can stall the Windows render thread for several seconds.
            return sample(() -> ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean process
                            ? process.getProcessCpuTime() : -1,
                    () -> ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),
                    () -> ManagementFactory.getRuntimeMXBean().getUptime(), Runtime.getRuntime().availableProcessors());
        }

        static Vitals sample(LongSupplier cpuTime, LongSupplier usedHeap, LongSupplier uptime, int processors) {
            long nanos = read(cpuTime);
            long millis = read(uptime);
            double load = nanos == FAILED || millis == FAILED ? FAILED : averageLoad(nanos, millis, processors);
            return new Vitals(load, read(usedHeap), millis);
        }

        // One unavailable metric should not hide the rest of the panel or a pending player decision.
        private static long read(LongSupplier metric) {
            try {
                return metric.getAsLong();
            } catch (UnsupportedOperationException unsupported) {
                return -1;
            } catch (RuntimeException failure) {
                return FAILED;
            }
        }

        static double averageLoad(long cpuNanos, long uptimeMillis, int processors) {
            if (cpuNanos < 0 || uptimeMillis <= 0 || processors <= 0) return -1;
            return cpuNanos / (1_000_000.0 * uptimeMillis * processors);
        }

        String cpu() {
            if (load == FAILED) return "读取失败";
            return load >= 0 && load <= 1 ? String.format(Locale.ROOT, "%.1f%%", load * 100) : "未知";
        }

        String heap() {
            if (usedBytes == FAILED) return "读取失败";
            return usedBytes < 0 ? "未知" : String.format(Locale.ROOT, "%.1f MiB", usedBytes / 1048576.0);
        }

        static String systemMemory() {
            return memory(read(() -> ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean os
                            ? os.getFreeMemorySize() : -1),
                    read(() -> ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean os
                            ? os.getTotalMemorySize() : -1));
        }

        static String memory(long free, long total) {
            if (free == FAILED || total == FAILED) return "读取失败";
            if (free < 0 || total <= 0 || free > total) return "未知";
            return String.format(Locale.ROOT, "%.1f MiB / %.1f MiB", free / 1048576.0, total / 1048576.0);
        }

        String uptime() {
            if (uptimeMillis == FAILED) return "读取失败";
            if (uptimeMillis < 0) return "未知";
            var d = Duration.ofMillis(uptimeMillis);
            return String.format(Locale.ROOT, "%02d:%02d:%02d", d.toHours(), d.toMinutesPart(), d.toSecondsPart());
        }
    }

    static String subscription(boolean signedIn, boolean authorized, boolean limited) {
        if (limited) return PAUSED;
        return "ChatGPT  ·  " + (authorized ? "服务未返回用量" : signedIn ? "已登录，未授权" : "未登录");
    }

    static String subscription(Profile profile, Instant now) {
        return subscription(profile, now, ignored -> "");
    }

    private static String subscription(Profile profile, Instant now, Function<UUID, String> refreshStatus) {
        if (profile.usageLimited()) return PAUSED;
        if (profile.availableForNewTask()) {
            var reading = profile.windows().flatMap(w -> w.summary(now));
            if (reading.isPresent()) return reading.get() + " · 仅供参考";
            String status = refreshStatus.apply(profile.id());
            if (!status.isBlank()) {
                return profile.windows().isEmpty() ? "ChatGPT  ·  " + status
                        : status + " · " + StudioAccounts.state(profile, now);
            }
        }
        return "ChatGPT  ·  " + StudioAccounts.state(profile, now);
    }

    static String subscription(List<Profile> profiles, Instant now, Function<UUID, String> refreshStatus) {
        int preferred = StudioAccounts.chatPosition(profiles);
        if (preferred > 0) {
            String prefix = profiles.size() > 1 ? "首选第 " + preferred + " 位 · " : "";
            return prefix + subscription(profiles.get(preferred - 1), now, refreshStatus);
        }
        var signedIn = profiles.stream().filter(p -> p.identity().isPresent()).toList();
        if (signedIn.isEmpty()) return subscription(false, false, false);
        if (signedIn.stream().noneMatch(Profile::enabled)) return "ChatGPT  ·  已登录账号均已禁用";
        return subscription(true, false, signedIn.stream().anyMatch(p -> p.enabled() && p.usageLimited()));
    }

    static int usageSize(StudioCanvas c, String usage) {
        int size = 18;
        while (size > 14 && c.width(usage, size) > 471) size--;
        return size;
    }

    static String runtime(boolean present) {
        String version = CodexAppServer.REQUIRED_VERSION;
        // A regular file in the expected location is not proof of its version or integrity.
        if (present) return "需 Codex " + version + "。已找到文件，点「检查 Codex」。主笔以当前用户权限运行联网 Shell";
        return "缺少 Codex " + version + "。发行包见 README.txt，源码版见 docs/getting-started.md";
    }

    static String queue(int delegated, int running) {
        // A worker can start between the two reads. Keep this sample consistent with its delegation count.
        int executing = Math.min(delegated, running);
        return "委托 " + delegated + " 篇    ·    执行 " + executing + " 篇    ·    排队 " + (delegated - executing) + " 篇";
    }

    static String limits(StudioSchedule schedule) {
        String parallel = schedule.parallel() > 0 ? "并行上限 " + schedule.parallelText() + " 篇" : "并行篇数不限";
        String attempts = schedule.attempts() > 0 ? "默认 " + schedule.attemptsText() + " 轮" : "轮次不限";
        return parallel + "    ·    新论文每步每组" + attempts;
    }

    static void paint(StudioCanvas c, ResearchSession s) {
        var sample = Vitals.sample();
        c.title("研究状态", 80, 160, 36, INK);
        c.text("本机采样    " + TIME.format(LocalTime.now()), 273, 155, 18, MUTED);
        if (s.drawing()) c.disabledButton("研究调度", 514, 122, 147, 46);
        else if (s.progress.isEmpty()) c.button("schedule", "研究调度", 514, 122, 147, 46, false, true);
        c.button("resource_refresh", "刷新本机读数", 682, 122, 147, 46, true, false);

        c.g.setColor(new Color(0xeee3cb));
        c.g.fillRoundRect(80, 193, 749, 90, 16, 16);
        c.g.setColor(RULE);
        c.g.drawLine(315, 208, 315, 268);
        c.g.drawLine(572, 208, 572, 268);
        metric(c, 107, "进程平均 CPU", sample.cpu());
        metric(c, 346, "已用堆内存", sample.heap());
        metric(c, 605, "JVM 运行时长", sample.uptime());
        c.text("CPU 为游戏启动至今占可用逻辑核的平均比例，未计入外部进程。", 83, 305, 17, MUTED);
        c.lines("系统内存（空闲 / 总量）    " + Vitals.systemMemory(), 83, 331, 740, 17, 1, MUTED);

        var ai = s.advisor;
        var profiles = ai.profiles();
        String usage = profiles.isEmpty() ? subscription(ai.signedIn(), ai.planEnabled(), ai.usageLimited())
                : subscription(profiles, Instant.now(), s.accounts.refresh::status);
        c.title("研究室任务", 81, 367, 24, INK);
        c.lines(usage, 224, 365, 477, usageSize(c, usage), 1, PAUSED.equals(usage) ? GOLD : MUTED);
        if (profiles.stream().anyMatch(p -> p.identity().isPresent())) {
            c.button("account_limits", "用量详情", 706, 340, 123, 36, false, true);
        }
        c.lines(runtime(s.codex.installed()), 83, 397, 740, 17, 1, MUTED);
        row(c, 430, "模型偏好", ai.model() + "    ·    推理强度 " + ai.effort());
        row(c, 464, s.canSteer() ? "可插话" : "当前操作", !s.progress.isBlank() ? s.progress
                : s.drawing() ? "正在后台抽卡，结束后可调整研究调度。" : "暂无前台操作");
        row(c, 498, "自动研究", queue(s.delegatedPapers(), s.runningPapers()));
        row(c, 532, "调度设置", limits(s.schedule));

        c.g.setColor(RULE);
        c.g.drawLine(80, 550, 829, 550);
        c.title("研究桌上的论文", 81, 592, 24, INK);
        boolean hasRecord = StudioResearch.hasRecord(s);
        if (s.progress.isEmpty()) {
            c.button("budget_settings", "研究预算", hasRecord ? 348 : 514, 560, 147, 43, false, true);
            c.button("budget_history", "用量记录", hasRecord ? 514 : 682, 560, 147, 43, false, true);
        }
        if (s.paper == null) {
            c.text("尚未打开论文。可以从书架打开已有稿件，或从思维池开题。", 83, 634, 20, MUTED);
            return;
        }
        if (!hasRecord) {
            c.text(s.kind == Notebook.Kind.IMPORTED ? "只读导入，未建立研究任务。" : "暂无可核对的研究进度。",
                    83, 634, 19, MUTED);
            return;
        }
        c.button("research_record", "研究记录", 682, 560, 147, 43, false, false);
        boolean live = s.automating() && !StudioResearch.currentActivity(s.run, s.automationLine()).isEmpty();
        row(c, 630, "当前阶段", "第 " + s.run.step() + " 步    ·    " + status(s.run, live));
        row(c, 662, "研究轮次", attempts(s.run));
        if (s.run.pending() != null) row(c, 694, "预留名额", reservation(s.run, live));
    }

    private static void metric(StudioCanvas c, int x, String label, String value) {
        c.text(label, x, 224, 18, GOLD);
        c.text(value, x, 262, 26, INK);
    }

    private static void row(StudioCanvas c, int y, String label, String value) {
        c.text(label, 83, y, 18, GOLD);
        c.lines(value, 201, y, 613, 19, 1, INK);
    }

    static String attempts(ResearchRun run) {
        return "第 " + run.group() + " 组    ·    已计 " + StudioResearch.roundUsage(run, " / ", " 轮")
                + "    ·    累计 " + run.total() + " 轮";
    }

    static String reservation(ResearchRun run, boolean live) {
        // Pausing dispatch does not settle a request that was already sent.
        if (run.pending() == null) return "";
        String action = run.phase() == ResearchRun.Status.UNKNOWN ? "受理情况待核对，请勿重复发送"
                : requestStatus(run, live);
        return "本组第 " + run.pending().number() + " 轮尚未计入    ·    " + action;
    }

    private static String requestStatus(ResearchRun run, boolean live) {
        return live && run.phase() == ResearchRun.Status.PENDING ? "等待回复" : "原请求待核对";
    }

    private static String blockedStatus(ResearchRun run) {
        if (StudioReview.budgetPause(run)) return "本机预算暂停";
        int index = StudioReview.lastResult(run);
        if (index < 0) return "遇到阻碍";
        return switch (run.history().get(index).action()) {
            case INTERRUPT -> "本轮中断";
            case REJECT -> "本轮未受理";
            default -> "遇到阻碍";
        };
    }

    static String status(ResearchRun run, boolean live) {
        return switch (run.status()) {
            case READY -> "就绪";
            case PENDING, UNKNOWN -> requestStatus(run, live);
            case BLOCKED -> blockedStatus(run);
            case PAUSED -> "已暂停";
            case STOPPED -> "已停止";
            case LIMIT -> "本组已达上限，等待决定";
            case COLLISION -> "发现撞题，等待决定";
            case SHELVED -> "已上架";
            case POOL -> "已收入思维池";
            case FAILED -> "已终止";
        };
    }
}
