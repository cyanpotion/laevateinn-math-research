package com.xenoamess.cyan_potion.laevateinn.window;

import java.awt.EventQueue;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import javax.swing.JButton;
import javax.swing.JOptionPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class TextEditorTest {
    @Test void largeChinesePasteKeepsBothEndsAndDoesNotAuthorizeSubmission() throws Exception {
        String source = "请核对本次发送的内容。\n" + "第十二行的论证仍需核实，不能省略。\n".repeat(60_000)
                + "最后一行含有 π 和 δ。\n";
        assertTrue(source.length() > 1_000_000);
        EventQueue.invokeAndWait(() -> {
            var text = new JTextArea("初始文本");
            var prompt = TextEditor.prompt(text);
            text.selectAll();
            // Use Swing's paste handler without reading or changing the desktop clipboard.
            assertTrue(text.getTransferHandler().importData(text, new StringSelection(source)));
            assertEquals(source, text.getText());
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
            ((JButton) prompt.getOptions()[0]).doClick(0);
            assertEquals(JOptionPane.OK_OPTION, prompt.getValue());
            assertEquals(source, text.getText());
        });
    }

    @Test void focusAndEnterBelongToTheEditorAndCancelNeverConfirms() throws Exception {
        EventQueue.invokeAndWait(() -> {
            var text = new JTextArea("授权前核对账号和论文范围 𝑥") {
                boolean requested;

                @Override public boolean requestFocusInWindow() {
                    requested = true;
                    return true;
                }
            };
            var prompt = TextEditor.prompt(text);
            prompt.selectInitialValue();
            assertTrue(text.requested);
            text.setCaretPosition(text.getDocument().getLength());
            Object enter = text.getInputMap().get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
            text.getActionMap().get(enter).actionPerformed(new ActionEvent(text, ActionEvent.ACTION_PERFORMED, ""));
            assertEquals("授权前核对账号和论文范围 𝑥\n", text.getText());
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
            ((JButton) prompt.getOptions()[1]).doClick(0);
            assertEquals(JOptionPane.CANCEL_OPTION, prompt.getValue());
        });
    }

    @Test void blankOrBrokenTextCannotBeAcceptedAsANewSubmission() throws Exception {
        EventQueue.invokeAndWait(() -> {
            var text = new JTextArea();
            var prompt = TextEditor.prompt(text);
            var confirm = (JButton) prompt.getOptions()[0];
            assertFalse(confirm.isEnabled());
            for (String value : new String[]{"", "  \n\t", "\u3000\u00a0\u200b\ufeff", "稿件\0后半段", "中\ud800文"}) {
                text.setText(value);
                confirm.doClick(0);
                assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
            }
            text.setText("  本次仅发送这一行。  ");
            confirm.doClick(0);
            assertEquals(JOptionPane.OK_OPTION, prompt.getValue());
            assertEquals("  本次仅发送这一行。  ", text.getText());
        });
    }

    @Test void clearingExistingPreferencesRequiresExplicitConfirmation() throws Exception {
        EventQueue.invokeAndWait(() -> {
            var text = new JTextArea("图论=5");
            var prompt = TextEditor.prompt(text);
            var confirm = (JButton) prompt.getOptions()[0];
            text.setText("");
            assertEquals("确认清空", confirm.getText());
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
            confirm.doClick(0);
            assertEquals(JOptionPane.OK_OPTION, prompt.getValue());
            assertEquals("", text.getText());
        });
    }
}
