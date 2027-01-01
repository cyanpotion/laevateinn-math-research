package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages.Passage;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.window.ChatFilePicker;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.StringJoiner;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/** Per-conversation snapshots. Only the game thread mutates the selection. */
final class StudioChatAttachments {
    enum Origin { NONE, TOPIC, MANUSCRIPT, IMPORTED }
    // Independent collections can contain different papers with the same id and edition.
    private record Key(Path directory, String identity, int edition) {
        static Key file(ChatDocument document) { return new Key(null, document.digest(), -1); }
        @Override public String toString() { return "Key[local]"; }
    }
    private record Reading(Key key, Notebook library, Origin origin, Passage passage) {}

    private record Selection(ChatDocument document, IntFunction<String> prefix) {
        String display(int number) { return prefix.apply(number) + label(document); }

        static Selection numberedFile(ChatDocument document) {
            // The number follows the current manifest. The content code follows the file across reselection.
            String code = document.digest().substring(0, 8);
            return new Selection(document, number -> "第 " + number + " 份 · 本机 #" + code + " · ");
        }
    }

    private enum Failure {
        SENSITIVE("疑含密码或密钥"), INTERRUPTED("读取中断"), UNREADABLE("读取失败");

        final String label;
        Failure(String label) { this.label = label; }

        static Failure of(Exception failure) {
            if (failure instanceof ChatDocument.SensitiveContent) return SENSITIVE;
            return failure instanceof InterruptedIOException ? INTERRUPTED : UNREADABLE;
        }

        static String retry(boolean sensitive) {
            return sensitive ? "请移除敏感内容后重选。" : "请重新选择。";
        }
    }

    private static final int ROWS = 6;
    private final LinkedHashMap<Key, Selection> selected = new LinkedHashMap<>();
    private List<Paper> catalog = List.of();
    private List<Paper> choices = List.of();
    private boolean panel, shelf, busy;
    private String notice = "";
    private Reading reading;
    private int page;
    private volatile int request;
    private Notebook library;
    Consumer<ChatFilePicker.Reply> chooser;

    List<ChatDocument> documents() { return selected.values().stream().map(Selection::document).toList(); }
    List<String> labels() { return labels(0, count()); }
    private List<String> labels(int offset, int limit) {
        var labels = new ArrayList<String>();
        int number = 0;
        for (var item : selected.values()) {
            if (++number <= offset) continue;
            labels.add(item.display(number));
            if (labels.size() == limit) break;
        }
        return List.copyOf(labels);
    }
    // The first attachment and selected passage determine which material an example describes.
    record Focus(Key key, String digest, int page, int part, Origin origin) {
        @Override public String toString() { return "Focus[local]"; }
    }

    Focus focus() {
        if (selected.isEmpty()) return null;
        var first = selected.firstEntry();
        var document = first.getValue().document();
        return new Focus(first.getKey(), document.digest(), document.page(),
                passage() == null ? 0 : passage().part(), origin());
    }

    ChatDocument automatic() { return reading == null ? null : selected.get(reading.key()).document(); }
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

    private static Key key(Paper paper, int edition) { return new Key(paper.directory(), paper.id(), edition); }
    private static String title(Paper paper, int edition) { return paper.title() + " · 第 " + edition + " 版"; }

    // Use the full shelf for cover numbering, including papers unavailable for attachment.
    // Only the desktop needs this prefix. The model identifies snapshots by their turn-local number.
    private static String prefix(List<Paper> papers, Paper paper) {
        int index = -1;
        boolean duplicate = false;
        for (int i = 0; i < papers.size(); i++) {
            var other = papers.get(i);
            if (other.id().equals(paper.id())) index = i;
            else if (other.title().equals(paper.title())) duplicate = true;
            if (index >= 0 && duplicate) return StudioLibrary.shortId(papers, index) + " ";
        }
        return "";
    }

