package com.xenoamess.cyan_potion.laevateinn.window;

import java.awt.EventQueue;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class TextEditorTest {
    @Test void longAccountAndConsentNoticeWrapSeparatelyFromTheOnlyTextBeingSent() throws Exception {
        EventQueue.invokeAndWait(() -> {
            String title = "仅本次 · 账号「" + "数学研究".repeat(22)
                    + "」 · 发送框内内容和本步公共规范至 ChatGPT  ·  开题会联网检索，确认前可删改";
            var text = new JTextArea("原稿", 12, 44);
            var prompt = TextEditor.prompt(title, text);
            assertTrue(prompt.getPreferredSize().width < 1024);
            Object[] rows = (Object[]) prompt.getMessage();
            var scroll = (JScrollPane) rows[0];
            var caption = (JTextArea) scroll.getViewport().getView();
            assertEquals(title, caption.getText());
            assertFalse(caption.isEditable());
            assertTrue(caption.getLineWrap());
            assertEquals(0, caption.getCaretPosition());
            assertNotSame(text.getDocument(), caption.getDocument());
            scroll.setSize(scroll.getPreferredSize());
            scroll.doLayout();
            scroll.getViewport().doLayout();
            assertTrue(caption.getHeight() > caption.getFontMetrics(caption.getFont()).getHeight());
            assertFalse(scroll.getHorizontalScrollBar().isVisible());
            assertFalse(scroll.getVerticalScrollBar().isVisible());
            assertNull(TextEditor.acceptedText(prompt, text));
            text.setText("  仅发送这一行。  ");
            shortcut(text, InputEvent.CTRL_DOWN_MASK);
            assertEquals("  仅发送这一行。  ", TextEditor.acceptedText(prompt, text));
            assertEquals(title, caption.getText());
        });
    }

    @Test void closingOrEscapingAnEditedFormKeepsTextAndSelectionUntilExplicitDiscard() throws Exception {
        EventQueue.invokeAndWait(() -> {
            var text = new JTextArea("旧稿");
            var prompt = TextEditor.prompt(text);
            var cancel = (JButton) prompt.getOptions()[1];
            text.append("\n尚未保存的修订");
            text.select(3, 5);
            prompt.setValue(null);
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
            assertEquals("尚未", text.getSelectedText());
            assertEquals("放弃修改", cancel.getText());
            prompt.setValue(JOptionPane.CLOSED_OPTION);
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
            assertEquals("旧稿\n尚未保存的修订", text.getText());
            text.append("。");
            assertEquals("取消", cancel.getText());
            prompt.setValue(null);
            cancel.doClick(0);
            assertEquals(JOptionPane.CANCEL_OPTION, prompt.getValue());
        });
    }

    @Test void unmodifiedOrRevertedFormClosesWithoutAcceptingItsContents() throws Exception {
        EventQueue.invokeAndWait(() -> {
            var text = new JTextArea("初始稿件");
            var prompt = TextEditor.prompt(text);
            text.setText("");
            prompt.setValue(JOptionPane.CLOSED_OPTION);
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
            text.setText("初始稿件");
            prompt.setValue(null);
            assertEquals(JOptionPane.CANCEL_OPTION, prompt.getValue());
            var blank = TextEditor.prompt(new JTextArea());
            blank.setValue(JOptionPane.CLOSED_OPTION);
            assertEquals(JOptionPane.CANCEL_OPTION, blank.getValue());
        });
    }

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

    @Test void longFormStartsAtInstructionsAndReportsActualLineAcrossWrappedRows() throws Exception {
        EventQueue.invokeAndWait(() -> {
            String form = "保留首行\n" + "评分依据与复核说明".repeat(60) + "\n" + "意见=\n".repeat(80);
            var text = new JTextArea(form);
            text.setCaretPosition(form.length());
            var prompt = TextEditor.prompt(text);
            assertEquals(0, text.getCaretPosition());
            assertTrue(text.getRows() > 12 && text.getRows() < text.getLineCount());
            Object[] labels = (Object[]) prompt.getMessage();
            assertTrue(((JLabel) labels[1]).getText().contains("Ctrl+Enter"));
            var position = (JLabel) labels[2];
            assertEquals("第 1 行，共 83 行", position.getText());
            text.setCaretPosition(form.indexOf("意见="));
            assertEquals("第 3 行，共 83 行", position.getText());
            text.setCaretPosition(form.length());
            shortcut(text, 0);
            assertEquals(form + "\n", text.getText());
            assertEquals("第 84 行，共 84 行", position.getText());
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
            shortcut(text, InputEvent.CTRL_DOWN_MASK);
            assertEquals(JOptionPane.OK_OPTION, prompt.getValue());
            assertEquals(form + "\n", text.getText());
        });
    }

    @Test void shortcutHonoursDisabledConfirmationAndSelectsInvalidInputWithoutLosingTheForm() throws Exception {
        EventQueue.invokeAndWait(() -> {
            var text = new JTextArea();
            var prompt = TextEditor.prompt(text);
            var hint = (JLabel) ((Object[]) prompt.getMessage())[1];
            shortcut(text, InputEvent.CTRL_DOWN_MASK);
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
            text.setText("  \n\t");
            shortcut(text, InputEvent.CTRL_DOWN_MASK);
            assertTrue(hint.getText().contains("空白"));
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
            String first = "定理 𝑥\n" + "定位依据\n".repeat(50);
            text.setText(first + "复核\u001b结果");
            shortcut(text, InputEvent.CTRL_DOWN_MASK);
            assertSame(JOptionPane.UNINITIALIZED_VALUE, prompt.getValue());
            assertTrue(hint.getText().contains("第 52 行"));
            assertEquals("\u001b", text.getSelectedText());
            text.replaceSelection("的");
            assertTrue(hint.getText().contains("Ctrl+Enter"));
            shortcut(text, InputEvent.CTRL_DOWN_MASK);
            assertEquals(JOptionPane.OK_OPTION, prompt.getValue());
            assertEquals(first + "复核的结果", text.getText());
        });
    }

    private static void shortcut(JTextArea text, int modifiers) {
        Object key = text.getInputMap().get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, modifiers));
        text.getActionMap().get(key).actionPerformed(new ActionEvent(text, ActionEvent.ACTION_PERFORMED, ""));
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
