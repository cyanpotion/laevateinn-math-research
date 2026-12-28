package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;

/** Session preferences only. Resolve on the registration's live catalog without changing its default pin. */
final class StudioModels {
    private static final List<String> STEPS = List.of("选题", "开题", "选刊", "迭代优化", "本机形式化",
            "审计与修稿", "核验参考文献", "梳理经验与上架");
    private static final List<String> TRIAL = List.of("xhigh", "high", "medium", "low");
    private static final Choice LATEST = new Choice("", "xhigh");
    private static final String CHANGED = "账号、模型目录或偏好已变化，请重新打开分步模型设置。";
    private static final String INVALID = "未保存。请保留每一步，填写「继承」「最新」或目录编号和对应强度。";
    // Serialize edits with catalog changes and take each multistep snapshot under the same advisor lock.
    private final Map<UUID, Map<Integer, Choice>> registrations = new HashMap<>();
    private final Map<Paper, Map<Integer, Choice>> papers = new HashMap<>();
    private record Delegation(String id, int firstStep) { }
    private final Map<CompletionStage<?>, Delegation> delegated = new ConcurrentHashMap<>();

    private record Paper(UUID owner, Path library, String id) { }
    private record Settings(Paper key, Account login, Map<Integer, Choice> global, Map<Integer, Choice> local) {
        Choice override(int step) { return local.getOrDefault(step, global.get(step)); }
    }

    // A preview does not bind anything. A new delegation of the same paper owns a different future.
    void track(String id, int firstStep, CompletionStage<?> result) {
        delegated.put(result, new Delegation(id, firstStep));
        result.whenComplete((ignored, failure) -> delegated.remove(result));
    }

    /** A refresh temporarily clears even explicitly pinned models while waiting for the network. */
    boolean allowRefresh(ResearchSession s) {
        if (!s.queue.approvedPapers().isEmpty()) return pauseHint(s, true);
        if (!delegated.isEmpty()) return pauseHint(s, false);
        return true;
    }

    boolean allowDefault(ResearchSession s, ResearchSession.ModelChoice choice) {
        if (!s.queue.active() && delegated.isEmpty()) return true;
        synchronized (s.advisor) {
            try {
                var current = settings(s, "");
                return allowChange(s, current, current.global(), new Choice(choice.slug(), choice.effort()));
            } catch (IOException unavailable) {
                s.message = unavailable.getMessage();
                return false;
            }
        }
    }

    // Compare effective choices, so changes to the draw, unrelated papers, and overridden
    // defaults stay available. Like Snapshot.valid(), compare every step in the approved range.
    private boolean allowChange(ResearchSession s, Settings edit, Map<Integer, Choice> next, Choice nextDefault)
            throws IOException {
        for (String id : s.queue.approvedPapers()) {
            if (affects(s.advisor, new Delegation(id, 1), edit, next, nextDefault)) return pauseHint(s, true);
        }
        for (var grant : delegated.values()) {
            if (affects(s.advisor, grant, edit, next, nextDefault)) return pauseHint(s, false);
        }
        return true;
    }

    private boolean affects(Advisor advisor, Delegation grant, Settings edit, Map<Integer, Choice> next,
                            Choice nextDefault) throws IOException {
        Paper key = edit.key();
        boolean account = key.id().isEmpty();
        if (!account && !key.id().equals(grant.id())) return false;
        var local = account ? papers.getOrDefault(new Paper(key.owner(), key.library(), grant.id()), Map.of())
                : edit.local();
        var nextGlobal = account ? next : edit.global();
        var nextLocal = account ? local : next;
        for (int step = 0; step < STEPS.size(); step++) {
            if (!covers(grant.firstStep(), step)) continue;
            Choice before = local.getOrDefault(step, edit.global().get(step));
            Choice after = nextLocal.getOrDefault(step, nextGlobal.getOrDefault(step, nextDefault));
            if (!Objects.equals(before, after)
                    && !advisor.resolveChoice(before).equals(advisor.resolveChoice(after))) return true;
        }
        return false;
    }

    private static boolean pauseHint(ResearchSession s, boolean queued) {
        s.message = StudioAccountActions.pauseHint(queued, "调整模型设置");
        return false;
    }

    private Settings settings(ResearchSession s, String paperId) throws IOException {
        Profile selected = s.advisor.profiles().stream().filter(Profile::selected)
                .filter(p -> s.advisor.selectedAccount().filter(p.id()::equals).isPresent() && !p.usageLimited())
                .filter(p -> p.identity().filter(Account::planEnabled).isPresent()).findFirst()
                .orElseThrow(() -> new IOException("请先启用已授权的账号，核对方案用量。"));
        var key = new Paper(selected.id(), s.collection.toAbsolutePath().normalize(), paperId == null ? "" : paperId);
        return new Settings(key, selected.identity().orElseThrow(), registrations.getOrDefault(selected.id(), Map.of()),
                papers.getOrDefault(key, Map.of()));
    }

