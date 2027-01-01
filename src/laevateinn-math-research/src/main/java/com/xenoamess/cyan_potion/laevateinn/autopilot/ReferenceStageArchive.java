package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Answer;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;

import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.require;
import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.sha;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One immutable, locally committed evidence packet per dispatch. Reload only receipt-bound records. */
final class ReferenceStageArchive {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String LOCAL = "reference-audit-git";
    private static final String RETRY = "unfinishedBlind";
    static final String BLIND_GAP = "独立盲核未明确完成，请重新全量核对本版。";

    private ReferenceStageArchive() {}

    record Previous(Answer initial, String attempt, String manifest, String digest, JsonNode pages, Set<String> issues,
                    String followUp) {
        static Previous empty(Set<String> issues) { return retry(issues, ""); }
        static Previous retry(Set<String> issues, String followUp) {
            return new Previous(null, "", "", "", JSON.createObjectNode(), issues, followUp);
        }
        @Override public String toString() { return "Previous[private]"; }
    }

    static ObjectNode packet(Context c, Answer main, Answer blind, Set<String> issues) {
        var record = JSON.createObjectNode().put("revision", c.revision()).put("rules", c.run().pending().rulesVersion())
                .put("attempt", c.run().pending().id());
        record.set("issues", JSON.valueToTree(issues.stream().sorted().toList()));
        record.set("coordinator", answer(main));
        if (blind != null) record.set("blind", answer(blind));
        return record;
    }

    private static ObjectNode answer(Answer value) {
        var record = JSON.createObjectNode().put("session", value.requestId()).put("searched", value.searched())
                .put("started", value.started().toString()).put("submitted", value.submitted().toString())
                .put("blindReadOnly", value.blindReadOnly()).put("meaning", value.meaning().name());
        if (ReferenceSubmission.isAudit(value.data())) {
            compareCorrections(value, record.putObject("correctionSearch"));
        }
        return record.set("data", value.data().deepCopy());
    }

    /** Advisory only. Compare one reader's own search metadata, without retaining unrelated URLs. */
    private static void compareCorrections(Answer answer, ObjectNode report) {
        var pages = new HashSet<String>();
        for (String url : answer.searchSources()) ResponsesClient.publicPage(url).ifPresent(pages::add);
        report.put("sourceCount", pages.size()).put("note", "仅对照本次检索列出的页面，保留公开文献参数和定位，隐藏私人查询。"
                + "网址相同不能证明已读原文、书目属实或没有勘误。未匹配不等于未检索，须回到原文核对。");
        var checks = report.putArray("checks");
        int listed = 0;
        var rows = answer.data().path("rows");
        if (rows.isArray()) for (var row : rows) {
            String id = row.path("id").asText("");
            if (!id.startsWith("R") || !ReferenceStageIssues.subject(id)) continue;
            var detail = checks.addObject().put("id", id);
            var page = ResponsesClient.publicPage(row.path("corrections").textValue());
            if (page.isEmpty()) {
                detail.put("status", "待核 · 勘误网址不可比对");
                continue;
            }
            String url = page.orElseThrow();
            detail.put("page", url);
            if (pages.contains(url)) {
                detail.put("status", "本次检索列出该页");
                listed++;
            } else {
                detail.put("status", pages.isEmpty() ? "待核 · 无可用检索来源清单" : "待核 · 本次检索未列出该页");
            }
        }
        report.put("listed", listed).put("pending", checks.size() - listed);
    }

    static String digest(JsonNode item) throws IOException {
        return sha(JSON.writeValueAsBytes(item));
    }

    static boolean recorded(ResearchRun.Event event) {
        return event.report() != null && event.attempt() != null && event.report().receipts().stream()
                .anyMatch(r -> r.check() == Check.COMMIT && LOCAL.equals(r.source()));
    }

    static String path(String attempt) {
        return "references/audit-" + sha(attempt.getBytes(UTF_8)) + ".json";
    }

    static Receipt save(Context c, ObjectNode record) throws IOException {
        byte[] saved = JSON.writeValueAsBytes(record);
        String file = path(c.run().pending().id());
        var store = c.notebook().store();
        c.ensureCurrent();
        store.saveEvidence(c.id(), file, Optional.empty(), saved);
        require(Arrays.equals(saved, store.readEvidence(c.id(), file, saved.length).orElse(null)), "核验记录回读不符。");
        c.ensureCurrent();
        return new Receipt(Check.COMMIT, c.revision(), LOCAL, "sha256:" + sha(saved));
    }

