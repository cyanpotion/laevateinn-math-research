package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** A long answer at the chat's logical viewport size. No parser internals or substitute fonts. */
final class StudioMarkdownJourneyTest {
    private static final int X = 112, Y = 145, WIDTH = 661, HEIGHT = 493;
    private static final String INTRO = """
            ## 分章阅读索引

            > > 1. **核对版本**和 *页码*。
            > >    - 读取 `page` 列。
            > >    - ~~旧目录~~改用[索引](https://example.invalid/index)。
            > > 2. 计算偏移量 $2 \\times 3$。

            | 章节 | 核心问题 | 印刷页码 | PDF页码 |
            |:---|:---|---:|---:|
            """;
    private static final String INTRO_TEXT = """
            分章阅读索引

            │ │ 1. 核对版本和 页码。
            • 读取 page 列。
            • 旧目录改用索引 (https://example.invalid/index)。
            2. 计算偏移量 2 × 3。

            章节\t核心问题\t印刷页码\tPDF页码
            """;
    private static final String EXAMPLES = IntStream.rangeClosed(1, 26)
            .mapToObj(i -> "例" + i + "：分割区间后，逐段比较左右端点值与区间内的驻点值。")
            .collect(Collectors.joining());
    private static final String QUESTION = "怎样找出闭区间上的最大值与最小值？";
    private static final List<String> TOPICS = List.of(QUESTION, "怎样从函数图像判断极限是否存在？",
            "中值定理需要哪些条件？", "导数的符号怎样决定单调区间？", "怎样判断曲线的凹凸性？",
            "怎样用切线估计函数值？", "余项的大小受哪些因素影响？", "如何估计数值积分的误差？");
    private static final int MIDDLE = 17, CHAPTERS = 32;
    private final StringBuilder markdown = new StringBuilder(INTRO);
    private final StringBuilder expected = new StringBuilder(INTRO_TEXT);
    private StudioCanvas canvas;
    private StudioChatMarkdown answer;
    private int top, bottom;

    @BeforeEach void open() throws IOException {
        for (int n = 1; n <= CHAPTERS; n++) {
            var chapter = "第" + n + "章";
            var detail = n == MIDDLE ? QUESTION + EXAMPLES
                    : TOPICS.get((n - 1) % TOPICS.size()) + "参见第" + n + "组例题及其图解。";
            markdown.append("| **").append(chapter).append("** | ").append(detail)
                    .append(" | ").append(n * 10).append(" | ").append(n * 10 + 6).append(" |\n");
            expected.append(chapter).append('\t').append(detail).append('\t')
                    .append(n * 10).append('\t').append(n * 10 + 6).append('\n');
        }
        markdown.append("\n**核对完毕**，最后一节仍可选取。");
        expected.append("\n核对完毕，最后一节仍可选取。");
        canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        canvas.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        canvas.g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        answer = StudioCommonMark.layout(canvas, markdown.toString(), WIDTH);
        top = chapterTop(MIDDLE);
        bottom = chapterTop(MIDDLE + 1);
        assertTrue(top > HEIGHT && bottom - top > HEIGHT && answer.height() - bottom > HEIGHT);
    }

    @AfterEach void close() { canvas.g.dispose(); }

    // Locate a chapter by probing the first column. Font metrics vary across desktops.
    private int chapterTop(int chapter) {
        int target = expected.indexOf(chapter > CHAPTERS ? "核对完毕" : "第" + chapter + "章\t");
        int lo = 0, hi = answer.height();
        while (lo < hi) {
            int y = (lo + hi) >>> 1;
            if (answer.offsetAt(0, y) < target) lo = y + 1;
            else hi = y;
        }
        assertEquals(target, answer.offsetAt(0, lo), "chapter " + chapter);
        return lo;
    }

    private int[] viewport(int scroll, int start, int end) {
        var clip = new Rectangle(X, Y, WIDTH, HEIGHT);
        canvas.g.setBackground(new Color(0, true));
        canvas.g.clearRect(0, 0, canvas.frame.getWidth(), canvas.frame.getHeight());
        canvas.g.setClip(clip);
        answer.paint(canvas, X, Y - scroll, start, end);
        assertEquals(clip, canvas.g.getClipBounds());
        canvas.g.setClip(null);
        assertEquals(0, canvas.frame.getRGB(X + 1, Y - 1));
        assertEquals(0, canvas.frame.getRGB(X + 1, Y + HEIGHT));
        return canvas.frame.getRGB(X, Y, WIDTH, HEIGHT, null, 0, WIDTH);
    }

    // Read the vertical rules from the actual top padding of a body row.
    private int[] columns() {
        int[] pixels = viewport(top, 0, 0);
        int[] edges = IntStream.range(0, WIDTH).filter(x -> pixels[3 * WIDTH + x] == pixels[3 * WIDTH]).toArray();
        assertEquals(5, edges.length, "four separate columns");
        return edges;
    }

