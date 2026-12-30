package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Inline;
import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Span;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Node;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.junit.jupiter.api.Test;

import java.awt.font.FontRenderContext;
import java.io.IOException;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Style.*;
import static com.xenoamess.cyan_potion.laevateinn.StudioChatTable.Align.*;
import static org.junit.jupiter.api.Assertions.*;

final class StudioMarkdownTablesTest {
    private static final Parser PARSER = Parser.builder()
            .extensions(List.of(TablesExtension.create(), StrikethroughExtension.create()))
            .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES).build();

    private static StudioChatTable table(String source) {
        var math = StudioMarkdownMath.protect(source);
        Node block = PARSER.parse(math.source()).getFirstChild();
        assertInstanceOf(TableBlock.class, block);
        return StudioMarkdownTables.convert(block, math);
    }

    @Test void headerAloneKeepsInlineStylesDefaultAlignmentAndShortGfmRules() {
        var table = table("| 编号 | **题名** | 中 | 末 |\n| - | :- | :-: | -: |");
        assertEquals(List.of(LEFT, LEFT, CENTER, RIGHT), table.columns());
        assertEquals(1, table.rows().size());
        assertEquals(new Inline("题名", List.of(new Span(0, 2, STRONG))), table.rows().getFirst().get(1));
    }

    @Test void escapedPipesEmptyCellsAndShortRowsRetainTheirGridPositionsAtEveryWidth() {
        var table = table("标题 | 内容 | 状态\n--- | --- | ---\n"
                + "| **甲\\|乙** | `a\\|b` | ~~旧~~ |\n| A || C |\n| B |");
        assertEquals(new Inline("甲|乙", List.of(new Span(0, 3, STRONG))), table.rows().get(1).getFirst());
        assertEquals(new Inline("a|b", List.of(new Span(0, 3, CODE))), table.rows().get(1).get(1));
        assertEquals(new Inline("旧", List.of(new Span(0, 1, STRIKE))), table.rows().get(1).getLast());
        for (int width : List.of(1, 80, 640)) {
            var text = new StringBuilder();
            var bands = table.layout(new FontRenderContext(null, true, false), width, text);
            assertEquals("标题\t内容\t状态\n甲|乙\ta|b\t旧\nA\t\tC\nB\t\t", text.toString());
            assertFalse(bands.isEmpty());
        }
    }

    @Test void sourceOffsetsInsideQuotesUseTheProtectedSourceAndKeepTargetsAsText() {
        var math = StudioMarkdownMath.protect("前文 🧮\n\n> 运算 | 说明\n> --- | ---\n"
                + "> $2 \\times 6$ | [原文](https://example.invalid/p) |");
        Node block = PARSER.parse(math.source()).getLastChild().getFirstChild();
        var row = StudioMarkdownTables.convert(block, math).rows().getLast();
        assertEquals("2 × 6", row.getFirst().text());
        assertEquals("原文 (https://example.invalid/p)", row.getLast().text());
        assertEquals(LINK, row.getLast().spans().getFirst().style());
    }

    @Test void decodedNewlinesKeepBothStyledFragmentsAndTheirUtf16Offsets() {
        var table = table("甲 | 乙\n--- | ---\n**🧮&#10;新** | *末*");
        assertEquals(new Inline("🧮 新", List.of(new Span(0, 2, STRONG), new Span(3, 4, STRONG))),
                table.rows().getLast().getFirst());
        assertEquals(new Inline("末", List.of(new Span(0, 1, EMPHASIS))), table.rows().getLast().getLast());
    }

    @Test void aTailDiscardedByTheParserForcesFallbackInsteadOfPartialRendering() {
        for (var row : List.of("一|二|第三列", "| 一 | 二 | 不能丢 |  ", "|一||三|", "|一\\|二|三|四|")) {
            assertThrows(IllegalArgumentException.class, () -> table("甲|乙\n---|---\n" + row));
        }
        var last = table("甲|乙\n---|---\n一|二\\|").rows().getLast().getLast();
        assertEquals("二|", last.text());
    }

    @Test void fallbackMakesTheOriginalExtraColumnSelectable() throws IOException {
        StudioMarkdownRenderer renderer = StudioCommonMark::layout;
        String row = "| 甲 | 乙 | 另附 🧮 |";
        var message = renderer.withFallback().layout(new StudioCanvas(), "A|B\n---|---\n" + row, 120);
        assertEquals("A\tB\n" + row, message.slice(0, message.offsetAt(0, message.height())));
    }

    @Test void unknownStructureOrUnverifiableWidthFallsBackWithoutEchoingPrivateText() {
        var math = StudioMarkdownMath.protect("A|B\n---|---\n1|2|private");
        var plain = Parser.builder().extensions(List.of(TablesExtension.create())).build();
        var block = plain.parse(math.source()).getFirstChild();
        var failure = assertThrows(IllegalArgumentException.class, () -> StudioMarkdownTables.convert(block, math));
        assertFalse(failure.getMessage().contains("private"));
        assertThrows(IllegalArgumentException.class, () -> StudioMarkdownTables.convert(new TableBlock(), math));
    }
}
