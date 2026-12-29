package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages.Passage;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.window.ChatFilePicker;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;

/** Per-conversation snapshots. Only the game thread mutates the selection. */
final class StudioChatAttachments {
    enum Origin { NONE, TOPIC, MANUSCRIPT, IMPORTED }
    private record Reading(String key, Notebook library, Origin origin, Passage passage) {}

    private static final int ROWS = 6;
    private final LinkedHashMap<String, ChatDocument> selected = new LinkedHashMap<>();
    private List<Paper> choices = List.of();
    private boolean panel, shelf, busy;
    private String notice = "";
    private Reading reading;
    private int page, request;
    private Notebook library;
    Consumer<ChatFilePicker.Reply> chooser = ChatFilePicker::choose;

    List<ChatDocument> documents() { return List.copyOf(selected.values()); }
    ChatDocument automatic() { return reading == null ? null : selected.get(reading.key()); }
    Origin origin() { return reading == null ? Origin.NONE : reading.origin(); }
    Passage passage() { return reading == null ? null : reading.passage(); }
    boolean open() { return panel; }
    boolean busy() { return busy; }
    boolean shelf() { return shelf; }
    boolean privateContent() { return panel || busy || !selected.isEmpty(); }
    String notice() { return notice; }
    int count() { return selected.size(); }
    int page() { return page; }
    int pages() { return Math.max(1, Math.ceilDiv(shelf ? choices.size() : count(), ROWS)); }
    void scroll(double offset) {
        if (offset != 0 && Double.isFinite(offset)) page = Math.clamp(page + (offset > 0 ? -1 : 1), 0, pages() - 1);
    }

    private static String key(Paper paper, int edition) { return paper.id() + "/" + edition; }
    private static String title(Paper paper, int edition) { return paper.title() + " · 第 " + edition + " 版"; }
    static String label(ChatDocument doc) {
        return doc.kind() == ChatDocument.Kind.PDF
                ? "第 " + doc.page() + " / " + doc.pages() + " 页 · " + doc.title() : doc.title();
    }
    String summary() {
        return selected.isEmpty() ? "" : (count() > 1 ? "共 " + count() + " 份 · " : "") + label(selected.firstEntry().getValue());
    }
    List<String> rows() {
        if (shelf) return choices.stream().skip((long) page * ROWS).limit(ROWS)
                .map(book -> title(book, book.versions().size())).toList();
        return selected.values().stream().skip((long) page * ROWS).limit(ROWS)
                .map(StudioChatAttachments::label).toList();
    }
    boolean checked(int row) {
        if (!shelf) return true;
        Paper book = choices.get(page * ROWS + row);
        return selected.containsKey(key(book, book.versions().size()));
    }
    void close() {
        panel = shelf = false;
        page = 0;
        choices = List.of();
    }

    void add(ChatDocument document) {
        if (selected.values().stream().noneMatch(other -> other.digest().equals(document.digest())))
            selected.put(document.digest(), document);
    }

    private int start(String message) {
        notice = message;
        busy = true;
        return ++request;
    }

    private void finish(ResearchSession s, int serial, Notebook notebook, Runnable apply) {
        s.postChatUpdate(() -> {
            if (request != serial) return;
            busy = false;
            notice = "";
            if (s.notebook == notebook) apply.run();
            else notice = "论文库已切换，请重新选择。";
            page = Math.min(page, pages() - 1);
        });
    }

    void reading(ResearchSession s) {
        var paper = s.paper;
        int version = s.edition;
        boolean valid = paper != null && version >= 0 && version <= paper.versions().size()
                && (version > 0 || paper.versions().isEmpty());
        boolean pdf = valid && version > 0 && paper.versions().get(version - 1).pdf().isPresent();
        int at = pdf ? s.page + 1 : 1;
        if (reading != null) {
            if (pdf && reading.library() == s.notebook && reading.key().equals(key(paper, version))
                    && automatic().page() == at && s.readTools.matches(automatic().digest())) {
                reading = new Reading(reading.key(), reading.library(), reading.origin(), s.readTools.passage(s));
                return;
            }
            selected.remove(reading.key());
            reading = null;
        }
        if (valid) load(s, paper, version, at, true);
    }

    private static ChatDocument material(Notebook notebook, Paper paper, int version, int at, Origin origin)
            throws IOException {
        String id = paper.id();
        if (version == 0) {
            if (origin != Origin.TOPIC) throw new IOException();
            var topic = notebook.origin(id).orElseThrow(IOException::new);
            return ChatDocument.text(paper.title() + " · 开题题面（尚无已保存稿件）", topic.question());
        }
        String title = title(paper, version);
        if (paper.versions().get(version - 1).pdf().isPresent())
            return ChatDocument.pdf(title, notebook.readingPdf(id, version).bytes(), at);

        // The editor buffer, working copy and repair proposals are outside this edition.
        String text;
        if (origin == Origin.IMPORTED) {
            if (version != 1) throw new IOException();
            text = notebook.legacySource(id).orElseThrow(IOException::new);
        } else {
            var draft = notebook.draft(id, version);
            text = draft.isPresent() ? draft.get().title() + "\n\n" + draft.get().body()
                    : notebook.store().readVersion(id, version);
        }
        if (text.isBlank()) throw new IOException();
        return ChatDocument.text(title + " · 已存档正文", text);
    }