    static JsonNode committed(Notebook notebook, String id, ResearchRun.Event event) throws IOException {
        return load(notebook, id, event.attempt(), event.report().receipts(), null);
    }

    static JsonNode sameRevision(Context c, ResearchRun.Event event) throws IOException {
        return load(c.notebook(), c.id(), event.attempt(), event.report().receipts(), c.revision());
    }

    static JsonNode pending(Context c, List<Receipt> receipts) throws IOException {
        require(c.run().pending() != null && c.revision().equals(c.run().pending().revision()), "核验记录不属于本版稿件。");
        return load(c.notebook(), c.id(), c.run().pending(), receipts, c.revision());
    }

    private static JsonNode load(Notebook notebook, String id, ResearchRun.Attempt reservation,
                                 List<Receipt> supplied, String committedRevision) throws IOException {
        var receipts = supplied.stream()
                .filter(r -> r.check() == Check.COMMIT && LOCAL.equals(r.source())).toList();
        require(reservation != null && receipts.size() == 1, "缺少唯一的本轮本地提交回执。");
        String attempt = reservation.id();
        var file = path(attempt);
        var stored = committedRevision != null ? notebook.store().readCommittedEvidence(id, file)
                : notebook.store().readEvidence(id, file);
        var bytes = stored.orElseThrow(() -> new IOException("缺少本机核验记录，请先恢复。"));
        require(receipts.getFirst().location().equals("sha256:" + sha(bytes)), "本机核验记录发生变化，请核对备份。");
        var record = JSON.readTree(bytes);
        require(record != null && attempt.equals(record.path("attempt").textValue())
                && reservation.rulesVersion().equals(record.path("rules").textValue()), "本轮记录与申请不符。");
        // A revision is dispatched on the old manuscript and committed against the newly built one.
        if (committedRevision != null) {
            String saved = record.has("revised") ? record.path("revised").textValue() : reservation.revision();
            require(committedRevision.equals(receipts.getFirst().revision()) && committedRevision.equals(saved)
                    && reservation.revision().equals(record.path("revision").textValue()), "核验记录不属于本版稿件。");
        }
        return record;
    }

    static Answer restore(JsonNode entry) throws IOException {
        require(entry.path("session").isTextual() && !entry.path("session").textValue().isBlank()
                && entry.path("searched").isBoolean() && entry.path("blindReadOnly").isBoolean(),
                "核验会话记录不完整。");
        try {
            return new Answer(entry.path("data"), entry.path("session").textValue(), entry.path("searched").asBoolean(),
                    Instant.parse(entry.path("started").asText()), Instant.parse(entry.path("submitted").asText()),
                    entry.path("blindReadOnly").asBoolean(), Meaning.valueOf(entry.path("meaning").asText()));
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException malformed) {
            throw new IOException("核验记录的提交时间或结论无法核实。");
        }
    }

    // After step six, pending.rulesVersion() belongs to the current stage, not the citation audit.
    static String currentAuditRules(Context c) throws IOException {
        var rules = RuleLoader.selected(c.home(), c.profile());
        if (c.run().step() == 6 && c.run().pending() != null) {
            rules = rules.requiringDigest(c.run().pending().rulesVersion());
        }
        var current = rules.snapshot(6, RuleLoader.Role.COORDINATOR);
        // The bundled snapshot already checks both roles. Private excerpts are approved separately.
        if (current.privateSource()) {
            rules.requiringDigest(current.digest()).snapshot(6, RuleLoader.Role.INDEPENDENT);
        }
        return current.digest();
    }

    static Previous previous(Context c) throws IOException {
        return previous(c, null);
    }

