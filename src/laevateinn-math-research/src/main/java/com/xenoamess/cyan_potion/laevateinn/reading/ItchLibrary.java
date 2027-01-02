package com.xenoamess.cyan_potion.laevateinn.reading;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * itch.io's account library. Call on a worker thread and interrupt it to cancel.
 * The account token and temporary download URLs never belong in shelf metadata.
 * @see <a href="https://itch.io/docs/api/serverside">Owned keys and pagination</a>
 * @see <a href="https://github.com/itchio/go-itchio/blob/master/endpoints_uploads.go">Per-key uploads</a>
 * @see <a href="https://github.com/itchio/go-itchio/blob/master/downloads.go">Signed file redirects</a>
 */
public final class ItchLibrary {
    private static final String API = "https://api.itch.io";
    static final long NOTES_GAME = 5876764L;
    static final long NOTES_COLLECTION = 22440658L;
    static final long NOTES_SAMPLE = 22440769L;
    private static final String INVALID = "无法解析 itch.io 的书架数据，请稍后重试。";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final String origin;
    private final ProxySelector network;
    private long nextRequest = System.nanoTime();

    /** @param network current player's network settings */
    public ItchLibrary(ProxySelector network) {
        this.network = Objects.requireNonNull(network);
        origin = API;
    }

    // Tests can replace only the loopback port. No configurable host receives a player's token.
    ItchLibrary(int port) {
        network = HttpClient.Builder.NO_PROXY;
        origin = "http://127.0.0.1:" + port;
    }

    /** The account must be linked again to read the library. */
    public static final class AuthorizationRequired extends IOException {
        private static final long serialVersionUID = 1L;

        private AuthorizationRequired() {
            super("请重新连接 itch.io 并授权读取藏书和下载文件。");
        }
    }

    /**
     * One accessible upload, which may contain several editions in one ZIP.
     * Only the keys under which itch.io actually listed this file may be tried at download time.
     */
    public record Book(long gameId, long uploadId, String title, String fileName, String displayName,
                       long size, String updatedAt, String md5, String coverUrl, String author,
                       @JsonIgnore List<Long> keyIds) {
        public Book {
            keyIds = List.copyOf(keyIds);
        }

        /** @return whether this file belongs to the game's own Notes from the Study series */
        public boolean bulletin() {
            return gameId == NOTES_GAME && (notesUpload(uploadId)
                    || fileName.startsWith("notes-") || fileName.startsWith("Notes-from-the-Study-")
                    || displayName.startsWith("Notes from the Study") || displayName.startsWith("研究室手记"));
        }

        /** @return whether this is the free sample identified in the publication manifest */
        public boolean sample() {
            return bulletin() && uploadId == NOTES_SAMPLE;
        }

        @Override public String toString() {
            return "ItchLibrary.Book[" + gameId + "/" + uploadId + "]";
        }
    }

    /** Cumulative, immutable progress. Checked and unavailable count download keys, found counts uploads. */
    public record Progress(int pages, int checked, int found, List<Book> books, int unavailable) {
        public Progress {
            books = List.copyOf(books);
        }
    }

    private record Key(long id, long gameId, String title, String author, String cover, boolean publication) {
        static Key read(JsonNode key) throws IOException {
            var game = key.path("game");
            var user = game.path("user");
            long id = identifier(key.path("id"));
            long gameId = identifier(key.has("game_id") ? key.path("game_id") : game.path("id"));
            if (game.has("id") && identifier(game.path("id")) != gameId) throw new IOException(INVALID);
            String author = user.path("display_name").asText("").strip();
            if (author.isEmpty()) author = user.path("username").asText("");
            String classification = game.path("classification").asText("");
            return new Key(id, gameId, game.path("title").asText("itch.io #" + gameId),
                    author, game.path("cover_url").asText(""),
                    classification.equals("book") || classification.equals("comic"));
        }

        int priority() {
            return gameId == NOTES_GAME ? 0 : publication ? 1 : 2;
        }
    }

