package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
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

    static URI work(String doi) {
        return URI.create(WORKS + "/" + URLEncoder.encode(doi, UTF_8).replace("%2F", "/"));
    }

    static URI uri(Query query) {
        if (query.kind() == Kind.PUBLISHED) return work(query.term());
        String term = URLEncoder.encode(query.term(), UTF_8);
        // Sample the same bounded window on every round. A publication date is not an indexing cursor.
        return URI.create(WORKS + "?query.bibliographic=" + term + "&rows=" + query.limit()
                + "&sort=published&order=desc&select=DOI,title");
    }

    private static JsonNode message(JsonNode body, String expectedType) throws IOException {
        if (body == null || !"ok".equals(body.path("status").textValue())
                || !expectedType.equals(body.path("message-type").textValue()) || !body.path("message").isObject()) {
            throw incomplete();
        }
        return body.get("message");
    }

    static Result parse(Query query, JsonNode body) throws IOException {
        boolean published = query.kind() == Kind.PUBLISHED;
        JsonNode message = message(body, published ? "work" : "work-list");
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

    static ObjectNode updates(String doi, JsonNode body) throws IOException {
        JsonNode record = message(body, "work");
        if (!doi.equalsIgnoreCase(checkedDoi(record))) throw incomplete();
        var result = JsonNodeFactory.instance.objectNode().put("DOI", doi);
        var titles = result.putArray("title");
        if (record.has("title")) {
            if (!record.get("title").isArray()) throw incomplete();
            for (var title : record.get("title")) titles.add(text(title));
        }
        // An unlinked correction can have its own DOI. Provide journal identifiers for a
        // second, independently sourced search, never a publisher-supplied URL or author list.
        journal(record, result);
        for (String direction : List.of("updated-by", "update-to")) {
            var updates = result.putArray(direction);
            if (!record.has(direction)) continue;
            if (!record.get(direction).isArray()) throw incomplete();
            for (var update : record.get(direction)) {
                var item = updates.addObject().put("DOI", checkedDoi(update)).put("type", text(update.path("type")));
                for (String key : List.of("source", "label")) {
                    if (update.has(key)) item.put(key, text(update.get(key)));
                }
                if (update.has("updated")) copyDate(update.get("updated"), item.putObject("updated"));
            }
        }
        if (record.has("update-policy")) result.put("update-policy", text(record.get("update-policy")));
        return result.put("note", "仅列 Crossref 本次返回的更新记录。缺少记录不能证明从未更正或撤稿。");
    }

    private static void journal(JsonNode record, ObjectNode result) {
        // The deposited issue may be a combined issue (e.g. 4-5). Preserve the original spelling.
        for (String name : List.of("volume", "issue", "page", "article-number")) {
            String value = record.path(name).textValue();
            if (value != null && value.length() <= 64 && value.matches("[\\p{L}0-9][\\p{L}0-9 .()/,–—-]*")
                    && value.matches(".*[0-9].*")) {
                try {
                    OutboundMaterial.check(value, true);
                    result.put(name, value);
                } catch (IOException ignored) {
                    // Skip unusable hints independently of any update notices.
                }
            }
        }
        var year = record.at("/issued/date-parts/0/0");
        if (year.isIntegralNumber() && year.canConvertToInt() && year.intValue() >= 1000 && year.intValue() <= 9999) {
            result.put("issuedYear", year.intValue());
        }
        for (String name : List.of("container-title", "ISSN")) {
            var fields = record.path(name);
            if (!fields.isArray()) continue;
            var values = JsonNodeFactory.instance.arrayNode();
            for (var field : fields) {
                try {
                    var value = text(field);
                    if (name.equals("ISSN") && !value.matches("[0-9]{4}-[0-9]{3}[0-9X]")) continue;
                    OutboundMaterial.check(value, true);
                    values.add(value);
                } catch (IOException ignored) {
                    // Optional search hints must not hide a valid correction or retraction.
                }
            }
            if (!values.isEmpty()) result.set(name, values);
        }
    }

    // Project the nested date as well. No unrecognized object from the server reaches the caller.
    private static void copyDate(JsonNode value, ObjectNode result) throws IOException {
        if (value.has("date-parts")) {
            var dates = value.get("date-parts");
            if (!dates.isArray() || dates.size() != 1) throw incomplete();
            var parts = dates.get(0);
            if (!parts.isArray() || parts.isEmpty() || parts.size() > 3) throw incomplete();
            var row = result.putArray("date-parts").addArray();
            for (var part : parts) {
                if (!part.isIntegralNumber() || !part.canConvertToInt()) throw incomplete();
                row.add(part.intValue());
            }
        }
        if (value.has("date-time")) result.put("date-time", text(value.get("date-time")));
        if (value.has("timestamp")) {
            var timestamp = value.get("timestamp");
            if (!timestamp.isIntegralNumber() || !timestamp.canConvertToLong()) throw incomplete();
            result.put("timestamp", timestamp.longValue());
        }
        if (result.isEmpty()) throw incomplete();
    }

    private static String text(JsonNode field) throws IOException {
        String value = field.textValue();
        if (value == null || value.isBlank() || value.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE)) {
            throw incomplete();
        }
        OutboundMaterial.check(value, false);
        return value;
    }

    private static String checkedDoi(JsonNode record) throws IOException {
        String value = text(record.path("DOI"));
        if (!WatchTarget.validDoi(value)) throw incomplete();
        return value;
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
