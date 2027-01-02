package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Option;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Question;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Retain a verified URL only while the corresponding local card is open. */
public final class CodexMcpForm {
    public enum Action { ACCEPT, DECLINE, CANCEL }

    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private final List<Field> fields = new ArrayList<>();
    private final String prompt;
    private final boolean url;
    private volatile URI authorizationUrl;
    private volatile java.util.function.BooleanSupplier allowed;

    CodexMcpForm(JsonNode params, CodexMcp.Server server) {
        var meta = params.path("_meta");
        // Tool approval, user verification and browser privileges require separate capabilities.
        check(!params.hasNonNull("_meta") || meta.isObject() && !meta.has("codex_approval_kind")
                && !meta.has("codex_request_type") && !meta.has("codex_conversation_grant")
                && !meta.has("codex_sensitive_action") && !meta.has("persist"));
        String heading = server.name() + (server.environmentId() == null ? "" : " / " + server.environmentId());
        String message = publicText(params.path("message"));
        String mode = params.path("mode").asText("");
        url = "url".equals(mode);
        if (url) {
            check(text(params.path("elicitationId")));
            var address = URI.create(params.path("url").asText(""));
            check("https".equalsIgnoreCase(address.getScheme()) && address.getRawUserInfo() == null
                    && address.getHost() != null && (address.getPort() == -1 || address.getPort() == 443)
                    && server.urlHosts().contains(address.getHost().toLowerCase(java.util.Locale.ROOT)));
            String origin = "https://" + address.getHost();
            // Authorization domains can contain "auth" and are deliberately excluded from public citations.
            // The origin must come from this service's exact allowlist. The transcript never gets the URL.
            check(address.getHost().contains(".") && !address.getHost().matches("[0-9.]+")
                    && !address.getRawAuthority().endsWith(":"));
            prompt = heading + "\n" + origin + "\n" + message;
            authorizationUrl = address;
            return;
        }
        check(Set.of("form", "openai/form", "openaiForm").contains(mode));
        prompt = heading + "\n" + message;
        var schema = params.path("requestedSchema");
        keys(schema, "$schema", "type", "properties", "required", "additionalProperties");
        check(!schema.has("additionalProperties") || schema.get("additionalProperties").isBoolean());
        var properties = schema.path("properties");
        check("object".equals(schema.path("type").textValue()) && properties.isObject());
        var required = new HashSet<String>();
        if (schema.has("required")) {
            check(schema.get("required").isArray());
            for (var key : schema.get("required")) {
                check(text(key) && properties.has(key.textValue()) && required.add(key.textValue()));
            }
        }
        properties.properties().forEach(entry -> fields.add(new Field(entry.getKey(), entry.getValue(),
                required.contains(entry.getKey()))));
    }

    String prompt() { return prompt; }
    public boolean url() { return url; }
    void allowUrl(java.util.function.BooleanSupplier current) { allowed = current; }
    void expire() { authorizationUrl = null; allowed = null; }

    /** For a local user's explicit Open action only. Never serialize, copy or log the returned URI. */
    public URI authorizationUrl() {
        var test = allowed;
        return test != null && test.getAsBoolean() ? authorizationUrl : null;
    }
    public boolean required(int index) { return fields.get(index).required; }
    public boolean multiple(int index) { return "array".equals(fields.get(index).type); }
    public String type(int index) {
        var field = fields.get(index);
        return field.format.isEmpty() ? field.type : field.format;
    }
    List<Question> questions() { return fields.stream().map(Field::question).toList(); }

    /** The UI can focus the field without consuming this single-use reply. */
    public int invalidField(List<String> values) {
        if (values.size() != fields.size()) return 0;
        for (int i = 0; i < values.size(); i++) {
            try {
                fields.get(i).parse(values.get(i));
            } catch (IllegalArgumentException | DateTimeException invalid) {
                return i;
            }
        }
        return -1;
    }

    JsonNode content(List<String> values) {
        if (url) return JSON.nullNode();
        var result = JSON.objectNode();
        for (int i = 0; i < fields.size(); i++) {
            var field = fields.get(i);
            var value = field.parse(values.get(i));
            if (value != null) result.set(field.question.id(), value);
        }
        return result;
    }

