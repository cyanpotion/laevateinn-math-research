package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;

import java.io.IOException;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Only counts edits published to the working copy. Never a verification receipt. */
final class ProofActivity {
    private static final JsonFactory JSON = new JsonFactory();
    private static final Pattern HEADER = Pattern.compile("(?m)^\\h*+(?:public\\h++)?theorem\\h++\\S");

    private final Consumer<String> display;
    private long calls;
    private String lastWrite = "";

    ProofActivity(Consumer<String> display) { this.display = display; }

    void begin(String tool) {
        calls++;
        show(switch (tool) {
            case "run_shell", "exec_command" -> "运行本机命令";
            case "run_experiment" -> "运行主笔实验（供独立复核）";
            case "write_stdin" -> "与本机进程交互";
            case "stop_command" -> "停止本机命令";
            case "apply_patch_and_check" -> "修改并试编";
            case "apply_patch", "write_file" -> "编辑草稿";
            default -> "查阅资料";
        });
    }

    void edited(String path, String text) {
        lastWrite = switch (path) {
            case "lean/claims.json" -> inventory(text);
            case "lean/Challenge.lean" -> "题面草稿 " + headers(text) + " 条声明";
            case "lean/Solution.lean" -> "解答草稿 " + headers(text) + " 条声明";
            default -> lastWrite;
        };
    }

    private static int headers(String text) {
        var matches = HEADER.matcher(text);
        int count = 0;
        while (matches.find()) count++;
        return count;
    }

    void trial() { show("Lean 试编中"); }

    void returned() { show("已返回"); }

    private void show(String state) {
        try {
            display.accept("工具 " + calls + " " + state + (lastWrite.isEmpty() ? "" : " · 上次写入" + lastWrite));
        } catch (RuntimeException ignored) {
            // A failed UI update must never cause a second edit or affect a tool receipt.
        }
    }

    private static String inventory(String text) {
        String draft = "清单草稿";
        try (var reader = JSON.createParser(text)) {
            if (reader.nextToken() != JsonToken.START_ARRAY) return draft;
            long entries = 0;
            while (reader.nextToken() == JsonToken.START_OBJECT) {
                reader.skipChildren();
                entries++;
            }
            if (reader.currentToken() == JsonToken.END_ARRAY && reader.nextToken() == null)
                return draft + " " + entries + " 项";
        } catch (IOException | RuntimeException incomplete) {
            // An incomplete inventory is an editable draft, not a reason to block the author.
        }
        return draft;
    }
}
