package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.provider.InstructionFiles;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProjectWorkspace;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles.Preference;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Inventory;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue;
import com.xenoamess.cyan_potion.laevateinn.window.DesktopPaths;
import com.xenoamess.cyan_potion.laevateinn.window.PdfFilePicker;
import com.xenoamess.cyan_potion.laevateinn.window.DirectoryPicker;
import com.xenoamess.cyan_potion.laevateinn.window.LocalFilePicker;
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
import com.xenoamess.cyan_potion.laevateinn.autopilot.*;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;

/** The only UI and automation owner of the active notebook. */
public final class ResearchSession implements AutomationTarget, AutoCloseable {
    enum Screen { ROOM, POOL, CARD_SKINS, LIBRARY, DESK, SETTINGS, RULE_LIBRARY, LITERATURE_WATCH, NETWORK, CHAT, REPLY, READER, MORE, ACCOUNTS, RESOURCES, PROLOGUE, GUIDE, CARD, DIFF, CAREER, PAPER_TOOLS, RESEARCH, ASSISTANTS, REPORT, POST, STORY }
    private final boolean nativeMode;
    private final StudioMusic music = new StudioMusic();
    final StudioVoice voice;
    private final StudioBells bells = new StudioBells();
    private boolean foreground, attentive;
    long windowFrame = -1;
    final StudioSeasons.Tour tour = new StudioSeasons.Tour();

    /** Background work continues when a minimized room stops playing its soundtrack. */
    public void audioVisible(boolean visible) {
        audioVisible(visible, visible);
    }

    /** Keep the room soundtrack in visible windows. Reserve new tower cues and motion for active play. */
    public void audioVisible(boolean visible, boolean focused) {
        boolean returning = nativeMode && visible && (!foreground || focused && !attentive);
        foreground = nativeMode && visible;
        attentive = foreground && focused;
        if (!attentive) {
            voice.stop();
            if (realtime.loseFocus()) revision++;
        }
        if (returning) reloadRoomOptions();
    }

    boolean realtimeDesktop() {
        return nativeMode && !DesktopPaths.automated(profile);
    }

    boolean voiceAudible() {
        return !realtime.showing() && attentive && !options.muted() && options.outsideQuietHours(java.time.LocalTime.now());
    }

    void postVoiceUpdate(Runnable update) {
        updates.add(() -> {
            if (!quit) {
                update.run();
                revision++;
            }
        });
    }

    boolean hearTower(java.time.LocalDateTime now) {
        return attentive && screen == Screen.ROOM && options.audibleAt(now.toLocalTime())
                && worker == null && reveal == null && expression() == StudioTouch.Expression.LISTENING;
    }

    static String musicScene(Screen screen) {
        return switch (screen) {
            case PROLOGUE -> "question";
            case DESK, READER, DIFF, REPORT, RESEARCH, PAPER_TOOLS, RULE_LIBRARY, LITERATURE_WATCH -> "focus";
            default -> "study";
        };
    }

    static int musicVolume(Screen screen, int volume) {
        if (volume <= 0) return 0;
        double level = switch (screen) {
            case CHAT, REPLY, STORY -> 0.56;
            case READER, DIFF -> 0.63;
            default -> 1.0;
        };
        return Math.max(1, (int) Math.round(volume * level));
    }

    private void soundtrack() {
        var now = java.time.LocalDateTime.now();
        boolean audible = hearTower(now);
        if (!foreground || !options.audibleAt(now.toLocalTime())) {
            music.scene("off", 0);
        } else {
            String scene = musicScene(screen);
            Screen mix = StudioConversationDesk.active(this) ? Screen.CHAT : screen;
            music.scene(scene, musicVolume(mix, options.volume()));
            if (!audible) music.tower(false, false);
        }
        if (music.story(screen == Screen.STORY ? story.music() : null)) revision++;
        if (bells.crossing(now, audible)) {
            Thread.startVirtualThread(() -> {
                if (!StudioBells.claim(profile, now.toLocalDate())) return;
                updates.add(() -> {
                    var current = java.time.LocalDateTime.now();
                    if (hearTower(current) && !current.isBefore(now) && current.isBefore(now.plusSeconds(2))) {
                        music.tower(true, true);
                    }
                });
            });
        }
    }

    private void skipReveal() {
        reveal = null;
        music.scene("off", 0);
        soundtrack();
    }
    private final StudioCanvas canvas = new StudioCanvas();
    final StudioLanguage language = canvas.language;
    private long translationRevision = -1;

    /** Bind the native engine catalog before the first frame. */
    public void bindLanguage(com.xenoamess.cyan_potion.i18n.I18n texts) {
        language.bind(texts);
        translationRevision = -1;
        refreshLanguage();
    }

    /** No GameManager is created by the headless launcher. */
    public void useSystemLanguage() {
        language.useSystemLocale();
        refreshLanguage();
    }

    private void refreshLanguage() {
        long next = language.texts().revision();
        if (next == translationRevision) return;
        translationRevision = next;
        revision++;
    }
    private final Path home;

    Path installation() { return home; }
    final Path profile;
    final StudioReadTools readTools = new StudioReadTools();
    StudioReading reading;
    private boolean openingReading;
    final StudioKnowledge knowledge = new StudioKnowledge();
    private Supplier<BufferedImage> capture;
    @FunctionalInterface
    interface Prompt {
        void request(String title, String initial, Consumer<String> accept);

        default void review(String heading, String title, String payload, boolean rebind, Consumer<String> accept) {
            request(title, payload, accept);
        }
    }
    final StudioForm form = new StudioForm();
    Consumer<PdfFilePicker.Reply> directoryChooser = reply ->
            DirectoryPicker.choose((path, warning) -> reply.complete(path, language.caption(warning)));
    BiConsumer<LocalFilePicker.Kind, PdfFilePicker.FilesReply> fileChooser = (kind, reply) ->
            LocalFilePicker.choose(language.texts(), kind, (paths, warning) -> reply.complete(paths, language.caption(warning)));
    Consumer<PdfFilePicker.Reply> pdfChooser = reply ->
            PdfFilePicker.choose(language.texts(), (path, warning) -> reply.complete(path, language.caption(warning)));
    Object pdfImportVisit, pathVisit;
    Consumer<PdfFilePicker.FilesReply> pdfImportChooser = reply ->
            PdfFilePicker.chooseFiles(language.texts(), (paths, warning) -> reply.complete(paths, language.pdfWarning(warning)));
    final StudioChoiceMenu picker = new StudioChoiceMenu();
    private int secretScope;
    final StudioApproval approval;
    Prompt editor;
    @FunctionalInterface interface FileManager { void open(Path directory) throws IOException; }
    FileManager fileManager = path -> Desktop.getDesktop().open(path.toFile());
    private boolean quit;
    private Runnable exitRequest = () -> quit = true;
    private Consumer<Runnable> collisionNotice = ignored -> { };

    /** Route an explicit desktop exit through the editor and save guards. */
    public void nativeExit(Runnable requestExit) {
        exitRequest = java.util.Objects.requireNonNull(requestExit);
    }

    /** Hand the desktop a local navigation action only. Both callbacks run on the game thread. */
    public void nativeCollision(Consumer<Runnable> notice) {
        collisionNotice = java.util.Objects.requireNonNull(notice);
    }
    private long revision, rendered = -1;
    private Thread worker;
    private final ConcurrentLinkedQueue<Runnable> updates = new ConcurrentLinkedQueue<>();
    private volatile int task;
    private int proofSaveTask;
    private volatile ResearchAgent running;
    private boolean canSteer, steering;
    private Consumer<String> discussionFollowUp;
    private String queuedDiscussion = "";
    private String steerDraft = "";
    private Runnable finishAfterSteer;

    boolean canQueueConversation() {
        return worker != null && (publicationTurn != null || discussionFollowUp != null);
    }

    boolean hasQueuedConversation() {
        return publicationTurn != null ? publicationTurn.queued() : !queuedDiscussion.isEmpty();
    }

    private void queueDiscussion(Consumer<String> next, String value) {
        if (next == null || value == null) return;
        if (!value.isBlank() && !StudioDialogue.safe(value)) {
            message = "未排队，请移除私人信息和凭据。";
            return;
        }
        if (next == discussionFollowUp) {
            queuedDiscussion = value;
            progress = value.isBlank() ? "已撤回下一轮消息。" : "已排队，本轮结束后核对下一轮发送内容。";
        } else if (worker == null && !value.isBlank()) next.accept(value);
    }
    final CodexRuntime codex;
    private record CodexCheck(String original, CodexRealtime.Capabilities capabilities) {}
    private CodexCheck codexCheck;
    final StudioAccountActions accounts = new StudioAccountActions();
    boolean inviteIdentity;
    final StudioPrologue prologue = new StudioPrologue();
    StudioReveal reveal;
    private StudioKeymap keymap = StudioKeymap.defaults();
    StudioDiff diff;
    int detailPage, reportPage;
    int helperPage;
    private Screen reportOrigin = Screen.PAPER_TOOLS;
    String report = "", reportTitle = "本机检查";
    StudioCalendarPage calendar;
    boolean calendarOpen() { return screen == Screen.REPORT && calendar != null; }
    StudioCareer career;
    final StudioStory story;
    final StudioConsent consent;
    final StudioHandoff handoff = new StudioHandoff();
    private final StringBuilder supplements = new StringBuilder();
    final StudioQueue queue;
    final StudioModels models = new StudioModels();
    final StudioExecution execution;
    boolean executionOpen;
    StudioExecution.Mode activePaperMode;
    final StudioChat chat = new StudioChat();
    final StudioQuestions questions = new StudioQuestions();
    final StudioBookshelf bookshelf = new StudioBookshelf();
    final StudioThreadPanel threads = new StudioThreadPanel();
    final StudioRealtimePage realtime = new StudioRealtimePage(this);
    final StudioMcpSettings mcpSettings = new StudioMcpSettings();
    final StudioExtensions extensions = new StudioExtensions();
    final StudioMedia media = new StudioMedia();
    final StudioDeviceLogin deviceLogin = new StudioDeviceLogin();
    private boolean capabilitiesOpen;

    void questionUpdate(Runnable action) {
        updates.add(() -> {
            action.run();
            revision++;
        });
    }

    boolean canShowQuestions() {
        return !modal() && !switchingCollection() && !importingWorkspace()
                && !accounts.alias.active() && !accounts.login.active() && accounts.test == null;
    }
    StudioSubmissionDesk submission;
    StudioPreprintDesk preprint;
    StudioPublicationTurn.Connect publicationModel = StudioPublicationTurn.Channel::connect;
    StudioPublicationTurn publicationTurn;

    boolean preprintOpen() { return preprint != null && preprint.active(); }
    String publicationPartial() { return publicationTurn == null ? "" : publicationTurn.partial(); }

    boolean submissionOpen() { return submission != null && submission.active(); }

    private void closeSubmission() {
        if (submission != null) submission.close();
        submission = null;
        preprint = null;
    }
    private final StudioArticle articles = new StudioArticle();
    boolean formalArticle, legacyText, articleArchive;
    private ResearchPilot pilot;
    StudioSchedule schedule = StudioSchedule.INITIAL;
    final StudioBudget budget;
    private final java.util.Map<String, String> automationStatus = new java.util.HashMap<>();
    final ZenodoCredentials zenodoCredentials;
    StudioZenodo.SettingsPrompt zenodoSettingsPrompt;
    volatile Object zenodoSettingsVisit;

    final StudioProjectExport projectExport = new StudioProjectExport();

    public boolean researchInProgress() {
        return drawing() || pilot != null && pilot.busy() || worker != null || chat.anyBusy()
                || queue.active() || projectExport.busy() || media.busy();
    }

    int delegatedPapers() { return pilot == null ? 0 : pilot.delegated(); }
    int runningPapers() { return pilot == null ? 0 : pilot.running(); }

    boolean automating() {
        return pilot != null && paper != null && pilot.active(paper.id());
    }

    boolean awaitingOpening() {
        var item = paper == null ? null : restoring.get(paper.id());
        return item != null && item.openingScope() != null && run != null && run.status() == ResearchRun.Status.READY;
    }

    java.util.Set<UUID> confirmedInstructions() {
        return automating() ? pilot.confirmedInstructions(paper.id()) : java.util.Set.of();
    }

    String automationLine() {
        if (awaitingOpening()) {
            var owner = restoring.get(paper.id()).owner();
            if (advisor.selectedAccount().filter(owner::equals).isEmpty()) return "等待原账号恢复后开题。";
            return automationStatus.getOrDefault(paper.id(), "正在核对开题预算。");
        }
        if (paper != null && pilot != null && pilot.waitingToRetry(paper.id()))
            return "连续几轮仍有缺口，稍后自动再试。插话可提前继续。";
        return paper == null ? "" : automationStatus.getOrDefault(paper.id(), "");
    }

    boolean zoteroControls() {
        return screen == Screen.REPORT && reportOrigin == Screen.ASSISTANTS && "bibdesk".equals(activeHelper)
                && paper != null && worker == null && !automating() && edition > 0 && edition == paper.versions().size();
    }

    void preprintReport(String result) {
        reportFromHere(result);
        activeHelper = "preprints";
        reportTitle = "预印本预检";
    }

    boolean preprintControls() {
        return screen == Screen.REPORT && (reportOrigin == Screen.ASSISTANTS || reportOrigin == Screen.RESEARCH)
                && "preprints".equals(activeHelper)
                && paper != null && worker == null && edition > 0 && edition <= paper.versions().size()
                && !paper.versions().get(edition - 1).pdf().isEmpty();
    }

    private ResearchPilot createPilot(Notebook source) {
        return new ResearchPilot(source, home, profile, schedule.parallel(), java.util.Map.of(
                1, new OpeningStage(), 2, new JournalStage(), 3, new OptimizeStage(), 4, new ProofStage(),
                5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage()), event ->
                updates.add(() -> {
                    if (source != notebook) return;
                    automationStatus.put(event.id(), "第 " + event.step() + " 步 · 第 " + event.group()
                            + " 组 · 第 " + event.attempt() + " 轮 · " + event.activity());
                    conversation.view(this, event.id()).progress(event.step(), event.group(), event.attempt());
                    activity(event.id(), event.step(), event.activity());
                    if (event.tool()) {
                        // Tool callbacks can arrive in bursts. Never reload Git or the manuscript per edit.
                        if (paper != null && paper.id().equals(event.id())
                                && (screen == Screen.DESK || screen == Screen.RESEARCH)) message = automationLine();
                        revision++;
                    } else refreshAutomatic(event.id(), false);
                }));
    }

    void refreshAutomatic(String id, boolean done) {
        try {
            if (done) {
                refresh();
                afterResearch();
            }
            var workflow = notebook.readWorkflow(id);
            var journal = workflow.run().orElseThrow();
            eventSizes.put(id, journal.history().size());
            if (paper == null || !paper.id().equals(id)) return;
            if (screen == Screen.DESK || screen == Screen.RESEARCH || screen == Screen.PAPER_TOOLS || StudioDeskPdf.active(this)) {
                var saved = notebook.store().open(id);
                if (!saved.equals(paper)) {
                    if ((StudioDeskPdf.active(this) || screen == Screen.PAPER_TOOLS && StudioResearch.hasRecord(this)
                            && conversation.current(this).reading) && pdf != null) {
                        // The user can finish reading an earlier edition while the next one builds.
                        paper = saved;
                        formalArticle = articleArchive && edition == saved.versions().size();
                    } else if (edition == paper.versions().size() || edition == 0) {
                        var original = screen;
                        var focused = conversation.focused;
                        open(saved, 0, 0);
                        screen = original;
                        if (screen == Screen.READER) readTools.enter(this);
                        conversation.focused = focused;
                    } else paper = saved;
                }
                run = journal;
                kind = workflow.kind();
                message = automationLine();
            }
        } catch (IOException | RuntimeException inaccessible) {
            message = "请重新打开本篇核对进度和存档。";
        } finally {
            revision++;
        }
    }

    private final com.xenoamess.cyan_potion.laevateinn.dispatch.DiscussionLedger ledger;
    boolean canSteer() { return canSteer && !steering; }
    private Supplier<StudioProposal> reviewDraft = () -> null;

    boolean canAdopt() {
        return screen == Screen.REPLY && worker == null && kind == Notebook.Kind.NOTES && !formalArticle
                && paper != null && edition == paper.versions().size() && reviewDraft.get() != null;
    }

    final StudioTouches touches = new StudioTouches();
    StudioRoomOptions options = new StudioRoomOptions();
    int postPage, moment;
    StudioMoment bookmark;
    List<String> letters = List.of();
    private double affection;
    private StudioTouch.Expression reaction = StudioTouch.Expression.LISTENING;
    private long reactionStarted;

    StudioTouch.Expression expression() {
        return screen == Screen.ROOM ? reaction : StudioTouch.Expression.LISTENING;
    }

    void settleExpression(long now) {
        if (touches.expire(now)) revision++;
        if (reaction != StudioTouch.Expression.LISTENING && now - reactionStarted >= 3_500_000_000L) {
            reaction = StudioTouch.Expression.LISTENING;
            revision++;
        }
    }
    private String activeHelper;
    private String helperNote = "";
    private String notePaper = "";
    private int noteEdition;
    boolean hasHelper() { return screen == Screen.REPORT && reportOrigin == Screen.ASSISTANTS && activeHelper != null
            && kind == Notebook.Kind.NOTES && paper != null && edition == paper.versions().size() && worker == null; }
    boolean privateDraftReport() {
        return screen == Screen.REPORT && (StudioOpeningDraft.TITLE.equals(reportTitle)
                || StudioJournalDraft.TITLE.equals(reportTitle) || StudioProofCorrection.RESULT.equals(reportTitle)
                || knowledge.reading(this));
    }
    private Screen returnTo = Screen.ROOM;

    Screen screen = Screen.ROOM;
    String hovered = "", message = "早呀。窗边的位子给你留着呢。今天想从哪一个问题开始？";
    String reply = "", progress = "";
    int replyPage, replyPages;
    final Advisor advisor;
    final NetworkProxy network;
    final StudioLiteratureWatch watch;
    private Screen watchOrigin = Screen.SETTINGS;
    private Thread watchWorker;
    private record WatchNote(String key, Object... args) {}
    private WatchNote lastWatchNote = new WatchNote("ui.watchPage.verifySources");
    final StudioNetwork connections = new StudioNetwork();
    Notebook notebook;
    Path collection;
    LeanToolchains.Selection lean;
    LeanToolchains.Catalog releases;
    final StudioLeanReleases leanRefresh = new StudioLeanReleases();
    List<Card> cards = List.of();
    StudioTopicFilter topicFilter = StudioTopicFilter.ALL;
    StudioDeck deck;
    private boolean browsingDeck, browsingPools;
    private java.awt.Point poolDrag;
    StudioDrawPool drawPool = StudioDrawPool.MIXED;
    private boolean accountsFromDraw;
    final StudioDrawArtwork drawArtwork = new StudioDrawArtwork();
    int poolTotal;
    StudioCardSkin cardSkin = StudioCardSkin.CAMPUS;
    final StudioSkinGallery gallery = new StudioSkinGallery();
    List<Paper> papers = List.of();
    private final java.util.Map<String, String> shelfNames = new java.util.HashMap<>();
    List<Notebook.Kind> kinds = List.of();
    boolean trash;
    boolean discards;
    int discardCount;
    int pendingReviewCount;
    int selected, shelf, unavailable;
    Paper paper;
    boolean manuscriptTools;
    final StudioConversationDesk conversation = new StudioConversationDesk();
    Card deskOrigin;
    java.util.Map<String, java.time.Instant> deskTimes = java.util.Map.of();
    ResearchRun run;
    Notebook.Kind kind;
    BufferedImage pdf;
    int page, pages, edition, readOffset;
    int readZoom = 80;
    String question = "";

    /** Construct a local room without starting a network session. */
    public ResearchSession(Path home, Path profile, boolean nativeMode) throws IOException {
        this(home, profile, nativeMode, null);
    }

    ResearchSession(Path home, Path profile, boolean nativeMode, Advisor supplied) throws IOException {
        this(home, profile, nativeMode, supplied, null);
    }

    ResearchSession(Path home, Path profile, boolean nativeMode, Advisor supplied,
                    ZenodoCredentials credentials) throws IOException {
        this.home = home.toAbsolutePath().normalize();
        this.profile = Files.createDirectories(profile).toAbsolutePath().normalize();
        language.read(this.profile);
        chat.dialogue.attach(this.profile);
        try {
            inviteIdentity = new com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook(this.profile)
                    .aliases().isEmpty();
        } catch (IOException unavailable) {
            // Never offer to create a replacement if an existing card cannot be read.
            inviteIdentity = false;
        }
        this.nativeMode = nativeMode;
        voice = new StudioVoice(this.profile);
        codex = new CodexRuntime(this.home);
        execution = new StudioExecution(this.profile);
        career = new StudioCareer(this.profile);
        story = new StudioStory(this.profile);
        approval = new StudioApproval(this::accountUpdate, this.profile);
        consent = new StudioConsent(this.profile);
        queue = new StudioQueue(this, this.profile, this.home, consent);
        budget = new StudioBudget(this.profile, execution);
        ledger = new com.xenoamess.cyan_potion.laevateinn.dispatch.DiscussionLedger(this.profile);
        lean = LeanToolchains.choose(Preference.LEAN.read(this.profile).orElse("stable"));
        releases = LeanToolchains.cached(this.profile);
        collection = Path.of(Preference.COLLECTION.read(this.profile).orElse(this.home.resolve("researches").toString()));
        notebook = new Notebook(this.home, this.profile, collection);
        career.observe(notebook);
        queue.attach();
        refresh();
        network = new NetworkProxy(this.profile);
        watch = new StudioLiteratureWatch(this.profile, this.home, network,
                nativeMode && !DesktopPaths.automated(this.profile));
        zenodoCredentials = credentials == null ? new ZenodoCredentials(network) : credentials;
        zenodoSettingsPrompt = zenodoCredentials::manage;
        advisor = supplied == null ? Advisor.withAccounts(this.home, this.profile, network,
                nativeMode && !DesktopPaths.automated(this.profile)) : supplied;
        advisor.preferEnglish(language::english);
        boolean settingsOk = true;
        try {
            cardSkin = StudioCardSkin.load(this.profile);
        } catch (IOException invalid) {
            settingsOk = false;
        }
        try {
            keymap = StudioKeymap.load(this.profile);
        } catch (IOException invalid) {
            settingsOk = false;
        }
        try {
            schedule = StudioSchedule.load(this.profile);
        } catch (IOException invalid) {
            settingsOk = false;
        }
        var preferences = StudioRoomOptions.read(this.profile);
        options = preferences.options();
        try {
            updateCareer();
        } catch (IOException invalid) {
            settingsOk = false;
        }
        resumeIndex();
        message = preferences.damaged() ? ROOM_OPTIONS_DAMAGED
                : settingsOk ? welcome() : "部分日常设置或记录未能读取，研究笔记仍可打开。";
    }

    /** Called once by the game launcher, after loading the local profile and network route. */
    public void startLeanReleaseCheck() {
        startLeanReleaseCheck(LeanToolchains::fetchOfficial);
    }

