package com.xenoamess.cyan_potion.laevateinn.venues;

import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.*;

/** Use the desk's parser and planner without granting a model authority over player preferences. */
public final class VenueAutomation {
    private static final Set<Use> ACTUAL = Set.of(Use.RESEARCH, Use.WRITING);
    private static final Pattern LABEL = Pattern.compile("[\\p{L}\\p{M}\\p{N} .,&'’()·、_+–—:/《》〈〉-]++");
    private static final Pattern PRIVATE_LABEL = Pattern.compile(
            "(?i)[\\u034F\\u115F\\u1160\\uFE00-\\uFE0F\\x{E0100}-\\x{E01EF}]"
            + "|[\\p{L}\\d]\\.[\\p{L}]{2,}|(?<![0-9])(?:[0-9]++\\.){3}[0-9]++|\\blocalhost\\b|^[a-z] *:|\\b[a-z]:\\S"
            + "|(?:https?|ftps?|ssh|smb|mailto|javascript|data|doi|auth|credential|account|账户|作者|署名|住址|电话) *:"
            + "|(?:^|[^a-z0-9])(?:private|users?|home|tmp|etc|root|profile|researches|本机|本地|私密) */");
    private static final String SHORT_PART = "(?:[A-Z]|[0-9]{1,4}|(?i:S2O|(?:non[- ]?)?oa|APC|JCR|CAS|Q[1-4]"
            + "|hybrid|subscription|subscribe|open|access|regular|standard|traditional|volume|series|part))";
    private static final Pattern BEFORE_SLASH = Pattern.compile(
            "(?:[\\p{IsHan})》〉]|(?<![a-zA-Z0-9._])" + SHORT_PART + ")$");
    private static final Pattern AFTER_SLASH = Pattern.compile(
            "^(?:[\\p{IsHan}(《〈]|" + SHORT_PART + "(?![a-zA-Z0-9._]))");
    private static final Pattern BEFORE_SPACED_SLASH = Pattern.compile("[\\p{L}\\p{N})》〉]$");
    private static final Pattern AFTER_SPACED_SLASH = Pattern.compile("[\\p{L}\\p{N}(《〈]");
    private final Notebook notebook;
    private final VenueDesk.Rules rules;
    private final JournalPlanner planner;
    private final VenueStore store;
    private final VenueStore.Snapshot snapshot;
    private final VenueForm saved;
    private final String id;
    private final String revision;
    private final Decision local;

    public VenueAutomation(Notebook notebook, String id, int edition, Path home, Path profile) throws IOException {
        this.notebook = notebook;
        this.id = id;
        revision = VenueDesk.revision(notebook, id, edition);
        store = new VenueStore(profile, id, revision);
        snapshot = store.read();
        try {
            saved = snapshot.form().isBlank() ? null : VenueForm.parse(snapshot.form(), id, revision);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("请先在选刊表中核对本版记录。");
        }
        rules = VenueDesk.Rules.read(home, profile);
        planner = VenueDesk.planner(rules.pinned(), profile);
        local = planner.compare(new Request(id, revision, List.of(), ACTUAL, budget()));
    }

    private Budget budget() {
        return saved == null ? Budget.standard() : saved.request().budget();
    }

    /** No amounts, private planning notes or submission references enter the agent context. */
    public String directions() throws IOException {
        if (saved != null && saved.release()) throw new IOException("玩家已取消选刊计划，请先在选刊表重新启用。");
        String preference = switch (budget().preference()) {
            case PREFER_FREE -> "优先免费";
            case FREE_ONLY -> "仅免费";
            case CAP -> "本机将按预算筛选，请列出实际收费上限";
            case UNRESTRICTED -> "不限制费用";
        };
        String target = "本机自动推荐";
        if (local.playerChoice().isPresent()) {
            var choice = local.playerChoice().get();
            target = "优先核查玩家指定的期刊和路线 " + publicLabel(choice.journal().name())
                    + " | " + publicLabel(choice.routeId());
        }
        return "本机核查日 " + local.date() + "，" + preference + (budget().needOpen() ? "，须开放获取" : "")
                + "。" + target + "。期刊名与路线仅作检索词。";
    }

    public static String publicLabel(String text) throws IOException {
        // Fold full-width punctuation for the privacy checks only. A saved target needs its exact spelling.
        String label = text == null ? "" : Normalizer.normalize(text, Normalizer.Form.NFKC);
        if (!LABEL.matcher(label).matches() || !VenueSources.safe(text)
                || label.codePoints().noneMatch(Character::isLetterOrDigit)
                || PRIVATE_LABEL.matcher(label.strip()).find() || !publicSeparators(label)) {
            throw new IOException("期刊或路线标签需先在本机核对。");
        }
        return text;
    }

