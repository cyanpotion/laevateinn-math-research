package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.window.TextEditor;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.mcp.AutomationTarget;

import javax.imageio.ImageIO;
import java.awt.Desktop;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;

/** The only UI and automation owner of the active notebook. */
public final class ResearchSession implements AutomationTarget, AutoCloseable {
    enum Screen { ROOM, POOL, LIBRARY, DESK, SETTINGS, REPLY, READER }
    private final boolean nativeMode;
    private final StudioCanvas canvas = new StudioCanvas();
    private final Path home, profile;
    private Supplier<BufferedImage> capture;
    private TextEditor editor;
    private boolean quit;
    private long revision, rendered = -1;
    private Thread worker;
    private final ConcurrentLinkedQueue<Runnable> updates = new ConcurrentLinkedQueue<>();
    private int task;
    private int greeting;
    private Screen returnTo = Screen.ROOM;

    Screen screen = Screen.ROOM;
    String hovered = "", message = "早呀。窗边的位子给你留着呢。今天想从哪一个问题开始？";
    String reply = "", progress = "";
    int replyPage, replyPages;
    final Advisor advisor;
    Notebook notebook;
    Path collection;
    LeanToolchains.Selection lean;
    LeanToolchains.Catalog releases = LeanToolchains.offline();
    List<Card> cards = List.of();
    List<Paper> papers = List.of();
    List<Notebook.Kind> kinds = List.of();
    boolean trash;
    int selected, shelf;
    Paper paper;
    ResearchRun run;
    Notebook.Kind kind;
    BufferedImage pdf;
    int page, pages, edition, readOffset;
    String question = "";

    /** Construct a local room without starting a network session. */
    public ResearchSession(Path home, Path profile, boolean nativeMode) throws IOException {
        this.home = home.toAbsolutePath().normalize();
        this.profile = Files.createDirectories(profile).toAbsolutePath().normalize();
        this.nativeMode = nativeMode;
        lean = LeanToolchains.choose(setting("lean", "stable"));
        collection = Path.of(setting("collection", this.home.resolve("researches").toString()));
        notebook = new Notebook(this.home, this.profile, collection);
        refresh();
        advisor = new Advisor(this.home, this.profile);
    }

    private String setting(String key, String fallback) throws IOException {
        Path path = profile.resolve(key + ".txt");
        return Files.exists(path) ? Files.readString(path).strip() : fallback;
    }

    private void store(String key, String value) throws IOException {
        Path path = profile.resolve(key + ".txt");
        Files.writeString(path, value);
    }

    private void refresh() throws IOException {
        cards = notebook.topics().cards().reversed().stream().filter(c -> c.trashed() == trash).toList();
        selected = Math.clamp(selected, 0, Math.max(0, cards.size() - 1));
        papers = notebook.store().list();
        var labels = new java.util.ArrayList<Notebook.Kind>();
        for (Paper book : papers) labels.add(notebook.kind(book.id()));
        kinds = List.copyOf(labels);
        shelf = Math.clamp(shelf, 0, Math.max(0, (papers.size() - 1) / 6));
    }

    private void open(Paper book, int version, int index) throws IOException {
        int v = version == 0 ? book.versions().size() : version;
        var file = v == 0 ? null : notebook.store().pdf(book.id(), v).orElseThrow(IOException::new);
        var preview = file == null ? null : PaperPdf.render(file, index, 1080);
        int count = file == null ? 0 : PaperPdf.pageCount(file);
        var state = notebook.run(book.id()).orElse(null);
        var source = notebook.origin(book.id()).map(Card::question).orElse("");
        kind = notebook.kind(book.id());
        paper = book;
        run = state;
        page = index;
        readOffset = 0;
        edition = v;
        pdf = preview;
        pages = count;
        question = source;
        screen = Screen.DESK;
        message = kind == Notebook.Kind.IMPORTED ? "这份 PDF 仅供阅读，原件保留在原处。"
                : v == 0 ? "先写下你确信的那一步吧。开题笔记保存在这篇论文自己的本地 Git 仓库。"
                : "你可以翻页、看旧版，或在本机打开论文目录。";
    }

