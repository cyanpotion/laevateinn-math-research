package com.xenoamess.cyan_potion.laevateinn.identity;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** An anonymous lookup. Only public name fields leave the response parser. */
public record OrcidPublicRecord(String given, String family, String credit) {
    private static final OrcidPublicRecord EMPTY = new OrcidPublicRecord("", "", "");
    private static final int MAX_BYTES = 256 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    /** Bare, hyphenated iD with an uppercase check digit, or the empty string. */
    public static String normalize(String raw) {
        if (raw == null || raw.codePoints().anyMatch(OrcidPublicRecord::unsafe)) return "";
        String id = raw.strip().replaceFirst("(?i)^https://orcid\\.org/([^/]+)/?$", "$1").replace('x', 'X');
        if (id.matches("[0-9]{15}[0-9X]")) id = id.replaceFirst("(.{4})(.{4})(.{4})(.{4})", "$1-$2-$3-$4");
        if (id.length() != 19) return "";
        try {
            IdentityForm.orcid(id);
            return id;
        } catch (IOException invalid) {
            return "";
        }
    }

    public static OrcidPublicRecord fetch(String input) throws IOException, InterruptedException {
        String id = normalize(input);
        if (id.isEmpty()) throw new IOException("请检查 ORCID 格式和校验位。");
        var request = HttpRequest.newBuilder(URI.create("https://pub.orcid.org/v3.0/" + id + "/personal-details"))
                .timeout(Duration.ofSeconds(15)).header("Accept", "application/json").GET().build();
        HttpResponse<byte[]> response;
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            response = http.send(request, HttpResponse.BodyHandlers.limiting(
                    HttpResponse.BodyHandlers.ofByteArray(), MAX_BYTES));
        } catch (IOException | IllegalArgumentException | IllegalStateException failure) {
            // Network diagnostics can include the iD or local proxy details.
            throw new IOException("未能读取 ORCID 公开姓名，请稍后重试。");
        }
        return decode(id, response.statusCode(), response.headers().firstValue("Content-Type").orElse(""),
                response.body());
    }

    static OrcidPublicRecord decode(String id, int status, String type, byte[] body) throws IOException {
        if (status == 404) throw new IOException("未找到该 ORCID 的公开记录。");
        String media = type.split(";", 2)[0].strip();
        if (status != 200 || body.length > MAX_BYTES || !(media.equalsIgnoreCase("application/json")
                || media.equalsIgnoreCase("application/vnd.orcid+json"))) throw invalidResponse();
        JsonNode root;
        try {
            root = JSON.readTree(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString());
        } catch (IOException malformed) {
            // Jackson errors may quote fields from an unrelated part of the record.
            throw invalidResponse();
        }
        if (!("/" + id + "/personal-details").equals(root.path("path").textValue())) throw invalidResponse();
        JsonNode name = root.path("name");
        if (name.isMissingNode() || name.isNull()) return EMPTY;
        if (!name.isObject()) throw invalidResponse();
        if (!isPublic(name)) return EMPTY;
        if (name.hasNonNull("path") && !id.equals(name.path("path").textValue())) throw invalidResponse();
        return new OrcidPublicRecord(value(name, "given-names"), value(name, "family-name"),
                value(name, "credit-name"));
    }

    private static boolean isPublic(JsonNode node) {
        return "public".equalsIgnoreCase(node.path("visibility").textValue());
    }

    private static String value(JsonNode name, String key) throws IOException {
        var field = name.path(key);
        if (field.isMissingNode() || field.isNull()) return "";
        if (!field.isObject()) throw invalidResponse();
        if (field.has("visibility") && !isPublic(field)) return "";
        var value = field.path("value");
        if (value.isMissingNode() || value.isNull()) return "";
        String text = value.textValue();
        if (text == null || text.length() > 4096 - "英文署名=".length()
                || text.codePoints().anyMatch(OrcidPublicRecord::unsafe)) throw invalidResponse();
        return IdentityForm.blank(text) ? "" : text.strip();
    }

    private static boolean unsafe(int c) {
        return switch (Character.getType(c)) {
            case Character.CONTROL, Character.SURROGATE, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true;
            case Character.FORMAT -> c != 0x200c && c != 0x200d;
            default -> "<>\\{}|=".indexOf(c) >= 0;
        };
    }

    private static IOException invalidResponse() {
        return new IOException("ORCID 未返回可用的公开姓名信息。");
    }

    @Override public String toString() {
        return "ORCID public name";
    }
}
