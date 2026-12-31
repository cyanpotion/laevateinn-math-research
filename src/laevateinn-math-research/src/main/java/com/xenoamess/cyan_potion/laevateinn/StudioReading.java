package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioReadingArchive.Entry;
import com.xenoamess.cyan_potion.laevateinn.StudioTranslation.Issue;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages.Passage;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.TreeMap;

/** A private reader for one displayed edition. No translations become paper evidence. */
final class StudioReading {
    private static final String CHANGED = "原稿或阅读位置已变化，请重新打开伴读。";
    private static final String PAUSED = "已暂停。已发送的请求可能仍消耗用量。";
    private final Visit visit;
    private final List<Stamp> files;
    private final ReadingPassages document;
    private final StudioReadingArchive archive;
    private final List<Passage> parts;
    private final Entry[] entries;
    private final int[] first;
    private final StudioReadingPage page = new StudioReadingPage();
    private int index;
    private String mode;
    private int completed;
    private volatile StudioReadingChannel active;
    private volatile boolean cancelled;

    private record Visit(Notebook notebook, Paper paper, int edition, int start, String digest) {
        boolean current(ResearchSession s) {
            return s.screen == ResearchSession.Screen.READER && s.notebook == notebook && s.paper == paper
                    && s.edition == edition && s.page == start && s.readTools.matches(digest);
        }

        byte[] verifiedPdf() throws IOException {
            byte[] bytes = notebook.readingPdf(paper.id(), edition).bytes();
            if (!digest.equals(StudioReadTools.hash(bytes))) throw new IOException();
            return bytes;
        }
    }

    // Detect an external edit or replacement between sends without rereading the book per passage.
    private record Stamp(Path path, Object key, long size, FileTime modified) {
        static Stamp read(Path path) throws IOException {
            var file = RecoveryFiles.inspect(path);
            if (!file.attributes().isRegularFile()) throw new IOException();
            return new Stamp(path, file.key(), file.attributes().size(), file.attributes().lastModifiedTime());
        }
    }

    private StudioReading(Visit visit, List<Stamp> files, ReadingPassages document, StudioReadingArchive archive)
            throws InterruptedException {
        this.visit = visit;
        this.files = files;
        this.document = document;
        this.archive = archive;
        parts = document.passages();
        // Keep painting independent of the disk lock while a whole-book save is in progress.
        entries = new Entry[parts.size()];
        first = new int[document.pageCount() + 1];
        for (int i = 0; i < parts.size(); i++) {
            if (Thread.interrupted()) throw new InterruptedException();
            var p = parts.get(i);
            if (p.part() == 1) first[p.page()] = i;
            entries[i] = archive.get(p.page(), p.part(), p.text());
            if (entries[i] != null) completed++;
        }
        mode = archive.mode();
        index = Math.min(archive.index(), parts.size() - 1);
        int start = visit.start + 1;
        if (parts.get(index).page() != start && !document.page(start).isEmpty()) index = first[start];
    }

    static void open(ResearchSession s, String digest) {
        var visit = new Visit(s.notebook, s.paper, s.edition, s.page, digest);
        var collection = s.collection;
        s.async("正在本机整理 PDF 文字并识别扫描页，尚未发送…", () -> {
            StudioReading book;
            try {
                var version = visit.paper.versions().get(visit.edition - 1);
                var files = List.of(Stamp.read(version.pdf().orElseThrow()),
                        Stamp.read(visit.paper.directory().resolve("paper.json")));
                var doc = ReadingPassages.companion(visit.verifiedPdf());
                if (doc.passages().isEmpty()) return () -> {
                    if (visit.current(s)) s.message = missingText(doc, visit.start + 1, true);
                };
                var archive = StudioReadingArchive.open(s.profile, collection, visit.paper.id(), visit.edition, digest);
                book = new StudioReading(visit, files, doc, archive);
                book.checkFiles();
            } catch (IOException | RuntimeException unavailable) {
                if (Thread.interrupted()) throw new InterruptedException();
                return () -> {
                    if (visit.current(s)) s.message = "无法读取本版 PDF 或伴读记录。请核对原件和档案。";
                };
            }
            return () -> {
                if (!visit.current(s) || s.reading != null) return;
                s.reading = book;
                s.message = book.document.page(visit.start + 1).isEmpty()
                        ? missingText(book.document, visit.start + 1, true)
                        : !book.document.ocrUnavailablePages().isEmpty() ? "本机文字识别不可用，已跳过 "
                                + book.document.ocrUnavailablePages().size() + " 页。请对照 PDF 原页。尚未发送。"
                        : book.current().scan() != null ? "本机识别仅供伴读，请点「返回原页」核对公式。尚未发送。"
                        : "左右键换段，上下键翻阅。只有确认后才会发送选中的原文。";
            };
        });
    }