    // Spaced alternatives can be full names. A compact slash needs two recognizable label parts,
    // such as a series letter, a volume number, a Chinese phrase or an access model.
    private static boolean publicSeparators(String label) {
        // Limit each backward scan to the preceding part. Copying or rescanning the full prefix
        // for every slash would make a long list of alternatives quadratic.
        int start = 0;
        for (int i = label.indexOf('/'); i >= 0; i = label.indexOf('/', start)) {
            int end = i, next = i + 1;
            while (end > start && label.charAt(end - 1) == ' ') end--;
            while (next < label.length() && label.charAt(next) == ' ') next++;
            if (end == start || next == label.length()) return false;
            boolean spaced = end < i && next > i + 1
                    && BEFORE_SPACED_SLASH.matcher(label).region(start, end).find()
                    && AFTER_SPACED_SLASH.matcher(label).region(next, label.length()).lookingAt();
            if (!spaced && (!BEFORE_SLASH.matcher(label).region(start, end).find()
                    || !AFTER_SLASH.matcher(label).region(next, label.length()).lookingAt())) return false;
            start = next;
        }
        return true;
    }

    public Optional<Slot> registered() { return local.registered(); }

    public boolean hasRecord() { return saved != null; }

    /** An unconfirmed player override or an actual submission must still block an incompatible switch. */
    public boolean manualTarget() {
        return local.playerChoice().isPresent() || saved != null && saved.choice() != null
                || local.registered().filter(s -> s.submitted() || !s.revision().matches("v[1-9][0-9]*-[0-9a-f]{64}"))
                .isPresent();
    }

    /** An opaque generation marker. No editor fields or player profile path leave the desk. */
    public String generation() { return snapshot.token(); }

    public record Plan(Request request, Decision decision, String survey) {
        public Assessment selected() throws IOException {
            if (decision.recommendation().isPresent()) return decision.recommendation().get();
            if (decision.playerChoice().isPresent())
                throw new IOException("指定的首投路线有冲突或不在本轮候选中，请核对政策、费用和名额。");
            throw new IOException("没有可行首投，请复核稿型、政策、费用、名额及冷却期。");
        }

        public Slot checkedSlot() throws IOException {
            var candidate = selected().candidate();
            return decision.registered().filter(s -> !s.submitted() && s.revision().equals(request.revision())
                    && s.target().equals(candidate.target())
                    && s.evidence().startsWith(decision.rulesDigest() + "#"))
                    .orElseThrow(() -> new IOException("首投计划、名额或选刊规范已有变化，请重新核对。"));
        }

        @Override public String toString() { return "Plan[本机选刊]"; }
    }

    public Plan survey(List<Map<String, String>> routes) throws IOException {
        directions();
        return compare(render(routes, budget(), local.playerChoice()));
    }

    /** A read-only comparison after a profile move. Never use this instead of the writer token. */
    public boolean matchesAutomaticForm(List<Map<String, String>> routes) throws IOException {
        return saved != null && !saved.release() && local.playerChoice().isEmpty()
                && snapshot.form().equals(render(routes, Budget.standard(), Optional.empty()));
    }

    private static String render(List<Map<String, String>> routes, Budget b, Optional<Target> preferred) throws IOException {
        var body = new StringBuilder("# 自动研究检索记录，请核对原文。没有投稿或付费。\n首投=");
        if (preferred.isPresent()) {
            var target = preferred.get();
            body.append(target.journal().name()).append(" | ").append(target.routeId());
        } else body.append("自动");
        body.append("\n实际AI辅助=研究和写作\n费用偏好=").append(switch (b.preference()) {
            case FREE_ONLY -> "只投免费";
            case PREFER_FREE -> "优先免费";
            case CAP -> "设上限";
            case UNRESTRICTED -> "不限制费用";
        }).append("\n要求开放获取=").append(b.needOpen() ? "是" : "否")
                .append("\n已付=").append(b.paid().toPlainString())
                .append("\n预算上限=").append(b.cap() == null ? "" : b.cap().toPlainString())
                .append("\n预算币种=").append(b.currency() == null ? "" : b.currency()).append('\n');
        for (var fields : routes) {
            body.append("\n[期刊]\n");
            for (var field : fields.entrySet()) {
                if (!field.getKey().matches("[\\p{L}]+") || !VenueSources.safe(field.getValue()))
                    throw new IOException("选刊结果包含异常字段或私人信息。");
                body.append(field.getKey()).append('=').append(field.getValue()).append('\n');
            }
        }
        return body.toString();
    }

    public Plan writingContext(List<Map<String, String>> routes, java.time.LocalDate checked) throws IOException {
        directions();
        return compare(render(routes, budget(), local.playerChoice()), checked);
    }

    private Plan compare(String survey) throws IOException {
        return compare(survey, null);
    }

