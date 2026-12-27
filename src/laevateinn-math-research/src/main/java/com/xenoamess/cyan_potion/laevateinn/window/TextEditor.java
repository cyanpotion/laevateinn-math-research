package com.xenoamess.cyan_potion.laevateinn.window;

import java.awt.EventQueue;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/** Non-blocking multiline editor with the desktop input method and clipboard. */
public final class TextEditor implements AutoCloseable {
    private static final String CONTINUE = "继续运行";
    private static final String EXIT = "退出游戏";
    private final Consumer<Runnable> gameQueue;
    private boolean editing;
    private boolean confirmingExit;
    private Runnable waitingForm;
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
        // A local preflight may finish while the exit warning is visible. Keep its preview
        // until the player decides to continue, without accepting or sending it.
        if (confirmingExit && !closed && waitingForm == null) {
            waitingForm = () -> request(title, initialText, onAccept);
            return;
        }
        open(() -> {
            String result = edit(title, initialText);
            return result == null ? null : () -> onAccept.accept(result);
        });
    }

    // Both the tray and the window close button enter on the game thread. A second request
    // raises the existing form, even if background work finished while it was open.
    boolean deferExit(boolean busy, Runnable exit) {
        if (closed) return true;
        if (editing) {
            reveal();
            return true;
        }
        if (!busy) return false;
        confirmingExit = true;
        open(() -> {
            var pane = exitPrompt();
            dialog = pane.createDialog(null, "确认退出研究室");
            try {
                dialog.setVisible(true);
                return EXIT.equals(pane.getValue()) ? exit : null;
            } finally {
                dialog.dispose();
                dialog = null;
            }
        });
        return true;
    }

    static JOptionPane exitPrompt() {
        String message = "仍有任务正在运行。最小化窗口可让研究继续。\n"
                + "退出会中断本机任务，尚未收到的回复可能丢失。\n"
                + "已发出的请求可能仍在处理。重启后请先核对进度。";
        return new JOptionPane(message, JOptionPane.WARNING_MESSAGE, JOptionPane.DEFAULT_OPTION,
                null, new Object[]{CONTINUE, EXIT}, CONTINUE);
    }

    private void open(Supplier<Runnable> prompt) {
        if (editing || closed) return;
        editing = true;
        EventQueue.invokeLater(() -> {
            try {
                Runnable accepted = prompt.get();
                gameQueue.accept(() -> finish(accepted));
            } catch (RuntimeException failure) {
                gameQueue.accept(() -> finish(null));
                System.err.println("无法打开研究室对话框，本次操作已取消。");
            }
        });
    }

    private void finish(Runnable accepted) {
        editing = false;
        confirmingExit = false;
        Runnable form = waitingForm;
        waitingForm = null;
        if (closed) return;
        if (accepted != null) accepted.run();
        else if (form != null) form.run();
    }

    boolean editing() {
        return editing;
    }

    void reveal() {
        EventQueue.invokeLater(() -> {
            if (dialog != null && dialog.isShowing()) {
                dialog.toFront();
                dialog.requestFocus();
            }
        });
    }

    private String edit(String title, String initialText) {
        var text = new JTextArea(initialText, 12, 44);
        var pane = prompt(title, text);
        dialog = pane.createDialog(null, title);
        try {
            // The pane decides whether a window-close request may discard the current buffer.
            dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            dialog.setResizable(true);
            var bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            dialog.setSize(Math.min(dialog.getWidth(), bounds.width), Math.min(dialog.getHeight(), bounds.height));
            dialog.setLocationRelativeTo(null);
            dialog.getRootPane().setDefaultButton(null);
            dialog.setVisible(true);
            return acceptedText(pane, text);
        } finally {
            dialog.dispose();
            dialog = null;
        }
    }

    static String acceptedText(JOptionPane pane, JTextArea text) {
        return Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue()) ? text.getText() : null;
    }

    // The platform can truncate its title bar before the destination and search notice.
    // Keep the full caption in its own plain, read-only view, outside the outgoing document.
    private static JScrollPane notice(String title, JTextArea editor) {
        var caption = new JTextArea(title);
        caption.setEditable(false);
        caption.setFont(editor.getFont().deriveFont(15f));
        caption.setLineWrap(true);
        caption.setWrapStyleWord(true);
        caption.setCaretPosition(0);
        caption.setOpaque(false);
        var view = new JScrollPane(caption, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        view.setBorder(null);
        view.setOpaque(false);
        view.getViewport().setOpaque(false);
        int width = Math.max(360, editor.getPreferredScrollableViewportSize().width);
        caption.setSize(width, Short.MAX_VALUE);
        int height = Math.min(caption.getPreferredSize().height, 5 * caption.getFontMetrics(caption.getFont()).getHeight());
        view.setPreferredSize(new java.awt.Dimension(width, height));
        return view;
    }

    static JOptionPane prompt(JTextArea text) {
        return prompt("", text);
    }

    static JOptionPane prompt(String title, JTextArea text) {
        // Start at the binding and instructions even when the initial sheet spans many screens.
        text.setRows(Math.clamp(text.getLineCount() + 1, 12, 22));
        text.setCaretPosition(0);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setFont(text.getFont().deriveFont(17f));
        String guidance = "Enter 换行，Ctrl+Enter 确认，Esc 取消。请核对全文。";
        var hint = new JLabel(guidance);
        var position = new JLabel();
        var skipHeader = new JCheckBox("行号略过首行");
        Runnable refreshPosition = () -> updatePosition(text, position, skipHeader.isSelected());
        refreshPosition.run();
        text.addCaretListener(event -> refreshPosition.run());
        skipHeader.addItemListener(event -> refreshPosition.run());
        var controls = new JPanel(new FlowLayout(FlowLayout.LEADING, 5, 0));
        new EditorHistory(text, controls);
        addLineJump(text, controls, skipHeader, hint, guidance);
        var confirm = new JButton("确认");
        var cancel = new JButton("取消");
        String initial = text.getText();
        var editor = new JScrollPane(text);
        Object[] rows = title == null || title.isBlank()
                ? new Object[]{editor, hint, position, controls}
                : new Object[]{notice(title, text), editor, hint, position, controls};
        var pane = new JOptionPane(rows, JOptionPane.PLAIN_MESSAGE,
                JOptionPane.OK_CANCEL_OPTION, null, new Object[]{confirm, cancel}, null) {
            @Override public void selectInitialValue() {
                // JOptionPane otherwise takes focus back for its first button on window activation.
                text.requestFocusInWindow();
            }

            @Override public void setValue(Object value) {
                // Swing sends null for the title-bar close button and CLOSED_OPTION for Escape.
                if (value == null || Integer.valueOf(CLOSED_OPTION).equals(value)) {
                    if (!initial.equals(text.getText())) {
                        hint.setText("有未确认的修改。继续编辑，或点「放弃修改」退出。");
                        cancel.setText("放弃修改");
                        text.requestFocusInWindow();
                        return;
                    }
                    value = CANCEL_OPTION;
                }
                super.setValue(value);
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
                cancel.setText("取消");
                hint.setText(guidance);
                refreshPosition.run();
            }

            @Override public void insertUpdate(DocumentEvent e) { update(); }
            @Override public void removeUpdate(DocumentEvent e) { update(); }
            @Override public void changedUpdate(DocumentEvent e) { update(); }
        });
        confirm.addActionListener(event -> {
            String value = text.getText();
            boolean blank = !value.isEmpty();
            for (int offset = 0; offset < value.length();) {
                int cp = value.codePointAt(offset);
                if (Character.getType(cp) == Character.SURROGATE
                        || Character.isISOControl(cp) && cp != '\t' && cp != '\n' && cp != '\r') {
                    int line = text.getDocument().getDefaultRootElement().getElementIndex(offset) + 1;
                    hint.setText("第 " + line + " 行有无效字符。请替换选中的字符，再确认。");
                    text.requestFocusInWindow();
                    text.select(offset, offset + 1);
                    return;
                }
                blank &= Character.isWhitespace(cp) || Character.isSpaceChar(cp)
                        || Character.getType(cp) == Character.FORMAT;
                offset += Character.charCount(cp);
            }
            if (blank) {
                hint.setText("内容只有空白，请补充文字或取消。");
                text.requestFocusInWindow();
                return;
            }
            pane.setValue(JOptionPane.OK_OPTION);
        });
        bind(text, KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK, confirm);
        cancel.addActionListener(event -> pane.setValue(JOptionPane.CANCEL_OPTION));
        return pane;
    }

    static void bind(JTextArea text, int key, int modifiers, JButton button) {
        var stroke = KeyStroke.getKeyStroke(key, modifiers);
        text.getInputMap().put(stroke, stroke);
        text.getActionMap().put(stroke, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                if (button.isEnabled()) button.doClick(0);
            }
        });
    }

    private static void addLineJump(JTextArea text, JPanel controls, JCheckBox skipHeader,
                                    JLabel hint, String guidance) {
        var number = new JTextField(6);
        var label = new JLabel("行号 Ctrl+G");
        label.setLabelFor(number);
        var go = new JButton("跳转");
        controls.add(label);
        controls.add(number);
        controls.add(go);
        controls.add(skipHeader);
        var focus = KeyStroke.getKeyStroke(KeyEvent.VK_G, InputEvent.CTRL_DOWN_MASK);
        text.getInputMap().put(focus, focus);
        text.getActionMap().put(focus, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                number.requestFocusInWindow();
                number.selectAll();
            }
        });
        number.addActionListener(event -> go.doClick(0));
        go.addActionListener(event -> {
            var lines = text.getDocument().getDefaultRootElement();
            int first = skipHeader.isSelected() ? 1 : 0;
            int count = lines.getElementCount() - first;
            int line;
            try {
                line = Integer.parseInt(number.getText().strip());
            } catch (NumberFormatException invalid) {
                line = 0;
            }
            if (line < 1 || line > count) {
                hint.setText(count == 0 ? "首行下方暂无内容。" : "请输入 1 至 " + count + " 的行号。");
                number.requestFocusInWindow();
                number.selectAll();
                return;
            }
            hint.setText(guidance);
            text.requestFocusInWindow();
            text.setCaretPosition(lines.getElement(line - 1 + first).getStartOffset());
        });
    }

    private static void updatePosition(JTextArea text, JLabel label, boolean skipHeader) {
        var lines = text.getDocument().getDefaultRootElement();
        int index = lines.getElementIndex(text.getCaretPosition());
        String value = "第 " + (index + 1) + " 行，共 " + lines.getElementCount() + " 行";
        if (skipHeader) value += index == 0 ? "  ·  首行" : "  ·  正文第 " + index + " 行";
        label.setText(value);
    }

    /** Dismisses a pending editor when the engine window closes. */
    @Override public void close() {
        closed = true;
        waitingForm = null;
        if (editing) EventQueue.invokeLater(() -> {
            if (dialog != null) dialog.dispose();
        });
    }
}
