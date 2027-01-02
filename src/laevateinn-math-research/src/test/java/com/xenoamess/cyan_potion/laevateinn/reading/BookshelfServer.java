package com.xenoamess.cyan_potion.laevateinn.reading;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.LongConsumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Only this test fixture maps a synthetic signed URL to a loopback file server. */
public final class BookshelfServer implements AutoCloseable {
    private static final URI SIGNED = URI.create("https://example.invalid/fiction?test=1");
    private final HttpServer server;
    private final URI api;
    private final Path profile;
    public final List<String> requests = new CopyOnWriteArrayList<>();

    public BookshelfServer(Path profile) throws IOException {
        this.profile = profile;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        api = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        server.createContext("/", this::reply);
        server.start();
    }

    public ItchAccountService account() {
        return new ItchAccountService(profile, HttpClient.Builder.NO_PROXY, "fixture", api, link -> {
            var values = new HashMap<String, String>();
            for (String kv : link.getRawQuery().split("&")) {
                String[] pair = kv.split("=", 2);
                values.put(pair[0], URLDecoder.decode(pair[1], UTF_8));
            }
            var uri = URI.create(values.get("redirect_uri") + "?code=sample-code&state=" + values.get("state"));
            if (!"127.0.0.1".equals(uri.getHost())) throw new IOException();
            try (var browser = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
                browser.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.discarding());
            }
        }, Duration.ofSeconds(10));
    }

    public ItchLibrary library() { return new ItchLibrary(server.getAddress().getPort()); }

    public Path download(long accountId, ItchLibrary.Book book, ItchBookDownloads.DownloadUrl url, LongConsumer progress)
            throws IOException, InterruptedException {
        URI local = api.resolve("/fiction");
        var downloads = new ItchBookDownloads(profile, server.getAddress().getPort());
        return downloads.download(accountId, book, () -> {
            if (!url.get().equals(SIGNED)) throw new IOException();
            return local;
        }, progress);
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            var uri = exchange.getRequestURI();
            requests.add(uri.getPath());
            String body = switch (uri.getPath()) {
                case "/oauth/token" -> """
                        {"access_token":"fiction-token","token_type":"bearer","scope":"profile:me profile:owned game:view:uploads"}
                        """;
                case "/profile" -> """
                        {"user":{"id":123,"username":"fiction-player"}}
                        """;
                case "/profile/owned-keys" -> uri.getQuery().startsWith("page=1&") ? """
                        {"page":1,"owned_keys":[{"id":1,"game_id":57,"game":{"title":"Fiction","classification":"book"}}]}
                        """ : """
                        {"page":2,"owned_keys":[]}
                        """;
                case "/games/57/uploads" -> """
                        {"uploads":[{"id":15,"type":"book","filename":"fiction-en.txt"}]}
                        """;
                case "/uploads/15/download" -> "{\"url\":\"" + SIGNED + "\"}";
                case "/fiction" -> "This is a simulated download.\n".repeat(75);
                case "/oauth/revoke" -> "{}";
                default -> null;
            };
            byte[] response = body == null ? new byte[0] : body.getBytes(UTF_8);
            exchange.sendResponseHeaders(body == null ? 404 : 200, response.length);
            exchange.getResponseBody().write(response);
        }
    }

    @Override public void close() { server.stop(0); }
}
