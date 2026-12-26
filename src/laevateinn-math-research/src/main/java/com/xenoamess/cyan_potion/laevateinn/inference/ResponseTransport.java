package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;

/** HTTP and SSE framing. Failures retain routing diagnostics without keeping payloads. */
final class ResponseTransport implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI base;
    private volatile boolean closed;

    ResponseTransport(URI base) {
        this.base = base;
    }

    JsonNode models(String token) throws IOException, InterruptedException {
        HttpRequest request = request(token, "models").header("Accept", "application/json").GET().build();
        return exchange(request, (body, receipt) -> JSON.readTree(body));
    }

    JsonNode respond(String token, JsonNode body, Consumer<String> delta) throws IOException, InterruptedException {
        HttpRequest request = request(token, "responses").header("Accept", "text/event-stream")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))).build();
        return exchange(request, (stream, receipt) -> readStream(stream, receipt, delta));
    }

    private HttpRequest.Builder request(String token, String resource) throws Failure {
        if (token == null || token.isEmpty() || !token.chars().allMatch(c -> c > 32 && c < 127)) {
            throw new Failure(Kind.AUTHORIZATION, "invalid_token");
        }
        return HttpRequest.newBuilder(base.resolve(resource)).timeout(Duration.ofMinutes(10))
                .header("Authorization", "Bearer " + token);
    }

    @FunctionalInterface
    private interface Decoder {
        JsonNode read(InputStream stream, Receipt receipt) throws IOException, InterruptedException;
    }

    void checkActive() throws InterruptedException, Failure {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        if (closed) {
            throw new Failure(Kind.INTERRUPTED, "client_closed");
        }
    }

    private JsonNode exchange(HttpRequest request, Decoder decoder) throws IOException, InterruptedException {
        checkActive();
        var handler = HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofInputStream(), 64L << 20);
        HttpResponse<InputStream> response = client.send(request, handler);
        var receipt = new Receipt(response.statusCode(), response.headers().firstValue("x-request-id").orElse(""),
                response.headers().firstValue("retry-after").orElse(""));
        try (InputStream body = response.body()) {
            if (receipt.status != 200) {
                JsonNode error;
                try {
                    error = JSON.readTree(body.readNBytes(64 * 1024));
                } catch (JsonProcessingException ignored) {
                    error = JSON.missingNode();
                }
                String shape = error.has("detail") ? "detail" : error.has("error") ? "error" : "other";
                throw receipt.serviceFailure(error, shape);
            }
            JsonNode result = decoder.read(body, receipt);
            checkActive();
            return result;
        } catch (Failure ex) {
            throw ex;
        } catch (JsonProcessingException ex) {
            throw receipt.failure(Kind.INTERRUPTED, "malformed_json");
        } catch (IOException ex) {
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            throw receipt.failure(Kind.INTERRUPTED, "body_interrupted");
        }
    }

    private JsonNode readStream(InputStream body, Receipt receipt, Consumer<String> delta)
            throws IOException, InterruptedException {
        BufferedReader lines = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8.newDecoder()));
        StringBuilder data = new StringBuilder();
        String eventType = "";
        // Deltas are previews. Hold the candidate answer and tool calls until a clean EOF.
        JsonNode completed = null;
        boolean done = false;
        long sequence = -1;
        for (String line; (line = lines.readLine()) != null; ) {
            checkActive();
            if (line.startsWith("event:")) {
                eventType = line.substring(6).strip();
            } else if (line.startsWith("data:")) {
                data.append(line.substring(5)).append('\n');
            } else if (line.isEmpty()) {
                String declared = eventType;
                eventType = "";
                if (data.isEmpty()) {
                    if (!declared.isEmpty()) {
                        throw receipt.failure(Kind.INTERRUPTED, "missing_event_data");
                    }
                    continue;
                }
                String payload = data.toString();
                data.setLength(0);
                if ("[DONE]".equals(payload.strip()) && !done) {
                    done = true;
                    continue;
                }
                JsonNode event = JSON.readTree(payload);
                String type = event.path("type").asText(declared);
                JsonNode response = event.path("response");
                if (response.hasNonNull("error") || event.hasNonNull("error")) {
                    throw receipt.serviceFailure(response.hasNonNull("error") ? response : event, type);
                }
                if ("error".equals(type) || "response.error".equals(type) || "response.failed".equals(type)) {
                    throw receipt.serviceFailure(event, type);
                }
                if (done || completed != null || !event.isObject() || type.isBlank()
                        || !declared.isEmpty() && !declared.equals(type)) {
                    throw receipt.failure(Kind.INTERRUPTED, "conflicting_event");
                }
                JsonNode number = event.path("sequence_number");
                if (sequence >= 0 || !number.isMissingNode()) {
                    if (!number.isIntegralNumber() || !number.canConvertToLong() || number.longValue() < 0
                            || sequence >= 0 && number.longValue() != sequence + 1) {
                        throw receipt.failure(Kind.INTERRUPTED, "sequence_gap");
                    }
                    sequence = number.longValue();
                }
                switch (type) {
                    case "response.output_text.delta" -> delta.accept(event.path("delta").asText(""));
                    case "response.incomplete", "response.cancelled", "response.canceled" ->
                            throw receipt.failure(Kind.INCOMPLETE,
                                    response.path("incomplete_details").path("reason").asText("incomplete"));
                    case "response.web_search_call.failed", "response.web_search_call.incomplete",
                            "response.web_search_call.cancelled", "response.web_search_call.canceled" ->
                            throw receipt.failure(Kind.INCOMPLETE, "web_search_unverified");
                    case "response.output_item.done" -> {
                        JsonNode item = event.path("item");
                        if (item.hasNonNull("error") || item.has("status")
                                && !"completed".equals(item.path("status").textValue())) {
                            throw receipt.failure(Kind.INCOMPLETE, "incomplete_output_item");
                        }
                    }
                    case "response.completed" -> {
                        if (!"completed".equals(response.path("status").textValue())
                                || response.hasNonNull("incomplete_details") || !response.path("output").isArray()) {
                            throw receipt.failure(Kind.INCOMPLETE, "invalid_completion");
                        }
                        completed = response;
                    }
                    default -> { /* Intermediate items, including tool proposals, have no side effects. */ }
                }
            }
        }
        if (completed == null || !data.isEmpty() || !eventType.isEmpty()) {
            throw receipt.failure(Kind.INTERRUPTED, "missing_completion");
        }
        return completed;
    }

    private record Receipt(int status, String requestId, String retryAfter) {
        Failure failure(Kind kind, String code) {
            return new Failure(kind, code, "", status, requestId, "stream", retryAfter);
        }

        Failure serviceFailure(JsonNode envelope, String shape) {
            JsonNode error = envelope.hasNonNull("error") ? envelope.path("error") : envelope;
            String code = error.path("code").asText("");
            Kind kind = switch (code) {
                case "subscription_sharing_usage_limit_exceeded" -> Kind.USAGE_LIMIT;
                case "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable",
                        "server_error" -> Kind.TEMPORARY;
                case "subscription_sharing_unsupported_capability", "subscription_sharing_route_not_supported"
                        -> Kind.UNSUPPORTED;
                case "subscription_sharing_invalid_user", "chatpass_v2_invalid_authorization_context",
                        "chatpass_v2_scope_not_authorized" -> Kind.AUTHORIZATION;
                case "subscription_sharing_user_not_eligible" -> Kind.RESTRICTED;
                case "rate_limit_exceeded" -> Kind.RATE_LIMIT;
                case "model_not_found" -> Kind.MODEL;
                default -> switch (status) {
                    case 401 -> Kind.AUTHORIZATION;
                    case 403 -> Kind.RESTRICTED;
                    case 429 -> Kind.RATE_LIMIT;
                    default -> status >= 500 ? Kind.TEMPORARY : Kind.FAILED;
                };
            };
            return new Failure(kind, code, error.path("param").asText(""), status, requestId, shape, retryAfter);
        }
    }

    @Override
    public void close() {
        closed = true;
        client.shutdownNow();
    }
}
