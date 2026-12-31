package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageArchive.Previous;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Cell;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Freeze;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Metric;
import com.xenoamess.cyan_potion.laevateinn.references.ReferenceAudit.Verdict;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Event;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageArchive.digest;

/** Only decide when to ask. No result or quotation from an unsuccessful reader can earn credit. */
final class ReferenceBlindProgress {
    private static final Comparator<Cell> ORDER = Comparator.comparing(Cell::subject).thenComparing(Cell::metric);

    private ReferenceBlindProgress() {}

    record Coverage(int passed, int total, Cell missing) {
        String gap() {
            if (passed == total) return "仍缺独立盲核的完整结论";
            if (missing == null) return "仍缺可逐项核对的独立盲核表";
            String item = missing.metric() == Metric.DOI ? missing.subject().split("#", 2)[0] + " 的 DOI"
                    : missing.subject() + " 的" + missing.metric();
            return total - passed == 1 ? "仍待核实 " + item : "还有 " + item + " 等 " + (total - passed) + " 项待核";
        }
    }

    static final class Series {
        private Coverage best;
        private int attempts;
        private int improved;

        void add(Coverage current) {
            attempts++;
            if (best == null || current.passed() > best.passed()) {
                best = current;
                improved = attempts;
            }
        }

        String choice() {
            if (attempts - improved < 2) return "";
            return ResearchRun.REFERENCE_CHOICE + "本版已盲核 " + attempts + " 次，最好一轮有 "
                    + best.passed() + "/" + best.total() + " 项附有核验依据，" + best.gap() + "。";
        }
    }

    // An earlier game version could drop the link and require another initial table. Such a round
    // may explain a pause, but only retained() may authorize reuse of any initial table.
    static String choice(Context c, ReferenceStageInventory index, Previous previous, JsonNode packet) throws IOException {
        var pending = c.run().pending();
        if (pending.calls() == null || !pending.calls().independent().toString().equals(packet.at("/blind/session").textValue())
                || !pending.calls().coordinator().toString().equals(packet.at("/coordinator/session").textValue())
                || !index.manifest().equals(previous.manifest()) || fault(previous.initial().data())
                || fault(packet.at("/blind/data")) || fault(packet.at("/coordinator/data"))) return "";
        var history = new ArrayList<Event>();
        int readers = 0;
        for (var event : c.run().history().reversed()) {
            if (ReferenceStageArchive.uninterrupted(event, c.revision())) continue;
            var attempt = event.attempt();
            if (event.step() != 6 || attempt == null || attempt.calls() == null || event.report() == null
                    || !attempt.revision().equals(c.revision()) || !event.report().revision().equals(c.revision())
                    || !pending.rulesVersion().equals(attempt.rulesVersion())
                    || pending.instructionCount() != attempt.instructionCount()) break;
            if (ResearchPilot.missingSourceRetry(event, c.revision())) continue;
            if ((event.action() != Action.RETRY && event.action() != Action.BLOCK) || !ReferenceStageArchive.recorded(event))
                break;
            history.add(event);
            if (event.report().localGaps().contains(ResearchPilot.INDEPENDENT_INCOMPLETE)) readers++;
        }
        if (readers < 2) return "";
        var freeze = new Freeze(c.id(), c.revision(), previous.attempt(), previous.manifest());
        ReferenceStageTable initial;
        try {
            initial = ReferenceStage.readInitial(c, previous, index, freeze);
        } catch (ReferenceStageInventory.Missing | ReferenceStageSources.OutsideRegistration changed) {
            return "";
        }
        var series = new Series();
        String seal = "";
        for (var event : history.reversed()) {
            var prior = ReferenceStageArchive.sameRevision(c, event);
            boolean sealed = prior.path("sealed").asBoolean();
            if (!index.pdfHash().equals(prior.path("pdf").textValue())
                    || !index.manifest().equals(prior.path("manifest").textValue())
                    || !event.attempt().calls().coordinator().toString().equals(prior.at("/coordinator/session").textValue())
                    || sealed && !sameOriginals(event, prior, previous)) {
                series = new Series();
                seal = "";
            } else if (sealed) {
                seal = event.attempt().id();
            } else if (!prior.has("blind")) {
                seal = "";
            } else if (!seal.isEmpty() && ReferenceStageArchive.failedBlind(event, prior)
                    && !fault(prior.at("/blind/data")) && !fault(prior.at("/coordinator/data"))) {
                series.add(measure(c, index, freeze, initial, prior.path("blind")));
            } else {
                series = new Series();
                seal = "";
            }
        }
        if (!previous.attempt().equals(seal)) return "";
        series.add(measure(c, index, freeze, initial, packet.path("blind")));
        return series.choice();
    }

    // A re-seal can quote a different page of the very same PDF.
    private static boolean sameOriginals(Event event, JsonNode packet, Previous previous) throws IOException {
        var pages = packet.path("sourcePages");
        var receipts = event.report().receipts();
        if (event.action() != Action.RETRY || !pages.isObject() || pages.size() != previous.pages().size()
                || fault(packet.at("/coordinator/data"))) return false;
        for (var page : pages.properties()) {
            String expected = previous.pages().path(page.getKey()).asText("");
            int end = expected.indexOf('#');
            if (end < 1 || !page.getValue().asText("").startsWith(expected.substring(0, end + 1))) return false;
        }
        return receipts.size() == 2 && receipts.contains(new Receipt(
                Check.INITIAL, event.attempt().revision(), event.attempt().calls().coordinator().toString(),
                "sha256:" + digest(packet.path("coordinator"))));
    }

    // A known error needs correction. Only missing evidence warrants this choice.
    static boolean fault(JsonNode data) {
        for (var ids : data.path("faults")) if (!ids.isEmpty()) return true;
        for (String key : List.of("rows", "rulings", "rechecks")) {
            for (var result : data.path(key).findValues("result")) if ("FAIL".equals(result.asText().strip())) return true;
        }
        return false;
    }

    private static Coverage measure(Context c, ReferenceStageInventory index, Freeze freeze,
                                    ReferenceStageTable initial, JsonNode entry) throws IOException {
        var expected = initial.table().findings().keySet();
        ReferenceStageTable blind;
        try {
            blind = ReferenceStageTable.read(c, index, freeze, ReferenceStageArchive.restore(entry), digest(entry));
        } catch (ReferenceStageInventory.Missing | ReferenceStageSources.OutsideRegistration missing) {
            return new Coverage(0, expected.size(), null);
        }
        int passed = 0;
        Cell missing = null;
        for (var cell : expected) {
            var finding = blind.table().findings().get(cell);
            var id = cell.subject().split("#", 2)[0];
            if (finding != null && finding.verdict() == Verdict.PASS
                    && initial.locations().get(id).startsWith("sha256:" + finding.evidenceSha256() + "#")) {
                passed++;
            } else if (missing == null || ORDER.compare(cell, missing) < 0) missing = cell;
        }
        return new Coverage(passed, expected.size(), missing);
    }
}
