package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.RevisionRecovery;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Native manuscript editor. Only the game thread owns the session and uncommitted text. */
final class StudioArticle {
    @FunctionalInterface interface Saved { void accept(Paper paper) throws IOException; }

    private static final String FORMAL = "正式排版  ·  确认后在本机用 pdfLaTeX 编译，成功才归档源码、PDF 和构建记录到本机 Git。"
            + "\n首行英文标题，换行写英文正文。用 # 标题 分节，$x$ 写行内公式，\\[x\\] 写独立公式。";
    private static final String QUICK = "快速笔记  ·  首行标题，换行写正文。确认后保存到本机 Git。"
            + "\n只生成纯文本预览，公式照录，不编译 TeX。";
    private static final String RETRY = "输入仅暂存在本次游戏中。请再点同一编辑按钮取回。";
    private static final String CHANGED = "研究记录、工作稿或版本已变化，请先核对本篇最新存档。";
    private static final String KEEP_ARTICLE = "本版为正式稿，请使用正式排版继续改稿，不能存为快速笔记。";
    private static final Pattern LATIN = Pattern.compile("\\p{IsLatin}");

    // A failed edit belongs to one paper and one operation. Never rebase it onto a newer edition.
    private record Slot(Path directory, String id, boolean formal) { }
    private record Buffer(int edition, Optional<Notebook.Draft> original, String value, int errorLine) { }
    private final Map<Slot, Buffer> buffers = new HashMap<>();

    // Quick notes saved through save_draft may have a multiline title. The editor reserves one line for it.
    private static String editorTitle(Notebook.Draft draft) {
        return draft.title().replaceAll("\\R", " ");
    }

    /** Recognize the canonical source independently of the availability of a build receipt. */
    static boolean isArticle(Notebook book, Paper paper, int edition) throws IOException {
        return edition > 0 && edition <= paper.versions().size()
                && ArticleSource.read(book.store().readVersion(paper.id(), edition)).isPresent();
    }

    /** Also used by the quick-save command and by the discussion proposal editor. */
    static void checkQuick(Notebook book, Paper paper, int edition) throws IOException {
        current(book, paper, edition);
        if (isArticle(book, paper, edition)) throw new IOException(KEEP_ARTICLE);
    }

    private static ResearchRun current(Notebook book, Paper paper, int edition) throws IOException {
        if (paper == null || edition != paper.versions().size()
                || !paper.equals(book.store().open(paper.id()))) {
            throw new IOException(CHANGED);
        }
        var workflow = book.readWorkflow(paper.id());
        if (workflow.kind() != Notebook.Kind.NOTES) throw new IOException(CHANGED);
        var run = workflow.run().orElseThrow(() -> new IOException(CHANGED));
        if (run.pending() != null) throw new IOException("请先核对本篇尚未结束的请求。");
        return run;
    }

    private static boolean editable(ResearchSession s) {
        return (s.screen == ResearchSession.Screen.DESK || s.screen == ResearchSession.Screen.PAPER_TOOLS)
                && s.kind == Notebook.Kind.NOTES && s.paper != null && s.edition == s.paper.versions().size()
                && s.run != null && s.run.pending() == null && !s.automating() && s.progress.isEmpty();
    }

    private record Selection(Notebook book, Paper paper, int edition, ResearchRun run, ResearchSession.Screen screen) {
        boolean matches(ResearchSession s) {
            return book == s.notebook && paper == s.paper && edition == s.edition
                    && run.equals(s.run) && screen == s.screen && editable(s);
        }

        Optional<Notebook.Draft> draft() throws IOException {
            if (!run.equals(current(book, paper, edition))) throw new IOException(CHANGED);
            var draft = book.draft(paper.id());
            if (draft.isPresent() != (edition > 0)) throw new IOException(CHANGED);
            return draft;
        }

        Optional<Notebook.Draft> recovery(Path profile) throws IOException {
            return RevisionRecovery.load(book, paper.id(), edition, profile);
        }
    }

