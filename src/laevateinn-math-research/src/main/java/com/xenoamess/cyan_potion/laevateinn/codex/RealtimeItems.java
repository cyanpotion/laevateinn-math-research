package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.*;

/** Reader-owned. Only transcript fields and typed signals can leave this decoder. */
final class RealtimeItems {
    private record Stream(Kind kind, Role role) { }
    private final Map<String, Stream> streams = new HashMap<>();
    private final Set<String> completed = new HashSet<>();
    private String session;

    void started(JsonNode params) {
        if (params.hasNonNull("realtimeSessionId")) {
            String acknowledged = required(params, "realtimeSessionId");
            if (session != null && !session.equals(acknowledged)) throw new IllegalArgumentException();
            session = acknowledged;
        }
    }

    Event event(String method, JsonNode params) {
        return switch (method) {
            case "thread/realtime/itemAdded" -> switch (params.at("/item/type").asText("")) {
                case "input_audio_buffer.speech_started" -> Signal.SPEECH_STARTED;
                case "response.cancelled" -> Signal.RESPONSE_CANCELLED;
                case "handoff_request" -> Signal.HANDOFF_REQUEST;
                default -> Signal.OTHER;
            };
            case "thread/realtime/item/started" -> item(params.path("item"), Phase.STARTED);
            case "thread/realtime/item/completed" -> item(params.path("item"), Phase.COMPLETED);
            case "thread/realtime/item/transcript/delta" -> {
                String id = required(params, "itemId");
                var stream = streams.get(id);
                yield stream == null || stream.role() == null ? null
                        : new Item(stream.kind(), Phase.DELTA, id, stream.role(), text(params, "delta"));
            }
            case "thread/realtime/transcript/delta" -> flat(params, Phase.DELTA, "delta");
            case "thread/realtime/transcript/done" -> flat(params, Phase.COMPLETED, "text");
            default -> null;
        };
    }

    private Item item(JsonNode item, Phase phase) {
        String sessionId = required(item, "realtimeSessionId");
        if (session != null && !session.equals(sessionId)) return null;
        String id = required(item, "id");
        if (completed.contains(id)) return null;
        Kind kind = switch (item.path("type").asText("")) {
            case "frame" -> Kind.FRAME;
            case "transcriptSegment" -> Kind.SEGMENT;
            case "realtimeSessionStarted" -> Kind.SESSION_STARTED;
            case "realtimeSessionClosed" -> Kind.SESSION_CLOSED;
            case "bemItemPromoted" -> Kind.PROMOTED;
            case "turnInputAccepted" -> Kind.INPUT_ACCEPTED;
            case "sessionInputSaved" -> Kind.INPUT_SAVED;
            default -> null;
        };
        if (kind == null) return null;
        if (session == null) {
            if (kind != Kind.SESSION_STARTED) return null;
            session = sessionId;
        }

        JsonNode transcript = switch (kind) {
            case FRAME -> item.at("/channels/voice_transcript");
            case SEGMENT -> item;
            default -> null;
        };
        Role role = transcript == null ? null : role(transcript);
        if (transcript != null && role == null) return null;
        String text = transcript == null ? null : text(transcript, "text");
        var stream = new Stream(kind, role);
        if (phase == Phase.STARTED) {
            if (streams.putIfAbsent(id, stream) != null) return null;
        } else {
            Stream previous = streams.remove(id);
            if (previous != null && !previous.equals(stream)) throw new IllegalArgumentException();
            completed.add(id);
        }
        return new Item(kind, phase, id, role, text);
    }

    private static Item flat(JsonNode params, Phase phase, String field) {
        Role role = role(params);
        return role == null ? null : new Item(Kind.TRANSCRIPT, phase, null, role, text(params, field));
    }

    private static Role role(JsonNode source) {
        return switch (source.path("role").asText("")) {
            case "user" -> Role.USER;
            case "assistant" -> Role.ASSISTANT;
            default -> null;
        };
    }

    static Audio audio(JsonNode value) {
        var audio = new Audio(Base64.getDecoder().decode(required(value, "data")),
                number(value, "sampleRate"), number(value, "numChannels"),
                value.hasNonNull("itemId") ? required(value, "itemId") : null);
        if (value.hasNonNull("samplesPerChannel") && number(value, "samplesPerChannel") != audio.samplesPerChannel())
            throw new IllegalArgumentException();
        return audio;
    }

    private static int number(JsonNode value, String name) {
        JsonNode n = value.path(name);
        if (!n.isIntegralNumber() || !n.canConvertToInt()) throw new IllegalArgumentException();
        return n.intValue();
    }

    private static String text(JsonNode value, String name) {
        String text = value.path(name).textValue();
        if (text == null) throw new IllegalArgumentException();
        return text;
    }

    static String required(JsonNode value, String name) {
        String text = text(value, name);
        if (text.isBlank()) throw new IllegalArgumentException();
        return text;
    }
}
