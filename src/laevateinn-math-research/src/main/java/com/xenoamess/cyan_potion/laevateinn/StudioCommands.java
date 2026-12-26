package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.mcp.AutomationTarget.Command;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;

/** Shared argument rules for local input and the automation catalog. */
final class StudioCommands {
    private static final Pattern ID = Pattern.compile("^[a-z0-9_]+$");
    // Allow paragraphs and tabs, reject whitespace-only values and control characters.
    private static final Pattern TEXT = Pattern.compile(
            "^(?![\\s\\u00a0\\u1680\\u2000-\\u200b\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]*$)"
            + "[^\\u0000-\\u0008\\u000b\\u000c\\u000e-\\u001f\\u007f-\\u009f\\ud800-\\udfff]+$");
    private static final List<String> KEYS = List.of("TAB", "ESCAPE", "SPACE", "ENTER", "UP", "DOWN", "LEFT",
            "RIGHT", "ALT+1", "ALT+2", "ALT+3", "ALT+4", "CTRL+V");
    private static final List<Spec> COMMANDS = List.of(
            new Spec("ui_click", "Click a logical position in the 1440×900 room.",
                    coordinate("x", 1439), coordinate("y", 899)),
            new Spec("ui_key", "Press a room shortcut. Desktop-only actions remain unavailable.",
                    new Field("key", type("string").set("enum", JSON.valueToTree(KEYS)),
                            value -> value.isTextual() && KEYS.contains(value.textValue()))),
            new Spec("press", "Activate a current control with nativeOnly set to false.", text("id", 40, ID)),
            new Spec("add_topic", "Add a handwritten question to the local pool.",
                    text("title", 240, TEXT), text("question", 8192, TEXT)),
            new Spec("save_draft", "Save a draft of the active local paper.",
                    text("title", 512, TEXT), text("body", 200_000, TEXT)),
            new Spec("instruct", "Record an instruction for the active paper.", text("text", 8192, TEXT)),
            new Spec("quit", "Exit the research room."));

    private StudioCommands() { }

    static List<Command> catalog() {
        return COMMANDS.stream().map(Spec::command).toList();
    }

    static void check(String command, JsonNode args) {
        for (Spec spec : COMMANDS) {
            if (!spec.name.equals(command)) continue;
            if (args == null || !args.isObject() || args.size() != spec.fields.length) {
                throw new IllegalArgumentException("Expected an object containing exactly the required fields");
            }
            for (Field field : spec.fields) {
                if (!field.accepts.test(args.path(field.name))) {
                    throw new IllegalArgumentException("Invalid or missing field " + field.name);
                }
            }
            return;
        }
        throw new IllegalArgumentException("Unknown research room command");
    }

    private record Spec(String name, String description, Field... fields) {
        Command command() {
            var schema = type("object").put("additionalProperties", false);
            var properties = schema.putObject("properties");
            var required = schema.putArray("required");
            for (Field field : fields) {
                properties.set(field.name, field.schema.deepCopy());
                required.add(field.name);
            }
            return new Command(name, description, schema);
        }
    }

    private record Field(String name, JsonNode schema, Predicate<JsonNode> accepts) { }

    private static ObjectNode type(String type) {
        return JSON.createObjectNode().put("type", type);
    }

    private static Field coordinate(String name, int max) {
        return new Field(name, type("integer").put("minimum", 0).put("maximum", max),
                value -> value.isIntegralNumber() && value.canConvertToInt()
                        && value.intValue() >= 0 && value.intValue() <= max);
    }

    private static Field text(String name, int max, Pattern pattern) {
        var schema = type("string").put("minLength", 1).put("maxLength", max).put("pattern", pattern.pattern());
        return new Field(name, schema, value -> {
            if (!value.isTextual()) return false;
            String text = value.textValue();
            return text.codePointCount(0, text.length()) <= max && pattern.matcher(text).matches();
        });
    }
}
