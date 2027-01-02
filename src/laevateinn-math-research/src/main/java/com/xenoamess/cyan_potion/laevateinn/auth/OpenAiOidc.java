package com.xenoamess.cyan_potion.laevateinn.auth;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpTimeoutException;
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
    private final ProxySelector proxy;
    private final URI server;

    OpenAiOidc(URI server) {
        this(server, ProxySelector.getDefault());
    }

    OpenAiOidc(URI server, ProxySelector proxy) {
        this.server = server;
        this.proxy = proxy == null ? HttpClient.Builder.NO_PROXY : proxy;
    }

    static final class InvalidGrant extends ChatGptAuth.LoginFailure {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        InvalidGrant() {
            super("ChatGPT 授权已失效，请重新登录。");
        }
    }

    // HttpClient silently connects directly for unsupported proxy types. Pin only a valid first choice.
    private ProxySelector route(URI endpoint) throws IOException {
        try {
            var first = proxy.select(endpoint).getFirst();
            if (first == Proxy.NO_PROXY) return HttpClient.Builder.NO_PROXY;
            if (first.type() == Proxy.Type.HTTP && first.address() instanceof InetSocketAddress address
                    && address.getPort() > 0 && !address.getHostString().isBlank()) {
                return ProxySelector.of(address);
            }
        } catch (RuntimeException unavailable) {
            // A selector diagnostic may reveal the player's proxy configuration.
        }
        throw new IOException();
    }

    private HttpResponse<byte[]> request(String path, Map<String, String> form)
            throws IOException, InterruptedException {
        var endpoint = server.resolve(path);
        var builder = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(15));
        if (!form.isEmpty()) {
            builder.header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(LoopbackLogin.encode(form)));
        }
        // Each OAuth exchange uses the selected route, even after the player changed settings.
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).proxy(route(endpoint))
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            return http.send(builder.build(), HttpResponse.BodyHandlers.limiting(
                    HttpResponse.BodyHandlers.ofByteArray(), 1_048_576));
        } catch (HttpTimeoutException timeout) {
            throw new ChatGptAuth.LoginFailure(stage(path, form) + "超时，请在研究设置中测试网络代理。");
        } catch (javax.net.ssl.SSLException ssl) {
            throw new ChatGptAuth.LoginFailure(stage(path, form) + "的安全连接未通过，请检查证书及系统时间。");
        } catch (IOException | IllegalArgumentException | IllegalStateException unavailable) {
            throw new ChatGptAuth.LoginFailure(stage(path, form) + "未能连接，请在研究设置中测试网络代理。");
        }
    }

    private static String stage(String path, Map<String, String> form) {
        if (path.endsWith("/jwks.json")) return "获取登录公钥";
        if (path.endsWith("/revoke")) return "撤销授权";
        if (path.endsWith("/openid-configuration")) return "查询登录配置";
        return "refresh_token".equals(form.get("grant_type")) ? "刷新登录" : "交换授权码";
    }

    private JsonNode json(String path, Map<String, String> form) throws IOException, InterruptedException {
        var response = request(path, form);
        String label = stage(path, form) + "失败（HTTP " + response.statusCode() + "）。";
        if (response.statusCode() >= 500) {
            throw new ChatGptAuth.LoginFailure(label + "服务暂时不可用，请稍后重试。");
        }
        if (response.statusCode() == 429) {
            throw new ChatGptAuth.LoginFailure("ChatGPT 授权请求过于频繁，请稍后重试。");
        }
        JsonNode body;
        try {
            body = JSON.readTree(response.body());
        } catch (IOException e) {
            // Parser diagnostics can contain credentials.
            throw new ChatGptAuth.LoginFailure(label + "无法读取响应，请在研究设置中测试网络代理。");
        }
        if (response.statusCode() >= 400 && response.statusCode() < 500 && form.containsKey("grant_type")) {
            // OAuth may use a string error or a structured code. Never infer revocation from message text.
            JsonNode error = body.path("error");
            String code = error.path("code").asText(body.path("code").asText(error.asText("")));
            boolean refresh = "refresh_token".equals(form.get("grant_type"));
            if (refresh ? TERMINAL_REFRESH_ERRORS.contains(code) : "invalid_grant".equals(code)) {
                throw new InvalidGrant();
            }
            var reason = ChatGptAuth.LoginFailure.authorization(code, "请测试网络代理并核对账号权限。");
            throw new ChatGptAuth.LoginFailure(label + reason.getMessage());
        }
        if (response.statusCode() != 200 || !body.isObject()) {
            throw new ChatGptAuth.LoginFailure(label + "请在研究设置中测试网络代理。");
        }
        return body;
    }

    JsonNode token(Map<String, String> form) throws IOException, InterruptedException {
        return json("/api/accounts/oauth/token", form);
    }

    record Identity(String subject, String email, String name) {
        @Override public String toString() { return "ChatGPT identity"; }
    }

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
            return new Identity(subject, jwt.getClaim("email").asString(), jwt.getClaim("name").asString());
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new ChatGptAuth.LoginFailure("ChatGPT 身份验证失败，请核对系统时间和登录账号。");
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
