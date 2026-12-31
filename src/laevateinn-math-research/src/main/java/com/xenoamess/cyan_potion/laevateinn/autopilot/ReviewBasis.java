package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStageInventory.sha;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Rebuild an anonymous external comparison set without consulting any previous review. */
record ReviewBasis(String material, String externalId, String receiptId) {
    private static final String NUMBER = "[0-9]{1,5}(?:[.][0-9]{1,5}){0,3}";
    private static final String COORDINATE = "(?:(?:p{1,2}[.]?|pages?|sec[.]?|section|§|definition|lemma|"
            + "theorem|thm[.]?|proposition|corollary|定理|引理|定义|命题|推论) *" + NUMBER
            + "(?:[-–]" + NUMBER + ")?|第" + NUMBER + "[页章节])";
    // The opening answer is untrusted. Never send an arbitrary locator, comparison or conclusion to a reviewer.
    private static final Pattern LOCATOR = Pattern.compile("(?i)(?:Definition, )?" + COORDINATE
            + "(?:[,，] *" + COORDINATE + "){0,2}");

    static Optional<ReviewBasis> read(Stage.Context c) throws IOException {
        c.ensureCurrent();
        if (c.edition() < 1) return Optional.empty();
        var book = c.notebook();
        ReferenceStageInventory index;
        try {
            index = ReferenceStageInventory.read(c);
        } catch (ReferenceStageInventory.UnavailableBuild unavailable) {
            // The inventory also reports damaged builds as unavailable. Only a genuinely absent
            // build is a legacy draft. Re-read the registered record with full integrity checks.
            if (book.store().readBuildRecord(c.id(), c.edition(), 64 * 1024).isPresent()) throw unavailable;
            c.ensureCurrent();
            return Optional.empty();
        } catch (ReferenceStageInventory.Missing missing) {
            // A structurally valid bibliography whose PDF coordinates disagree is not a legacy draft.
            try {
                ReferenceStageInventory.checkStructure(book.draft(c.id(), c.edition()).orElseThrow(() -> missing).body());
            } catch (ReferenceStageInventory.Missing invalid) {
                c.ensureCurrent();
                return Optional.empty();
            }
            throw missing;
        }
        String body = book.draft(c.id(), c.edition()).orElseThrow(IOException::new).body();
        var result = build(index, body, opening(c));
        c.ensureCurrent();
        return Optional.of(result);
    }

    private static ReviewBasis build(ReferenceStageInventory index, String body, Map<String, String> hints)
            throws IOException {
        String[] lines = body.split("\\R");
        var sources = new java.util.ArrayList<String>();
        var coordinates = new StringBuilder();
        for (int i = 0; i < index.works().size(); i++) {
            String id = index.works().get(i).id();
            String line = lines[index.sites().get(id).line() - 1].strip();
            // Keep all bibliographic fields and the exact versioned URL, including any query.
            // The comparison key used by public search deliberately drops those details.
            String entry = line.substring(line.indexOf(']') + 1).stripLeading();
            sources.add(sha(entry.getBytes(UTF_8)));
            String hint = hints.get(entry);
            if (hint != null) {
                coordinates.append(id).append(' ').append(hint).append('\n');
            }
        }
        sources.sort(null);
        String external = "EXT1-" + sha(String.join("\n", sources).getBytes(UTF_8));
        String mapping = index.material() + (coordinates.isEmpty() ? "" : "开题检索定位线索（待核原文）\n" + coordinates);
        String receipt = "RV1-" + sha((external + "\n" + index.manifest() + "\n" + mapping).getBytes(UTF_8));
        String material = "外部文献基准 " + external + "\n本版核对码 " + receipt
                + "\n以下只标明本版书目和定位。请独立核对原文，证据不足须明确列出。\n" + mapping;
        OutboundMaterial.check(material, true);
        return new ReviewBasis(material, external, receipt);
    }

