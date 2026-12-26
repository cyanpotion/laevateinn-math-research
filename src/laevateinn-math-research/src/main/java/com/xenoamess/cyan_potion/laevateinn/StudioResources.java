package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.sun.management.OperatingSystemMXBean;
import java.awt.Color;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** A local snapshot. JVM figures describe this process only, never a paper or a Codex child. */
final class StudioResources {
    private static final Color INK = new Color(0x143e37);
    private static final Color GOLD = new Color(0x975f1c);
    private static final Color MUTED = new Color(0x52665c);
    private static final Color RULE = new Color(0xd0bd95);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);

    private StudioResources() { }

    record Vitals(double load, long usedBytes, long uptimeMillis) {
        static Vitals sample() {
            var os = ManagementFactory.getOperatingSystemMXBean();
            // getProcessCpuLoad can stall the Windows render thread for several seconds.
            long cpuNanos = os instanceof OperatingSystemMXBean process ? process.getProcessCpuTime() : -1;
            long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
            return new Vitals(averageLoad(cpuNanos, uptime, os.getAvailableProcessors()),
                    ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(), uptime);
        }

        static double averageLoad(long cpuNanos, long uptimeMillis, int processors) {
            if (cpuNanos < 0 || uptimeMillis <= 0 || processors <= 0) return -1;
            return cpuNanos / (1_000_000.0 * uptimeMillis * processors);
        }

        String cpu() {
            return load >= 0 && load <= 1 ? String.format(Locale.ROOT, "%.1f%%", load * 100) : "未知";
        }

        String heap() {
            return usedBytes < 0 ? "未知" : String.format(Locale.ROOT, "%.1f MiB", usedBytes / 1048576.0);
        }

        String uptime() {
            if (uptimeMillis < 0) return "未知";
            var d = Duration.ofMillis(uptimeMillis);
            return String.format(Locale.ROOT, "%02d:%02d:%02d", d.toHours(), d.toMinutesPart(), d.toSecondsPart());
        }
    }

    static void paint(StudioCanvas c, ResearchSession s) {
        var sample = Vitals.sample();
        c.title("研究状态", 80, 160, 36, INK);
        c.text("本机采样    " + TIME.format(LocalTime.now()), 444, 155, 18, MUTED);
        c.button("resource_refresh", "刷新", 682, 122, 147, 46, true, false);

        c.g.setColor(new Color(0xeee3cb));
        c.g.fillRoundRect(80, 193, 749, 111, 16, 16);
        c.g.setColor(RULE);
        c.g.drawLine(315, 211, 315, 285);
        c.g.drawLine(572, 211, 572, 285);
        metric(c, 107, "进程平均 CPU", sample.cpu());
        metric(c, 346, "已用堆内存", sample.heap());
        metric(c, 605, "JVM 运行时长", sample.uptime());
        c.text("CPU 为游戏启动至今占可用逻辑核的平均比例，未计入外部进程。", 83, 336, 17, MUTED);

        var ai = s.advisor;
        String access = ai.planEnabled() ? "已授权" : ai.signedIn() ? "已登录，未授权" : "未登录";
        c.title("研究室任务", 81, 387, 24, INK);
        c.text("ChatGPT   ·   " + access + "   ·   剩余额度未知", 424, 385, 17, MUTED);
        row(c, 427, "模型偏好", ai.model() + "    /    " + ai.effort());
        row(c, 465, "当前操作", s.progress.isBlank() ? "空闲" : s.progress + "    ·    任务时长未知");

        c.g.setColor(RULE);
        c.g.drawLine(80, 490, 829, 490);
        c.title("研究桌上的论文", 81, 534, 24, INK);
        if (s.paper == null) {
            c.text("尚未打开论文。可以从书架打开已有稿件，或从思维池开题。", 83, 581, 20, MUTED);
            return;
        }
        c.lines(s.paper.title(), 82, 575, 728, 21, 2, INK);
        if (s.run == null) {
            c.text(s.kind == Notebook.Kind.IMPORTED ? "只读导入，未建立研究任务。" : "暂无可核对的研究进度。",
                    83, 648, 19, MUTED);
            return;
        }
        row(c, 650, "当前阶段", "第 " + s.run.step() + " 步    ·    " + status(s.run));
        row(c, 692, "主请求", attempts(s.run));
    }

    private static void metric(StudioCanvas c, int x, String label, String value) {
        c.text(label, x, 234, 18, GOLD);
        c.text(value, x, 278, 26, INK);
    }

    private static void row(StudioCanvas c, int y, String label, String value) {
        c.text(label, 83, y, 18, GOLD);
        c.lines(value, 201, y, 613, 19, 1, INK);
    }

    static String attempts(ResearchRun run) {
        return "第 " + run.group() + " 组    ·    已计 " + run.used() + " / " + run.limit()
                + " 次    ·    累计 " + run.total() + " 次";
    }

    static String status(ResearchRun run) {
        return switch (run.status()) {
            case READY -> "就绪";
            case PENDING -> "等待回复";
            case UNKNOWN -> "受理情况待核对";
            case BLOCKED -> "等待处理";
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
