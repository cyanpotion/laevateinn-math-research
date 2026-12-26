package com.xenoamess.cyan_potion.laevateinn.window;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import javax.swing.undo.CompoundEdit;
import javax.swing.undo.UndoManager;

/** Only edits made since this prompt opened belong to its history. */
final class EditorHistory extends DocumentFilter {
    private final UndoManager history = new UndoManager();
    private final JButton undo = new JButton("撤销 Ctrl+Z");
    private final JButton redo = new JButton("重做 Ctrl+Y");
    private CompoundEdit replacement;

    EditorHistory(JTextArea text, JPanel controls) {
        var doc = text.getDocument();
        if (doc instanceof AbstractDocument plain && plain.getDocumentFilter() == null) {
            plain.setDocumentFilter(this);
        }
        doc.addUndoableEditListener(event -> {
            if (replacement != null) replacement.addEdit(event.getEdit());
            else {
                history.addEdit(event.getEdit());
                refresh();
            }
        });
        undo.addActionListener(event -> {
            if (history.canUndo()) history.undo();
            refresh();
            text.requestFocusInWindow();
        });
        redo.addActionListener(event -> {
            if (history.canRedo()) history.redo();
            refresh();
            text.requestFocusInWindow();
        });
        controls.add(undo);
        controls.add(redo);
        TextEditor.bind(text, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK, undo);
        TextEditor.bind(text, KeyEvent.VK_Y, InputEvent.CTRL_DOWN_MASK, redo);
        TextEditor.bind(text, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK, redo);
        refresh();
    }

    @Override public void replace(FilterBypass bypass, int offset, int length, String value, AttributeSet attrs)
            throws BadLocationException {
        if (length == 0 || value == null || value.isEmpty()) {
            super.replace(bypass, offset, length, value, attrs);
            return;
        }
        // Swing reports removal and insertion separately. Undoing a paste must restore the selection in one step.
        var edit = new CompoundEdit();
        replacement = edit;
        try {
            super.replace(bypass, offset, length, value, attrs);
        } finally {
            replacement = null;
            edit.end();
            if (edit.isSignificant()) history.addEdit(edit);
            refresh();
        }
    }

    private void refresh() {
        undo.setEnabled(history.canUndo());
        redo.setEnabled(history.canRedo());
    }
}
