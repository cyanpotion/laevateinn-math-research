package com.xenoamess.cyan_potion.laevateinn.journal;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Attempt;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Timeline;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Step two, using reviewed local evidence. Supply routes in descending scholarly fit order.
 * The caller verifies what the linked pages say and when the checks expire. This class never
 * fetches a page, submits a manuscript, authorizes a payment or attests a model's assertions.
 */
public final class JournalPlanner {
    /** The three editorial positions in the comparison. */
    public enum Tier { STRETCH, MAIN, BACKUP }
    /** Policies must be looked up independently even for activities the game never performs. */
    public enum Use {
        RESEARCH("AI 辅助研究"), WRITING("AI 辅助写作"), DISCLOSURE("AI 披露"),
        AUTHORSHIP("AI 署名"), AUTOMATIC_SUBMISSION("自动代投");

        private final String label;

        Use(String label) { this.label = label; }
    }
    /** UNKNOWN indicates a documented but inconclusive search. */
    public enum Rule { PERMITTED, PROHIBITED, REQUIRED, UNKNOWN }
    /** A known zero is distinct from an unreported limit or wait. */
    public enum Applicability { APPLIES, DOES_NOT_APPLY, UNKNOWN }
    /** No preference grants permission to pay. */
    public enum Preference { FREE_ONLY, PREFER_FREE, CAP, UNRESTRICTED }

    /** Checked source or negative search record, including the relevant clause and its scope. */
    public record Source(URI link, String finding, LocalDate checked, LocalDate validThrough) {
        public Source {
            if (link == null || !link.isAbsolute() || checked == null
                    || link.getHost() == null || link.getUserInfo() != null
                    || !Set.of("https", "http").contains(link.getScheme())
                    || validThrough != null && validThrough.isBefore(checked)) {
                throw new IllegalArgumentException("无效的选刊来源");
            }
            requireText(finding);
        }

        /** Return null when the source states no expiry. A malformed date still fails parsing. */
        public static LocalDate parseValidThrough(String raw) {
            if (raw == null) return null;
            String value = raw.strip();
            return switch (value) {
                case "", "未注明", "未公布" -> null;
                default -> LocalDate.parse(value);
            };
        }

        /** A missing deadline does not invalidate a survey at midnight. */
        public boolean current(LocalDate today) {
            return !checked.isAfter(today) && (validThrough == null || !validThrough.isBefore(today));
        }

        /** Submission preparation still requires fresh terms when no deadline was published. */
        public boolean checkedForSubmission(LocalDate today) {
            return current(today) && (validThrough != null || checked.equals(today));
        }
    }

    /** Include both print and electronic ISSN when known. */
    public record Journal(String name, Set<String> aliases, Set<String> issns) {
        public Journal {
            normalize(name);
            aliases = Set.copyOf(aliases);
            aliases.forEach(JournalPlanner::normalize);
            issns = Set.copyOf(issns);
            for (String issn : issns) {
                if (!normalize(issn).matches("[0-9]{7}[0-9x]")) throw new IllegalArgumentException("ISSN 格式错误");
            }
        }

        Set<String> keys() {
            var keys = new HashSet<String>();
            keys.add("name/" + normalize(name));
            aliases.forEach(alias -> keys.add("name/" + normalize(alias)));
            issns.forEach(issn -> keys.add("issn/" + normalize(issn)));
            return keys;
        }

        boolean matches(Journal other) {
            return !Collections.disjoint(keys(), other.keys());
        }
    }

    /** Stable route ID, for example conventional and open routes at one journal have distinct IDs. */
    public record Target(Journal journal, String routeId) {
        public Target {
            Objects.requireNonNull(journal);
            requireText(routeId);
        }
    }

    /** Division system, subject and version must describe the actual comparison being made. */
    public record Ranking(String system, String subject, String edition, String division, Source source) {
        public Ranking {
            requireText(system, subject, edition, division);
            Objects.requireNonNull(source);
        }
    }

