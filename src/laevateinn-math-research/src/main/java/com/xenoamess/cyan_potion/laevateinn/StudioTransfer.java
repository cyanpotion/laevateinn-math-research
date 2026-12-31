package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProjectWorkspace;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.window.DesktopPaths;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** A verified local copy and a subsequent switch are independent, user-confirmed actions. */
final class StudioTransfer {
    static final String SWITCH_NOTE = "主笔工作目录、对话和进度随论文保存在所选路径。切回原库时仍使用原库的记录。";

    private StudioTransfer() { }

    // Reject network paths before DesktopPaths resolves any existing ancestor.
    static Path localTarget(String input) {
        String text = input.strip();
        if (text.startsWith("\\\\") || text.startsWith("//")) return null;
        try {
            Path target = Path.of(text);
            return local(target) && target.getParent() != null ? target : null;
        } catch (InvalidPathException invalid) {
            return null;
        }
    }

    private static boolean local(Path path) {
        return path.getFileSystem() == FileSystems.getDefault() && path.isAbsolute()
                && !path.toString().startsWith("\\\\") && path.normalize().equals(path);
    }

    static Path suggest(Path parent) throws IOException {
        return suggest(parent, "论文库副本");
    }

    /** A picker suggestion reserves nothing. Preview and copy both recheck the edited destination. */
    static Path suggest(Path parent, String name) throws IOException {
        try {
            if (parent == null || !local(parent) || name == null || name.isBlank()) throw new IOException();
            Path target = parent.resolve(name);
            if (!parent.equals(target.getParent()) || !local(target) || !name.equals(target.getFileName().toString())) {
                throw new IOException();
            }
            boolean directory = parent.getParent() == null ? Files.isDirectory(parent, NOFOLLOW_LINKS)
                    : RecoveryFiles.attributes(parent).isDirectory();
            if (!directory || !Files.isWritable(parent)) throw new IOException();
            for (long n = 2; Files.exists(target, NOFOLLOW_LINKS); n++) {
                target = parent.resolve(name + " " + n);
            }
            if (Files.notExists(target, NOFOLLOW_LINKS)) return target;
        } catch (IOException | InvalidPathException | SecurityException unavailable) {
            // A file-system exception can contain the private path.
        }
        throw new IOException("请选择已有且可写的本机父目录，或手填新目录的绝对路径。");
    }

    private static String targetIssue(Path home, Path profile, Path target) {
        try {
            DesktopPaths.checkCollection(home, profile, target);
            if (Files.exists(target, NOFOLLOW_LINKS)) return "目标已存在，空目录也不能使用。请另填一个新目录名。";
            if (!Files.isDirectory(target.getParent(), NOFOLLOW_LINKS) || !Files.isWritable(target.getParent())) {
                return "请先建好可写的父目录，最后一级新目录留给游戏创建。";
            }
            return null;
        } catch (IOException | SecurityException unavailable) {
            return "无法核对目录或档案。请检查权限，并避开源码、构建输出、公共规范包和主笔工作目录。";
        }
    }

    // Never add legacy material to a manifest the player already approved, or write to a previewed source.
    private static String projectIssue(Path home, Path profile, Path source) {
        try {
            for (var paper : new PaperStore(source).list()) {
                boolean oldWorkspace = false;
                try {
                    if (!RecoveryFiles.attributes(paper.directory().resolve("private/workspace")).isDirectory()) {
                        return "本篇主笔工作目录异常，请先检查原库。";
                    }
                } catch (NoSuchFileException absent) {
                    oldWorkspace = ProjectWorkspace.locate(home, source, paper.id()).isPresent();
                }
                boolean oldProgress = ProjectDeskRecords.pendingAdoption(profile, source, paper);
                if (oldWorkspace || oldProgress) {
                    return (oldWorkspace ? "旧版主笔工作目录仍在安装目录的 research-workspaces 下。" : "")
                            + (oldProgress ? "旧版桌面进度仍在玩家档案中。" : "")
                            + "请先在原库打开旧稿，完成归档后再复制。";
                }
            }
            return null;
        } catch (IOException | SecurityException unavailable) {
            return "无法核对主笔工作目录或桌面进度。请先停止写入并检查原库。";
        }
    }

    static void request(ResearchSession room, Path home, Path profile) {
        Path source = room.collection;
        if (!idle(room, source)) return;
        room.editDirectory("复制论文库 · 选择父目录后自动填入可修改的副本名，也可手填尚不存在的新目录绝对路径。",
                "", true, input -> {
            if (!idle(room, source)) return;
            Path target = localTarget(input);
            if (target == null) {
                room.message = "请填写新目录的本机绝对路径，勿使用网络共享路径。";
                return;
            }
            room.async("归档会话并核对论文库、Git 历史和目标空间…", () -> {
                String issue = targetIssue(home, profile, target);
                if (issue != null) return () -> room.message = issue;
                CollectionMigration.Preview preview;
                try {
                    for (var paper : new PaperStore(source).list())
                        ProjectCodex.sync(paper.directory());
                    preview = CollectionMigration.preview(source, target, profile);
                } catch (IOException failure) {
                    return () -> room.message = failure.getMessage();
                }
                String project = projectIssue(home, profile, source);
                if (project != null) return () -> room.message = project;
                return () -> {
                    if (!idle(room, source)) return;
                    String prompt = preview.report()
                            + "\n\n每篇论文目录内的主笔工作稿、实验文件、对话和桌面进度会一起复制。"
                            + "副本含私人内容，请妥善保管。"
                            + "\n旧版尚未归档的答复留在原档案。需要这些记录时，请先在原库打开旧稿再复制。"
                            + "\n\n原库　" + source + "\n新库　" + target
                            + "\n\n确认后复制以上材料。原目录保持不变。";
                    room.edit("核对后复制到本机新目录 · 每篇论文及其主笔工作目录一同复制。", prompt, answer -> {
                        if (!idle(room, source) || !answer.equals(prompt)) return;
                        copy(room, home, profile, source, target, preview);
                    });
                };
            });
        });
    }

    private static void copy(ResearchSession room, Path home, Path profile, Path source, Path target,
                             CollectionMigration.Preview preview) {
        room.async("复制本机文件并核对各版论文和 Git 历史…", () -> {
            String issue = targetIssue(home, profile, target);
            if (issue != null) return () -> room.message = issue;
            String project = projectIssue(home, profile, source);
            if (project != null) return () -> room.message = project;
            CollectionMigration.Verified copy;
            try {
                copy = preview.copy();
            } catch (IOException failure) {
                return () -> room.message = failure.getMessage();
            }
            return () -> {
                room.message = "副本已核对。当前仍使用原库。";
                if (!idle(room, source)) return;
                String prompt = copy.report() + "\n\n新库　" + target
                        + "\n\n原样确认后改用新库，并尝试带上阅读位置。取消则保留原设置。";
                room.edit("切换到新论文库 · 原库保留。\n" + SWITCH_NOTE, prompt, answer -> {
                    if (!answer.equals(prompt) || !idle(room, source)) return;
                    room.beginCollectionSwitch(target, copy);
                });
            };
        });
    }

    private static boolean idle(ResearchSession room, Path source) {
        if (room.screen != ResearchSession.Screen.SETTINGS || !source.equals(room.collection)) return false;
        if (!room.researchInProgress()) return true;
        room.message = "请先暂停各篇研究，等待在途操作结束后再复制。";
        return false;
    }
}