    static String missingText(ReadingPassages doc, int page, boolean opening) {
        var unavailable = doc.ocrUnavailablePages();
        if (doc.passages().isEmpty()) return unavailable.isEmpty()
                ? "本版没有可辨认的文字，请查看原页。"
                : "本版没有可用文字层，本机文字识别不可用。请查看原页。";
        if (unavailable.contains(page)) return opening
                ? "本机文字识别不可用，已跳过当前页并定位到可读段落。"
                : "本机文字识别不可用，请回原 PDF 查看本页。";
        return opening ? "当前页没有可辨认的文字，已定位到可读段落。"
                : "本页文字无法可靠提取，请回原 PDF 查看。";
    }

    private void checkFiles() throws StudioConsent.Unavailable {
        try {
            for (Stamp file : files) {
                if (!file.equals(Stamp.read(file.path))) throw new IOException();
            }
        } catch (IOException | SecurityException unavailable) {
            throw new StudioConsent.Unavailable(CHANGED);
        }
    }

    private boolean stillReading(ResearchSession s, int selected) {
        return s.reading == this && index == selected && visit.current(s);
    }

    private void check(ResearchSession s, int selected) throws IOException, InterruptedException {
        if (cancelled || Thread.interrupted()) throw new InterruptedException();
        if (!stillReading(s, selected)) throw new StudioConsent.Unavailable(CHANGED);
        checkFiles();
        if (cancelled || Thread.interrupted()) throw new InterruptedException();
    }

    private Passage current() { return parts.get(index); }

    /** Keep only the displayed original passage. Translation and local notes stay in the reader. */
    void locateForChat(ResearchSession s) throws IOException {
        if (!stillReading(s, index) || active != null || !s.progress.isEmpty()) return;
        var selected = current();
        if (s.page != selected.page() - 1) s.showPage(selected.page() - 1);
        if (selected.scan() != null) {
            // Return to the scanned rows. Chat can use the actual page, never a purported original excerpt.
            var scan = selected.scan();
            s.readOffset = StudioReader.matchOffset(s.pdf, s.readZoom, (scan.top() + scan.bottom()) / 2000f);
            s.readTools.locate(null, visit.digest());
            return;
        }
        s.readTools.locate(selected, visit.digest());
    }

    void paint(StudioCanvas c, ResearchSession s) {
        page.paint(c, current(), entries[index], mode, index, parts.size(), completed,
                document.unreadablePages(), s.progress.isEmpty());
        if (current().scan() != null)
            c.text("本机识别，公式待核对", 245, 207, 16, new java.awt.Color(0x963F2A));
    }

    void scroll(double delta) { page.turn(delta > 0 ? -1 : 1); }

    void press(ResearchSession s, String id) throws IOException {
        if (!s.progress.isEmpty() || active != null || !stillReading(s, index)) return;
        switch (id) {
            case "reading_prev" -> select(index - 1, mode);
            case "reading_next" -> select(index + 1, mode);
            case "reading_up" -> page.turn(-1);
            case "reading_down" -> page.turn(1);
            case "reading_source", "reading_chinese", "reading_parallel", "reading_notes" ->
                    select(index, id.substring("reading_".length()));
            case "reading_pdf" -> {
                locateForChat(s);
                s.reading = null;
                s.message = "已回到第 " + (s.page + 1) + " 页。伴读译注只保存在本机。";
            }
            case "reading_jump" -> s.edit("跳到原文页 · 输入 1 至 " + document.pageCount(), "" + current().page(), value -> {
                if (s.reading != this) return;
                String input = value.strip();
                int number;
                try {
                    number = input.matches("[0-9０-９]++") ? Integer.parseInt(input) : 0;
                } catch (NumberFormatException outOfRange) {
                    number = 0;
                }
                if (number < 1 || number > document.pageCount()) s.message = "请输入有效的 PDF 页码。";
                else if (document.page(number).isEmpty()) s.message = missingText(document, number, false);
                else select(first[number], mode);
            });
            case "reading_edit" -> edit(s);
            case "reading_translate", "reading_all" -> preview(s, id.equals("reading_all"));
            default -> throw new IllegalStateException();
        }
    }

    private void select(int target, String view) throws IOException {
        if (target < 0 || target >= parts.size()) throw new IllegalArgumentException();
        archive.position(view, target);
        index = target;
        mode = view;
        page.reset();
    }