    /** One policy clause as it applies to this particular manuscript. */
    public record Clause(Rule rule, Source source) {
        public Clause {
            Objects.requireNonNull(rule);
            Objects.requireNonNull(source);
        }
    }

    /**
     * Null waiting limit or cooldown means the search did not establish a number.
     * The event is the publication's actual trigger, not the date of the recommendation.
     */
    public record Limits(Integer waiting, Source waitingSource, Integer cooldownDays, String trigger,
                         Applicability applies, LocalDate event, Source cooldownSource) {
        public Limits {
            if (waiting != null && waiting < 0 || cooldownDays != null && cooldownDays < 0)
                throw new IllegalArgumentException("名额和冷却期不能为负");
            requireText(trigger);
            Objects.requireNonNull(applies);
            if (waiting != null) Objects.requireNonNull(waitingSource);
            if (cooldownDays != null || applies != Applicability.UNKNOWN || event != null)
                Objects.requireNonNull(cooldownSource);
        }

        public boolean waitingCurrent(LocalDate day) {
            return waitingSource != null && waitingSource.current(day);
        }

        public boolean cooldownCurrent(LocalDate day) {
            return cooldownSource != null && cooldownSource.current(day);
        }
    }

    /** Upper bound of mandatory new author charges after confirmed waivers. Null means unknown. */
    public record Price(boolean openAccess, BigDecimal maximum, String currency, Source source) {
        public Price {
            if (maximum != null && maximum.signum() < 0) throw new IllegalArgumentException("费用不能为负");
            if (maximum != null) requireText(currency);
            Objects.requireNonNull(source);
        }

        boolean free() {
            return maximum != null && maximum.signum() == 0;
        }
    }

    /** Prior nonrefundable charges use the same currency as the cap. */
    public record Budget(Preference preference, boolean needOpen, BigDecimal paid, BigDecimal cap, String currency) {
        public Budget {
            Objects.requireNonNull(preference);
            if (paid.signum() < 0 || cap != null && cap.signum() < 0) throw new IllegalArgumentException("预算不能为负");
            if (preference == Preference.CAP) {
                Objects.requireNonNull(cap);
                requireText(currency);
            }
        }

        /** Default ordering when the author has no additional requirements. */
        public static Budget standard() {
            return new Budget(Preference.PREFER_FREE, false, BigDecimal.ZERO, null, null);
        }
    }

    /** Only a supported, manuscript-specific range is eligible. Journal-wide rates stay separate. */
    public record Forecast(String paperId, String revision, Target target, int low, int high,
                           Source basis, String uncertainty) {
        public Forecast {
            requireText(paperId, revision, uncertainty);
            Objects.requireNonNull(target);
            Objects.requireNonNull(basis);
            if (low < 0 || low > high || high > 100) throw new IllegalArgumentException("录用率区间无效");
        }
    }

    /** One manuscript-specific, evidence-backed route. Omit the forecast when no basis exists. */
    public record Candidate(Target target, Tier tier, Ranking ranking, Source comparableWork, String rationale,
                            boolean fits, Map<Use, Clause> policies, Limits limits, Price price, Forecast forecast) {
        public Candidate {
            Objects.requireNonNull(target);
            Objects.requireNonNull(tier);
            Objects.requireNonNull(ranking);
            Objects.requireNonNull(comparableWork);
            requireText(rationale);
            policies = Map.copyOf(policies);
            Objects.requireNonNull(limits);
            Objects.requireNonNull(price);
        }

        /** Apply to a live, feasible plan only. A writing target alone grants no submission clearance. */
        public boolean termsCheckedForSubmission(LocalDate day) {
            return policies.size() == Use.values().length
                    && policies.values().stream().allMatch(policy -> policy.source().checkedForSubmission(day))
                    && price.source().checkedForSubmission(day)
                    && limits.waitingSource() != null && limits.waitingSource().checkedForSubmission(day)
                    && limits.cooldownSource() != null && limits.cooldownSource().checkedForSubmission(day);
        }
    }