    private void navigate(Screen next) throws IOException {
        if (next == Screen.DESK && paper == null) next = Screen.LIBRARY;
        if (next == Screen.POOL || next == Screen.LIBRARY) refresh();
        if (next == Screen.REPLY && screen != next) returnTo = screen;
        screen = next;
        message = switch (screen) {
            case ROOM -> "我们慢慢来。好问题值得在黑板上多留一会儿。";
            case POOL -> trash ? "丢弃的题目仍可放回思维池。" : "自己写的题目会收进琉璃卡。开题前，先读一读问题。";
            case LIBRARY -> "笔记、导入和已完成的论文分别标记。点选一本就能打开。";
            case READER -> "上下滚动，左右翻页。按 Esc 回到研究桌。";
            case DESK -> "每篇论文单独保存。博士的建议需要复核。";
            case SETTINGS -> "本地功能无需登录。使用 ChatGPT 方案可能消耗订阅用量或额度。";
            case REPLY -> "本次回复只在研究室暂存。请核对每一条论证与来源。";
        };
    }

    /** Called on the game thread after Swing events or async requests. */
    public void tick() {
        Runnable action;
        while ((action = updates.poll()) != null) action.run();
    }

    /** Current visual revision, used to avoid redundant GPU uploads. */
    public long revision() { return revision; }

    /** The frame belongs to the controller until the next visual change. */
    public BufferedImage render() {
        if (rendered != revision) {
            canvas.paint(this);
            rendered = revision;
        }
        return canvas.frame;
    }

    /** Update pointer feedback in logical coordinates. */
    public void hover(int x, int y) {
        render();
        String id = canvas.hit(x, y);
        if (!id.equals(hovered)) {
            hovered = id;
            revision++;
        }
    }

    /** Register the engine's framebuffer reader. */
    public void nativeCapture(Supplier<BufferedImage> capture) { this.capture = capture; }

    /** Register the native text input method. */
    public void nativeEditor(TextEditor editor) { this.editor = editor; }

    /** Whether an exit request was accepted. */
    public boolean quitting() { return quit; }

    @Override public List<Command> commands() { return StudioCommands.catalog(); }

    @Override public JsonNode state() {
        render();
        var result = JSON.createObjectNode().put("runtime", nativeMode ? "native" : "headless")
                .put("screen", screen.name()).put("revision", revision).put("trash", trash)
                .put("cards", cards.size()).put("papers", papers.size()).put("selected", selected)
                .put("readOffset", readOffset).put("edition", edition).put("pages", pages).put("page", pages == 0 ? 0 : page + 1)
                .put("step", run == null ? 0 : run.step()).put("status", run == null ? "NONE" : run.status().name())
                .put("busy", worker != null).put("shellEnabled", false).put("quitting", quit);
        if (!cards.isEmpty()) result.put("badge", cards.get(selected).badge());
        if (paper != null) result.put("kind", kind.name()).put("versions", paper.versions().size());
        var controls = result.putArray("controls");
        canvas.controls.forEach(c -> controls.addObject().put("id", c.id())
                .put("x", c.x() + c.w() / 2).put("y", c.y() + c.h() / 2).put("nativeOnly", c.nativeOnly()));
        return result;
    }

    @Override public byte[] screenshot() throws IOException {
        var out = new ByteArrayOutputStream();
        ImageIO.write(capture == null ? render() : capture.get(), "png", out);
        return out.toByteArray();
    }

    /** Only direct desktop events may open dialogs, start requests or access desktop integrations. */
    public JsonNode input(String command, ObjectNode args) {
        try {
            if (!command.equals("ui_click") && !command.equals("ui_key")) throw new IllegalArgumentException();
            return dispatch(command, args, true);
        } catch (RuntimeException error) {
            return JSON.createObjectNode().put("ok", false);
        }
    }

    @Override public JsonNode execute(String command, JsonNode args) {
        return dispatch(command, args, false);
    }

    private JsonNode dispatch(String command, JsonNode args, boolean local) {
        StudioCommands.check(command, args);
        render();
        try {
            switch (command) {
                case "ui_click" -> {
                    String id = canvas.hit(args.get("x").intValue(), args.get("y").intValue());
                    if (!id.isEmpty()) press(id, local);
                }
                case "ui_key" -> key(args.get("key").textValue(), local);
                case "press" -> press(args.get("id").textValue(), local);
                case "add_topic" -> add(args.get("title").textValue(), args.get("question").textValue());
                case "save_draft" -> save(args.get("title").textValue(), args.get("body").textValue());
                case "instruct" -> instruct(args.get("text").textValue());
                case "quit" -> quit = true;
                default -> throw new IllegalArgumentException();
            }
            return JSON.createObjectNode().put("ok", true);
        } catch (IOException | RuntimeException error) {
            message = "这次操作没有完成。请核对当前页面、输入、重复题目、Git 和目录权限。";
            if (!local) throw new IllegalArgumentException("Research room action unavailable");
            return JSON.createObjectNode().put("ok", false);
        } finally {
            revision++;
        }
    }