    private void edit(ResearchSession s) {
        int selected = index;
        var p = current();
        var old = entries[index];
        String initial = old == null ? "" : old.revision().isEmpty() ? old.translation() : old.revision();
        // Use the full-document editor so the entire translation is available for correction.
        s.edit("我的译文 · 仅在本机保存，保留自动译文", initial, text -> {
            if (!stillReading(s, selected) || !s.progress.isEmpty() || entries[selected] != old) return;
            if (text.isBlank()) {
                s.message = "译文不能为空。";
                return;
            }
            var revision = new Entry(old == null ? "" : old.translation(), old == null ? "" : old.note(), text.strip());
            cancelled = false;
            s.async("正在本机保存修订…", () -> {
                try {
                    check(s, selected);
                    archive.save(p.page(), p.part(), p.text(), revision);
                } catch (InterruptedException stopped) {
                    return message(s, selected, "已取消本机修订。");
                } catch (StudioConsent.Unavailable changed) {
                    return message(s, selected, changed.getMessage());
                } catch (IOException | RuntimeException failed) {
                    return message(s, selected, "未能确认修订已保存，请重新打开伴读核对。");
                }
                return () -> {
                    if (!stillReading(s, selected)) return;
                    saved(selected, revision);
                    s.message = "已保存你的译文。重译时仍会保留这次修订。";
                    parallel(s);
                };
            });
        });
    }

    private Runnable message(ResearchSession s, int selected, String text) {
        return () -> {
            if (stillReading(s, selected)) s.message = text;
        };
    }

    // The exact prompts are prepared once from the same immutable passages shown for approval.
    private record Submission(int at, String prompt, String revision) {
        @Override public String toString() { return "Submission[private reading aid]"; }
    }

    private void preview(ResearchSession s, boolean all) {
        int selected = index;
        cancelled = false;
        s.async("正在本机核对伴读范围，尚未发送…", () -> {
            try {
                check(s, selected);
                return prepare(s, selected, all);
            } catch (InterruptedException stopped) {
                return message(s, selected, "已取消本机伴读预览，未发送。");
            } catch (StudioConsent.Unavailable unavailable) {
                return message(s, selected, unavailable.getMessage());
            } catch (IOException | RuntimeException unavailable) {
                return message(s, selected, "请先核对登录、论文所用账号及模型设置。尚未发送。");
            }
        });
    }

    private Runnable prepare(ResearchSession s, int selected, boolean all) throws IOException, InterruptedException {
        var pending = new ArrayList<Submission>();
        var material = new StringBuilder();
        int excluded = 0;
        for (int i = all ? 0 : selected; i < (all ? parts.size() : selected + 1); i++) {
            if (cancelled || Thread.interrupted()) throw new InterruptedException();
            var prior = entries[i];
            if (all && prior != null) continue;
            var p = parts.get(i);
            try {
                var prompt = StudioTranslation.prompt(p.page(), p.part(), p.text());
                if (p.scan() != null) {
                    prompt = "本段为本机识别的扫描文字，未经核对。保留公式，疑似识别错误请在 note 中单列。\n" + prompt;
                }
                pending.add(new Submission(i, prompt, prior == null ? "" : prior.revision()));
            } catch (IllegalArgumentException unsafe) {
                excluded++;
                continue;
            }
            material.append("第 ").append(p.page()).append(" 页 · 第 ").append(p.part()).append(" 段");
            if (p.scan() != null) {
                material.append(" · 本机识别，未经核对（").append(p.scan().position()).append("）")
                        .append("\n仅发送下方识别文字，页图和位置留在本机。请核对公式、私人信息和误识别。");
            }
            material.append("\n").append(p.text()).append("\n\n");
        }
        if (pending.isEmpty()) {
            return message(s, selected, excluded == 0 ? "可读段落均有译文。"
                    : "余下原文可能含身份或私人信息，只能在本机查看和编辑。");
        }
        check(s, selected);
        var channel = StudioReadingChannel.preview(s);
        String title = "第 " + visit.edition + " 版 · " + pending.size() + " 段，按段发起请求 · " + channel.description();
        String notice = "请确认有权发送以下文字。仅请求中文翻译及讲解，不发送手改译文、批注或 PDF。"
                + "请核对排版、公式及可能的署名。中途停止会保留已保存的段落。\n"
                + (excluded == 0 ? "" : "已排除 " + excluded + " 段可能含私人信息的文字。\n")
                + (document.ocrUnavailablePages().isEmpty() ? "" : "本机文字识别不可用的页码 " + document.ocrUnavailablePages() + "\n")
                + (document.unreadablePages().isEmpty() ? "" : "未提取文字的页码 " + document.unreadablePages() + "\n");
        String payload = notice + "\n" + material;
        var batch = List.copyOf(pending);
        return () -> {
            if (cancelled || !stillReading(s, selected) || s.approval.showing()) {
                if (cancelled && stillReading(s, selected)) s.message = "已取消本机伴读预览，未发送。";
                channel.close();
                return;
            }
            s.approval.review(all ? "翻译全文" : "翻译本段", title, payload, false, ignored -> {
                if (cancelled || !stillReading(s, selected) || !s.progress.isEmpty()) {
                    channel.close();
                    return;
                }
                translate(s, selected, channel, batch);
            });
        };
    }

