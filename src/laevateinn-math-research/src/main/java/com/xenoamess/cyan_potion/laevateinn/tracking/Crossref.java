package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Finding;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Query;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Result;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Public Crossref metadata only. The cited-by count does not identify the citing works. */
final class Crossref {
    private static final String WORKS = "https://api.crossref.org/v1/works";

    private Crossref() { }

    static URI uri(Query query) {
        String term = URLEncoder.encode(query.term(), UTF_8);
        if (query.kind() == Kind.PUBLISHED) return URI.create(WORKS + "/" + term.replace("%2F", "/"));
        // Sample the same bounded window on every round. A publication date is not an indexing cursor.
        return URI.create(WORKS + "?query.bibliographic=" + term + "&rows=" + query.limit()
                + "&sort=published&order=desc&select=DOI,title");
    }

    static Result parse(Query query, JsonNode body) throws IOException {
        boolean published = query.kind() == Kind.PUBLISHED;
        String expectedType = published ? "work" : "work-list";
        if (body == null || !"ok".equals(body.path("status").textValue())
                || !expectedType.equals(body.path("message-type").textValue())) {
            throw incomplete();
        }
        JsonNode message = body.path("message");
        if (published) {
            long count = count(message.path("is-referenced-by-count"));
            Finding finding = finding(message, "Crossref 收录的被引次数为 " + count + "，待查原文。");
            if (!finding.work().equals("doi:" + query.term())) throw incomplete();
            return new Result(List.of(finding));
        }

        JsonNode items = message.path("items");
        long total = count(message.path("total-results"));
        if (!items.isArray() || items.size() != Math.min(query.limit(), total)) throw incomplete();
        var results = new ArrayList<Finding>();
        for (JsonNode item : items) {
            results.add(finding(item, "Crossref 书目线索，待查原文。"));
        }
        return new Result(results);
    }

    private static long count(JsonNode value) throws IOException {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) throw incomplete();
        return value.longValue();
    }

    private static Finding finding(JsonNode item, String change) throws IOException {
        String doi = item.path("DOI").textValue();
        if (!WatchTarget.validDoi(doi)) throw incomplete();
        doi = doi.toLowerCase(Locale.ROOT);
        JsonNode titles = item.path("title");
        if (!titles.isMissingNode() && !titles.isArray()) throw incomplete();
        String title = titles.isEmpty() ? doi : titles.get(0).textValue();
        try {
            // Ignore publisher-supplied links; resolve only the validated DOI.
            return new Finding("doi:" + doi, "版本待核", change, title, "https://doi.org/" + doi);
        } catch (IllegalArgumentException malformed) {
            throw incomplete();
        }
    }

    private static IOException incomplete() {
        return new IOException("Crossref 书目记录不完整或与查询不符。");
    }
}