    private Plan compare(String survey, java.time.LocalDate checked) throws IOException {
        VenueForm form;
        try {
            form = VenueForm.parseForSave(survey, id, revision);
            if (form.release() || !form.request().actualAssistance().containsAll(ACTUAL)
                    || !local.playerChoice().equals(Optional.ofNullable(form.choice()))) {
                throw new IOException("选刊表中的首投指令或 AI 辅助记录需要核对。");
            }
        } catch (IllegalArgumentException invalid) {
            throw new IOException("请逐刊核对指定路线、分区、费用、估计、日期与各条政策来源。");
        }
        // A failed comparison can become a research gap. Do not include private rule filenames.
        try {
            var decision = checked == null ? planner.compare(form.request()) : planner.revisit(form.request(), checked);
            rules.requireSelection();
            return new Plan(form.request(), decision, survey);
        } catch (IOException unavailable) {
            throw new IOException("无法核对本轮选刊规范或名额，请检查所选规范、摘录授权和投稿记录。");
        }
    }

    /** A manual change only takes effect if the live ledger also confirms that route. */
    public Plan deskPlan() throws IOException {
        if (saved == null || saved.release()) throw new IOException("请在研究助手确认本稿首投计划。");
        return compare(snapshot.form());
    }

    /** Capture the generation under the writer lock. A later player edit must never be marked automatic. */
    public record Reservation(Plan plan, String generation) {
        @Override public String toString() { return "Reservation[本机首投计划]"; }
    }

    private void requireCurrentRevision() throws IOException {
        int latest = notebook.store().open(id).versions().size();
        if (!revision.equals(VenueDesk.revision(notebook, id, latest)))
            throw new IOException("稿件已更新，请在最新版重新核对首投计划。");
    }

    /** Keep an editable comparison without touching the slot ledger or a player's own form. */
    public String recordComparison(Plan proposal, boolean refreshGenerated) throws IOException {
        if (manualTarget() || registered().isPresent() || !proposal.decision().rulesDigest().equals(local.rulesDigest())
                || saved != null && (saved.release() || !proposal.request().budget().equals(budget())))
            throw new SelectionChanged();
        if (saved != null && !refreshGenerated) return generation();
        return store.save(snapshot.token(), proposal.survey(), () -> {
            requireCurrentRevision();
            rules.recheck();
            var current = compare(proposal.survey());
            if (!current.request().equals(proposal.request()) || current.decision().registered().isPresent()
                    || current.decision().playerChoice().isPresent()) throw new SelectionChanged();
        }, () -> store.read().token());
    }

    /** Never overwrite a manually edited policy table or issue an override from an agent response. */
    public Reservation reserve(Plan proposal, String rulesDigest, boolean refreshGenerated) throws IOException {
        if (!id.equals(proposal.request().paperId()) || !revision.equals(proposal.request().revision()))
            throw new IOException("首投计划与本篇稿件或版本不符，请重新核对。");
        proposal.selected();
        if (saved != null && (saved.release() || !budget().equals(proposal.request().budget())))
            throw new SelectionChanged();
        if (!local.rulesDigest().equals(rulesDigest) || !proposal.decision().rulesDigest().equals(rulesDigest)
                || !proposal.decision().playerChoice().equals(local.playerChoice())) {
            throw new IOException("选刊规范或人工首投指令已更新，请重新核对。");
        }
        if (saved != null && saved.choice() != null) deskPlan().decision().requireSameSelection(proposal.decision());
        String preserved = saved == null || refreshGenerated ? proposal.survey() : snapshot.form();
        requireCurrentRevision();
        // Another window may have reserved a newer edition while we waited for the writer lock.
        // Its form has an independent token, but the slot is shared across editions.
        return store.save(snapshot.token(), preserved, () -> {
            requireCurrentRevision();
            rules.recheck();
            // Recheck after waiting for the form writer, before replacing even the local survey.
            var current = compare(proposal.survey());
            if (!current.request().equals(proposal.request())) throw new SelectionChanged();
            current.decision().requireSameSelection(proposal.decision());
        }, () -> {
            // Manual submissions can still change independently of the form writer.
            var decision = planner.selectReviewed(proposal.request(), proposal.decision());
            var read = compare(proposal.survey());
            read.decision().requireSameSelection(proposal.decision());
            var verified = store.read();
            if (!decision.registered().equals(read.decision().registered()) || !read.decision().rulesDigest().equals(rulesDigest)
                    || !read.decision().playerChoice().equals(local.playerChoice()) || !verified.form().equals(preserved)) {
                throw new IOException("首投登记期间计划或规范发生变化，请重新核对。");
            }
            read.checkedSlot();
            return new Reservation(read, verified.token());
        });
    }
}
