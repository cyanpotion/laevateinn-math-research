package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;

import java.awt.Color;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.lwjgl.glfw.GLFW.*;

/** One native-only canvas prompt. No text model, secret export, history or automatic submit. */
final class ZenodoCredentialDialog implements AutoCloseable {
    enum Choice { SAVE, TEST, CLEAR, CANCEL }

    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x89531e),
            MUTED = new Color(0x51645b), RULE = new Color(0xcfb985), ALERT = new Color(0x963f2a);
    private final Site site;
    private final String label;
    private final boolean configured;
    private final StudioSecretField field;
    private final Consumer<String> copyAddress;
    private String guidance = "";
    private final char[] input = new char[ZenodoCredentials.MAX_LENGTH];
    private String error = "";
    private volatile Choice choice;
    private char[] password;

    ZenodoCredentialDialog(Site site, String label, boolean configured) {
        this(site, label, configured, StudioSecretField::clipboard);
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
        this.field = new StudioSecretField(input, paste);
    }

    int scope() { return choice == null ? field.scope : 0; }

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

    synchronized void type(String text) {
        if (choice != null || text == null || text.isEmpty()) return;
        field.type(text);
        error = errorMessage();
    }

    synchronized void key(int key, int mods) {
        if (choice != null || (mods & GLFW_MOD_ALT) != 0) return;
        if (key == GLFW_KEY_ESCAPE) finish(Choice.CANCEL);
        else {
            boolean editing = !field.empty() || field.error() != StudioSecretField.Error.NONE;
            field.key(key, mods);
            if (editing || !field.empty() || field.error() != StudioSecretField.Error.NONE) error = errorMessage();
        }
    }

    private String errorMessage() {
        return switch (field.error()) {
            case INVALID -> "未插入内容。请检查令牌是否含有空格、换行或无效字符。";
            case TOO_LONG -> "未插入内容。令牌最多可输入 " + input.length + " 个字符。";
            case PASTE -> "无法粘贴，请核对剪贴板中的文字。";
            case NONE -> "";
        };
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
            case "secret_input" -> field.end();
            case "secret_cancel" -> finish(Choice.CANCEL);
            case "secret_clear" -> { if (configured) finish(Choice.CLEAR); }
            case "secret_save", "secret_test" -> {
                if (!error.isEmpty()) return;
                if (field.empty()) {
                    error = "请输入本站的个人访问令牌。";
                    return;
                }
                password = field.copy();
                finish(id.equals("secret_test") ? Choice.TEST : Choice.SAVE);
            }
        }
    }

    private void finish(Choice selected) {
        field.close();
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
        field.paint(c, "secret_input", 382, "在此输入或粘贴令牌", !error.isEmpty());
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
}