    // A fresh initial seal between two bad blind quotations does not fix the quotation.
    // Compare committed local failures only. No text from an old audit goes to a new reader.
    static String quoteChoice(Context c, Previous previous, ObjectNode packet, String gap) throws IOException {
        if (!ReferenceStage.citationMismatch(gap) || !packet.has("sourceRepair")) return "";
        if (previous.initial() != null) packet.put("repairPages", digest(previous.pages()));
        var pending = c.run().pending();
        int failures = 1;
        boolean manual = false;
        for (var event : c.run().history().reversed()) {
            if (ResearchRun.retriedReferences(event)) {
                if (!c.revision().equals(event.referenceChoiceRevision()) || failures != 1) break;
                manual = true;
                continue;
            }
            if (uninterrupted(event, c.revision())) continue;
            var attempt = event.attempt();
            if (event.step() != 6 || !recorded(event)
                    || !c.revision().equals(attempt.revision()) || !c.revision().equals(event.report().revision())
                    || !pending.rulesVersion().equals(attempt.rulesVersion())
                    || pending.instructionCount() != attempt.instructionCount()
                    || !(manual ? ResearchRun.referenceChoice(event) : event.action() == ResearchRun.Action.RETRY))
                break;
            var prior = sameRevision(c, event);
            if (!packet.path("manifest").equals(prior.path("manifest"))
                    || !packet.path("pdf").equals(prior.path("pdf"))) break;
            if (prior.path("sealed").asBoolean()) {
                if (previous.initial() == null || !previous.pages().equals(prior.path("sourcePages"))) break;
                continue;
            }
            if (!event.report().localGaps().contains(gap) || !gap.equals(prior.path("gap").textValue())
                    || !packet.path("sourceRepair").equals(prior.path("sourceRepair"))
                    || !packet.path("repairPages").equals(prior.path("repairPages"))) break;
            failures++;
            if (manual || failures >= 3) {
                return ResearchRun.REFERENCE_CHOICE + (manual ? "再试后仍未解决同一处摘录问题，" : "连续 3 次遇到同一处摘录问题，")
                        + gap + "。";
            }
        }
        return "";
    }

    // A failed comparison never supplies any part of a new table. This local link can only
    // identify the earlier initial receipt. Older packets without a link remain diagnostic.
    static boolean linkIncomplete(Previous previous, ObjectNode packet) throws IOException {
        if (previous.initial() == null || !unfinished(packet)) return false;
        packet.putObject(RETRY).put("attempt", previous.attempt()).put("initial", previous.digest())
                .put("pages", digest(previous.pages()));
        return true;
    }

    private static boolean unfinished(JsonNode packet) {
        return "INCOMPLETE".equals(packet.at("/blind/meaning").textValue())
                && packet.at("/blind/searched").asBoolean() && packet.at("/coordinator/searched").asBoolean()
                && packet.at("/blind/blindReadOnly").asBoolean() && !packet.at("/coordinator/blindReadOnly").asBoolean(true)
                && "audit".equals(packet.at("/blind/data/mode").textValue())
                && "compare".equals(packet.at("/coordinator/data/mode").textValue())
                && retryableComparison(packet)
                && !ReferenceOmissions.reported((ObjectNode) packet)
                && !packet.has("revised") && !packet.has("sealed") && !packet.has("initialAttempt")
                && !packet.has("sourceGaps") && !packet.has("sourcePages");
    }

    // A coordinator can report all disputes resolved while the independent reader still has doubts.
    // Discard both submissions and keep their issue IDs. A contradictory completion still breaks the link.
    private static boolean retryableComparison(JsonNode packet) {
        String status = packet.at("/coordinator/meaning").textValue();
        if ("INCOMPLETE".equals(status)) return true;
        if (!"COMPLETE".equals(status)) return false;
        var data = packet.at("/coordinator/data");
        var sites = packet.path("manuscriptSites");
        try {
            ReferenceSubmission.validate(data, false);
        } catch (IOException malformed) {
            return false;
        }
        var compared = data.path("compared");
        if (!data.path("pending").isEmpty() || !sites.isObject() || sites.isEmpty()
                || compared.size() != sites.size() || !compared.valueStream().allMatch(id -> sites.has(id.textValue())))
            return false;
        for (String key : List.of("rulings", "rechecks")) {
            for (var row : data.path(key)) if (!"PASS".equals(row.path("result").asText().strip())) return false;
        }
        return true;
    }

    record Seal(ResearchRun.Event event, JsonNode packet, Set<String> outstanding) {
        @Override public String toString() { return "Seal[private]"; }
    }

    static boolean uninterrupted(ResearchRun.Event event, String revision) {
        if (ResearchRun.retriedReferences(event)) return revision.equals(event.referenceChoiceRevision());
        return event.step() == 6 && switch (event.action()) {
            case DISPATCH, EXTEND, PAUSE, STOP, RESUME -> true;
            default -> false;
        };
    }

