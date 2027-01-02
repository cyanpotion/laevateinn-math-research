package com.xenoamess.cyan_potion.laevateinn.reading;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchAccountService.Failure;
import com.xenoamess.cyan_potion.laevateinn.reading.ItchAccountService.Reason;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Fixed itch.io OAuth endpoints. All diagnostics from the browser, transport and JSON stay private. */
final class ItchOAuth {
    static final URI API = URI.create("https://api.itch.io");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    record Session(long id, String username, @JsonIgnore String token) {
        @Override public String toString() { return "itch.io session"; }
    }

    final String clientId;
    private final ProxySelector network;
    private final URI api;

    ItchOAuth(String clientId, ProxySelector network, URI api) {
        this.clientId = clientId;
        this.network = network == null ? HttpClient.Builder.NO_PROXY : network;
        if (!api.equals(API) && !("http".equals(api.getScheme()) && "127.0.0.1".equals(api.getHost()))) {
            throw new IllegalArgumentException();
        }
        this.api = api;
    }

    String exchange(String grant) throws Failure, InterruptedException {
        var data = request("/oauth/token", grant, null, Reason.AUTHORIZATION);
        String token = data.path("access_token").textValue();
        var scopes = List.of(data.path("scope").asText("").split(" +"));
        if (!valid(token) || !"bearer".equalsIgnoreCase(data.path("token_type").textValue())
                || !scopes.containsAll(List.of(ItchLogin.SCOPE.split(" ")))) {
            throw new Failure(Reason.AUTHORIZATION);
        }
        return token;
    }

    static boolean valid(String token) {
        return token != null && token.matches("[A-Za-z0-9._~+/-]+=*");
    }

    // A saved login is discarded only on a definite 401, never on an outage or malformed reply.
    Session profile(String token) throws Failure, InterruptedException {
        if (!valid(token)) throw new Failure(Reason.STORAGE);
        var profile = request("/profile", null, token, Reason.PROFILE);
        if (profile == null) return null;
        var user = profile.path("user");
        var id = user.path("id");
        String name = user.path("username").textValue();
        if (!id.isIntegralNumber() || !id.canConvertToLong() || id.asLong() <= 0 || name == null
                || name.isBlank() || name.codePoints().anyMatch(Character::isISOControl) || name.contains(token)) {
            throw new Failure(Reason.PROFILE);
        }
        return new Session(id.longValue(), name, token);
    }

    void revoke(String token) throws Failure, InterruptedException {
        String form = ItchLogin.form(Map.of("client_id", clientId, "token", token));
        if (!request("/oauth/revoke", form, null, Reason.REVOKE).isEmpty()) throw new Failure(Reason.REVOKE);
    }

    private JsonNode request(String path, String form, String token, Reason reason) throws Failure, InterruptedException {
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .proxy(network).followRedirects(HttpClient.Redirect.NEVER).build()) {
            var builder = HttpRequest.newBuilder(api.resolve(path)).timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/json");
            if (form != null) {
                builder.header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form));
            } else {
                builder.header("Authorization", "Bearer " + token);
            }
            var response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), 1_048_576));
            if (reason == Reason.PROFILE && response.statusCode() == 401) return null;
            if (response.statusCode() != 200) throw new IOException();
            JsonNode body = JSON.readTree(response.body());
            if (body == null || !body.isObject() || body.has("error") || body.has("errors")) throw new IOException();
            return body;
        } catch (HttpTimeoutException timeout) {
            throw new Failure(reason == Reason.REVOKE ? Reason.REVOKE : Reason.TIMEOUT);
        } catch (IOException | RuntimeException unsafe) {
            throw new Failure(reason);
        }
    }
}
