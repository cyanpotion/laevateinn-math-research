package com.xenoamess.cyan_potion.laevateinn.auth;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Set;

/** Fixed issuer and signing algorithm. Never fetch URLs supplied by a token. */
final class OpenAiOidc {
    static final String ISSUER = "https://auth.openai.com";
    static final String RESOURCE = "https://api.openai.com/v1";
    private static final Set<String> TERMINAL_REFRESH_ERRORS = Set.of(
            "invalid_grant", "invalid_refresh_token", "token_expired",
            "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI server;

    OpenAiOidc(URI server) {
        this.server = server;
    }

    static final class InvalidGrant extends ChatGptAuth.LoginFailure {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        InvalidGrant() {
            super("ChatGPT 授权已失效，请重新登录。");
        }
    }

    private HttpResponse<byte[]> request(String path, Map<String, String> form)
            throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(server.resolve(path)).timeout(Duration.ofSeconds(15));
        if (!form.isEmpty()) {
            builder.header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(LoopbackLogin.encode(form)));
        }
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.limiting(
                HttpResponse.BodyHandlers.ofByteArray(), 1_048_576));
    }

    private JsonNode json(String path, Map<String, String> form) throws IOException, InterruptedException {
        var response = request(path, form);
        if (response.statusCode() >= 500) {
            throw ChatGptAuth.LoginFailure.authorization("temporarily_unavailable");
        }
        if (response.statusCode() == 429) {
            throw new ChatGptAuth.LoginFailure("ChatGPT 授权请求过于频繁，请稍后重试。");
        }
        JsonNode body;
        try {
            body = JSON.readTree(response.body());
        } catch (IOException e) {
            // Parser diagnostics can contain credentials.
            throw new IOException("无法读取 ChatGPT 登录响应。");
        }
        if (response.statusCode() >= 400 && response.statusCode() < 500 && form.containsKey("grant_type")) {
            // OAuth may use a string error or a structured code. Never infer revocation from message text.
            JsonNode error = body.path("error");
            String code = error.path("code").asText(body.path("code").asText(error.asText("")));
            boolean refresh = "refresh_token".equals(form.get("grant_type"));
            if (refresh ? TERMINAL_REFRESH_ERRORS.contains(code) : "invalid_grant".equals(code)) {
                throw new InvalidGrant();
            }
            throw ChatGptAuth.LoginFailure.authorization(code);
        }
        if (response.statusCode() != 200 || !body.isObject()) {
            throw new IOException("ChatGPT 登录服务返回 HTTP " + response.statusCode());
        }
        return body;
    }

    JsonNode token(Map<String, String> form) throws IOException, InterruptedException {
        return json("/api/accounts/oauth/token", form);
    }

    record Identity(String subject, String email) {}

    Identity verify(String token, String client, String nonce) throws IOException, InterruptedException {
        var keys = json("/.well-known/jwks.json", Map.of()).path("keys");
        try {
            var unverified = JWT.decode(token);
            String kid = unverified.getKeyId();
            if (!"RS256".equals(unverified.getAlgorithm()) || kid == null || kid.isBlank()) {
                throw new IllegalArgumentException();
            }
            var jwt = JWT.require(Algorithm.RSA256(signingKey(keys, kid), null))
                    .withIssuer(ISSUER).withAudience(client).withClaim("nonce", nonce)
                    .withClaimPresence("iat").withClaimPresence("exp").acceptLeeway(5)
                    .build().verify(token);
            String subject = jwt.getSubject();
            if (subject == null || subject.isBlank() || jwt.getIssuedAtAsInstant() == null
                    || jwt.getExpiresAtAsInstant() == null
                    || !jwt.getExpiresAtAsInstant().isAfter(jwt.getIssuedAtAsInstant())
                    || ((jwt.getAudience().size() > 1 || !jwt.getClaim("azp").isMissing())
                        && !client.equals(jwt.getClaim("azp").asString()))) {
                throw new IllegalArgumentException();
            }
            return new Identity(subject, jwt.getClaim("email").asString());
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IOException("ChatGPT 身份验证失败。");
        }
    }

    private static RSAPublicKey signingKey(JsonNode keys, String kid) throws GeneralSecurityException {
        RSAPublicKey result = null;
        for (JsonNode key : keys) {
            if (!kid.equals(key.path("kid").textValue())) {
                continue;
            }
            if (result != null || !"RSA".equals(key.path("kty").textValue())
                    || (key.has("alg") && !"RS256".equals(key.get("alg").textValue()))
                    || (key.has("use") && !"sig".equals(key.get("use").textValue()))) {
                throw new GeneralSecurityException();
            }
            var n = new BigInteger(1, Base64.getUrlDecoder().decode(key.path("n").textValue()));
            var e = new BigInteger(1, Base64.getUrlDecoder().decode(key.path("e").textValue()));
            if (n.bitLength() < 2048 || e.bitLength() > 31 || !e.testBit(0) || e.intValue() < 3) {
                throw new GeneralSecurityException();
            }
            result = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
        }
        if (result == null) {
            throw new GeneralSecurityException();
        }
        return result;
    }

    boolean revoke(String client, String refresh) throws InterruptedException {
        var form = Map.of("client_id", client, "token", refresh, "token_type_hint", "refresh_token");
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt > 0) {
                Thread.sleep(500);
            }
            try {
                var metadata = json("/.well-known/openid-configuration", Map.of());
                if (!ISSUER.equals(metadata.path("issuer").textValue())
                        || !(ISSUER + "/api/accounts/oauth/revoke").equals(metadata.path("revocation_endpoint").textValue())) {
                    return false;
                }
                var response = request("/api/accounts/oauth/revoke", form);
                if (response.statusCode() < 500) {
                    return response.statusCode() == 200 && response.body().length == 0;
                }
            } catch (IOException e) {
                // One bounded retry before reporting unconfirmed remote sign-out.
            }
        }
        return false;
    }
}