    private void load(ResearchSession s, Paper paper, int version, int at, boolean fromDesk) {
        var notebook = s.notebook;
        String key = key(paper, version);
        int job = start("正在读取「" + paper.title() + "」…");
        Thread.startVirtualThread(() -> {
            try {
                var origin = notebook.kind(paper.id()) == Notebook.Kind.IMPORTED ? Origin.IMPORTED
                        : version == 0 ? Origin.TOPIC : Origin.MANUSCRIPT;
                var doc = material(notebook, paper, version, at, origin);
                finish(s, job, notebook, () -> {
                    if (fromDesk && (s.paper != paper || s.edition != version
                            || doc.kind() == ChatDocument.Kind.PDF && (s.page + 1 != at || !s.readTools.matches(doc.digest())))) {
                        notice = "阅读位置或稿件已变化，请重新打开本篇核对。";
                        return;
                    }
                    selected.remove(doc.digest());
                    if (fromDesk) {
                        reading = new Reading(key, notebook, origin,
                                doc.kind() == ChatDocument.Kind.PDF ? s.readTools.passage(s) : null);
                        selected.putFirst(key, doc);
                    } else selected.put(key, doc);
                    library = notebook;
                });
            } catch (IOException | RuntimeException failure) {
                finish(s, job, notebook, () -> {
                    notice = "未能附上这份材料，请检查原件或重新选择。";
                    if (fromDesk) panel = true;
                });
            }
        });
    }

    private void pickShelf(ResearchSession s) {
        int job = start("正在读取书架…");
        var notebook = s.notebook;
        Thread.startVirtualThread(() -> {
            try {
                var inventory = StudioCollectionSwitch.Shelf.read(notebook);
                var books = inventory.papers().stream().filter(p -> !p.versions().isEmpty()).toList();
                finish(s, job, notebook, () -> {
                    if (!panel) return;
                    shelf = true;
                    page = 0;
                    library = notebook;
                    choices = books;
                    if (inventory.unavailable() > 0) notice = "有 " + inventory.unavailable() + " 份存档暂时无法读取。";
                });
            } catch (IOException | RuntimeException bad) {
                finish(s, job, notebook, () -> notice = "书架暂时无法读取。");
            }
        });
    }

    private void files(ResearchSession s) {
        int job = start("正在选择文件…");
        var notebook = s.notebook;
        chooser.accept((paths, warning) -> Thread.startVirtualThread(() -> {
            var result = new ArrayList<ChatDocument>();
            for (var path : paths) {
                try {
                    result.add(ChatDocument.file(path));
                } catch (IOException | RuntimeException badFile) {
                    // Keep the readable selections, without exposing a path in a failure message.
                }
            }
            finish(s, job, notebook, () -> {
                if (!paths.isEmpty()) {
                    result.forEach(this::add);
                    shelf = false;
                    page = pages() - 1;
                }
                notice = result.size() == paths.size() ? warning
                        : "有 " + (paths.size() - result.size()) + " 份文件未加入，请检查格式、权限或敏感信息。";
            });
        }));
    }

    void press(ResearchSession s, String id) {
        if (id.equals("chat_attach_done")) { close(); return; }
        if (id.equals("chat_attachments")) { panel = true; return; }
        if (!panel || busy) return;
        notice = "";
        switch (id) {
            case "chat_files" -> files(s);
            case "chat_shelf" -> pickShelf(s);
            case "chat_selected" -> { shelf = false; page = 0; }
            case "chat_attach_next" -> scroll(-1);
            case "chat_attach_prev" -> scroll(1);
            default -> {
                if (!id.matches("chat_attach_[0-5]")) return;
                int row = id.charAt(id.length() - 1) - '0';
                if (row >= rows().size()) return;
                int index = page * ROWS + row;
                String key;
                if (shelf) {
                    if (library != s.notebook) { pickShelf(s); return; }
                    Paper book = choices.get(index);
                    int version = book.versions().size();
                    if (!checked(row)) { load(s, book, version, 1, false); return; }
                    key = key(book, version);
                } else key = List.copyOf(selected.keySet()).get(index);
                if (reading != null && key.equals(reading.key())) reading = null;
                selected.remove(key);
                page = Math.min(page, pages() - 1);
            }
        }
    }
}
