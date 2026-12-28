package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Native confirmation for one transmission. The local index remembers only scope and registration IDs. */
final class StudioConsent {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern PAPER = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private static final Pattern SCOPE = Pattern.compile(PAPER.pattern() + "|paper:topics");
    private static final Object WRITERS = new Object();
    private final Path file;
    private final AtomicLong ticket = new AtomicLong();

    StudioConsent(Path profile) {
        file = profile.toAbsolutePath().normalize().resolve("send-accounts.json");
    }

    void request(ResearchSession s, String scope, String dialogTitle, String payload, ResearchSession.Edit onApproved)
            throws IOException {
        request(s, s::edit, scope, dialogTitle, payload, onApproved);
    }

    void request(ResearchSession s, Dialog dialog, String scope, String dialogTitle, String payload, ResearchSession.Edit onApproved)
            throws IOException {
        String key = scopeKey(s.screen, scope);
        String title = "topics".equals(key) ? "选题方向、各领域目标数 · " + dialogTitle
                : s.run == null ? dialogTitle : "第 " + s.run.step() + " 步 · " + dialogTitle;
        request(() -> StudioAccounts.approvalBlock(s.advisor, false).isEmpty() ? s.advisor.profiles() : List.of(),
                dialog, s.review("改用新账号", true), text -> s.message = text, key, title, payload, onApproved);
    }

    // "topics" is a valid PaperStore ID. A colon cannot occur in any real paper ID.
    static String scopeKey(ResearchSession.Screen screen, String scope) {
        boolean paper = screen == ResearchSession.Screen.DESK || screen == ResearchSession.Screen.RESEARCH;
        return paper && "topics".equals(scope) ? "paper:topics" : scope;
    }

    private static String paperScope(String paperId) throws IOException {
        if (paperId == null || !PAPER.matcher(paperId).matches()) throw new IOException("论文编号无效。");
        return scopeKey(ResearchSession.Screen.RESEARCH, paperId);
    }

    UUID binding(String paperId) throws IOException {
        String key = paperScope(paperId);
        String owner = read().path(key).textValue();
        return owner == null ? null : UUID.fromString(owner);
    }

    @FunctionalInterface
    interface Transfer {
        void start() throws IOException;
    }