    private void translate(ResearchSession s, int selected, StudioReadingChannel channel, List<Submission> batch) {
        active = channel;
        s.async("正在翻译第 1 / " + batch.size() + " 段…", () -> {
            int count = 0;
            int repaired = 0;
            String status = "请对照原文核对公式和数学含义。";
            try (channel) {
                check(s, selected);
                // One full verification at the consent boundary. Never derive a new prompt from a later file.
                visit.verifiedPdf();
                var pending = new ArrayDeque<>(batch);
                var corrections = new TreeMap<Integer, EnumSet<Issue>>();
                while (!pending.isEmpty()) {
                    var item = pending.removeFirst();
                    var p = parts.get(item.at);
                    var issues = corrections.get(item.at);
                    String prompt = item.prompt;
                    if (issues != null) {
                        prompt = StudioTranslation.repair(prompt, issues);
                        s.accountUpdate(() -> {
                            if (!cancelled && active == channel && stillReading(s, selected)) {
                                s.progress = "正在补译第 " + p.page() + " 页第 " + p.part() + " 段…";
                            }
                        });
                    }
                    check(s, selected);
                    String reply = channel.send(prompt);
                    StudioTranslation.Translation result;
                    try {
                        result = StudioTranslation.parse(reply);
                    } catch (StudioTranslation.InvalidReply invalid) {
                        check(s, selected);
                        // First attempts take priority over repairs. An unchanged correction would
                        // repeat a paid request with no new guidance, so leave that gap for review.
                        if (corrections.computeIfAbsent(item.at, ignored -> EnumSet.noneOf(Issue.class))
                                .add(invalid.issue)) pending.addLast(item);
                        continue;
                    }
                    check(s, selected);
                    var entry = new Entry(result.translation(), result.note(), item.revision);
                    archive.save(p.page(), p.part(), p.text(), entry);
                    if (corrections.remove(item.at) != null) repaired++;
                    int done = ++count;
                    s.accountUpdate(() -> {
                        if (!stillReading(s, selected) || active != channel) return;
                        saved(item.at, entry);
                        if (!cancelled) s.progress = "已保存 " + done + " / " + batch.size() + " 段…";
                    });
                }
                if (!corrections.isEmpty()) {
                    var firstGap = parts.get(corrections.firstKey());
                    status = "仍有 " + corrections.size() + " 段回复未通过格式或隐私检查，原有译注已保留。"
                            + "请从第 " + firstGap.page() + " 页第 " + firstGap.part() + " 段开始核对。";
                }
            } catch (InterruptedException interrupted) {
                status = PAUSED;
            } catch (StudioConsent.Unavailable unavailable) {
                status = unavailable.getMessage();
            } catch (IOException | RuntimeException failure) {
                status = "未取得完整译注或无法保存，请核对原稿、预算、网络和档案。未重发。";
            }
            String total = "已保存 " + count + " / " + batch.size() + " 段。"
                    + (repaired == 0 ? "" : "其中补译 " + repaired + " 段。");
            boolean updated = count > 0;
            String result = status;
            return () -> {
                if (active != channel) return;
                active = null;
                if (!stillReading(s, selected)) return;
                s.message = total + (cancelled ? PAUSED : result);
                if (updated && !cancelled && mode.equals("source") && entries[index] != null) parallel(s);
            };
        });
    }

    private void saved(int at, Entry entry) {
        if (entries[at] == null) completed++;
        entries[at] = entry;
        if (index == at) page.reset();
    }

    private void parallel(ResearchSession s) {
        try { select(index, "parallel"); }
        catch (IOException unavailable) { s.message = "译注已保存，无法记录当前阅读位置。"; }
    }

    void cancel() {
        // Stop the loop synchronously even if transport shutdown is slow or clears an interrupt.
        cancelled = true;
        var channel = active;
        if (channel != null) Thread.startVirtualThread(channel::close);
    }
}