    void startLeanReleaseCheck(StudioLeanReleases.Query query) {
        leanRefresh.start(profile, network, query, result -> updates.add(() -> {
            if (quit || !leanRefresh.accept(result)) return;
            if (result.catalog() != null) releases = result.catalog();
            revision++;
        }));
    }

    private static final String ROOM_OPTIONS_DAMAGED =
            "日常设置无法读取，已暂时静音。请在「更多功能 → 日常设置」核对。";

    private StudioRoomOptions.Snapshot reloadRoomOptions() {
        var loaded = StudioRoomOptions.read(profile);
        if (!options.equals(loaded.options())) {
            options = loaded.options();
            tour.reset();
            if (!options.touch()) {
                reaction = StudioTouch.Expression.LISTENING;
                touches.clearFocus();
            }
            revision++;
        }
        if (loaded.damaged() && (screen == Screen.ROOM || screen == Screen.MORE)) {
            message = ROOM_OPTIONS_DAMAGED;
            revision++;
        } else if (!loaded.damaged() && ROOM_OPTIONS_DAMAGED.equals(message)) {
            message = "已读到日常设置。";
            revision++;
        }
        return loaded;
    }

    private void changeRoomOptions() {
        var shown = reloadRoomOptions();
        if (!shown.canSave()) {
            message = "日常设置不可安全读取。请检查玩家档案的 studio/room.txt，已保留原件并静音。";
            return;
        }
        editFields("日常设置  ·  仅保存在本机", shown.template(), value -> {
            try {
                options = shown.save(value);
                message = "研究室已按你的习惯调整。";
            } catch (IOException invalid) {
                var current = reloadRoomOptions();
                message = current.damaged() ? "未保存，仍然静音。请重开日常设置，核对是否要重置。"
                        : "未保存。请重新打开日常设置，核对其他窗口的修改和输入格式。";
            }
        });
    }

    private long minute = Math.floorDiv(System.currentTimeMillis(), 60_000L);
    private java.time.LocalDate lastWelcome;
    private String lastGreeting;
    private boolean greetingPending;

    private record Notice(String original, String key, Object[] args) {}
    private Notice notice;

    void localizeNotice(String key, Object... args) {
        notice = new Notice(message, key, args);
    }

    String displayMessage() {
        if (!progress.isEmpty()) return language.caption(progress);
        if (codexCheck != null && codexCheck.original().equals(message))
            return codexCheck.capabilities().display(language::caption);
        if (notice != null && notice.original().equals(message)) {
            return language.texts().format(notice.key(), notice.args());
        }
        return message.equals(lastGreeting) ? StudioHour.localize(language, message) : language.caption(message);
    }

    private String welcome() {
        var now = java.time.LocalDateTime.now();
        String greeting = StudioHour.greeting(now, affection, options);
        if (!options.greetingsAt(now.toLocalTime())
                || now.toLocalDate().equals(lastWelcome) && greeting.equals(lastGreeting)) {
            return "研究室已就绪。";
        }
        lastWelcome = now.toLocalDate();
        lastGreeting = greeting;
        greetingPending = true;
        return greeting;
    }

    void refreshClock(long currentMinute) {
        if (currentMinute == minute) return;
        minute = currentMinute;
        if (screen == Screen.ROOM && message.equals(lastGreeting)) message = welcome();
        if (screen == Screen.STORY || calendarOpen()) {
            var today = java.time.Instant.ofEpochSecond(currentMinute * 60)
                    .atZone(java.time.ZoneId.systemDefault()).toLocalDate();
            if (calendarOpen() ? calendar.clock(this, today) : story.refreshBirthday(today)) revision++;
        }
        if (screen == Screen.ROOM || screen == Screen.MORE || screen == Screen.ACCOUNTS
                || screen == Screen.RESOURCES || screen == Screen.SETTINGS) revision++;
    }

    private void afterResearch() throws IOException {
        int completed = career.completed();
        updateCareer();
        if (completed == 0 && career.completed() > 0) music.cue("theme");
    }

    private void updateCareer() throws IOException {
        career.refresh(notebook);
        affection = career.affection();
    }

    private void refreshTopics(StudioTopicFilter filter, boolean keepCard) throws IOException {
        applyTopics(notebook.topics().inventory(), filter, keepCard);
    }

    private void applyTopics(Inventory pool, StudioTopicFilter filter, boolean keepCard) {
        if (deck != null) deck.refresh(pool);
        var rejected = pool.discards();
        discardCount = rejected.size();
        pendingReviewCount = (int) rejected.stream().filter(Card::pendingReview).count();
        var visible = discards ? rejected : pool.cards().reversed().stream().filter(c -> c.trashed() == trash).toList();
        var matches = filter.filter(visible, pool.batches());
        int index = 0;
        if (keepCard && selected >= 0 && selected < cards.size()) {
            String id = cards.get(selected).id();
            index = Math.min(selected, Math.max(0, matches.size() - 1));
            for (int i = 0; i < matches.size(); i++) {
                if (matches.get(i).id().equals(id)) {
                    index = i;
                    break;
                }
            }
        }
        poolTotal = visible.size();
        cards = matches;
        topicFilter = filter;
        selected = index;
    }

    boolean queueFromDeck() { return screen == Screen.POOL && browsingDeck; }
    boolean deckOpen() { return queueFromDeck() && !queue.showing(); }
    boolean drawPoolOpen() { return screen == Screen.POOL && browsingPools && !queue.showing(); }

    private void openDeck() throws IOException {
        trash = discards = browsingPools = false;
        navigate(Screen.POOL);
        if (deck == null) {
            deck = new StudioDeck();
            deck.open(notebook.topics().inventory(), cards.isEmpty() ? "" : cards.get(selected).id(), StudioTopicFilter.ALL);
        }
        browsingDeck = true;
        message = "点一张题卡查看详情，或去抽卡页选择研究方向。";
    }

    private void leaveDeck() {
        deck = null;
        browsingDeck = browsingPools = false;
        poolDrag = null;
    }

    private void changePool(int step) {
        var pools = StudioDrawPool.values();
        drawPool = pools[Math.floorMod(drawPool.ordinal() + step, pools.length)];
        poolDrag = null;
        message = drawPool == StudioDrawPool.MIXED ? "综合池面向所有数学方向。左右滑动可以切换卡池。"
                : "这次优先寻找「" + drawPool.label + "」的选题，也有机会遇到其他方向。";
    }

    private void poolAction(String id) throws IOException {
        if (!drawPoolOpen()) throw new IllegalStateException();
        switch (id) {
            case "draw_pool_back" -> openDeck();
            case "draw_pool_prev" -> changePool(-1);
            case "draw_pool_next" -> changePool(1);
            default -> throw new IllegalArgumentException();
        }
    }

    private void deckAction(String id) throws IOException {
        if (screen != Screen.POOL || queue.showing() || reveal != null) throw new IllegalStateException();
        if (id.equals("deck_open")) {
            openDeck();
            return;
        }
        if (id.equals("deck_draw")) {
            browsingDeck = false;
            browsingPools = true;
            changePool(0);
            return;
        }
        if (!deckOpen()) throw new IllegalStateException();
        switch (id) {
            case "deck_prev" -> deck.move(-1);
            case "deck_next" -> deck.move(1);
            case "deck_clear" -> filterTopics("");
            case "deck_filter" -> editFields("筛选牌库  ·  不影响单卡页筛选", deck.template(), value -> {
                if (!deckOpen() || value == null) return;
                try { filterTopics(value); }
                catch (IllegalArgumentException invalid) { message = "未修改筛选，请核对条件。"; }
            });
            default -> {
                if (id.startsWith("deck_tab_")) {
                    deck.select(StudioDeck.Tab.valueOf(id.substring("deck_tab_".length()).toUpperCase(java.util.Locale.ROOT)));
                } else if (id.startsWith("deck_row_")) {
                    var card = deck.rows().get(Integer.parseInt(id.substring("deck_row_".length()))).card();
                    var pool = notebook.topics().inventory();
                    var tab = deck.category(card);
                    trash = tab == StudioDeck.Tab.TRASH;
                    discards = tab == StudioDeck.Tab.PENDING || tab == StudioDeck.Tab.F;
                    cards = List.of(card);
                    selected = detailPage = 0;
                    applyTopics(pool, discards || trash ? StudioTopicFilter.ALL : topicFilter, true);
                    if (cards.isEmpty() || !cards.get(selected).id().equals(card.id())) {
                        cards = List.of(card);
                        selected = 0;
                        applyTopics(pool, StudioTopicFilter.ALL, true);
                    }
                    if (cards.isEmpty() || !cards.get(selected).id().equals(card.id())) {
                        trash = discards = false;
                        applyTopics(pool, StudioTopicFilter.ALL, false);
                        message = "这张题卡的状态已变更，牌库已更新。";
                        return;
                    }
                    deck.mark(card);
                    browsingDeck = false;
                    message = "点卡面查看完整题目，按 Esc 回到牌库。";
                } else throw new IllegalArgumentException();
            }
        }
    }

    private void filterTopics(String input) throws IOException {
        if (deckOpen() && reveal == null) {
            deck.filter(StudioTopicFilter.parse(input));
            message = deck.filtered() ? "牌库本栏匹配 " + deck.count() + " 张。" : "已清除牌库筛选。";
            return;
        }
        if (screen != Screen.POOL || drawPoolOpen() || discards || queue.showing() || reveal != null) throw new IllegalStateException();
        refreshTopics(StudioTopicFilter.parse(input), true);
        message = topicFilter.active() ? "当前匹配 " + cards.size() + " 张，范围内共有 " + poolTotal + " 张。"
                : "已清除筛选。";
    }

    private void refresh() throws IOException {
        refreshTopics(topicFilter, true);
        applyShelf(StudioCollectionSwitch.Shelf.read(notebook));
    }

    private void applyShelf(StudioCollectionSwitch.Shelf loaded) {
        unavailable = loaded.unavailable();
        papers = loaded.papers();
        shelfNames.clear();
        for (var book : papers) loadDisplayTitle(book);
        kinds = loaded.kinds();
        shelf = Math.clamp(shelf, 0, Math.max(0, (papers.size() - 1) / 6));
    }

    private void loadDisplayTitle(Paper book) {
        String title = StudioPaperNames.title(notebook.store(), book);
        if (book.title().equals(title)) shelfNames.remove(book.id());
        else shelfNames.put(book.id(), title);
    }

    String displayTitle(Paper book) {
        return shelfNames.getOrDefault(book.id(), book.title());
    }

    private StudioExecution.Mode newPaperMode() throws IOException {
        if (!execution.current()) throw new StudioConsent.Unavailable("推理通道设置已变化或损坏，请重新打开游戏后核对。");
        return execution.mode(StudioExecution.Feature.RESEARCH);
    }

    StudioExecution.Mode paperMode(String id) throws IOException {
        return execution.requireAvailable(boundMode(id));
    }

    // Opening a paper is local. Keep its recorded harness visible even when it cannot run.
    private StudioExecution.Mode boundMode(String id) throws IOException {
        if (!notebook.exists(id)) {
            return newPaperMode(); // A queued topic is still awaiting approval.
        }
        var pinned = notebook.harness(id);
        if (pinned.isPresent()) return StudioExecution.Mode.valueOf(pinned.get().name());
        var binding = notebook.bindHarness(id, Notebook.Harness.valueOf(newPaperMode().name()));
        return StudioExecution.Mode.valueOf(binding.name());
    }

