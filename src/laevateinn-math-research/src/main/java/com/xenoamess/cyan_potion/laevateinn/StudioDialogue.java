package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Instant;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The in-game history is independent of Codex's own persistent session records. */
final class StudioDialogue {
    private static final Pattern RESTRICTED = Pattern.compile(
            "(?i)<<<(?:END_)?DRAFT>>>"
            + "|(?:paper[_ -]?id|论文编号|本篇获准资料|冻结原始材料|玩家补充指令)[\"']?\\s*[:=]"
            + "|https?://[^\\s/?#@]+@|(?:client[_ -]?secret|session[_ -]?id|凭据)[\"']?\\s*[:=]");
    // Chat is not a blind manuscript excerpt. A bare integer or decimal expansion does
    // not identify an author. Keep grouped IDs, check letters and explicit ID labels.
    private static final Pattern PERSONAL = Pattern.compile(
            "(?i)orcid\\.org/|\\d{4}[- ]\\d{4}[- ]\\d{4}[- ]\\d{3}[\\dx]|(?<!\\d)\\d{15}x(?!\\d)"
            + "|(?:orcid(?:[ _-]?id)?|(?:credit|debit|bank)?[ _-]?card|account|phone|卡号|银行卡|信用卡|账号|帐号|身份证)"
            + "(?:[ _-]?(?:number|no\\.?|号))?[\"']?\\s*+[:=#]?\\s*+[\"']?\\d{16}"
            + "|[\\p{L}\\p{N}._+-]@"
            + "|(?:orcid|author|affiliation|e-?mail|account|username|phone|address|passwd|"
            + "funding|grant(?:[ _-]?(?:no\\.?|id|number))?|api[ _-]?key|token|secret|password|cookie|authorization|"
            + "姓名|作者|署名|邮箱|机构|地址|电话|手机|账号|帐号|密码|口令|密钥|令牌|凭据|项目号|资助|经费|稿号)"
            + "[\"']?\\s*[:=]");
    private static final Pattern PRIVATE_DATA = Pattern.compile(
            "(?i)[\\p{Cs}\\p{Cf}\\p{Cc}&&[^\\t\\r\\n]]"
            + "|\\.laevateinn\\b|(?:^|[\\s(=:\\x22])(?:\\.{1,2}[/\\\\]|/[\\p{L}._-]+/)"
            + "|https?://(?:localhost|127\\.0\\.0\\.1|\\[::1])(?:[:/]|$)"
            + "|file:/{1,3}|\\\\\\\\[^\\s\\\\]+\\\\|(?:~/|/(?:users|home|root|tmp|mnt|var)/)"
            + "|(?<![a-z])(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-)[a-z0-9_-]{6,}"
            + "|eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+");
    private static final Pattern MATH_OPERATORS = Pattern.compile("[\\x{2061}-\\x{2064}]");
    // A compact mapping can look like a Windows drive. Only separate the colon when
    // both endpoints and the arrow are present and no path or file extension follows.
    private static final String TEX_SPACE = "\\\\(?:math[a-zA-Z]++|boldsymbol)\\h*+(?:\\{[\\p{L}\\p{N}]++}|[a-zA-Z])"
            + "(?:[_^](?:[\\p{L}\\p{N}]|\\{(?:[\\p{L}\\p{N}\\p{Sm}\\h,.()\\-]|\\\\(?:times|cdot|infty))++}))*+";
    private static final Pattern MAPPING = Pattern.compile("(?<![a-zA-Z])([a-zA-Z]:)(?=" + TEX_SPACE
            + "(?:\\h*+\\\\(?:times|otimes|oplus)\\h*+" + TEX_SPACE + ")*+"
            + "\\s*+\\\\(?:to|(?:long)?mapsto|[a-zA-Z]*arrow)\\s*+(?:" + TEX_SPACE + "|[a-zA-Z])"
            + "(?=$|\\s|[$,;)}\\]，。；、]|\\\\[$)\\]]|\\.(?=\\s|$)))");
    // Check mixed UNC separators before spacing out row breaks, including rows
    // with an alignment marker. A numeric fraction can begin an ordinary cell.
    private static final Pattern MIXED_UNC = Pattern.compile(
            "\\\\\\\\(?![+-]?\\d++/\\d++(?=[\\s&\\\\]))[^\\s\\\\/&]++/");
    // A TeX row break does not require a column separator. Recognize only complete
    // environments. Any single backslash in the rows leaves the UNC check intact.
    private static final Pattern TEX_ROWS = Pattern.compile(
            "\\\\begin\\{([bpvBV]?matrix|smallmatrix|aligned|cases|gathered|split)}"
            + "[^\\\\]++(?:\\\\\\\\[^\\\\]++)++\\\\end\\{\\1}");