    static boolean failedBlind(ResearchRun.Event event, JsonNode packet) {
        String gap = packet.path("gap").asText("");
        var report = event.report();
        return (event.action() == ResearchRun.Action.RETRY && report.meaning() == Meaning.INCOMPLETE && BLIND_GAP.equals(gap)
                || event.action() == ResearchRun.Action.BLOCK && report.meaning() == Meaning.BLOCKED
                && gap.startsWith(ResearchRun.REFERENCE_CHOICE))
                && report.localGaps().equals(List.of(gap, ResearchPilot.INDEPENDENT_INCOMPLETE))
                && report.receipts().size() == 1 && unfinished(packet)
                && event.attempt().calls().independent().toString().equals(packet.at("/blind/session").textValue());
    }

    /** The live retry and the cold publication check must accept exactly the same intervening reports. */
    static Seal retained(Notebook notebook, ResearchRun run, ResearchRun.Event latest, String revision,
                         int instructions) throws IOException {
        var rules = latest.attempt().rulesVersion();
        JsonNode last = null;
        Set<String> outstanding = null;
        for (int i = run.history().lastIndexOf(latest); i >= 0; i--) {
            var event = run.history().get(i);
            if (event.step() != 6) return null;
            if (event.report() == null) {
                if (!uninterrupted(event, revision)) return null;
                continue;
            }
            var attempt = event.attempt();
            if (attempt == null || attempt.calls() == null
                    || !revision.equals(attempt.revision()) || !revision.equals(event.report().revision())
                    || !rules.equals(attempt.rulesVersion()) || instructions != attempt.instructionCount()) return null;
            if (ResearchPilot.missingSourceRetry(event, revision)) continue;
            if (!recorded(event)) return null;
            var receipts = event.report().receipts();
            var packet = load(notebook, run.id(), attempt, receipts, revision);
            var issues = ReferenceStageIssues.stored(packet.path("issues"));
            if (last == null) last = packet;
            if (!last.path("manifest").equals(packet.path("manifest"))
                    || !last.path("pdf").equals(packet.path("pdf"))
                    || outstanding != null && !outstanding.containsAll(issues)
                    || !attempt.calls().coordinator().toString().equals(packet.at("/coordinator/session").textValue()))
                return null;
            outstanding = issues;
            if (packet.path("sealed").asBoolean()) {
                var original = packet.path("coordinator");
                var answer = restore(original);
                if (event.action() != ResearchRun.Action.RETRY || answer.blindReadOnly() || !ReferenceSubmission.isAudit(answer.data())
                        || !packet.path("sourcePages").isObject() || packet.path("sourcePages").isEmpty()
                        || answer.meaning() != Meaning.COMPLETE && answer.meaning() != Meaning.INCOMPLETE
                        || packet.has("issuesBeforeSeal")
                        && !issues.containsAll(ReferenceStageIssues.stored(packet.path("issuesBeforeSeal")))) return null;
                var hash = digest(original);
                var link = last.path(RETRY);
                if (!attempt.id().equals(link.path("attempt").textValue())
                        || !hash.equals(link.path("initial").textValue())
                        || !digest(packet.path("sourcePages")).equals(link.path("pages").textValue())
                        || !receipts.contains(new Receipt(Check.INITIAL, revision, attempt.calls().coordinator().toString(),
                                "sha256:" + hash)) || receipts.size() != 2) return null;
                return new Seal(event, packet, ReferenceStageIssues.stored(last.path("issues")));
            }
            if (!failedBlind(event, packet) || !packet.has(RETRY) || !last.path(RETRY).equals(packet.path(RETRY)))
                return null;
        }
        return null;
    }

