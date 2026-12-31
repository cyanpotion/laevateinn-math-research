package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** In-memory provider documents and fresh synthetic signing keys. No network or account is used. */
class OrcidIdTokenTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final URI DISCOVERY = URI.create("https://orcid.org/.well-known/openid-configuration");
    private static final URI KEYS = URI.create("https://orcid.org/oauth/jwks");
    private static final String CLIENT = "APP-unit-test";
    private static final String NONCE = "unique-login-fixture";
    private static final String ID = "0000-0000-0000-001X";
    private static final long NOW = 1_800_000_000L;
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC);
    private static KeyPair provider;

    @BeforeAll static void createProvider() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        provider = generator.generateKeyPair();
    }

    private final ObjectNode metadata = JSON.createObjectNode().put("issuer", "https://orcid.org")
            .put("jwks_uri", KEYS.toString()).set("id_token_signing_alg_values_supported", JSON.createArrayNode().add("RS256"));
    private final ObjectNode header = JSON.createObjectNode().put("alg", "RS256").put("kid", "current");
    private final ObjectNode claims = JSON.createObjectNode().put("iss", "https://orcid.org")
            .put("aud", CLIENT).put("nonce", NONCE).put("iat", NOW - 1).put("exp", NOW + 600).put("sub", ID);
    private final ObjectNode key = publicKey();
    private final ObjectNode jwks = JSON.createObjectNode().set("keys", JSON.createArrayNode()
            .add(key.deepCopy().put("kid", "previous")).add(key));
    private final List<URI> fetched = new ArrayList<>();

    private byte[] fetch(URI endpoint) throws IOException {
        fetched.add(endpoint);
        if (DISCOVERY.equals(endpoint)) return JSON.writeValueAsBytes(metadata);
        assertEquals(KEYS, endpoint);
        return JSON.writeValueAsBytes(jwks);
    }

    private static ObjectNode publicKey() {
        var key = (RSAPublicKey) provider.getPublic();
        return JSON.createObjectNode().put("kid", "current").put("kty", "RSA").put("use", "sig")
                .put("n", integer(key.getModulus())).put("e", integer(key.getPublicExponent()));
    }

    private static String integer(BigInteger value) {
        byte[] raw = value.toByteArray();
        return encode(raw[0] == 0 ? Arrays.copyOfRange(raw, 1, raw.length) : raw);
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String token() throws Exception {
        return sign(header.toString(), claims.toString());
    }

    private static String sign(String header, String claims) throws Exception {
        String input = encode(header.getBytes(UTF_8)) + "." + encode(claims.getBytes(UTF_8));
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(provider.getPrivate());
        signer.update(input.getBytes(US_ASCII));
        return input + "." + encode(signer.sign());
    }

    private String verify(String token) throws IOException, InterruptedException {
        return OrcidIdToken.verify(token, CLIENT, NONCE, CLOCK, this::fetch);
    }

    private void reject(String token) {
        var error = assertThrows(IOException.class, () -> verify(token));
        assertNull(error.getCause());
        assertEquals(0, error.getSuppressed().length);
        for (var privateValue : List.of(CLIENT, NONCE, ID, "private-sample")) {
            assertFalse(error.toString().contains(privateValue));
        }
    }

    @Test void acceptsOnlyTheVerifiedShortSubjectAndSendsNoLoginFields() throws Exception {
        assertEquals(ID, verify(token()));
        assertEquals(List.of(DISCOVERY, KEYS), fetched);
        header.put("typ", "JWT");
        key.put("alg", "RS256").putArray("key_ops").add("verify");
        claims.put("sub", "0000-0000-0000-0001").put("iat", NOW).put("nbf", NOW)
                .put("azp", CLIENT).putArray("aud").add(CLIENT);
        assertEquals("0000-0000-0000-0001", verify(token()));
    }

    @Test void pinsIssuerKeySetAndAlgorithmBeforeRequestingKeys() throws Exception {
        String token = token();
        metadata.put("issuer", "https://orcid.org/");
        reject(token);
        metadata.put("issuer", "https://orcid.org").put("jwks_uri", KEYS + "?private-sample");
        reject(token);
        metadata.put("jwks_uri", KEYS.toString()).putArray("id_token_signing_alg_values_supported").add("ES256");
        reject(token);
        assertEquals(List.of(DISCOVERY, DISCOVERY, DISCOVERY), fetched);
    }

    @Test void validatesTheSignatureAndTheSelectedKeysPurposeAndIdentity() throws Exception {
        String token = token();
        byte[] signature = Base64.getUrlDecoder().decode(token.substring(token.lastIndexOf('.') + 1));
        signature[0] ^= 1;
        reject(token.substring(0, token.lastIndexOf('.') + 1) + encode(signature));
        key.put("use", "enc");
        reject(token);
        key.put("use", "sig").put("alg", "PS256");
        reject(token);
        key.put("alg", "RS256").putArray("key_ops").add("sign");
        reject(token);
        key.remove("key_ops");
        key.put("kid", "unrelated");
        reject(token);
        key.put("kid", "current");
        jwks.withArray("keys").add(key.deepCopy());
        reject(token);
    }

    @Test void rejectsNonCanonicalMalformedOrUnsupportedHeadersBeforeFetching() throws Exception {
        String token = token();
        reject(token + "=");
        reject(token + ".extra");
        reject("private-sample");
        reject(sign("{\"kid\":\"private-sample\",\"kid\":\"current\",\"alg\":\"RS256\"}", claims.toString()));
        header.put("alg", "none");
        reject(token());
        header.put("alg", "RS256").put("jku", "https://example.invalid/keys");
        reject(token());
        assertTrue(fetched.isEmpty());
    }

    @Test void bindsTheExactLoginAndRejectsAdditionalAudiences() throws Exception {
        String token = token();
        assertThrows(IOException.class, () -> OrcidIdToken.verify(token, "another", NONCE, CLOCK, this::fetch));
        assertThrows(IOException.class, () -> OrcidIdToken.verify(token, CLIENT, "another", CLOCK, this::fetch));
        claims.put("iss", "https://sandbox.orcid.org");
        reject(token());
        claims.put("iss", "https://orcid.org").put("azp", "another");
        reject(token());
        claims.put("azp", CLIENT).putArray("aud").add(CLIENT).add("another");
        reject(token());
        claims.put("aud", CLIENT).remove("nonce");
        reject(token());
        reject(sign(header.toString(), claims + " {}"));
    }

    @Test void rejectsExpiredFutureMissingAndNonIntegralDates() throws Exception {
        claims.put("exp", NOW);
        reject(token());
        claims.put("exp", NOW + 10).put("iat", NOW + 1);
        reject(token());
        claims.put("iat", NOW).put("nbf", NOW + 1);
        reject(token());
        claims.put("nbf", NOW).put("iat", Long.toString(NOW));
        reject(token());
        claims.put("iat", NOW).put("exp", NOW + 1.5);
        reject(token());
        claims.remove("exp");
        reject(token());
        claims.put("exp", NOW + 1).remove("iat");
        reject(token());
    }

    @Test void rejectsInvalidAndAmbiguousSubjectsAndKeepsErrorsPrivate() throws Exception {
        for (String subject : List.of("0000-0000-0000-0010", ID + " ", "private-sample", "https://orcid.org/" + ID)) {
            claims.put("sub", subject);
            reject(token());
        }
        claims.put("sub", ID);
        reject(sign(header.toString(), "{\"sub\":\"private-sample\"," + claims.toString().substring(1)));
        var error = assertThrows(IOException.class, () -> OrcidIdToken.verify(token(), CLIENT, NONCE, CLOCK,
                _ -> { throw new IOException("private-sample"); }));
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains("private-sample"));
        assertThrows(InterruptedException.class, () -> OrcidIdToken.verify(token(), CLIENT, NONCE, CLOCK,
                _ -> { throw new InterruptedException(); }));
    }
}