    void request(ResearchSession s, boolean formal, StudioCanvas.Control anchor, Saved saved) throws IOException {
        if (!editable(s) || s.editor == null) {
            s.message = "只能编辑本篇最新稿，请先结束在途任务并核对未结请求。";
            return;
        }
        var selected = new Selection(s.notebook, s.paper, s.edition, s.run, s.screen);
        var slot = new Slot(s.paper.directory(), s.paper.id(), formal);
        var pending = buffers.get(slot);
        var original = selected.draft();
        if (pending != null && (pending.edition != s.edition || !pending.original.equals(original))) {
            s.edit("这份暂存基于旧稿，请先复制需要的内容，再从最新版改稿。确认后清除暂存，取消保留。不会写入论文。",
                    pending.value, ignored -> buffers.remove(slot, pending));
            return;
        }
        if (!formal && isArticle(s.notebook, s.paper, s.edition)) {
            s.message = KEEP_ARTICLE;
            return;
        }
        // Capture the text before the selection check: even a late callback must be recoverable.
        Consumer<String> submit = value -> {
            var input = new Buffer(selected.edition, original, value, 0);
            buffers.put(slot, input);
            if (!selected.matches(s)) {
                s.message = CHANGED + RETRY;
                return;
            }
            s.async(formal ? "正在本机排版并核对 PDF…" : "正在保存快速笔记…",
                    () -> save(s, selected, slot, input, saved));
        };
        String caption = caption(formal, original);
        if (pending != null) {
            String location = pending.errorLine > 0 ? "报错位置为" + position(pending.errorLine) + "。" : "";
            String details = formal && original.isPresent()
                    ? comparison(selected.edition, editorText(original.get()), pending.value) : "";
            s.editor.request("已取回上次未保存的输入。\n" + location + details + caption, pending.value, submit);
            if (pending.errorLine > 0) s.form.articleError(submit, pending.errorLine);
            return;
        }
        String initial = original.map(StudioArticle::editorText).orElse("");
        Optional<Notebook.Draft> recovery;
        try {
            recovery = formal && original.isPresent() ? selected.recovery(s.profile) : Optional.empty();
        } catch (IOException | SecurityException unavailable) {
            s.editor.request("编辑原稿  ·  本机待修稿无法读取。\n" + caption, initial, submit);
            return;
        }
        if (recovery.isEmpty()) {
            s.editor.request(caption, initial, submit);
            return;
        }
        var candidate = recovery.orElseThrow();
        s.picker.open("本机有待修稿", List.of("继续编辑原稿", "载入待修稿", "逐段核对"), 0,
                anchor.x(), anchor.y(), anchor.w(), anchor.h(), index -> {
            if (!valid(s, selected, slot, original, index == 0 ? Optional.empty() : recovery)) return;
            if (index == 0) {
                s.editor.request(caption, initial, submit);
                return;
            }
            Consumer<String> confirm = value -> {
                if (valid(s, selected, slot, original, recovery)) submit.accept(value);
                else if (selected.matches(s)) s.editor.request("底稿或待修稿已变化  ·  未保存。请先复制需要的文字，再重新核对。",
                        value, ignored -> { });
            };
            if (index == 2) {
                StudioRevision.open(s, anchor, initial, editorText(candidate), merged -> {
                    if (!valid(s, selected, slot, original, recovery)) {
                        if (selected.matches(s)) s.editor.request("底稿或待修稿已变化  ·  未保存。请先复制核对结果。",
                                merged, ignored -> { });
                        return;
                    }
                    s.editor.request("核对全文  ·  可继续编辑。确认后在本机排版并另存新版，取消退出本轮。\n"
                            + StudioArticleComparison.notes(selected.edition, initial, merged) + "\n" + caption,
                            merged, confirm);
                });
            } else {
                String value = editorText(candidate);
                s.editor.request("待修稿  ·  上次编译未通过，原稿未改动。\n"
                        + comparison(selected.edition, initial, value) + caption(true, recovery), value, confirm);
            }
        });
    }

