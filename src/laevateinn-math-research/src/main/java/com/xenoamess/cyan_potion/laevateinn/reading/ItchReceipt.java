package com.xenoamess.cyan_potion.laevateinn.reading;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** An itch install manifest is an index of local files, never proof of a purchase. */
record ItchReceipt(long gameId, long uploadId, String title, String author, String channel,
                   String url, List<Path> files, int skipped) {
    // Keep a corrupt gzip from expanding without bound into a JSON tree. No limit on book sizes here.
    private static final int MAX_METADATA = 16 * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder().streamReadConstraints(
            StreamReadConstraints.builder().maxDocumentLength(MAX_METADATA).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> BOOKS = Set.of("book", "books", "comic", "comics", "document", "documentation");
    private static final Pattern SUPPORT = Pattern.compile(
            "(?i)(?:read[-_ ]?me|licen[cs]e|eula|changelog|changes|credits|copyright|notice|install)(?:[._ -].*)?");
    private static final Set<String> INTERNAL = Set.of("runtime", "node_modules", "engine", "lib", "licenses",
            "libraries", "vendor", "jre", "jdk", "redist", "third_party", "third-party", "__macosx");

    static Path file(Path root) {
        return root.resolve(".itch/receipt.json.gz");
    }

    static List<Path> preferences(Path file) throws IOException {
        var result = new ArrayList<Path>();
        JsonNode prefs = JSON.readTree(RecoveryFiles.read(file, MAX_METADATA));
        for (var location : prefs.path("installLocations")) {
            String value = location.isTextual() ? location.textValue() : location.path("path").asText("");
            try {
                Path path = Path.of(value);
                if (path.isAbsolute() && path.equals(path.normalize())) result.add(path);
            } catch (InvalidPathException invalid) {
                // A stale location from another platform must not hide valid locations.
            }
        }
        return result;
    }

    static ItchReceipt read(Path folder) throws IOException {
        JsonNode receipt;
        try (var stream = new GZIPInputStream(new ByteArrayInputStream(
                RecoveryFiles.read(file(folder), MAX_METADATA)))) {
            receipt = JSON.readTree(stream);
        }
        JsonNode game = receipt.path("game"), upload = receipt.path("upload");
        long gameId = game.path("id").asLong(), uploadId = upload.path("id").asLong();
        if (gameId <= 0 || uploadId <= 0 || !receipt.path("files").isArray()) {
            throw new IOException("Invalid itch installation receipt.");
        }
        boolean isBook = BOOKS.contains(upload.path("type").asText())
                || BOOKS.contains(game.path("classification").asText());
        var user = game.path("user");
        String author = text(user, "displayName", text(user, "username", ""));
        String title = isBook && BOOKS.contains(game.path("classification").asText())
                ? text(game, "title", "") : text(upload, "displayName", "");
        List<Path> files = new ArrayList<>();
        int skipped = 0;
        for (var entry : receipt.path("files")) {
            String value = entry.isTextual() ? entry.textValue() : entry.path("path").asText("");
            if (!BookReader.supports(value)) continue;
            try {
                Path relative = Path.of(value.replace('\\', '/'));
                if (relative.getRoot() != null || !relative.equals(relative.normalize())
                        || value.contains(":") || relative.startsWith("..")) {
                    skipped++;
                    continue;
                }
                if (!readableAttachment(relative, isBook)) continue;
                files.add(ReadingShelf.checkedFile(folder.resolve(relative)));
            } catch (IOException | InvalidPathException unavailable) {
                skipped++;
            }
        }
        return new ItchReceipt(gameId, uploadId, title, author, text(upload, "channelName", ""),
                projectUrl(game.path("url").asText("")), files, skipped);
    }

    private static boolean readableAttachment(Path path, boolean isBook) {
        for (var part : path) {
            String name = part.toString().toLowerCase(Locale.ROOT);
            if (name.startsWith(".") || INTERNAL.contains(name)) return false;
        }
        String name = path.getFileName().toString();
        if (SUPPORT.matcher(name).matches()) return false;
        // Game manifests often contain thousands of internal text/configuration files.
        String format = BookReader.extension(name);
        return isBook || !format.equals("txt") && !format.equals("md");
    }

    private static String text(JsonNode node, String key, String fallback) {
        String value = node.path(key).asText("").strip().replaceAll("\\p{Cntrl}", " ");
        return value.isEmpty() ? fallback : value;
    }

    private static String projectUrl(String value) {
        try {
            URI uri = URI.create(value);
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getUserInfo() == null
                    && uri.getPort() < 0 && uri.getHost() != null && uri.getHost().endsWith(".itch.io")
                    && uri.getPath().matches("/[a-zA-Z0-9_-]+/?")) {
                return "https://" + uri.getHost() + uri.getPath();
            }
        } catch (IllegalArgumentException invalid) {
            // A bad optional project URL does not invalidate an offline book.
        }
        return "";
    }
}