    record ThreadInfo(int id, String title, Instant startedAt, Instant updatedAt, boolean temporary, boolean draftOnly) {
        @Override public String toString() { return "ThreadInfo[" + id + "]"; }
    }

    /** Wall-clock times for local display only. Older conversations have no per-message clock. */
    record TurnTimes(Instant askedAt, Instant answeredAt) {
        static final TurnTimes UNKNOWN = new TurnTimes(null, null);
        @Override public String toString() { return "TurnTimes[local]"; }
    }

    record Sources(List<String> pages, boolean searched, Set<String> opened) {
        Sources {
            pages = List.copyOf(pages);
            opened = Set.copyOf(opened);
        }
        Sources(List<String> pages, boolean searched) { this(pages, searched, Set.of()); }
        @Override public String toString() { return "Sources[redacted]"; }
    }

    // Only the opaque ticket goes to a worker. It retains neither the thread nor any text.
    private static final class Ticket {
        final int id;
        Ticket(int id) { this.id = id; }
    }

    private final class Pending {
        final Conversation thread;
        final Ticket ticket;
        String question;
        final boolean sentHistory;
        TurnTimes times = new TurnTimes(Instant.now(), null);
        boolean searched;
        Set<String> opened = Set.of();

        Pending(Conversation thread, String question) {
            this.thread = thread;
            this.ticket = new Ticket(thread.id);
            this.question = question;
            this.sentHistory = thread.includeHistory;
        }
    }

    // Completed turns never change. A snapshot exposes only the slots filled when it was
    // published, even if the game appends a reply while a worker reads an older snapshot.
    static final class TurnSnapshot extends AbstractList<Turn> implements RandomAccess {
        private final Turn[] entries;
        private final int size;

        private TurnSnapshot(Turn[] entries, int size) {
            this.entries = entries;
            this.size = size;
        }

        @Override public int size() { return size; }
        @Override public Turn get(int index) { return entries[Objects.checkIndex(index, size)]; }

        boolean extendsHistory(List<Turn> previous) {
            // Each conversation creates its own first Turn and only ever appends.
            return previous instanceof TurnSnapshot old && old.size <= size && old.entries[0] == entries[0];
        }
    }