    static String label(ChatDocument doc) {
        return doc.kind() == ChatDocument.Kind.PDF
                ? "第 " + doc.page() + " / " + doc.pages() + " 页 · " + doc.title() : doc.title();
    }
    String summary() {
        if (selected.isEmpty()) return "";
        return (count() > 1 ? "共 " + count() + " 份 · " : "") + selected.firstEntry().getValue().display(1);
    }
    List<String> rows() {
        if (shelf) return choices.stream().skip((long) page * ROWS).limit(ROWS)
                .map(book -> prefix(catalog, book) + title(book, book.versions().size())).toList();
        return labels(page * ROWS, ROWS);
    }
    ChatDocument documentAt(int row) {
        if (shelf || row < 0 || row >= ROWS) return null;
        return selected.values().stream().skip((long) page * ROWS + row)
                .map(Selection::document).findFirst().orElse(null);
    }
    boolean checked(int row) {
        if (!shelf) return true;
        Paper book = choices.get(page * ROWS + row);
        return selected.containsKey(key(book, book.versions().size()));
    }
    void close() {
        panel = shelf = false;
        page = 0;
        catalog = choices = List.of();
    }

    void clear() {
        request++;
        selected.clear();
        reading = null;
        busy = false;
        notice = "";
        page = 0;
    }

    void show() { panel = true; }

    void add(ChatDocument document) {
        if (selected.values().stream().anyMatch(other -> other.document().digest().equals(document.digest()))) return;
        boolean sameName = false;
        for (var entry : selected.entrySet()) {
            var other = entry.getValue().document();
            if (entry.getKey().directory() != null || !other.title().equals(document.title())) continue;
            // Leave the code on the surviving snapshot after removal so the player can check which one remains.
            entry.setValue(Selection.numberedFile(other));
            sameName = true;
        }
        selected.put(Key.file(document), sameName ? Selection.numberedFile(document) : new Selection(document, _ -> ""));
    }

    private int start(String message) {
        notice = message;
        busy = true;
        return ++request;
    }

    private void finish(ResearchSession s, int serial, Notebook notebook, Runnable apply) {
        s.accountUpdate(() -> {
            if (request != serial || !busy) return;
            busy = false;
            notice = "";
            if (s.notebook == notebook) apply.run();
            else notice = "论文库已切换，请重新选择。";
            if (s.chat.attachments() == this) s.chat.checkDraftFocus();
            page = Math.min(page, pages() - 1);
        });
    }

    /** Only "explain this paper" binds a chat to a project. An ordinary file attachment does not. */
    StudioProviders.Manuscript manuscript(ResearchSession room, java.util.UUID owner) {
        return reading == null ? null : new StudioProviders.Manuscript(
                room, reading.library().store(), reading.key().identity(), owner);
    }