    private void open(Paper book, int version, int index) throws IOException {
        conversation.bookmark(this);
        conversation.blur();
        manuscriptTools = false;
        leaveReading();
        int v = version == 0 ? book.versions().size() : version;
        var snapshot = v == 0 || book.versions().get(v - 1).pdf().isEmpty() ? null
                : notebook.readingPdf(book.id(), v);
        var workflow = notebook.readWorkflow(book.id());
        var selectedKind = workflow.kind();
        boolean article = selectedKind != Notebook.Kind.IMPORTED
                && (snapshot != null && snapshot.compiled() || StudioArticle.isArticle(notebook, book, v));
        PaperPdf.Preview preview = null;
        if (snapshot != null) {
            if (snapshot.compiled()) preview = PaperPdf.previewCompiled(snapshot.bytes(), index, 1080);
            else if (selectedKind == Notebook.Kind.IMPORTED) preview = PaperPdf.previewBook(snapshot.bytes(), index, 1080);
            else if (!article && notebook.draft(book.id(), v).isPresent())
                preview = PaperPdf.previewDraft(snapshot.bytes(), index, 1080);
            else preview = PaperPdf.preview(snapshot.bytes(), index, 1080);
            // Rendering can take time. Recheck the paper before publishing its progress to the desk.
            workflow = notebook.readWorkflow(book.id());
            if ((selectedKind == Notebook.Kind.IMPORTED) != (workflow.kind() == Notebook.Kind.IMPORTED)) {
                throw new IOException("稿件类型已变化，请重新打开本篇。");
            }
            selectedKind = workflow.kind();
        }
        var state = workflow.run().orElse(null);
        var source = workflow.origin().map(Card::question).orElse("");
        articleArchive = article;
        formalArticle = articleArchive && selectedKind == Notebook.Kind.NOTES && v == book.versions().size();
        legacyText = selectedKind == Notebook.Kind.IMPORTED && v == 1 && notebook.legacySource(book.id()).isPresent();
        kind = selectedKind;
        if (!book.id().equals(notePaper) || noteEdition != v) helperNote = "";
        activePaperMode = null;
        if (state != null && kind != Notebook.Kind.IMPORTED) {
            try {
                activePaperMode = kind == Notebook.Kind.NOTES ? boundMode(book.id())
                        : notebook.harness(book.id()).map(h -> StudioExecution.Mode.valueOf(h.name())).orElse(null);
            } catch (IOException unavailable) {
                // A broken binding blocks remote work, not reading an existing manuscript.
            }
        }
        boolean another = paper == null || !paper.id().equals(book.id());
        pdfImportVisit = null;
        if (another) loadDisplayTitle(book);
        paper = book;
        run = state;
        if (another) {
            deskTimes = java.util.Map.of();
            if (state != null && selectedKind != Notebook.Kind.IMPORTED) {
                if (!automating() && state.pending() == null) {
                    try {
                        if (worker == null && Files.notExists(book.directory().resolve("private/workspace"),
                                java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                && ProjectWorkspace.locate(home, collection, book.id()).isPresent()) {
                            beginWorkspaceImport(book);
                        } else {
                            PaperProject.adopt(notebook, home, profile, book.id());
                        }
                    } catch (IOException unavailable) {
                        conversation.current(this).notice = "旧工作资料暂未全部迁入，原件仍在。请检查目录后重开本篇。";
                    }
                }
                try {
                    deskTimes = StudioDeskTimes.read(profile, collection, book.id());
                } catch (IOException unavailable) {
                    conversation.current(this).notice = "本机插话时间暂不可读，原指令仍保留。";
                }
            }
        }
        page = index;
        readOffset = 0;
        edition = v;
        pdf = preview == null ? null : preview.image();
        pages = preview == null ? 0 : preview.pageCount();
        readTools.opened(this, snapshot == null ? null : StudioReadTools.hash(snapshot.bytes()));
        deskOrigin = workflow.origin().orElse(null);
        question = source;
        handoff.opened(this);
        leaveDeck();
        screen = Screen.DESK;
        message = legacyText ? "旧稿已收录。可在本机核对原稿，旧证明与审稿记录仅作历史参考。"
                : kind == Notebook.Kind.IMPORTED && preview == null ? "此版缺少归档 PDF，请检查本机目录或重新导入。"
                : kind == Notebook.Kind.IMPORTED ? "这份 PDF 仅供阅读，原件保留在原处。"
                : v == 0 ? "本篇已建档。可随时在研究对话中补充要求。"
                : "你可以翻页、看旧版，或在本机打开论文目录。";
        if (preview != null) {
            try {
                StudioLibraryMark.save(profile, collection, book.id(), v, index);
            } catch (IOException | SecurityException failure) {
                message = "页面已打开，但未能保存阅读位置。请检查本机档案。";
            }
        }
    }

    private int workspaceImportTask = -1;
    private boolean cancellingImport;

    boolean importingWorkspace() { return worker != null && workspaceImportTask == task; }

    private void beginWorkspaceImport(Paper selected) {
        var source = notebook;
        async("正在将旧工作稿和研究记录归入本篇，原件会保留…", () -> {
            try {
                PaperProject.adopt(source, home, profile, selected.id());
                return () -> finishWorkspaceImport(source, selected, true);
            } catch (IOException | RuntimeException unavailable) {
                return () -> finishWorkspaceImport(source, selected, false);
            }
        });
        workspaceImportTask = task;
        cancellingImport = false;
    }

    private void finishWorkspaceImport(Notebook source, Paper selected, boolean completed) {
        if (notebook != source || paper == null || !selected.id().equals(paper.id())) return;
        message = completed ? "旧工作稿和研究记录已归入本篇，原件已保留。"
                : cancellingImport ? "已停止迁入旧稿，原件已保留。重开本篇可再试。"
                : "旧工作资料暂未全部迁入，原件仍在。请检查目录后重开本篇。";
        conversation.current(this).notice = message;
    }

    private boolean privateReading() { return reading != null || openingReading || submissionOpen() || preprintOpen(); }

    private void leaveReading() {
        if (reading != null) {
            reading.cancel();
            reading = null;
            if (worker != null) worker.interrupt();
        }
        if (openingReading) {
            // A local extraction may already have queued its result. Invalidate it even if
            // the player immediately reopens the same edition on the same page.
            openingReading = false;
            task++;
            worker.interrupt();
            worker = null;
            progress = "";
        }
    }

    void showPage(int index) throws IOException {
        if (screen != Screen.READER || pdf == null || index < 0 || index >= pages) {
            throw new IllegalStateException();
        }
        open(paper, edition, index);
        navigate(Screen.READER);
    }

    private void lastPage() throws IOException {
        try {
            var mark = StudioLibraryMark.load(profile, collection).orElse(null);
            if (mark != null) {
                Paper marked = notebook.store().open(mark.paperId());
                if (mark.edition() < 1 || mark.edition() > marked.versions().size()
                        || marked.versions().get(mark.edition() - 1).pdf().isEmpty()) {
                    throw new IOException("书签对应的版本或预览已不可用。");
                }
                open(marked, mark.edition(), mark.page());
                if (StudioResearch.hasRecord(this)) {
                    var view = conversation.current(this);
                    view.reading = true;
                    if (view.place != null && view.place.edition() == edition && view.place.page() == page) {
                        readZoom = view.place.zoom();
                        readOffset = Math.min(view.place.offset(), StudioReader.maxOffset(pdf, readZoom));
                    }
                    navigate(Screen.READER);
                }
                return;
            }
        } catch (IOException | SecurityException failure) {
            navigate(Screen.LIBRARY);
            message = "找不到上次阅读的稿件、版本或页面，请从书架重新选择。";
            return;
        }
        navigate(Screen.LIBRARY);
        message = "还没有阅读记录，先从书架选一篇吧。";
    }

    private void navigate(Screen next) throws IOException {
        voice.stop();
        if (screen == Screen.LIBRARY) bookshelf.leave();
        if (next != Screen.LIBRARY) pdfImportVisit = null;
        pathVisit = null;
        poolDrag = null;
        conversation.bookmark(this);
        conversation.blur();
        manuscriptTools = false;
        if (next != Screen.CARD && next != Screen.POOL && next != Screen.CARD_SKINS) leaveDeck();
        if (next != Screen.REPORT) closeSubmission();
        if (next != Screen.READER) leaveReading();
        boolean leavingDraft = next != Screen.REPORT && privateDraftReport();
        zenodoSettingsVisit = null;
        queue.hide();
        if (next == Screen.DESK && paper == null) next = Screen.LIBRARY;
        if (next != Screen.POOL && next != Screen.CARD) discards = false;
        if (next == Screen.POOL || next == Screen.LIBRARY) refresh();
        if ((next == Screen.DESK || next == Screen.RESEARCH) && paper != null
                && automationStatus.containsKey(paper.id())) {
            var saved = notebook.store().open(paper.id());
            if (!saved.equals(paper)) {
                boolean newest = edition == paper.versions().size() && screen != Screen.READER;
                open(saved, newest ? 0 : edition, newest ? 0 : page);
            }
            var workflow = notebook.readWorkflow(paper.id());
            run = workflow.run().orElse(null);
            kind = workflow.kind();
        }
        if (next == Screen.RESEARCH && !StudioResearch.hasRecord(this)) {
            next = paper == null ? Screen.LIBRARY : Screen.PAPER_TOOLS;
        }
        if (next == Screen.DESK || next == Screen.RESEARCH) handoff.opened(this);
        if (next == Screen.REPLY && screen != next) returnTo = screen;
        if (leavingDraft) {
            report = "";
            reportPage = 0;
            reportTitle = "本机检查";
        }
        if (next != Screen.REPORT) {
            bookmark = null;
            knowledge.clear();
            calendar = null;
        }
        accounts.cancelDrag();
        reaction = StudioTouch.Expression.LISTENING;
        tour.reset();
        if (next != Screen.ACCOUNTS) accountsFromDraw = false;
        screen = next;
        message = switch (screen) {
            case PAPER_TOOLS -> "论文工程包含本篇的全部版本，分享前请核对私人资料。原稿快照只保存所选版本。";
            case REPORT -> "本地检查只提示能发现的问题。还要复核数学内容。";
            case RESEARCH -> "在这里回顾研究进展、核对证据和处理待决定的事项。";
            case ASSISTANTS -> StudioResearch.hasRecord(this)
                    ? "左右翻页查看研究助手，按 Esc 回到研究记录。"
                    : "左右翻页查看研究助手，按 Esc 回到论文工具。";
            case CAREER -> "这里的每一枚纪念章都有对应的研究记录。";
            case CARD -> "把已有结果和你打算证明的内容分开看。";
            case DIFF -> "这里对照两版归档稿源。";
            case MORE, GUIDE -> "研究室的工具都在这里。";
            case ACCOUNTS -> "优先级可拖拽调整。切换账号前先核对正在进行的工作。";
            case RESOURCES -> advisor.planEnabled()
                    ? "刷新只更新本机读数。「用量详情」可查看当前账号的用量窗口。"
                    : "这里可以查看本机资源和研究进度。";
            case PROLOGUE, STORY, CHAT, CARD_SKINS -> "";
            case ROOM -> welcome();
            case POST -> "这些话，等你有空的时候再看就好。";
            case POOL -> discards ? "待核题可以继续核查前作。捞回 F 废牌前，请先读一读落选原因。" : trash ? "丢弃的题目仍可放回思维池。" : "可以手动指定选题，也可以抽取一批方向。开题前，先读一读问题。";
            case LIBRARY -> unavailable > 0 ? "有 " + unavailable + " 条记录无法读取，已暂时隐藏。请保留原件并核对论文目录。"
                    : papers.isEmpty() ? "先导入一份 PDF，或从思维池选择题目开始研究。"
                    : "点书后在工具页选「导出论文工程」。只存一版，选「工具 → 导出原稿快照」。";
            case READER -> "上下滚动，左右翻页。按 Esc 回到研究桌。";
            case DESK -> "每篇论文单独保存。莱雯婷的建议需要复核。";
            case RULE_LIBRARY -> "内置规范可以直接使用。私人规范只会把你核准的段落用于研究请求。";
            case LITERATURE_WATCH -> "你可以随时暂停跟踪，之前的记录仍保存在本机。";
            case NETWORK -> "选择连接方式后立即保存。连接测试不会启动登录。";
            case SETTINGS -> "本地功能无需登录。使用 ChatGPT 方案可能消耗订阅用量或额度。";
            case REPLY -> "本次回复只在研究室暂存。请核对每一条论证与来源。";
        };
        if (screen == Screen.READER) readTools.enter(this);
    }

    boolean watchFromPaper() { return watchOrigin == Screen.PAPER_TOOLS; }

    void watchChanged() {
        lastWatchNote = new WatchNote("ui.watchPage.settingsChanged");
        revision++;
    }

    String watchNote() {
        return watchWorker == null ? language.texts().format(lastWatchNote.key(), lastWatchNote.args())
                : language.texts().get("ui.watchPage.checking");
    }

    private void cancelWatch() {
        if (watchWorker != null) watchWorker.interrupt();
        watchWorker = null;
    }

    private void pollLiterature() {
        if (quit || watchWorker != null || worker != null || !watch.due(java.time.Instant.now())) return;
        Notebook library = notebook;
        watchWorker = Thread.ofVirtual().name("publication-watch").unstarted(() -> {
            Thread task = Thread.currentThread();
            WatchNote summary;
            boolean notify = false;
            try {
                var round = watch.run(library, false);
                int pending = watch.pending();
                notify = round.fresh() > 0;
                summary = pending > 0 ? new WatchNote("ui.watchPage.pending", "count", pending)
                        : new WatchNote(round.failed() > 0 ? "ui.watchPage.incomplete" : "ui.watchPage.caughtUp");
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                summary = new WatchNote("ui.watchPage.paused");
            } catch (IOException | RuntimeException unavailable) {
                summary = new WatchNote("ui.watchPage.failed");
            }
            final WatchNote result = summary;
            final boolean newItems = notify;
            updates.add(() -> {
                if (task != watchWorker || library != notebook) return;
                watchWorker = null;
                lastWatchNote = result;
                if (newItems && screen == Screen.ROOM && progress.isEmpty()) {
                    message = "文献有新动向。到「研究设置 → 文献跟踪」看看吧。";
                }
                if (screen == Screen.LITERATURE_WATCH || newItems) revision++;
            });
        });
        watchWorker.start();
    }

    StudioDrawWait drawWait;
    boolean drawBackground;
    TopicDraw.Result drawResult;
    private Thread drawWorker;

    boolean drawing() { return drawWait != null; }
    boolean drawVisible() { return drawing() && !drawBackground; }
    boolean hasDrawResult() { return drawResult != null; }
    String drawStatus() { return drawing() ? drawWait.status() : hasDrawResult() ? drawResult.message() : ""; }

    private StudioDraw.Output drawOutput;
    private static final String DRAW_REPORT = "灵感实录";
    String lastDrawTranscript = "";

    boolean canReadDrawTranscript() {
        return !drawing() && !hasDrawResult() && !lastDrawTranscript.isEmpty();
    }

    private void clearTranscript() {
        lastDrawTranscript = "";
        if (DRAW_REPORT.equals(reportTitle)) report = "";
    }
    private long drawFrame = Long.MIN_VALUE;
    private long usageSecond = -1;

    private String usageReport() {
        return ReportText.display(language, () -> StudioAccounts.usageReport(advisor.profiles(),
                java.time.Instant.now(), accounts.refresh::status, budget.registrationUsage(), accounts.chatUsage));
    }

    void tickDraw(long clockNanos, StudioDraw.Output output) {
        if (drawWait == null) return;
        String previous = drawBackground && screen == Screen.POOL ? drawWait.status() : null;
        String observedStage = !drawBackground && drawWait.observing() ? drawWait.stage() : null;
        long details = drawWait.detailRevision();
        String text = output == null ? "" : output.drainTo(drawWait);
        // Retain deltas in the tray without painting a hidden transcript on each token.
        if (drawBackground || nativeMode && !attentive) {
            if (previous != null && !previous.equals(drawWait.status())) revision++;
            drawFrame = Long.MIN_VALUE;
            return;
        }
        long frame = clockNanos / (drawWait.observing() || options.reduceRevealMotion()
                ? 1_000_000_000L : 33_333_333L);
        // A service event can add a row before the next text delta.
        if ((attentive && frame != drawFrame)
                || observedStage != null && (!text.isEmpty() || details != drawWait.detailRevision()
                        || !observedStage.equals(drawWait.stage()))) {
            drawFrame = frame;
            revision++;
        }
    }

    /** Called on the game thread after input events or async requests. */
    public void tick() {
        refreshLanguage();
        if (drawPoolOpen() && drawArtwork.changed()) revision++;
        if ((screen == Screen.POOL || screen == Screen.CARD) && StudioSubjectArt.changed()) {
            if (reveal != null) reveal.refreshPortraits();
            revision++;
        }
        refreshClock(Math.floorDiv(System.currentTimeMillis(), 60_000L));
        Object topic = chatOpen() ? (Object) chatInputScope()
                : StudioConversationDesk.active(this) ? paper.id() : null;
        voice.sync(screen, topic, voiceAudible());
        if (greetingPending && attentive && progress.isEmpty()) {
            greetingPending = false;
            if (screen == Screen.ROOM && message.equals(lastGreeting))
                voice.say(this, new Object(), displayMessage(), true, false);
        }
        Runnable action;
        while ((action = updates.poll()) != null) action.run();
        if (questions.tick(this)) revision++;
        if (!quit && realtime.tick()) revision++;
        if (!quit && extensions.tick(this)) revision++;
        if (!quit && mcpSettings.tick(this)) revision++;
        if (!quit && form.tickIdentity()) revision++;
        if (!quit && queue.tick()) revision++;
        if (!quit && !restoring.isEmpty()) resumeWork();
        boolean accountChanged = !quit && !accounts.saving() && accounts.refresh.tick(this, System.nanoTime());
        if (accountChanged) revision++;
        if (screen == Screen.REPORT && "用量详情".equals(reportTitle)) {
            long second = System.currentTimeMillis() / 1000L;
            if (accountChanged || usageSecond != second) {
                usageSecond = second;
                String current = usageReport();
                if (!current.equals(report)) {
                    report = current;
                    revision++;
                }
            }
        }
        pollLiterature();
        if (accounts.login.update(this)) revision++;
        int secret = zenodoCredentials.scope();
        if (secretScope != secret) {
            secretScope = secret;
            revision++;
        }
        if (accounts.alias.active() && accounts.alias.blink(attentive)) revision++;
        if (chat.sync(this) || chat.blink(chatOpen() && attentive)) revision++;
        long clockNanos = System.nanoTime();
        if (attentive && StudioConversationDesk.active(this) && automating()
                && conversation.current(this).tick(clockNanos)) revision++;
        settleExpression(clockNanos);
        tickDraw(clockNanos, drawOutput);
        long nextFrame = attentive && screen == Screen.ROOM && options.motion()
                && options.season() != StudioRoomOptions.Season.OFF ? StudioSeasons.tick(clockNanos) : -1;
        if (windowFrame != nextFrame) {
            windowFrame = nextFrame;
            revision++;
        }
        soundtrack();
        if (reveal != null) {
            long now = System.nanoTime();
            if (!reveal.active(now)) {
                reveal = null;
                revision++;
            } else {
                if (reveal.firstGolden(now)) music.cue("gold");
                if (reveal.redraw(now)) revision++;
                else if (rendered == revision && screen == Screen.POOL && !modal()) {
                    reveal.prepareFade(canvas, this, now);
                }
            }
        }
        ResearchAgent agent = running;
        boolean active = publicationTurn != null ? publicationTurn.canSteer() : agent != null && agent.running();
        if (active != canSteer) {
            canSteer = active;
            if (active && publicationTurn == null) progress = "正在使用 ChatGPT 方案 · Codex 只读讨论中";
            revision++;
        }
    }

    /** Current visual revision, used to avoid redundant GPU uploads. */
    public long revision() { return revision; }

    boolean renderedAfter(long previous) { return rendered > previous; }

    /** Client width only affects the reader footer. Page and input coordinates stay logical. */
    public void readerWindowWidth(int width) {
        if (width <= 0) return;
        boolean compact = width <= 1080;
        if (canvas.compactReader == compact) return;
        canvas.compactReader = compact;
        if (screen == Screen.READER && !modal()) revision++;
    }

    /** The frame belongs to the controller until the next visual change. */
    public BufferedImage render() {
        refreshLanguage();
        if (rendered != revision) {
            canvas.paint(this);
            rendered = revision;
        }
        return canvas.frame;
    }

    /** Update pointer feedback in logical coordinates. */
    public void hover(int x, int y) {
        if (!formOpen() && screen == Screen.ACCOUNTS && accounts.pointerMove(x, y)) {
            hovered = "";
            revision++;
            return;
        }
        render();
        if (canvas.scrollBar.dragging()) {
            canvas.scrollBar.drag(y);
            revision++;
            return;
        }
        if (accounts.alias.active() && accounts.alias.drag(x, y)) revision++;
        if (form.showing() && form.drag(x, y)) revision++;
        if (knowledge.filters.drag(x, y)) revision++;
        if (chatOpen() && !modal() && chat.drag(x, y)) revision++;
        if (deskTyping() && !modal() && conversation.dragging) {
            conversation.current(this).composer.input.drag(x, y);
            revision++;
        }
        String id = canvas.hit(x, y);
        if (!id.equals(hovered)) {
            hovered = id;
            revision++;
        }
    }

    /** End a native drag without exposing account actions to automation. */
    public void nativeRelease(int x, int y) {
        if (canvas.scrollBar.dragging()) {
            render();
            canvas.scrollBar.drag(y);
            canvas.scrollBar.cancel();
            revision++;
            return;
        }
        var anchor = poolDrag;
        poolDrag = null;
        if (anchor != null && drawPoolOpen() && !modal() && reveal == null) {
            long dx = (long) x - anchor.x;
            if (Math.abs(dx) >= 80 && Math.abs(dx) >= 2 * Math.abs((long) y - anchor.y)) {
                changePool(dx < 0 ? 1 : -1);
                revision++;
            }
            return;
        }
        if (modal()) {
            if (form.showing() && form.drag(x, y)) revision++;
            form.cancelDrag();
            if (knowledge.filters.drag(x, y)) revision++;
            knowledge.filters.cancelDrag();
            return;
        }
        if (accounts.alias.active()) {
            if (accounts.alias.drag(x, y)) revision++;
            accounts.alias.cancelDrag();
            return;
        }
        if (chatOpen()) {
            if (chat.drag(x, y)) revision++;
            chat.cancelDrag();
            return;
        }
        if (deskTyping() && conversation.dragging) {
            conversation.current(this).composer.input.drag(x, y);
            conversation.dragging = false;
            revision++;
            return;
        }
        if (screen != Screen.ACCOUNTS) return;
        try {
            accounts.release(this, x, y);
        } catch (IOException | RuntimeException failed) {
            message = "账号顺序未能更新。";
        } finally {
            accounts.cancelDrag();
            revision++;
        }
    }

    void postChatUpdate(Runnable action) {
        updates.add(() -> {
            action.run();
            if (chatOpen()) revision++;
        });
    }

    /** The game window routes committed text only while this page is visible. */
    public boolean chatOpen() { return screen == Screen.CHAT; }

    public void nativeAccountInput(com.xenoamess.cyan_potion.base.GameWindow window) {
        accounts.alias.bind(window);
    }

    public boolean formOpen() { return form.showing() || zenodoCredentials.showing() || knowledge.filters.showing(); }

    /** Account editors use their own input routing, but also hold unconfirmed changes. */
    public boolean exitEditorOpen() { return formOpen() || accounts.alias.active(); }

    /** An account write runs outside the foreground worker and is interrupted on close. */
    public boolean exitConfirmationRequired() {
        return researchInProgress() || accounts.saving() || extensions.active() || realtime.showing();
    }

    boolean capabilitiesOpen() { return capabilitiesOpen; }

    private boolean modal() {
        return accounts.deletion != null || deviceLogin.showing() || capabilitiesOpen || threads.showing() || realtime.showing() || mcpSettings.showing()
                || extensions.showing() || media.showing() || questions.showing() || executionOpen || drawVisible() || approval.showing() || handoff.showing() || picker.showing()
                || formOpen() || savingCorrection();
    }

    public boolean textOpen() {
        return !deviceLogin.showing() && (realtime.enteringKey() || questions.showing() || formOpen() || !modal() && (chatOpen() || accounts.alias.active() || deskTyping()));
    }

    private boolean deskTyping() {
        return StudioConversationDesk.editable(this)
                && (conversation.focused || conversation.current(this).composer.attachments.open());
    }

    public int textScope() {
        if (realtime.enteringKey()) return realtime.scope();
        if (zenodoCredentials.showing()) return zenodoCredentials.scope();
        if (knowledge.filters.showing()) return knowledge.filters.scope();
        if (form.showing()) return form.scope() - 100_000_000;
        if (deskTyping()) return conversation.current(this).scope;
        return accounts.alias.active() ? accounts.alias.scope() : chatInputScope();
    }

    /** Losing native focus must end a drag even if the button is released in another app. */
    public void cancelChatDrag() {
        if (canvas.scrollBar.dragging()) {
            canvas.scrollBar.cancel();
            revision++;
        }
        poolDrag = null;
        chat.cancelDrag();
        conversation.dragging = false;
        if (accounts.cancelDrag()) revision++;
        accounts.alias.cancelDrag();
        form.cancelDrag();
        knowledge.filters.cancelDrag();
    }

    /** Identify the editor that owned a queued key, including changes inside the history panel. */
    public int chatInputScope() { return chatOpen() && !chat.history && !chat.sources.open() && !chat.activity.open() && !chat.attachments().open() ? chat.dialogue.current() : 0; }

    /** Desktop text never passes through the automation event log. */
    public void chatCodePoint(int codePoint) {
        if (Character.isValidCodePoint(codePoint)) chatText(Character.toString(codePoint));
    }

    /** Insert one committed desktop text event as a single edit, independent of key actions. */
    public void chatText(String committed) {
        if (textOpen()) {
            if (realtime.enteringKey()) realtime.type(committed);
            else if (questions.showing()) questions.type(committed);
            else if (zenodoCredentials.showing()) zenodoCredentials.type(committed);
            else if (knowledge.filters.showing()) knowledge.filters.type(committed);
            else if (form.showing()) form.type(committed);
            else if (accounts.alias.active()) accounts.alias.type(committed);
            else if (deskTyping()) {
                var composer = conversation.current(this).composer;
                if (!composer.attachments.open()) composer.input.type(committed);
            }
            else chat.type(this, committed);
            revision++;
        }
    }

    /** Key actions arrive separately from committed Unicode text. */
    public void chatKey(int key, int mods) {
        if (textOpen()) {
            if (realtime.enteringKey()) realtime.key(key, mods);
            else if (questions.showing()) questions.key(key, mods);
            else if (zenodoCredentials.showing()) zenodoCredentials.key(key, mods);
            else if (knowledge.filters.showing()) knowledge.filters.key(key, mods);
            else if (form.showing()) form.key(key, mods);
            else if (accounts.alias.active()) accounts.alias.key(key, mods);
            else if (deskTyping()) deskKey(key, mods);
            else chat.key(this, key, mods);
            revision++;
        }
    }

    /** Ctrl + wheel is reserved for the PDF viewport, never for overlays or text entry. */
    public boolean readerZoomAvailable() {
        return !modal() && !textOpen() && (screen == Screen.READER && pdf != null && reading == null
                || screen == Screen.LIBRARY && bookshelf.reading());
    }

    /** Scroll the conversation without moving the text caret or the underlying desk. */
    public void chatWheel(double offset) {
        if (!Double.isFinite(offset) || offset == 0) return;
        if (deviceLogin.showing()) return;
        if (questions.showing()) questions.scroll(offset);
        else if (drawVisible()) drawWait.scroll(offset);
        else if (picker.showing()) picker.scroll(offset);
        else if (knowledge.filters.showing()) knowledge.filters.scroll(offset);
        else if (form.showing()) form.scroll(offset);
        else if (realtime.showing()) realtime.scroll(offset);
        else if (media.showing() && !approval.showing()) media.scroll(offset);
        else if (extensions.showing() && !approval.showing()) extensions.key(this, offset > 0 ? "LEFT" : "RIGHT");
        else if (screen == Screen.LIBRARY && bookshelf.active() && !modal()) {
            bookshelf.key(this, offset > 0 ? "UP" : "DOWN");
        }
        else if (reading != null && !modal() && progress.isEmpty()) reading.scroll(offset);
        else if (deckOpen() && !modal()) deck.move(offset > 0 ? -1 : 1);
        else if (calendarOpen() && !modal()) {
            if (calendar.summary()) reportPage += offset > 0 ? -1 : 1;
            else calendar.scroll(offset > 0 ? -1 : 1);
        } else if ((submissionOpen() || preprintOpen()) && !modal()) reportPage += offset > 0 ? -1 : 1;
        else if (StudioConversationDesk.active(this) && !modal()) {
            var view = conversation.current(this);
            if (view.composer.attachments.open()) view.composer.attachments.scroll(offset);
            else view.feed.scroll(offset);
        }
        else if (chatOpen() && !modal()) chat.scroll(offset);
        else return;
        revision++;
    }

    /** Register the engine's framebuffer reader. */
    public void nativeCapture(Supplier<BufferedImage> capture) { this.capture = capture; }

    /** Register the native text input method. */
    public void nativeEditor() {
        approval.bind(form);
        this.editor = approval;
    }

    /** Whether an exit request was accepted. */
    public boolean quitting() { return quit; }

    @Override public List<Command> commands() { return StudioCommands.catalog(); }

    @Override public JsonNode state() {
        render();
        var result = JSON.createObjectNode().put("runtime", nativeMode ? "native" : "headless")
                .put("language", language.texts().language()).put("screen", screen.name())
                .put("questionCards", questions.count()).put("questionOpen", questions.showing())
                .put("voiceEnabled", voice.enabled()).put("voiceInstalling", voice.installing())
                .put("revision", revision).put("trash", trash).put("discards", discards)
                .put("revealing", reveal != null).put("cardSkin", cardSkin.key())
                .put("poolQueueSize", queue.size()).put("poolQueueActive", queue.active())
                .put("poolQueueOpen", queue.showing()).put("deckOpen", deckOpen()).put("drawPoolOpen", drawPoolOpen())
                .put("poolTotal", poolTotal).put("poolFiltered", topicFilter.active())
                .put("cards", cards.size()).put("papers", papers.size()).put("selected", selected)
                .put("readZoom", readZoom).put("readOffset", readOffset).put("edition", edition).put("pages", pages).put("page", pages == 0 ? 0 : page + 1)
                .put("step", run == null ? 0 : run.step()).put("status", run == null ? "NONE" : run.status().name())
                .put("formalArticle", formalArticle).put("autoResearch", automating())
                .put("busy", worker != null || chat.anyBusy() || drawVisible() || media.busy() || extensions.busy()).put("drawing", drawing())
                .put("drawBackground", drawing() && drawBackground).put("drawResultReady", hasDrawResult())
                .put("shellEnabled", false).put("quitting", quit);
        if (screen == Screen.ROOM) {
            var current = options.seasonFor(java.time.LocalDate.now());
            result.put("expression", expression().name()).put("season", tour.view(current).name())
                    .put("seasonPreview", tour.touring(current));
        }
        if (screen == Screen.READER) {
            result.put("bookmarkCount", readTools.markCount()).put("bookmarked", readTools.marked(page))
                    .put("matchingPages", readTools.hitCount());
        }
        if (chatOpen()) chat.state(result);
        if (screen == Screen.LIBRARY) result.set("bookshelf", JSON.valueToTree(bookshelf.state()));
        if (drawPoolOpen()) {
            result.put("drawPool", drawPool.name());
            var subjects = result.putArray("drawSubjects");
            StudioDrawBanner.members(drawPool).forEach(subject -> subjects.add(subject.code()));
        }
        if (deckOpen() && reveal == null) result.put("deckPage", deck.page() + 1)
                .put("deckPages", deck.pages()).put("deckCount", deck.count()).put("deckTab", deck.tab().name())
                .put("deckFiltered", deck.filtered());
        if (calendarOpen()) calendar.state(result);
        if (screen == Screen.STORY) result.set("story", JSON.valueToTree(story.state()));
        if (screen == Screen.CARD_SKINS) {
            result.put("skinPreview", gallery.choice().key()).put("skinView", gallery.view());
        }
        // A grade filter can disclose an unrevealed card through its match count, even without a badge.
        if (reveal != null && topicFilter.active()) result.remove("cards");
        if (reveal == null && !cards.isEmpty()) result.put("badge", cards.get(selected).badge());
        boolean desk = StudioConversationDesk.active(this);
        result.put("deskConversation", desk).put("deskPdf", StudioDeskPdf.active(this))
                .put("deskStep", desk ? conversation.current(this).selected : -1)
                .put("deskReferenceChoice", desk && run.awaitingReferenceChoice());
        if (paper != null) result.put("kind", kind.name()).put("versions", paper.versions().size());
        var shortcuts = result.putObject("shortcuts");
        if (!privateReading() && acceptsNavigation()) {
            for (String key : StudioKeymap.choices()) {
                String action = keymap.action(key);
                if (!action.isEmpty()) shortcuts.put(key, action);
            }
        }
        var controls = result.putArray("controls");
        canvas.controls.forEach(c -> controls.addObject().put("id", c.id())
                .put("x", c.x() + c.w() / 2).put("y", c.y() + c.h() / 2)
                .put("nativeOnly", privateReading() || c.nativeOnly()));
        return result;
    }

    @Override public byte[] screenshot() throws IOException {
        var out = new ByteArrayOutputStream();
        boolean privatePage = privateReading() || privateDraftReport()
                || screen == Screen.LIBRARY && bookshelf.privateView()
                || screen == Screen.REPLY && advisor.signedIn()
                || StudioConversationDesk.active(this) && (advisor.signedIn() || run.awaitingReferenceChoice()
                || !conversation.current(this).composer.input.text().isEmpty()
                || conversation.current(this).composer.hasCitation() || !run.instructions().isEmpty()
                || conversation.current(this).composer.attachments.privateContent()
                || conversation.current(this).events.revision() > 0)
                || (screen == Screen.ACCOUNTS || screen == Screen.SETTINGS) && !advisor.profiles().isEmpty()
                || screen == Screen.REPORT && ("用量详情".equals(reportTitle) || DRAW_REPORT.equals(reportTitle));
        if (privatePage || modal() || accounts.test != null || accounts.alias.active() || accounts.login.active() || chatOpen() && (advisor.signedIn() || chat.dialogue.hasPrivateContent() || !chat.input.text().isEmpty() || !chat.dialogue.turns().isEmpty()
                || !chat.question.isEmpty() || !chat.partial.isEmpty())) {
            // A player's actual conversation is visible only in the local window.
            var masked = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_RGB);
            var pen = masked.createGraphics();
            try {
                pen.setColor(new java.awt.Color(0x153f38));
                pen.fillRect(0, 0, 1440, 900);
                pen.setFont(new java.awt.Font("Dialog", java.awt.Font.PLAIN, 30));
                pen.setColor(new java.awt.Color(0xfff9e9));
                String label = language.texts().get("ui.screenshot.private");
                pen.drawString(label, (masked.getWidth() - pen.getFontMetrics().stringWidth(label)) / 2, 460);
            } finally {
                pen.dispose();
            }
            ImageIO.write(masked, "png", out);
        } else ImageIO.write(capture == null ? render() : capture.get(), "png", out);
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
            if (!local && !command.equals("quit") && (privateReading() || modal() || switchingCollection() || importingWorkspace()
                    || chatOpen() && chat.dialogue.hasPrivateContent())) throw new IllegalStateException();
            if (!command.equals("ui_key") || screen != Screen.ROOM) touches.clearFocus();
            switch (command) {
                case "ui_click" -> {
                    if (local) {
                        cancelChatDrag();
                        if (canvas.scrollBar.press(args.get("x").intValue(), args.get("y").intValue())) break;
                    }
                    String id = canvas.hit(args.get("x").intValue(), args.get("y").intValue());
                    if ((deviceLogin.showing() || questions.showing()) && local) {
                        if (!id.isEmpty()) press(id, true);
                    } else if (picker.showing() && local) picker.press(id);
                    else if (zenodoCredentials.showing() && local) zenodoCredentials.press(id);
                    else if (knowledge.filters.showing() && local)
                        knowledge.filters.click(canvas.find(id), args.get("x").intValue(), args.get("y").intValue());
                    else if (form.showing() && local) form.click(id, args.get("x").intValue(), args.get("y").intValue());
                    else if (accounts.alias.active() && local) {
                        accounts.alias.press(id, args.get("x").intValue(), args.get("y").intValue());
                    } else if (local && !modal() && StudioConversationDesk.editable(this)
                            && (id.equals("desk_input") || id.isEmpty())) {
                        conversation.focused = conversation.dragging = !id.isEmpty();
                        if (conversation.focused) conversation.current(this).composer.input.clickInComposer(
                                args.get("x").intValue(), args.get("y").intValue());
                    } else if (chatOpen() && !modal() && local && (id.equals("chat_input") || id.isEmpty())) {
                        chat.click(id.equals("chat_input"), args.get("x").intValue(), args.get("y").intValue());
                    } else if (id.isEmpty() && local && drawPoolOpen() && !modal() && reveal == null) {
                        int x = args.get("x").intValue(), y = args.get("y").intValue();
                        if (x >= 36 && x < 1404 && y >= 102 && y < 728) poolDrag = new java.awt.Point(x, y);
                    } else if (!id.isEmpty()) {
                        press(id, local);
                        if (local && id.startsWith("account_drag_")) {
                            accounts.anchor(args.get("x").intValue(), args.get("y").intValue());
                        }
                    }
                }
                case "ui_key" -> key(args.get("key").textValue(), local);
                case "press" -> press(args.get("id").textValue(), local);
                case "filter_topics" -> filterTopics(args.get("conditions").textValue());
                case "add_topic" -> add(args.get("title").textValue(), args.get("question").textValue());
                case "save_draft" -> save(args.get("title").textValue(), args.get("body").textValue());
                case "instruct" -> {
                    if (automating() || awaitingOpening()) throw new IllegalStateException();
                    recordInstruction(args.get("text").textValue());
                }
                case "quit" -> {
                    zenodoSettingsVisit = null;
                    quit = true;
                }
                default -> throw new IllegalArgumentException();
            }
            return JSON.createObjectNode().put("ok", true);
        } catch (IOException | RuntimeException error) {
            if (!local) throw new IllegalArgumentException("Research room action unavailable");
            message = error instanceof Notebook.DuplicateTopic || error instanceof StudioConsent.Unavailable || error instanceof PaperPdf.ImageUnavailable ? error.getMessage()
                    : "这次操作没有完成。请核对当前页面、输入、重复题目、Git 和目录权限。";
            return JSON.createObjectNode().put("ok", false);
        } finally {
            chat.sync(this);
            revision++;
        }
    }

    private void key(String key, boolean local) throws IOException {
        if (deviceLogin.showing()) {
            if (local && key.equals("ESCAPE")) deviceLogin.close();
            return;
        }
        if (questions.showing()) {
            if (local && key.equals("ESCAPE")) questions.press(this, "questions_later");
            return;
        }
        if (switchingCollection() || importingWorkspace()) {
            if (local && key.equals("ESCAPE") && (importingWorkspace() || switchPhase == SwitchPhase.CHECKING))
                press("cancel", true);
            return;
        }
        if (executionOpen) {
            if (local && key.equals("ESCAPE")) StudioExecutionPage.handle(this, "execution_back");
            return;
        }
        if (drawVisible()) {
            if (!local) throw new IllegalStateException();
            switch (key) {
                case "ESCAPE" -> drawWait.press("draw_animation");
                case "UP" -> drawWait.scroll(1);
                case "DOWN" -> drawWait.scroll(-1);
                case "HOME" -> drawWait.scroll(Double.MAX_VALUE);
                case "END" -> drawWait.press("draw_latest");
                case "PAGE_UP" -> drawWait.scroll(3);
                case "PAGE_DOWN" -> drawWait.scroll(-3);
                default -> { }
            }
            return;
        }
        if (picker.showing()) {
            if (local) picker.key(key);
            return;
        }
        if (formOpen() || savingCorrection()) return;
        if (approval.showing()) {
            if (!local) throw new IllegalStateException();
            switch (key) {
                case "ESCAPE" -> approval.press(this, "approval_cancel");
                case "LEFT", "UP" -> approval.press(this, "approval_back");
                case "RIGHT", "DOWN" -> approval.press(this, "approval_next");
                default -> { }
            }
            return;
        }
        if (handoff.showing()) {
            if (!local) throw new IllegalStateException();
            switch (key) {
                case "ESCAPE" -> handoff.press(this, "transfer_cancel");
                case "LEFT", "UP" -> handoff.press(this, "transfer_back");
                case "RIGHT", "DOWN" -> handoff.press(this, "transfer_next");
                default -> { }
            }
            return;
        }
        if (threads.showing()) {
            if (local && key.equals("ESCAPE")) threads.escape();
            return;
        }
        if (realtime.showing()) {
            if (local) realtime.key(key);
            return;
        }
        if (mcpSettings.showing()) {
            if (local && key.equals("ESCAPE")) mcpSettings.close();
            return;
        }
        if (extensions.showing()) {
            if (local) extensions.key(this, key);
            return;
        }
        if (media.showing()) {
            if (local && key.equals("ESCAPE")) media.close();
            return;
        }
        if (capabilitiesOpen) {
            if (local && key.equals("ESCAPE")) capabilitiesOpen = false;
            return;
        }
        if (screen == Screen.LIBRARY && bookshelf.key(this, key)) return;
        if (accounts.test != null) {
            if (!local) throw new IllegalStateException();
            if (key.equals("ESCAPE")) {
                if (!accounts.test.pending()) accounts.test = null;
                else if (canvas.find("account_test_stop") != null) press("account_test_stop", true);
            }
            return;
        }
        if (accounts.deletion != null) {
            if (!local) throw new IllegalStateException();
            if (key.equals("ESCAPE")) press("account_delete_cancel", true);
            return;
        }
        if (accounts.login.active()) {
            if (!local) throw new IllegalStateException();
            if (key.equals("ESCAPE")) press(progress.isEmpty() ? "account_login_cancel" : "cancel", true);
            return;
        }
        if (accounts.alias.active()) {
            if (!local) throw new IllegalStateException();
            if (key.equals("ESCAPE")) accounts.alias.cancel();
            return;
        }
        if (chatOpen()) {
            if (!local && advisor.signedIn()) throw new IllegalStateException();
            switch (key) {
                case "ESCAPE" -> chat.escape(this);
                case "UP" -> chat.scroll(1);
                case "DOWN" -> chat.scroll(-1);
                default -> throw new IllegalStateException();
            }
            return;
        }
        if (reveal != null && (key.equals("ESCAPE") || key.equals("SPACE"))) {
            skipReveal();
            return;
        }
        if (screen == Screen.CARD_SKINS) {
            String action = gallery.shortcut(key);
            if (!action.isEmpty()) press(action, local);
            return;
        }
        if (drawPoolOpen()) {
            switch (key) {
                case "ESCAPE", "TAB" -> openDeck();
                case "LEFT", "UP", "PAGE_UP" -> changePool(-1);
                case "RIGHT", "DOWN", "PAGE_DOWN" -> changePool(1);
                default -> { if (acceptsNavigation()) navigation(keymap.action(key)); }
            }
            return;
        }
        if (deckOpen()) {
            switch (key) {
                case "ESCAPE" -> navigate(Screen.ROOM);
                case "TAB" -> deck.nextTab();
                case "CTRL+V" -> press("add", local);
                case "ENTER", "SPACE" -> {
                    if (!deck.rows().isEmpty()) deckAction("deck_row_0");
                    else deckAction("deck_draw");
                }
                case "LEFT", "UP", "PAGE_UP" -> deck.move(-1);
                case "RIGHT", "DOWN", "PAGE_DOWN" -> deck.move(1);
                case "HOME" -> deck.move(-deck.page());
                case "END" -> deck.move(deck.pages());
                default -> { if (acceptsNavigation()) navigation(keymap.action(key)); }
            }
            return;
        }
        if (screen == Screen.PAPER_TOOLS && key.equals("ESCAPE") && canvas.find("manuscript_back") != null) {
            press("manuscript_back", local);
            return;
        }
        if (StudioConversationDesk.active(this)) {
            var view = conversation.current(this);
            switch (key) {
                case "UP", "DOWN" -> { view.feed.scroll(key.equals("UP") ? 1 : -1); return; }
                case "PAGE_UP", "PAGE_DOWN" -> { view.feed.scroll(key.equals("PAGE_UP") ? 5 : -5); return; }
                case "END" -> { view.feed.latest(); view.selected = -1; return; }
            }
        }
        if (screen == Screen.POOL && queue.showing()) {
            String action = switch (key) {
                case "ESCAPE", "TAB" -> "queue_back";
                case "LEFT", "UP" -> "queue_prev";
                case "RIGHT", "DOWN" -> "queue_next";
                default -> "";
            };
            if (!action.isEmpty()) {
                if (canvas.find(action) != null) press(action, local);
                return;
            }
        }
        if (screen == Screen.STORY) {
            String shortcut = story.shortcut(key);
            if (!shortcut.isEmpty() && canvas.find(shortcut) != null) press(shortcut, local);
            return;
        }
        if (reading != null) {
            String action = switch (key) {
                case "LEFT" -> "reading_prev";
                case "RIGHT" -> "reading_next";
                case "UP" -> "reading_up";
                case "DOWN" -> "reading_down";
                case "ESCAPE" -> progress.isEmpty() ? "reading_pdf" : "cancel";
                default -> "";
            };
            if (!action.isEmpty()) {
                if (canvas.find(action) != null) press(action, local);
                return;
            }
        }
        if (key.equals("ESCAPE")) {
            if (screen == Screen.POST || screen == Screen.MORE) {
                navigate(screen == Screen.MORE ? Screen.ROOM : Screen.MORE);
                return;
            }
            if (screen == Screen.ASSISTANTS) {
                navigate(StudioResearch.hasRecord(this) ? Screen.RESEARCH : Screen.PAPER_TOOLS);
                return;
            }
            String close = switch (screen) {
                case PROLOGUE -> "prologue_skip";
                case CARD -> "card_close";
                case POOL -> "deck_open";
                case DIFF -> "diff_close";
                case REPORT -> "report_close";
                case PAPER_TOOLS, RESEARCH -> "desk";
                case ACCOUNTS -> accountsFromDraw ? "pool" : "";
                case NETWORK -> "network_back";
                case RULE_LIBRARY -> "rule_back";
                case LITERATURE_WATCH -> "watch_back";
                case GUIDE -> "more";
                default -> "";
            };
            if (!close.isEmpty() && canvas.find(close) != null) {
                press(close, local);
                return;
            }
        }
        if (screen == Screen.PROLOGUE && (key.equals("ENTER") || key.equals("SPACE"))) {
            if (canvas.find("prologue_next") != null) press("prologue_next", local);
            return;
        }
        if (screen == Screen.ROOM && acceptsNavigation()) {
            String touch = touches.shortcut(key, canvas);
            if (touch != null) {
                if (!touch.isEmpty()) press(touch, local);
                return;
            }
        }
        if (acceptsNavigation() && navigation(keymap.action(key))) return;
        if (calendarOpen() && calendar.key(key)) return;
        String id = switch (key) {
            case "ESCAPE" -> screen == Screen.READER ? "reader_close" : screen == Screen.REPLY ? "back" : screen == Screen.DESK ? "library" : "room";
            case "LEFT" -> "previous";
            case "RIGHT" -> "next";
            case "ZOOM_IN" -> readerZoomAvailable() ? "reader_zoom_in" : "";
            case "ZOOM_OUT" -> readerZoomAvailable() ? "reader_zoom_out" : "";
            case "UP" -> screen == Screen.READER ? "scroll_up" : "previous";
            case "DOWN" -> screen == Screen.READER ? "scroll_down" : "next";
            case "ENTER", "SPACE" -> screen == Screen.ROOM ? "pool" : screen == Screen.POOL ? (discards ? "card_detail" : "start") : "next";
            case "CTRL+V" -> screen == Screen.POOL ? "add" : "edit";
            case "TAB" -> screen == Screen.POOL ? (discards ? "discard_view" : "trash_view") : "pool";
            default -> "";
        };
        if (id.equals("previous") || id.equals("next")) {
            String dir = id.equals("next") ? "next" : "prev";
            id = switch (screen) {
                case DIFF -> "diff_" + dir;
                case CARD -> "card_" + dir;
                case REPORT -> "report_" + dir;
                case ASSISTANTS -> "help_" + dir;
                case POST -> "post_" + dir;
                default -> id;
            };
        }
        if (canvas.find(id) != null) press(id, local);
    }

    private boolean acceptsNavigation() {
        return !switchingCollection() && !importingWorkspace() && !modal() && !textOpen() && accounts.test == null && !accounts.login.active()
                && reveal == null && screen != Screen.PROLOGUE && screen != Screen.STORY && screen != Screen.CARD_SKINS;
    }

    /** The only actions assignable to shortcuts open a screen. No native dialogs or external effects. */
    private boolean navigation(String id) throws IOException {
        switch (id) {
            case "room" -> navigate(Screen.ROOM);
            case "pool" -> {
                boolean resume = screen == Screen.ACCOUNTS && accountsFromDraw;
                openDeck();
                if (resume) deckAction("deck_draw");
            }
            case "library" -> navigate(Screen.LIBRARY);
            case "settings" -> navigate(Screen.SETTINGS);
            case "more" -> navigate(Screen.MORE);
            case "guide" -> navigate(Screen.GUIDE);
            case "resources" -> navigate(Screen.RESOURCES);
            case "career" -> { updateCareer(); navigate(Screen.CAREER); }
            default -> { return false; }
        }
        return true;
    }

    // Only dispatch controls present in the last frame, after higher-priority editors and approvals.
    private boolean toolControl(String id) throws IOException {
        if (realtime.showing()) realtime.press(id);
        else if (mcpSettings.showing()) mcpSettings.press(this, id);
        else if (extensions.showing()) extensions.press(this, id);
        else if (media.showing()) media.press(this, id);
        else if (id.equals("realtime")) realtime.open();
        else if (id.equals("capabilities")) capabilitiesOpen = true;
        else if (capabilitiesOpen) {
            switch (id) {
                case "capabilities_back" -> capabilitiesOpen = false;
                case "mcp_settings" -> mcpSettings.open(this);
                case "ext_open" -> extensions.press(this, id);
                case "media_open" -> media.open(this);
                case "tool_approvals" -> questions.setApprovals(this, !questions.approvalsEnabled());
                default -> throw new IllegalStateException();
            }
        } else return false;
        return true;
    }

    private void press(String id, boolean local) throws IOException {
        var control = canvas.find(id);
        if (control == null || control.nativeOnly() && !local) throw new IllegalStateException();
        if (deviceLogin.showing()) {
            if (local) deviceLogin.press(id);
            return;
        }
        if (local && id.startsWith("questions_")) {
            questions.press(this, id);
            return;
        }
        if (id.equals("language") && (screen == Screen.SETTINGS || screen == Screen.PROLOGUE)) {
            language.switchLanguage(profile);
            refreshLanguage();
            return;
        }
        if (savingCorrection() && !id.equals("cancel") && !id.equals("exit_game")) return;
        if (executionOpen || id.equals("execution_settings")) {
            if (!local || screen != Screen.SETTINGS
                    || worker != null || drawing() || !StudioExecutionPage.handle(this, id)) {
                throw new IllegalStateException();
            }
            return;
        }
        if (drawVisible()) {
            if (!local) throw new IllegalStateException();
            switch (id) {
                case "draw_background" -> {
                    drawBackground = true;
                    message = "抽卡在后台继续。回到思维池可查看进度和实录。";
                }
                case "cancel" -> {
                    if (drawWait.requestCancel()) {
                        drawWait.progress("正在取消…");
                        drawOutput = null;
                        drawWorker.interrupt();
                    }
                }
                default -> drawWait.press(id);
            }
            return;
        }
        if (id.equals("draw_transcript")) {
            if (!local || screen != Screen.POOL || !canReadDrawTranscript()) throw new IllegalStateException();
            reportFromHere(lastDrawTranscript);
            reportTitle = DRAW_REPORT;
            message = "上次抽卡的公开输出，仅供核对。收录结果以题卡审核为准。";
            return;
        }
        if (id.equals("draw_view")) {
            if (!local || screen != Screen.POOL) throw new IllegalStateException();
            if (drawing()) drawBackground = false;
            else showDrawResult();
            return;
        }
        if (drawing() && switch (id) {
            case "draw_1", "draw_10", "draw_30", "draw_100", "draw_custom", "topic_recheck",
                    "schedule", "step_models", "model", "effort",
                    "models", "collection" -> true;
            default -> false;
        }) throw new IllegalStateException();
        if (picker.showing()) { picker.press(id); return; }
        if (zenodoCredentials.showing()) { zenodoCredentials.press(id); return; }
        if (form.showing()) {
            form.click(id, control.x() + control.w()/2, control.y() + control.h()/2);
            return;
        }
        if (id.equals("chat_model") || id.equals("chat_effort") || id.equals("model") || id.equals("effort")) {
            if (!local) throw new IllegalStateException();
            chat.cancelDrag();
            StudioModelPicker.open(this, control, chatOpen(), id.endsWith("model"));
            return;
        }
        if (approval.showing()) {
            if (!local) throw new IllegalStateException();
            approval.press(this, id);
            return;
        }
        if (screen == Screen.LIBRARY && bookshelf.press(this, id, local)) return;
        if (threads.showing() || id.equals("chat_threads") || id.equals("desk_threads")) {
            if (!local) throw new IllegalStateException();
            threads.press(this, id);
            return;
        }
        if (local && toolControl(id)) return;
        if (chatOpen()) {
            if (!local && (advisor.signedIn() || id.equals("chat_temporary") || id.startsWith("chat_attach"))) throw new IllegalStateException();
            if (id.equals("chat_login") || id.equals("chat_settings")) {
                chat.deselect();
                navigate(id.equals("chat_login") ? Screen.ACCOUNTS : Screen.SETTINGS);
            } else if (id.equals("chat_stop")) chat.stop();
            else chat.press(this, id);
            return;
        }
        if (id.equals("chat") && (screen == Screen.ROOM || screen == Screen.READER || screen == Screen.DESK
                || advisor.planEnabled() || chat.anyBusy())) {
            if (reading != null) reading.locateForChat(this);
            leaveReading();
            chat.open(this);
            return;
        }
        if (screen == Screen.CARD_SKINS) {
            if (id.equals("skin_apply")) {
                try {
                    gallery.choice().save(profile);
                } catch (IOException failed) {
                    gallery.saveFailed();
                    throw failed;
                }
                cardSkin = gallery.choice();
                returnFromOverlay(Screen.POOL);
                message = "已应用「" + cardSkin.label() + "」，题目和评级保持不变。";
            } else if (id.equals("skin_cancel")) {
                returnFromOverlay(Screen.POOL);
                message = "保留「" + cardSkin.label() + "」。";
            } else {
                gallery.select(id);
            }
            return;
        }
        if (screen == Screen.READER && id.startsWith("reading_")) {
            if (reading != null) reading.press(this, id);
            else {
                readTools.press(this, id);
                openingReading = true;
            }
            return;
        }
        if (screen == Screen.READER && switch (id) {
            case "reader_jump", "reader_find", "reader_hit_next", "reader_hit_prev",
                    "reader_mark", "reader_mark_next" -> true;
            default -> false;
        }) {
            readTools.press(this, id);
            return;
        }
        if (id.startsWith("draw_pool_")) {
            poolAction(id);
            return;
        }
        if (id.startsWith("deck_")) {
            deckAction(id);
            return;
        }
        if (id.equals("project_dismiss")) {
            projectExport.dismiss();
            return;
        }
        if (id.equals("project_status")) {
            edit("论文工程导出详情  ·  可复制保存位置", projectExport.details(), ignored -> {});
            return;
        }
        if (id.startsWith("desk_")) {
            deskAction(id);
            return;
        }
        if (id.startsWith("queue_")) {
            queue.act(id);
            return;
        }
        if (control.nativeOnly() && !id.equals("pause")) {
            if ((id.equals("auto_start") || id.equals("chat") || id.equals("discuss") || id.equals("codex")
                    || id.startsWith("draw_") || id.equals("topic_recheck")) && !advisor.planEnabled()) {
                if (id.startsWith("draw_") || id.equals("topic_recheck")) {
                    boolean returnToPool = drawPoolOpen();
                    navigate(Screen.ACCOUNTS);
                    accountsFromDraw = returnToPool;
                    message = returnToPool ? "请添加或登录 ChatGPT 账号，点「思维池」返回当前卡池。"
                            : "请先添加或登录 ChatGPT 账号，再核查题卡。";
                } else {
                    navigate(Screen.SETTINGS);
                    message = "请先登录 ChatGPT 账号。本地手录、编辑和阅读随时可用。";
                }
                return;
            }
            if (id.equals("topic_recheck")) {
                if (!local || !discards || (screen != Screen.POOL && screen != Screen.CARD)) throw new IllegalStateException();
                Card pending = cards.get(selected);
                if (!pending.pendingReview()) throw new IllegalStateException();
                if (screen == Screen.CARD) navigate(Screen.POOL);
                confirmDraw(1, pending.field(), pending);
                return;
            }
            external(id);
            return;
        }
        if (calendarOpen() && id.startsWith("calendar_")) {
            calendar.press(this, id);
            return;
        }
        if (navigation(id)) return;
        switch (id) {
            case "resource_refresh" -> navigate(Screen.RESOURCES);
            case "accounts" -> navigate(Screen.ACCOUNTS);
            case "network" -> navigate(Screen.NETWORK);
            case "literature_watch" -> {
                watchOrigin = screen;
                navigate(Screen.LITERATURE_WATCH);
            }
            case "watch_back" -> navigate(watchOrigin);
            case "network_back", "rule_back" -> navigate(Screen.SETTINGS);
            case "prologue_next" -> prologue.next();
            case "prologue_explain" -> prologue.explain();
            case "prologue_pool" -> openDeck();
            case "prologue_skip" -> navigate(Screen.ROOM);
            case "career_basics", "career_research", "career_results" -> career.selectTab(id);
            case "career_refresh" -> { updateCareer(); navigate(Screen.CAREER); }
            case "career_review", "career_review_prev", "career_review_next", "career_review_back", "career_review_done" -> {
                if (career.review(notebook, id)) updateCareer();
            }
            case "story" -> {
                updateCareer();
                story.open(affection, career.completed(), options.greetings());
                navigate(Screen.STORY);
            }
            case "story_add" -> {
                story.addQuestion(notebook);
                trash = false;
                topicFilter = StudioTopicFilter.ALL;
                cards = List.of();
                selected = 0;
                navigate(Screen.POOL);
            }
            case "post" -> {
                letters = StudioPost.letters(profile, java.time.LocalDate.now(), affection);
                postPage = 0;
                navigate(Screen.POST);
            }
            case "post_next" -> postPage++;
            case "post_prev" -> postPage--;
            case "calendar" -> StudioCalendarPage.open(this, false);
            case "moment", "moment_next" -> {
                voice.stop();
                var story = new StudioMoment(java.time.LocalDate.now(), moment++, affection);
                String text = story.read(language.texts());
                if (bookmark == null) reportFromHere(text);
                else report = text;
                bookmark = story;
                reportTitle = "窗边书签";
                message = language.texts().get("bookmark.hint");
            }
            case "moment_left" -> bookmark.respond(this, 1);
            case "moment_right" -> bookmark.respond(this, 2);
            case "moment_again" -> bookmark.respond(this, 0);
            case "last_page" -> lastPage();
            case "reveal_skip" -> skipReveal();
            case "reveal_replay" -> {
                var recent = notebook.topics().latestReveal();
                if (recent.isEmpty()) {
                    message = "最近一次抽卡没有可重播的题卡。手录和此前收录的题目仍在思维池。";
                } else {
                    var batch = recent.get();
                    playReveal(batch, true);
                    message = batch.discards().isEmpty()
                            ? "已重播最近收录的 " + batch.cards().size() + " 张历史题卡。未联网或更改思维池。"
                            : "重播 " + batch.faces().size() + " 张"
                            + (batch.pendingCount() == 0 ? "" : "，待核 " + batch.pendingCount() + " 张")
                            + "，F 废牌 " + batch.rejectedCount() + " 张。未更改思维池。";
                }
            }
            case "card_skins" -> {
                gallery.open(cardSkin);
                navigate(Screen.CARD_SKINS);
            }
            case "card_detail" -> { detailPage = 0; navigate(Screen.CARD); }
            case "card_close" -> navigate(Screen.POOL);
            case "card_next", "diff_next" -> detailPage++;
            case "card_prev", "diff_prev" -> detailPage--;
            case "diff" -> {
                var store = notebook.store();
                diff = new StudioDiff(store.readVersion(paper.id(), edition - 1), store.readVersion(paper.id(), edition));
                detailPage = 0;
                navigate(Screen.DIFF);
            }
            case "diff_close" -> { diff = null; navigate(Screen.DESK); }
            case "paper_tools" -> navigate(Screen.PAPER_TOOLS);
            case "manuscript_back" -> {
                if (screen == Screen.PAPER_TOOLS && StudioResearch.hasRecord(this)
                        && conversation.current(this).reading) readEdition(0);
                else {
                    if (StudioResearch.hasRecord(this)) conversation.current(this).reading = false;
                    navigate(Screen.DESK);
                }
            }
            case "manuscript" -> {
                navigate(Screen.DESK);
                manuscriptTools = true;
                message = "手动编辑只影响本篇。返回研究对话可继续和莱雯婷讨论。";
            }
            case "research_record" -> navigate(Screen.RESEARCH);
            case "assistants" -> { helperPage = 0; navigate(Screen.ASSISTANTS); }
            case "help_next" -> helperPage++;
            case "help_prev" -> helperPage--;
            case "report_close" -> navigate(reportOrigin);
            case "report_next" -> reportPage++;
            case "report_prev" -> reportPage--;
            case "preflight", "citations", "check_library", "excerpt_index", "timeline", "step_rules", "proof_status", "submissions" -> inspect(id);
            case "notebook" -> openDeck();
            case "books" -> navigate(Screen.LIBRARY);
            case "desk" -> {
                if (manuscriptTools) { navigate(Screen.DESK); break; }
                if (StudioResearch.hasRecord(this) && conversation.current(this).reading
                        && screen != Screen.READER) readEdition(0);
                else navigate(Screen.DESK);
            }
            case "reader_close" -> {
                if (StudioResearch.hasRecord(this)) conversation.current(this).reading = false;
                navigate(Screen.DESK);
            }
            case "reader_page", "reader" -> {
                if (StudioConversationDesk.active(this)
                        || screen == Screen.PAPER_TOOLS && StudioResearch.hasRecord(this)) readEdition(0);
                else navigate(Screen.READER);
            }
            case "reader_whole" -> StudioReader.whole(this);
            case "reader_zoom_in" -> StudioReader.zoom(this, 1);
            case "reader_zoom_out" -> StudioReader.zoom(this, -1);
            case "reader_fit" -> StudioReader.zoom(this, 0);
            case "scroll_down" -> readOffset = Math.min(StudioReader.maxOffset(pdf, readZoom), readOffset + StudioReader.STRIDE);
            case "scroll_up" -> readOffset = Math.max(0, readOffset - StudioReader.STRIDE);
            case "reply" -> navigate(Screen.REPLY);
            case "back" -> navigate(returnTo);
            case "tower" -> message = tour.advance(options.seasonFor(java.time.LocalDate.now()));
            case "face", "clip", "greenbook", "bookmark" -> {
                if (options.touch()) {
                    long now = System.nanoTime();
                    touches.press(id, affection, now).ifPresent(reply -> {
                        message = reply.line();
                        voice.say(this, new Object(), language.caption(reply.line()), true, false);
                        reaction = reply.expression();
                        reactionStarted = now;
                    });
                }
            }
            case "clear_topic_filter" -> filterTopics("");
            case "discard_view" -> {
                discards = !discards;
                trash = false;
                selected = 0;
                topicFilter = StudioTopicFilter.ALL;
                cards = List.of();
                navigate(Screen.POOL);
            }
            case "discard_rescue" -> {
                if (!discards || (screen != Screen.POOL && screen != Screen.CARD)) throw new IllegalStateException();
                try {
                    notebook.topics().rescue(cards.get(selected).id());
                } catch (IllegalArgumentException unavailable) {
                    navigate(Screen.POOL);
                    message = unavailable.getMessage();
                    return;
                }
                navigate(Screen.POOL);
                message = "已捞回思维池。题卡仍标为 F，请先核对风险，再手动开题。";
            }
            case "trash_view" -> { trash = !trash; selected = 0; navigate(Screen.POOL); }
            case "trash", "restore" -> {
                String cardId = cards.get(selected).id();
                if (trash) notebook.topics().restore(cardId);
                else {
                    queue.removeBeforeTrash(cardId);
                    notebook.topics().trash(cardId);
                }
                refresh();
                message = trash ? "放回思维池了。" : "已经放进垃圾桶。以后还可以找回来。";
            }
            case "start" -> {
                String version = LeanToolchains.resolve(lean, releases).orElse("stable");
                Card topic = cards.get(selected);
                Paper book;
                try {
                    book = notebook.startReviewed(cards.get(selected), version, schedule.attempts(),
                            Notebook.Harness.valueOf(newPaperMode().name()));
                } catch (Notebook.TopicChanged changed) {
                    if (deck != null) navigate(Screen.POOL);
                    else refreshTopics(topicFilter, true);
                    message = "选题内容已更新，请核对后再开题。";
                    return;
                }
                refresh();
                open(book, 0, 0);
                if (local && !topic.started() && run != null && run.history().isEmpty()
                        && advisor.planEnabled() && StudioResearch.canStart(this, automating())) authorizeResearch();
            }
            case "previous", "next" -> {
                int shift = id.equals("next") ? 1 : -1;
                switch (screen) {
                    case POOL -> selected += shift;
                    case LIBRARY -> shelf += shift;
                    case READER -> showPage(page + shift);
                    case DESK -> open(paper, edition, page + shift);
                    case REPLY -> replyPage += shift;
                    default -> throw new IllegalStateException();
                }
            }
            case "older", "newer" -> {
                int step = id.equals("older") ? -1 : 1;
                if (StudioDeskPdf.active(this)) readEdition(StudioDeskPdf.adjacent(this, step));
                else open(paper, edition + step, 0);
            }
            case "pause", "resume" -> {
                if (automating()) {
                    run = pilot.change(paper.id(), id.equals("pause") ? ResearchRun::pause : ResearchRun::resume);
                    if (id.equals("pause")) forgetStart(paper.id());
                    message = "已更新本篇进度，已发出的请求仍需核对结果。";
                } else checkpoint(id.equals("pause") ? run.pause() : run.resume());
            }
            default -> {
                if (id.startsWith("story_")) {
                    story.press(id);
                    return;
                }
                if (id.startsWith("helper_")) {
                    inspect(id);
                    return;
                }
                if (!id.startsWith("book_")) throw new IllegalArgumentException();
                open(papers.get(Integer.parseInt(id.substring(5))), 0, 0);
                if (StudioResearch.hasRecord(this)
                        && (kind == Notebook.Kind.COMPLETED || conversation.current(this).reading)) {
                    readEdition(kind == Notebook.Kind.COMPLETED ? StudioDeskPdf.latest(this) : 0);
                }
            }
        }
    }

    private void add(String title, String text) throws IOException {
        if (screen != Screen.POOL || drawPoolOpen() || discards || trash || queue.showing() || reveal != null) throw new IllegalStateException();
        notebook.topics().add(title.strip(), text.strip());
        leaveDeck();
        refreshTopics(StudioTopicFilter.ALL, false);
        message = "选题已存入思维池。X 表示手动指定，暂未评级。";
    }

    private void save(String title, String text) throws IOException {
        if (screen != Screen.DESK || automating() || edition != paper.versions().size()) throw new IllegalStateException();
        if (worker != null) throw new IllegalStateException();
        StudioArticle.checkQuick(notebook, paper, edition);
        var saved = notebook.saveDraft(paper.id(), edition, title.strip(), text);
        refresh();
        open(saved, 0, 0);
        message = "已保存英文笔记、排版源文件与纯文本预览。尚未编译 TeX 或核验证明。";
    }

    void checkpoint(ResearchRun next) throws IOException {
        next = notebook.saveRun(paper.id(), next);
        if (next.hold() != ResearchRun.Hold.NONE || run != null && run.pending() != null && next.pending() == null)
            forgetStart(next.id());
        run = next;
        if (next.status() == ResearchRun.Status.SHELVED) {
            kind = notebook.kind(paper.id());
            refresh();
            afterResearch();
        }
        message = "已保存本次研究记录。";
    }

    private void readEdition(int editionNumber) throws IOException {
        var view = conversation.current(this);
        var mark = view.place;
        int target = editionNumber > 0 ? editionNumber
                : mark != null && mark.edition() <= paper.versions().size() ? mark.edition() : StudioDeskPdf.latest(this);
        boolean restore = mark != null && mark.edition() == target;
        int index = restore ? mark.page() : 0;
        if (target != 0 && (target != edition || page != index || pdf == null)) open(paper, target, index);
        if (restore) {
            readZoom = mark.zoom();
            readOffset = Math.min(mark.offset(), StudioReader.maxOffset(pdf, readZoom));
        }
        view.reading = true;
        navigate(Screen.READER);
    }

    private void deskKey(int key, int mods) {
        var view = conversation.current(this);
        var files = view.composer.attachments;
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_V && mods == org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL
                && files.paste(this)) return;
        if (files.open()) {
            if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) files.close();
            return;
        }
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) conversation.blur();
        else if ((mods == 0 || mods == org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL)
                && (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER
                || key == org.lwjgl.glfw.GLFW.GLFW_KEY_KP_ENTER)) sendInstruction(mods != 0);
        else if (!view.composer.input.key(key, mods)) {
            if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_PAGE_UP) view.feed.scroll(5);
            if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_PAGE_DOWN) view.feed.scroll(-5);
        }
    }

    private void deskAction(String id) throws IOException {
        var view = conversation.current(this);
        if (id.equals("desk_cite") && StudioDeskPdf.active(this) && pdf != null) {
            if (!StudioConversationDesk.editableAfterReading(this)) {
                chat.open(this);
                return;
            }
            var passage = readTools.passage(this);
            view.composer.cite(edition, page + 1, passage == null ? "" : passage.text());
            view.reading = false;
            navigate(Screen.DESK);
            conversation.focused = true;
            return;
        }
        boolean header = switch (id) {
            case "desk_receipt", "desk_decide", "desk_resume", "desk_retry" -> true;
            default -> false;
        };
        if (!StudioConversationDesk.active(this) && !(header && (StudioDeskPdf.active(this)
                || screen == Screen.PAPER_TOOLS && StudioResearch.hasRecord(this)))) throw new IllegalStateException();
        if (id.startsWith("desk_attach") || id.equals("desk_files")) {
            if (!StudioConversationDesk.editable(this)) throw new IllegalStateException();
            view.composer.attachments.press(this, id);
            conversation.focused = true;
            return;
        }
        switch (id) {
            case "desk_graph" -> view.collapsed = !view.collapsed;
            case "desk_latest" -> { view.feed.latest(); view.selected = -1; }
            case "desk_uncite" -> view.composer.clearCitation();
            case "desk_send" -> sendInstruction(false);
            case "desk_change", "desk_decline", "desk_recall" -> decideMessage(id);
            case "desk_reference_retry", "desk_reference_next" -> answerReferenceChoice(id.equals("desk_reference_next"));
            case "desk_receipt", "desk_decide" -> {
                navigate(Screen.RESEARCH);
                StudioDecisions.handle(this, profile, id.equals("desk_receipt") ? "reconcile" : "manual_review");
            }
            case "desk_resume", "desk_retry" -> {
                if (automating()) {
                    if (id.equals("desk_resume")) run = pilot.change(paper.id(), ResearchRun::resume);
                    return;
                }
                if (id.equals("desk_resume")) checkpoint(run.resume());
                if (run.status() == ResearchRun.Status.READY
                        || run.status() == ResearchRun.Status.BLOCKED && run.pending() == null) authorizeResearch();
                else view.notice = StudioResources.status(run, false);
            }
            default -> {
                int index = Integer.parseInt(id.substring(id.lastIndexOf('_') + 1));
                if (id.startsWith("desk_step_")) {
                    view.selected = index;
                    view.feed.locate(index);
                } else if (id.startsWith("desk_toggle_")) view.feed.toggle(index);
                else if (id.startsWith("desk_reply_")) view.feed.reply(index);
                else if (id.startsWith("desk_version_")) readEdition(index);
                else throw new IllegalArgumentException();
            }
        }
    }

    private void answerReferenceChoice(boolean advance) {
        var view = conversation.current(this);
        if (!StudioConversationDesk.editable(this) || automating() || !progress.isEmpty()
                || !run.awaitingReferenceChoice()) return;
        try {
            var latest = notebook.run(paper.id()).orElseThrow(IOException::new);
            if (!latest.equals(run)) {
                view.notice = "研究记录已更新，请重新打开本篇查看。";
                return;
            }
            if (advance && !latest.pendingReferenceRevision().orElseThrow(IOException::new)
                    .equals(Stage.revisionOf(notebook, paper.id()))) {
                view.notice = "稿件已更新，请选「再试一次」核对新版。";
                return;
            }
            checkpoint(advance ? latest.acceptUnverifiedReferences() : latest.retryReferences());
        } catch (IOException | IllegalStateException unavailable) {
            view.notice = "选择未能保存，请重新打开本篇核对进度。";
            return;
        }
        // A button never sends or erases a draft in the adjacent composer.
        view.feed.latest();
        view.selected = -1;
        continueAfterAnswer();
    }

    private void continueAfterAnswer() {
        try {
            authorizeResearch();
        } catch (IOException | IllegalStateException unavailable) {
            conversation.current(this).notice = "回答已保存，请检查本篇研究状态。";
        }
    }

    String replyToPlayer(String id, UUID request, int basis, com.fasterxml.jackson.databind.JsonNode args) {
        try {
            if (!args.isObject() || args.size() != 6) throw new IllegalArgumentException();
            for (String field : java.util.List.of("message_id", "answer", "quote", "before", "after", "scope")) {
                var value = args.path(field);
                if (!value.isTextual() || !value.textValue().isEmpty() && !StudioDialogue.safe(value.textValue()))
                    throw new IllegalArgumentException();
            }
            String ref = UUID.fromString(args.get("message_id").textValue()).toString();
            String quote = args.get("quote").textValue(), before = args.get("before").textValue();
            String after = args.get("after").textValue(), scope = args.get("scope").textValue();
            var proposal = quote.isEmpty() && before.isEmpty() && after.isEmpty() && scope.isEmpty()
                    ? null : new ResearchRun.Proposal(basis, quote, before, after, scope);
            var answer = new ResearchRun.Instruction(UUID.randomUUID().toString(), args.get("answer").textValue(),
                    ResearchRun.MessageKind.ANSWER, ref, proposal);
            var saved = pilot.reply(id, request, answer);
            String spoken = args.get("answer").textValue();
            updates.add(() -> {
                if (run != null && run.acceptsConversation(saved)) {
                    run = saved;
                    if (StudioConversationDesk.active(this)) voice.say(this, ref, spoken, false, true);
                    revision++;
                }
            });
            return proposal == null ? "答复已显示，请继续研究。" : "答复已显示。变更仅为建议，等玩家确认后才生效。";
        } catch (IOException | RuntimeException invalid) {
            return "未发送。请核对本篇待答消息编号、玩家原话、隐私和变更字段，不要重复已答消息。";
        }
    }

    private void decideMessage(String action) throws IOException {
        if (!StudioConversationDesk.editable(this)) throw new IllegalStateException();
        var view = conversation.current(this);
        var source = run;
        var item = (action.equals("desk_recall") ? source.queuedMessage() : source.proposal()).orElseThrow();
        var kind = switch (action) {
            case "desk_change" -> ResearchRun.MessageKind.ACCEPT;
            case "desk_decline" -> ResearchRun.MessageKind.DISMISS;
            default -> ResearchRun.MessageKind.WITHDRAW;
        };
        Runnable decide = () -> {
            try {
                if (paper == null || !source.id().equals(paper.id()) || !StudioConversationDesk.editable(this))
                    throw new IllegalStateException();
                String text = switch (kind) {
                    case ACCEPT -> ResearchRun.changeText(item);
                    case DISMISS -> "保留原研究要求";
                    default -> "已撤回排队消息";
                };
                var decision = new ResearchRun.Instruction(UUID.randomUUID().toString(), text, kind, item.id(), null);
                var documents = kind == ResearchRun.MessageKind.WITHDRAW
                        ? StudioInstructionMaterials.recalled(paper.directory(), item.text()) : java.util.List.<com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument>of();
                if (automating()) run = pilot.post(source.id(), decision);
                else checkpoint(notebook.run(source.id()).orElseThrow().post(decision));
                if (kind == ResearchRun.MessageKind.WITHDRAW) {
                    var input = view.composer.input;
                    for (var document : documents) view.composer.attachments.add(document);
                    input.replace(StudioInstructionMaterials.withoutMarker(item.text())
                            + (input.text().isBlank() ? "" : "\n\n" + input.text()));
                    conversation.focused = true;
                }
                view.notice = kind == ResearchRun.MessageKind.ACCEPT ? "研究要求已更新，按新条件复查。" : text;
            } catch (IOException | RuntimeException changed) {
                view.notice = "研究状态已变化，请重新核对消息。";
            }
        };
        if (kind == ResearchRun.MessageKind.ACCEPT) {
            var change = item.proposal();
            approval.review("确认研究要求变更", "本篇将按新条件复查，旧要求下的在途结果需重新核对",
                    "原话\n" + change.quote() + "\n\n原条件\n" + change.before() + "\n\n新条件\n"
                    + change.after() + "\n\n适用范围\n" + change.scope(), true, ignored -> decide.run());
        } else decide.run();
    }

    private void sendInstruction(boolean queueNext) {
        if (!queueNext) voice.stop();
        if (!StudioConversationDesk.editable(this)) return;
        var view = conversation.current(this);
        var files = view.composer.attachments;
        if (!view.composer.hasContent() || files.busy() || files.open()) return;
        boolean answering = false;
        UUID published = null;
        var at = java.time.Instant.now();
        try {
            String text = view.composer.text();
            var documents = files.documents();
            var group = UUID.randomUUID();
            if (!documents.isEmpty()) text = StudioInstructionMaterials.withAttachments(text, group, documents.size());
            com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial.check(text, false);
            if (!documents.isEmpty()) {
                // The live coordinator can request the snapshots as soon as it sees the instruction.
                InstructionFiles.save(paper.directory(), group, documents);
                published = group;
            }
            if (automating()) {
                if (run.awaitingReferenceChoice()) throw new IllegalStateException();
                run = pilot.post(paper.id(), ResearchRun.Instruction.chat(text, queueNext));
            } else {
                // The previous turn may have committed between drawing this frame and pressing Enter.
                var latest = notebook.run(paper.id()).orElseThrow(IOException::new);
                answering = latest.equals(run) && ResearchPilot.awaitingChoice(latest) && progress.isEmpty();
                if (latest.awaitingReferenceChoice() || run.awaitingReferenceChoice()) {
                    // Custom instructions steer a retry. Only an explicit choice can skip verification.
                    if (!answering) throw new IllegalStateException();
                    latest = latest.retryReferences();
                }
                checkpoint(latest.post(ResearchRun.Instruction.chat(text, queueNext)));
            }
        } catch (IOException | RuntimeException unavailable) {
            view.notice = "未发送，草稿已保留。请检查私人信息及本篇状态。";
            if (published != null) {
                String marker = "【研究附件组 " + published + " ·";
                try {
                    // Never remove files if the checkpoint landed before a delivery error.
                    if (notebook.run(paper.id()).orElseThrow().instructions().stream()
                            .noneMatch(entry -> entry.text().contains(marker))) {
                        InstructionFiles.discard(paper.directory(), published);
                    } else view.notice = "本篇已记录插话，送达状态待确认。请勿重复发送。";
                } catch (IOException | RuntimeException uncertain) {
                    view.notice = "请先核对本篇记录。草稿和附件已保留。";
                }
            }
            return;
        }
        String instructionId = run.instructions().getLast().id();
        view.composer.clear();
        view.feed.latest();
        view.selected = -1;
        view.notice = "";
        try {
            StudioDeskTimes.record(profile, collection, paper.id(), instructionId, at);
            deskTimes = StudioDeskTimes.read(profile, collection, paper.id());
        } catch (IOException unavailable) {
            view.notice = "插话已保存，时间记录写入失败。";
        }
        // Re-enter through the normal account, scope, version and budget checks.
        if (answering) continueAfterAnswer();
    }

    private void recordInstruction(String text) throws IOException {
        if (screen != Screen.DESK || paper == null || kind != Notebook.Kind.NOTES || run == null
                || edition != paper.versions().size() || edition != notebook.store().open(paper.id()).versions().size()) {
            throw new IllegalStateException();
        }
        checkpoint(run.post(ResearchRun.Instruction.chat(text, false)));
        message = "插话已记在本篇研究记录里，不会自动发送。";
    }

    record ModelChoice(String slug, String effort) {}

    @FunctionalInterface interface Edit { void accept(String value) throws IOException; }

    StudioConsent.Dialog review(String heading, boolean rebind) {
        return (title, payload, accept) -> {
            Prompt display = editor == null ? approval : editor;
            display.review(heading, title, payload, rebind, checkedInput(accept));
        };
    }

    void editFields(String title, String template, Edit edit) {
        var view = new StudioFormLanguage(language, template);
        edit(title, view.display(), input -> edit.accept(view.canonical(input)));
    }

    void edit(String title, String initial, Edit edit) {
        editor.request(title, initial, checkedInput(edit));
    }

    void editDirectory(String title, String initial, boolean copy, Edit edit) {
        editPath(title, initial, copy ? StudioPathPicker.Kind.COPY_DIRECTORY : StudioPathPicker.Kind.DIRECTORY, edit);
    }

    void editPath(String title, String initial, StudioPathPicker.Kind kind, Edit edit) {
        if (kind == StudioPathPicker.Kind.SOURCE_PDF || kind == StudioPathPicker.Kind.SUBMISSION_ATTACHMENTS) {
            var view = new StudioFormLanguage(language, initial);
            pickPath(title, view.display(), kind, checkedInput(input -> edit.accept(view.canonical(input))));
        } else pickPath(title, initial, kind, checkedInput(edit));
    }

    // The project includes all editions. A new edition may arrive while choosing a ZIP.
    void chooseProject(Edit edit) {
        pickPath("导出论文工程", "", StudioPathPicker.Kind.PROJECT_ZIP, checkedInput(edit, true));
    }

    private void pickPath(String title, String initial, StudioPathPicker.Kind kind, Consumer<String> answer) {
        if (formOpen() || pathVisit != null || pdfImportVisit != null) return;
        if (editor != approval) {
            editor.request(title, initial, answer);
        } else if (kind.embedded()) {
            editor.request(title, initial, answer);
            form.pathPicker(kind, picked -> StudioPathPicker.open(this, kind, picked));
        } else {
            StudioPathPicker.choose(this, kind, answer);
        }
    }

    void editKnowledge(Edit edit) {
        knowledge.filters.open(papers, picker, checkedInput(edit));
    }

    private Consumer<String> checkedInput(Edit edit) {
        return checkedInput(edit, false);
    }

    private Consumer<String> checkedInput(Edit edit, boolean wholeProject) {
        var origin = screen;
        var book = paper;
        var originalNotebook = notebook;
        int originalEdition = edition;
        return value -> {
            try {
                boolean matches = wholeProject
                        ? book != null && paper != null && book.id().equals(paper.id()) && book.directory().equals(paper.directory())
                        : paper == book && edition == originalEdition;
                if (origin != screen || notebook != originalNotebook || !matches) {
                    throw new IllegalStateException();
                }
                edit.accept(value);
            } catch (IOException | RuntimeException error) {
                message = "本次输入未能处理，请核对格式、重复项和本地文件。";
            }
            revision++;
        };
    }

    private enum SwitchPhase { CHECKING, CANCELLED, COMMITTING }
    private SwitchPhase switchPhase;

    boolean switchingCollection() { return switchPhase != null; }
    boolean committingCollection() { return switchPhase == SwitchPhase.COMMITTING; }

    private boolean canSwitch(Path path) {
        if (screen != Screen.SETTINGS || !path.isAbsolute()) throw new IllegalArgumentException();
        if (!quit && !researchInProgress()) return true;
        message = "请先暂停正在研究的论文，等请求结束后再切换论文集合。";
        return false;
    }

    /** Synchronous entry for headless callers. Desktop actions use beginCollectionSwitch. */
    void switchCollection(Path path, boolean verifiedCopy) throws IOException {
        if (!canSwitch(path)) return;
        applyCollection(StudioCollectionSwitch.prepare(home, profile, notebook, path, null).commit(verifiedCopy));
    }

    void beginCollectionSwitch(Path path, CollectionMigration.Verified copy) {
        if (!canSwitch(path)) return;
        var source = notebook;
        switchPhase = SwitchPhase.CHECKING;
        async(copy == null ? "正在核对论文目录和书架…" : "切换前重新核对原库和副本…", () -> {
            StudioCollectionSwitch.Prepared prepared;
            try {
                prepared = StudioCollectionSwitch.prepare(home, profile, source, path, copy);
            } catch (IOException | RuntimeException failed) {
                return () -> abortSwitch("未能核对论文库。请检查盘符、路径或两边文件的变化，当前目录未切换。");
            }
            // The player may have cancelled after the worker queued its result but before this tick.
            return () -> {
                if (switchPhase != SwitchPhase.CHECKING || quit || screen != Screen.SETTINGS
                        || notebook != source || researchInProgress()) {
                    abortSwitch("当前状态已变化，未切换论文集合。");
                    return;
                }
                switchPhase = SwitchPhase.COMMITTING;
                // The idle scheduler may still need to join its threads. Do not wait for them in tick().
                var previousPilot = pilot;
                pilot = null;
                async("正在保存论文目录并刷新本机档案…", () -> {
                    try {
                        if (previousPilot != null) previousPilot.close();
                        var result = prepared.commit(copy != null);
                        return () -> applyCollection(result);
                    } catch (IOException | RuntimeException failed) {
                        return () -> abortSwitch("未能确认切换结果。请在设置中核对论文目录，两个库均已保留。");
                    }
                });
            };
        });
    }

    private void abortSwitch(String reason) {
        message = switchPhase == SwitchPhase.CANCELLED ? "已取消切换，当前论文目录未改变。" : reason;
        switchPhase = null;
    }

    private void applyCollection(StudioCollectionSwitch.Result result) {
        switchPhase = null;
        leaveReading();
        zenodoSettingsVisit = null;
        collection = result.notebook().collection();
        clearTranscript();
        helperNote = "";
        if (pilot != null) pilot.close();
        pilot = null;
        picker.clear();
        form.clear();
        approval.clear();
        handoff.clear();
        automationStatus.clear();
        cancelWatch();
        notebook = result.notebook();
        queue.attach(result.queue());
        resumeIndex();
        paper = null;
        activePaperMode = null;
        formalArticle = false;
        articleArchive = false;
        legacyText = false;
        run = null;
        pdf = null;
        kind = null;
        pages = page = edition = 0;
        applyTopics(result.pool(), topicFilter, true);
        applyShelf(result.shelf());
        career = result.career();
        career.observe(notebook);
        affection = career.affection();
        message = result.message();
    }

    private void renameOnShelf() {
        if (paper == null || (screen != Screen.DESK && screen != Screen.READER && screen != Screen.PAPER_TOOLS)) throw new IllegalStateException();
        var book = paper;
        String before = displayTitle(book);
        edit("修改书架名称  ·  仅改变显示名称，原文件和论文正文不变。最多 256 字。", before, value -> {
            try {
                StudioPaperNames.rename(notebook.store(), book, before, value);
                loadDisplayTitle(book);
                message = "已保存书架名称，所有版本共用此名称。";
            } catch (IOException invalid) {
                loadDisplayTitle(book);
                String reason = invalid.getMessage();
                message = reason != null && (reason.startsWith("书架名称") || reason.startsWith("请填写可见")
                        || reason.startsWith("旧项目历史副本")) ? reason : "未能改名，请检查本篇的本地存档。";
            }
        });
    }

    private void openPaperFolder() throws IOException {
        var directory = notebook.store().open(paper.id()).directory();
        if (!directory.equals(paper.directory()) || !Files.isDirectory(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("本篇目录已更改，请从书架重新打开。");
        }
        try {
            fileManager.open(directory);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            // Only a local dialog may show a path. Never copy it automatically or echo the desktop error.
            edit("未能打开文件管理器  ·  Ctrl+A 全选，再按 Ctrl+C 复制论文目录",
                    directory.toString(), ignored -> message = "可在本机文件管理器的地址栏粘贴论文目录。");
        }
    }

    private void external(String id) throws IOException {
        if (accounts.saving() && !id.equals("exit_game") && !id.equals("cancel")) {
            message = "正在保存账号设置，请稍候。";
            return;
        }
        if (id.equals("exit_game")) {
            exitRequest.run();
            return;
        }
        if (calendarOpen() && id.startsWith("calendar_")) {
            calendar.press(this, id);
            return;
        }
        if (id.startsWith("rule_")) {
            if (!nativeMode) throw new IllegalStateException();
            StudioRuleLibrary.handle(this, home, id);
            return;
        }
        if (id.equals(StudioProofCorrection.BUTTON) || id.equals(StudioProofCorrection.TRIAL)) {
            StudioProofCorrection.open(this, home, id.equals(StudioProofCorrection.TRIAL));
            return;
        }
        if (id.startsWith("edit_")) {
            editAssistant(id.substring(5));
            return;
        }
        if (id.startsWith("transfer_")) {
            handoff.press(this, id);
            return;
        }
        if (id.equals("account_test_stop")) {
            accounts.test.stop();
            external("cancel");
            return;
        }
        if (id.equals("account_limits")) {
            reportFromHere(usageReport());
            reportTitle = "用量详情";
            message = "这里随账号状态更新。查看详情不会额外发送请求。";
            return;
        }
        if (id.startsWith("account_")) {
            accounts.press(this, id);
            return;
        }
        switch (id) {
            case "keymap" -> {
                var original = StudioKeymap.load(profile);
                editFields("快捷键  ·  F1 至 F12 或 Alt+1 至 9  ·  整框填「恢复默认」可重置", original.template(), form -> {
                    try {
                        keymap = original.save(profile, form);
                        message = "快捷键已保存。当前思维池按键为「" + keymap.keys("pool") + "」。";
                    } catch (IOException invalid) {
                        message = invalid.getMessage();
                    }
                });
            }
            case "cancel" -> {
                if (committingCollection()) return;
                if (importingWorkspace()) {
                    if (!cancellingImport) {
                        cancellingImport = true;
                        progress = "正在取消旧稿迁入…";
                        Thread.startVirtualThread(worker::interrupt);
                    }
                    return;
                }
                if (switchingCollection()) {
                    if (switchPhase == SwitchPhase.CHECKING) {
                        switchPhase = SwitchPhase.CANCELLED;
                        progress = "正在取消切换…";
                        // Interrupting native I/O may itself block. Capture only this preview's worker.
                        Thread.startVirtualThread(worker::interrupt);
                    }
                    return;
                }
                if (openingReading) {
                    leaveReading();
                    message = "已取消本机伴读预览。";
                    return;
                }
                if (reading != null) reading.cancel();
                if (worker == null) {
                    if (chat.busy()) chat.stop();
                    return;
                }
                // A late browser handoff must not replace the player's clipboard while login unwinds.
                if (accounts.login.active()) accounts.login.retireLink();
                ResearchAgent agent = running;
                if (agent == null) worker.interrupt();
                else Thread.startVirtualThread(() -> {
                    try { agent.cancel(); }
                    catch (IOException error) { agent.close(); }
                });
                progress = "正在取消…";
            }
            case "review_draft" -> {
                if (!canAdopt()) throw new IllegalStateException();
                StudioProposal proposal = reviewDraft.get();
                edit("核对英文草稿  ·  首行标题，其余为正文  ·  确认后保存为本篇新版本", proposal.template(), form -> {
                    if (!canAdopt() || reviewDraft.get() != proposal) {
                        message = "回信或当前稿件已变化，请重新核对。";
                        return;
                    }
                    Paper saved;
                    try {
                        StudioArticle.checkQuick(notebook, paper, edition);
                        saved = proposal.save(notebook, form);
                    } catch (IOException failed) {
                        message = "未确认保存成功，请核对英文标题、正文、最新稿件和研究记录。";
                        return;
                    }
                    reviewDraft = () -> null;
                    try {
                        refresh();
                        open(saved, 0, 0);
                        message = "已将核对后的英文草稿保存为新版本。研究阶段未变，证明和引用仍需验证。";
                    } catch (IOException failed) {
                        message = "新稿已保存，请从书架重新打开本篇。";
                    }
                });
            }
            case "auto_start" -> authorizeResearch();
            case "opening_draft", "journal_draft" -> inspect(id);
            case "signed_copy" -> StudioSignature.request(this, profile);
            case "network_system", "network_direct", "network_manual", "network_test" -> connections.press(this, id);
            case "zenodo_settings" -> StudioZenodo.settings(this, profile);
            case "zenodo_credentials" -> StudioPreprintEntry.credentials(this);
            case "help_submit" -> StudioSubmissionDesk.open(this);
            case "submit_ask", "submit_browser", "submit_receipt", "submit_check", "submit_review",
                    "submit_reload", "submit_path", "submit_note", "submit_copy", "submit_original" -> submission.press(id);
            case "preprint_open" -> StudioPreprintEntry.open(this);
            case "preprint_talk" -> StudioPreprintDesk.open(this);
            case "preprint_ask", "preprint_report", "preprint_draft", "preprint_path", "preprint_export" -> preprint.press(id);
            case "preprint_edit" -> StudioPreprintEntry.edit(this);
            case "zenodo_publish" -> StudioPreprintEntry.publish(this);
            case "target_rate", "manual_review", "reconcile", "record_submission", "prepare_submission", "pin_lean" -> StudioDecisions.handle(this, profile, id);
            case "shelf_knowledge" -> StudioKnowledge.open(this);
            case "knowledge_source" -> knowledge.choose(this);
            case "knowledge_links" -> knowledge.links(this);
            case "knowledge_compare" -> knowledge.compare(this);
            case "knowledge_left_prev", "knowledge_left_next", "knowledge_right_prev", "knowledge_right_next" ->
                    knowledge.comparison().turn(id);
            case "budget_settings" -> {
                String scope = paper == null ? null : paper.id();
                editFields("研究预算  ·  自动研究与中文伴读共用", budget.template(scope), form -> {
                    budget.save(scope, form);
                    message = "研究预算已保存，旧记录和已用量保留。";
                });
            }
            case "budget_history" -> {
                reportFromHere(ReportText.display(language, () -> budget.report(paper == null ? null : paper.id())));
                reportTitle = "用量记录";
            }
            case "schedule" -> {
                StudioSchedule shown = schedule;
                editFields("研究调度  ·  并行与轮次", shown.template(), value -> {
                    try {
                        schedule = shown.save(profile, value);
                        if (pilot != null) pilot.capacity(schedule.parallel());
                        message = StudioResources.limits(schedule);
                    } catch (IOException invalid) {
                        message = "未更新。并行论文和每步轮次可填「不限」或正整数，请核对本机设置。";
                    }
                });
            }
            case "room_options" -> changeRoomOptions();
            case "voice_options" -> voice.edit(this);
            case "calendar_edit" -> StudioCalendarPage.open(this, true);
            case "excerpt" -> prepareExcerpt();
            case "project_zip" -> StudioProjectExport.request(this, home, profile);
            case "export_zip" -> StudioExport.request(this, canvas.find(id));
            case "rebuild_zip" -> StudioExport.rebuild(this, home);
            case "verify_zip" -> StudioExport.verify(this, home);
            case "tools_scan" -> inspect(id);
            case "topic_filter" -> editFields("筛选题卡  ·  每行一项，清空恢复全部", topicFilter.template(), value -> {
                try {
                    filterTopics(value);
                } catch (IllegalArgumentException invalid) {
                    message = "未修改筛选。请核对字段名与可选值，每行填写一项。";
                }
            });
            case "add" -> edit("手动指定选题  ·  首行题名，换行写下研究问题", "", value -> {
                String[] parts = value.strip().split("\\R", 2);
                add(parts[0], parts.length > 1 ? parts[1] : parts[0]);
            });
            case "edit", "compile_article" -> articles.request(this, formalArticle || id.equals("compile_article"), canvas.find(id),
                    saved -> {
                        refresh();
                        open(saved, 0, 0);
                    });
            case "legacy_source" -> {
                if (!legacyText || kind != Notebook.Kind.IMPORTED || edition != 1 || screen != Screen.DESK)
                    throw new IllegalStateException();
                var text = notebook.legacySource(paper.id()).orElseThrow(IOException::new);
                edit("旧项目主稿  ·  只读查看或复制。本框的修改不会保存，不运行源码，不发送给模型。",
                        text, ignored -> message = "原稿未变动。");
            }
            case "legacy_topic" -> {
                if (kind != Notebook.Kind.IMPORTED || screen != Screen.DESK) throw new IllegalStateException();
                edit("另写一个后续问题  ·  首行题名，换行写问题。只用你填写的文字创建新选题，旧稿与回执留在原处。",
                        "", value -> {
                            String[] parts = value.split("\\R", 2);
                            if (parts.length != 2) throw new IllegalArgumentException();
                            notebook.topics().add(parts[0].strip(), parts[1].strip());
                            topicFilter = StudioTopicFilter.ALL;
                            cards = List.of();
                            selected = 0;
                            trash = false;
                            navigate(Screen.POOL);
                            message = "已将后续问题加入思维池。原来的导入稿仍在书架上。";
                        });
            }
            case "import" -> StudioPdfImport.choose(this, this::applyShelf, imported -> open(imported, 0, 0));
            case "import_legacy" -> {
                if (researchInProgress() || pdfImportVisit != null || pathVisit != null) {
                    message = "请先完成当前任务，再导入旧稿。";
                    return;
                }
                StudioLegacy.request(this, this::refresh);
            }
            case "paper_rename" -> renameOnShelf();
            case "folder" -> openPaperFolder();
            case "usage" -> Desktop.getDesktop().browse(URI.create("https://chatgpt.com/settings/usage"));
            case "zotero_search" -> {
                if (!zoteroControls()) throw new IllegalStateException();
                StudioZotero.open(this, home, profile);
            }
            case "proof_settings" -> {
                if (researchInProgress()) throw new IllegalStateException();
                StudioProofSettings.open(this, profile);
            }
            case "copy_collection" -> StudioTransfer.request(this, home, profile);
            case "collection" -> editDirectory("切换论文目录 · 选择现有论文库。仅切换，不搬移文件。\n" + StudioTransfer.SWITCH_NOTE,
                    collection.toString(), false, value -> beginCollectionSwitch(Path.of(value.strip()), null));
            case "identity" -> {
                var identity = new com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook(profile);
                var fields = new StudioIdentityFields(identity);
                form.identity(fields, () -> {
                    inviteIdentity = fields.aliases().isEmpty();
                    zenodoSettingsVisit = null;
                    message = "本机身份卡已更新，论文署名不变。";
                }, (image, result) -> {
                    if (!nativeMode || DesktopPaths.automated(profile)) {
                        result.accept("请在游戏窗口中导出身份卡图片。");
                    } else StudioIdentityExport.choose(image, note -> accountUpdate(() -> result.accept(note)), language);
                });
                if (screen == Screen.PROLOGUE && inviteIdentity) form.focusNickname();
            }
            case "lean" -> edit("新论文的 Lean 版本  ·  stable 跟随最新正式版，也可填写具体版本",
                    lean.version(), value -> {
                        var choice = LeanToolchains.choose(value);
                        Preference.LEAN.save(profile, choice.version());
                        lean = choice;
                        message = "已保存新论文使用的版本偏好，现有论文的锁定版本保持不变。";
                    });
            case "models" -> accounts.press(this, id);
            case "watch_settings" -> watch.settings(this);
            case "watch_check" -> watch.check(this);
            case "watch_history" -> watch.history(this);
            case "step_models", "paper_models" -> models.request(this, id.equals("paper_models"));
            case "verify_codex" -> {
                if (!codex.installed()) {
                    message = "未安装 Codex。请按 README.txt 检查发行目录，源码版运行 tools/install_codex.py。";
                    return;
                }
                async("正在核对 Codex 文件与只读配置", () -> {
                    var check = CodexAppServer.probeRealtime(codex.verified(),
                            profile.resolve("probes").resolve(UUID.randomUUID().toString()), network);
                    return () -> {
                        message = check.display();
                        codexCheck = new CodexCheck(message, check);
                    };
                });
            }
            case "next_message" -> {
                if (!canQueueConversation()) return;
                if (publicationTurn != null) publicationTurn.editQueue();
                else {
                    var next = discussionFollowUp;
                    edit("下一轮消息  ·  清空后确认可撤回", queuedDiscussion, value -> queueDiscussion(next, value));
                }
            }
            case "steer" -> {
                if (publicationTurn != null) {
                    publicationTurn.edit();
                    return;
                }
                ResearchAgent agent = running;
                var next = discussionFollowUp;
                edit("发送给当前 Codex 研究会话  ·  使用 ChatGPT 方案", steerDraft, value -> {
                    if (!StudioDialogue.safe(value)) {
                        message = "未发送，请移除私人信息和凭据。";
                        return;
                    }
                    if (agent == running && agent != null && agent.running()) steer(agent, value);
                    else queueDiscussion(next, value);
                });
                form.conversation(checkedInput(value -> queueDiscussion(next,
                        queuedDiscussion.isBlank() ? value : queuedDiscussion + "\n\n" + value)));
            }
            case "codex", "discuss" -> previewDiscussion(id.equals("codex"), "");
            case "draw_custom" -> editCustomDraw(drawPool, "");
            default -> {
                if (!id.startsWith("draw_")) throw new IllegalArgumentException();
                int n = Integer.parseInt(id.substring(5));
                var pool = drawPool;
                edit(pool.label + "池  ·  可补充选题要求，提交后开始联网抽卡",
                        pool == StudioDrawPool.MIXED ? "数学综合" : pool.label,
                        focus -> confirmDraw(n, pool.focus(focus)));
            }
        }
    }

    void openQuestionPaper(String paperId, boolean publication) throws IOException {
        if (worker != null || accounts.saving() || switchingCollection()) return;
        if (paper == null || !paper.id().equals(paperId) || screen != Screen.DESK) openQueued(paperId);
        if (worker == null && publication) navigate(Screen.RESEARCH);
    }

    void previewDiscussion(boolean embedded, String extra) throws IOException {
        if (accounts.saving()) return;
        if (!currentDiscussion()) return;
        var mode = activePaperMode;
        java.util.function.BooleanSupplier sameRoute = () -> {
            try {
                return mode != null && activePaperMode == mode && paperMode(paper.id()) == mode;
            } catch (IOException unavailable) {
                return false;
            }
        };
        if (!sameRoute.getAsBoolean()) {
            message = "无法核对本篇固定通道，请重开论文。";
            return;
        }
        if (mode == StudioExecution.Mode.CODEX && !codex.installed()) {
            navigate(Screen.SETTINGS);
            message = "本篇固定使用 Codex。请按 README.txt 检查发行目录，源码版用 tools/install_codex.py。装好后点「检查 Codex」。";
            return;
        }
        if (embedded && unresolved()) return;
        var snapshot = notebook.draft(paper.id());
        if (!snapshot.equals(notebook.draft(paper.id(), edition))) {
            message = "预览期间稿件已变化，请重开论文并重新核对。";
            return;
        }
        String draft = snapshot.map(d -> d.title() + "\n" + d.body()).orElse("");
        String notes = String.join("\n", run.instructions().stream().filter(ResearchRun.Instruction::requirement)
                .map(ResearchRun.Instruction::text).toList());
        var rulesAtPreview = AdviceRules.read(notebook.rules(), run.step());
        String channel = StudioDesk.manualPreview(language, mode, embedded, run.step());
        // Check before accepting the edit so a stale preview cannot bind the paper to this account.
        StudioConsent.Dialog preview = (title, initial, accept) -> edit(title, initial, value -> {
            if (!currentDiscussion()) return;
            if (!rulesAtPreview.ready() || !rulesAtPreview.equals(AdviceRules.read(notebook.rules(), run.step()))) {
                message = "本步规范未就绪或已变化，未发送。请核对「本步规范」后重新预览。";
                return;
            }
            var send = checkedInput(accept);
            approval.usage(() -> send.accept(value));
        });
        consent.request(this, preview, paper.id(), channel + " · " + rulesAtPreview.label()
                        + "\n发送框内内容和本步所选规范至 ChatGPT。确认前可删改。",
                paper.title() + "\n" + question + "\n" + (run.step() == 3 ? "优化目标 " + StudioGoal.target(profile, paper.id())
                        + "%，只作参考，主线充分时停下。\n" : "") + notes + "\n" + draft + selectedExcerpt() + extra, value -> {
                    if (!currentDiscussion()) return;
                    if (!sameRoute.getAsBoolean()) {
                        message = "无法核对预览时的论文通道，未发送。请重开论文。";
                        return;
                    }
                    if (run.step() != rulesAtPreview.step()
                            || !notebook.rules().selectionRevision().equals(rulesAtPreview.revision())) {
                        message = "研究规范选择已变化，请重新核对后发送。";
                        return;
                    }
                    if (!snapshot.equals(notebook.draft(paper.id()))) {
                        message = "稿件已被替换，未发送。请重开论文并重新核对。";
                        return;
                    }
                    helperNote = "";
                    discuss(value, embedded, rulesAtPreview.digest());
                });
    }

    // Keep only local version identifiers in the dialog, never filenames or private excerpts.
    record AdviceRules(int step, String revision, String digest, boolean privateSource) {
        static AdviceRules read(RuleLoader rules, int step) {
            try {
                String revision = rules.selectionRevision();
                var snapshot = rules.snapshot(step, RuleLoader.Role.COORDINATOR);
                return new AdviceRules(step, revision, snapshot.digest(), snapshot.privateSource());
            } catch (IOException | SecurityException unavailable) {
                return new AdviceRules(step, "", "", false);
            }
        }

        boolean ready() { return !digest.isEmpty(); }

        String label() {
            if (!ready()) return "本步规范未就绪，无法发送";
            return (privateSource ? "私人规范 · 仅已核准摘录" : "内置公共规范") + " · 版本 " + digest.substring(0, 12);
        }
    }

    private boolean unresolved() throws IOException {
        UUID owner = advisor.selectedAccount().orElseThrow();
        String paperId = paper.id();
        var previous = ledger.pending(owner, paperId);
        if (previous.isEmpty()) return false;
        edit("上轮可能已送达  ·  核对后填写「已核对」解除阻塞，本次不会重发",
                "请求编号 " + previous.get() + "\n请核对此请求的完成情况，避免重复发送。", value -> {
                    if (value.strip().equals("已核对") && advisor.selectedAccount().filter(owner::equals).isPresent()) {
                        ledger.resolve(owner, paperId, previous.get());
                        message = "已解除阻塞。如需新讨论，请再次检查并确认发送范围。";
                    } else message = "已保留待核对状态，没有重新发送。";
                });
        return true;
    }

    void reportFromHere(String result) {
        bookmark = null;
        leaveReading();
        calendar = null;
        zenodoSettingsVisit = null;
        reportOrigin = screen;
        activeHelper = null;
        reportTitle = "本机检查";
        report = result;
        reportPage = 0;
        screen = Screen.REPORT;
        message = "这是本机报告。尚需核对内容和依据。";
    }

    // Check the disk at both the preview and confirmation boundaries. Another game window may have saved.
    boolean currentDiscussion() throws IOException {
        if (screen == Screen.DESK && kind == Notebook.Kind.NOTES && paper != null && run != null
                && run.status() == ResearchRun.Status.READY && edition == paper.versions().size()
                && paper.equals(notebook.store().open(paper.id()))
                && notebook.run(paper.id()).filter(run::equals).isPresent()) return true;
        message = "稿件或研究记录已变化，未发送。请重开论文并重新核对。";
        return false;
    }

    private String selectedExcerpt() {
        if (helperNote.isEmpty() || !paper.id().equals(notePaper) || noteEdition != edition) return "";
        return "\n\n【本轮手选的本机资料，仅作参考】\n" + helperNote;
    }

    private void prepareExcerpt() {
        if (!hasHelper()) throw new IllegalStateException();
        var source = notebook;
        var selected = paper;
        var key = activeHelper;
        int version = edition;
        async("正在核对可摘录的本机资料…", () -> {
            String candidate;
            try {
                candidate = StudioAssistantActions.excerpt(key, source, selected.id(), version, home, profile);
            } catch (IOException rejected) {
                return () -> message = "无法摘录。请核对当前版本、敏感字段和授权范围。";
            }
            return () -> {
                if (!hasHelper() || source != notebook || selected != paper || version != edition
                        || !key.equals(activeHelper)) return;
                if (candidate.isBlank()) {
                    message = "本版还没有适合分享的摘录。";
                    return;
                }
                edit("替换下一次本篇讨论的摘录  ·  请先去除隐私。此处仅暂存，发送前另行确认", candidate, text -> {
                    String checked = StudioAssistantActions.checkedExcerpt(text);
                    helperNote = checked.isBlank() ? "" : StudioAssistantActions.title(key) + "\n" + checked;
                    notePaper = selected.id();
                    noteEdition = version;
                    message = helperNote.isEmpty() ? "已清除摘录。" : "已暂存。回研究桌讨论时可再次删改。";
                });
            };
        });
    }

    private void editAssistant(String key) {
        var source = notebook;
        var selectedBook = paper;
        int version = edition;
        boolean previous = StudioAssistantActions.PREVIOUS_REVIEW.equals(key);
        Supplier<Boolean> visible = () -> screen == Screen.ASSISTANTS && source == notebook
                && selectedBook == paper && version == edition;
        String label = switch (key) {
            case "auditdesk" -> language.texts().get("assistants.reviewForm");
            case StudioAssistantActions.PREVIOUS_REVIEW -> language.texts().format("assistants.previousReviewForm",
                    "current", version, "previous", version - 1);
            case "crosspaper" -> language.texts().get("assistants.searchForm");
            case "preprints" -> language.texts().get("assistants.preprintForm");
            default -> language.texts().format("assistants.localForm", "version", version);
        };
        async("正在读取本机记录…", () -> {
            String form;
            try {
                form = StudioAssistantActions.template(key, source, selectedBook.id(), version, home, profile);
            } catch (IOException | RuntimeException failure) {
                if (!previous) throw failure;
                return previousReviewFailure(visible, failure);
            }
            return () -> {
                if (!visible.get()) return;
                Edit save = input -> {
                    if (!visible.get()) throw new IllegalStateException();
                    async("正在处理本机表单…", () -> {
                        String result;
                        try {
                            result = StudioAssistantActions.save(key, source, selectedBook.id(), version, home, profile, input);
                        } catch (IOException | RuntimeException failure) {
                            if (!previous) throw failure;
                            return previousReviewFailure(visible, failure);
                        }
                        return () -> {
                            if (visible.get()) {
                                reportFromHere(result);
                                if (previous) reportTitle = "前版重评";
                                else activeHelper = key;
                            }
                            else message = "已处理原稿件的本机表单，请回到对应版本查看结果。";
                        };
                    });
                };
                if ("sources".equals(key)) editPath(label, form, StudioPathPicker.Kind.SOURCE_PDF, save);
                else if (java.util.Set.of("texdesk", "leandesk", "letters").contains(key)) edit(label, form, save);
                else editFields(label, form, save);
            };
        });
    }

    private Runnable previousReviewFailure(Supplier<Boolean> visible, Exception failure) {
        String reason = failure instanceof com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk.Unavailable
                ? failure.getMessage() : "前版重评未核。请核对本机两版稿件、审稿记录和现行评分规范。";
        return () -> {
            if (!visible.get()) return;
            reportFromHere(reason);
            reportTitle = "前版重评";
        };
    }

    private void inspect(String id) throws IOException {
        Screen origin = screen;
        var journal = run;
        var source = notebook;
        var preference = lean;
        var selectedBook = paper;
        var shelfStore = notebook.store();
        var shelfRoot = collection;
        int version = edition;
        async("正在检查本机资料…", () -> {
            String result = ReportText.display(language, () -> switch (id) {
                case "preflight" -> StudioChecks.preflight(shelfStore.readVersion(selectedBook.id(), version));
                case "citations" -> StudioChecks.citations(shelfStore.readVersion(selectedBook.id(), version));
                case "check_library" -> StudioChecks.library(shelfRoot);
                case "tools_scan" -> StudioChecks.tools(shelfRoot);
                case "excerpt_index" -> StudioAssistantUsage.report(source, selectedBook.id(), version, home, profile);
                case "opening_draft" -> StudioOpeningDraft.report(source, journal);
                case "journal_draft" -> StudioJournalDraft.report(source, journal);
                case "timeline" -> {
                    String history = StudioTimeline.report(journal, source, profile) + "\n\n" + StudioStepChecklist.report(journal);
                    String search;
                    try {
                        search = StudioSearchHistory.report(source, journal);
                    } catch (IOException unavailable) {
                        search = language.texts().get("ui.research.searchUnavailable");
                    }
                    yield history + "\n\n" + search;
                }
                case "step_rules" -> StudioRules.report(home, profile, journal);
                case "proof_status" -> StudioLean.report(source, selectedBook.id(), preference, profile, home);
                case "submissions" -> StudioSubmissions.report(profile, selectedBook.id());
                default -> StudioAssistantActions.report(id.substring("helper_".length()), source, selectedBook.id(), version, home, profile);
            });
            return () -> {
                if (paper != selectedBook || edition != version || screen != origin || notebook != source || run != journal) {
                    message = "已离开本版工具页，未在其他稿件上显示报告。";
                    return;
                }
                reportFromHere(result);
                if (id.equals("timeline")) reportTitle = "研究历程";
                if (id.equals("opening_draft")) reportTitle = StudioOpeningDraft.TITLE;
                if (id.equals("journal_draft")) reportTitle = StudioJournalDraft.TITLE;
                if (id.equals("excerpt_index")) reportTitle = "摘录索引";
                if (id.startsWith("helper_")) {
                    activeHelper = id.substring(7);
                    reportTitle = StudioAssistantActions.title(activeHelper);
                }
            };
        });
    }

    private void authorizeResearch() throws IOException {
        if (screen != Screen.RESEARCH && screen != Screen.DESK && screen != Screen.PAPER_TOOLS
                && !StudioDeskPdf.active(this) || !StudioResearch.hasRecord(this)
                || kind != Notebook.Kind.NOTES
                || automating() || !progress.isEmpty()) throw new IllegalStateException();
        var view = conversation.current(this);
        try {
            if (!advisor.planEnabled()) {
                message = "请先在研究设置中登录 ChatGPT 账号。";
            } else {
                startResearch(run, StudioGoal.target(profile, paper.id()), null);
                view.notice = "";
                return;
            }
        } catch (StudioConsent.Unavailable blocked) {
            message = blocked.getMessage();
        } catch (IOException | IllegalStateException unavailable) {
            message = "研究未启动，请检查本篇账号、Codex、稿件和用量。";
        }
        view.notice = message;
    }

    private String openingScope(String id, int goal) throws IOException {
        var card = notebook.origin(id).orElseThrow(IOException::new);
        var rules = notebook.rules();
        String scope = TopicQueue.Entry.of(card, goal).fingerprint() + "\n" + rules.selectionRevision()
                + "\n" + rules.snapshot(1, RuleLoader.Role.COORDINATOR).digest();
        return StudioReadTools.hash(scope.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private void startResearch(ResearchRun expected, int goal, String approvedOpening) throws IOException {
        String id = expected.id();
        String block = StudioAccounts.approvalBlock(advisor, false);
        if (!block.isEmpty()) throw new StudioConsent.Unavailable(block);
        var selected = StudioConsent.previewAccount(advisor.profiles());
        String current = Stage.revisionOf(notebook, id);
        if (expected.pending() != null || expected.awaitingReferenceChoice() || pilot != null && pilot.active(id)
                || notebook.run(id).filter(expected::equals).isEmpty()) throw new IOException();
        boolean fresh = expected.step() == 1 && current.equals("opening-" + id)
                && expected.history().stream().allMatch(event -> event.action() == ResearchRun.Action.INSTRUCT);
        if (approvedOpening != null && (!fresh || !approvedOpening.equals(openingScope(id, goal)))) {
            forgetStart(id);
            automationStatus.put(id, "等待期间题卡、稿件或规范已变化，请核对后开始研究。");
            return;
        }
        var channel = new StudioChannel(this, id, profile, goal, expected.step());
        boolean started = false;
        try {
            var allowance = channel.previewBudget();
            boolean defer = fresh && (!allowance.room().available() || !allowance.paper().available());
            if (expected.step() == 1) channel.previewOpening(expected, current);
            if (expected.step() == 4 || (expected.step() == 5 || expected.step() == 6)
                    && expected.reproveIfChanged(current).step() == 4) channel.previewPriorProof(home, current);
            if (!defer && allowance.room().available() && allowance.paper().available() && !approval.usageKnown()) {
                var bound = consent.binding(id);
                if (bound != null && !selected.id().equals(bound)) {
                    throw new StudioConsent.Unavailable("论文已关联其他账号。请切回原账号，换号时请逐篇复核。");
                }
                var source = notebook;
                // Do not reserve a channel, change ownership or keep a budget permit while the notice is open.
                approval.usage(() -> {
                    try {
                        if (quit || source != notebook || !current.equals(Stage.revisionOf(source, id))
                                || !StudioAccountActions.sameProfile(selected, StudioConsent.previewAccount(advisor.profiles()))
                                || StudioGoal.target(profile, id) != goal) {
                            throw new IOException();
                        }
                        startResearch(expected, goal, approvedOpening);
                    } catch (IOException | RuntimeException changed) {
                        message = "论文、账号或研究设置已变化，请重新开始。";
                        automationStatus.put(id, message);
                    }
                }, () -> {
                    if (source == notebook) forgetStart(id);
                    automationStatus.put(id, "已取消启动研究，未发送请求。");
                });
                return;
            }
            consent.bind(id, selected, () -> StudioAccounts.approvalBlock(advisor, false).isEmpty()
                    ? advisor.profiles() : List.of(), () -> {
                if (!channel.valid() || !current.equals(Stage.revisionOf(notebook, id))
                        || !selected.id().equals(channel.ownerId())) throw new IOException();
                var ready = expected;
                if (expected.status() == ResearchRun.Status.BLOCKED) {
                    ready = notebook.saveRun(id, expected.recover());
                    if (paper != null && paper.id().equals(id)) run = ready;
                }
                if (ready.status() != ResearchRun.Status.READY) throw new IOException();
                if (defer) {
                    // Accept the original click without dispatching a round or consuming a permit.
                    var item = new StudioDeskResume.Entry(id, selected.id(), channel.mode(), goal,
                            java.time.Instant.now(), openingScope(id, goal));
                    StudioDeskResume.remember(profile, collection, item);
                    deferResume(item, allowance.room().available() ? "等待本篇预算后自动开题。" : "等待全室预算后自动开题。");
                    return;
                }
                delegate(ready, goal, current, channel);
            });
            started = !defer;
            message = defer ? automationStatus.get(id) : "研究已开始，切换论文后仍会继续。";
        } finally {
            if (!started) channel.close();
        }
    }

    private final java.util.Map<String, StudioDeskResume.Entry> restoring = new java.util.LinkedHashMap<>();
    private final java.util.Map<String, Long> resumeAfter = new java.util.HashMap<>();
    private final java.util.Map<String, Integer> eventSizes = new java.util.HashMap<>();

    private void resumeIndex() {
        restoring.clear();
        resumeAfter.clear();
        try {
            for (var item : StudioDeskResume.read(profile, collection)) restoring.put(item.paperId(), item);
        } catch (IOException damaged) {
            message = "本机恢复记录不可读，请从书架打开论文。";
        }
    }

    void forgetStart(String id) {
        var removed = restoring.remove(id);
        if (removed != null && removed.openingScope() != null) automationStatus.remove(id);
        resumeAfter.remove(id);
        try {
            StudioDeskResume.forget(profile, collection, id);
        } catch (IOException failed) {
            message = "研究恢复记录更新失败，请检查本机档案。";
        }
    }

    private void resumeWork() {
        if (restoring.isEmpty() || switchingCollection() || importingWorkspace() || !advisor.planEnabled()
                || accounts.saving() || accounts.login.active() || modal()) return;
        UUID owner;
        try {
            owner = StudioConsent.previewAccount(advisor.profiles()).id();
        } catch (StudioConsent.Unavailable waiting) {
            return;
        }
        long now = System.nanoTime();
        for (var item : List.copyOf(restoring.values())) {
            String id = item.paperId();
            if (!item.owner().equals(owner) || now - resumeAfter.getOrDefault(id, now) < 0) continue;
            restoring.remove(id);
            if (item.openingScope() != null) automationStatus.remove(id);
            resumeAfter.remove(id);
            try {
                resumePaper(item);
            } catch (IOException | RuntimeException unavailable) {
                automationStatus.put(id, "未能自动恢复，请核对本篇工作目录、账号及用量。");
            }
            revision++;
            break;
        }
    }

    private void deferResume(StudioDeskResume.Entry item, String reason) {
        String id = item.paperId();
        restoring.put(id, item);
        resumeAfter.put(id, System.nanoTime() + 1_000_000_000L);
        automationStatus.put(id, reason);
    }

    private void resumePaper(StudioDeskResume.Entry item) throws IOException {
        String id = item.paperId();
        if (pilot != null && pilot.active(id) || !StudioDeskResume.read(profile, collection).contains(item)) return;
        var workflow = notebook.readWorkflow(id);
        var saved = workflow.run().orElse(null);
        if (workflow.kind() != Notebook.Kind.NOTES || saved == null
                || saved.status() != ResearchRun.Status.READY && !StudioReview.awaitingReceipt(saved)) {
            forgetStart(id);
            return;
        }
        if (!item.owner().equals(consent.binding(id))
                || item.mode() != paperMode(id) || StudioGoal.target(profile, id) != item.goal()) {
            automationStatus.put(id, "本篇账号、推理通道或目标已变化，请核对后继续。");
            return;
        }
        if (saved.pending() != null) {
            var receipt = new StudioDispatchReceipt(profile, collection, item);
            var first = receipt.first(saved);
            if (first.isPresent()) {
                var pending = saved;
                var checked = new java.util.concurrent.atomic.AtomicReference<>(pending);
                boolean locked = budget.tryConfirmRelease(log -> {
                    if (receipt.rejected(log, pending, first.get()) && receipt.first(pending).equals(first)
                            && StudioDeskResume.read(profile, collection).contains(item)) {
                        var released = pending.reject(pending.pending().id(), "本机回执确认首个请求未受理").recover();
                        checked.set(notebook.saveRun(id, released));
                    }
                    return true;
                });
                if (!locked) {
                    deferResume(item, "等待本机预算空闲后核对原请求，尚未重发。");
                    return;
                }
                saved = checked.get();
                if (paper != null && paper.id().equals(id) && pending.equals(run)) run = saved;
            }
            if (saved.pending() != null) {
                automationStatus.put(id, "原请求待核对，尚未重发。");
                return;
            }
        }
        // A temporarily occupied permit must not turn a restored paper into a failed dispatch.
        var available = budget.queueBudget();
        if (!available.roomAvailable() || !available.paperAvailable().test(id)) {
            deferResume(item, available.roomAvailable() ? "等待本篇预算后继续研究。" : "等待全室预算后继续研究。");
            return;
        }
        startResearch(saved, item.goal(), item.openingScope());
    }

    private void activity(String id, int step, String text) {
        var view = conversation.view(this, id);
        int size = paper != null && id.equals(paper.id()) && run != null
                ? run.history().size() : eventSizes.getOrDefault(id, 0);
        view.events.add(size, step, text);
        revision++;
    }

    static final String REVIEW_PAIR_CONSENT = """
            独立审稿（含补审）交表后，若同一版论文的两轮评分有分歧，主笔会收到上轮审稿编号、分歧项的原分和依据。
            主笔按同一标准裁定，两轮原分保留。独立审稿人不会收到上轮原分和评分依据。
            """;

    String authorizationText(ResearchRun expected, int goal, StudioChannel channel) throws IOException {
        var source = notebook;
        var id = expected.id();
        var manuscript = source.draft(id).map(d -> d.title() + "\n" + d.body()).orElse("尚未生成初稿");
        var notes = ResearchInstructions.currentTargetInstructions(expected);
        var usage = channel.previewBudget();
        String continuation = switch (expected.step()) {
            case 1 -> channel.previewOpening(expected, Stage.revisionOf(source, id));
            case 4 -> channel.previewPriorProof(home, Stage.revisionOf(source, id));
            case 5, 6 -> {
                String revision = Stage.revisionOf(source, id);
                yield expected.reproveIfChanged(revision).step() == 4
                        ? "\n本版稿件已变更。先回第 4 步核验新版全文，再回第 " + expected.step()
                                + " 步继续。旧版证明只供参考。" + channel.previewPriorProof(home, revision)
                        : "";
            }
            default -> "";
        };
        return """
                %s
                仅委托本篇，从第 %d 步自动研究到上架。目标 %d%%。%s
                %s
                执行方式　%s
                %s
                %s
                将用此账号向 ChatGPT 发送下列题面、英文稿和研究指令，以及本篇后续生成的版本、
                本步所需的研究记录、审稿与引用资料及每轮重读的所选研究规范。
                主笔复查待修意见时可对照本篇相应旧稿与当前稿的差异。独立审稿不接收这些旧意见和差异。
                %s总结经验时可核对本篇已归档的修订前后摘句，不附旧稿全文。
                部分轮次需要公开检索。独立审稿和盲核会另开请求，均可能消耗订阅用量。
                允许在本篇本机 Git 保存英文新稿、编译 PDF、记录研究证据和 Lean 候选，
                自动启用本篇生成的证明，执行受限本机核验并由独立模型复核全文，
                在游戏目录更新经验并上架。不向期刊投稿，不发布预印本。主笔命令以当前用户权限运行，工作目录按篇保留。
                %s
                你可随时暂停或插话。
                %s如需调整研究方向，回到本篇研究对话插话。

                %s
                %s
                %s

                %s""".formatted(StudioResearch.authorizationHeading(expected.step()), expected.step(), goal,
                        expected.unlimited() ? "本步已用 " + expected.used() + " 轮。"
                                : "第 %d 组最多 %d 轮，已用 %d 轮。新组默认 %d 轮。".formatted(
                                        expected.group(), expected.groupLimit(), expected.used(), expected.limit()),
                        StudioApproval.researchLimits(expected.step(), expected.unlimited()), channel.description(),
                        usage.roomLine(), usage.paperLine(), expected.step() < 7 ? REVIEW_PAIR_CONSENT : "",
                        StudioResearch.SOURCE_CONSENT, continuation, paper.title(), question, String.join("\n", notes), manuscript);
    }

    void openQueued(String id) throws IOException {
        open(notebook.store().open(id), 0, 0);
        queue.hide();
    }

    void refreshQueueCards() throws IOException {
        refreshTopics(topicFilter, true);
    }

    String queuedProgress(String id) {
        return automationStatus.getOrDefault(id, "已开题");
    }

    void delegate(ResearchRun expected, int goal, String current, StudioChannel channel) throws IOException {
        var source = notebook;
        var id = expected.id();
        if (expected.step() == 1) channel.approveOpening(expected, current);
        if (pilot == null) pilot = createPilot(source);
        eventSizes.put(id, expected.history().size());
        channel.onDeskActivity((step, text) -> updates.add(() -> {
            if (notebook == source) activity(id, step, text);
        }));
        var entry = new StudioDeskResume.Entry(id, channel.ownerId(), channel.mode(), goal, java.time.Instant.now());
        var receipt = new StudioDispatchReceipt(profile, source.collection(), entry);
        channel.onDeskDispatch((request, independent) -> receipt.observe(source, request, independent));
        var result = pilot.start(expected, goal, current, channel);
        restoring.remove(id);
        resumeAfter.remove(id);
        try {
            StudioDeskResume.remember(profile, collection, entry);
        } catch (IOException unavailable) {
            conversation.view(this, id).notice = "研究正在进行，退出后可能需要手动继续。";
        }
        if (paper != null && paper.id().equals(id)) handoff.opened(this);
        models.track(id, expected.step(), result);
        automationStatus.put(id, "等待调度");
        result.whenComplete((state, failure) -> updates.add(() -> {
            if (source != notebook) return;
            if (pilot != null && pilot.active(id)) return;
            if (state != null && state.status() != ResearchRun.Status.PENDING
                    && state.status() != ResearchRun.Status.UNKNOWN) forgetStart(id);
            String outcome = failure != null ? "自动研究已停下，请复核本机稿件、账号、目标及规范。" :
                    switch (state.status()) {
                        case SHELVED -> state.skipped().isEmpty() ? "已归档上架，请核对成果。"
                                : "已上架，含跳过项目，请核对未验证项。";
                        case PAUSED -> "本篇已暂停，点「继续」恢复。";
                        case LIMIT -> StudioResearch.limitMessage(state);
                        case COLLISION -> "发现撞题，请决定是否改做衍生问题。";
                        case UNKNOWN, PENDING -> channel.unconfirmedNotice();
                        default -> "自动研究已停下，请查阅研究历程。";
                    };
            if (state != null && StudioHandoff.researchStop(state) != null) {
                if (channel.limited()) outcome = "原账号用量受限。本篇已停下，可到研究记录核对并交接。";
                else if (ResearchPilot.rateLimited(state)) outcome = StudioHandoff.CHECK_USAGE;
            }
            automationStatus.put(id, outcome);
            refreshAutomatic(id, true);
            if (state != null && state.status() == ResearchRun.Status.COLLISION) {
                collisionNotice.accept(() -> reviewCollision(source, state));
            }
        }));
    }

    private void reviewCollision(Notebook source, ResearchRun expected) {
        if (quit || notebook != source || worker != null || !acceptsNavigation()
                || privateDraftReport() || screen == Screen.REPLY || screen == Screen.DIFF) return;
        try {
            if (!expected.equals(source.run(expected.id()).orElse(null))) return;
            openQueued(expected.id());
            navigate(Screen.RESEARCH);
        } catch (IOException | RuntimeException inaccessible) {
            message = "请从书架打开本篇，核对研究记录。";
        }
        revision++;
    }

    private void editCustomDraw(StudioDrawPool pool, String initial) {
        String hint = initial.isEmpty() ? "首行填目标张数（正整数，如 7）。"
                : "首行张数无效，请填 1 至 " + Integer.MAX_VALUE + " 的整数。";
        edit(pool.label + "池  ·  " + hint + "换行可补充选题要求，提交后开始联网抽卡。", initial, value -> {
            String[] parts = value.split("\\R", 2);
            int count;
            try {
                count = Integer.parseInt(parts[0].strip());
            } catch (NumberFormatException invalid) {
                count = 0;
            }
            if (count < 1) {
                editCustomDraw(pool, value);
                return;
            }
            confirmDraw(count, pool.focus(parts.length == 2 ? parts[1] : ""));
        });
    }

    private void confirmDraw(int n, String focus) throws IOException {
        confirmDraw(n, focus, null);
    }

    private void confirmDraw(int n, String focus, Card pending) throws IOException {
        if (drawing() || hasDrawResult()) throw new IllegalStateException();
        var output = new StudioDraw.Output();
        StudioDraw draw;
        try {
            int attempts = pending == null ? TopicDraw.RETRY_FAILED_TOPICS : 1;
            draw = StudioDraw.prepare(this, profile, n, focus, attempts, output, pending);
        } catch (StudioConsent.Unavailable blocked) {
            message = blocked.getMessage();
            return;
        }
        consent.request(this, review(pending == null ? "抽取选题" : "继续核查原题", false), "topics", draw.description()
                + " · 发送下列资料与所选规范并检索", draw.preview(),
                approved -> {
                    if (!draw.preview().equals(approved)) throw new IllegalArgumentException();
                    if (pending != null) {
                        discards = false;
                        selected = 0;
                        refreshTopics(topicFilter, false);
                    }
                    startDraw(n, output, progress -> draw.run(approved, progress));
                });
    }

    @FunctionalInterface
    interface DrawJob {
        TopicDraw.Result run(Consumer<String> progress) throws IOException, InterruptedException;
    }

    // A draw owns its stream and cancellation independently of chat, readers and paper tasks.
    void startDraw(int n, StudioDraw.Output output, DrawJob job) {
        if (drawing() || hasDrawResult() || screen != Screen.POOL || quit) throw new IllegalStateException();
        var panel = output.waitPanel(n, System.nanoTime());
        drawWait = panel;
        clearTranscript();
        drawOutput = output;
        drawBackground = false;
        drawFrame = Long.MIN_VALUE;
        revision++;
        drawWorker = Thread.ofVirtual().name("Topic draw").start(() -> {
            TopicDraw.Result result;
            try {
                result = job.run(text -> {
                    output.next(text);
                    updates.add(() -> {
                        if (drawWait != panel || drawOutput != output) return;
                        panel.progress(text);
                        if (!drawBackground || screen == Screen.POOL) revision++;
                    });
                });
                // Preserve the final attempt's receipt and actual reconnect count when available.
                if (output.stalled() && result.stop() == null) {
                    result = new TopicDraw.Result(result.batch(),
                            "等待服务进展超时，已停止本次请求。已审核的题卡保留。");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                result = new TopicDraw.Result(null, "抽卡已取消，已审核的题卡保留。");
            } catch (IOException | RuntimeException failure) {
                result = new TopicDraw.Result(null, "抽卡未完成，请核对网络、授权与审核记录。");
            }
            TopicDraw.Result ready = (result.batch() == null || result.batch().cutoff().isBlank())
                    ? new TopicDraw.Result(result.batch(), result.message() + output.requestNote()) : result;
            updates.add(() -> {
                if (drawWait != panel) return;
                drawResult = ready;
                boolean present = drawVisible();
                drawWorker = null;
                if (drawOutput == output) lastDrawTranscript = output.finishTranscript(ready);
                drawOutput = null;
                drawWait = null;
                drawBackground = false;
                if (present) showDrawResult();
                else refreshVisiblePool();
                revision++;
            });
        });
    }

    // Chat and the card gallery restore their previous page without going through navigate().
    void returnFromOverlay(Screen previous) {
        screen = previous;
        if (hasDrawResult()) refreshVisiblePool();
    }

    private void refreshVisiblePool() {
        // Reading the inventory takes the pool lock. Never wait for it on an unrelated page.
        if (screen != Screen.POOL || queue.showing()) return;
        try { refreshTopics(topicFilter, true); }
        catch (IOException ignored) { /* Re-read when the player asks to see the result. */ }
    }

    private void showDrawResult() {
        if (drawResult == null || screen != Screen.POOL) throw new IllegalStateException();
        var result = drawResult;
        drawResult = null;
        var batch = result.batch();
        if (batch != null && !batch.faces().isEmpty()) showBatch(batch);
        message = result.message();
        if (batch == null || batch.cutoff().isBlank()) return;
        boolean replay = canReadDrawTranscript();
        if (!batch.discards().isEmpty()) {
            if (!batch.cards().isEmpty() || !replay) message = "本批返回 " + batch.registered() + " 题。" + message;
            if (batch.pendingCount() > 0) message += "待核 " + batch.pendingCount() + " 张，点「待核」可继续核查。";
            if (batch.rejectedCount() > 0) message += "F 废牌 " + batch.rejectedCount() + " 张，可查看和捞回。";
        } else if (replay && !batch.cards().isEmpty() && batch.registered() == batch.cards().size()) {
            message += "本批题目已全部入池，点「回看实录」可核对。";
        }
        if (batch.cards().isEmpty() && replay) {
            message += batch.registered() == 0 ? "本次没有返回候选题。" :
                    "登记 " + batch.registered() + " 题，点「回看实录」查看未收录原因。";
        }
    }

    private void playReveal(com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch batch, boolean replay) {
        reveal = new StudioReveal(batch, System.nanoTime(), options.reduceRevealMotion(), cardSkin, replay);
        music.cue("draw");
    }

    void showBatch(com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch batch) {
        // A search can finish while the player is reading a different card or the trash.
        if (screen == Screen.POOL && !trash && !discards) {
            try {
                refresh();
            } catch (IOException e) {
                message = "审核已保存，请重新打开思维池。";
                return;
            }
            if (!batch.faces().isEmpty()) {
                selected = 0;
                playReveal(batch, false);
            }
        }
        message = "实际收录 " + batch.cards().size() + " 张。";
    }

    Thread sendChat(Object ticket, java.util.List<com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn> history,
                  String question, Advisor.Choice choice) {
        UUID owner = advisor.selectedAccount().orElseThrow();
        var approved = chat.approved;
        var conversation = chat.conversation;
        var preview = chat.preview(ticket, updates::add, () -> { if (chatOpen()) revision++; });
        revision++;
        return Thread.ofVirtual().name("chat-" + approved.thread()).start(() -> {
            try {
                var answer = StudioChatTransport.send(this, owner, history, question, choice,
                        preview, approved, conversation);
                updates.add(() -> {
                    if (chat.complete(this, ticket, answer.text(), answer.searchSources())) {
                        accounts.chatUsage.completed(approved.account(), advisor.profiles(),
                                answer.inputTokens(), answer.outputTokens());
                    } else {
                        conversation.discard();
                        chat.failed(this, ticket, "未收到完整回复。");
                    }
                    revision++;
                });
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                chatFailed(ticket, "请求已中止。");
            } catch (Advisor.Notice | ResearchAgent.Notice | StudioChatTransport.Unavailable safe) {
                chatFailed(ticket, safe.getMessage());
            } catch (IOException | RuntimeException error) {
                chatFailed(ticket, "未取得完整结果，请核对账号、模型和网络。已显示的片段仅供参考。");
            }
        });
    }

    private void chatFailed(Object ticket, String message) {
        updates.add(() -> {
            chat.failed(this, ticket, message);
            revision++;
        });
    }

    boolean unresolvedForTransfer(UUID owner, String id) throws IOException {
        return ledger.pending(owner, id).isPresent();
    }

    void discuss(String content, boolean embedded) throws IOException {
        discuss(content, embedded, notebook.rules().snapshot(run.step(), RuleLoader.Role.COORDINATOR).digest());
    }

    void discuss(String content, boolean embedded, String digest) throws IOException {
        var mode = activePaperMode;
        if (mode == null || !notebook.exists(paper.id()) || paperMode(paper.id()) != mode) {
            throw new StudioConsent.Unavailable("无法核对本篇固定通道，请重开论文。");
        }
        int step = run.step();
        Notebook sourceNotebook = notebook;
        Paper sourcePaper = paper;
        ResearchRun sourceRun = run;
        boolean editable = kind == Notebook.Kind.NOTES && edition == paper.versions().size();
        StudioProposal base = editable ? StudioProposal.bind(sourceNotebook, sourcePaper, sourceRun, "") : null;
        reviewDraft = () -> null;
        reply = "";
        replyPage = 0;
        navigate(Screen.REPLY);
        UUID owner = advisor.selectedAccount().orElseThrow();
        String paperId = paper.id();
        handoff.startingDiscussion(this);
        var permitted = extensions.capabilities(owner, paperId, sourceNotebook.store());
        var discussionQuestions = questions.discussion(this, owner, paperId, sourceNotebook.store(), edition, embedded);
        var directQuestions = mode == StudioExecution.Mode.DIRECT
                ? questions.direct(this, owner, discussionQuestions) : null;
        supplements.setLength(0);
        queuedDiscussion = steerDraft = "";
        discussionFollowUp = text -> {
            if (sourceNotebook != notebook || !sourcePaper.equals(paper) || !sourceRun.equals(run)
                    || !advisor.selectedAccount().filter(owner::equals).isPresent() || worker != null) {
                message = "账号或稿件已变更，未自动发送下一轮。";
                return;
            }
            String preview = content + "\n\n上次讨论的玩家补充\n" + supplements
                    + "\n\n上次答复（仅作参考）\n" + reply + "\n\n玩家新消息\n" + text;
            edit("核对下一轮讨论  ·  将发送框内内容和本步规范。", preview, value -> {
                if (!sourceRun.equals(run) || !advisor.selectedAccount().filter(owner::equals).isPresent()
                        || embedded && unresolved()) throw new IOException();
                discuss(value, embedded, digest);
            });
        };
        async("正在使用 ChatGPT 方案 · " + mode.label() + (embedded ? " 讨论" : " 问莱雯婷"), () -> {
            var approvedRules = sourceNotebook.rules().requiringDigest(digest);
            int token = task;
            var delta = new com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity() {
                @Override public com.xenoamess.cyan_potion.laevateinn.inference.ResponseQuestions.Channel questions() {
                    return directQuestions;
                }
                @Override public void accept(String text) { update(text, false); }
                @Override public void activity(Phase phase) {
                    if (phase == Phase.RETRYING) update("", true);
                }
                private void update(String text, boolean reset) {
                    updates.add(() -> {
                        if (task == token && worker != null) {
                            reply = reset ? "" : reply + text;
                            if (reset) replyPage = 0;
                            revision++;
                        }
                    });
                }
            };
            String result;
            var archive = new StudioProviders.Manuscript(this, sourceNotebook.store(), paperId, owner);
            if (embedded) {
                Path executable = mode == StudioExecution.Mode.CODEX ? codex.verified() : null;
                Path root = executable == null ? null : archive.directory();
                var prompt = executable == null ? ResearchPrompt.prepare(approvedRules, step, false).localized(language.english()) : null;
                UUID request = ledger.begin(owner, paperId);
                try {
                    if (executable != null) {
                        try (var agent = advisor.codex(owner, executable, root, request)) {
                            agent.useNetwork(network);
                            agent.receiveQuestions(discussionQuestions);
                            running = agent;
                            result = agent.run(step, content, ResearchAgent.UNTIL_COMPLETION, delta, digest);
                        } finally {
                            archive.archive(request);
                        }
                    } else {
                        result = StudioAdvice.directDiscussion(advisor, owner, prompt, content, delta);
                    }
                    ledger.resolve(owner, paperId, request);
                } catch (StudioConsent.Unavailable incomplete) {
                    ledger.resolve(owner, paperId, request);
                    throw incomplete;
                } catch (ResearchAgent.RoundFailure | Advisor.RoundFailure failure) {
                    boolean limited, rateLimited, accepted, unknown;
                    if (failure instanceof ResearchAgent.RoundFailure nativeFailure) {
                        limited = nativeFailure.usageLimited();
                        rateLimited = nativeFailure.rateLimited();
                        accepted = nativeFailure.delivery() == ResearchAgent.Delivery.ACCEPTED;
                        unknown = nativeFailure.delivery() == ResearchAgent.Delivery.UNKNOWN;
                    } else {
                        var direct = (Advisor.RoundFailure) failure;
                        limited = direct.usageLimited();
                        rateLimited = false;
                        accepted = direct.delivery() == Advisor.Delivery.ACCEPTED;
                        unknown = direct.delivery() == Advisor.Delivery.UNKNOWN;
                    }
                    if (unknown) throw failure;
                    ledger.resolve(owner, paperId, request);
                    if (!limited && !rateLimited) throw failure;
                    return () -> {
                        if (notebook != sourceNotebook || !sourcePaper.equals(paper) || !sourceRun.equals(run)) return;
                        handoff.stopped(new StudioHandoff.Discussion(owner, sourceNotebook, sourcePaper, sourceRun,
                                content, supplements.toString(), reply, accepted, rateLimited));
                        reply = "";
                        message = rateLimited ? StudioHandoff.CHECK_USAGE
                                : "原账号用量受限。可核对后交接讨论，未自动重发。";
                    };
                } finally {
                    running = null;
                }
            } else if (mode == StudioExecution.Mode.CODEX) {
                boolean search = ResearchPrompt.requiresAdviceSearch(step);
                var prompt = ResearchPrompt.prepare(approvedRules, step, search).localized(language.english());
                UUID request = UUID.randomUUID();
                try (var agent = advisor.codex(owner, codex.verified(), archive.directory(), request, null, search)) {
                    agent.useNetwork(network);
                    agent.useMcp(new com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices(profile, owner));
                    agent.capabilities(permitted);
                    agent.receiveQuestions(discussionQuestions);
                    running = agent;
                    result = StudioAdvice.viaCodex(prompt, content, search, agent, delta);
                } finally {
                    running = null;
                    archive.archive(request);
                }
            } else result = advisor.research(owner, step, content, delta, digest);
            return () -> {
                reply = result;
                if (base != null && !result.isBlank()) {
                    StudioProposal proposal = base.withReply(result);
                    reviewDraft = () -> notebook == sourceNotebook && sourcePaper.equals(paper)
                            && sourceRun.equals(run) && result.equals(reply) ? proposal : null;
                }
                message = "本轮回复已收齐，尚未验证。请在下一次对话前保存所需内容。";
            };
        });
    }

    private void steer(ResearchAgent agent, String text) {
        if (agent == null || agent != running || !agent.running() || text.isBlank() || steering) {
            message = "当前讨论已结束或无法插话。";
            return;
        }
        int ticket = task;
        steering = true;
        progress = "正在发送补充说明…";
        Thread.startVirtualThread(() -> {
            String notice = null;
            try {
                agent.steer(text);
            } catch (IOException | RuntimeException failed) {
                notice = failed instanceof CodexExchangeException rpc && !rpc.rpcError().notice().isEmpty()
                        ? rpc.rpcError().notice() : "插话未确认，未重新发送。";
            }
            String failure = notice;
            updates.add(() -> {
                if (task != ticket || worker == null) return;
                steering = false;
                if (failure == null) supplements.append(text).append('\n');
                steerDraft = failure == null ? "" : text;
                progress = failure == null ? "已送达本轮讨论，等待回复。" : failure;
                revision++;
                var finish = finishAfterSteer;
                finishAfterSteer = null;
                if (finish != null) finish.run();
            });
        });
    }

    void accountUpdate(Runnable result) {
        updates.add(() -> {
            result.run();
            revision++;
        });
    }

    @FunctionalInterface interface Job { Runnable execute() throws IOException, InterruptedException; }

    int stagedProofCount(Notebook source, String id, int version) throws IOException {
        return ProofCorrection.open(source, id, version, home, profile).size();
    }

    // Keep the originating form's page until the save can either finish or return the player's text.
    void saveCorrection(Job job) {
        async("正在保存本机暂存证明…", job);
        proofSaveTask = task;
    }

    private boolean savingCorrection() {
        return worker != null && proofSaveTask == task;
    }

    void async(String status, Job job) {
        if (worker != null) throw new IllegalStateException();
        accounts.cancelDrag();
        revision++;
        int ticket = ++task;
        steering = false;
        finishAfterSteer = null;
        progress = status;
        worker = Thread.ofVirtual().start(() -> {
            Runnable result;
            try {
                result = job.execute();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                result = () -> message = "请求已中止。";
            } catch (Advisor.Notice | ResearchAgent.Notice | StudioChatTransport.Unavailable | StudioConsent.Unavailable safe) {
                result = () -> message = safe.getMessage();
            } catch (IOException | RuntimeException error) {
                result = () -> message = "未取得完整结果，请核对授权、模型、规范和网络。已显示的片段仅供参考。";
            }
            Runnable done = result;
            Runnable finish = () -> {
                if (ticket != task) return;
                worker = null;
                publicationTurn = null;
                var next = discussionFollowUp;
                String queued = queuedDiscussion;
                discussionFollowUp = null;
                queuedDiscussion = "";
                openingReading = false;
                progress = "";
                done.run();
                if (next != null) {
                    // A refused supplement was never part of the discussion. Restore it for manual review only.
                    if (!steerDraft.isEmpty()) queued = steerDraft + (queued.isBlank() ? "" : "\n\n" + queued);
                    steerDraft = "";
                    if (!queued.isBlank()) next.accept(queued);
                }
                if (screen == Screen.REPLY && reply.isEmpty()) reply = message;
                revision++;
            };
            updates.add(() -> {
                // Do not race a terminal and a late supplement receipt onto different discussions.
                if (ticket != task) return;
                if (steering) finishAfterSteer = finish;
                else finish.run();
            });
        });
    }

    @Override public void close() {
        projectExport.close();
        pdfImportVisit = pathVisit = null;
        leanRefresh.close();
        closeSubmission();
        leaveReading();
        zenodoSettingsVisit = null;
        if (privateDraftReport()) report = "";
        boolean interruptImport = importingWorkspace();
        task++;
        if (drawWorker != null && drawOutput != null) drawWorker.interrupt();
        knowledge.clear();
        drawWorker = null;
        drawResult = null;
        clearTranscript();
        drawOutput = null;
        drawWait = null;
        accounts.alias.cancel();
        picker.clear();
        form.clear();
        approval.clear();
        handoff.clear();
        accounts.deletion = null;
        accounts.login.close();
        accounts.close();
        cancelWatch();
        queue.close();
        if (worker != null) {
            if (switchingCollection() || interruptImport) Thread.startVirtualThread(worker::interrupt);
            else worker.interrupt();
        }
        if (pilot != null) pilot.close();
        conversation.close();
        voice.close();
        music.close();
        deviceLogin.close();
        bookshelf.close();
        threads.close();
        realtime.close();
        extensions.close();
        mcpSettings.close();
        media.close();
        questions.close(this);
        chat.clear();
        zenodoCredentials.close();
        advisor.close();
    }
}