    /** Only a receipt-bound opening in this branch can add page hints. Older records may lack a digest. */
    private static Map<String, String> opening(Stage.Context c) throws IOException {
        if (c.run().skipped().contains(1)) return Map.of();
        var history = c.run().history();
        for (int i = history.size() - 1; i >= 0; i--) {
            var event = history.get(i);
            if (event.action() == Action.DERIVE) break;
            if (event.step() != 1 || event.action() != Action.PASS) continue;
            var report = event.report();
            if (report == null || event.attempt() == null) return Map.of();
            var prior = report.receipts().stream().filter(r -> r.check() == Check.PRIOR_WORK).toList();
            if (prior.size() != 1 || !prior.getFirst().location().contains("#")) return Map.of();
            Receipt receipt = prior.getFirst();
            int dispatch = i;
            while (dispatch > 0 && history.get(dispatch - 1).action() != Action.DISPATCH) {
                var pending = history.get(dispatch - 1);
                require(pending.report() == null && event.attempt().equals(pending.attempt()));
                dispatch--;
            }
            String path = "research/opening/attempt-" + dispatch + "-prior.txt";
            require(dispatch > 0 && event.attempt().equals(history.get(dispatch - 1).attempt())
                    && event.attempt().id().equals(c.id() + "-attempt-" + dispatch)
                    && receipt.revision().equals(report.revision()) && receipt.revision().matches("v[1-9][0-9]{0,8}-[a-f0-9]{64}"));
            int edition = Integer.parseInt(receipt.revision().substring(1, receipt.revision().indexOf('-')));
            var store = c.notebook().store();
            require(edition <= c.edition() && receipt.revision().equals(LessonBook.archivedRevision(store, c.id(), edition)));
            String source = String.format(java.util.Locale.ROOT, "editions/v%03d/main.tex", edition);
            require(report.receipts().contains(new Receipt(Check.MANUSCRIPT, receipt.revision(), receipt.source(), source))
                    && report.receipts().contains(new Receipt(Check.BIBLIOGRAPHY, receipt.revision(), receipt.source(),
                    source + "#References")));
            var bytes = store.readCommittedEvidence(c.id(), path).orElseThrow(ReviewBasis::damaged);
            require(receipt.location().equals(path + "#" + sha(bytes)));
            var article = c.notebook().draft(c.id(), edition).orElseThrow(ReviewBasis::damaged);
            return locations(new String(bytes, UTF_8).lines().toList(), article.body());
        }
        return Map.of();
    }

    /** Cross-check the exact opening bibliography and the transport's numbered public pages. */
    private static Map<String, String> locations(List<String> lines, String body) throws IOException {
        var pages = new HashMap<String, String>();
        var hints = new HashMap<String, String>();
        var references = new StringBuilder("# References");
        int reference = 0;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith("检索页 ")) {
                String prefix = "检索页 " + (pages.size() + 1) + "  ";
                require(line.startsWith(prefix));
                String page = line.substring(prefix.length());
                require(ResponsesClient.publicPage(page).filter(page::equals).isPresent());
                pages.put("检索页对照 匹配（检索页 " + (pages.size() + 1) + "）", page);
            }
            if (!line.startsWith("## [")) continue;
            String prefix = "## [" + (++reference) + "] ";
            require(line.startsWith(prefix) && i + 2 < lines.size());
            references.append('\n').append(line.substring(3));
            String entry = line.substring(prefix.length());
            String url = entry.substring(entry.lastIndexOf(' ') + 1);
            String match = pages.get(lines.get(i + 1));
            if (match == null || url.contains("?") || url.contains("#")
                    || ResponsesClient.publicPage(url).filter(match::equals).isEmpty()) continue;
            String field = lines.get(i + 2);
            if (!field.startsWith("原文定位 ")) continue;
            String hint = field.substring("原文定位 ".length());
            if (hint.length() <= 80 && LOCATOR.matcher(hint).matches()) hints.put(entry, hint);
        }
        // A later edition can add the first references. Never turn its opening search pages
        // into locator hints for works that were not cited in the opening manuscript.
        if (reference == 0) require(!pages.isEmpty() && lines.getLast().equals(OpeningStageSearch.NO_MATCH));
        require(body.endsWith(references.toString()));
        return hints;
    }

    private static IOException damaged() {
        return new IOException("开题检索回执与本篇归档不符，请核对开题记录。");
    }

    private static void require(boolean ok) throws IOException {
        if (!ok) throw damaged();
    }

    @Override public String toString() { return "ReviewBasis[" + receiptId + "]"; }
}