    private boolean valid(ResearchSession room, Selection selected, Slot slot, Optional<Notebook.Draft> original,
                          Optional<Notebook.Draft> candidate) {
        try {
            if (!selected.matches(room) || buffers.containsKey(slot) || !original.equals(selected.draft())) {
                room.message = CHANGED;
            } else if (candidate.isPresent() && !candidate.equals(selected.recovery(room.profile))) {
                room.message = "待修稿已变化，请重新打开编辑器选择。";
            } else return true;
        } catch (IOException | SecurityException unavailable) {
            room.message = "无法核对底稿，请重新打开编辑器。";
        }
        return false;
    }

    private static String comparison(int edition, String saved, String pending) {
        return "可翻页核对，确认后重新排版并另存新版。\n"
                + StudioArticleComparison.notes(edition, saved, pending) + "\n";
    }

    private static String editorText(Notebook.Draft draft) {
        return editorTitle(draft) + "\n" + draft.body();
    }

    private static String position(int editorLine) {
        return editorLine == 1 ? "标题行" : "正文第 " + (editorLine - 1) + " 行";
    }

    private static String caption(boolean formal, Optional<Notebook.Draft> draft) {
        String text = (formal ? FORMAL : QUICK) + "\n只在本机保存新版本，不上传，不推进研究步骤。";
        if (draft.isPresent() && !draft.get().title().equals(editorTitle(draft.get()))) {
            text += formal ? "\n原题分行，正式稿将用单行标题，请核对首行。"
                    : "\n原题合并为一行显示，首行不改会保留原题分行。";
        }
        return text;
    }

    private Runnable save(ResearchSession s, Selection selected, Slot slot, Buffer input, Saved saved) {
        String[] lines = input.value.split("\\r\\n|\\r|\\n", 2);
        if (lines.length != 2 || lines[0].isBlank() || lines[1].isBlank()
                || slot.formal && (!LATIN.matcher(lines[0]).find() || !LATIN.matcher(lines[1]).find())) {
            return () -> s.message = "请在首行写英文标题，换行写英文正文。" + RETRY;
        }
        Paper result;
        try {
            if (!input.original.equals(selected.draft())) return () -> s.message = CHANGED + RETRY;
            if (slot.formal) {
                result = selected.book.saveArticle(slot.id, input.edition, lines[0].strip(), lines[1]);
            } else {
                checkQuick(selected.book, selected.paper, input.edition);
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                String title = input.original.filter(d -> editorTitle(d).equals(lines[0]))
                        .map(Notebook.Draft::title).orElse(lines[0].strip());
                result = selected.book.saveDraft(slot.id, input.edition, title, lines[1]);
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            return () -> s.message = "已中止操作，请核对存档。" + RETRY;
        } catch (ArticleSource.LineError error) {
            int line = error.editorLine();
            return () -> {
                if (!buffers.replace(slot, input, new Buffer(input.edition, input.original, input.value, line))
                        || !selected.matches(s)) return;
                String button = s.formalArticle ? "编辑正式稿" : "正式排版";
                s.message = position(line) + "排版报错。点「" + button + "」定位，输入仅在本次游戏暂存。";
            };
        } catch (PaperPdf.PageLimitExceeded limit) {
            return () -> s.message = limit.getMessage() + "未保存，请精简稿件。" + RETRY;
        } catch (IOException | RuntimeException failure) {
            // Native TeX and filesystem errors may contain paths and private manuscript fragments.
            String hint = slot.formal ? "未确认排版成功，请检查公式、本机 pdfLaTeX 与最新存档。" : "未确认保存成功，请核对最新存档。";
            return () -> s.message = hint + RETRY;
        }
        return () -> {
            buffers.remove(slot, input);
            if (!selected.matches(s)) return;
            try {
                saved.accept(result);
                s.message = slot.formal ? "已编译并保存正式稿、PDF 和构建记录。证明和引用仍需核对。"
                        : "已保存快速笔记和纯文本预览，尚未编译 TeX。";
            } catch (IOException | RuntimeException failedToOpen) {
                s.message = "新版本已保存，请从书架重新打开本篇。";
            }
        };
    }
}
