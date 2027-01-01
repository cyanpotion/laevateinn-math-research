package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages.Passage;

import java.awt.Color;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;

/** Session-local reader controls. Rendering uses only the bound page numbers and line positions. */
final class StudioReadTools {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0x89591C);
    private static final int RIGHT = 1276;
    private record Snapshot(Path collection, String paper, int edition, String hash) {}

    private Snapshot current;
    private Passage passage;
    private List<Integer> marks = List.of();
    private boolean marksReady;
    private StudioReaderIndex.Result result;

    int hitCount() { return result == null ? 0 : result.pages().size(); }
    float baseline(int page) { return result == null ? -1 : result.baselines().getOrDefault(page, -1f); }
    int markCount() { return marks.size(); }
    boolean marked(int page) { return marks.contains(page); }
    boolean matches(String hash) { return current != null && current.hash().equals(hash); }
    void locate(Passage selected, String hash) {
        passage = matches(hash) ? selected : null;
    }

    Passage passage(ResearchSession s) {
        return passage != null && current != null && s.paper != null && current.paper().equals(s.paper.id())
                && current.edition() == s.edition && current.collection().equals(s.collection)
                && passage.page() == s.page + 1 ? passage : null;
    }

    static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }

    void opened(ResearchSession s, String hash) {
        passage = null;
        var next = s.paper == null || s.pdf == null || hash == null ? null
                : new Snapshot(s.collection, s.paper.id(), s.edition, hash);
        if (current != null && current.equals(next)) return;
        current = next;
        marksReady = false;
        marks = List.of();
        result = null;
    }

    private boolean reading(ResearchSession s) {
        return s.screen == ResearchSession.Screen.READER && current != null && s.paper != null && s.pdf != null
                && s.page >= 0 && s.page < s.pages && s.edition == current.edition()
                && current.paper().equals(s.paper.id()) && current.collection().equals(s.collection);
    }

    void enter(ResearchSession s) {
        if (!reading(s)) return;
        try {
            setMarks(s, StudioPageMarks.load(s.profile, s.collection, current.paper(), s.edition, current.hash()));
        } catch (IOException | SecurityException failed) {
            marks = List.of();
            marksReady = false;
            s.message = "本版书签暂时无法读取。已保留原记录，可继续阅读。";
        }
    }

    private void setMarks(ResearchSession s, List<Integer> pages) throws IOException {
        if (!pages.isEmpty() && pages.getLast() >= s.pages) throw new IOException("书签超出本版页数。");
        marks = pages;
        marksReady = true;
    }

    void paint(StudioCanvas c, ResearchSession s) {
        if (!reading(s)) return;
        c.button("reader_jump", c.tr("ui.readTools.jumpToPageNumber"), 60, 400, 104, 38, false, true);
        if (s.progress.isEmpty()) c.button("reading_open", c.tr("ui.readingPage.guidedReadingInChinese"), 60, 446, 104, 38, false, true);
        if (s.progress.isEmpty()) c.button("reader_find", c.tr("ui.readTools.thisArticleWasSearchedFor"), RIGHT, 172, 104, 38, false, true);
        else c.text(c.tr("caption.assistants.pleaseWaitForAMoment"), RIGHT + 3, 197, 16, GOLD);
        if (result == null) {
            c.text(c.tr("ui.readTools.onlyThisVersionOfThe"), RIGHT + 3, 235, 15, INK);
            c.text(c.tr("ui.readTools.ignoreCase"), RIGHT + 3, 258, 14, GOLD);
            c.text(c.tr("ui.readTools.unableToRecognizeImages"), RIGHT + 3, 281, 14, GOLD);
        } else {
            int at = Collections.binarySearch(result.pages(), s.page);
            String count = !result.hasText() ? c.tr("ui.readTools.noReadableTextAvailable") : hitCount() == 0 ? c.tr("ui.readTools.unmatched")
                    : at < 0 ? c.tr("ui.pool.matching") + hitCount() + c.tr("caption.chat.pages") : c.tr("ui.pool.matching") + (at + 1) + "/" + hitCount();
            c.text(count, RIGHT + 3, 232, 15, INK);
            if (result.partial()) c.text(result.hasText() ? c.tr("ui.readTools.someAreAvailableForReference") : c.tr("ui.readTools.unidentifiedImages"), RIGHT + 3, 250, 13, GOLD);
            if (hitCount() > 0) {
                c.button("reader_hit_prev", c.tr("ui.readTools.previousMatches"), RIGHT, 259, 104, 36, false, false);
                c.button("reader_hit_next", c.tr("ui.readTools.nextMatchup"), RIGHT, 304, 104, 36, false, false);
            }
        }
        c.text(marksReady ? c.tr("ui.readTools.bookmarks") + markCount() + c.tr("ui.readTools.pieces") : c.tr("ui.readTools.theBookmarkHasNotBeen"), RIGHT + 3, 582, 16, GOLD);
        boolean selected = marked(s.page);
        c.button("reader_mark", !marksReady ? c.tr("ui.readTools.readTheBookletsCarefully") : selected ? c.tr("ui.readTools.removeBookmarks") : c.tr("ui.readTools.addToFavorites"),
                RIGHT, 590, 104, 34, selected, true);
        if (!marks.isEmpty()) c.button("reader_mark_next", c.tr("ui.readTools.nextBookmark"), RIGHT, 632, 104, 34, false, false);
    }

    void press(ResearchSession s, String id) throws IOException {
        if (!reading(s)) throw new IllegalStateException();
        switch (id) {
            case "reading_open" -> StudioReading.open(s, current.hash());
            case "reader_jump" -> {
                var opened = current;
                s.edit("跳至指定页  ·  输入 1 至 " + s.pages + " 的页码", Integer.toString(s.page + 1), value -> {
                    if (!reading(s) || opened != current) return;
                    String input = value.strip();
                    int page;
                    try {
                        page = input.matches("[0-9０-９]++") ? Integer.parseInt(input) : 0;
                    } catch (NumberFormatException outOfRange) {
                        page = 0;
                    }
                    if (page < 1 || page > s.pages) {
                        s.message = "请输入 1 至 " + s.pages + " 之间的整数页码。";
                        return;
                    }
                    show(s, page - 1);
                });
            }
            case "reader_find" -> {
                var opened = current;
                s.edit("查找本版 PDF 文字  ·  最多 80 个字符，仅在本机查找", "", query -> {
                    if (reading(s) && opened == current) search(s, query);
                });
            }
            case "reader_mark" -> toggle(s);
            case "reader_mark_next" -> show(s, adjacent(marks, s.page, true));
            case "reader_hit_next", "reader_hit_prev" -> {
                if (hitCount() == 0) throw new IllegalStateException();
                showHit(s, adjacent(result.pages(), s.page, id.equals("reader_hit_next")));
            }
            default -> throw new IllegalArgumentException();
        }
    }

    private void toggle(ResearchSession s) {
        if (!marksReady) {
            enter(s);
            if (marksReady) s.message = "已重新载入本版书签。";
            return;
        }
        try {
            setMarks(s, StudioPageMarks.toggle(s.profile, s.collection, current.paper(), s.edition, current.hash(),
                    s.page, s.pages));
            s.message = "第 " + (s.page + 1) + " 页" + (marked(s.page) ? "已加入书签。" : "已移除书签。");
        } catch (IOException | SecurityException failed) {
            marksReady = false;
            marks = List.of();
            s.message = "未能确认本版书签，请重新载入后核对。";
        }
    }

    private void search(ResearchSession s, String query) {
        if (!s.progress.isEmpty()) return;
        result = null;
        if (query.length() > 160 || query.isBlank() || query.codePointCount(0, query.length()) > 80) {
            s.message = "请填写 1 至 80 个字符的查找内容。";
            return;
        }
        var key = current;
        var book = s.notebook;
        int start = s.page;
        int offset = s.readOffset;
        s.async("正在本机查找本版 PDF 的文字…", () -> {
            StudioReaderIndex.Result found;
            try {
                var snapshot = book.readingPdf(key.paper(), key.edition());
                if (!key.hash().equals(hash(snapshot.bytes()))) throw new IOException();
                found = StudioReaderIndex.find(snapshot.bytes(), query);
            } catch (InterruptedIOException cancelled) {
                throw new InterruptedException();
            } catch (IOException | RuntimeException unavailable) {
                return () -> {
                    if (reading(s) && current == key && s.notebook == book) {
                        s.message = "本次查找失败，请核对输入或重新打开这版 PDF。";
                    }
                };
            }
            return () -> {
                if (!reading(s) || current != key || s.notebook != book) return;
                result = found;
                if (hitCount() > 0 && s.page == start && s.readOffset == offset) {
                    try {
                        showHit(s, found.pages().contains(start) ? start : adjacent(found.pages(), start, true));
                    } catch (IOException unavailable) {
                        s.message = "已找到匹配页，但未能跳转，请重新打开这版 PDF。";
                        return;
                    }
                }
                if (current != key) return;
                if (!found.hasText()) s.message = "没有提取到可查找的文字。扫描图像需要另行识别。";
                else s.message = (hitCount() == 0 ? "未找到匹配。" : "共 " + hitCount() + " 页匹配，可循环查看。")
                        + (found.baselines().isEmpty() ? "" : "可定位的页以金色箭头标出首处匹配行。")
                        + (found.partial() ? "部分页面缺少可提取的文字，结果可能不全。" : "");
            };
        });
    }

    private void showHit(ResearchSession s, int page) throws IOException {
        if (page != s.page) s.showPage(page);
        float y = baseline(page);
        if (y >= 0) s.readOffset = StudioReader.matchOffset(s.pdf, s.readZoom, y);
    }

    private static void show(ResearchSession s, int page) throws IOException {
        if (page == s.page) s.readOffset = 0;
        else s.showPage(page);
    }

    private static int adjacent(List<Integer> pages, int current, boolean forward) {
        if (pages.isEmpty()) throw new IllegalStateException();
        int index = Collections.binarySearch(pages, current);
        int next = index >= 0 ? index + (forward ? 1 : -1) : -index - 1 - (forward ? 0 : 1);
        return pages.get(Math.floorMod(next, pages.size()));
    }
}
