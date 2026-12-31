package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** No DNS lookup while recognizing a bibliography entry or checking a stored receipt. */
final class PublicAddress {
    private static final Pattern DOI = Pattern.compile(
            "(?i)(?:doi: ?|https://doi\\.org/)?(10\\.[0-9]{4,9}/[-._;()/:a-z0-9]+)");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)(?:^|[./_-])(?:log[-_]?in|sign[-_]?in|oauth2?|sso|auth(?:entication|enticate|orize)?|"
            + "shibboleth|saml|password|accounts?|paywall|purchase|checkout|payments?|subscribe|subscription|token|session)(?:$|[./_-])");
    private static final Set<String> SPECIAL = Set.of("arxiv.org", "www.arxiv.org",
            "dmtcs.episciences.org", "doi.org", "dx.doi.org");

    private PublicAddress() { }

    static Optional<URI> publication(String origin) {
        if (origin == null) return Optional.empty();
        var doi = DOI.matcher(origin);
        if (doi.matches()) {
            String id = doi.group(1).toLowerCase(Locale.ROOT);
            // A malformed identifier must never bypass the official version checks.
            if (id.startsWith("10.48550/") || id.startsWith("10.46298/dmtcs.") || id.contains("/arxiv."))
                return Optional.empty();
            return parse("https://doi.org/" + id);
        }
        return parse(origin).filter(uri -> !SPECIAL.contains(uri.getHost()));
    }

    static Optional<URI> parse(String value) {
        if (value == null) return Optional.empty();
        try {
            URI uri = URI.create(value);
            // Reuse the search privacy checks, but never fetch a URL with its query silently stripped.
            if (!"https".equalsIgnoreCase(uri.getScheme()) || ResponsesClient.publicPage(value).isEmpty()
                    || !(uri.getHost().equals(uri.getRawAuthority()) || (uri.getHost() + ":443").equals(uri.getRawAuthority()))
                    || uri.getRawFragment() != null
                    || uri.getRawQuery() != null && !uri.getRawQuery().matches("(?i)download(?:=1|=true)?|format=pdf")
                    || !uri.normalize().equals(uri)) return Optional.empty();
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            String path = uri.getPath();
            if (!host.matches("[a-z0-9.-]+\\.[a-z]{2,}") || host.endsWith(".invalid")
                    || PRIVATE.matcher(host).find() || PRIVATE.matcher(path).find()
                    || path.matches("(?s).*/\\.{1,2}(?:/.*)?") || path.contains("//")
                    || path.contains("="))
                return Optional.empty();
            String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
            return Optional.of(URI.create("https://" + host + uri.getRawPath() + query));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    static URI resolve(URI base, String location) throws IOException {
        try {
            return parse(base.resolve(location).toString()).orElseThrow(IOException::new);
        } catch (IllegalArgumentException invalid) {
            throw new IOException();
        }
    }

    /** Reject mixed answers too. The configured proxy is a route, never a publication destination. */
    static void checkNetwork(URI uri) throws IOException {
        var addresses = InetAddress.getAllByName(uri.getHost());
        if (addresses.length == 0) throw new IOException();
        for (var address : addresses) if (!publicAddress(address)) throw new IOException();
    }

    static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isSiteLocalAddress()
                || address.isLinkLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
        if (bytes.length == 4) {
            return a != 0 && a < 224 && !(a == 100 && b >= 64 && b <= 127)
                    && !(a == 192 && (b == 0 && (c == 0 || c == 2) || b == 88 && c == 99))
                    && !(a == 198 && (b == 18 || b == 19 || b == 51 && c == 100))
                    && !(a == 203 && b == 0 && c == 113);
        }
        // Global unicast only, excluding transition mechanisms and documentation prefixes.
        return (a & 0xe0) == 0x20 && !(a == 0x20 && (b == 2 || b == 1 && (c < 2
                || c == 0x0d && (bytes[3] & 255) == 0xb8))) && !(a == 0x3f && (b & 0xf0) == 0xf0);
    }
}