    private static void checkStep(String id, int step) {
        boolean draw = id == null || id.isEmpty();
        if (draw ? step != 0 : id.isBlank() || step < 1 || step >= STEPS.size()) {
            throw new IllegalArgumentException("请核对论文和研究步骤。");
        }
    }

    Choice resolve(ResearchSession s, String paperId, int step) throws IOException {
        checkStep(paperId, step);
        synchronized (s.advisor) {
            return s.advisor.resolveChoice(settings(s, paperId).override(step));
        }
    }

    // ResearchRun.routeRevision revisits proofs after edits in review or reference checking.
    // It returns directly to the editing step, so step 6 never needs a step 5 model.
    private static boolean covers(int firstStep, int step) {
        if (firstStep == 0) return step == 0;
        return step >= firstStep || step == 4 && (firstStep == 5 || firstStep == 6);
    }

    record Snapshot(Paper key, Account login, long grantRevision, int firstStep, Map<Integer, Choice> choices) {
        Snapshot { choices = Map.copyOf(choices); }

        Choice choice(int step) {
            Choice choice = choices.get(step);
            if (choice == null) throw new IllegalArgumentException();
            return choice;
        }

        boolean valid(ResearchSession s) {
            try {
                Snapshot now = s.models.snapshot(s, key.id(), firstStep);
                return login == now.login && equals(now);
            } catch (IOException unavailable) {
                return false;
            }
        }

        @Override public String toString() { return "Model choices for " + choices.size() + " steps"; }
    }

    Snapshot snapshot(ResearchSession s, String paperId, int firstStep) throws IOException {
        checkStep(paperId, firstStep);
        synchronized (s.advisor) {
            // A concurrent Codex usage stop can be acknowledged before the next model check.
            long revision = s.advisor.selectedGrantRevision();
            var settings = settings(s, paperId);
            var choices = new HashMap<Integer, Choice>();
            for (int step = 0; step < STEPS.size(); step++) {
                if (covers(firstStep, step)) choices.put(step, s.advisor.resolveChoice(settings.override(step)));
            }
            if (revision != s.advisor.selectedGrantRevision()) throw new IOException(CHANGED);
            return new Snapshot(settings.key(), settings.login(), revision, firstStep, choices);
        }
    }

    void request(ResearchSession s, boolean paperOnly) {
        if (paperOnly && (s.paper == null || s.kind != Notebook.Kind.NOTES || s.edition != s.paper.versions().size())) {
            s.message = "请先打开本篇最新研究笔记。";
            return;
        }
        String id = paperOnly ? s.paper.id() : "";
        try {
            Form form;
            synchronized (s.advisor) {
                form = form(s, id);
            }
            s.edit(paperOnly ? "本篇分步模型  ·  第 1 到 7 步" : "当前账号的分步模型  ·  第 0 到 7 步",
                    form.template(), value -> save(s, form, value));
        } catch (IOException unavailable) {
            s.message = unavailable.getMessage();
        }
    }

    private void save(ResearchSession s, Form original, String value) {
        var key = original.settings.key();
        synchronized (s.advisor) {
            try {
                Form current = form(s, key.id());
                if (!current.equals(original) || current.settings.login() != original.settings.login()) {
                    s.message = CHANGED;
                    return;
                }
                Map<Integer, Choice> next = original.parse(s.advisor, value);
                if (!allowChange(s, current.settings, next, null)) return;
                if (key.id().isEmpty()) registrations.put(key.owner(), next);
                else if (next.isEmpty()) papers.remove(key);
                else papers.put(key, next);
                s.message = "本次游戏的分步偏好已更新。已授权的模型有变化时，需重新核对委托。";
            } catch (IOException invalid) {
                s.message = invalid.getMessage();
            }
        }
    }

    private Form form(ResearchSession s, String id) throws IOException {
        var current = settings(s, id);
        var catalog = s.advisor.listModels();
        if (catalog.isEmpty()) throw new IOException("请先在研究设置刷新当前账号的模型目录。");
        var preference = new Choice(s.advisor.model(), s.advisor.effort());
        // A visible slug can lose just one effort. Check the same local rules used at dispatch.
        var unavailable = new HashSet<>(current.global().values());
        unavailable.addAll(current.local().values());
        unavailable.add(preference);
        unavailable.add(LATEST);
        unavailable.removeIf(choice -> {
            try {
                s.advisor.resolveChoice(choice);
                return true;
            } catch (Advisor.Notice invalid) {
                return false;
            }
        });
        return new Form(current, catalog, preference, Set.copyOf(unavailable));
    }

