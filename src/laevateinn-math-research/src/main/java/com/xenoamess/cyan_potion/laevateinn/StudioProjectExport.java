package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Exporting a private research project is a local desktop action, separate from publishing. */
final class StudioProjectExport implements AutoCloseable {
    private static final String WAITING = "已安排导出，等待本轮保存。可以切换页面。";
    private static final String WRITING = "正在写入并逐项核对论文工程 ZIP…";
    private static final String SAVED = "论文工程已导出，含私人对话。";
    private static final String FAILED = "未导出。请核对本篇工作记录、Git 历史和 ZIP 保存位置后重试。";
    private record Pending(Path target, Thread worker) {}

    // Only the window thread edits these fields. Keep the private path out of session messages.
    private final Map<Path, Pending> pending = new HashMap<>();
    private String status = "";
    private Path destination;

    boolean busy() { return !pending.isEmpty(); }
    String status() { return status; }
    Path destination() { return destination; }

    String details() {
        if (destination == null) return status;
        String guide = SAVED.equals(status) ? "\n解压后先读 private/handoff/README.md。" : "";
        return status + guide + "\n\n保存位置\n" + destination;
    }

    void dismiss() { show("", null); }

    private void show(String text, Path target) {
        status = text;
        destination = target;
    }

    @Override public void close() {
        for (var task : pending.values()) task.worker.interrupt();
        pending.clear();
        dismiss();
    }

    static void request(ResearchSession s, Path home, Path profile) {
        var paper = s.paper;
        if (paper == null) {
            notice(s, "请先打开要导出的论文。");
            return;
        }
        var book = s.notebook;
        var screen = s.screen;
        var exports = s.projectExport;
        boolean live = s.automating();
        BooleanSupplier current = () -> s.notebook == book && s.screen == screen && s.paper != null
                && (live ? s.paper.id().equals(paper.id()) && s.paper.directory().equals(paper.directory())
                : s.paper == paper && !s.automating());
        if (!ready(s, current)) return;
        notice(s, "");
        s.chooseProject(value -> {
            if (value == null || value.isBlank() || !ready(s, current)) return;
            Plan plan;
            try {
                plan = Plan.select(paper, value, home, profile);
            } catch (IOException | InvalidPathException invalid) {
                notice(s, "请选择论文库与游戏档案以外的新 ZIP 文件，不会覆盖已有文件。");
                return;
            }
            if (live) exports.schedule(s, plan, profile);
            else local(s, WRITING, () -> {
                plan.write(PaperProject.preview(book, home, profile, paper));
                return () -> notice(s, SAVED, plan.target);
            });
        });
    }

    record Plan(Paper paper, Object source, Path target, Object folder) {
        static Plan select(Paper paper, String value, Path home, Path profile) throws IOException {
            Path target = StudioExport.destination(value, paper.directory().getParent());
            if (target.startsWith(profile.toAbsolutePath().normalize())
                    || target.startsWith(home.toAbsolutePath().normalize().resolve("research-workspaces")))
                throw new IOException();
            ReproductionBundle.checkArchiveName(target);
            return new Plan(paper, RecoveryFiles.fileKey(paper.directory()), target, StudioExport.directoryKey(target));
        }

        void check() throws IOException {
            if (!folder.equals(StudioExport.directoryKey(target))
                    || !source.equals(RecoveryFiles.fileKey(paper.directory()))) throw new IOException();
        }

        void write(PaperProject project) throws IOException {
            check();
            project.export(target);
        }
    }

    private void schedule(ResearchSession s, Plan plan, Path profile) {
        var directory = plan.paper.directory();
        var book = s.notebook;
        var events = s.conversation.current(s).events;
        var worker = Thread.ofVirtual().name("paper-project-export").unstarted(() -> {
            try {
                ResearchScheduler.betweenTurns(directory, () -> {
                    // Never wait for the next window tick while holding the paper's turn boundary.
                    s.accountUpdate(() -> {
                        if (pending.containsKey(directory)) show(WRITING, plan.target);
                    });
                    events.readSaved(() -> {
                        plan.check();
                        plan.write(PaperProject.settled(book, profile, plan.paper));
                    });
                    return null;
                });
                s.accountUpdate(() -> complete(s, plan, SAVED));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                s.accountUpdate(() -> complete(s, plan, "已取消导出论文工程。"));
            } catch (IOException | RuntimeException failure) {
                s.accountUpdate(() -> complete(s, plan, FAILED));
            }
        });
        pending.put(directory, new Pending(plan.target, worker));
        notice(s, WAITING, plan.target);
        worker.start();
    }

    private void complete(ResearchSession s, Plan plan, String result) {
        if (pending.remove(plan.paper.directory()) == null) return;
        if (s.paper != null && plan.paper.directory().equals(s.paper.directory())) notice(s, result, plan.target);
        else show(result, plan.target);
    }

    private static boolean ready(ResearchSession s, BooleanSupplier current) {
        if (!current.getAsBoolean()) notice(s, "当前论文已切换，请重新选择导出。");
        else if (!s.progress.isEmpty()) notice(s, "请等当前操作完成后再导出。");
        else {
            var task = s.projectExport.pending.get(s.paper.directory());
            if (task == null) return true;
            notice(s, "本篇已在等待或导出中，请勿重复选择。", task.target);
        }
        return false;
    }

    private static void local(ResearchSession s, String message, ResearchSession.Job job) {
        notice(s, message);
        s.async(message, () -> {
            try {
                return job.execute();
            } catch (IOException | RuntimeException failure) {
                return () -> notice(s, FAILED);
            }
        });
    }

    static void notice(ResearchSession s, String message) {
        notice(s, message, null);
    }

    private static void notice(ResearchSession s, String message, Path target) {
        s.message = message;
        s.projectExport.show(message, target);
    }
}
