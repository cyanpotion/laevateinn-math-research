package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.review.ReviewScorer;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;

/** For the coordinator only, after the new independent review has been submitted. */
public record ReviewPair(String previous, Map<String, String> observations) {
    private static final String RECEIPT = "# 本版核对码 ";

    public ReviewPair {
        observations = Collections.unmodifiableMap(new LinkedHashMap<>(observations));
    }

    /** The caller binds previousId to the preceding automatic request in the workflow journal. */
    public static ReviewPair load(Notebook notebook, String id, int edition, Path home, Path profile,
                                  String previousId, JsonNode blind) throws IOException {
        if (!ReviewStageArchive.automatic(previousId) || blind == null || !blind.path("scores").isObject()
                || !blind.path("basis").isTextual()) return null;
        try {
            var archive = new ReviewHistory(profile, id);
            var snapshot = archive.snapshot();
            if (snapshot.entries().isEmpty()) return null;
            var last = snapshot.entries().getLast();
            var result = last.result();
            var input = result.input();
            if (last.edition() != edition || !previousId.equals(input.reviewId()) || !result.missing().isEmpty())
                return null;
            var sheet = ReviewDesk.Sheet.read(last.comments());
            if (!previousId.equals(sheet.id()) || sheet.decision() == null || sheet.unfinished()
                    || ScoreForm.missingReasons(sheet.scores()) != 0
                    || !sameBasis(input.evidenceBasis(), sheet.comments(), blind.get("basis").textValue().strip()))
                return null;

            var scorer = new ReviewScorer(home, profile);
            var revision = ReviewRevision.current(notebook, id, edition);
            if (!scorer.isCurrent(result, id, revision) || !ReviewStageArchive.matches(notebook, id, last)) return null;
            // Reparse the exact committed fields under today's rubric before using any stored label or reason.
            var parsed = ScoreForm.parse(home.resolve("math_research_public"), scorer.snapshot(),
                    id, revision, previousId, sheet.scores());
            if (!input.equals(parsed)) return null;
            var checked = scorer.evaluate(parsed, null);
            if (!checked.missing().isEmpty() || !checked.scores().equals(result.scores())) return null;
            var changes = differences(sheet.scores(), blind.get("scores"));
            if (changes.isEmpty() || !archive.snapshot().digest().equals(snapshot.digest())
                    || !scorer.isCurrent(result, id, ReviewRevision.current(notebook, id, edition))) return null;
            return new ReviewPair(previousId, changes);
        } catch (IllegalArgumentException invalid) {
            return null;
        } catch (IOException unavailable) {
            // Optional comparison must not release unverified evidence, including a dirty Git copy.
            if (Thread.currentThread().isInterrupted()) throw unavailable;
            return null;
        }
    }

    private static boolean sameBasis(String before, String comments, String current) {
        if (before == null || current.isBlank()) return false;
        var codes = comments.lines().map(String::strip).filter(line -> line.startsWith("# 本版核对码")).toList();
        if (before.startsWith("EXT1-")) {
            return before.matches("EXT1-[0-9a-f]{64}") && current.matches("RV1-[0-9a-f]{64}")
                    && codes.size() == 1 && codes.getFirst().equals(RECEIPT + current);
        }
        return codes.isEmpty() && !current.startsWith("RV1-") && before.equals(current);
    }

    private static Map<String, String> differences(String form, JsonNode scores) throws IOException {
        var reasons = new LinkedHashMap<String, String>();
        ScoreForm.observations(form).filter(e -> e.getKey().startsWith("依据·"))
                .forEach(e -> reasons.put(e.getKey().substring("依据·".length()), e.getValue()));
        var changed = new LinkedHashMap<String, String>();
        int fields = 0;
        for (String line : form.lines().map(String::strip).toList()) {
            if (!line.startsWith("基础·") && !line.startsWith("已验证贡献·")) continue;
            fields++;
            int equal = line.indexOf('=');
            String field = line.substring(0, equal).strip();
            String prior = line.substring(equal + 1).strip();
            var score = scores.path(field).path("score");
            if ("不适用".equals(prior)) {
                if (!prior.equals(score.textValue())) return Map.of();
                continue;
            }
            if (!score.isNumber() || !Double.isFinite(score.asDouble())) return Map.of();
            BigDecimal current = score.decimalValue();
            if (current.signum() < 0 || current.compareTo(BigDecimal.valueOf(5)) > 0
                    || current.multiply(BigDecimal.TWO).stripTrailingZeros().scale() > 0) return Map.of();
            if (new BigDecimal(prior).compareTo(current) == 0) continue;
            String reason = reasons.get(field);
            if (reason == null) return Map.of();
            OutboundMaterial.check(reason, true);
            changed.put(field, "上轮原分 " + prior + "，本轮原分 " + current.stripTrailingZeros().toPlainString()
                    + "。上轮依据为" + reason);
        }
        return fields == scores.size() ? changed : Map.of();
    }

    public String material() {
        var text = new StringJoiner("\n");
        text.add("同版两次独立审稿的原分差异。上轮依据仅供核查，请对照本版原文判断。");
        text.add("上一次自动审稿编号 previous=" + previous);
        observations.forEach((label, note) -> text.add(label + "　" + note));
        return text.toString();
    }

    @Override public String toString() { return "ReviewPair[dimensions=" + observations.size() + "]"; }
}