    /**
     * Lists purchases, claims, gifts and bundle keys. A key for a free game does not entitle
     * its owner to individually priced uploads. Never infer access from purchase_id or price.
     * @param token account bearer token
     * @param progress receives snapshots on the calling thread
     * @return all supported uploads found, grouped by project priority
     * @throws IOException if the account or API is unavailable
     * @throws InterruptedException if the worker is cancelled
     */
    public List<Book> sync(String token, Consumer<Progress> progress) throws IOException, InterruptedException {
        try (var client = open()) {
            var keys = new ArrayList<Key>();
            var seen = new HashSet<Long>();
            int pages = 0;
            while (true) {
                var reply = get(client, token, "/profile/owned-keys?page=" + (pages + 1) + "&per_page=500");
                if (reply.statusCode() == 403) throw new AuthorizationRequired();
                var page = json(reply);
                var owned = array(page, "owned_keys");
                if (owned.isEmpty()) break; // Even a short nonempty page may be followed by more keys.
                if (page.path("page").asInt(pages + 1) != pages + 1) throw new IOException(INVALID);
                for (var row : owned) {
                    Key key = Key.read(row);
                    if (seen.add(key.id)) keys.add(key);
                }
                progress.accept(new Progress(++pages, 0, 0, List.of(), 0));
            }

            // Check publications first, then all other projects for attached books.
            keys.sort(Comparator.comparingInt(Key::priority));
            var books = new LinkedHashMap<Long, Book>();
            List<Book> snapshot = List.of();
            int checked = 0, unavailable = 0;
            for (var key : keys) {
                var reply = get(client, token, "/games/" + key.gameId + "/uploads?download_key_id=" + key.id);
                if (unavailable(reply)) {
                    unavailable++;
                } else {
                    boolean changed = false;
                    for (var upload : array(json(reply), "uploads")) {
                        long id = identifier(upload.path("id"));
                        var book = readBook(key, upload, id, books.get(id));
                        if (book != null) {
                            books.put(id, book);
                            changed = true;
                        }
                    }
                    if (changed) snapshot = List.copyOf(books.values());
                }
                progress.accept(new Progress(pages, ++checked, books.size(), snapshot, unavailable));
            }
            return snapshot;
        }
    }