    @Test void everyCellIsSelectableAndPaintedAndCopyingPreservesTheEntireReply() {
        assertEquals(expected.toString(), answer.slice(0, answer.offsetAt(0, answer.height())));
        int[] edge = columns();
        for (int n = 1; n <= CHAPTERS; n++) {
            int first = chapterTop(n), last = chapterTop(n + 1) - 1;
            int middle = (first + last) / 2;
            int offset = expected.indexOf("第" + n + "章\t");
            String[] cells = expected.substring(offset, expected.indexOf("\n", offset)).split("\t");
            int[] frame = viewport(middle - HEIGHT / 2, 0, 0);
            for (int col = 0; col < 4; col++) {
                int left = edge[col] + 1, right = edge[col + 1] - 1;
                int from = answer.offsetAt(left, first), to = answer.offsetAt(right, last);
                assertEquals(cells[col], answer.slice(from, to), "chapter " + n + " column " + col);
                assertTrue(ink(frame, left, right, HEIGHT / 2 - 24, HEIGHT / 2 + 24),
                        "missing ink in chapter " + n + " column " + col);
            }
        }
    }

    private static boolean ink(int[] pixels, int left, int right, int start, int end) {
        for (int y = start; y < end; y++) {
            for (int x = left; x <= right; x++) {
                int pixel = pixels[y * WIDTH + x];
                if ((pixel >>> 24) != 0 && (pixel >> 16 & 255) < 120) return true;
            }
        }
        return false;
    }

    @Test void scrolledViewportsRetainEveryWrappedLineAndHighlightOnlyTheSelectedColumns() {
        int[] edge = columns();
        int start = answer.offsetAt(edge[1] + 1, top + 2);
        int end = answer.offsetAt(edge[3] - 1, bottom - 2);
        assertEquals(QUESTION + EXAMPLES + "\t170", answer.slice(start, end));
        int scroll = (top + bottom - HEIGHT) / 2;
        int[] plain = viewport(scroll, 0, 0);
        int[] selected = viewport(scroll, start, end);
        for (int col = 0; col < 4; col++) {
            boolean changed = false;
            for (int y = 0; y < HEIGHT; y++) {
                int from = y * WIDTH + edge[col], to = y * WIDTH + edge[col + 1];
                changed |= !Arrays.equals(plain, from, to, selected, from, to);
            }
            assertEquals(col == 1 || col == 2, changed, "selection column " + col);
        }
        int[] previous = null;
        int line = -1, next = start;
        boolean painted = false;
        for (int pos = top; pos < bottom; pos += 84) {
            int[] frame = viewport(pos, 0, 0);
            if (previous != null) assertTrue(Arrays.equals(previous, 84 * WIDTH, previous.length,
                    frame, 0, frame.length - 84 * WIDTH), "scroll overlap at " + pos);
            previous = frame;
            // The long question contains no spaces. Each visual line must begin exactly where
            // the previous one ended, even when a scroll step cuts the line in half.
            for (int y = 0; y < 84 && pos + y < bottom; y++) {
                int first = answer.offsetAt(edge[1] + 1, pos + y);
                if (first != line) {
                    if (line >= 0) assertTrue(painted, "missing wrapped line at offset " + line);
                    assertEquals(next, first);
                    line = first;
                    next = answer.offsetAt(edge[2] - 1, pos + y);
                    assertTrue(next > line);
                    painted = false;
                }
                painted |= ink(frame, edge[1] + 1, edge[2] - 1, y, y + 1);
            }
        }
        assertTrue(painted, "missing final line");
        assertEquals(start + QUESTION.length() + EXAMPLES.length(), next);
    }

    @Test void draggingAcrossTheScrolledMiddleRowCopiesOnlyItsQuestionAndPrintPage() {
        var transcript = new StudioChatTranscript(StudioCommonMark::layout);
        var turns = List.of(new Turn("请给出各章的阅读顺序。", markdown.toString()));
        transcript.restore(0);
        transcript.paint(canvas, turns, "", "", false, "");
        int first = IntStream.range(Y, Y + HEIGHT).filter(y -> transcript.beginSelection(X, y)).findFirst().orElseThrow();
        transcript.deselect();
        int[] edge = columns();
        transcript.restore(first - Y + top - 24);
        transcript.paint(canvas, turns, "", "", false, "");
        assertTrue(transcript.beginSelection(X + edge[1] + 1, Y + 26));
        transcript.scroll(-(bottom - top + 48 - HEIGHT) / 84.0);
        transcript.paint(canvas, turns, "", "", false, "");
        transcript.drag(X + edge[3] - 1, Y + HEIGHT - 26);
        assertEquals(QUESTION + EXAMPLES + "\t170", transcript.selectedText());
        transcript.paint(canvas, turns, "", "", false, "");
    }
}
