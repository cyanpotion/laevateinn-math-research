package com.xenoamess.cyan_potion.laevateinn.window;

import java.awt.EventQueue;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class EditorToolsTest {
    @Test void undoAndRedoRestoreAMultilinePasteAtomicallyAndStayLocalToTheDialog() throws Exception {
        EventQueue.invokeAndWait(() -> {
            String before = "% 保留首行\nLemma 𝑥\nProof.\n";
            String after = "Proposition α\nNew proof.\n";
            var text = new JTextArea(before);
            var prompt = TextEditor.prompt(text);
            int ctrl = InputEvent.CTRL_DOWN_MASK;
            var controls = (JPanel) ((Object[]) prompt.getMessage())[3];
            var undo = (JButton) controls.getComponent(0);
            var redo = (JButton) controls.getComponent(1);
            assertFalse(undo.isEnabled());
            text.select(before.indexOf("Lemma"), before.length());
            assertTrue(text.getTransferHandler().importData(text, new StringSelection(after)));
            assertEquals("% 保留首行\n" + after, text.getText());
            assertTrue(undo.isEnabled());
            shortcut(text, KeyEvent.VK_Z, ctrl);
            assertEquals(before, text.getText());
            assertFalse(undo.isEnabled());
            assertTrue(redo.isEnabled());
            shortcut(text, KeyEvent.VK_Z, ctrl | InputEvent.SHIFT_DOWN_MASK);
            assertEquals("% 保留首行\n" + after, text.getText());
            undo.doClick(0);
            shortcut(text, KeyEvent.VK_Y, ctrl);
            assertEquals("% 保留首行\n" + after, text.getText());
            undo.doClick(0);
            text.append("QED");
            shortcut(text, KeyEvent.VK_Y, ctrl);
            assertEquals(before + "QED", text.getText());
            assertFalse(redo.isEnabled());
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());

            var other = new JTextArea();
            var fresh = TextEditor.prompt(other);
            shortcut(other, KeyEvent.VK_Z, ctrl);
            assertEquals("", other.getText());
            other.append("新稿");
            shortcut(other, KeyEvent.VK_Z, ctrl);
            assertFalse(((JButton) fresh.getOptions()[0]).isEnabled());
            shortcut(other, KeyEvent.VK_ENTER, ctrl);
            assertSame(JOptionPane.UNINITIALIZED_VALUE, fresh.getValue());
        });
    }

    @Test void lineJumpAccountsForTheVersionHeaderWithoutEditingOrSubmittingTheForm() throws Exception {
        EventQueue.invokeAndWait(() -> {
            String form = "% 首行不写入文件\n" + "A long wrapped line 𝑥 ".repeat(100) + "\n\\label{a}\n";
            var text = new JTextArea(form);
            var prompt = TextEditor.prompt(text);
            Object[] rows = (Object[]) prompt.getMessage();
            var controls = (JPanel) rows[3];
            var number = (JTextField) controls.getComponent(3);
            var go = (JButton) controls.getComponent(4);
            var skipHeader = (JCheckBox) controls.getComponent(5);
            number.setText("2");
            shortcut(text, KeyEvent.VK_G, InputEvent.CTRL_DOWN_MASK);
            assertEquals("2", number.getSelectedText());
            number.postActionEvent();
            assertEquals(form.indexOf("A long"), text.getCaretPosition());
            skipHeader.doClick(0);
            go.doClick(0);
            assertEquals(form.indexOf("\\label"), text.getCaretPosition());
            assertTrue(((JLabel) rows[2]).getText().contains("正文第 2 行"));
            for (String invalid : new String[]{"", "-1", "0", "4", "9999999999999", "abc"}) {
                number.setText(invalid);
                number.postActionEvent();
                assertTrue(((JLabel) rows[1]).getText().contains("1 至 3"));
                assertEquals(form.indexOf("\\label"), text.getCaretPosition());
            }
            number.setText("3");
            number.postActionEvent();
            assertEquals(form.length(), text.getCaretPosition());
            assertEquals(form, text.getText());
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
        });
    }

    private static void shortcut(JTextArea text, int code, int modifiers) {
        Object key = text.getInputMap().get(KeyStroke.getKeyStroke(code, modifiers));
        text.getActionMap().get(key).actionPerformed(new ActionEvent(text, ActionEvent.ACTION_PERFORMED, ""));
    }
}
