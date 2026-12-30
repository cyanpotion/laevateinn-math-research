package com.xenoamess.cyan_potion.laevateinn;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Fill an editable draft only. The original action still validates and confirms the final contents. */
final class StudioPathPicker {
    enum Kind {
        DIRECTORY, COPY_DIRECTORY, PACKAGE_DIRECTORY, OPEN_ZIP, SAVE_ZIP, SNAPSHOT_ZIP,
        DATA_FILES, SUBMISSION_ATTACHMENTS, SOURCE_PDF
    }

    private StudioPathPicker() {}

    static String label(Kind kind) {
        return switch (kind) {
            case DIRECTORY -> "选择目录";
            case COPY_DIRECTORY, PACKAGE_DIRECTORY -> "选择父目录";
            case OPEN_ZIP -> "选择ZIP";
            case SAVE_ZIP, SNAPSHOT_ZIP -> "保存ZIP";
            case DATA_FILES -> "添加数据";
            case SUBMISSION_ATTACHMENTS -> "选择附件";
            case SOURCE_PDF -> "选择PDF";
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
            case OPEN_ZIP, SAVE_ZIP -> first.toString();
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
            if (equals < 0 || !row.substring(0, equals).strip().equals(key)) continue;
            if (found) throw new IOException("请只保留一个“" + key + "”字段。");
            rows[i] = row.substring(0, equals + 1) + value;
            found = true;
        }
        if (!found) throw new IOException("请保留“" + key + "=”字段。");
        return String.join("", rows);
    }
}