    static Previous previous(Context c, ReferenceStageInventory checked) throws IOException {
        String policy = currentAuditRules(c);
        boolean fresh = true;
        boolean canRetain = true;
        boolean reopened = false;
        boolean crossingProof = false;
        for (var event : c.run().history().reversed()) {
            if (event.report() == null && !uninterrupted(event, c.revision())) canRetain = false;
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (event.action() == ResearchRun.Action.REAUDIT) {
                if (crossingProof) break;
                // Reopening starts a new initial audit. Only a legacy skip leaves findings
                // unresolved across the intervening lesson history. Never reuse its seal.
                fresh = false;
                reopened = true;
                continue;
            }
            if (reopened) {
                if (event.step() == 7) continue;
                if (event.action() != ResearchRun.Action.SKIP) break;
                reopened = false;
            }
            // Only a step-six edit can send this audit back through proof. Keep looking for the
            // last citation commit across supplementary edits, but never reuse its initial table.
            if (event.step() == 4) {
                crossingProof = true;
                fresh = false;
                continue;
            }
            if (event.step() != 6) break;
            if (event.action() == ResearchRun.Action.REPROVE) {
                // A manual save has no audit packet. Multiple editions can pass through proof
                // before the next citation commit. Carry only the earlier unresolved IDs.
                fresh = false;
                crossingProof = false;
                continue;
            }
            if (crossingProof) {
                // An edit on the final attempt may have been extended before proof started.
                switch (event.action()) {
                    case EXTEND, PAUSE, STOP, RESUME, INSTRUCT -> { continue; }
                    default -> { }
                }
                if (!ResearchRun.requiresRevisionProof(event)) break;
                crossingProof = false;
            }
            if (event.action() == ResearchRun.Action.INSTRUCT && !event.conversation() || event.action() == ResearchRun.Action.QUARANTINE) {
                fresh = false;
            }
            if (event.report() == null || event.attempt() == null) continue;
            var receipts = event.report().receipts();
            if (!recorded(event)) {
                // Neither a failed blind search nor a failed alignment wrote an audit. Keep
                // checking the original initial seal, including its policy, edition and PDF.
                if (ResearchPilot.missingSourceRetry(event, c.revision())
                        && policy.equals(event.attempt().rulesVersion())
                        && event.attempt().instructionCount() == c.run().requirementCount()) continue;
                fresh = false;
                continue;
            }
            String attempt = event.attempt().id();
            JsonNode packet = checked == null ? committed(c.notebook(), c.id(), event)
                    : load(c.notebook(), c.id(), event.attempt(), receipts, event.report().revision());
            var issues = ReferenceStageIssues.stored(packet.path("issues"));
            if (!fresh || (event.action() != ResearchRun.Action.RETRY && event.action() != ResearchRun.Action.BLOCK)
                    || !c.revision().equals(event.attempt().revision()) || !c.revision().equals(event.report().revision())
                    || !c.revision().equals(packet.path("revision").textValue())
                    || !policy.equals(packet.path("rules").textValue())) {
                return Previous.empty(issues);
            }
            if (!packet.path("sealed").asBoolean()) {
                if (canRetain && packet.has(RETRY)) {
                    var seal = retained(c.notebook(), c.run(), event, c.revision(), c.run().requirementCount());
                    if (seal != null) {
                        var frozen = seal.packet();
                        var initial = frozen.path("coordinator");
                        var previous = new Previous(restore(initial), seal.event().attempt().id(),
                                frozen.path("manifest").asText(), digest(initial), frozen.path("sourcePages"), issues,
                                ReferenceStage.retryGaps(event.report().unresolved(), seal.event().attempt(), event.attempt()));
                        if (ReferenceStage.currentInitial(c, previous, checked, frozen.path("pdf").textValue())) return previous;
                    }
                }
                return Previous.retry(issues, ReferenceStageIssues.followUp(packet, event.report()));
            }
            if (event.action() != ResearchRun.Action.RETRY) return Previous.empty(issues);
            if (checked != null) require(checked.pdfHash().equals(packet.path("pdf").textValue()),
                    "初核封存的稿件 PDF 已变化。");
            var main = packet.path("coordinator");
            var answer = restore(main);
            String digest = digest(main);
            var receipt = new Receipt(Check.INITIAL, c.revision(), answer.requestId(), "sha256:" + digest);
            if (checked != null) {
                var calls = event.attempt().calls();
                require(receipts.stream().filter(r -> r.check() == Check.INITIAL).count() == 1
                        && (calls == null || calls.coordinator().toString().equals(answer.requestId())),
                        "初核记录与预留请求或回执不一致。");
            }
            if (!receipts.contains(receipt) || answer.meaning() != Meaning.COMPLETE
                    && answer.meaning() != Meaning.INCOMPLETE) return Previous.empty(issues);
            var prior = packet.has("issuesBeforeSeal")
                    ? ReferenceStageIssues.stored(packet.path("issuesBeforeSeal")) : issues;
            require(issues.containsAll(prior), "初核记录丢失旧问题。");
            return new Previous(answer, attempt, packet.path("manifest").asText(), digest, packet.path("sourcePages"), prior, "");
        }
        return Previous.empty(Set.of());
    }
}
