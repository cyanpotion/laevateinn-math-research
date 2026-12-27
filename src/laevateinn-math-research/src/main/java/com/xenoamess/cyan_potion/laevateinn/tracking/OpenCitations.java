package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Finding;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Query;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Result;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** OpenCitations Index v2 incoming citations. The index supplies identifiers, not article text. */
final class OpenCitations {
    private static final Pattern OMID = Pattern.compile("omid:br/[0-9]{1,64}");

    private OpenCitations() { }

    static URI uri(Query query) {
        // "creation" is the citing work's publication date. Older works can enter the index later.
        String doi = URLEncoder.encode(query.term(), UTF_8).replace("%2F", "/");
        return URI.create("https://api.opencitations.net/index/v2/citations/doi:" + doi);
    }

    static Result parse(Query query, JsonNode body) throws IOException {
        if (body == null || !body.isArray() || body.size() > query.limit()) {
            throw new IOException("OpenCitations 返回格式异常或引用记录超出本次上限。");
        }
        var findings = new LinkedHashSet<Finding>();
        String target = "doi:" + query.term();
        for (JsonNode row : body) {
            if (Arrays.stream(identifiers(row, "cited")).noneMatch(target::equals)) {
                throw new IOException("OpenCitations 被引作品与跟踪 DOI 不符。");
            }
            String work = citingWork(identifiers(row, "citing"));
            String url = work.startsWith("doi:") ? "https://doi.org/" + work.substring(4)
                    : "https://w3id.org/oc/meta/" + work.substring(5);
            try {
                findings.add(new Finding(work, "版本待核", "引用线索，待查原文", "施引论文 " + work, url));
            } catch (IllegalArgumentException unsafe) {
                throw new IOException("OpenCitations 施引作品标识不安全。");
            }
        }
        return new Result(List.copyOf(findings));
    }

    private static String[] identifiers(JsonNode row, String field) throws IOException {
        String value = row.path(field).textValue();
        if (value == null || value.isBlank() || value.chars().anyMatch(c -> c < ' ' || c > '~')) {
            throw new IOException("OpenCitations 缺少有效的作品标识。");
        }
        // v2 lists space-separated PIDs. Some responses also prefix each group with [index] =>.
        return value.toLowerCase(Locale.ROOT).replace("; [", " [").split(" +");
    }

    private static String citingWork(String[] ids) throws IOException {
        // A record can carry several DOIs. Keep one stable choice regardless of PID order.
        String doi = null;
        String omid = null;
        for (String id : ids) {
            if (id.startsWith("doi:") && WatchTarget.validDoi(id.substring(4))
                    && (doi == null || id.compareTo(doi) < 0)) {
                doi = id;
            } else if (OMID.matcher(id).matches() && (omid == null || id.compareTo(omid) < 0)) {
                omid = id;
            }
        }
        if (doi != null) return doi;
        if (omid != null) return omid;
        throw new IOException("OpenCitations 缺少可核对的施引作品标识。");
    }
}
