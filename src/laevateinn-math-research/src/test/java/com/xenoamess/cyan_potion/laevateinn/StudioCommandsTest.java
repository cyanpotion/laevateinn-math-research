package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.mcp.AutomationTarget.Command;
import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioCommandsTest {
    @Test void catalogIsStrictAndDetached() {
        var commands = StudioCommands.catalog();
        assertEquals(List.of("ui_click", "ui_key", "press", "add_topic", "save_draft", "instruct", "quit"),
                commands.stream().map(Command::name).toList());
        for (Command entry : commands) {
            JsonNode schema = entry.inputSchema();
            assertEquals("object", schema.get("type").textValue());
            assertFalse(schema.get("additionalProperties").booleanValue());
            var fields = schema.get("properties");
            assertEquals(fields.size(), schema.get("required").size());
            for (JsonNode field : schema.get("required")) assertTrue(fields.has(field.textValue()));
            reject(entry.name(), JSON.createObjectNode().put("extra", "ignored"));
            if (fields.size() > 0) reject(entry.name(), JSON.createObjectNode());
        }
        ((ObjectNode) commands.getFirst().inputSchema().at("/properties/x")).put("maximum", 0);
        assertEquals(1439, schema("ui_click", "x").get("maximum").intValue());
        StudioCommands.check("quit", JSON.createObjectNode());
        reject("quit", null);
        reject("quit", JSON.createArrayNode());
        reject(null, JSON.createObjectNode());
        reject("unknown", JSON.createObjectNode());
    }

    @Test void clickRequiresIntegerCoordinatesOnTheLogicalCanvas() {
        var click = JSON.createObjectNode().put("x", 0).put("y", 0);
        StudioCommands.check("ui_click", click);
        StudioCommands.check("ui_click", click.put("x", 1439).put("y", 899));
        reject("ui_click", click.put("x", 1440));
        reject("ui_click", click.put("x", -1));
        reject("ui_click", click.put("x", BigInteger.ONE.shiftLeft(64)));
        reject("ui_click", click.put("x", "1"));
        reject("ui_click", click.put("x", 1).put("y", 900));
        reject("ui_click", click.put("y", -1));
        reject("ui_click", click.put("y", 0.5));
        reject("ui_click", click.putNull("y"));
        reject("ui_click", click.put("y", 3).put("z", 9));
    }

    @Test void keyAndControlNamesAreExact() {
        var arg = JSON.createObjectNode();
        var keys = schema("ui_key", "key").get("enum");
        assertEquals(13, keys.size());
        for (JsonNode key : keys) StudioCommands.check("ui_key", arg.set("key", key));
        for (String key : List.of("enter", "ALT+5", "ALT+F4", "CTRL+V ")) reject("ui_key", arg.put("key", key));
        arg.removeAll();
        StudioCommands.check("press", arg.put("id", "book_12"));
        StudioCommands.check("press", arg.put("id", "a".repeat(40)));
        for (String id : List.of("a".repeat(41), "A", "next\n", "back/next", "", "a b")) {
            reject("press", arg.put("id", id));
        }
    }

    @Test void unicodeLengthAndMultilineTextFollowTheAdvertisedLimits() {
        var topic = JSON.createObjectNode().put("title", "𝑥".repeat(240)).put("question", "题".repeat(8192));
        StudioCommands.check("add_topic", topic);
        reject("add_topic", topic.put("title", "𝑥".repeat(241)));
        reject("add_topic", topic.put("title", "题").put("question", "问".repeat(8193)));
        var draft = JSON.createObjectNode().put("title", "名".repeat(512)).put("body", "a".repeat(200_000));
        StudioCommands.check("save_draft", draft);
        reject("save_draft", draft.put("title", "名".repeat(513)));
        reject("save_draft", draft.put("title", "稿").put("body", "a".repeat(200_001)));
        assertEquals(200_000, schema("save_draft", "body").get("maxLength").intValue());
        var instruction = JSON.createObjectNode().put("text", "一行\r\n\t第二行");
        StudioCommands.check("instruct", instruction);
        StudioCommands.check("instruct", instruction.put("text", "x".repeat(8192)));
        reject("instruct", instruction.put("text", "x".repeat(8193)));
    }

    @Test void invalidContentNeverAppearsInValidationErrors() {
        var arg = JSON.createObjectNode();
        for (String invalid : List.of("", " \t\n", "\u00a0\u3000", "private\0", "\ud800", "abc\u001f")) {
            reject("instruct", arg.put("text", invalid));
        }
        reject("instruct", arg.put("text", true));
        reject("instruct", arg.putNull("text"));
        reject("private", JSON.createObjectNode());
        reject("instruct", JSON.createObjectNode().put("private", "private"));
    }

    private static JsonNode schema(String command, String field) {
        return StudioCommands.catalog().stream().filter(c -> c.name().equals(command)).findFirst().orElseThrow()
                .inputSchema().get("properties").get(field);
    }

    private static void reject(String command, JsonNode input) {
        var error = assertThrows(IllegalArgumentException.class, () -> StudioCommands.check(command, input));
        assertFalse(error.getMessage().contains("private"));
    }
}
