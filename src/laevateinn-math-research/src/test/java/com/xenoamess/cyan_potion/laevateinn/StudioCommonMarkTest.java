package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

final class StudioCommonMarkTest {
    private final StudioCanvas canvas = new StudioCanvas();

    StudioCommonMarkTest() throws IOException {}

    private StudioChatMarkdown layout(String source) {
        return StudioCommonMark.layout(canvas, source, 560);
    }

    private static String text(StudioChatMarkdown message) {
        return message.slice(0, message.offsetAt(0, message.height()));
    }

    private int[] pixels(String source) {
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setBackground(new java.awt.Color(0, true));
            canvas.g.clearRect(0, 0, 560, 240);
            layout(source).paint(canvas, 0, 0);
            return canvas.frame.getRGB(0, 0, 560, 240, null, 0, 560);
        } finally {
            canvas.g.dispose();
            canvas.g = null;
        }
    }

    @Test void emptyStreamHeadingBreaksAndSetextTitlesUseTheSameSelectableRows() {
        assertEquals("", text(layout("")));
        assertTrue(layout(" \r\n \n").height() > 0);
        assertArrayEquals(pixels("# 研究问题"), pixels("研究问题\r\n======"));
        assertTrue(layout("# 研究问题").height() > layout("研究问题").height());
        var message = layout("## 甲 ##\r\n乙  \r丙\u2028丁\u2029\n***\n\n###### 戊");
        assertEquals("甲\n乙\n丙\n丁\n\n────────\n\n戊", text(message));
        assertNull(canvas.g);
    }

    @Test void nestedTasksAndNumberedListsKeepTheirOwnCountersAndContinuationLines() {
        // A non-1 ordered list needs a block boundary before its first item.
        String source = "3) 第一步\n   - [X] **完成**\n   - [ ] 待查\n     补充\n\n"
                + "     8. 子项\n     8. 还有一项\n3) 第二步\n\n   同一项的第二段\n\n4) 最后";
        assertEquals("3) 第一步\n[x] 完成\n[ ] 待查\n补充\n\n8. 子项\n9. 还有一项\n4) 第二步\n\n同一项的第二段\n\n5) 最后",
                text(layout(source)));
        assertEquals("1. [x] 确认\n2. [ ] 继续", text(layout("1. [x] 确认\n1. [ ] 继续")));
        assertEquals("•\n• 继续", text(layout("-\n- 继续")));
    }

    @Test void quoteAndListMarkersStayAtTheStartOfTheirOwnBlocks() {
        String source = "> 提问\n> 下一行\n>\n> > **转述**\n> > - 证明\n> > - 检查\n\n收束";
        assertEquals("│ 提问\n下一行\n\n│ 转述\n• 证明\n• 检查\n\n收束", text(layout(source)));
        assertEquals("│ │ 两层\n\n• │ 引言", text(layout("> > 两层\n\n- > 引言")));
        assertEquals("│", text(layout(">")));
        assertFalse(Arrays.equals(pixels("- 外\n  - 内"), pixels("- 外\n- 内")));
    }

    @Test void explicitContinuationsStayAlignedWithTheBodyOfWideListLabels() {
        String first = "123456) 证明";
        var paragraph = layout(first + "\n证明");
        // 50 pixels lies inside the number. On the second line it must still be in the gutter.
        assertEquals(first.length() + 1, paragraph.offsetAt(50, paragraph.height() - 1));
        assertEquals(first + "\n证明", text(paragraph));
    }

    @Test void fencedAndIndentedCodeRemainLiteralEvenWhileStreaming() {
        String body = "  $2 \\times 6$\n\n    **字面**\n\\(x\\)  ";
        assertEquals(body, text(layout("~~~lean\n" + body + "\n~~~")));
        assertArrayEquals(pixels("~~~lean\n" + body + "\n~~~"), pixels("~~~lean\n" + body.replace("    ", "\t")));
        assertEquals("**字面**\n\n$2 \\times 6$", text(layout("    **字面**\n\n    $2 \\times 6$")));
        assertEquals("• a\nb\n• c", text(layout("- ~~~\n  a\n  b\n  ~~~\n- c")));
    }

    @Test void blockHtmlIsInertTextIncludingMarkupTargetsAndEquations() {
        String html = "<div>\n<img src='file:///absent.png'>\n<script>ignored()</script>\n"
                + "<strong>**不加粗**</strong> $2 \\times 6$\n</div>";
        assertEquals(html + "\n\n结尾", text(layout(html + "\n\n**结尾**")));
        assertTrue(Arrays.stream(pixels(html)).anyMatch(pixel -> pixel != 0));
        assertTrue(canvas.controls.isEmpty());
    }

    @Test void gfmBlocksAndInlineExtensionsPreserveParagraphGapsAndCopyableTargets() {
        String source = "前文\n\n| 题目 | 状态 |\n|:---|---:|\n| ~~旧~~ | **新** |\n\n"
                + "[来源][a]\nhttps://example.invalid/path\n\n[a]: https://example.invalid/details";
        assertEquals("前文\n\n题目\t状态\n旧\t新\n\n来源 (https://example.invalid/details)\nhttps://example.invalid/path",
                text(layout(source)));
        assertFalse(Arrays.equals(pixels("~~旧~~"), pixels("旧")));
        assertArrayEquals(pixels("<https://example.invalid>"), pixels("https://example.invalid"));
        assertTrue(canvas.controls.isEmpty());
    }

    @Test void excessiveNestingFallsBackForOnlyThatMessageWithoutDroppingItsTail() {
        String source = "> ".repeat(1200) + "仍可读\n\n末行";
        assertThrows(IllegalArgumentException.class, () -> layout(source));
        StudioMarkdownRenderer renderer = StudioCommonMark::layout;
        var safe = renderer.withFallback();
        assertEquals(source, text(safe.layout(canvas, source, 560)));
        assertEquals("标题", text(safe.layout(canvas, "标题\n====", 560)));
    }
}
