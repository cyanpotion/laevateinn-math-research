package com.xenoamess.cyan_potion.laevateinn.provider;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.tracking.WatchTarget;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Offline extraction only. Neither the raw bibliography nor the supplied URLs are network destinations. */
record PublicationIdentifiers(List<String> dois, List<Integer> gaps) {
    private static final Pattern SOURCE = Pattern.compile(
            "(?iU)(?:^|(?<=[\\s{(\\[<\"'，,；;]))(?:doi\\h*[:=]\\h*)?"
                    + "(?:https?://|10\\.\\d+/|arxiv:\\h*)[^\\s}\\]>\"'，,；。]++");
    private static final Pattern PATH_DOI = Pattern.compile("(?<=/)10\\.[0-9]{4,9}/.+");

    static PublicationIdentifiers parse(String text) {
        var identifiers = new LinkedHashSet<String>();
        var gaps = new ArrayList<Integer>();
        int lineNumber = 0;
        for (var line : text.split("\\R")) {
            lineNumber++;
            if (line.isBlank()) continue;
            try {
                OutboundMaterial.check(line, true);
            } catch (IOException privateLine) {
                gaps.add(lineNumber);
                continue;
            }
            // A semicolon may also be part of the DOI suffix.
            var source = SOURCE.matcher(line.replaceAll("(?i);(?=10\\.\\d{4,9}/|https?://|doi:|arxiv:)", " "));
            boolean found = false;
            boolean invalid = false;
            while (source.find()) {
                try {
                    identifiers.add(doi(source.group()));
                    found = true;
                } catch (IllegalArgumentException ignored) {
                    invalid = true;
                }
            }
            if (!found || invalid) gaps.add(lineNumber);
        }
        return new PublicationIdentifiers(List.copyOf(identifiers), List.copyOf(gaps));
    }

    private static String doi(String token) {
        String value = token.toLowerCase(Locale.ROOT).replaceFirst("^doi\\h*[:=]\\h*", "");
        int end = value.length();
        while (end > 0 && ".;".indexOf(value.charAt(end - 1)) >= 0) end--;
        value = value.substring(0, end);
        if (value.endsWith(")") && value.chars().filter(c -> c == ')').count()
                > value.chars().filter(c -> c == '(').count()) value = value.substring(0, value.length() - 1);
        if (value.startsWith("http")) {
            // Never extract an identifier from a query parameter, fragment, signed or local URL.
            var uri = URI.create(ResponsesClient.publicPage(value).orElseThrow(IllegalArgumentException::new));
            String path = uri.getPath();
            if (uri.getHost().matches("(?:www\\.)?arxiv\\.org") && path.matches("/(?:abs|pdf)/.+")) {
                value = "arxiv:" + path.substring(5).replaceFirst("\\.pdf$", "");
            } else {
                var match = PATH_DOI.matcher(path);
                if (!match.find()) throw new IllegalArgumentException();
                value = match.group();
            }
        }
        if (value.startsWith("arxiv:")) {
            // The registered DOI covers the work, not the particular arXiv revision.
            value = "10.48550/arxiv." + value.substring(6).stripLeading().replaceFirst("v[1-9][0-9]*$", "");
        }
        return WatchTarget.publicationDoi(value);
    }

    @Override public String toString() { return "Public lookup identifiers"; }
}
