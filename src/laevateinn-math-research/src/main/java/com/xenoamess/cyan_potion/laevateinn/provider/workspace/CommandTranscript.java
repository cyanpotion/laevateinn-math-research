package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexToolBudget;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Screen complete lines before either returning or persisting them. Each child has a separate transcript. */
final class CommandTranscript implements AutoCloseable {
    @FunctionalInterface interface Archive {
        String save(String tool, String header, CommandTranscript output) throws IOException;
    }

    private static final int PAGE_BYTES = CodexToolBudget.TEXT_BYTES - 1024;
    private static final String HIDDEN = "输出可能包含私人信息，未回传。";
    private static final Pattern CONTINUED = Pattern.compile("(?i)(?:[:=]|\\bbearer)\\s*$");
    private static final Pattern PRIVATE_KEY = Pattern.compile("(?i)-----BEGIN [A-Z ]*PRIVATE KEY");
    private static final Pattern KEY_END = Pattern.compile("(?i)-----END [A-Z ]*PRIVATE KEY");
    private final StringBuilder pending = new StringBuilder();
    private final StringBuilder page = new StringBuilder();
    private final StringBuilder tail = new StringBuilder();
    private final boolean retain;
    private long size;
    private boolean privateKey, hideNext;
    private FileChannel spill;

    CommandTranscript(boolean retain) { this.retain = retain; }

    String append(String text, boolean last) throws IOException {
        int start = 0;
        var screened = new StringBuilder();
        for (int end; (end = text.indexOf('\n', start)) >= 0; start = end + 1) {
            pending.append(text, start, end + 1);
            release(screened);
        }
        pending.append(text, start, text.length());
        if (last && !pending.isEmpty()) release(screened);
        if (screened.isEmpty()) return "";
        var body = screened.toString();
        if (!retain) return body;
        byte[] bytes = body.getBytes(UTF_8);
        size += bytes.length;
        if (size <= PAGE_BYTES) page.append(body);
        else {
            if (spill == null) {
                spill = CommandPipe.temporary();
                store(page.toString().getBytes(UTF_8));
                if (page.length() < 1024) page.append(body, 0, Math.min(1024, body.length()));
            }
            store(bytes);
            tail.append(body, Math.max(0, body.length() - 1024), body.length());
            if (tail.length() > 1024) tail.delete(0, tail.length() - 1024);
        }
        return bytes.length <= PAGE_BYTES ? body : "长输出正在保存，退出后可分页读取。\n";
    }

    // A sensitive fragment can cross a pipe read or continue onto the line after a credential label.
    private void release(StringBuilder target) {
        String line = pending.toString();
        pending.setLength(0);
        if (PRIVATE_KEY.matcher(line).find()) privateKey = true;
        boolean hide = privateKey || hideNext;
        if (privateKey && KEY_END.matcher(line).find()) privateKey = false;
        if (!line.isBlank()) hideNext = false;
        try {
            OutboundMaterial.check(line, false);
        } catch (IOException sensitive) {
            hide = true;
            hideNext = CONTINUED.matcher(line).find();
        }
        // A label and its separator can straddle lines, e.g. "password\n=...".
        // Use the same normalized check as a complete line, including non-ASCII labels.
        if (!hide && line.endsWith("\n") && !line.isBlank()) {
            try { OutboundMaterial.check(line + "=", false); }
            catch (IOException danglingLabel) { hide = hideNext = true; }
        }
        if (hide) target.append(HIDDEN).append(line.endsWith("\n") ? "\n" : "");
        else target.append(line);
    }

    private void store(byte[] bytes) throws IOException {
        var block = ByteBuffer.wrap(bytes);
        while (block.hasRemaining()) spill.write(block);
    }

    boolean large() { return spill != null; }

    void copyTo(OutputStream destination) throws IOException {
        if (!large()) destination.write(page.toString().getBytes(UTF_8));
        else {
            spill.position(0);
            Channels.newInputStream(spill).transferTo(destination);
        }
    }

    String finish(Archive archive, String tool, String header, String last, boolean single) {
        String path = null;
        if (archive != null) {
            try { path = archive.save(tool, header, this); }
            catch (IOException | SecurityException unavailable) {
                // An archive error must never request another execution of a completed command.
            }
        }
        if (!large()) return header + (single ? page.toString() : last);
        int end = Math.min(1024, page.length());
        if (Character.isHighSurrogate(page.charAt(end - 1))) end--;
        int start = Character.isLowSurrogate(tail.charAt(0)) ? 1 : 0;
        String notice = path == null ? "未能保存完整输出，请勿重复执行有副作用的命令。"
                : "请用 read_file 分页读取完整输出 " + path;
        return header + "[输出 " + size + " 字节，以下是首尾摘要。" + notice + "]\n"
                + page.substring(0, end) + "\n…\n" + tail.substring(start);
    }

    @Override public void close() throws IOException {
        if (spill != null) spill.close();
    }
}
