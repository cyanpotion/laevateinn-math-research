package com.xenoamess.cyan_potion.laevateinn.window;

import java.awt.EventQueue;
import java.util.function.Consumer;
import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;

/** Non-blocking multiline editor with the desktop input method and clipboard. */
public final class TextEditor implements AutoCloseable {
    private final Consumer<Runnable> gameQueue;
    private boolean editing;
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
        if (editing) return;
        editing = true;
        EventQueue.invokeLater(() -> {
            try {
                String result = edit(title, initialText);
                gameQueue.accept(() -> {
                    editing = false;
                    if (result != null) onAccept.accept(result);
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
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setFont(text.getFont().deriveFont(17f));
        var pane = new JOptionPane(new JScrollPane(text), JOptionPane.PLAIN_MESSAGE,
                JOptionPane.OK_CANCEL_OPTION, null, new String[]{"确认", "取消"}, "确认");
        dialog = pane.createDialog(null, title);
        try {
            dialog.setResizable(true);
            EventQueue.invokeLater(text::requestFocusInWindow);
            dialog.setVisible(true);
            return "确认".equals(pane.getValue()) ? text.getText() : null;
        } finally {
            dialog.dispose();
            dialog = null;
        }
    }

    /** Dismisses a pending editor when the engine window closes. */
    @Override public void close() {
        if (editing) EventQueue.invokeLater(() -> {
            if (dialog != null) dialog.dispose();
        });
    }
}
