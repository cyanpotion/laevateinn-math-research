package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.window.LocalFilePicker;
import com.xenoamess.cyan_potion.laevateinn.window.PdfFilePicker;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** File-only actions go straight to the OS. Record editors may also have a file field. */
final class StudioPathPicker {
    enum Kind {
        DIRECTORY, COPY_DIRECTORY, PACKAGE_DIRECTORY, OPEN_ZIP, SAVE_ZIP, PROJECT_ZIP, SNAPSHOT_ZIP,
        DATA_FILES, SUBMISSION_ATTACHMENTS, SOURCE_PDF, OPEN_PDF;

        boolean embedded() {
            return this == PACKAGE_DIRECTORY || this == SUBMISSION_ATTACHMENTS || this == SOURCE_PDF;
        }
    }

    private StudioPathPicker() {}

    static void open(ResearchSession room, Kind kind, PdfFilePicker.FilesReply callback) {
        PdfFilePicker.FilesReply reply = (paths, warning) -> room.accountUpdate(() -> callback.complete(paths, warning));
        PdfFilePicker.Reply single = (path, warning) ->
                reply.complete(path == null ? List.of() : List.of(path), warning);
        switch (kind) {
            case DIRECTORY, COPY_DIRECTORY, PACKAGE_DIRECTORY -> room.directoryChooser.accept(single);
            case SOURCE_PDF, OPEN_PDF -> room.pdfChooser.accept(single);
            case OPEN_ZIP -> room.fileChooser.accept(LocalFilePicker.Kind.OPEN_ZIP, reply);
            case SAVE_ZIP, PROJECT_ZIP, SNAPSHOT_ZIP -> room.fileChooser.accept(LocalFilePicker.Kind.SAVE_ZIP, reply);
            case DATA_FILES, SUBMISSION_ATTACHMENTS -> room.fileChooser.accept(LocalFilePicker.Kind.ATTACHMENTS, reply);
        }
    }

    static void choose(ResearchSession room, Kind kind, Consumer<String> answer) {
        var visit = new Object();
        room.pathVisit = visit;
        try {
            open(room, kind, (paths, warning) -> {
                if (room.pathVisit != visit) return;
                room.pathVisit = null;
                if (room.quitting() || room.formOpen() || room.picker.showing() || room.approval.showing()
                        || room.handoff.showing() || room.drawVisible() || !room.progress.isEmpty()) return;
                if (paths == null || warning != null && !warning.isBlank()) {
                    notice(room, kind, kind == Kind.PROJECT_ZIP || kind == Kind.SAVE_ZIP || kind == Kind.SNAPSHOT_ZIP
                            ? "未能保存，请在系统窗口选择新的 ZIP 文件名，已有文件不会被覆盖。"
                            : "未完成选择，请检查系统窗口和所选位置后重试。");
                    return;
                }
                if (paths.isEmpty()) return;
                try {
                    answer.accept(fill(kind, "", paths));
                } catch (IOException | RuntimeException invalid) {
                    notice(room, kind, "所选文件或目录不可用，请重新选择本机路径。");
                }
            });
        } catch (RuntimeException | LinkageError | java.awt.AWTError unavailable) {
            room.pathVisit = null;
            notice(room, kind, "无法打开系统选择器，请检查桌面环境后重试。");
        }
    }

    private static void notice(ResearchSession room, Kind kind, String message) {
        if (kind == Kind.PROJECT_ZIP) StudioProjectExport.notice(room, message);
        else room.message = message;
    }

    static String label(Kind kind) {
        return switch (kind) {
            case DIRECTORY -> "选择目录";
            case COPY_DIRECTORY, PACKAGE_DIRECTORY -> "选择父目录";
            case OPEN_ZIP -> "选择ZIP";
            case SAVE_ZIP, PROJECT_ZIP, SNAPSHOT_ZIP -> "保存ZIP";
            case DATA_FILES -> "添加数据";
            case SUBMISSION_ATTACHMENTS -> "选择附件";
            case SOURCE_PDF, OPEN_PDF -> "选择PDF";
        };
    }

    static String fill(Kind kind, String before, List<Path> paths) throws IOException {
        if (paths.isEmpty()) return before;
        if (paths.size() != 1 && kind != Kind.DATA_FILES && kind != Kind.SUBMISSION_ATTACHMENTS)
            throw new IOException("请只选择一项。");
        for (Path path : paths) {
            String text = path.toString();
            if (path.getFileSystem() != FileSystems.getDefault() || !path.isAbsolute() || !path.normalize().equals(path)
                    || text.startsWith("\\\\") || !text.equals(text.strip())
                    || text.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029)
                    || kind == Kind.SUBMISSION_ATTACHMENTS && text.contains("|"))
                throw new IOException("请选择能在表单中完整填写的本机路径。");
        }
        Path first = paths.getFirst();
        return switch (kind) {
            case DIRECTORY -> {
                if (!Files.isDirectory(first, NOFOLLOW_LINKS)) throw new IOException("请选择已有目录。");
                yield first.toString();
            }
            case COPY_DIRECTORY -> StudioTransfer.suggest(first).toString();
            case PACKAGE_DIRECTORY -> field(before, "新目录", StudioTransfer.suggest(first, "投稿包").toString());
            case OPEN_ZIP, SAVE_ZIP, PROJECT_ZIP, OPEN_PDF -> first.toString();
            case SNAPSHOT_ZIP -> first + before.substring(before.lines().findFirst().orElse("").length());
            case DATA_FILES -> {
                String separator = before.contains("\r\n") ? "\r\n" : before.contains("\r") ? "\r" : "\n";
                boolean newLine = before.isEmpty() || before.endsWith("\n") || before.endsWith("\r");
                yield before + (newLine ? "" : separator) + joined(paths, separator);
            }
            case SUBMISSION_ATTACHMENTS -> field(before, "附件文件", joined(paths, "|"));
            case SOURCE_PDF -> field(before, "PDF", first.toString());
        };
    }

    private static String joined(List<Path> paths, String separator) {
        return paths.stream().map(Path::toString).collect(Collectors.joining(separator));
    }

    private static String field(String before, String key, String value) throws IOException {
        // Match the form parsers' stripped keys, retaining every line separator and any pasted letter.
        String[] rows = before.splitWithDelimiters("\\r\\n|[\\r\\n]", -1);
        boolean found = false;
        for (int i = 0; i < rows.length; i += 2) {
            String row = rows[i];
            if (key.equals("新目录") && row.strip().equals("[投稿附信]")) break;
            int equals = row.indexOf('=');
            if (equals < 0) continue;
            String name = row.substring(0, equals).strip();
            if (!name.equals(key) && !(key.equals("附件文件") && name.equals("Attachments"))) continue;
            if (found) throw new IOException("请只保留一个“" + key + "”字段。");
            rows[i] = row.substring(0, equals + 1) + value;
            found = true;
        }
        if (!found) throw new IOException("请保留“" + key + "=”字段。");
        return String.join("", rows);
    }
}
