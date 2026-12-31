package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Verify an ORCID login locally. Only the two fixed public metadata documents go over HTTP. */
final class OrcidIdToken {
    private static final String ISSUER = "https://orcid.org";
    private static final URI DISCOVERY = URI.create(ISSUER + "/.well-known/openid-configuration");
    private static final URI KEYS = URI.create(ISSUER + "/oauth/jwks");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private OrcidIdToken() { }

    @FunctionalInterface
    interface PublicDocuments {
        byte[] get(URI endpoint) throws IOException, InterruptedException;
    }

    /** The caller owns the pending login and consumes its nonce once. Return only the short iD. */
    static String verify(String idToken, String clientId, String nonce) throws IOException, InterruptedException {
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            return verify(idToken, clientId, nonce, Clock.systemUTC(), endpoint -> {
                var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(15))
                        .header("Accept", "application/json, application/jwk-set+json").GET().build();
                var response = http.send(request, HttpResponse.BodyHandlers.limiting(
                        HttpResponse.BodyHandlers.ofByteArray(), 1_048_576));
                require(response.statusCode() == 200);
                return response.body();
            });
        } catch (RuntimeException unavailable) {
            throw new IOException("无法建立 ORCID 身份验证连接。");
        }
    }

    static String verify(String idToken, String clientId, String nonce, Clock clock, PublicDocuments documents)
            throws IOException, InterruptedException {
        try {
            require(idToken != null && clientId != null && !clientId.isBlank() && nonce != null && !nonce.isBlank());
            int first = idToken.indexOf('.');
            int last = idToken.lastIndexOf('.');
            require(first > 0 && last > first + 1 && idToken.indexOf('.', first + 1) == last);
            var header = object(decode(idToken.substring(0, first)));
            String kid = header.path("kid").textValue();
            require(kid != null && !kid.isBlank() && "RS256".equals(header.path("alg").textValue()));
            // ORCID supplies kid and alg. No embedded keys, alternate key locations or JWS extensions.
            require(header.size() == 2 || header.size() == 3 && "JWT".equalsIgnoreCase(header.path("typ").textValue()));
            byte[] signature = decode(idToken.substring(last + 1));
            byte[] payload = decode(idToken.substring(first + 1, last));

            var metadata = object(documents.get(DISCOVERY));
            var algorithms = metadata.path("id_token_signing_alg_values_supported");
            require(ISSUER.equals(metadata.path("issuer").textValue())
                    && KEYS.toString().equals(metadata.path("jwks_uri").textValue())
                    && algorithms.isArray() && algorithms.valueStream().anyMatch(a -> "RS256".equals(a.textValue())));
            var verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(signingKey(object(documents.get(KEYS)).path("keys"), kid));
            verifier.update(idToken.substring(0, last).getBytes(US_ASCII));
            require(verifier.verify(signature));

            var claims = object(payload);
            require(ISSUER.equals(claims.path("iss").textValue()));
            var audience = claims.path("aud");
            // No other audiences have been registered as trusted by this client.
            if (audience.isArray() && audience.size() == 1) audience = audience.get(0);
            require(clientId.equals(audience.textValue())
                    && (!claims.has("azp") || clientId.equals(claims.get("azp").textValue())));
            String received = claims.path("nonce").textValue();
            require(received != null && UTF_8.newEncoder().canEncode(received) && UTF_8.newEncoder().canEncode(nonce)
                    && MessageDigest.isEqual(nonce.getBytes(UTF_8), received.getBytes(UTF_8)));
            Instant now = clock.instant();
            require(!date(claims, "iat").isAfter(now) && date(claims, "exp").isAfter(now)
                    && (!claims.has("nbf") || !date(claims, "nbf").isAfter(now)));
            return subject(claims.path("sub").textValue());
        } catch (IOException | GeneralSecurityException | RuntimeException invalid) {
            // Decoder, HTTP and JSON diagnostics can contain user data. Never attach the cause.
            throw new IOException("无法核验 ORCID 身份。请检查网络和系统时间后重新登录。");
        }
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException();
    }

    private static Instant date(JsonNode claims, String field) throws IOException {
        var value = claims.path(field);
        require(value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0);
        return Instant.ofEpochSecond(value.longValue());
    }

    private static JsonNode object(byte[] bytes) throws IOException {
        var node = JSON.readTree(UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        require(node != null && node.isObject());
        return node;
    }

    private static byte[] decode(String text) throws IOException {
        require(text != null && !text.isEmpty());
        byte[] bytes = Base64.getUrlDecoder().decode(text);
        require(text.equals(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)));
        return bytes;
    }

    private static BigInteger unsigned(JsonNode key, String name) throws IOException {
        var bytes = decode(key.path(name).textValue());
        require(bytes[0] != 0);
        return new BigInteger(1, bytes);
    }

    private static PublicKey signingKey(JsonNode keys, String kid) throws IOException, GeneralSecurityException {
        require(keys.isArray());
        JsonNode selected = null;
        for (var key : keys) {
            if (!kid.equals(key.path("kid").textValue())) continue;
            require(selected == null);
            selected = key;
        }
        require(selected != null && "RSA".equals(selected.path("kty").textValue())
                && (!selected.has("use") || "sig".equals(selected.get("use").textValue()))
                && (!selected.has("alg") || "RS256".equals(selected.get("alg").textValue())));
        var operations = selected.path("key_ops");
        require(operations.isMissingNode() || operations.isArray() && operations.size() == 1
                && "verify".equals(operations.get(0).textValue()));
        var n = unsigned(selected, "n");
        var e = unsigned(selected, "e");
        require(n.bitLength() >= 2048 && e.bitLength() <= 31 && e.testBit(0) && e.intValue() >= 3);
        return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
    }

    // ORCID's public subject is a hyphenated iD with an ISO 7064 MOD 11-2 check digit.
    private static String subject(String id) throws IOException {
        require(id != null && id.matches("(?:[0-9]{4}-){3}[0-9]{3}[0-9X]"));
        String digits = id.replace("-", "");
        int total = 0;
        for (int i = 0; i < 15; i++) total = (total + digits.charAt(i) - '0') * 2 % 11;
        require(digits.charAt(15) == "0123456789X".charAt((12 - total) % 11));
        return id;
    }
}