    // String.isBlank() treats pasted non-breaking spaces as draft content.
    static boolean blankDraft(String text) {
        return text.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp));
    }

    private final class Conversation {
        final StudioChatAttachments attachments = new StudioChatAttachments();
        final int id;
        Instant startedAt = Instant.now();
        // Skip the game's archive only. This conversation remains selectable until the game exits.
        boolean temporary;
        StudioChatArchive.Entry saved;
        List<StudioQuestionRecord> questions = List.of();
        Binding binding;
        Instant updatedAt = startedAt;
        Advisor.Choice choice;
        boolean restoredWithoutChoice;
        Login lastLogin;
        // Present only when the entire replayable context is known to this registration.
        String recipient;
        String title;
        String draft = "";
        String recovery = "";
        boolean example;
        StudioChatAttachments.Focus draftFocus;
        double reading = -1;
        boolean includeHistory = true;
        boolean autoSearch = true;
        // Local references follow the visible transcript. Only text pairs enter the replay context.
        final List<Sources> sourcesByTurn = new ArrayList<>();
        final List<TurnTimes> timesByTurn = new ArrayList<>();
        // Only the public events of completed pairs can be saved. They never enter model context.
        final Map<Integer, StudioChatActivity.Log> activities = new HashMap<>();
        final List<List<StudioChatActivity.Event>> completedActivity = new ArrayList<>();
        Turn[] entries = new Turn[0];
        List<Turn> turns = List.of();
        List<Turn> context = List.of();
        int replayFrom;
        final BitSet privatePairs = new BitSet();
        final Set<Integer> gaps = new HashSet<>();

        Conversation(int id) { this.id = id; }

        boolean knownTo(Profile selected) {
            if (context.isEmpty()) return true;
            if (recipient == null) return false;
            return lastLogin != null ? lastLogin.matches(selected)
                    : recipient.equals(StudioChatArchive.recipient(selected.id()));
        }

        boolean inHistory() { return !turns.isEmpty() || running(id) || !blankDraft(draft) || !questions.isEmpty(); }

        ThreadInfo info() {
            boolean draftOnly = turns.isEmpty() && !running(id);
            return new ThreadInfo(id, draftOnly ? "未发送的草稿" : title, startedAt, updatedAt, temporary, draftOnly);
        }

        void firstQuestion(String text) {
            String question = text.strip().replaceAll("\\s+", " ");
            title = question.codePointCount(0, question.length()) <= 40 ? question
                    : question.substring(0, question.offsetByCodePoints(0, 26))
                    + "…" + question.substring(question.offsetByCodePoints(question.length(), -13));
        }

        void draft(String text) {
            if (draft.equals(Objects.requireNonNull(text))) return;
            draft = text;
            example = false;
            draftFocus = text.isEmpty() ? null : attachments.focus();
            touch();
        }

        void touch() {
            threadInfo = null;
            var now = Instant.now();
            if (now.isAfter(updatedAt)) updatedAt = now;
        }

        void append(Turn turn, Sources sources, TurnTimes times) {
            touch();
            if (turns.isEmpty() && title == null) firstQuestion(turn.question());
            int index = turns.size();
            if (index == entries.length) entries = Arrays.copyOf(entries, index + (index >> 1) + 1);
            entries[index] = turn;
            sourcesByTurn.add(sources);
            timesByTurn.add(times);
            turns = new TurnSnapshot(entries, index + 1);

            // A private answer stays local. Never splice a follow-up onto a different
            // question across that gap, or make old turns disappear because of their length.
            if (!safe(turn.answer())) {
                privatePairs.set(index);
                gap();
            }
            context = replayFrom == 0 ? turns : turns.subList(replayFrom, turns.size());
        }

        void gap() {
            replayFrom = turns.size();
            gaps.add(replayFrom - privatePairs.cardinality());
            context = List.of();
        }

        // Visible private pairs can be interleaved with saved ones. Apply the same projection
        // to text, times and evidence so that equal questions never trade metadata.
        <T> List<T> retained(List<T> values) {
            if (privatePairs.isEmpty()) return values;
            var retained = new ArrayList<T>();
            for (int i = 0; i < values.size(); i++) if (!privatePairs.get(i)) retained.add(values.get(i));
            return retained;
        }
    }

    // A fresh grant can have the same registration and display name as an expired one.
    private static final class Login {
        final UUID owner;
        final WeakReference<ChatGptAuth.Account> grant;

        Login(Profile selected) {
            owner = selected == null ? null : selected.id();
            grant = new WeakReference<>(selected == null ? null : selected.identity().orElseThrow());
        }

        boolean matches(Profile selected) {
            return selected == null ? owner == null
                    : selected.id().equals(owner) && grant.get() == selected.identity().orElseThrow();
        }
    }

    private final List<Conversation> threads = new ArrayList<>();
    private List<ThreadInfo> threadInfo;
    private int next;
    private Conversation current;
    private Login login;
    private final Map<Integer, Pending> active = new HashMap<>();

    private StudioChatStore store;

    StudioDialogue() { create(); }

    void attach(Path profile) {
        store = new StudioChatStore(profile);
        for (var entry : store.load()) {
            var thread = new Conversation(++next);
            for (int i = 0; i < entry.turns().size(); i++) {
                if (entry.gaps().contains(i)) thread.gap();
                thread.append(entry.turns().get(i), entry.sources().get(i), entry.times().get(i));
                var events = entry.activities().get(i);
                thread.completedActivity.add(events);
                if (!events.isEmpty()) thread.activities.put(i, StudioChatActivity.Log.restore(events));
            }
            if (entry.gaps().contains(entry.turns().size())) thread.gap();
            thread.startedAt = entry.startedAt();
            thread.updatedAt = entry.updatedAt();
            thread.choice = entry.choice();
            thread.restoredWithoutChoice = entry.choice() == null;
            thread.autoSearch = entry.autoSearch();
            thread.includeHistory = entry.includeHistory();
            thread.recipient = entry.recipient();
            thread.binding = entry.binding();
            thread.questions = entry.pending();
            thread.draft = thread.recovery = entry.draft();
            thread.saved = entry;
            threads.add(thread);
        }
        // Do not select a previous conversation or inherit an old login on startup.
        if (threads.size() > 1) create();
    }

    String storageNotice() {
        String note = store == null ? "" : store.notice();
        if (!note.isEmpty()) return note;
        if (!current.recovery.isEmpty() && !running(current.id) && !current.draft.isEmpty())
            return "有本机草稿，发送前请核对原请求与附件。";
        if (!current.gaps.isEmpty() && !current.temporary) {
            return "游戏历史已隔离私密问答，前文仅含最近缺口后的 " + current.context.size() + " 轮";
        }
        if (current.restoredWithoutChoice) return "已恢复问答，原模型设置未保存，请核对当前模型和推理强度";
        return current.saved != null && current.saved.choice() == null && current.choice != null
                ? "本段模型设置仅本次可用，问答仍存入游戏历史" : "";
    }

    boolean restored() { return current.lastLogin == null && !current.turns.isEmpty(); }
    boolean temporary() { return current.temporary; }

    void toggleTemporary() {
        if (current.turns.isEmpty() && !running(current.id)) {
            current.temporary = !current.temporary;
            if (current.temporary) current.binding = null;
            if (current.temporary && current.saved != null) {
                current.saved = null;
                current.recovery = "";
                current.questions = List.of();
                save();
            }
            threadInfo = null;
        }
    }

    private void remember(Conversation thread) {
        if (store == null || thread.temporary) return;
        if (!thread.gaps.isEmpty()) thread.questions = List.of();
        if (thread.turns.size() == thread.privatePairs.cardinality() && thread.recovery.isEmpty()
                && thread.questions.isEmpty()) {
            if (thread.saved != null) {
                thread.saved = null;
                save();
            }
            return;
        }
        var choice = thread.restoredWithoutChoice ? null : StudioChatArchive.preference(thread.choice);
        thread.saved = new StudioChatArchive.Entry(thread.startedAt, thread.updatedAt, choice,
                thread.includeHistory, thread.autoSearch, thread.retained(thread.turns),
                thread.retained(thread.sourcesByTurn), thread.retained(thread.timesByTurn), thread.gaps,
                thread.retained(thread.completedActivity), thread.recipient, thread.recovery,
                choice == null ? null : thread.binding, thread.questions);
        save();
    }

    boolean exists(int id) { return threads.stream().anyMatch(thread -> thread.id == id); }

    void restoreQuestions(java.util.function.BiConsumer<Integer, StudioQuestionRecord> restore) {
        for (var thread : threads) {
            for (var record : thread.questions) restore.accept(thread.id, record);
        }
    }

    /** Keep cards on their own conversation even when another tab is active or the first turn is interrupted. */
    void question(int id, StudioQuestionRecord record, boolean remove) {
        for (var thread : threads) {
            if (thread.id != id || thread.temporary || !thread.gaps.isEmpty()) continue;
            var next = new ArrayList<>(thread.questions);
            int index = 0;
            while (index < next.size() && !next.get(index).key().equals(record.key())) index++;
            if (index < next.size()) next.remove(index);
            if (!remove) next.add(index, record);
            if (!next.equals(thread.questions)) {
                thread.questions = List.copyOf(next);
                threadInfo = null;
                remember(thread);
            }
            return;
        }
    }

    private void save() {
        store.save(threads.stream().map(t -> t.saved).filter(Objects::nonNull).toList());
    }

    private static Profile selected(ResearchSession s) {
        var id = s.advisor.selectedAccount().orElse(null);
        if (id == null) return null;
        for (Profile row : s.advisor.profiles()) {
            if (row.selected() && id.equals(row.id())
                    && row.identity().filter(ChatGptAuth.Account::planEnabled).isPresent()) return row;
        }
        return null;
    }

    /** A login change revokes pending replies, never the player's local conversations. */
    boolean sync(ResearchSession s) {
        return sync(selected(s));
    }

    private boolean sync(Profile selected) {
        // A reply queued before the pause must not enter history, even after recovery.
        if (selected != null && selected.usageLimited()) cancelAll();
        if (login != null && login.matches(selected)) return false;
        boolean changed = login != null;
        cancelAll();
        login = new Login(selected);
        return changed;
    }

    boolean available(ResearchSession s) {
        Profile selected = selected(s);
        sync(selected);
        return selected != null && selected.availableForNewTask();
    }

    /** Ask before sending any retained turn the current login has not already seen. */
    boolean needsConsent(ResearchSession s) {
        if (!current.includeHistory || current.context.isEmpty()) return false;
        var selected = selected(s);
        return selected != null && !current.knownTo(selected);
    }

    void clear() {
        if (store != null) store.close();
        store = null;
        login = null;
        active.clear();
        threads.clear();
        threadInfo = null;
        current = null;
        create();
    }

    int threadCount() { return threads.size() - (current.inHistory() ? 0 : 1); }

    // Only the active input may be empty. Leaving it discards its local settings.
    private void leaveCurrent() {
        if (current != null && !current.inHistory()) threads.remove(current);
    }

    int create() {
        leaveCurrent();
        current = new Conversation(++next);
        threads.add(current);
        return current.id;
    }

    boolean select(int id) {
        if (current.id == id) return true;
        var target = threads.stream().filter(thread -> thread.id == id).findFirst().orElse(null);
        if (target == null) return false;
        leaveCurrent();
        current = target;
        return true;
    }

    StudioChatAttachments attachments() { return current.attachments; }
    int current() { return current.id; }

    /** Save the old viewport only if its conversation survived the switch. -1 follows the latest reply. */
    double switchReading(int previousThread, double offset) {
        for (var thread : threads) {
            if (thread.id == previousThread) {
                thread.reading = offset;
                break;
            }
        }
        return current.reading;
    }

    void remove() {
        if (running(current.id)) return;
        threadInfo = null;
        int index = threads.indexOf(current);
        var removed = threads.remove(index);
        if (store != null && removed.saved != null) save();
        if (threads.isEmpty()) create();
        else current = threads.get(Math.max(0, index - 1));
    }

    List<ThreadInfo> threads() {
        if (threadInfo == null) {
            threadInfo = threads.reversed().stream().filter(Conversation::inHistory)
                    .map(Conversation::info).toList();
        }
        return threadInfo;
    }

    /** The history picker exposes titles even when the selected conversation is blank. */
    boolean hasPrivateContent() {
        return current.attachments.privateContent() || threads.size() > 1 || !current.draft.isEmpty()
                || !current.turns.isEmpty() || anyRunning();
    }

    boolean includeHistory() { return current.includeHistory; }
    void toggleHistory() {
        current.includeHistory = !current.includeHistory;
        current.touch();
        remember(current);
    }

    boolean autoSearch() { return current.autoSearch; }
    void toggleSearch() {
        current.autoSearch = !current.autoSearch;
        current.touch();
        remember(current);
    }

    Advisor.Choice choice() { return current.choice; }

    void choice(Advisor.Choice choice) {
        choice(choice, false);
    }

    void choice(Advisor.Choice choice, boolean fromPicker) {
        // Only an explicit selection can confirm a displayed fallback before the next completed turn.
        boolean confirmed = fromPicker && current.restoredWithoutChoice;
        if (!confirmed && Objects.equals(choice, current.choice)) return;
        if (confirmed || current.choice != null) {
            current.touch();
            current.restoredWithoutChoice = false;
        }
        current.choice = choice;
        // Merely showing the current account default does not replace a missing preference.
        if (!current.restoredWithoutChoice) remember(current);
    }

    String draft() { return current.draft; }
    boolean example() { return current.example; }
    void markExample() { current.example = true; }

    boolean changedFocus() {
        if (current.draft.isEmpty() || current.attachments.busy()) return false;
        var focus = current.attachments.focus();
        if (Objects.equals(current.draftFocus, focus)) return false;
        current.draftFocus = focus;
        return true;
    }

    void draft(String text) {
        current.draft(text);
        if (!running(current.id) && blankDraft(text) && !current.recovery.isEmpty()) {
            current.recovery = "";
            remember(current);
        }
    }

    boolean hasSavedDraft(int id) {
        return threads.stream().anyMatch(t -> t.id == id && !t.recovery.isEmpty());
    }

    // Keystrokes stay in memory. Save only an explicit local draft or a submitted text-only stream.
    boolean saveDraft() {
        if (store == null || !store.writable() || current.temporary || running(current.id) || current.attachments.privateContent()
                || !current.gaps.isEmpty() || !safe(current.draft)) return false;
        current.recovery = current.draft;
        remember(current);
        return true;
    }

    StudioChatStore saveQueueDraft() { return saveDraft() ? store : null; }

    void checkpoint(Object ticket, String text) {
        var pending = request(ticket);
        if (pending == null || pending.thread.temporary) return;
        var thread = pending.thread;
        String next = thread.gaps.isEmpty() && safe(text) ? text : "";
        if (next.equals(thread.recovery)) return;
        thread.recovery = next;
        remember(thread);
    }

    void restoreDraft(Object ticket, String text) {
        var pending = request(ticket);
        if (pending != null && blankDraft(pending.thread.draft)) pending.thread.draft(text);
    }

    List<Turn> turns() { return current.turns; }
    List<Turn> context() { return current.context; }

    Binding binding() { return current.binding; }
    Instant startedAt() { return current.startedAt; }

    boolean canRestore(ResearchSession room) {
        var account = selected(room);
        return current.binding != null && current.includeHistory && !current.temporary && current.gaps.isEmpty()
                && !running(current.id) && !current.attachments.privateContent() && !current.attachments.busy()
                && account != null && current.knownTo(account)
                && StudioChatArchive.recipient(account.id()).equals(current.recipient);
    }

    /** Rollback always opens a separate branch. The original transcript and its draft remain intact. */
    void branch(int keep, Instant startedAt, Binding binding) {
        var from = current;
        if (running(from.id) || keep < 0 || keep >= from.turns.size()
                || binding != null && (from.binding == null || !from.gaps.isEmpty() || from.temporary))
            throw new IllegalStateException();
        create();
        current.startedAt = current.updatedAt = startedAt;
        current.temporary = from.temporary;
        current.choice = from.choice;
        current.restoredWithoutChoice = from.restoredWithoutChoice;
        current.autoSearch = from.autoSearch;
        current.includeHistory = from.includeHistory;
        int retained = 0;
        for (int index = 0; index < keep; index++) {
            if (from.gaps.contains(retained)) current.gap();
            var pair = from.turns.get(index);
            // New instances keep the transcript's append-only snapshot identity local to this branch.
            current.append(new Turn(pair.question(), pair.answer()), from.sourcesByTurn.get(index),
                    from.timesByTurn.get(index));
            if (!from.privatePairs.get(index)) retained++;
            var events = from.completedActivity.get(index);
            current.completedActivity.add(events);
            if (!events.isEmpty()) current.activities.put(index, StudioChatActivity.Log.restore(events));
        }
        if (from.gaps.contains(retained)) current.gap();
        if (from.gaps.isEmpty()) {
            current.recipient = from.recipient;
            current.lastLogin = from.lastLogin;
            current.binding = binding;
        }
        // Drafts and attachment grants belong to the old conversation. Only copy the selected question.
        var question = from.turns.get(keep).question();
        if (safe(question)) current.draft(question);
        if (binding != null && keep == 0) current.recovery = current.draft;
        remember(current);
    }

    StudioChatActivity.Log activity(int index) { return current.activities.get(index); }

    StudioChatActivity.Log activityFor(Object ticket) {
        var pending = request(ticket);
        return pending == null ? null : pending.thread.activities.get(pending.thread.turns.size());
    }

    void activity(Object ticket, String action, String detail) {
        var pending = request(ticket);
        if (pending == null) return;
        var thread = pending.thread;
        thread.activities.computeIfAbsent(thread.turns.size(), _ -> new StudioChatActivity.Log()).add(action, detail);
    }

    TurnTimes times(int index) {
        var times = current.timesByTurn;
        var pending = active.get(current.id);
        if (index == times.size() && pending != null) return pending.times;
        return index < 0 || index >= times.size() ? TurnTimes.UNKNOWN : times.get(index);
    }

    List<String> sources(int turnIndex) {
        var sources = current.sourcesByTurn;
        return turnIndex < 0 || turnIndex >= sources.size() ? List.of() : sources.get(turnIndex).pages();
    }

    Set<String> openedPages(int turnIndex) {
        var sources = current.sourcesByTurn;
        return turnIndex < 0 || turnIndex >= sources.size() ? Set.of() : sources.get(turnIndex).opened();
    }

    boolean searched(int turnIndex) {
        var sources = current.sourcesByTurn;
        return turnIndex >= 0 && turnIndex < sources.size() && sources.get(turnIndex).searched();
    }

    /** The ticket carries no text and cannot be forged by repeating a question. */
    Object begin(ResearchSession s, String text) {
        if (!available(s) || running(current.id) || !safe(text)) {
            throw new IllegalStateException("请核对当前账号、对话和消息内容。");
        }
        current.touch();
        if (current.turns.isEmpty()) current.firstQuestion(text);
        current.activities.remove(current.turns.size());
        var pending = new Pending(current, text);
        active.put(current.id, pending);
        return pending.ticket;
    }

    private Pending request(Object ticket) {
        if (!(ticket instanceof Ticket key)) return null;
        var pending = active.get(key.id);
        return pending != null && pending.ticket == key ? pending : null;
    }

    void appendQuestion(Object ticket, String text) {
        var pending = request(ticket);
        if (pending != null && safe(text)) pending.question += "\n\n" + text;
    }

    void returnToDraft(Object ticket, String text) {
        var pending = request(ticket);
        if (pending == null) return;
        var thread = pending.thread;
        thread.draft(text + (blankDraft(thread.draft) ? "" : "\n\n" + thread.draft));
    }

    void returnToDraft(int id, String text) {
        for (var thread : threads) if (thread.id == id) {
            thread.draft(text + (blankDraft(thread.draft) ? "" : "\n\n" + thread.draft));
            return;
        }
    }

    boolean pending(Object ticket) { return request(ticket) != null; }
    boolean running(int id) { return active.containsKey(id); }
    boolean anyRunning() { return !active.isEmpty(); }

    /** Record only the first public answer text, never search or tool progress. */
    void firstReply(Object ticket) {
        var pending = request(ticket);
        if (pending != null && pending.times.answeredAt() == null)
            pending.times = new TurnTimes(pending.times.askedAt(), Instant.now());
    }

    void searchCompleted(Object ticket, boolean completed) {
        var pending = request(ticket);
        if (pending == null) return;
        pending.searched = completed;
        if (!completed) pending.opened = Set.of();
    }

    void openedPages(Object ticket, List<String> pages) {
        var pending = request(ticket);
        if (pending != null) pending.opened = Set.copyOf(pages);
    }

    /** Call only with the final reply, never a streaming preview. */
    boolean completed(ResearchSession s, Object ticket, String answer) {
        return completed(s, ticket, answer, List.of());
    }

    boolean completed(ResearchSession s, Object ticket, String answer, List<String> sources) {
        return completed(s, ticket, answer, sources, false);
    }

    boolean completed(ResearchSession s, Object ticket, String answer, List<String> sources, boolean finishActivity) {
        return completed(s, ticket, answer, sources, finishActivity, "");
    }

    boolean completed(ResearchSession s, Object ticket, String answer, List<String> sources,
                      boolean finishActivity, String remaining) {
        return completed(s, ticket, answer, sources, finishActivity, remaining, null);
    }

    boolean completed(ResearchSession s, Object ticket, String answer, List<String> sources,
                      boolean finishActivity, String remaining, Binding binding) {
        var selected = selected(s);
        sync(selected);
        var pending = request(ticket);
        if (pending == null) return false;
        if (answer == null || answer.isBlank()) {
            restoreDraft(ticket, pending.question);
            cancel(ticket);
            return false;
        }
        firstReply(ticket); // A non-streamed answer may arrive only with the final response.
        var thread = pending.thread;
        boolean searched = pending.searched || !sources.isEmpty();
        // Keep only evidence attached to a visible URL in the same final response.
        var opened = sources.stream().filter(pending.opened::contains).collect(java.util.stream.Collectors.toSet());
        // A turn sent with history off shares only its own pair. Earlier turns may still
        // need consent when history is turned back on, however long ago they were sent.
        boolean shared = pending.sentHistory || thread.knownTo(selected);
        var log = thread.activities.get(thread.turns.size());
        thread.append(new Turn(pending.question, answer), new Sources(sources, searched, opened), pending.times);
        if (finishActivity && log != null) log.add("完成", "已收到完整回复");
        thread.completedActivity.add(log == null || thread.temporary || thread.privatePairs.get(thread.turns.size() - 1)
                ? List.of() : log.archive());
        active.remove(thread.id);
        thread.recovery = thread.gaps.isEmpty() && safe(remaining) ? remaining : "";
        thread.lastLogin = login;
        thread.restoredWithoutChoice = false;
        thread.recipient = shared && !thread.context.isEmpty() ? StudioChatArchive.recipient(selected.id()) : null;
        thread.binding = pending.sentHistory && !thread.temporary && thread.gaps.isEmpty()
                && thread.recipient != null && !thread.attachments.privateContent() ? binding : null;
        remember(thread);
        return true;
    }

    void cancel() {
        var pending = active.get(current.id);
        if (pending != null) cancel(pending.ticket);
    }

    void cancel(Object ticket) {
        var pending = request(ticket);
        if (pending == null) return;
        var thread = pending.thread;
        active.remove(thread.id);
        if (thread.turns.isEmpty()) thread.title = null;
        if (thread != current && !thread.inHistory()) threads.remove(thread);
        threadInfo = null;
    }

    private void cancelAll() {
        for (var pending : List.copyOf(active.values())) {
            restoreDraft(pending.ticket, pending.question);
            cancel(pending.ticket);
        }
    }

    static boolean safe(String text) {
        if (text == null || text.isBlank()) return false;
        var operators = MATH_OPERATORS.matcher(text);
        // Invisible multiplication etc. must not hide a credential inside or between words.
        if (operators.find()) return safeView(operators.replaceAll("")) && safeView(operators.replaceAll(" "));
        return safeView(text);
    }

    private static boolean safeView(String text) {
        text = Normalizer.normalize(text, Normalizer.Form.NFKC);
        if (text.isBlank() || RESTRICTED.matcher(text).find() || PERSONAL.matcher(text).find()) return false;
        // Formatting changes are confined to the privacy scan. Both transports get the original text.
        if (text.contains(":\\")) text = MAPPING.matcher(text).replaceAll("$1 ");
        if (text.contains("\\\\")) {
            if (MIXED_UNC.matcher(text).find()) return false;
            text = TEX_ROWS.matcher(text).replaceAll(m -> Matcher.quoteReplacement(m.group().replace("\\\\", "\\ \\")));
        }
        if (PRIVATE_DATA.matcher(text).find()) return false;
        try {
            OutboundMaterial.check(text, true);
            return true;
        } catch (IOException sensitive) {
            return false;
        }
    }
}
