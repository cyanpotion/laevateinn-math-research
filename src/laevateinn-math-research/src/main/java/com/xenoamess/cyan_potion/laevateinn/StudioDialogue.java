package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth;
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
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Local chat in the game thread. Only completed non-temporary pairs can enter the local chat archive. */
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

    private static final class Pending {
        TurnTimes times = new TurnTimes(Instant.now(), null);
        boolean searched;
        Set<String> opened = Set.of();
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
        boolean temporary;
        StudioChatArchive.Entry saved;
        Instant updatedAt = startedAt;
        Advisor.Choice choice;
        boolean restoredWithoutChoice;
        Login lastLogin;
        int knownSuffix;
        String title = "未发送的草稿";
        String draft = "";
        boolean example;
        StudioChatAttachments.Focus draftFocus;
        double reading = -1;
        boolean includeHistory = true;
        boolean autoSearch = true;
        // Local references follow the visible transcript. Only text pairs enter the replay context.
        final List<Sources> sourcesByTurn = new ArrayList<>();
        final List<TurnTimes> timesByTurn = new ArrayList<>();
        // Tool activity is local to the live conversation, never archived or sent as chat history.
        final java.util.Map<Integer, StudioChatActivity.Log> activities = new java.util.HashMap<>();
        Turn[] entries = new Turn[0];
        List<Turn> turns = List.of();
        List<Turn> context = List.of();
        int replayFrom;

        Conversation(int id) { this.id = id; }

        boolean inHistory() { return !turns.isEmpty() || !blankDraft(draft); }

        void touch() {
            threadInfo = null;
            var now = Instant.now();
            if (now.isAfter(updatedAt)) updatedAt = now;
        }

        void append(Turn turn, Sources sources, TurnTimes times) {
            touch();
            if (turns.isEmpty()) {
                String question = turn.question().strip().replaceAll("\\s+", " ");
                title = question.codePointCount(0, question.length()) <= 40 ? question
                        : question.substring(0, question.offsetByCodePoints(0, 26))
                        + "…" + question.substring(question.offsetByCodePoints(question.length(), -13));
            }
            int index = turns.size();
            if (index == entries.length) entries = Arrays.copyOf(entries, index + (index >> 1) + 1);
            entries[index] = turn;
            sourcesByTurn.add(sources);
            timesByTurn.add(times);
            turns = new TurnSnapshot(entries, index + 1);

            // A private answer stays local. Never splice a follow-up onto a different
            // question across that gap, or make old turns disappear because of their length.
            if (!safe(turn.answer())) replayFrom = turns.size();
            context = replayFrom == 0 ? turns : turns.subList(replayFrom, turns.size());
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
    private boolean sentHistory;
    private Pending pending;
    private String question;

    private StudioChatStore store;

    StudioDialogue() { create(); }

    void attach(Path profile) {
        store = new StudioChatStore(profile);
        for (var entry : store.load()) {
            var thread = new Conversation(++next);
            for (int i = 0; i < entry.turns().size(); i++) {
                thread.append(entry.turns().get(i), entry.sources().get(i), entry.times().get(i));
            }
            thread.startedAt = entry.startedAt();
            thread.updatedAt = entry.updatedAt();
            thread.choice = entry.choice();
            thread.restoredWithoutChoice = entry.choice() == null;
            thread.autoSearch = entry.autoSearch();
            thread.includeHistory = entry.includeHistory();
            thread.saved = entry;
            threads.add(thread);
        }
        // Do not select a previous conversation or inherit an old login on startup.
        if (threads.size() > 1) create();
    }

    String storageNotice() {
        String note = store == null ? "" : store.notice();
        if (!note.isEmpty()) return note;
        if (current.replayFrom != 0 && !current.temporary) return "含隐私的回复及后续内容仅本次可见";
        if (current.restoredWithoutChoice) return "已恢复问答，原模型设置未保存，请核对当前模型和推理强度";
        return current.saved != null && current.saved.choice() == null && current.choice != null
                ? "本段模型设置仅本次可用，问答仍会保存" : "";
    }

    boolean restored() { return current.lastLogin == null && !current.turns.isEmpty(); }
    boolean temporary() { return current.temporary; }

    void toggleTemporary() {
        if (current.turns.isEmpty() && pending == null) {
            current.temporary = !current.temporary;
            threadInfo = null;
        }
    }

    private void remember() {
        if (store == null || current.temporary || current.turns.isEmpty() || current.replayFrom != 0) return;
        var choice = current.restoredWithoutChoice ? null : StudioChatArchive.preference(current.choice);
        current.saved = new StudioChatArchive.Entry(current.startedAt, current.updatedAt, choice,
                current.includeHistory, current.autoSearch, current.turns, current.sourcesByTurn, current.timesByTurn);
        save();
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
        if (selected != null && selected.usageLimited()) cancel();
        if (login != null && login.matches(selected)) return false;
        boolean changed = login != null;
        cancel();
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
        return selected != null && (current.lastLogin == null || !current.lastLogin.matches(selected)
                || current.knownSuffix < current.context.size());
    }

    void clear() {
        if (store != null) store.close();
        store = null;
        login = null;
        threads.clear();
        threadInfo = null;
        current = null;
        create();
    }

    int threadCount() { return threads.size() - (current.inHistory() ? 0 : 1); }

    // Only the active input may be empty. Leaving it discards its local settings.
    private void leaveCurrent() {
        cancel();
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
        cancel();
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
                    .map(t -> new ThreadInfo(t.id, t.title, t.startedAt, t.updatedAt, t.temporary, t.turns.isEmpty())).toList();
        }
        return threadInfo;
    }

    /** The history picker exposes titles even when the selected conversation is blank. */
    boolean hasPrivateContent() {
        return current.attachments.privateContent() || threads.size() > 1 || !current.draft.isEmpty() || !current.turns.isEmpty();
    }

    boolean includeHistory() { return current.includeHistory; }
    void toggleHistory() {
        current.includeHistory = !current.includeHistory;
        current.touch();
        remember();
    }

    boolean autoSearch() { return current.autoSearch; }
    void toggleSearch() {
        current.autoSearch = !current.autoSearch;
        current.touch();
        remember();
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
        if (!current.restoredWithoutChoice) remember();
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
        if (!current.draft.equals(Objects.requireNonNull(text))) {
            current.draft = text;
            current.example = false;
            current.draftFocus = text.isEmpty() ? null : current.attachments.focus();
            current.touch();
        }
    }

    List<Turn> turns() { return current.turns; }
    List<Turn> context() { return current.context; }

    StudioChatActivity.Log activity(int index) { return current.activities.get(index); }

    void activity(Object ticket, String action, String detail) {
        if (pending(ticket))
            current.activities.computeIfAbsent(current.turns.size(), _ -> new StudioChatActivity.Log()).add(action, detail);
    }

    TurnTimes times(int index) {
        var times = current.timesByTurn;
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
        if (!available(s) || pending != null || !safe(text)) {
            throw new IllegalStateException("请核对当前账号、对话和消息内容。");
        }
        current.touch();
        sentHistory = current.includeHistory;
        question = text;
        current.activities.remove(current.turns.size());
        pending = new Pending();
        return pending;
    }

    boolean pending(Object ticket) { return ticket != null && ticket == pending; }

    /** Record only the first public answer text, never search or tool progress. */
    void firstReply(Object ticket) {
        if (pending(ticket) && pending.times.answeredAt() == null)
            pending.times = new TurnTimes(pending.times.askedAt(), Instant.now());
    }

    void searchCompleted(Object ticket, boolean completed) {
        if (!pending(ticket)) return;
        pending.searched = completed;
        if (!completed) pending.opened = Set.of();
    }

    void openedPages(Object ticket, List<String> pages) {
        if (pending(ticket)) pending.opened = Set.copyOf(pages);
    }

    /** Call only with the final reply, never a streaming preview. */
    boolean completed(ResearchSession s, Object ticket, String answer) {
        return completed(s, ticket, answer, List.of());
    }

    boolean completed(ResearchSession s, Object ticket, String answer, List<String> sources) {
        var selected = selected(s);
        sync(selected);
        if (!pending(ticket)) return false;
        if (answer == null || answer.isBlank()) {
            cancel();
            return false;
        }
        firstReply(ticket); // A non-streamed answer may arrive only with the final response.
        var times = pending.times;
        boolean included = sentHistory;
        String sent = question;
        boolean searched = pending.searched || !sources.isEmpty();
        // Keep only evidence attached to a visible URL in the same final response.
        var opened = sources.stream().filter(pending.opened::contains).collect(java.util.stream.Collectors.toSet());
        cancel();
        // A turn sent with history off shares only its own pair. Earlier turns may still
        // need consent when history is turned back on, however long ago they were sent.
        int known = current.lastLogin != null && current.lastLogin.matches(selected) ? current.knownSuffix : 0;
        current.append(new Turn(sent, answer), new Sources(sources, searched, opened), times);
        current.lastLogin = login;
        current.restoredWithoutChoice = false;
        current.knownSuffix = included ? current.context.size() : Math.min(known + 1, current.context.size());
        remember();
        return true;
    }

    void cancel() {
        pending = null;
        sentHistory = false;
        question = null;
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
