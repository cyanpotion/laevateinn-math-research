package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;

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
        checkField(expected.path("title").equals(remote.path("title")), "英文题名");
        checkField(expected.path("publication_date").equals(remote.path("publication_date")), "发布日期");
        checkField(expected.path("access_right").equals(remote.path("access_right")), "公开范围");
        checkField(expected.path("creators").equals(remote.path("creators")), "作者顺序、署名、单位或 ORCID");
        JsonNode type = remote.path("resource_type");
        JsonNode license = remote.path("license");
        JsonNode notes = remote.path("notes");
        checkField("publication".equals(remote.path("upload_type").asText(type.path("type").asText()))
                && "preprint".equals(remote.path("publication_type").asText(type.path("subtype").asText())), "稿件类型");
        checkField(expected.path("license").asText().equalsIgnoreCase(license.isObject()
                ? license.path("id").asText() : license.asText()), "许可");
        checkField(description(remote).equals(description(expected)), "摘要或 AI 使用说明");
        checkField(array(remote, "keywords").equals(array(expected, "keywords")), "关键词");
        checkField(notes.isMissingNode() || notes.isNull() || notes.isTextual() && notes.textValue().isBlank(), "备注");
        checkField(emptyList(remote, "references"), "参考文献列表");
        checkField(emptyList(remote, "contributors"), "贡献者");
        checkField(emptyList(remote, "communities"), "社区");
        checkField(emptyList(remote, "grants"), "资助项目");
        checkField(emptyList(remote, "subjects"), "主题分类");
    }

    private static void checkField(boolean matches, String label) throws IOException {
        // Show the player where to look without copying private or untrusted response values.
        if (!matches) throw new IOException("Zenodo 回读的" + label + "与预览不符，请核对远端记录。");
    }

    private static String description(JsonNode metadata) {
        return metadata.path("description").asText("").strip().replaceAll("</p>\\s*<p>", "</p><p>");
    }

    private static JsonNode array(JsonNode data, String name) {
        return data.has(name) ? data.path(name) : JSON.createArrayNode();
    }

    // The preview offers none of these public fields. JsonNode.isEmpty() alone also
    // accepts nonempty scalar values and would hide a changed remote representation.
    private static boolean emptyList(JsonNode data, String name) {
        var value = data.path(name);
        return value.isMissingNode() || value.isNull() || value.isArray() && value.isEmpty();
    }
}
