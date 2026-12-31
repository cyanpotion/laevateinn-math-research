package com.xenoamess.cyan_potion.laevateinn.notebook;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.regex.Pattern;

/** Resolve an author's chapter layout as text. No workspace path or input command goes to pdfLaTeX. */
public final class ArticleParts {
    private static final Pattern INPUT = Pattern.compile("\\h*+\\\\(?:input|include)\\h*+\\{([^{}]++)}\\h*+");
    private static final Pattern HEADING = Pattern.compile("\\h*+\\\\((?:sub){0,2}section)\\*?\\{(.+)}\\h*+");
    private static final Pattern SEGMENT = Pattern.compile("[\\p{L}\\p{N}_-][\\p{L}\\p{N}_ .-]*+");
    // Only the standard article wrapper that the canonical writer can reproduce. The title, credit,
    // model declarations and anonymous byline always come from the same sources as a single-file draft.
    private static final Pattern BEGIN = Pattern.compile("\\s*+\\\\documentclass(?:\\[11pt])?\\{article}\\s*+"
            + "(?:\\\\usepackage\\{(?:amsmath|amssymb)(?:\\h*+,\\h*+(?:amsmath|amssymb))*+}\\s*+)*+"
            + "\\\\begin\\{document}\\h*+\\r?\\n");
    private static final Pattern END = Pattern.compile("(?m)^\\h*+\\\\end\\{document}\\s*+\\z");

    private ArticleParts() {}

    /** Read an anonymous UTF-8 file relative to the authorized manuscript directory. */
    @FunctionalInterface public interface Reader {
        String read(String name) throws IOException;
    }

    private record Frame(String key, String text, int offset) {}

    /** Expand standalone input lines. A changing, incomplete or cyclic project never yields partial text. */
    public static String assemble(String main, Reader reader) throws IOException {
        String root = main;
        if (main.stripLeading().startsWith("\\documentclass")) {
            var head = BEGIN.matcher(main);
            var tail = END.matcher(main);
            if (!head.lookingAt() || !tail.find() || head.end() >= tail.start())
                throw new IOException("请使用 article 正文模板。");
            root = main.substring(head.end(), tail.start());
            if (root.isBlank()) throw new IOException("正文为空。");
        } else if (!main.contains("\\input") && !main.contains("\\include")) return main;
        var snapshots = new LinkedHashMap<String, String>();
        snapshots.put("main.tex", main);
        var active = new HashSet<String>();
        active.add("main.tex");
        var pending = new ArrayDeque<Frame>();
        pending.push(new Frame("main.tex", root, 0));
        var body = new StringBuilder();
        int capacity = ArticleSource.sourceCapacity();
        while (!pending.isEmpty()) {
            if (Thread.currentThread().isInterrupted()) throw new IOException();
            var frame = pending.pop();
            String text = frame.text();
            int start = frame.offset();
            if (start == text.length()) {
                active.remove(frame.key());
                continue;
            }
            int newline = text.indexOf('\n', start);
            int next = newline < 0 ? text.length() : newline + 1;
            int end = newline < 0 ? next : newline > start && text.charAt(newline - 1) == '\r' ? newline - 1 : newline;
            String line = text.substring(start, end);
            pending.push(new Frame(frame.key(), text, next));
            var input = INPUT.matcher(line);
            if (input.matches()) {
                String name = file(input.group(1));
                String key = name.toLowerCase(Locale.ROOT);
                if (!active.add(key)) throw new IOException("分稿存在循环引用。");
                String part = snapshots.get(name);
                if (part == null) {
                    part = reader.read(name);
                    if (part == null || part.isBlank()) throw new IOException("分稿为空。");
                    snapshots.put(name, part);
                }
                if (!part.endsWith("\n") && next > end) part += text.substring(end, next);
                pending.push(new Frame(key, part, 0));
                continue;
            }
            var heading = HEADING.matcher(line);
            if (heading.matches()) {
                int level = 1 + (heading.group(1).length() - "section".length()) / "sub".length();
                line = "#".repeat(level) + " " + heading.group(2);
            }
            if ((long) body.length() + line.length() + next - end > capacity)
                throw new IOException("本机可用内存不足，无法完整展开分稿。");
            body.append(line).append(text, end, next);
        }
        // The submitted text, repair snapshot and all later builds must describe the same edit.
        for (var entry : snapshots.entrySet()) {
            if (!entry.getValue().equals(reader.read(entry.getKey()))) throw new IOException("分稿有变动。");
        }
        return body.toString();
    }

    private static String file(String name) throws IOException {
        if (name.startsWith("./")) name = name.substring(2);
        for (var part : name.split("/", -1)) {
            if (!SEGMENT.matcher(part).matches() || part.endsWith(".") || part.endsWith(" "))
                throw new IOException("分稿须在本篇正文目录中。");
        }
        return name.toLowerCase(Locale.ROOT).endsWith(".tex") ? name : name + ".tex";
    }
}
