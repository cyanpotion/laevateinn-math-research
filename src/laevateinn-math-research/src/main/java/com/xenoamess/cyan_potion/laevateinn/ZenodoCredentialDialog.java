package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPasswordField;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;

/** A one-shot native password prompt. No game input callbacks, editable text buffer or token preview. */
final class ZenodoCredentialDialog implements AutoCloseable {
    enum Choice { SAVE, TEST, CLEAR, CANCEL }

    private volatile boolean closed;
    private JDialog dialog; // EDT only
    private Choice choice = Choice.CANCEL;
    private char[] password;

    Choice ask(Site site, String label, boolean configured) throws IOException {
        if (GraphicsEnvironment.isHeadless() || EventQueue.isDispatchThread()) {
            throw new IOException("请从本机桌面打开 Zenodo 令牌设置。");
        }
        try {
            EventQueue.invokeAndWait(() -> display(site, label, configured));
            return choice;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("已中止 Zenodo 令牌设置。");
        } catch (InvocationTargetException | RuntimeException failure) {
            throw new IOException("无法打开 Zenodo 令牌设置窗口。");
        }
    }

    static JPasswordField input() {
        var field = new JPasswordField(34) {
            // Retain the native paste action. Do not export the selection to the clipboard.
            @Override public void copy() { }
            @Override public void cut() { }
        };
        field.setEchoChar('\u25cf');
        field.setDragEnabled(false);
        field.enableInputMethods(false);
        field.getAccessibleContext().setAccessibleName("Zenodo 个人访问令牌");
        return field;
    }

    static JOptionPane prompt(JPasswordField field, Site site, String label, boolean configured) {
        var destination = site == Site.PRODUCTION ? "正式站  zenodo.org" : "沙盒  sandbox.zenodo.org";
        var hint = new JLabel(configured ? "已设置。输入新令牌可替换，留空不会清除。" : "请输入本站的个人访问令牌。");
        hint.setLabelFor(field);
        var save = new JButton("仅保存");
        var test = new JButton("测试并保存");
        var clear = new JButton("清除本机令牌");
        var cancel = new JButton("取消");
        var rows = new Object[]{"Zenodo " + destination + "    本机账号 " + label,
                "仅本次游戏会话可用。请核对账号与站点，沙盒和正式站的令牌分别设置。",
                hint, field, "测试将向上方站点请求草稿列表，不上传或公开论文。",
                "发布需要 deposit:write 和 deposit:actions 权限。"};
        var pane = new JOptionPane(rows, JOptionPane.PLAIN_MESSAGE, JOptionPane.DEFAULT_OPTION,
                null, new Object[]{save, test, clear, cancel}, null) {
            @Override public void selectInitialValue() { field.requestFocusInWindow(); }
        };
        save.addActionListener(e -> pane.setValue(Choice.SAVE));
        test.addActionListener(e -> pane.setValue(Choice.TEST));
        clear.setEnabled(configured);
        clear.addActionListener(e -> pane.setValue(Choice.CLEAR));
        cancel.addActionListener(e -> pane.setValue(Choice.CANCEL));
        return pane;
    }

    private void display(Site site, String label, boolean configured) {
        if (closed) return;
        var field = input();
        var pane = prompt(field, site, label, configured);
        dialog = pane.createDialog(null, "Zenodo 个人访问令牌");
        try {
            dialog.getRootPane().setDefaultButton(null);
            if (!closed) dialog.setVisible(true);
            synchronized (this) {
                if (closed || !(pane.getValue() instanceof Choice answer)) return;
                if (answer == Choice.SAVE || answer == Choice.TEST) password = field.getPassword();
                choice = answer;
            }
        } finally {
            field.setText("");
            dialog.dispose();
            dialog = null;
        }
    }

    synchronized char[] takePassword() {
        var result = password;
        password = null;
        return result;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (password != null) Arrays.fill(password, '\0');
        password = null;
        // The worker may have been interrupted while the EDT was still in its modal event loop.
        if (!GraphicsEnvironment.isHeadless()) EventQueue.invokeLater(() -> {
            if (dialog != null) dialog.dispose();
        });
    }
}
