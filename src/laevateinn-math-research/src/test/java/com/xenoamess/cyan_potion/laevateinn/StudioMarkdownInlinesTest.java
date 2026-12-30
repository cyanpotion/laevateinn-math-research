package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Inline;
import com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Span;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.Emphasis;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.StudioChatMarkdown.Style.*;
import static org.junit.jupiter.api.Assertions.*;

final class StudioMarkdownInlinesTest {
    private static final Parser PARSER = Parser.builder().extensions(List.of(
            StrikethroughExtension.create(), AutolinkExtension.create(), TaskListItemsExtension.create())).build();

    private static List<Inline> lines(String source) {
        var math = StudioMarkdownMath.protect(source);
        var document = PARSER.parse(math.source());
        return StudioMarkdownInlines.lines(document.getFirstChild(), math);
    }

    private static void line(Inline actual, String text, Span... spans) {
        assertEquals(text, actual.text());
        assertEquals(spans.length, actual.spans().size());
        assertEquals(Set.of(spans), Set.copyOf(actual.spans()));
    }

    @Test void nestedMarksUseUtf16OffsetsAfterReducingTheText() {
        var out = lines("🧮 **a *b ~~c~~ `d`* e** !");
        assertEquals(1, out.size());
        line(out.getFirst(), "🧮 a b c d e !", new Span(3, 12, STRONG), new Span(5, 10, EMPHASIS),
                new Span(7, 8, STRIKE), new Span(9, 10, CODE));
    }

    @Test void aSoftBreakAndAHardBreakSplitAndReopenOnlyTheActiveStyles() {
        var out = lines("**one\n*two  \nthree* end**");
        assertEquals(3, out.size());
        line(out.getFirst(), "one", new Span(0, 3, STRONG));
        line(out.get(1), "two", new Span(0, 3, STRONG), new Span(0, 3, EMPHASIS));
        line(out.getLast(), "three end", new Span(0, 5, EMPHASIS), new Span(0, 9, STRONG));
    }

    @Test void referenceLabelsAndNestedImagesKeepTheirTextAndTargetsInReadingOrder() {
        var out = lines("[**资料**][r] [![*图*](file:///not-loaded.png)](https://example.org/full)"
                + "\n\n[r]: https://example.org/a?x=1&amp;y=2 \"title\"");
        assertEquals(1, out.size());
        String link = "资料 (https://example.org/a?x=1&y=2)";
        String text = link + " 图 (file:///not-loaded.png) (https://example.org/full)";
        int first = link.length() + 1;
        line(out.getFirst(), text, new Span(0, 2, STRONG), new Span(0, link.length(), LINK),
                new Span(first, first + 1, EMPHASIS), new Span(first, text.length(), LINK));
    }

    @Test void automaticAndBareTargetsAreVisibleOnlyOnce() {
        String url = "https://example.org/a";
        String email = "reader@example.org";
        var out = lines("<" + url + ">\n" + url + "\n<" + email + ">\n![](img.png)\n[](" + url + ")");
        assertEquals(5, out.size());
        line(out.getFirst(), url, new Span(0, url.length(), LINK));
        line(out.get(1), url, new Span(0, url.length(), LINK));
        line(out.get(2), email, new Span(0, email.length(), LINK));
        line(out.get(3), "img.png", new Span(0, 7, LINK));
        line(out.getLast(), url, new Span(0, url.length(), LINK));
    }

    @Test void formulasAreReducedOnlyInProseAndNeverInsideCodeHtmlOrDestinations() {
        var out = lines("**$x^2$** `$x^2$`\n<i title=\"$x^2$\">&amp;</i>\n[link](https://example.org/$x^2$)");
        assertEquals(3, out.size());
        line(out.getFirst(), "x² $x^2$", new Span(0, 2, STRONG), new Span(3, 8, CODE));
        line(out.get(1), "<i title=\"$x^2$\">&</i>");
        String link = "link (https://example.org/$x^2$)";
        line(out.getLast(), link, new Span(0, link.length(), LINK));
    }

    @Test void anAutolinkWithMathLookingCharactersKeepsOneLiteralAddress() {
        String address = "https://example.org/$x^2$/notes";
        var out = lines("<" + address + ">\n" + address);
        assertEquals(2, out.size());
        line(out.getFirst(), address, new Span(0, address.length(), LINK));
        line(out.getLast(), address, new Span(0, address.length(), LINK));
    }

    @Test void aMultilineLinkEmitsItsTargetAfterTheLastLineOfItsLabel() {
        var out = lines("See [a\n**b**](doc.html) here");
        assertEquals(2, out.size());
        line(out.getFirst(), "See a", new Span(4, 5, LINK));
        line(out.getLast(), "b (doc.html) here", new Span(0, 1, STRONG), new Span(0, 12, LINK));
    }

    @Test void explicitDestinationsDecodeEscapedPunctuationExactlyOnce() {
        var out = lines("[x](foo\\(and\\(bar\\))\n[x](foo(and(bar)))\n![图](a\\(b\\)c)\n"
                + "[资料][r]\n\n[r]: a\\\\*b\\(c\\)\\*?a&amp;b");
        var expected = List.of("x (foo(and(bar))", "x (foo(and(bar)))", "图 (a(b)c)", "资料 (a\\*b(c)*?a&b)");
        assertEquals(expected.size(), out.size());
        for (int i = 0; i < out.size(); i++) {
            String text = expected.get(i);
            line(out.get(i), text, new Span(0, text.length(), LINK));
        }
    }

    @Test void autolinksAndCodeKeepEscapedParenthesesWhileLinkTargetsDecodeThem() {
        String url = "https://example.org/\\(x\\)/notes";
        var out = lines("<" + url + ">\n" + url + "\n`" + url + "`\n[x](" + url + ")");
        assertEquals(4, out.size());
        line(out.getFirst(), url, new Span(0, url.length(), LINK));
        line(out.get(1), url, new Span(0, url.length(), LINK));
        line(out.get(2), url, new Span(0, url.length(), CODE));
        String explicit = "x (https://example.org/(x)/notes)";
        line(out.getLast(), explicit, new Span(0, explicit.length(), LINK));
    }

    @Test void multilineInlineHtmlStaysLiteralAndDoesNotSwallowAdjacentText() {
        var out = lines("看 <span title=\"one\ntwo\">文本</span><br> end");
        assertEquals(2, out.size());
        line(out.getFirst(), "看 <span title=\"one");
        line(out.getLast(), "two\">文本</span><br> end");
    }

    @Test void blockMarkersAndEmptyCellsDoNotCreateVisibleRuns() {
        var math = StudioMarkdownMath.protect("- [x] **done**");
        var item = PARSER.parse(math.source()).getFirstChild().getFirstChild();
        var out = StudioMarkdownInlines.lines(item, math);
        assertEquals(1, out.size());
        line(out.getFirst(), "done", new Span(0, 4, STRONG));
        line(StudioMarkdownInlines.lines(new Paragraph(), math).getFirst(), "");
    }

    @Test void deeplyNestedMarksProduceOneRangeWithoutRecursion() {
        var root = new Paragraph();
        Node parent = root;
        for (int i = 0; i < 12_000; i++) {
            var emphasis = new Emphasis("*");
            parent.appendChild(emphasis);
            parent = emphasis;
        }
        parent.appendChild(new Text("深"));
        var out = StudioMarkdownInlines.lines(root, StudioMarkdownMath.protect("深"));
        line(out.getFirst(), "深", new Span(0, 1, EMPHASIS));
    }
}
