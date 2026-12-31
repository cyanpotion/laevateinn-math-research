package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;

import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Only term may leave the local watch list. Paper identifiers and subject filters stay private. */
public record WatchTarget(LiteratureWatch.Kind kind, String paperId, String term, String subject) {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private static final Pattern INVALID = Pattern.compile("[\\p{C}\\p{Zl}\\p{Zp}]");
    private static final Pattern LINK = Pattern.compile(
            "(?iu)://|\\b(?:https?|ftp|file|mailto|data|javascript):|\\bwww\\.|[\\\\@]"
                    + "|(?:^|[\\s(])(?:~|\\.\\.?)?/\\S|\\b[\\p{L}\\d][\\p{L}\\d-]*\\.[a-z]{2,}\\b"
                    + "|\\b(?:localhost|(?:\\d{1,3}\\.){3}\\d{1,3})(?=[:/])"
                    + "|(?:^|[\\s(])(?:researches|paper_lessons_learned|\\.laevateinn)/");
    private static final Pattern DOI = Pattern.compile("10\\.[0-9]{4,9}/[-._;()/:a-zA-Z0-9+]+");
    private static final Pattern UNSAFE_SEGMENT = Pattern.compile("/(?:\\.{1,2})?(?:/|$)");

    public WatchTarget {
        if (!validId(paperId) || subject == null || (!subject.isEmpty()
                && (kind != LiteratureWatch.Kind.PUBLISHED || !validText(subject)))) {
            throw new IllegalArgumentException("请核对追踪论文编号和学科。");
        }
        term = validatedTerm(kind, term);
    }

    public static WatchTarget active(String paperId, String term) {
        return new WatchTarget(LiteratureWatch.Kind.ACTIVE, paperId, term, "");
    }

    static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    static boolean validText(String value) {
        return value != null && value.length() <= 256 && !INVALID.matcher(value).find()
                && !Normalizer.normalize(value, Normalizer.Form.NFKC).isBlank();
    }

    /** Incoming references can include preprints. Only verified journal DOIs can be watched. */
    static boolean validDoi(String value) {
        return value != null && value.length() <= 256 && DOI.matcher(value).matches()
                && !UNSAFE_SEGMENT.matcher(value).find();
    }

    /** A one-time lookup can check a preprint without treating it as a journal publication. */
    public static String publicationDoi(String value) {
        if (!validDoi(value) || ResponsesClient.publicPage("https://doi.org/" + value).isEmpty())
            throw new IllegalArgumentException("请核对公开 DOI。");
        String doi = value.toLowerCase(Locale.ROOT);
        if (doi.startsWith("10.48550/arxiv.") && "arXiv".equals(PublicPreprint.provider(doi))
                || doi.matches("10\\.5281/zenodo\\.[1-9][0-9]*")) return doi;
        return validatedTerm(LiteratureWatch.Kind.PUBLISHED, doi);
    }

    public static String validatedTerm(LiteratureWatch.Kind kind, String term) {
        if (kind == null || !validText(term)) {
            throw new IllegalArgumentException("请用一行填写公开检索词或期刊 DOI，最多 256 个字符。");
        }
        if (kind == LiteratureWatch.Kind.PUBLISHED) {
            if (!validDoi(term)) throw new IllegalArgumentException("请核对期刊 DOI。");
            term = term.toLowerCase(Locale.ROOT);
            if (term.startsWith("10.5281/zenodo.") || term.startsWith("10.5072/zenodo.")
                    || term.startsWith("10.48550/arxiv.")) {
                throw new IllegalArgumentException("发表追踪只使用期刊 DOI。");
            }
        } else if (LINK.matcher(Normalizer.normalize(term, Normalizer.Form.NFKC)).find()) {
            throw new IllegalArgumentException("公开检索词不能包含链接或文件路径。");
        }
        try {
            OutboundMaterial.check(term, true);
        } catch (IOException unsafe) {
            throw new IllegalArgumentException("请从公开检索词中移除私人资料。");
        }
        return term;
    }

    /** Read effective publication events only, without carrying over submission evidence or titles. */
    public static List<WatchTarget> publications(Path profile, Instant now) throws IOException {
        var targets = new ArrayList<WatchTarget>();
        var seen = new HashSet<String>();
        for (var attempt : SubmissionLedger.asOf(new SubmissionLedger(profile).timelines(), now)) {
            var timeline = attempt.current();
            if (timeline.status() != SubmissionLedger.Type.PUBLISHED) continue;
            var event = timeline.events().getLast();
            var article = event.article();
            if (article == null || !event.confirmed() || article.journalDoi().isEmpty()) continue;
            var ranking = article.ranking();
            String subject = ranking != null && ranking.source().confirmedByPlayer() && validText(ranking.subject())
                    ? ranking.subject() : "";
            try {
                var target = new WatchTarget(LiteratureWatch.Kind.PUBLISHED, timeline.registration().paperId(),
                        article.journalDoi(), subject);
                if (seen.add(target.paperId() + "/" + target.term())) targets.add(target);
            } catch (IllegalArgumentException unsupported) {
                // Older local identifiers can be readable in the ledger but unsafe as public queries.
            }
        }
        return List.copyOf(targets);
    }

    @Override public String toString() { return "Private literature watch target"; }
}