    /** Re-evaluate all inputs upon any substantial change. Only research and writing can be requested. */
    public record Request(String paperId, String revision, List<Candidate> options,
                          Set<Use> actualAssistance, Budget budget) {
        public Request {
            requireText(paperId, revision);
            if (!paperId.matches("[A-Za-z0-9_-]{1,96}")) throw new IllegalArgumentException("稿件编号无效");
            options = List.copyOf(options);
            var keys = new HashSet<String>();
            for (Candidate candidate : options) {
                Target target = candidate.target();
                for (String identity : target.journal().keys()) {
                    if (!keys.add(target.routeId() + "/" + identity)) throw new IllegalArgumentException("同一发表路线重复");
                }
            }
            actualAssistance = Set.copyOf(actualAssistance);
            if (!Set.of(Use.RESEARCH, Use.WRITING).containsAll(actualAssistance))
                throw new IllegalArgumentException("请分别标记实际研究与写作辅助");
            Objects.requireNonNull(budget);
        }
    }

    /** One record per paper. Evidence identifies the specific reservation or manual attempt. */
    public record Slot(String paperId, String revision, Target target, boolean submitted, String evidence) {
        public Slot {
            requireText(paperId, revision, evidence);
            Objects.requireNonNull(target);
        }
    }

    /** The candidate, local occupancy excluding this paper, risks and hard conflicts. */
    public record Assessment(Candidate candidate, List<Slot> occupied, List<String> conflicts,
                             List<String> risks, Optional<Forecast> estimate, Optional<LocalDate> eligibleFrom,
                             boolean occupancyUncertain, boolean writingTarget) {
        public Assessment(Candidate candidate, List<Slot> occupied, List<String> conflicts,
                          List<String> risks, Optional<Forecast> estimate, Optional<LocalDate> eligibleFrom,
                          boolean occupancyUncertain) {
            this(candidate, occupied, conflicts, risks, estimate, eligibleFrom, occupancyUncertain, conflicts.isEmpty());
        }

        /** Earlier assessments only tracked identified registrations. */
        public Assessment(Candidate candidate, List<Slot> occupied, List<String> conflicts,
                          List<String> risks, Optional<Forecast> estimate, Optional<LocalDate> eligibleFrom) {
            this(candidate, occupied, conflicts, risks, estimate, eligibleFrom, false);
        }

        /** A feasible plan is not an invitation to submit. */
        public boolean feasible() {
            return conflicts.isEmpty();
        }
    }

    /** A fresh survey is required before reserving a different journal or publication route. */
    public static final class SelectionChanged extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;