    private void key(String key, boolean local) throws IOException {
        String id = switch (key) {
            case "ALT+1" -> "room";
            case "ALT+2" -> "pool";
            case "ALT+3" -> "library";
            case "ALT+4" -> "settings";
            case "ESCAPE" -> screen == Screen.READER ? "reader_close" : screen == Screen.REPLY ? "back" : screen == Screen.DESK ? "library" : "room";
            case "LEFT" -> "previous";
            case "RIGHT" -> "next";
            case "UP" -> screen == Screen.READER ? "scroll_up" : "previous";
            case "DOWN" -> screen == Screen.READER ? "scroll_down" : "next";
            case "ENTER", "SPACE" -> screen == Screen.ROOM ? "pool" : screen == Screen.POOL ? "start" : "next";
            case "CTRL+V" -> screen == Screen.POOL ? "add" : "edit";
            case "TAB" -> screen == Screen.POOL ? "trash_view" : "pool";
            default -> "";
        };
        if (canvas.find(id) != null) press(id, local);
    }

    private void press(String id, boolean local) throws IOException {
        var control = canvas.find(id);
        if (control == null || control.nativeOnly() && !local) throw new IllegalStateException();
        if (control.nativeOnly()) {
            if ((id.equals("chat") || id.equals("discuss") || id.startsWith("draw_")) && !advisor.planEnabled()) {
                navigate(Screen.SETTINGS);
                message = "请先登录并授权 ChatGPT 方案。本地手录、编辑和阅读随时可用。";
                return;
            }
            external(id);
            return;
        }
        switch (id) {
            case "room" -> navigate(Screen.ROOM);
            case "pool", "notebook" -> navigate(Screen.POOL);
            case "library", "books" -> navigate(Screen.LIBRARY);
            case "settings" -> navigate(Screen.SETTINGS);
            case "desk", "reader_close" -> navigate(Screen.DESK);
            case "reader_page", "reader" -> navigate(Screen.READER);
            case "scroll_down" -> readOffset = Math.min(StudioReader.maxOffset(pdf), readOffset + StudioReader.STRIDE);
            case "scroll_up" -> readOffset = Math.max(0, readOffset - StudioReader.STRIDE);
            case "reply" -> navigate(Screen.REPLY);
            case "back" -> navigate(returnTo);
            case "face" -> message = switch (greeting++ % 3) {
                case 0 -> "哎，眼镜要歪啦。你是不是也看出这棵树少了一条边？";
                case 1 -> "嗯？先别擦黑板。我想再想想，那个等号真的成立吗？";
                default -> "你看，银杏叶又落了一片。正好拿来当书签。";
            };
            case "trash_view" -> { trash = !trash; selected = 0; navigate(Screen.POOL); }
            case "trash", "restore" -> {
                String cardId = cards.get(selected).id();
                if (trash) notebook.topics().restore(cardId);
                else notebook.topics().trash(cardId);
                refresh();
                message = trash ? "放回思维池了。" : "已经放进垃圾桶。以后还可以找回来。";
            }
            case "start" -> {
                String version = LeanToolchains.resolve(lean, releases).orElse("stable");
                var book = notebook.start(cards.get(selected).id(), version);
                refresh();
                open(book, 0, 0);
            }
            case "previous", "next" -> {
                int shift = id.equals("next") ? 1 : -1;
                switch (screen) {
                    case POOL -> selected += shift;
                    case LIBRARY -> shelf += shift;
                    case READER -> {
                        open(paper, edition, page + shift);
                        navigate(Screen.READER);
                    }
                    case DESK -> open(paper, edition, page + shift);
                    case REPLY -> replyPage += shift;
                    default -> throw new IllegalStateException();
                }
            }
            case "older", "newer" -> open(paper, edition + (id.equals("older") ? -1 : 1), 0);
            case "pause", "resume" -> checkpoint(id.equals("pause") ? run.pause() : run.resume());
            case "cancel" -> {
                worker.interrupt();
                progress = "正在取消…";
            }
            case "model", "effort" -> selectModel(id.equals("model"));
            default -> {
                if (!id.startsWith("book_")) throw new IllegalArgumentException();
                open(papers.get(Integer.parseInt(id.substring(5))), 0, 0);
            }
        }
    }

    private void add(String title, String text) throws IOException {
        if (screen != Screen.POOL || trash) throw new IllegalStateException();
        notebook.topics().add(title.strip(), text.strip());
        selected = 0;
        refresh();
        message = "收好了。琉璃卡代表手录，暂未参加学术评级。";
    }