    private static long identifier(JsonNode node) throws IOException {
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() <= 0) throw new IOException(INVALID);
        return node.longValue();
    }

    static boolean notesUpload(long id) {
        return id == NOTES_COLLECTION || id == NOTES_SAMPLE;
    }

    private static Book readBook(Key key, JsonNode upload, long id, Book previous) throws IOException {
        if (upload.has("game_id") && identifier(upload.path("game_id")) != key.gameId
                || previous != null && previous.gameId != key.gameId) throw new IOException(INVALID);
        String storage = upload.path("storage").asText("hosted");
        if (!storage.equals("hosted") && !storage.equals("build")) return null;
        if (upload.path("locked").asBoolean() || upload.path("preorder").asBoolean()
                || !upload.path("downloadable").asBoolean(true) || !upload.path("accessible").asBoolean(true))
            return null;

        String type = upload.path("type").asText("default");
        boolean document = type.equals("book") || type.equals("documentation");
        if (!document && !type.equals("default")) return null;
        String file = upload.path("filename").asText("").strip();
        if (storage.equals("build") && !BookReader.extension(file).equals("zip")) {
            // Butler serves the build archive even if its channel has no file extension.
            if (file.isEmpty()) file = upload.path("channel_name").asText("itch-" + id);
            file += ".zip";
        }
        boolean bookArchive = document || key.publication || key.gameId == NOTES_GAME && notesUpload(id);
        boolean archive = bookArchive && BookReader.extension(file).equals("zip");
        if (!archive && !BookReader.supports(file)) return null;

        var ids = previous == null ? new ArrayList<Long>() : new ArrayList<>(previous.keyIds);
        if (!ids.contains(key.id)) ids.add(key.id);
        String display = upload.path("display_name").asText("").strip();
        long build = upload.path("build_id").asLong(upload.path("build").path("id").asLong());
        String revision = upload.path("updated_at").asText("") + (build > 0 ? "#" + build : "");
        String hash = storage.equals("hosted") ? upload.path("md5_hash").asText("") : "";
        return new Book(key.gameId, id, key.title, file, display.isEmpty() ? file : display,
                upload.path("size").asLong(), revision, hash, key.cover, key.author, ids);
    }

    /**
     * Resolve only when the player requests the file. Do not attach the bearer token to the result.
     * @param token account bearer token
     * @param book upload from the current account's sync
     * @return short-lived HTTPS file URL
     * @throws IOException if this upload is no longer available
     * @throws InterruptedException when the worker is cancelled
     */
    public URI downloadUrl(String token, Book book) throws IOException, InterruptedException {
        try (var client = open()) {
            for (long key : book.keyIds) {
                var reply = get(client, token, "/uploads/" + book.uploadId + "/download?download_key_id=" + key);
                if (unavailable(reply)) continue;
                String location = switch (reply.statusCode()) {
                    case 301, 302, 303, 307, 308 -> reply.headers().firstValue("Location").orElse("");
                    case 200 -> json(reply).path("url").asText("");
                    default -> throw new IOException(INVALID);
                };
                try {
                    URI uri = URI.create(location);
                    if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                            && uri.getRawUserInfo() == null && uri.getRawFragment() == null) return uri;
                } catch (IllegalArgumentException invalid) {
                    // A malformed signed URL must not escape in an exception.
                }
                throw new IOException(INVALID);
            }
        }
        throw new IOException("itch.io 未授予该文件的下载权限，请核对账号并重新同步。");
    }

    private static boolean unavailable(HttpResponse<?> response) {
        return switch (response.statusCode()) {
            case 400, 403, 404, 410 -> true;
            default -> false;
        };
    }

    private HttpClient open() {
        return HttpClient.newBuilder().proxy(network).followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(15)).build();
    }

    // Pace long bundle scans at the official go-itchio client's steady rate (8 requests/s).
    private synchronized void pace() throws InterruptedException {
        long remaining = nextRequest - System.nanoTime();
        if (remaining > 0) Thread.sleep(Duration.ofNanos(remaining));
        nextRequest = System.nanoTime() + Duration.ofMillis(125).toNanos();
    }

    private HttpResponse<byte[]> get(HttpClient client, String token, String path)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (token == null || token.isEmpty() || token.chars().anyMatch(c -> c < 33 || c > 126))
            throw new AuthorizationRequired();
        var request = HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token).header("Cache-Control", "no-store").build();
        for (int attempt = 0; ; attempt++) {
            pace();
            HttpResponse<byte[]> reply;
            try {
                reply = client.send(request, HttpResponse.BodyHandlers.limiting(
                        HttpResponse.BodyHandlers.ofByteArray(), 8 * 1024 * 1024));
            } catch (IOException | RuntimeException failure) {
                // Request exceptions may contain private query parameters or proxy details.
                throw new IOException("无法连接 itch.io，请检查网络设置并重试。");
            }
            if (reply.statusCode() == 401) throw new AuthorizationRequired();
            if (reply.statusCode() != 429) return reply;
            String wait = reply.headers().firstValue("Retry-After").orElse("2");
            if (attempt > 0 || !wait.matches("[0-9]{1,2}") || Integer.parseInt(wait) > 30)
                throw new IOException("itch.io 请求过于频繁，请稍后重试。");
            Thread.sleep(Duration.ofSeconds(Integer.parseInt(wait)));
        }
    }

    private static JsonNode json(HttpResponse<byte[]> reply) throws IOException {
        if (reply.statusCode() != 200) throw new IOException("itch.io HTTP " + reply.statusCode());
        try {
            var node = JSON.readTree(reply.body());
            if (node != null && node.isObject() && !node.has("errors") && !node.has("error")) return node;
        } catch (IOException | RuntimeException invalid) {
            // Omit untrusted API messages and excerpts from JSON parser diagnostics.
        }
        throw new IOException(INVALID);
    }

    private static JsonNode array(JsonNode root, String name) throws IOException {
        if (!root.path(name).isArray()) throw new IOException(INVALID);
        return root.path(name);
    }
}