    private record Field(Question question, String type, String format, BigDecimal min, BigDecimal max,
                         boolean required) {
        Field(String key, JsonNode rules, boolean required) {
            this(question(key, rules), rules.path("type").asText(""), rules.path("format").asText(""),
                    limit(rules, true), limit(rules, false), required);
            check(min == null || max == null || min.compareTo(max) <= 0);
        }

        private static Question question(String key, JsonNode rules) {
            String name = publicText(JSON.textNode(key));
            check(!name.matches("(?i).*(password|secret|credential|token|api[_-]?key|密码|密钥|令牌).*"));
            var options = new ArrayList<Option>();
            String type = rules.path("type").asText("");
            switch (type) {
                case "boolean" -> {
                    keys(rules);
                    options.add(new Option("true", ""));
                    options.add(new Option("false", ""));
                }
                case "number", "integer" -> keys(rules, "minimum", "maximum");
                case "string" -> {
                    if (rules.has("enum") || rules.has("oneOf")) {
                        keys(rules, "enum", "enumNames", "oneOf");
                        choices(rules, "oneOf", options);
                    } else {
                        keys(rules, "minLength", "maxLength", "format");
                        if (rules.has("format")) {
                            check(Set.of("email", "uri", "date", "date-time").contains(rules.get("format").asText("")));
                        }
                    }
                }
                case "array" -> {
                    keys(rules, "items", "minItems", "maxItems");
                    var items = rules.path("items");
                    check(items.isObject() && (items.has("anyOf") && items.size() == 1
                            || items.has("enum") && items.size() == 2 && "string".equals(items.path("type").textValue())));
                    choices(items, "anyOf", options);
                }
                default -> throw new IllegalArgumentException();
            }
            var low = limit(rules, true);
            var high = limit(rules, false);
            String header = name + (low == null && high == null ? ""
                    : " [" + (low == null ? "" : low) + " … " + (high == null ? "" : high) + "]");
            String title = rules.has("title") ? publicText(rules.get("title")) : "";
            if (rules.has("description")) title += "\n" + publicText(rules.get("description"));
            return new Question(name, header, title.strip(), List.copyOf(options), false, false);
        }

        private static void choices(JsonNode schema, String titled, List<Option> result) {
            boolean named = schema.has(titled);
            check(named != schema.has("enum"));
            var choices = schema.path(named ? titled : "enum");
            var names = schema.path("enumNames");
            check(choices.isArray() && !choices.isEmpty() && (names.isMissingNode()
                    || !named && names.isArray() && names.size() == choices.size()));
            var seen = new HashSet<String>();
            for (var choice : choices) {
                String value = publicText(named ? choice.path("const") : choice);
                check(!value.matches("(?s).*\\R.*") && seen.add(value));
                String label = named ? publicText(choice.path("title"))
                        : names.isArray() ? publicText(names.get(result.size())) : "";
                result.add(new Option(value, label));
            }
        }

        private static BigDecimal limit(JsonNode rules, boolean low) {
            String key = switch (rules.path("type").asText("")) {
                case "string" -> low ? "minLength" : "maxLength";
                case "array" -> low ? "minItems" : "maxItems";
                default -> low ? "minimum" : "maximum";
            };
            if (!rules.has(key)) return null;
            JsonNode bound = rules.get(key);
            check(bound.isNumber());
            if (!key.equals("minimum") && !key.equals("maximum"))
                check(bound.isIntegralNumber() && bound.bigIntegerValue().signum() >= 0);
            return bound.decimalValue();
        }

        private void bounds(BigDecimal value) {
            check((min == null || value.compareTo(min) >= 0) && (max == null || value.compareTo(max) <= 0));
        }

        private void selected(String value) {
            check(question.options().stream().anyMatch(option -> option.label().equals(value)));
        }

        JsonNode parse(String value) {
            if (value.isBlank()) {
                check(!required);
                return null;
            }
            return switch (type) {
                case "boolean" -> {
                    selected(value);
                    yield JSON.booleanNode(Boolean.parseBoolean(value));
                }
                case "integer" -> {
                    var number = new BigInteger(value);
                    bounds(new BigDecimal(number));
                    yield JSON.numberNode(number);
                }
                case "number" -> {
                    var number = new BigDecimal(value);
                    bounds(number);
                    yield JSON.numberNode(number);
                }
                case "array" -> {
                    var array = JSON.arrayNode();
                    var seen = new HashSet<String>();
                    for (String part : value.split("\n", -1)) {
                        selected(part);
                        check(seen.add(part));
                        array.add(part);
                    }
                    bounds(BigDecimal.valueOf(array.size()));
                    yield array;
                }
                case "string" -> {
                    if (!question.options().isEmpty()) selected(value);
                    bounds(BigDecimal.valueOf(value.codePointCount(0, value.length())));
                    switch (format) {
                        case "email" -> check(value.matches("[^\\s@]+@[^\\s@]+"));
                        case "uri" -> check(URI.create(value).isAbsolute());
                        case "date" -> LocalDate.parse(value);
                        case "date-time" -> OffsetDateTime.parse(value);
                    }
                    yield JSON.textNode(value);
                }
                default -> throw new IllegalArgumentException();
            };
        }
    }

    private static void keys(JsonNode schema, String... extra) {
        check(schema.isObject());
        var allowed = Set.of(extra);
        for (var entry : schema.properties()) {
            String key = entry.getKey();
            check(allowed.contains(key) || Set.of("type", "title", "description", "default").contains(key));
        }
    }

    private static boolean text(JsonNode node) { return node.isTextual() && !node.textValue().isBlank(); }

    private static String publicText(JsonNode node) {
        check(text(node));
        String value = node.textValue();
        check(ResponsesClient.publicProgress(value).filter(value::equals).isPresent()
                && !ResponsesClient.structuredProgress(value));
        return value;
    }

    private static void check(boolean ok) {
        if (!ok) throw new IllegalArgumentException();
    }
}