    // The player has confirmed a new delegation. Only schedule it here, while the binding is locked.
    void handoff(String paperId, UUID prior, Profile target, Supplier<List<Profile>> accounts, Transfer action)
            throws IOException {
        long approval = ticket.incrementAndGet();
        String key = paperScope(paperId);
        if (prior == null || target == null || target.id() == null || prior.equals(target.id())) {
            throw new IOException("请核对论文原关联和接手账号。");
        }
        String owner = target.id().toString();
        withIndex(index -> {
            if (!prior.toString().equals(index.path(key).textValue())) {
                throw new IOException("论文的账号关联已变化，请重新预览。");
            }
            checkHandoff(approval, target, accounts, index);
            var next = index.deepCopy().put(key, owner);
            save(next);
            try {
                checkHandoff(approval, target, accounts, next);
                action.start();
            } catch (IOException | RuntimeException | Error failure) {
                try {
                    var latest = read();
                    if (owner.equals(latest.path(key).textValue())) save(latest.put(key, prior.toString()));
                } catch (IOException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        });
    }

    private void checkHandoff(long approval, Profile target, Supplier<List<Profile>> accounts, ObjectNode expected)
            throws IOException {
        if (!StudioAccountActions.sameProfile(previewAccount(accounts.get()), target)
                || !expected.equals(read()) || ticket.get() != approval) {
            throw new IOException("论文关联或接手账号已变化，请重新预览。");
        }
    }

    @FunctionalInterface
    interface Dialog {
        void show(String title, String initial, ResearchSession.Edit accepted);
    }

    // The caller derives the stable paper IDs from unopened cards and rechecks those cards at handoff.
    void requestBatch(Supplier<List<Profile>> accounts, Dialog dialog, Consumer<String> status,
                      List<String> scopes, String payload, ResearchSession.Edit onApproved) throws IOException {
        long preview = ticket.incrementAndGet();
        if (scopes == null || scopes.isEmpty() || scopes.size() > 100 || payload == null || payload.isBlank()) {
            throw new IOException("请核对 1 至 100 篇新论文及本次委托内容。");
        }
        var batch = new ArrayList<>(scopes);
        if (batch.stream().anyMatch(id -> !paperId(id)) || batch.stream().distinct().count() != batch.size()) {
            throw new IOException("批量委托的论文编号无效或重复。");
        }
        Profile selected = previewAccount(accounts.get(), status);
        if (selected == null) return;
        String owner = selected.id().toString();
        if (!compatible(read(), batch, owner, status)) return;
        String title = "仅本次 · 批量自动研究 " + batch.size() + " 篇 · 账号「" + selected.alias() + "」\n"
                + StudioBudget.RESEARCH_COST;
        dialog.show(title, payload, approved -> {
            long confirmation = preview + 1;
            if (!ticket.compareAndSet(preview, confirmation)) return;
            if (!payload.equals(approved)) {
                status.accept("批量委托内容已修改，请重新预览。未发送。");
                return;
            }
            withIndex(index -> {
                if (ticket.get() != confirmation || !compatible(index, batch, owner, status)
                        || !sameLogin(accounts, selected, status)) return;
                boolean changed = batch.stream().anyMatch(id -> !index.has(id));
                if (changed) {
                    var next = index.deepCopy();
                    batch.forEach(id -> next.put(id, owner));
                    save(next);
                }
                boolean accepted = false;
                try {
                    accepted = sameLogin(accounts, selected, status)
                            && ticket.compareAndSet(confirmation, confirmation + 1);
                } finally {
                    if (changed && !accepted) restore(index);
                }
                if (accepted) onApproved.accept(payload);
            });
        });
    }

    private static boolean paperId(String id) {
        if (id == null || id.length() != 36) return false;
        try {
            return UUID.fromString(id).toString().equals(id);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean compatible(ObjectNode index, List<String> batch, String owner, Consumer<String> status) {
        for (String id : batch) {
            if (index.has(id) && !owner.equals(index.get(id).textValue())) {
                status.accept("部分题卡已关联其他账号，未发送。换号请逐篇复核，在思维池点「写论文」，再到「研究记录 → 自动研究」确认。");
                return false;
            }
        }
        return true;
    }

    private static boolean sameLogin(Supplier<List<Profile>> accounts, Profile expected, Consumer<String> status) {
        Profile active = current(accounts.get());
        // A meter update can arrive during the dialog without changing the approved login.
        if (active != null && StudioAccountActions.sameProfile(active, expected)) return true;
        status.accept("当前账号或授权状态已变化，请重新预览。未发送。");
        return false;
    }

    void request(Supplier<List<Profile>> accounts, Dialog dialog, Consumer<String> status, String scope,
                 String dialogTitle, String payload, ResearchSession.Edit onApproved) throws IOException {
        request(accounts, dialog, dialog, status, scope, dialogTitle, payload, onApproved);
    }

    private void request(Supplier<List<Profile>> accounts, Dialog dialog, Dialog rebind, Consumer<String> status,
                         String scope, String dialogTitle, String payload, ResearchSession.Edit onApproved) throws IOException {
        long preview = ticket.incrementAndGet();
        if (scope == null || !SCOPE.matcher(scope).matches()) throw new IOException("发送范围无效。");
        Profile selected = previewAccount(accounts.get(), status);
        if (selected == null) return;
        UUID owner = selected.id();
        String alias = selected.alias();
        String previous = read().path(scope).textValue();
        String description = dialogTitle + " · 可能消耗 ChatGPT 方案用量";
        dialog.show("仅本次 · 账号「" + alias + "」 · " + description, payload, approved -> {
            long confirmation = preview + 1;
            if (!ticket.compareAndSet(preview, confirmation)) return;
            if (!sameLogin(accounts, selected, status)) return;
            boolean topics = scope.equals("topics");
            if (approved.isBlank() || topics && !payload.equals(approved)) {
                status.accept("内容为空或选题清单已改动，请重新预览。未发送。");
                return;
            }
            ResearchSession.Edit submit = value -> {
                long handoff = confirmation + 1;
                if (ticket.compareAndSet(confirmation, handoff)) {
                    submit(handoff, scope, previous, selected, accounts, status, value, onApproved);
                }
            };
            if (previous == null || previous.equals(owner.toString())) {
                submit.accept(approved);
                return;
            }
            String range = topics ? "选题记录" : "这篇论文";
            String notice = range + "当前关联其他账号。\n\n确认后改用「" + alias
                    + "」发送刚核对的内容。仅本次有效。"
                    + "\n\n上一步的发送说明\n" + description
                    + "\n\n本机只记住此范围关联的注册编号。下次发起任务仍须确认。"
                    + "\n取消将保留原关联，不发送本次资料。";
            rebind.show("确认改用新账号发送", notice, answer -> {
                if (notice.equals(answer)) {
                    submit.accept(approved);
                } else if (ticket.compareAndSet(confirmation, confirmation + 1)) {
                    status.accept("确认说明已修改，未发送。");
                }
            });
        });
    }

    // Running work may pin a different registration until the next idle tick. Never switch it here.
    private static Profile current(List<Profile> accounts) {
        int first = StudioAccounts.chatPosition(accounts);
        if (first == 0 || accounts.stream().filter(Profile::selected).count() != 1) return null;
        Profile preferred = accounts.get(first - 1);
        return preferred.selected() ? preferred : null;
    }

    static final class Unavailable extends IOException {
        private static final long serialVersionUID = 1L;

        Unavailable(String message) { super(message); }
    }

    static Profile previewAccount(List<Profile> accounts) throws Unavailable {
        Profile selected = current(accounts);
        if (selected == null) {
            throw new Unavailable(StudioAccounts.chatPosition(accounts) == 0
                    ? "新任务需要已启用、已授权且未暂停的 ChatGPT 账号。请在账号管理中核对。"
                    : "尚未切到新任务首选账号。请等当前任务结束或暂停后重新预览。");
        }
        return selected;
    }

    private static Profile previewAccount(List<Profile> accounts, Consumer<String> status) {
        try {
            return previewAccount(accounts);
        } catch (Unavailable blocked) {
            status.accept(blocked.getMessage());
            return null;
        }
    }

    private ObjectNode read() throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return JSON.createObjectNode();
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !(JSON.readTree(Files.readAllBytes(file)) instanceof ObjectNode index)
                    || index.isEmpty()) throw new IOException();
            for (var item : index.properties()) {
                String id = item.getValue().textValue();
                if (!SCOPE.matcher(item.getKey()).matches() || id == null || !UUID.fromString(id).toString().equals(id)) {
                    throw new IOException();
                }
            }
            return index;
        } catch (IOException | IllegalArgumentException error) {
            throw new IOException("无法核对本机账号关联，未发送。");
        }
    }

    @FunctionalInterface
    private interface IndexAction {
        void apply(ObjectNode index) throws IOException;
    }

    private void withIndex(IndexAction action) throws IOException {
        // The JSON file is replaced on commit. Lock a stable sibling across processes, and serialize
        // JVM-local writers to avoid overlapping FileLocks. Never hold either lock during a dialog.
        synchronized (WRITERS) {
            try (var channel = FileChannel.open(file.resolveSibling("send-accounts.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 var _ = channel.lock()) {
                action.apply(read());
            }
        }
    }

    private void submit(long handoff, String scope, String expected, Profile selected, Supplier<List<Profile>> accounts,
                        Consumer<String> status, String approved, ResearchSession.Edit onApproved) throws IOException {
        withIndex(index -> {
            if (ticket.get() != handoff) return;
            if (!Objects.equals(index.path(scope).textValue(), expected)) {
                status.accept("此范围的账号关联已变化，请重新预览。未发送。");
                return;
            }
            if (!sameLogin(accounts, selected, status) || ticket.get() != handoff) return;
            String owner = selected.id().toString();
            if (!owner.equals(expected)) {
                save(index.deepCopy().put(scope, owner));
                // A re-login or a newer preview can supersede the approval during the write.
                boolean accepted = false;
                try {
                    accepted = sameLogin(accounts, selected, status) && ticket.get() == handoff;
                } finally {
                    if (!accepted) restore(index);
                }
                if (!accepted) return;
            }
            // Serialize the local handoff with the binding, not the asynchronous network request.
            onApproved.accept(approved);
        });
    }

    private void restore(ObjectNode index) throws IOException {
        if (index.isEmpty()) Files.delete(file);
        else save(index);
    }

    private void save(ObjectNode index) throws IOException {
        Path staged = Files.createTempFile(file.getParent(), "send-accounts-", ".tmp");
        try {
            Files.write(staged, JSON.writeValueAsBytes(index), StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
