package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Offline inventory for one work. A candidate address alone establishes neither identity nor support.
 *
 * @param description original entry without the trailing primary URL, for edition comparisons
 * @param candidates registration address first, then other explicit sources and DOI resolvers
 * @param dois distinct identifiers in manuscript order, keeping their first spelling
 * @param dated whether a year appears outside the links and identifiers
 */
public record BibliographySources(String description, List<String> candidates, List<String> dois, boolean dated) {
    private static final String DOI = "\\b10\\.[0-9]{4,9}/\\S++";
    private static final Pattern IDENTIFIER = Pattern.compile("(?U)" + DOI);
    private static final Pattern SOURCE = Pattern.compile("(?iU)\\b[a-z][a-z0-9+.\\-]*+://\\S*+|(?<![/@=\\\\])" + DOI);
    private static final Pattern YEAR = Pattern.compile("\\b[12][0-9]{3}\\b");
    private static final String RESOLVER = "https://doi.org/";

    @Override public String toString() { return "BibliographySources[private]"; }

    /**
     * @param entry text following the bibliography number
     * @return sources with the last explicit HTTPS link as primary, or the first DOI when no link was supplied
     * @throws IOException if a link is malformed or the work has no usable address
     */
    public static BibliographySources parse(String entry) throws IOException {
        var links = new LinkedHashSet<String>();
        var ids = new LinkedHashMap<String, String>();
        var resolvers = new LinkedHashSet<String>();
        var metadata = new StringBuilder();
        var source = SOURCE.matcher(entry);
        int end = 0;
        String description = entry;
        while (source.find()) {
            metadata.append(entry, end, source.start()).append(' ');
            end = source.end();
            String token = unpunctuated(source.group());
            if (token.startsWith("10.")) {
                if (token.contains("?") || token.contains("#") || token.contains("@")
                        || ResponsesClient.publicPage(RESOLVER + token).isEmpty()) {
                    throw new IOException("请核对书目中的 DOI，去除查询参数、账号和私人标识。");
                }
                add(ids, token);
                continue;
            }
            URI address;
            try {
                address = URI.create(token);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("请核对书目中各条 HTTPS 来源地址。");
            }
            if (!"https".equals(address.getScheme()) || address.getHost() == null || address.getUserInfo() != null) {
                throw new IOException("请核对书目中各条 HTTPS 来源地址。");
            }
            links.addFirst(token);
            if (end == entry.length()) description = entry.substring(0, source.start()).stripTrailing();
            // Neither private paths nor query parameters may become independent resolver requests.
            if (ResponsesClient.publicPage(token).isPresent()) {
                var doi = IDENTIFIER.matcher(address.getRawPath());
                if (doi.find()) {
                    String id = unpunctuated(doi.group());
                    add(ids, id);
                    if (token.equalsIgnoreCase(RESOLVER + id)) resolvers.add(id.toLowerCase(Locale.ROOT));
                }
            }
        }
        metadata.append(entry, end, entry.length());
        for (var id : ids.values()) {
            String url = RESOLVER + id;
            if (!resolvers.contains(id.toLowerCase(Locale.ROOT)) && !id.contains("?") && !id.contains("#")
                    && ResponsesClient.publicPage(url).isPresent()) links.add(url);
        }
        if (links.isEmpty()) throw new IOException("请为每条书目列出 HTTPS 来源或 DOI。");
        return new BibliographySources(description, List.copyOf(links), List.copyOf(ids.values()),
                YEAR.matcher(metadata).find());
    }

    private static void add(LinkedHashMap<String, String> ids, String doi) {
        if (!doi.endsWith("/")) ids.putIfAbsent(doi.toLowerCase(Locale.ROOT), doi);
    }

    // Drop surrounding citation punctuation, preserving balanced parentheses inside a DOI or URL.
    private static String unpunctuated(String token) {
        int end = token.length();
        while (end > 0 && ".,;，。；".indexOf(token.charAt(end - 1)) >= 0) end--;
        if (end > 0 && token.charAt(end - 1) == ')') {
            int balance = 0;
            for (int i = 0; i < end; i++) {
                if (token.charAt(i) == '(') balance++;
                if (token.charAt(i) == ')') balance--;
            }
            while (balance < 0 && end > 0 && token.charAt(end - 1) == ')') {
                balance++;
                end--;
            }
        }
        return token.substring(0, end);
    }
}
