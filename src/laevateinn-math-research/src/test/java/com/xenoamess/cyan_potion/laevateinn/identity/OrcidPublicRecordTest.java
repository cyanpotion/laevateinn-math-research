package com.xenoamess.cyan_potion.laevateinn.identity;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class OrcidPublicRecordTest {
    private static final String ID = "0000-0000-0000-001X";
    private static final String URL = "https://orcid.org/" + ID;
    private static final String JSON = "application/json;charset=UTF-8";
    private static final OrcidPublicRecord EMPTY = new OrcidPublicRecord("", "", "");

    @Test
    void normalizeUsesIdentityCardCheckDigitForEverySpelling() throws Exception {
        for (String raw : List.of(ID, URL, "  " + URL + "/  ", "000000000000001X",
                "HTTPS://ORCID.ORG/000000000000001x", "0000-0000-0000-001x")) {
            assertEquals(ID, OrcidPublicRecord.normalize(raw));
            assertEquals(URL, IdentityForm.orcid(OrcidPublicRecord.normalize(raw)));
        }
        assertEquals("0000-0000-0000-0001", OrcidPublicRecord.normalize("0000000000000001"));
    }

    @Test
    void rejectsMalformedIdsLocallyWithoutEchoingInput() {
        assertEquals("", OrcidPublicRecord.normalize(null));
        for (String raw : List.of("", "0000000000000019", "0000-0000-0000-0011", "0000-00000000-001X",
                "https://orcid.org.example.invalid/" + ID, "http://orcid.org/" + ID,
                "https://secret@orcid.org/" + ID, URL + "/next", URL + "?secret", URL + "#fragment",
                ID + "\r\n", "\u2028" + ID, ID + "\u202e", ID + "/", "Ｏ" + ID.substring(1))) {
            assertEquals("", OrcidPublicRecord.normalize(raw));
            var failure = assertThrows(IOException.class, () -> OrcidPublicRecord.fetch(raw));
            assertFalse(failure.getMessage().contains(ID));
            assertFalse(failure.getMessage().contains("secret"));
        }
    }

    @Test
    void readsOnlyThePublicNamePreservingUnicodeAndOptionalParts() throws Exception {
        var name = parse("""
                {"path":"%s","visibility":"public","given-names":{"value":"  小雪  "},
                 "family-name":{"value":"D’Æ-Test"},"credit-name":{"value":"X. D’Æ-Test"}}
                """.formatted(ID));
        assertEquals(new OrcidPublicRecord("小雪", "D’Æ-Test", "X. D’Æ-Test"), name);
        assertFalse(name.toString().contains("小雪"));
        assertFalse(name.toString().contains("D’Æ-Test"));
        assertEquals(new OrcidPublicRecord("A.", "", ""), parse("""
                {"visibility":"PUBLIC","given-names":{"value":"A."},"family-name":null,
                 "credit-name":{"value":null}}
                """));
    }

    @Test
    void neverFallsBackToOtherNamesBiographyOrRestrictedFields() throws Exception {
        for (String name : List.of("null", "{}", """
                {"given-names":{"value":"secret"}}
                """, """
                {"visibility":"limited","credit-name":{"value":"secret"}}
                """, """
                {"visibility":"PRIVATE","family-name":{"value":"secret"}}
                """, """
                {"visibility":"public","family-name":{"value":" "},"credit-name":{"value":"secret","visibility":"private"}}
                """)) assertEquals(EMPTY, parse(name));
        assertEquals(EMPTY, decode("""
                {"path":"/%s/personal-details","biography":{"content":"secret"}}
                """.formatted(ID)));
    }

    @Test
    void rejectsUnsafeTextAndMalformedJsonWithoutQuotingResponse() {
        for (String text : List.of("\\n邮箱", "\\t", "\\u0000", "\\u202e", "\\u2029", "\\ud800", "<html>",
                "\\\\input{file}", "|", "=", "a".repeat(4096))) {
            assertThrows(IOException.class, () -> parse("""
                    {"visibility":"public","credit-name":{"value":"secret%s"}}
                    """.formatted(text)));
        }
        for (String name : List.of("[]", """
                {"visibility":"public","given-names":{"value":42}}
                """, """
                {"visibility":"private","visibility":"public","given-names":{"value":"secret"}}
                """, """
                {"visibility":"public","path":"another-record","family-name":{"value":"secret"}}
                """, "secret", "null} {}")) {
            var failure = assertThrows(IOException.class, () -> parse(name));
            assertFalse(failure.getMessage().contains("secret"));
            assertNull(failure.getCause());
        }
        assertThrows(IOException.class, () -> decode("{\"path\":\"/other/personal-details\"}"));
        assertThrows(IOException.class, () -> decode(""));
        assertThrows(IOException.class, () -> OrcidPublicRecord.decode(ID, 200, JSON, new byte[]{(byte) 0xff}));
    }

    @Test
    void rejectsRedirectsErrorsUnexpectedMediaAndOversizedResponses() {
        byte[] ok = ("{\"path\":\"/" + ID + "/personal-details\"}").getBytes(UTF_8);
        for (int status : List.of(301, 302, 403, 404, 429, 500)) {
            assertThrows(IOException.class, () -> OrcidPublicRecord.decode(ID, status, JSON, ok));
        }
        assertThrows(IOException.class, () -> OrcidPublicRecord.decode(ID, 200, "text/html", ok));
        assertThrows(IOException.class, () -> decode(new String(ok, UTF_8) + " ".repeat(256 * 1024)));
    }

    private static OrcidPublicRecord parse(String name) throws IOException {
        return decode("""
                {"path":"/%s/personal-details","name":%s,"biography":{"content":"secret"},
                 "other-names":{"other-name":[{"content":"secret"}]}}
                """.formatted(ID, name));
    }

    private static OrcidPublicRecord decode(String json) throws IOException {
        return OrcidPublicRecord.decode(ID, 200, JSON, json.getBytes(UTF_8));
    }
}