    boolean readingSamePaper(ResearchSession s) {
        return reading != null && reading.library() == s.notebook && s.paper != null
                && reading.key().equals(key(s.paper, reading.key().edition()));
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
        var key = key(paper, version);
        var collection = notebook.collection();
        String prefix = prefix(fromDesk ? s.papers : catalog, paper);
        String source = fromDesk ? "当前材料" : "书架材料";
        int job = start("正在读取" + source + "…");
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
                    var selection = new Selection(doc, _ -> collection.equals(s.notebook.collection())
                            ? prefix : "其他论文库 · " + prefix);
                    selected.remove(Key.file(doc));
                    if (fromDesk) {
                        reading = new Reading(key, notebook, origin,
                                doc.kind() == ChatDocument.Kind.PDF ? s.readTools.passage(s) : null);
                        selected.putFirst(key, selection);
                    } else selected.put(key, selection);
                    library = notebook;
                });
            } catch (IOException | RuntimeException failure) {
                var problem = Failure.of(failure);
                finish(s, job, notebook, () -> {
                    notice = source + problem.label + "，未加入。" + Failure.retry(problem == Failure.SENSITIVE);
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
                    catalog = inventory.papers();
                    choices = books;
                    if (inventory.unavailable() > 0) notice = "有 " + inventory.unavailable() + " 份存档暂时无法读取。";
                });
            } catch (IOException | RuntimeException bad) {
                finish(s, job, notebook, () -> notice = "书架暂时无法读取。");
            }
        });
    }

    private static String fileNotice(EnumMap<Failure, Integer> failures) {
        var summary = new StringJoiner("、");
        failures.forEach((problem, count) -> summary.add(count + " 份" + problem.label));
        return summary + "，未加入。" + Failure.retry(failures.containsKey(Failure.SENSITIVE));
    }

    // Never forward a platform diagnostic, which may include a path or file contents.
    private static String pickerNotice(String warning) {
        return switch (warning) {
            case "已有附件选择窗口，请先完成或取消选择。", "无法选择聊天附件，请重试。",
                 "未能读取所选文件，请核对格式和权限。" -> warning;
            case null, default -> "文件选择失败，请重试。";
        };
    }

    void files(ResearchSession s, Consumer<ChatFilePicker.Reply> picker) {
        var previous = notice;
        int job = start("正在选择文件…");
        var notebook = s.notebook;
        ChatFilePicker.Reply reply = (paths, warning) -> Thread.startVirtualThread(() -> {
            if (request != job) return;
            if (paths.isEmpty()) {
                String message = "".equals(warning) ? previous : pickerNotice(warning);
                finish(s, job, notebook, () -> notice = message);
                return;
            }
            s.accountUpdate(() -> {
                if (request == job && busy) notice = "正在读取所选文件…";
            });
            var result = new ArrayList<ChatDocument>();
            var failures = new EnumMap<Failure, Integer>(Failure.class);
            for (var path : paths) {
                if (request != job) return;
                try {
                    result.add(ChatDocument.file(path));
                } catch (IOException | RuntimeException badFile) {
                    failures.merge(Failure.of(badFile), 1, Integer::sum);
                }
            }
            finish(s, job, notebook, () -> {
                if (!result.isEmpty()) {
                    result.forEach(this::add);
                    shelf = false;
                    page = pages() - 1;
                }
                if (!failures.isEmpty()) notice = fileNotice(failures);
            });
        });
        try {
            if (picker == null) ChatFilePicker.choose(s.language.texts(), reply);
            else picker.accept(reply);
        } catch (RuntimeException unavailable) {
            finish(s, job, notebook, () -> notice = "文件选择失败，请重试。");
        }
    }

    // File lists can also expose text paths. Let only ordinary text fall through to the editor.
    boolean paste(ResearchSession s, Clipboard clipboard, boolean running) {
        try {
            var target = clipboard == null ? Toolkit.getDefaultToolkit().getSystemClipboard() : clipboard;
            var contents = target.getContents(null);
            if (contents == null) return false;
            boolean files = contents.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
            if (!files && !contents.isDataFlavorSupported(DataFlavor.imageFlavor)) return false;
            if (busy()) return true;
            if (running) {
                notice = "请在本轮结束后再粘贴附件。";
                return true;
            }
            if (files) {
                var paths = new ArrayList<Path>();
                if (contents.getTransferData(DataFlavor.javaFileListFlavor) instanceof List<?> items) {
                    for (var item : items) {
                        if (!(item instanceof File file)) throw new IOException();
                        paths.add(file.toPath());
                    }
                }
                if (paths.isEmpty()) throw new IOException();
                files(s, reply -> reply.complete(paths, ""));
            } else if (contents.getTransferData(DataFlavor.imageFlavor) instanceof Image image) {
                screenshot(s, image);
            } else throw new IOException();
        } catch (java.awt.HeadlessException unavailable) {
            return false;
        } catch (UnsupportedFlavorException | IOException | RuntimeException | java.awt.AWTError unavailable) {
            notice = "无法读取剪贴板，请重新复制后粘贴。";
        }
        return true;
    }

    private void screenshot(ResearchSession s, Image image) {
        var notebook = s.notebook;
        int job = start("正在读取截图…");
        Thread.startVirtualThread(() -> {
            try {
                var snapshot = ChatDocument.screenshot(image);
                finish(s, job, notebook, () -> {
                    add(snapshot);
                    shelf = false;
                    page = pages() - 1;
                });
            } catch (IOException unavailable) {
                finish(s, job, notebook, () -> notice = "无法读取截图，请重新复制。");
            }
        });
    }

    void toggle(ResearchSession s, int row) {
        if (busy || row < 0 || row >= rows().size()) return;
        int index = page * ROWS + row;
        Key key;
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

    void press(ResearchSession s, String id) {
        if (id.equals("chat_attach_done")) { close(); return; }
        if (id.equals("chat_attachments")) { show(); return; }
        if (!panel || busy) return;
        switch (id) {
            case "chat_files" -> files(s, chooser);
            case "chat_shelf" -> pickShelf(s);
            case "chat_selected" -> { shelf = false; page = 0; }
            case "chat_attach_next" -> scroll(-1);
            case "chat_attach_prev" -> scroll(1);
            default -> {
                if (!id.matches("chat_attach_[0-5]")) return;
                toggle(s, id.charAt(id.length() - 1) - '0');
            }
        }
    }
}