    private void save(String title, String text) throws IOException {
        if (screen != Screen.DESK || edition != paper.versions().size()) throw new IllegalStateException();
        var saved = notebook.saveDraft(paper.id(), title.strip(), text);
        refresh();
        open(saved, 0, 0);
        message = "已保存英文笔记、排版源文件与纯文本预览。尚未编译 TeX 或核验证明。";
    }

    private void checkpoint(ResearchRun next) throws IOException {
        notebook.saveRun(paper.id(), next);
        run = next;
        message = "已保存本次研究记录。";
    }

    private void instruct(String text) throws IOException {
        if (screen != Screen.DESK || run == null) throw new IllegalStateException();
        checkpoint(run.instruct(UUID.randomUUID().toString(), text));
        message = "插话已记在本篇研究记录里，不会自动发送。";
    }

    private void selectModel(boolean change) {
        var models = advisor.listModels();
        var current = models.stream().filter(m -> m.slug().equals(advisor.model())).findFirst().orElse(null);
        var next = change || current == null ? models.get((models.indexOf(current) + 1) % models.size()) : current;
        var efforts = next.efforts();
        if (efforts.isEmpty()) efforts = List.of("xhigh", "high", "medium", "low");
        String effort = change ? (efforts.contains("xhigh") ? "xhigh" : efforts.getFirst())
                : efforts.get((efforts.indexOf(advisor.effort()) + 1) % efforts.size());
        advisor.select(next.slug(), effort);
        message = "已选择 " + next.slug() + " · " + effort + "，以实际请求结果为准。";
    }

    @FunctionalInterface private interface Edit { void accept(String value) throws IOException; }

    private void edit(String title, String initial, Edit edit) {
        var origin = screen;
        var book = paper;
        editor.request(title, initial, value -> {
            try {
                if (origin != screen || paper != book) throw new IllegalStateException();
                edit.accept(value);
            } catch (IOException | RuntimeException error) {
                message = "本次输入未能处理，请核对格式、重复项和本地文件。";
            }
            revision++;
        });
    }

    private void external(String id) throws IOException {
        switch (id) {
            case "add" -> edit("手录选题  ·  首行题名，换行写下研究问题", "", value -> {
                String[] parts = value.strip().split("\\R", 2);
                add(parts[0], parts.length > 1 ? parts[1] : parts[0]);
            });
            case "edit" -> {
                var old = notebook.draft(paper.id());
                String initial = old.map(d -> d.title() + "\n" + d.body()).orElse("");
                edit("英文草稿  ·  首行标题，其余为正文  ·  确认保存新版本", initial, value -> {
                    String[] parts = value.split("\\R", 2);
                    if (parts.length != 2) throw new IllegalArgumentException();
                    save(parts[0], parts[1]);
                });
            }
            case "note" -> edit("给本篇研究留一条指令  ·  仅存本机", "", this::instruct);
            case "import" -> edit("粘贴本机 PDF 绝对路径  ·  导入只读副本", "", value -> {
                Path path = Path.of(value.strip().replaceAll("^\"|\"$", ""));
                if (!path.isAbsolute()) throw new IllegalArgumentException();
                var imported = notebook.importPdf(path);
                refresh();
                open(imported, 0, 0);
            });
            case "folder" -> Desktop.getDesktop().open(notebook.store().open(paper.id()).directory().toFile());
            case "usage" -> Desktop.getDesktop().browse(URI.create("https://chatgpt.com/settings/usage"));
            case "collection" -> edit("输入现有论文集合的绝对路径  ·  仅切换，不搬移文件",
                    collection.toString(), value -> {
                        Path path = Path.of(value.strip());
                        if (!path.isAbsolute() || !Files.isDirectory(path)) throw new IllegalArgumentException();
                        var replacement = new Notebook(home, profile, path);
                        replacement.store().list();
                        store("collection", path.toString());
                        collection = path;
                        notebook = replacement;
                        paper = null;
                        run = null;
                        pdf = null;
                        pages = page = edition = 0;
                        refresh();
                        message = "已切换论文集合，旧目录和思维池中的关联保持不变。";
                    });
            case "identity" -> {
                var identity = new com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook(profile);
                edit("本地身份卡  ·  ORCID 仅核对格式  ·  不会自动署名或上传", identity.template(), value -> {
                    identity.save(value);
                    message = "身份卡已保存到本机，未添加到任何论文。";
                });
            }
            case "lean" -> edit("新论文的 Lean 版本  ·  stable 跟随最新正式版，也可填写具体版本",
                    lean.version(), value -> {
                        var choice = LeanToolchains.choose(value);
                        store("lean", choice.version());
                        lean = choice;
                        message = "已保存新论文使用的版本偏好，现有论文的锁定版本保持不变。";
                    });
            case "releases" -> {
                releases = LeanToolchains.offline(releases);
                async("正在核对官方 Lean 版本", () -> {
                    var catalog = LeanToolchains.fetchOfficial();
                    return () -> {
                        releases = catalog;
                        message = "已核实最新正式版 " + catalog.latestStable().orElseThrow() + "。";
                    };
                });
            }
            case "login" -> async("请在浏览器内完成登录和授权", () -> {
                advisor.login();
                return () -> message = advisor.planEnabled() ? "已获授权。符合条件的请求会使用 ChatGPT 方案或额度。"
                        : "已登录，尚未启用 ChatGPT 方案。";
            });
            case "logout" -> async("正在断开连接", () -> {
                boolean revoked = advisor.logout();
                return () -> {
                    reply = "";
                    message = revoked ? "已退出。" : "本地已退出，远程撤销尚未确认。";
                };
            });
            case "models" -> async("正在获取模型", () -> {
                int size = advisor.refreshModels().size();
                return () -> message = "已取得 " + size + " 项模型信息。";
            });
            case "chat" -> edit("使用 ChatGPT 方案  ·  确认后仅发送本条消息，无历史和论文", "",
                    value -> ask(false, value));
            case "discuss" -> {
                String draft = notebook.draft(paper.id()).map(d -> d.title() + "\n" + d.body()).orElse("");
                String notes = String.join("\n", run.instructions().stream().map(ResearchRun.Instruction::text).toList());
                edit("发送框内内容和本步公共规范至 ChatGPT  ·  开题会联网检索，确认前可删改",
                        paper.title() + "\n" + question + "\n" + notes + "\n" + draft, value -> ask(true, value));
            }
            default -> {
                if (!id.startsWith("draw_")) throw new IllegalArgumentException();
                int n = Integer.parseInt(id.substring(5));
                edit("选题方向  ·  下一步预览发送内容，确认后才会联网", "数学综合",
                        focus -> confirmDraw(n, focus));
            }
        }
    }