        public SelectionChanged() {
            super("首投路线或选刊条件已变化，请重新核对期刊、费用、名额和冷却期。");
        }
    }

    /** Recommendation can be absent while a previously registered plan remains in force. */
    public record Decision(String rulesDigest, int projectLimit, LocalDate date, List<Assessment> comparison,
                           Optional<Target> playerChoice, Optional<Assessment> recommendation,
                           Optional<Slot> registered, String reason) {
        public void requireSameSelection(Decision reviewed) throws SelectionChanged {
            if (!rulesDigest.equals(reviewed.rulesDigest) || !playerChoice.equals(reviewed.playerChoice)
                    || recommendation.isEmpty() || reviewed.recommendation.isEmpty()
                    || !recommendation.get().candidate().target().equals(reviewed.recommendation.get().candidate().target()))
                throw new SelectionChanged();
        }
    }

    private final RuleLoader rules;
    private final Clock clock;
    private final JournalLedger ledger;
    private final SubmissionLedger submissions;

    /** All planner instances in a collection share one private profile directory. */
    public JournalPlanner(Path profile, RuleLoader rules, Clock clock) throws IOException {
        this.rules = Objects.requireNonNull(rules);
        this.clock = Objects.requireNonNull(clock);
        ledger = new JournalLedger(profile);
        submissions = new SubmissionLedger(profile);
    }

    /** Preview the current choice without consuming capacity. */
    public Decision compare(Request request) throws IOException {
        return decide(request, false, null, false, null);
    }

    /** Automatically choose among feasible routes, respecting any existing player instruction. */
    public Decision select(Request request) throws IOException {
        return decide(request, true, null, false, null);
    }

    /** Recompute under the ledger lock and reserve only the reviewed route. */
    public Decision selectReviewed(Request request, Decision reviewed) throws IOException {
        return decide(request, true, null, false, Objects.requireNonNull(reviewed));
    }

    /** Save a player instruction even if blocked. Keep the old slot until the switch succeeds. */
    public Decision override(Request request, Target choice) throws IOException {
        return decide(request, true, Objects.requireNonNull(choice), false, null);
    }

    /** Withdraw a player instruction and re-evaluate the automatic choice. */
    public Decision resumeAutomatic(Request request) throws IOException {
        return decide(request, true, null, true, null);
    }

    /** Cancel a local plan only. The submission ledger owns all manual events and closures. */
    public void release(Slot expected) throws IOException {
        ledger.update(true, state -> {
            Map<String, Timeline> history = new HashMap<>();
            var live = occupied(state, history, SubmissionLedger.asOf(submissions.timelines(), clock.instant()));
            var manual = history.get(expected.paperId());
            if (manual != null && manual.occupiesSlot()) throw new IllegalStateException("请在投稿档案中处理这次计划或投稿");
            if (!expected.equals(live.get(expected.paperId())) || !state.slots().remove(expected.paperId(), expected)) {
                throw new IllegalStateException("原名额已变动");
            }
            state.choices().remove(expected.paperId());
            return null;
        });
    }

    // Plans become obsolete when a newer manual attempt supersedes them, including a submission
    // opened and closed between two planner calls. Unconfirmed withdrawals still occupy a slot.
    private static Map<String, Slot> occupied(JournalLedger.State state, Map<String, Timeline> history,
                                               List<Attempt> attempts) {
        for (var attempt : attempts) {
            var timeline = attempt.current();
            history.put(timeline.registration().paperId(), timeline);
        }
        var live = new HashMap<>(state.slots());
        history.forEach((id, t) -> {
            var entry = t.registration();
            var old = live.get(id);
            if (!t.occupiesSlot() && !entry.id().equals(state.preceding().put(id, entry.id()))) {
                live.remove(id);
                state.slots().remove(id);
                state.choices().remove(id);
            }
            if (t.occupiesSlot()) {
                // Some older registrations contain only punctuation. Keep the manual status,
                // but neither invent a journal identity nor fall back to an obsolete plan.
                if (SubmissionLedger.journalKey(entry.journal()).isEmpty()) {
                    live.remove(id);
                    return;
                }
                var source = new Journal(entry.journal(), Set.of(), Set.of());
                Target target = old != null && old.target().journal().matches(source)
                        ? old.target() : new Target(source, entry.articleType());
                live.put(id, new Slot(id, Integer.toString(t.delivery().edition()), target,
                        t.status() != Type.PLANNED, entry.id().toString()));
            }
        });
        return live;
    }

    private Decision decide(Request req, boolean write, Target choice, boolean automatic, Decision reviewed)
            throws IOException {
        return decide(req, write, choice, automatic, reviewed, null);
    }

    /** Read a past survey as writing context only. The ledger, cooldowns and rule set remain live. */
    public Decision revisit(Request request, LocalDate checked) throws IOException {
        return decide(request, false, null, false, null, Objects.requireNonNull(checked));
    }

    private Decision decide(Request req, boolean write, Target choice, boolean automatic, Decision reviewed,
                            LocalDate surveyDay) throws IOException {
        return ledger.update(write, state -> {
            var snapshot = rules.snapshot(2, RuleLoader.Role.COORDINATOR);
            int limit = projectLimit(snapshot.text());
            var historical = historicalIssns(snapshot.text());
            ZonedDateTime now = ZonedDateTime.now(clock);
            String id = req.paperId();
            Map<String, Timeline> history = new HashMap<>();
            var timelines = submissions.timelines();
            var attempts = SubmissionLedger.asOf(timelines, now.toInstant());
            var live = occupied(state, history, attempts);
            var manual = history.get(id);
            if (manual != null && manual.occupiesSlot() && !live.containsKey(id))
                throw new IOException("本篇在投或计划记录的刊名无法识别，请先核对投稿档案。");
            long unidentified = history.values().stream().filter(Timeline::occupiesSlot)
                    .filter(t -> !live.containsKey(t.registration().paperId())).count();
            if (automatic) state.choices().remove(id);
            if (choice != null) state.choices().put(id, choice);
            Target desired = state.choices().get(id);
            LocalDate evidenceDay = surveyDay == null ? now.toLocalDate() : surveyDay;
            if (evidenceDay.isAfter(now.toLocalDate())) throw new IOException("选刊记录的核查日晚于本机日期。");
            var reviews = req.options().stream().map(candidate ->
                    assess(req, candidate, now, limit, live, unidentified, manual, attempts, historical, evidenceDay)).toList();
            boolean preferFree = req.budget().preference() == Preference.PREFER_FREE;
            // Preserve the expert's input ordering among equally available, equally priced classes.
            var priority = Comparator.comparing((Assessment a) -> preferFree && !a.candidate().price().free())
                    .thenComparing(a -> !a.occupied().isEmpty());
            Optional<Assessment> recommendation = reviews.stream().filter(Assessment::feasible)
                    .filter(a -> desired == null || sameRoute(desired, a.candidate().target())).min(priority);
            String reason = desired == null ? "没有符合条件的路线，请核对冲突或调整偏好" : "指定路线不可用，保留原计划并等待选择";
            if (recommendation.isPresent()) {
                Candidate target = recommendation.get().candidate();
                reason = (desired != null ? "采用玩家指定路线。" : "按费用偏好、空刊和学术适配排序。") + target.rationale();
                if (write) {
                    var slot = state.slots().get(id);
                    // Retrying a reservation is idempotent. Recreating a released one invalidates old release requests.
                    if (slot == null || !slot.revision().equals(req.revision()) || !slot.target().equals(target.target())
                            || !(slot.evidence().equals(snapshot.digest()) || slot.evidence().startsWith(snapshot.digest() + "#"))) {
                        slot = new Slot(id, req.revision(), target.target(), false, snapshot.digest() + "#" + UUID.randomUUID());
                    }
                    state.slots().put(id, slot);
                    live.put(id, slot);
                }
            }
            if (write && !timelines.equals(submissions.timelines())) throw new IOException("投稿档案已更新，请重新核对名额及冷却期");
            var decision = new Decision(snapshot.digest(), limit, now.toLocalDate(), reviews, Optional.ofNullable(desired),
                    recommendation, Optional.ofNullable(live.get(id)), reason);
            // JournalLedger writes the transaction only after this callback returns successfully.
            if (reviewed != null) decision.requireSameSelection(reviewed);
            return decision;
        });
    }

    private static Assessment assess(Request request, Candidate candidate, ZonedDateTime now, int limit,
                                     Map<String, Slot> slots, long unidentified, Timeline timeline, List<Attempt> attempts,
                                     Map<String, Set<String>> historical, LocalDate evidenceDay) {
        var gaps = new ArrayList<String>();
        var risks = new ArrayList<String>();
        var keys = journalKeys(candidate.target().journal(), slots, request.options());
        var occupied = slots.values().stream().filter(slot -> !slot.paperId().equals(request.paperId())
                && !Collections.disjoint(keys, slot.target().journal().keys())).sorted(Comparator.comparing(Slot::paperId)).toList();
        if (timeline != null) {
            if (timeline.occupiesSlot()) gaps.add("请先核对投稿档案中的在投或计划记录");
            if (timeline.status() == Type.ACCEPTED || timeline.status() == Type.PUBLISHED) gaps.add("本篇已录用");
        }
        if (!candidate.fits()) gaps.add("稿型或学科不符");
        var journal = candidate.target().journal();
        var identities = journal.keys();
        var leads = new TreeSet<String>();
        for (String key : identities) leads.addAll(historical.getOrDefault(key, Set.of()));
        if (!leads.isEmpty() && leads.stream().noneMatch(id -> identities.contains("issn/" + normalize(id)))) {
            String action = journal.issns().isEmpty() ? "请核实后补填" : "与所填编号不同，请复核纸本和电子版编号";
            risks.add("历史期刊池同名条目的 ISSN 线索 " + String.join("、", leads.stream().limit(4).toList())
                    + "，" + action + "。未据此合并名额或更新本稿分区");
        }
        if (!candidate.ranking().source().current(evidenceDay) || !candidate.comparableWork().current(evidenceDay))
            gaps.add("分区或近期工作来源需复核");
        var deferred = new ArrayList<String>();
        for (Use use : Use.values()) {
            Clause policy = candidate.policies().get(use);
            if (policy == null || !policy.source().current(evidenceDay)) {
                (request.actualAssistance().contains(use) ? gaps : deferred).add("政策缺失或需复核 · " + use.label);
            } else if (request.actualAssistance().contains(use) && policy.rule() == Rule.PROHIBITED) {
                gaps.add("实际 AI 辅助方式受限 · " + use.label);
            } else if (policy.rule() == Rule.REQUIRED && (use == Use.AUTHORSHIP || use == Use.AUTOMATIC_SUBMISSION)) {
                gaps.add("无法满足强制要求 · " + use.label);
            } else if (policy.rule() == Rule.UNKNOWN) {
                risks.add("政策未查明 · " + use.label);
            } else if (policy.rule() == Rule.REQUIRED && (use == Use.RESEARCH || use == Use.WRITING)
                    && !request.actualAssistance().contains(use)) {
                risks.add("期刊要求但本稿未登记使用 · " + use.label);
            } else if (policy.rule() == Rule.REQUIRED) {
                risks.add("需满足期刊要求 · " + use.label);
            }
        }

        // Submission constraints do not prevent drafting. Keep every conflict for the reservation check.
        boolean writingTarget = gaps.isEmpty();
        gaps.addAll(deferred);
        Limits policy = candidate.limits();
        if (!policy.waitingCurrent(evidenceDay) || !policy.cooldownCurrent(evidenceDay))
            gaps.add("名额或冷却期来源需复核");
        if (occupied.size() >= limit) gaps.add("项目同刊名额已满");
        if (policy.waiting() == null) risks.add("期刊同时等待上限未查明");
        else if (policy.waitingCurrent(evidenceDay) && occupied.size() >= policy.waiting()) gaps.add("期刊等待名额已满");
        if (unidentified > 0) {
            int ceiling = policy.waiting() == null || !policy.waitingCurrent(evidenceDay)
                    ? limit : Math.min(limit, policy.waiting());
            if (occupied.size() + unidentified >= ceiling)
                gaps.add("在投或计划记录中有无法识别的刊名，无法确认剩余名额，请核对投稿档案");
            else risks.add("部分在投或计划记录的刊名无法识别，请复核同刊占用情况");
        }
        LocalDate next = null;
        if (policy.cooldownDays() == null || policy.applies() == Applicability.UNKNOWN) {
            risks.add("期刊冷却期或适用情形未查明");
        }
        if (policy.cooldownCurrent(evidenceDay) && policy.applies() == Applicability.APPLIES) {
            var event = limitingTrigger(policy, keys, attempts, now, gaps, risks);
            if (event != null) {
                if (policy.event() == null)
                    risks.add("起算日期留空，已按同刊投稿档案中核实的" + policy.trigger() + " "
                            + event.date() + "（" + event.zone() + "）计算，请核对是否还有更晚记录");
                else if (!event.date().equals(policy.event()))
                    risks.add("已按同刊投稿档案中冷却期较晚结束的" + policy.trigger() + " " + event.date()
                            + "（" + event.zone() + "）重新计算");
                // Count calendar days in the source zone, including short/long days at DST changes.
                next = event.date().plusDays(policy.cooldownDays());
                if (event.expires(policy).isAfter(now))
                    gaps.add("冷却期至 " + next + "（" + event.zone() + "）方可再投");
            }
        }

        Price price = candidate.price();
        Budget budget = request.budget();
        if (!price.source().current(evidenceDay)) gaps.add("收费依据需复核");
        if (budget.needOpen() && !price.openAccess()) gaps.add("不满足开放获取要求");
        if (price.maximum() == null) gaps.add("必付费用未查明");
        else if (budget.preference() == Preference.FREE_ONLY && !price.free()) gaps.add("仅接受免费路线");
        else if (budget.preference() == Preference.CAP) {
            if (!price.free() && !budget.currency().equalsIgnoreCase(price.currency())) gaps.add("缺少同币种可靠换算");
            else if (budget.paid().add(price.maximum()).compareTo(budget.cap()) > 0) gaps.add("计入已付费用后超出上限");
        }

        Forecast prediction = candidate.forecast();
        boolean supported = prediction != null && prediction.paperId().equals(request.paperId())
                && prediction.revision().equals(request.revision()) && sameRoute(prediction.target(), candidate.target())
                && prediction.basis().current(evidenceDay);
        if (!supported) risks.add("本稿录用概率无法估计");
        return new Assessment(candidate, occupied, List.copyOf(gaps), List.copyOf(risks),
                supported ? Optional.of(prediction) : Optional.empty(), Optional.ofNullable(next), unidentified > 0,
                writingTarget);
    }

    // One route can link an abbreviation to a second route known only by its ISSN.
    private static Set<String> journalKeys(Journal journal, Map<String, Slot> slots, List<Candidate> options) {
        var groups = new ArrayList<Set<String>>();
        slots.values().forEach(slot -> groups.add(slot.target().journal().keys()));
        options.forEach(option -> groups.add(option.target().journal().keys()));
        var keys = journal.keys();
        boolean changed;
        do {
            changed = false;
            for (var group : groups) {
                if (!Collections.disjoint(keys, group)) changed |= keys.addAll(group);
            }
        } while (changed);
        return keys;
    }

    private record Trigger(LocalDate date, ZoneId zone) {
        ZonedDateTime expires(Limits policy) {
            return date.plusDays(policy.cooldownDays()).atStartOfDay(zone);
        }
    }

    // Only an exact, applicable trigger with confirmed evidence can extend the reviewed delay.
    // Use effective events so a corrected date supersedes its earlier audit entry.
    private static Trigger limitingTrigger(Limits policy, Set<String> keys, List<Attempt> attempts,
                                           ZonedDateTime now, List<String> gaps, List<String> risks) {
        Type type = switch (policy.trigger().strip()) {
            case "投稿日" -> Type.SUBMITTED;
            case "拒稿日" -> Type.REJECTED;
            case "撤回日", "撤稿日" -> Type.WITHDRAWN;
            case "录用日" -> Type.ACCEPTED;
            case "发表日" -> Type.PUBLISHED;
            default -> null;
        };
        var declared = policy.event() == null ? null : new Trigger(policy.event(), now.getZone());
        boolean calculate = policy.cooldownDays() != null && policy.cooldownDays() > 0;
        // Even without a known positive wait, check a future manual date against the source zone.
        if (!calculate && (declared == null || !declared.date().isAfter(now.toLocalDate()))) return null;
        Trigger latest = null;
        boolean undated = false;
        boolean unidentified = false;
        for (var attempt : attempts) {
            if (type == null) break;
            var timeline = attempt.current();
            String journal = SubmissionLedger.journalKey(timeline.registration().journal());
            if (journal.isEmpty()) {
                unidentified |= timeline.confirmed(type);
                continue;
            }
            if (!keys.contains("name/" + journal)) continue;
            // Keep the warning for an explicit future trigger on this attempt. Undated follow-up
            // events and later transfers are not yet evidence of another cooldown.
            for (var event : attempt.deferred()) {
                if (event.type() == type && event.confirmed() && event.at() != null) {
                    gaps.add("冷却期起算日期在将来，请复核");
                    return null;
                }
            }
            for (var event : timeline.events()) {
                if (event.type() != type || !event.confirmed()) continue;
                if (event.at() == null) {
                    undated = true;
                    continue;
                }
                var trigger = new Trigger(event.at().toLocalDate(), event.at().getZone());
                // A manual date has no zone of its own if a matching record supplies one.
                if (trigger.date().equals(policy.event())) declared = null;
                // Across time zones the last decision may not have the last midnight.
                if (calculate && (latest == null || trigger.expires(policy).isAfter(latest.expires(policy)))) latest = trigger;
            }
        }
        if (declared != null && declared.date().isAfter(now.toLocalDate())) {
            gaps.add("冷却期起算日期在将来，请复核");
            return null;
        }
        if (!calculate) return null;
        if (unidentified) risks.add("有已核实的" + policy.trigger() + "因刊名无法识别而未计入，请核对冷却期起算日期");
        if (undated) {
            if (policy.event() == null) {
                gaps.add("同刊已核实的" + policy.trigger() + "有缺失，请补录冷却期起算日期");
                return null;
            }
            risks.add("同刊档案有未登记日期的记录，请核对起算日期是否已涵盖该记录");
        }
        if (declared != null && (latest == null || declared.expires(policy).isAfter(latest.expires(policy)))) return declared;
        if (latest == null) gaps.add("缺少冷却期起算日期");
        return latest;
    }

    private static boolean sameRoute(Target left, Target right) {
        return left.routeId().equals(right.routeId()) && left.journal().matches(right.journal());
    }

    // Only offer a lookup clue from the current public table. Never infer policy, ranking or
    // identity from a historical entry. A private excerpt carries no public document marker.
    private static Map<String, Set<String>> historicalIssns(String text) {
        var hints = new HashMap<String, Set<String>>();
        boolean pool = false;
        for (var lines = text.lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            if (line.equals("--- 已核准摘录 ---")) return Map.of();
            if (line.startsWith("--- ") && line.endsWith(" ---")) {
                pool = line.equals("--- docs/research/JOURNAL_POOL.md ---");
            } else if (pool && line.startsWith("|")) {
                String[] columns = line.split("\\|", 6);
                if (columns.length != 6 || !columns[5].isBlank()) continue;
                String issn = columns[4].strip().toUpperCase(Locale.ROOT);
                String title = columns[2].strip();
                if (issn.matches("[0-9]{4}-[0-9]{3}[0-9X]") && title.codePoints().anyMatch(Character::isLetterOrDigit))
                    hints.computeIfAbsent("name/" + normalize(title), ignored -> new HashSet<>()).add(issn);
            }
        }
        return hints;
    }

    private static final Pattern LIMIT = Pattern.compile(
            "项目内同刊在投与已明确的投稿计划合计最多([1-9][0-9]{0,5}|[一二两三四五六七八九十])篇，优先空刊");

    // Fail closed on unfamiliar or ambiguous wording rather than silently reusing a previous cap.
    private static int projectLimit(String text) throws IOException {
        var matcher = LIMIT.matcher(text);
        if (!matcher.find()) throw new IOException("请复核第 2 步单刊并行上限");
        String value = matcher.group(1);
        if (matcher.find()) throw new IOException("单刊并行上限不唯一");
        int chinese = "零一二三四五六七八九十".indexOf(value.replace('两', '二'));
        return chinese > 0 ? chinese : Integer.parseInt(value);
    }

    private static String normalize(String name) {
        String key = SubmissionLedger.journalKey(name);
        requireText(key);
        return key;
    }

    private static void requireText(String... fields) {
        for (String field : fields)
            if (field == null || field.isBlank()) throw new IllegalArgumentException("缺少选刊依据或标识");
    }
}
