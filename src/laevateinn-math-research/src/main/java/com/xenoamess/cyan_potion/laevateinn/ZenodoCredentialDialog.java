package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;

import java.awt.Color;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.lwjgl.glfw.GLFW.*;

/** One native-only canvas prompt. No text model, secret export, history or automatic submit. */
final class ZenodoCredentialDialog implements AutoCloseable {
    enum Choice { SAVE, TEST, CLEAR, CANCEL }

    private static final AtomicInteger NEXT = new AtomicInteger(Integer.MIN_VALUE);
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x89531e),
            MUTED = new Color(0x51645b), RULE = new Color(0xcfb985), ALERT = new Color(0x963f2a);
    private final int scope = NEXT.getAndUpdate(id -> id == -1 ? Integer.MIN_VALUE : id + 1);
    private final Site site;
    private final String label;
    private final boolean configured;
    private final Supplier<String> paste;
    private final Consumer<String> copyAddress;
    private String guidance = "";
    private final char[] input = new char[ZenodoCredentials.MAX_LENGTH];
    private int length, caret, anchor, first;
    private String error = "";
    private volatile Choice choice;
    private char[] password;

    ZenodoCredentialDialog(Site site, String label, boolean configured) {
        this(site, label, configured, ZenodoCredentialDialog::clipboard);
    }

    ZenodoCredentialDialog(Site site, String label, boolean configured, Supplier<String> paste) {
        this(site, label, configured, paste, address -> Toolkit.getDefaultToolkit()
                .getSystemClipboard().setContents(new StringSelection(address), null));
    }

    ZenodoCredentialDialog(Site site, String label, boolean configured, Supplier<String> paste,
                           Consumer<String> copyAddress) {
        this.copyAddress = copyAddress;
        this.site = site;
        this.label = label;
        this.configured = configured;
        this.paste = paste;
    }

    int scope() { return choice == null ? scope : 0; }

    /** The registration worker waits without holding the vault or game thread. */
    synchronized Choice ask() throws IOException {
        try {
            while (choice == null) wait();
            return choice;
        } catch (InterruptedException interrupted) {
            close();
            Thread.currentThread().interrupt();
            throw new IOException("已中止 Zenodo 令牌设置。");
        }
    }

    synchronized char[] takePassword() {
        var result = password;
        password = null;
        return result;
    }

    private static String clipboard() {
        try {
            Object value = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            return value instanceof String text ? text : "";
        } catch (UnsupportedFlavorException | IOException | RuntimeException unavailable) {
            // Clipboard diagnostics may contain private data.
            return "";
        }
    }

    synchronized void type(String text) {
        if (choice != null || text == null || text.isEmpty()) return;
        if (text.length() > input.length - length + Math.abs(anchor - caret)) {
            error = "未插入内容。令牌最多可输入 " + input.length + " 个字符。";
            return;
        }
        for (int i = 0; i < text.length(); i++) {
            if (!ZenodoCredentials.tokenChar(text.charAt(i))) {
                error = "未插入内容。请检查令牌是否含有空格、换行或无效字符。";
                return;
            }
        }
        replaceSelection(text);
    }

    private void replaceSelection(String text) {
        int start = Math.min(anchor, caret), end = Math.max(anchor, caret);
        int after = start + text.length(), next = after + length - end;
        System.arraycopy(input, end, input, after, length - end);
        text.getChars(0, text.length(), input, start);
        if (next < length) Arrays.fill(input, next, length, '\0');
        length = next;
        anchor = caret = after;
        error = "";
    }

    synchronized void key(int key, int mods) {
        if (choice != null || (mods & GLFW_MOD_ALT) != 0) return;
        int chord = mods & (GLFW_MOD_CONTROL | GLFW_MOD_SHIFT | GLFW_MOD_SUPER);
        boolean command = chord == GLFW_MOD_CONTROL
                || chord == GLFW_MOD_SUPER && System.getProperty("os.name", "").startsWith("Mac");
        if (key == GLFW_KEY_ESCAPE) {
            finish(Choice.CANCEL);
        } else if ((command && key == GLFW_KEY_V) || (chord == GLFW_MOD_SHIFT && key == GLFW_KEY_INSERT)) {
            String text = paste.get();
            if (text == null || text.isEmpty()) error = "无法粘贴，请核对剪贴板中的文字。";
            else type(text);
        } else if (command && key == GLFW_KEY_A) {
            anchor = 0;
            caret = length;
        } else if (chord == 0 || chord == GLFW_MOD_SHIFT) {
            boolean select = chord == GLFW_MOD_SHIFT;
            switch (key) {
                case GLFW_KEY_HOME -> caret = 0;
                case GLFW_KEY_END -> caret = length;
                case GLFW_KEY_LEFT -> caret = !select && anchor != caret
                        ? Math.min(anchor, caret) : Math.max(0, caret - 1);
                case GLFW_KEY_RIGHT -> caret = !select && anchor != caret
                        ? Math.max(anchor, caret) : Math.min(length, caret + 1);
                case GLFW_KEY_BACKSPACE, GLFW_KEY_DELETE -> {
                    if (select && key == GLFW_KEY_DELETE) return; // Shift+Delete is a cut shortcut.
                    if (anchor == caret) anchor = key == GLFW_KEY_BACKSPACE
                            ? Math.max(0, caret - 1) : Math.min(length, caret + 1);
                    replaceSelection("");
                }
                default -> { return; }
            }
            if (!select) anchor = caret;
        }
    }

    synchronized void press(String id) {
        if (choice != null) return;
        switch (id) {
            case "secret_link" -> {
                try {
                    copyAddress.accept(site.tokenPage());
                    guidance = "网址已复制，请在浏览器打开并创建令牌。";
                } catch (RuntimeException unavailable) {
                    guidance = "无法复制。请在本站账号设置里打开 Applications。";
                }
            }
            case "secret_input" -> caret = anchor = length;
            case "secret_cancel" -> finish(Choice.CANCEL);
            case "secret_clear" -> { if (configured) finish(Choice.CLEAR); }
            case "secret_save", "secret_test" -> {
                if (!error.isEmpty()) return;
                if (length == 0) {
                    error = "请输入本站的个人访问令牌。";
                    return;
                }
                password = Arrays.copyOf(input, length);
                finish(id.equals("secret_test") ? Choice.TEST : Choice.SAVE);
            }
        }
    }

    private void finish(Choice selected) {
        Arrays.fill(input, '\0');
        length = caret = anchor = first = 0;
        choice = selected;
        notifyAll();
    }

    @Override public synchronized void close() {
        if (password != null) Arrays.fill(password, '\0');
        password = null;
        if (choice == null) finish(Choice.CANCEL);
    }

    synchronized void paint(StudioCanvas c) {
        if (choice != null) return;
        c.accountPanel();
        boolean production = site == Site.PRODUCTION;
        c.text(production ? "正式站    zenodo.org" : "沙盒    sandbox.zenodo.org", 96, 230, 19, production ? ALERT : GOLD);
        c.g.setColor(RULE);
        c.g.drawLine(366, 223, 826, 223);
        c.title("Zenodo 个人访问令牌", 94, 287, 36, INK);
        c.text("本机账号　" + label, 96, 327, 20, INK);
        c.text(!guidance.isEmpty() ? guidance : configured ? "已有令牌。输入新令牌可替换，留空不会清除。" : "请使用当前站点的令牌，沙盒和正式站需分别设置。",
                96, 364, 19, MUTED);
        field(c);
        if (error.isEmpty()) c.text("Ctrl + V 粘贴    ·    Esc 取消    ·    令牌仅在本次游戏中保留", 96, 475, 18, GOLD);
        else c.text(error, 96, 475, 18, ALERT);
        c.button("secret_link", "复制申请网址", 642, 248, 184, 48, false, true);
        c.text("测试会读取本站的草稿列表，不会上传或公开论文。", 96, 523, 19, INK);
        c.text("发布需要 deposit:write 和 deposit:actions 权限。", 96, 558, 18, MUTED);
        c.g.setColor(RULE);
        c.g.drawLine(96, 586, 826, 586);
        c.button("secret_cancel", "取消", 96, 618, 116, 54, false, true);
        if (configured) c.button("secret_clear", "清除本机令牌", 226, 618, 178, 54, false, true);
        else c.disabledButton("清除本机令牌", 226, 618, 178, 54);
        c.button("secret_test", "测试并保存", 454, 618, 184, 54, false, true);
        c.button("secret_save", "仅保存", 652, 618, 174, 54, true, true);
    }

    // Draw geometry from offsets alone. Never pass token characters to font or layout caches.
    private void field(StudioCanvas c) {
        c.area("secret_input", 96, 382, 730, 62, true);
        c.g.setColor(new Color(0xfffef8));
        c.g.fillRoundRect(96, 382, 730, 62, 12, 12);
        c.g.setColor(error.isEmpty() ? INK : ALERT);
        c.g.drawRoundRect(96, 382, 730, 62, 12, 12);
        if (length == 0) c.text("在此输入或粘贴令牌", 122, 421, 20, MUTED);
        int visible = 49;
        first = Math.clamp(first, Math.max(0, caret - visible), Math.min(caret, Math.max(0, length - visible)));
        if (first > 0) c.text("‹", 101, 421, 22, GOLD);
        if (length > first + visible) c.text("›", 811, 421, 22, GOLD);
        for (int i = first; i < Math.min(length, first + visible); i++) {
            int x = 116 + (i - first) * 14;
            if (i >= Math.min(anchor, caret) && i < Math.max(anchor, caret)) {
                c.g.setColor(new Color(0x9bd6c0));
                c.g.fillRect(x, 396, 14, 34);
            }
            c.g.setColor(INK);
            c.g.fillOval(x + 3, 409, 8, 8);
        }
        c.g.setColor(INK);
        c.g.fillRect(116 + (caret - first) * 14, 396, 2, 34);
    }
}
