package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A discovery hint can select a public download. Only SourceDesk can bind it to a frozen work. */
record ReferenceSourceCandidates(String address, List<Work> works) {
    record Work(String id, String origin) {
        @Override public String toString() { return id; }
    }
    @Override public String toString() { return "ReferenceSourceCandidates" + works; }

    private static final Pattern DOI = Pattern.compile("(?i)(?:doi:\\h*)?(10\\.\\d{4,9}/\\S+)");

    /** Each address is tried once. One site can be slow without holding up the others. */
    static Map<String, List<ReferenceSourceCandidates>> sites(ReferenceStageInventory index, Stage.Answer answer) {
        var rows = new HashMap<String, JsonNode>();
        var search = new LinkedHashSet<URI>();
        JsonNode proposals = MissingNode.getInstance();
        if (answer != null && !answer.blindReadOnly() && ReferenceSubmission.isAudit(answer.data())) {
            proposals = answer.data().path("sources");
            for (var row : answer.data().path("rows")) {
                String id = row.path("id").asText("").strip();
                if (id.startsWith("R")) rows.put(id, row);
            }
            for (var page : answer.searchSources()) add(search, page);
        }
        var downloads = new LinkedHashMap<URI, List<Work>>();
        for (int i = 0; i < index.works().size(); i++) {
            var reference = index.works().get(i);
            var work = new Work(reference.id(), index.origins().get(i));
            var candidates = new LinkedHashSet<URI>();
            for (var address : index.candidates(i)) add(candidates, address);
            var row = rows.getOrDefault(work.id(), MissingNode.getInstance());
            if (row.isMissingNode() || work.origin().equals(row.path("origin").asText("").strip())) {
                // A missing PDF can prevent the author from filling quote/locator in an audit row.
                addAll(candidates, proposals.path(work.id()));
                addAll(candidates, row.path("sources"));
                // A search can span many papers. Never use a correction index or route all its
                // hits to every R row. Authors can explicitly associate other mirrors via sources.
                for (var page : search) {
                    if (page.toString().equals(row.path("corrections").asText("").strip())) continue;
                    String path = page.getPath().toLowerCase(Locale.ROOT);
                    if (!path.endsWith(".pdf") && !path.contains("/pdf/")) continue;
                    if (index.works().size() == 1 || reference.dois().stream().anyMatch(doi -> identifies(path, doi))) {
                        candidates.add(page);
                    }
                }
            }
            for (var page : candidates) downloads.computeIfAbsent(page, unused -> new ArrayList<>()).add(work);
        }
        var sites = new LinkedHashMap<String, List<ReferenceSourceCandidates>>();
        downloads.forEach((page, works) -> sites.computeIfAbsent(page.getHost().toLowerCase(Locale.ROOT),
                unused -> new ArrayList<>()).add(new ReferenceSourceCandidates(page.toString(), List.copyOf(works))));
        return sites;
    }

    private static boolean identifies(String path, String doi) {
        String id = "/" + doi.toLowerCase(Locale.ROOT);
        return path.endsWith(id) || path.endsWith(id + ".pdf") || path.contains(id + "/");
    }

    private static void addAll(Set<URI> candidates, JsonNode sources) {
        if (sources.isArray()) {
            for (var source : sources) if (source.isTextual()) add(candidates, source.textValue());
        }
    }

    private static void add(Set<URI> candidates, String value) {
        String address = value.strip();
        var doi = DOI.matcher(address);
        if (doi.matches()) address = "https://doi.org/" + doi.group(1);
        if (ReferenceStageInventory.https(address) && ResponsesClient.publicPage(address).isPresent()
                && PublicPreprint.supports(address)) candidates.add(URI.create(address));
    }
}