    private void confirmDraw(int n, String focus) throws IOException {
        var titles = notebook.store().list().stream().map(Paper::title).toList();
        var pool = notebook.topics();
        String request = pool.request(n, focus, titles);
        edit("将发送以下全部历史（含垃圾桶）、题名及公共规范至 ChatGPT 并检索  ·  不同意请取消", request,
                approved -> {
                    if (!request.equals(approved)) throw new IllegalArgumentException();
                    async("正在检索前作并审核候选题", () -> {
                        String result = advisor.draw(request, delta -> { });
                        var batch = pool.accept(n, focus, titles, result);
                        return () -> {
                            selected = 0;
                            trash = false;
                            try {
                                refresh();
                                message = "收录 " + batch.cards().size() + " 张，缺额 " + batch.deficit() + " 张。";
                            } catch (IOException e) {
                                message = "审核已保存，请重新打开思维池。";
                            }
                        };
                    });
                });
    }

    private void ask(boolean paperTask, String content) throws IOException {
        int step = paperTask ? run.step() : -1;
        reply = "";
        replyPage = 0;
        navigate(Screen.REPLY);
        async("正在使用 ChatGPT 方案", () -> {
            int token = task;
            Consumer<String> delta = text -> updates.add(() -> {
                if (task == token && worker != null) {
                    reply += text;
                    revision++;
                }
            });
            String result = paperTask ? advisor.research(step, content, delta) : advisor.chat(content, delta);
            return () -> {
                reply = result;
                message = "本轮回复已收齐，尚未验证。请在下一次对话前保存所需内容。";
            };
        });
    }

    @FunctionalInterface private interface Job { Runnable execute() throws IOException, InterruptedException; }

    private void async(String status, Job job) {
        if (worker != null) throw new IllegalStateException();
        int ticket = ++task;
        progress = status;
        worker = Thread.ofVirtual().start(() -> {
            Runnable result;
            try {
                result = job.execute();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                result = () -> message = "请求已中止。";
            } catch (IOException | RuntimeException error) {
                result = () -> message = "未取得完整结果，请核对授权、模型、规范和网络。已显示的片段仅供参考。";
            }
            Runnable done = result;
            updates.add(() -> {
                if (ticket != task) return;
                worker = null;
                progress = "";
                done.run();
                revision++;
            });
        });
    }

    @Override public void close() {
        task++;
        if (worker != null) worker.interrupt();
        advisor.close();
    }
}
