package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

/** Exporting a private research project is a local desktop action, separate from publishing. */
final class StudioProjectExport {
    private StudioProjectExport() {}

    static void request(ResearchSession s, Path home, Path profile) {
        var paper = s.paper;
        if (paper == null) {
            notice(s, "请先打开要导出的论文。");
            return;
        }
        var book = s.notebook;
        var screen = s.screen;
        BooleanSupplier current = () -> s.paper == paper && s.notebook == book && s.screen == screen;
        if (!ready(s, current)) return;
        notice(s, "");
        s.editPath("导出论文工程 · 选择新的 ZIP 保存位置", "", StudioPathPicker.Kind.SAVE_ZIP, value -> {
            if (value == null || value.isBlank() || !ready(s, current)) return;
            Path target;
            Object folder;
            try {
                target = StudioExport.destination(value, paper.directory().getParent());
                if (target.startsWith(profile.toAbsolutePath().normalize())
                        || target.startsWith(home.toAbsolutePath().normalize().resolve("research-workspaces")))
                    throw new IOException();
                folder = StudioExport.directoryKey(target);
                ReproductionBundle.checkArchiveName(target);
            } catch (IOException | InvalidPathException invalid) {
                notice(s, "请选择论文库与游戏档案以外的新 ZIP 文件，不会覆盖已有文件。");
                return;
            }
            local(s, "正在整理稿件、对话和 Git 历史…", () -> {
                var project = PaperProject.preview(book, home, profile, paper);
                var summary = project.summary(target);
                return () -> {
                    if (!ready(s, current)) return;
                    s.edit("导出私人论文工程 · 请核对内容和位置", summary, answer -> {
                        if (!ready(s, current)) return;
                        if (!summary.equals(answer)) {
                            notice(s, "确认内容已更改，未导出。请重新选择保存位置。");
                            return;
                        }
                        local(s, "正在写入并逐项核对 ZIP…", () -> {
                            if (!folder.equals(StudioExport.directoryKey(target))) throw new IOException();
                            project.export(target);
                            return () -> notice(s, "论文工程已导出。解压后从 private/handoff/README.md 开始。");
                        });
                    });
                };
            });
        });
    }

    private static boolean ready(ResearchSession s, BooleanSupplier current) {
        if (!current.getAsBoolean()) notice(s, "当前论文已切换，请重新选择导出。");
        else if (s.automating()) notice(s, "本篇正在写入。请先暂停本篇，待本轮结束后再导出。");
        else if (!s.progress.isEmpty()) notice(s, "请等当前操作完成后再导出。");
        else return true;
        return false;
    }

    private static void local(ResearchSession s, String message, ResearchSession.Job job) {
        notice(s, message);
        s.async(message, () -> {
            try {
                return job.execute();
            } catch (IOException | RuntimeException failure) {
                return () -> notice(s, "未导出。请确认本篇已停止写入、Git 和工作记录完整，保存位置可用。");
            }
        });
    }

    private static void notice(ResearchSession s, String message) {
        s.message = message;
        if (StudioConversationDesk.active(s)) s.conversation.current(s).notice = message;
    }
}
