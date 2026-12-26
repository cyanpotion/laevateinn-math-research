package com.xenoamess.cyan_potion.laevateinn.window;

import java.awt.EventQueue;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/** Non-blocking multiline editor with the desktop input method and clipboard. */
public final class TextEditor implements AutoCloseable {
    private final Consumer<Runnable> gameQueue;
    private boolean editing;
    private boolean closed;
    private JDialog dialog; // Swing thread only

    TextEditor(Consumer<Runnable> gameQueue) {
        this.gameQueue = gameQueue;
    }

    /**
     * Opens one editor at a time. The game loop continues while the player edits.
     *
     * @param title dialog caption
     * @param initialText current editable value
     * @param onAccept runs on the game thread only when the player confirms
     */
    public void request(String title, String initialText, Consumer<String> onAccept) {
        if (editing || closed) return;
        editing = true;
        EventQueue.invokeLater(() -> {
            try {
                String result = edit(title, initialText);
                gameQueue.accept(() -> {
                    editing = false;
                    if (!closed && result != null) onAccept.accept(result);
                });
            } catch (RuntimeException failure) {
                gameQueue.accept(() -> editing = false);
                System.err.println("无法打开文本编辑器。");
            }
        });
    }

    boolean editing() {
        return editing;
    }

    private String edit(String title, String initialText) {
        var text = new JTextArea(initialText, 12, 44);
        var pane = prompt(text);
        dialog = pane.createDialog(null, title);
        try {
            dialog.setResizable(true);
            dialog.getRootPane().setDefaultButton(null);
            dialog.setVisible(true);
            return Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue()) ? text.getText() : null;
        } finally {
            dialog.dispose();
            dialog = null;
        }
    }

    static JOptionPane prompt(JTextArea text) {
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setFont(text.getFont().deriveFont(17f));
        String guidance = "Enter 换行，Esc 取消。请核对完整内容后再确认。";
        var hint = new JLabel(guidance);
        var confirm = new JButton("确认");
        var cancel = new JButton("取消");
        var pane = new JOptionPane(new Object[]{new JScrollPane(text), hint}, JOptionPane.PLAIN_MESSAGE,
                JOptionPane.OK_CANCEL_OPTION, null, new Object[]{confirm, cancel}, null) {
            @Override public void selectInitialValue() {
                // JOptionPane otherwise takes focus back for its first button on window activation.
                text.requestFocusInWindow();
            }
        };
        boolean canClear = text.getDocument().getLength() > 0;
        confirm.setEnabled(canClear);
        text.getDocument().addDocumentListener(new DocumentListener() {
            private void update() {
                boolean empty = text.getDocument().getLength() == 0;
                // Some preferences explicitly support clearing a previously populated field.
                confirm.setText(empty && canClear ? "确认清空" : "确认");
                confirm.setEnabled(!empty || canClear);
                hint.setText(guidance);
            }

            @Override public void insertUpdate(DocumentEvent e) { update(); }
            @Override public void removeUpdate(DocumentEvent e) { update(); }
            @Override public void changedUpdate(DocumentEvent e) { update(); }
        });
        confirm.addActionListener(event -> {
            String value = text.getText();
            if (value.indexOf(0) >= 0 || value.codePoints().anyMatch(cp -> Character.getType(cp) == Character.SURROGATE)) {
                hint.setText("内容中有无效字符，请检查粘贴的文字。");
                text.requestFocusInWindow();
                return;
            }
            if (!value.isEmpty() && value.codePoints().allMatch(cp -> Character.isWhitespace(cp)
                    || Character.isSpaceChar(cp) || Character.getType(cp) == Character.FORMAT)) {
                hint.setText("内容只有空白，请补充文字或取消。");
                text.requestFocusInWindow();
                return;
            }
            pane.setValue(JOptionPane.OK_OPTION);
        });
        cancel.addActionListener(event -> pane.setValue(JOptionPane.CANCEL_OPTION));
        return pane;
    }

    /** Dismisses a pending editor when the engine window closes. */
    @Override public void close() {
        closed = true;
        if (editing) EventQueue.invokeLater(() -> {
            if (dialog != null) dialog.dispose();
        });
    }
}
