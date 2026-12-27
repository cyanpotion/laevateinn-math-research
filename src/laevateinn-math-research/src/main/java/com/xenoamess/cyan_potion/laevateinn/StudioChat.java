package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.util.List;

import static org.lwjgl.glfw.GLFW.*;

/** One in-room conversation surface. No transcript, drafts or keystrokes are written to disk. */
final class StudioChat {
    static final List<String> EXAMPLES = List.of("一张三行四列的棋盘，有多少个长方形？", "陪我从一个小例子开始，练习怎么找反例。");
    final StudioDialogue dialogue = new StudioDialogue();
    final StudioChatInput input = new StudioChatInput();
    final StudioChatTranscript transcript = new StudioChatTranscript();
    private ResearchSession.Screen origin;
    private int thread;
    private Object ticket;
    private long blink;
    private boolean stopped;
    boolean history, confirm, caret = true;
    String question = "", hint = "";
    final StringBuilder partial = new StringBuilder();

    void open(ResearchSession s) {
        origin = s.screen;
        s.screen = ResearchSession.Screen.CHAT;
        sync(s);
        history = confirm = false;
        wake();
    }

    boolean sync(ResearchSession s) {
        if (thread == 0 && !s.chatOpen()) return false;
        dialogue.sync(s);
        if (thread == dialogue.current()) return false;
        reset();
        return true;
    }

    private void reset() {
        thread = dialogue.current();
        ticket = null;
        history = confirm = stopped = false;
        question = hint = "";
        partial.setLength(0);
        transcript.clear();
        input.replace(dialogue.draft());
        wake();
    }

    void clear() {
        dialogue.clear();
        reset();
    }

    void state(ObjectNode state) {
        state.put("chatTurns", dialogue.turns().size()).put("chatSessions", dialogue.threads().size())
                .put("chatContext", dialogue.includeHistory() ? dialogue.context().size() : 0).put("chatHistory", history);
    }

    boolean blink(boolean active) {
        if (!active || history || System.nanoTime() < blink) return false;
        blink = System.nanoTime() + 550_000_000L;
        caret = !caret;
        return true;
    }

    private void wake() {
        caret = true;
        blink = System.nanoTime() + 550_000_000L;
    }

    void escape(ResearchSession s) {
        if (history) history = confirm = false;
        else s.screen = origin;
    }

    void scroll(double offset) {
        if (!history) transcript.scroll(offset);
    }

    void click(int x, int y) {
        input.clickInComposer(x, y);
        wake();
    }

    void type(ResearchSession s, String committed) {
        if (history || sync(s)) return;
        input.type(committed);
        edited();
    }

    private void edited() {
        dialogue.draft(input.text());
        hint = "";
        wake();
    }

    void key(ResearchSession s, int key, int mods) {
        if (key == GLFW_KEY_ESCAPE) { escape(s); return; }
        if (history || sync(s)) return;
        if (key == GLFW_KEY_PAGE_UP || key == GLFW_KEY_PAGE_DOWN) {
            scroll(key == GLFW_KEY_PAGE_UP ? 5 : -5);
        } else if (input.key(key, mods)) edited();
        else if ((key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER)
                && (mods & (GLFW_MOD_ALT | GLFW_MOD_SUPER | GLFW_MOD_SHIFT)) == 0) send(s);
    }

    boolean busy() { return ticket != null; }

    void press(ResearchSession s, String id) {
        if (sync(s)) return;
        switch (id) {
            case "chat_input" -> wake();
            case "chat_bottom" -> transcript.bottom();
            case "chat_close" -> s.screen = origin;
            case "chat_history" -> { history = !history; confirm = false; }
            case "chat_context" -> dialogue.toggleHistory();
            case "chat_send" -> send(s);
            case "chat_new" -> {
                if (dialogue.threads().size() == dialogue.limit()) {
                    history = true;
                    hint = "已满 8 段，请先删除一段对话。";
                } else {
                    dialogue.create();
                    reset();
                }
            }
            case "chat_delete" -> {
                if (confirm) { dialogue.remove(); reset(); }
                else confirm = true;
            }
            case "chat_retry" -> replace(question);
            default -> {
                int index = Integer.parseInt(id.substring(id.lastIndexOf('_') + 1));
                if (id.startsWith("chat_pick_") && dialogue.select(index)) {
                    if (thread != index) reset();
                    history = confirm = false;
                } else if (id.startsWith("chat_example_")) replace(EXAMPLES.get(index));
                else if (id.startsWith("chat_edit_")) replace(dialogue.turns().get(index).question());
                else if (id.startsWith("chat_copy_")) copy(dialogue.turns().get(index).answer());
                else throw new IllegalArgumentException();
            }
        }
    }

    private void replace(String value) {
        if (!input.text().isBlank() && !input.text().equals(value)) {
            hint = "输入框里还有草稿，请先处理草稿。";
            return;
        }
        input.replace(value);
        edited();
    }

    private void copy(String answer) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(answer), null);
            hint = "已复制这条回复。";
        } catch (RuntimeException failure) {
            hint = "剪贴板暂时不可用。";
        }
    }

    private void send(ResearchSession s) {
        if (busy() || !s.progress.isEmpty() || input.text().isBlank()) return;
        if (!dialogue.available(s) || thread != dialogue.current()) {
            sync(s);
            hint = "请先在研究设置中选用已授权的账号。";
            return;
        }
        if (!StudioDialogue.safe(input.text())) {
            hint = "请移除消息中的私人信息、凭据或稿件后再发送。";
            return;
        }
        try {
            String text = input.text();
            ticket = dialogue.begin(s, text);
            s.sendChat(ticket, dialogue.includeHistory() ? dialogue.context() : List.of(), text);
            question = text;
            partial.setLength(0);
            stopped = false;
            input.replace("");
            edited();
            transcript.bottom();
        } catch (IllegalStateException | java.util.NoSuchElementException unavailable) {
            dialogue.cancel();
            ticket = null;
            sync(s);
            hint = "账号或任务已改变，请核对后再发送。";
        }
    }

    boolean delta(Object expected, String text) {
        if (ticket != expected || stopped) return false;
        partial.append(text);
        return true;
    }

    /** The reader may have exited with its last delta and completion queued for the next tick. */
    void stop(ResearchSession s, Thread reader) {
        if (!busy() || stopped) return;
        stopped = true;
        s.progress = "正在停止回复…";
        hint = s.progress;
        reader.interrupt();
    }

    void complete(ResearchSession s, Object expected, String answer) {
        if (ticket != expected || stopped || sync(s)) return;
        if (!dialogue.completed(s, expected, answer)) {
            failed("没有收到完整回复。");
            return;
        }
        ticket = null;
        partial.setLength(0);
        question = "";
        hint = dialogue.context().isEmpty() ? "这条回复仅供回看，下一次提问不会附上它。" : "";
    }

    void failed(String message) {
        dialogue.cancel();
        ticket = null;
        hint = stopped ? "已停止。这段回复不会带入后续提问。" : message;
        if (input.text().isEmpty()) {
            input.replace(question);
            dialogue.draft(input.text());
        }
    }

    void paint(StudioCanvas c, ResearchSession s, String hover) {
        StudioChatPage.paint(c, s, this, hover);
    }
}
