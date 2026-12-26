package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.JSON;

/** Public fields are deliberately selected here. No serialization of the local identity or review. */
final class DepositMetadata {
    private DepositMetadata() {
    }

    static String required(String text) {
        if (text == null || text.isBlank() || text.length() > 32_768) {
            throw new IllegalArgumentException("请检查必填字段和文本长度。");
        }
        return text.strip();
    }

    static String orcid(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String id = input.strip().replaceFirst("^https://orcid\\.org/", "");
        if (id.matches("(?:[0-9]{4}-){3}[0-9]{3}[0-9X]")) {
            String digits = id.replace("-", "");
            int sum = 0;
            for (int i = 0; i < 15; i++) {
                sum = (sum + digits.charAt(i) - '0') * 2 % 11;
            }
            if (digits.charAt(15) == "0123456789X".charAt((12 - sum) % 11)) {
                return id;
            }
        }
        throw new IllegalArgumentException("ORCID 格式或校验位错误。");
    }

    static ObjectNode encode(ZenodoClient.Metadata data) {
        ObjectNode node = JSON.createObjectNode()
                .put("upload_type", "publication").put("publication_type", "preprint")
                .put("access_right", "open").put("license", data.license())
                .put("publication_date", data.date().toString()).put("title", data.title())
                .put("description", "<p>" + escape(data.abstractText())
                        + "</p><p>AI disclosure — " + escape(data.aiDisclosure()) + "</p>");
        var authors = node.putArray("creators");
        for (ZenodoClient.Author author : data.authors()) {
            ObjectNode creator = authors.addObject().put("name", author.name());
            if (!author.affiliation().isEmpty()) {
                creator.put("affiliation", author.affiliation());
            }
            if (!author.orcid().isEmpty()) {
                creator.put("orcid", author.orcid());
            }
        }
        if (!data.keywords().isEmpty()) {
            data.keywords().forEach(node.putArray("keywords")::add);
        }
        return node;
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static void check(JsonNode remote, ObjectNode expected) throws IOException {
        for (String field : List.of("title", "publication_date", "access_right", "creators")) {
            if (!expected.path(field).equals(remote.path(field))) {
                throw new IOException("Zenodo 回读字段与预览不符，已停止核验。" + field);
            }
        }
        JsonNode type = remote.path("resource_type");
        JsonNode license = remote.path("license");
        boolean matches = "publication".equals(remote.path("upload_type").asText(type.path("type").asText()))
                && "preprint".equals(remote.path("publication_type").asText(type.path("subtype").asText()))
                && expected.path("license").asText().equalsIgnoreCase(license.isObject()
                ? license.path("id").asText() : license.asText())
                && description(remote).equals(description(expected))
                && array(remote, "keywords").equals(array(expected, "keywords"))
                && array(remote, "contributors").isEmpty()
                && array(remote, "communities").isEmpty();
        if (!matches) {
            throw new IOException("Zenodo 稿件类型、许可、公开说明或其他元数据与预览不符。");
        }
    }

    private static String description(JsonNode metadata) {
        return metadata.path("description").asText("").strip().replaceAll("</p>\\s*<p>", "</p><p>");
    }

    private static JsonNode array(JsonNode data, String name) {
        return data.has(name) ? data.path(name) : JSON.createArrayNode();
    }
}