    private record Form(Settings settings, List<Model> catalog, Choice preference, Set<Choice> unavailable) {
        int first() { return settings.key().id().isEmpty() ? 0 : 1; }

        String template() {
            var text = new StringBuilder();
            for (int step = first(); step < STEPS.size(); step++) {
                Choice pin = (first() == 0 ? settings.global() : settings.local()).get(step);
                text.append(field(step)).append(label(pin)).append('\n');
            }
            return text.append(guide()).toString();
        }

        private String field(int step) { return step + " " + STEPS.get(step) + "="; }

        private String label(Choice choice) {
            if (choice == null) return "继承";
            if (choice.equals(LATEST)) return unavailable.contains(choice) ? "最新不可用，请重选" : "最新";
            for (int i = 0; i < catalog.size(); i++) {
                if (catalog.get(i).slug().equals(choice.slug())) {
                    return (i + 1) + " " + safe(choice.effort()) + (unavailable.contains(choice) ? " 不可用，请重选" : "");
                }
            }
            return "已下架，请重选";
        }

        private String guide() {
            String example = levels(catalog.getFirst()).getFirst();
            var text = new StringBuilder("\n# 只改等号右侧。填「继承」「最新」或编号和强度，例如 1 ")
                    .append(safe(example)).append("。\n# 最新跟随最新 Astra，固定用 xhigh。仅本次游戏有效。\n");
            if (unavailable.contains(LATEST)) text.append("# 当前不能使用「最新」，请手动选择可用的模型和强度。\n");
            text.append("# 账号默认偏好  ").append(safe(preference.slug())).append(" · ")
                    .append(safe(preference.effort())).append(unavailable.contains(preference) ? "（当前不可用）" : "")
                    .append('\n');
            if (first() == 1) {
                text.append("# 继承当前账号的分步设置，未设的步骤使用账号默认偏好。\n");
                for (int step = 1; step < STEPS.size(); step++) {
                    if (settings.global().containsKey(step)) text.append("# 第 ").append(step).append(" 步继承 ")
                            .append(label(settings.global().get(step))).append('\n');
                }
            } else {
                text.append("# 继承当前账号的默认偏好。单篇另选的步骤优先。\n");
            }
            text.append("# 目录按服务端顺序排列。能否使用以实际请求为准。\n");
            int index = 0;
            for (var m : catalog) {
                text.append("# ").append(++index).append("  ").append(safe(m.displayName())).append("  [")
                        .append(safe(m.slug())).append("]  ").append(m.efforts().isEmpty() ? "未列强度，可试 " : "")
                        .append(safe(String.join(" / ", levels(m)))).append('\n');
            }
            return text.toString();
        }

        private static List<String> levels(Model model) {
            return model.efforts().isEmpty() ? TRIAL : model.efforts();
        }

        // Catalog descriptions must stay on their own line in the editable document.
        private static String safe(String text) {
            return text.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ");
        }

        Map<Integer, Choice> parse(Advisor advisor, String value) throws IOException {
            String text = value.replace("\r\n", "\n").stripTrailing();
            String guide = guide().stripTrailing();
            if (!text.endsWith(guide)) throw new IOException(INVALID);
            var rows = text.substring(0, text.length() - guide.length()).lines().toList();
            if (rows.size() != STEPS.size() - first()) throw new IOException(INVALID);
            var result = new HashMap<Integer, Choice>();
            for (int step = first(); step < STEPS.size(); step++) {
                String row = rows.get(step - first());
                if (!row.startsWith(field(step))) throw new IOException(INVALID);
                String input = row.substring(field(step).length()).strip();
                if (input.equals("继承")) continue;
                Choice choice = input.equals("最新") ? LATEST : numbered(input);
                advisor.resolveChoice(choice);
                result.put(step, choice);
            }
            return Map.copyOf(result);
        }

        private Choice numbered(String input) throws IOException {
            var parts = input.split("\\h+");
            if (parts.length != 2 || !parts[0].matches("[0-9０-９]{1,8}")) throw new IOException(INVALID);
            int index = Integer.parseInt(parts[0]);
            if (index < 1 || index > catalog.size()) throw new IOException(INVALID);
            var model = catalog.get(index - 1);
            if (!levels(model).contains(parts[1])) throw new IOException(INVALID);
            return new Choice(model.slug(), parts[1]);
        }
    }
}
